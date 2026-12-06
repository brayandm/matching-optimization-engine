package io.github.brayandm.matching.benchmark.delivery;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaDispatch.Outcome;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRecording.Dispatch;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRecording.RecordedCell;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaScenario.Profile;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.NodeOptions;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

final class BarcelonaDay {
  static final int DAY = 24 * 3600;
  static final int EXAMPLE_START = 8 * 3600;
  static final int EXAMPLE_END = DAY + EXAMPLE_START;
  static final int DEFAULT_WORKERS = 8;
  private static final int REGIONAL_ROUND_MILLIS = 1_000;
  private static final NodeOptions UNIT_CAPACITY = new NodeOptions();
  private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
  private final BarcelonaMap map;
  private final BarcelonaConfig config;
  private final int dayStart;
  private final int dayEnd;
  private final BarcelonaRoutes planner;
  private final BarcelonaDispatch dispatcher;
  private final MatchingEngine<Integer, Available, Integer, Order, Integer> engine =
      new MatchingEngine<>(v -> v, v -> v);
  private final List<Profile> fleet;
  private final Set<Integer> closeoutCouriers;
  private final List<Order> demand;
  private final Map<Integer, Available> free = new HashMap<>();
  private final Map<Long, ArrayDeque<Order>> pending = new HashMap<>();
  private final Set<Integer> busy = new HashSet<>();
  private final PriorityQueue<Route> finishing =
      new PriorityQueue<>(
          Comparator.comparingDouble(Route::finished).thenComparingInt(Route::courier));
  private final PriorityQueue<ReserveReturn> returning =
      new PriorityQueue<>(
          Comparator.comparingDouble(ReserveReturn::at).thenComparingInt(ReserveReturn::courier));
  private int completedOrders;
  private long reserveReturnSeconds;
  private double lastAssignment;
  private int closeoutEnd = EXAMPLE_END;
  private Capture capture;
  private final Set<Integer> claimedOrders = new HashSet<>();

  BarcelonaDay(BarcelonaConfig config) throws IOException {
    this(config, false);
  }

  private BarcelonaDay(BarcelonaConfig config, boolean example) throws IOException {
    this(
        config,
        new BarcelonaMap(config.workers()),
        0,
        config.onTimeCost(),
        BarcelonaMap.StreetGrid.EIXAMPLE,
        example);
  }

  BarcelonaDay(BarcelonaConfig config, BarcelonaMap map, int reservePerCell) {
    this(config, map, reservePerCell, false);
  }

  BarcelonaDay(BarcelonaConfig config, BarcelonaMap map, int reservePerCell, boolean preferOnTime) {
    this(config, map, reservePerCell, preferOnTime, BarcelonaMap.StreetGrid.REGIONAL, false);
  }

  private BarcelonaDay(
      BarcelonaConfig config,
      BarcelonaMap map,
      int reservePerCell,
      boolean preferOnTime,
      BarcelonaMap.StreetGrid grid,
      boolean example) {
    this.map = map;
    this.config = config;
    dayStart = example ? EXAMPLE_START : 0;
    dayEnd = example ? EXAMPLE_END : DAY;
    planner =
        new BarcelonaRoutes(
            config.seed(),
            preferOnTime,
            grid,
            config.pickupWaitSeconds(),
            config.requireOnTime(),
            example ? dayEnd : Double.POSITIVE_INFINITY);
    engine.createLeftHashIndex("cell", Available::cell);
    engine.createRightHashIndex("cell", Order::cell);
    var scenario = BarcelonaScenario.generate(config, map, reservePerCell, example);
    fleet = scenario.fleet();
    closeoutCouriers = scenario.closeoutCouriers();
    demand = scenario.demand();
    dispatcher =
        new BarcelonaDispatch(
            map, config, planner, engine, demand, free, pending, dayStart, dayEnd, this::apply);
  }

  public static void main(String[] args) throws Exception {
    var config = BarcelonaConfig.parseExample(args);
    record(config);
  }

  static BarcelonaRecording record(BarcelonaConfig config) throws Exception {
    var synergy = config.grouping() == null ? "off" : config.grouping().synergy().name();
    System.out.printf(
        Locale.ROOT,
        "Starting Barcelona · %s · %,d orders · %,d shifts · seed %d · synergy %s%n",
        config.solver(),
        config.orders(),
        config.couriers(),
        config.seed(),
        synergy.toLowerCase(Locale.ROOT).replace('_', '-'));
    var recording = new BarcelonaDay(config, true).run();
    var output = config.output().toAbsolutePath().normalize();
    System.out.printf("Writing recording to %s%n", output);
    recording.write(output);
    System.out.printf(
        Locale.ROOT,
        "Finished · %,d orders · %,d assigned · %,d pending · %,d pooled routes"
            + " · %.2f s elapsed · %.2f s solver time%n",
        recording.orders().size(),
        recording.acceptedOrders(),
        recording.pendingOrders(),
        recording.routes().stream().filter(route -> route.orders().size() > 1).count(),
        recording.wallSeconds(),
        recording.solverSeconds());
    return recording;
  }

  BarcelonaRecording run() throws Exception {
    return recordDay(config.roundMs(), false);
  }

  Completion runToCompletion() throws Exception {
    var recording = recordDay(REGIONAL_ROUND_MILLIS, true);
    if (completedOrders != demand.size() || recording.pendingOrders() != 0) {
      throw new IllegalStateException("The benchmark must complete every order");
    }
    return new Completion(recording, completedOrders, reserveReturnSeconds);
  }

  private DayResult execute(int fixedRoundMillis, boolean closeOut) throws Exception {
    var logins =
        new ArrayDeque<>(fleet.stream().sorted(Comparator.comparingInt(Profile::start)).toList());
    var logouts =
        new ArrayDeque<>(fleet.stream().sorted(Comparator.comparingInt(this::shiftEnd)).toList());
    var arrivals =
        new ArrayDeque<>(demand.stream().sorted(Comparator.comparingInt(Order::appears)).toList());
    var preparing =
        new PriorityQueue<>(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
    var waitingForUrgency =
        new PriorityQueue<>(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
    boolean grouped = config.grouping() != null;
    List<ExecutorService> workers =
        grouped
            ? List.of()
            : IntStream.range(0, config.workers())
                .mapToObj(
                    id ->
                        Executors.newSingleThreadExecutor(
                            r -> new Thread(r, "territory-" + (id + 1))))
                .toList();
    boolean fixedClock = fixedRoundMillis > 0;
    var cellPasses =
        IntStream.range(0, config.workers())
            .mapToObj(zone -> new BarcelonaDispatch.CellPass(map.rotation(zone)))
            .toList();
    long started = System.nanoTime();
    long nextProgress = started + PROGRESS_INTERVAL_NANOS;
    try (var scoring = grouped ? Executors.newVirtualThreadPerTaskExecutor() : null;
        var dispatchPool =
            grouped
                ? Executors.newFixedThreadPool(
                    Math.min(map.cells().size(), Runtime.getRuntime().availableProcessors()))
                : null) {
      long nowMillis = dayStart * 1_000L;
      long round = 0;
      while (nowMillis < dayEnd * 1_000L
          || (closeOut && (!arrivals.isEmpty() || !pending.isEmpty() || !finishing.isEmpty()))) {
        double now = nowMillis / 1_000.0;
        boolean dispatchRequested = releaseCouriers(now);
        if (dayStart > 0 && now >= DAY && pending.isEmpty() && finishing.isEmpty()) {
          closeoutEnd = (int) Math.ceil(now);
          break;
        }
        dispatchRequested |= dayStart > 0 && now == DAY;
        if (closeOut && !pending.isEmpty() && now - Math.max(DAY, lastAssignment) > 3 * 3600) {
          throw new IllegalStateException("No assignment during three hours of reserve dispatch");
        }
        while (!logouts.isEmpty() && shiftEnd(logouts.peek()) <= now) logout(logouts.remove().id());
        while (!logins.isEmpty() && logins.peek().start() <= now) {
          var profile = logins.remove();
          if (shiftEnd(profile) > now) {
            login(profile, profile.startCell(), profile.origin());
            dispatchRequested = true;
          }
        }
        while (!arrivals.isEmpty() && arrivals.peek().appears() <= now) {
          var order = arrivals.remove();
          boolean ready = order.ready() <= now;
          engine.addRightNode(order.id(), order, dispatcher.nodeOptions(order, ready));
          if (!ready) preparing.add(order);
          enqueue(order);
          if (dayStart > 0 && !fixedClock) waitingForUrgency.add(order);
          dispatchRequested = true;
        }

        while (!preparing.isEmpty() && preparing.peek().ready() <= now) {
          var order = preparing.remove();
          if (!claimedOrders.contains(order.id())) {
            // Previous round sessions are closed, so the node can be refreshed safely.
            engine.deleteRightNode(order.id());
            engine.addRightNode(order.id(), order, dispatcher.nodeOptions(order, true));
            dispatchRequested |= dayStart > 0;
          }
        }

        while (!waitingForUrgency.isEmpty()) {
          var order = waitingForUrgency.peek();
          boolean pendingUrgency = !claimedOrders.contains(order.id());
          if (pendingUrgency && order.ready() + BarcelonaDispatch.URGENT_READY_WAIT_SECONDS > now)
            break;
          waitingForUrgency.remove();
          dispatchRequested |= pendingUrgency;
        }

        if (fixedClock || dispatchRequested) {
          int previousClaims;
          do {
            previousClaims = claimedOrders.size();
            if (pending.isEmpty() || free.isEmpty()) break;
            if (dayStart > 0) dispatcher.dispatchUrgent(now, round);
            if (!pending.isEmpty() && !free.isEmpty()) {
              if (grouped) {
                dispatcher.dispatchGroups(dispatchPool, scoring, now, round);
              } else {
                dispatcher.dispatch(workers, now, round, fixedClock, cellPasses);
              }
            }
            round++;
          } while (!fixedClock && claimedOrders.size() > previousClaims);
        }
        if (dayStart > 0) {
          long clock = System.nanoTime();
          if (clock - nextProgress >= 0) {
            int assigned = claimedOrders.size();
            int waiting = demand.size() - arrivals.size() - assigned;
            int seconds = (int) now % DAY;
            System.out.printf(
                Locale.ROOT,
                "Progress · simulated %02d:%02d%s · %,d / %,d orders assigned"
                    + " · %,d waiting for assignment · %.0f s elapsed%n",
                seconds / 3600,
                seconds / 60 % 60,
                now >= DAY ? " next day" : "",
                assigned,
                demand.size(),
                waiting,
                (clock - started) / 1e9);
            nextProgress = clock + PROGRESS_INTERVAL_NANOS;
          }
        }
        nowMillis =
            fixedClock
                ? nowMillis + fixedRoundMillis
                : nextDispatchEvent(now, logins, arrivals, preparing, waitingForUrgency);
      }
      if (dayStart > 0) releaseCouriers(dayEnd);
    } finally {
      workers.forEach(ExecutorService::close);
    }
    // Include orders arriving between the last inspection and closing time.
    arrivals.forEach(this::enqueue);
    int pendingOrders = pending.values().stream().mapToInt(ArrayDeque::size).sum();
    if (claimedOrders.size() + pendingOrders != demand.size()) {
      throw new IllegalStateException("Orders must be either claimed or pending");
    }
    return new DayResult(claimedOrders.size(), pendingOrders, (System.nanoTime() - started) / 1e9);
  }

  private BarcelonaRecording recordDay(int fixedRoundMillis, boolean closeOut) throws Exception {
    capture = new Capture(new ArrayList<>(), new ArrayList<>());
    var result = execute(fixedRoundMillis, closeOut);
    double duration = capture.routes().stream().mapToDouble(Route::finished).max().orElse(DAY);
    var cells =
        map.cells().stream()
            .map(
                cell ->
                    new RecordedCell(
                        Long.toHexString(cell.id()), cell.zone(), cell.point(), cell.boundary()))
            .toList();
    return new BarcelonaRecording(
        dayStart > 0 ? 10 : 9,
        config.solver().name(),
        fixedRoundMillis,
        config.maxOrders(),
        config.expandBeforeReadySeconds(),
        config.pickupWaitSeconds(),
        config.requireOnTime(),
        config.onTimeCost(),
        config.outerRingWhenReady(),
        config.latestPickupPriority(),
        config.crossZoneOrders(),
        config.peakStaffing(),
        config.jointDispatch(),
        config.grouping(),
        Long.toString(config.seed()),
        dayStart,
        Math.max(dayEnd, duration),
        result.assigned(),
        result.pending(),
        BarcelonaMap.TERRITORY_RESOLUTION,
        BarcelonaMap.RESOLUTION,
        map.urbanSamples(),
        map.coveredSamples(),
        result.wallSeconds(),
        dispatcher.solverSeconds(),
        map.territories(),
        cells,
        dayStart == 0
            ? fleet
            : fleet.stream()
                .map(
                    profile ->
                        closeoutCouriers.contains(profile.id())
                            ? profile.withHours(profile.start(), closeoutEnd)
                            : profile)
                .toList(),
        demand,
        capture.routes(),
        capture.dispatches());
  }

  private long nextDispatchEvent(
      double now,
      ArrayDeque<Profile> logins,
      ArrayDeque<Order> arrivals,
      PriorityQueue<Order> preparing,
      PriorityQueue<Order> waitingForUrgency) {
    double next = dayStart > 0 && now < DAY ? DAY : dayEnd;
    if (!logins.isEmpty()) next = Math.min(next, logins.peek().start());
    if (!arrivals.isEmpty()) next = Math.min(next, arrivals.peek().appears());
    if (!finishing.isEmpty()) next = Math.min(next, finishing.peek().finished());
    if (!returning.isEmpty()) next = Math.min(next, returning.peek().at());
    if (dayStart > 0 && !preparing.isEmpty()) next = Math.min(next, preparing.peek().ready());
    while (!waitingForUrgency.isEmpty() && claimedOrders.contains(waitingForUrgency.peek().id())) {
      waitingForUrgency.remove();
    }
    if (!waitingForUrgency.isEmpty()) {
      next =
          Math.min(
              next, waitingForUrgency.peek().ready() + BarcelonaDispatch.URGENT_READY_WAIT_SECONDS);
    }
    return (long) Math.ceil(next * 1_000);
  }

  private void enqueue(Order order) {
    pending.computeIfAbsent(order.cell(), ignored -> new ArrayDeque<>()).add(order);
  }

  private void apply(Outcome outcome, double now, long round) {
    var proposal = outcome.proposal();
    var references = new ArrayList<Integer>();
    for (var route : outcome.accepted()) {
      if (!busy.add(route.courier()) || free.remove(route.courier()) == null) {
        throw new IllegalStateException("Duplicate active courier " + route.courier());
      }
      lastAssignment = now;
      references.add(capture.routes().size());
      capture.routes().add(route);
      finishing.add(route);
      for (int id : route.orders()) {
        var order = demand.get(id);
        var queue = pending.get(order.cell());
        if (!claimedOrders.add(id) || !queue.remove(order)) {
          throw new IllegalStateException("Duplicate delivery order " + id);
        }
        if (queue.isEmpty()) pending.remove(order.cell());
      }
    }
    capture
        .dispatches()
        .add(
            new Dispatch(
                now,
                round,
                proposal.cell().zone(),
                Long.toHexString(proposal.cell().id()),
                proposal.orders().size(),
                proposal.expandedOrders(),
                proposal.outerRingOrders(),
                proposal.couriers(),
                proposal.candidates().size(),
                proposal.status(),
                Math.round(proposal.solveMs() * 100) / 100.0,
                references,
                outcome.conflicts()));
  }

  private boolean releaseCouriers(double now) {
    boolean released = false;
    while (!finishing.isEmpty() && finishing.peek().finished() <= now) {
      var route = finishing.remove();
      var profile = fleet.get(route.courier());
      busy.remove(route.courier());
      completedOrders += route.orders().size();
      var last = route.stops().getLast();
      if (profile.id() >= config.couriers()) {
        int travel =
            planner.travelSeconds(
                planner.distance(last.point(), profile.origin()),
                profile.speedKmh(),
                route.finished(),
                BarcelonaRoutes.legKey(last.point(), profile.origin()));
        reserveReturnSeconds += travel;
        returning.add(new ReserveReturn(route.finished() + travel, profile.id()));
      } else if (shiftEnd(profile) > now) {
        login(profile, demand.get(last.order()).dropOffCell(), last.point());
        released = true;
      }
    }
    while (!returning.isEmpty() && returning.peek().at() <= now) {
      var profile = fleet.get(returning.remove().courier());
      login(profile, profile.startCell(), profile.origin());
      released = true;
    }
    return released;
  }

  private int shiftEnd(Profile profile) {
    return closeoutCouriers.contains(profile.id()) ? dayEnd : profile.end();
  }

  private void login(Profile profile, long cell, Point position) {
    var available = new Available(profile.id(), cell, position, profile.speedKmh());
    engine.addLeftNode(profile.id(), available, UNIT_CAPACITY);
    free.put(profile.id(), available);
  }

  private void logout(int id) {
    if (free.remove(id) != null) engine.deleteLeftNode(id);
  }

  record DayResult(int assigned, int pending, double wallSeconds) {}

  private record Capture(List<Route> routes, List<Dispatch> dispatches) {}

  record Completion(BarcelonaRecording recording, int completedOrders, long reserveReturnSeconds) {}

  private record ReserveReturn(double at, int courier) {}
}
