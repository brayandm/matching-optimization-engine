package io.github.brayandm.matching.benchmark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonSerializer;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingResult;
import io.github.brayandm.matching.core.MatchingSession;
import io.github.brayandm.matching.core.MatchingSolveResult;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;

final class BarcelonaDay {
  static final int DAY = 24 * 3600;
  static final int EXAMPLE_START = 8 * 3600;
  static final int EXAMPLE_END = DAY + EXAMPLE_START;
  static final int DEFAULT_WORKERS = 8;
  // Indexed by hour of day. A zero weight means no new orders in that hour.
  private static final int[] ORDER_WEIGHTS = {
    0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 2, 3, 4, 7, 8, 6, 3, 3, 3, 5, 9, 10, 8, 0
  };
  private static final int[] EXAMPLE_SHIFT_SHARES = {10, 25, 15, 30, 20};
  private static final int EXAMPLE_SHIFT_SECONDS = 7 * 3600;
  private static final int EXAMPLE_LAST_SHIFT_START = 20 * 3600;
  private static final NodeOptions UNIT_CAPACITY = new NodeOptions();
  private static final int PRIORITY_PER_SECOND = 1;
  private static final int READY_PRIORITY_BONUS = 5_000;
  private static final int URGENT_READY_WAIT_SECONDS = 20 * 60;
  private static final int MIN_PREPARATION_SECONDS = 5 * 60;
  private static final int MAX_PREPARATION_SECONDS = 30 * 60;
  private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
  private final BarcelonaMap map;
  private final Config config;
  private final int dayStart;
  private final int dayEnd;
  private final BarcelonaRoutes planner;
  private final BarcelonaGrouping grouping;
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
  private final LongAdder solveNanos = new LongAdder();
  private final Set<Integer> claimedOrders = new HashSet<>();

  BarcelonaDay(Config config) throws IOException {
    this(config, false);
  }

  private BarcelonaDay(Config config, boolean example) throws IOException {
    this(
        config,
        new BarcelonaMap(config.workers()),
        0,
        config.onTimeCost(),
        BarcelonaMap.StreetGrid.EIXAMPLE,
        example);
  }

  BarcelonaDay(Config config, BarcelonaMap map, int reservePerCell) {
    this(config, map, reservePerCell, false);
  }

  BarcelonaDay(Config config, BarcelonaMap map, int reservePerCell, boolean preferOnTime) {
    this(config, map, reservePerCell, preferOnTime, BarcelonaMap.StreetGrid.REGIONAL, false);
  }

  private BarcelonaDay(
      Config config,
      BarcelonaMap map,
      int reservePerCell,
      boolean preferOnTime,
      BarcelonaMap.StreetGrid grid,
      boolean example) {
    this.map = map;
    this.config = config;
    dayStart = example ? EXAMPLE_START : 0;
    dayEnd = example ? EXAMPLE_END : DAY;
    grouping = config.grouping() == null ? null : new BarcelonaGrouping(map.cells());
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
    var random = new SplittableRandom(config.seed());
    var courierRandom = random.split();
    var profiles = new ArrayList<Profile>();
    var closeout = new HashSet<Integer>();
    for (int id = 0; id < config.couriers(); id++) {
      var profile = example ? exampleProfile(id, courierRandom) : profile(id, courierRandom);
      profiles.add(profile);
      if (example && profile.start() >= EXAMPLE_LAST_SHIFT_START) closeout.add(id);
    }
    closeoutCouriers = Set.copyOf(closeout);
    if (config.peakStaffing()) planPeakShifts(profiles);
    var reserveRandom = new SplittableRandom(config.seed());
    for (var cell : map.cells()) {
      for (int index = 0; index < reservePerCell; index++) {
        profiles.add(
            new Profile(
                profiles.size(),
                DAY,
                Integer.MAX_VALUE,
                cell.id(),
                cell.zone(),
                cell.sample(reserveRandom),
                14 + 5 * reserveRandom.nextInt(3)));
      }
    }
    fleet = List.copyOf(profiles);
    demand = IntStream.range(0, config.orders()).mapToObj(id -> order(id, random)).toList();
  }

  public static void main(String[] args) throws Exception {
    var config = Config.parseExample(args);
    record(config);
  }

  static Recording record(Config config) throws Exception {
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
    Files.createDirectories(output.getParent());
    var defaultJson = new Gson();
    JsonSerializer<Dispatch> dispatchJson =
        (dispatch, type, context) ->
            dispatch.status().equals("NO_NEARBY_COURIER")
                ? dispatch.compactCourierCheck()
                : defaultJson.toJsonTree(dispatch);
    var json = new GsonBuilder().registerTypeAdapter(Dispatch.class, dispatchJson).create();
    var temporary = Files.createTempFile(output.getParent(), "replay-", ".tmp");
    try {
      try (var file = Files.newOutputStream(temporary);
          var stream = output.toString().endsWith(".gz") ? new GZIPOutputStream(file) : file;
          var writer = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
        json.toJson(recording, writer);
        writer.newLine();
      }
      Files.move(
          temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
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

  Recording run() throws Exception {
    return recordDay(config.roundMs(), false);
  }

  Completion runToCompletion(int fixedRoundMillis) throws Exception {
    var recording = recordDay(fixedRoundMillis, true);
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
        new PriorityQueue<Order>(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
    var waitingForUrgency =
        new PriorityQueue<Order>(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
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
            .mapToObj(zone -> new CellPass(map.rotation(zone)))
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
          engine.addRightNode(order.id(), order, nodeOptions(order, ready));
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
            engine.addRightNode(order.id(), order, nodeOptions(order, true));
            dispatchRequested |= dayStart > 0;
          }
        }

        while (!waitingForUrgency.isEmpty()) {
          var order = waitingForUrgency.peek();
          boolean pendingUrgency = !claimedOrders.contains(order.id());
          if (pendingUrgency && order.ready() + URGENT_READY_WAIT_SECONDS > now) break;
          waitingForUrgency.remove();
          dispatchRequested |= pendingUrgency;
        }

        if (fixedClock || dispatchRequested) {
          int previousClaims;
          do {
            previousClaims = claimedOrders.size();
            if (pending.isEmpty() || free.isEmpty()) break;
            if (dayStart > 0) dispatchUrgent(now, round);
            if (!pending.isEmpty() && !free.isEmpty()) {
              if (grouped) {
                dispatchGroups(dispatchPool, scoring, now, round);
              } else {
                dispatch(workers, now, round, fixedClock, cellPasses);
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

  private Recording recordDay(int fixedRoundMillis, boolean closeOut) throws Exception {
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
    return new Recording(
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
        solveNanos.sum() / 1e9,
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
      next = Math.min(next, waitingForUrgency.peek().ready() + URGENT_READY_WAIT_SECONDS);
    }
    return (long) Math.ceil(next * 1_000);
  }

  static final class CellPass {
    private final List<Cell> cells;
    private final ArrayDeque<Cell> remaining = new ArrayDeque<>();

    CellPass(List<Cell> cells) {
      this.cells = cells;
    }

    Cell next(ToIntFunction<Cell> pendingCount, Predicate<Cell> eligible) {
      var cell = pollEligible(pendingCount, eligible);
      if (cell != null) return cell;

      cells.stream()
          .filter(candidate -> pendingCount.applyAsInt(candidate) > 0)
          .sorted(Comparator.comparingInt(pendingCount).reversed().thenComparingLong(Cell::id))
          .forEach(remaining::addLast);
      return pollEligible(pendingCount, eligible);
    }

    private Cell pollEligible(ToIntFunction<Cell> pendingCount, Predicate<Cell> eligible) {
      while (!remaining.isEmpty()) {
        var cell = remaining.removeFirst();
        if (pendingCount.applyAsInt(cell) > 0 && eligible.test(cell)) return cell;
      }
      return null;
    }
  }

  private boolean hasNearbyCourier(Cell cell, double now, Set<Long> availableCells) {
    if (dayStart > 0 && now >= DAY) return !availableCells.isEmpty();
    // The earliest-ready order has the widest search, which contains all other orders' cells.
    int ready =
        pending.get(cell.id()).stream()
            .filter(order -> withinDeadline(order, now))
            .mapToInt(Order::ready)
            .min()
            .orElseThrow();
    int radius = configuredSearchRadius(cell, ready, now, availableCells);
    return cellsWithin(cell, radius).stream().anyMatch(availableCells::contains);
  }

  private void dispatchUrgent(double now, long round) {
    var ready = new ArrayList<Order>();
    pending
        .values()
        .forEach(
            queue -> {
              for (var order : queue) {
                if (order.ready() + URGENT_READY_WAIT_SECONDS <= now
                    && withinDeadline(order, now)) {
                  ready.add(order);
                }
              }
            });
    ready.sort(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
    for (var order : ready) {
      if (free.isEmpty()) break;
      var courier = urgentCourier(order, now);
      if (courier == null) continue;

      var route = planner.best(courier, List.of(order), now);
      if (route == null) throw new IllegalStateException("Infeasible urgent route " + order.id());
      var proposal =
          new Proposal(
              map.cell(order.cell()),
              List.of(order),
              0,
              0,
              free.size(),
              List.of(route),
              "URGENT_ASSIGNED",
              0,
              null);
      engine.deleteLeftNode(courier.id());
      engine.deleteRightNode(order.id());
      apply(new Outcome(proposal, List.of(route), 0), now, round);
    }
  }

  private Available urgentCourier(Order order, double now) {
    int deadline = order.appears() + BarcelonaRoutes.SERVICE_TARGET_SECONDS;
    double latest = config.requireOnTime() ? Math.min(dayEnd, deadline) : dayEnd;
    Available best = null;
    double earliest = Double.POSITIVE_INFINITY;
    var nearby = cellsWithin(map.cell(order.cell()), 2);
    for (var courier : free.values()) {
      if (now < DAY && !nearby.contains(courier.cell())) continue;
      double handoff = planner.directHandoff(courier, order, now);
      if (handoff > latest) continue;
      if (handoff < earliest || (handoff == earliest && courier.id() < best.id())) {
        best = courier;
        earliest = handoff;
      }
    }
    return best;
  }

  private void dispatch(
      List<ExecutorService> workers,
      double now,
      long round,
      boolean fixedClock,
      List<CellPass> cellPasses)
      throws Exception {
    var availableCells = new HashSet<Long>();
    free.values().forEach(courier -> availableCells.add(courier.cell()));
    var opened =
        new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
    try {
      var proposed = new ArrayList<Future<Proposal>>();
      if (fixedClock) {
        for (int zone = 0; zone < config.workers(); zone++) {
          var cell =
              cellPasses
                  .get(zone)
                  .next(
                      candidate -> {
                        var queue = pending.get(candidate.id());
                        if (queue == null) return 0;
                        if (!config.requireOnTime()) return queue.size();
                        return (int)
                            queue.stream().filter(order -> withinDeadline(order, now)).count();
                      },
                      candidate -> hasNearbyCourier(candidate, now, availableCells));
          if (cell != null) {
            proposed.add(
                workers.get(zone).submit(() -> propose(cell, now, availableCells, opened)));
          }
        }
      } else {
        for (var cell : map.cells()) {
          if (canDispatch(cell, now, availableCells)) {
            proposed.add(
                workers.get(cell.zone()).submit(() -> propose(cell, now, availableCells, opened)));
          }
        }
      }
      var plans = new ArrayList<Proposal>();
      for (var future : proposed) plans.add(future.get());
      if (config.jointDispatch()) {
        applyJointDispatch(plans, now, round);
        return;
      }
      for (var proposal : plans) apply(claim(proposal), now, round);
    } finally {
      opened.forEach(MatchingSession::close);
    }
  }

  static NodeOptions orderNodeOptions(int arrival, boolean ready) {
    // At equal coverage, the common offset cancels and the older order has the larger bonus.
    long agePriority = (long) (DAY - arrival) * PRIORITY_PER_SECOND;
    return new NodeOptions().setPriority(agePriority + (ready ? READY_PRIORITY_BONUS : 0));
  }

  private void enqueue(Order order) {
    pending.computeIfAbsent(order.cell(), ignored -> new ArrayDeque<>()).add(order);
  }

  private NodeOptions nodeOptions(Order order, boolean ready) {
    if (config.solver() == AlgorithmPolicy.HOPCROFT_KARP) return new NodeOptions();
    if (!config.latestPickupPriority()) return orderNodeOptions(order.appears(), ready);
    long priority = DAY + BarcelonaRoutes.SERVICE_TARGET_SECONDS - planner.latestPickupStart(order);
    return new NodeOptions().setPriority(priority);
  }

  private int configuredSearchRadius(Cell cell, int ready, double now, Set<Long> availableCells) {
    if (config.outerRingWhenReady() && ready <= now) return 3;
    return searchRadius(cell, ready, now, config.expandBeforeReadySeconds(), availableCells);
  }

  static int searchRadius(Cell cell, int readyAt, double now, int lead, Set<Long> availableCells) {
    if (readyAt - now > lead) return 1;
    if (now >= readyAt && cell.expandedNeighbors().stream().noneMatch(availableCells::contains)) {
      return 3;
    }
    return 2;
  }

  private static List<Long> cellsWithin(Cell cell, int radius) {
    return switch (radius) {
      case 1 -> cell.neighbors();
      case 2 -> cell.expandedNeighbors();
      default -> cell.outerNeighbors();
    };
  }

  private Proposal propose(
      Cell cell,
      double now,
      Set<Long> availableCells,
      ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>> opened) {
    var orders = ordersFor(cell, now);
    var search = findCouriers(orders, now, availableCells);
    var couriers = search.couriers();
    if (couriers.isEmpty()) {
      return new Proposal(
          cell,
          orders,
          search.expandedOrders(),
          search.outerRingOrders(),
          0,
          List.of(),
          "NO_NEARBY_COURIER",
          0,
          null);
    }
    var candidates = planner.candidates(orders, couriers, now, config.maxOrders(), search::inRange);
    if (candidates.isEmpty()) {
      return new Proposal(
          cell,
          orders,
          search.expandedOrders(),
          search.outerRingOrders(),
          couriers.size(),
          candidates,
          "NO_FEASIBLE_ROUTE",
          0,
          null);
    }
    if (config.jointDispatch() || config.grouping() != null) {
      if (config.grouping() != null && candidates.size() > config.grouping().routeLimit()) {
        candidates = candidates.subList(0, config.grouping().routeLimit());
      }
      return new Proposal(
          cell,
          orders,
          search.expandedOrders(),
          search.outerRingOrders(),
          couriers.size(),
          candidates,
          "UNSOLVED",
          0,
          null);
    }
    var session = engine.createMatchingSession(preparation(couriers, orders));
    opened.add(session);
    addCandidates(session, candidates);
    long start = capture == null ? 0 : System.nanoTime();
    var solved = solve(session);
    return new Proposal(
        cell,
        orders,
        search.expandedOrders(),
        search.outerRingOrders(),
        couriers.size(),
        candidates,
        solved.status().name(),
        capture == null ? 0 : (System.nanoTime() - start) / 1e6,
        solved.result().orElse(null));
  }

  private CourierSearch findCouriers(List<Order> orders, double now, Set<Long> availableCells) {
    var cellsByOrder = new HashMap<Integer, Set<Long>>();
    var lookupCells = new HashSet<Long>();
    int expandedOrders = 0;
    int outerRingOrders = 0;
    for (var order : orders) {
      var pickup = map.cell(order.cell());
      int radius = configuredSearchRadius(pickup, order.ready(), now, availableCells);
      var nearby = cellsWithin(pickup, radius);
      var allowed =
          dayStart > 0 && now >= DAY && nearby.stream().noneMatch(availableCells::contains)
              ? availableCells
              : Set.copyOf(nearby);
      cellsByOrder.put(order.id(), allowed);
      lookupCells.addAll(allowed);
      if (radius >= 2) expandedOrders++;
      if (radius == 3) outerRingOrders++;
    }
    var couriers =
        engine.findLeftIdsByIndex("cell", lookupCells).stream()
            .map(free::get)
            .filter(java.util.Objects::nonNull)
            .toList();
    return new CourierSearch(couriers, cellsByOrder, expandedOrders, outerRingOrders);
  }

  private record CourierSearch(
      List<Available> couriers,
      Map<Integer, Set<Long>> cellsByOrder,
      int expandedOrders,
      int outerRingOrders) {
    boolean inRange(Available courier, Order order) {
      return cellsByOrder.get(order.id()).contains(courier.cell());
    }
  }

  private void applyJointDispatch(List<Proposal> plans, double now, long round) {
    var owners = new LinkedHashMap<Route, Proposal>();
    for (var plan : plans) {
      for (var route : plan.candidates()) owners.putIfAbsent(route, plan);
    }
    if (owners.isEmpty()) {
      for (var plan : plans) apply(claim(plan), now, round);
      return;
    }
    var opened =
        new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
    try {
      var solution = selectRoutes(List.copyOf(owners.keySet()), opened);
      for (var outcome : claimGroup(plans, owners, solution)) apply(outcome, now, round);
    } finally {
      opened.forEach(MatchingSession::close);
    }
  }

  private boolean canDispatch(Cell cell, double now, Set<Long> availableCells) {
    var orders = pending.get(cell.id());
    return orders != null
        && orders.stream().anyMatch(order -> withinDeadline(order, now))
        && hasNearbyCourier(cell, now, availableCells);
  }

  private void dispatchGroups(
      ExecutorService workers, ExecutorService scoring, double now, long round) throws Exception {
    var availableCells = new HashSet<Long>();
    free.values().forEach(courier -> availableCells.add(courier.cell()));
    var tasks = new ArrayList<Future<Proposal>>();
    for (var cell : map.cells()) {
      if (!pending.containsKey(cell.id())) continue;
      tasks.add(
          workers.submit(
              () -> {
                if (!canDispatch(cell, now, availableCells)) return null;
                return propose(cell, now, availableCells, null);
              }));
    }

    var loads = new HashMap<Long, BarcelonaGrouping.Load>();
    var eligible = new HashMap<Long, Set<Integer>>();
    var plans = new ArrayList<Proposal>();
    for (var task : tasks) {
      var plan = task.get();
      if (plan == null) continue;
      plans.add(plan);
      loads.put(
          plan.cell().id(),
          new BarcelonaGrouping.Load(plan.orders().size(), plan.candidates().size()));
      for (var route : plan.candidates()) {
        for (int id : route.orders()) {
          eligible
              .computeIfAbsent(demand.get(id).cell(), ignored -> new HashSet<>())
              .add(route.courier());
        }
      }
    }

    var outcomes = new ArrayList<Outcome>();
    if (!eligible.isEmpty()) {
      var synergy = config.grouping().synergy();
      boolean shared = synergy == BarcelonaGrouping.Synergy.CP_SAT;
      var byCell = new HashMap<Long, Proposal>();
      plans.forEach(plan -> byCell.put(plan.cell().id(), plan));
      var localMeasures = new ConcurrentHashMap<Long, RouteMeasure>();
      var groupingResult =
          synergy.measured()
              ? grouping.groupByMeasuredGain(
                  loads,
                  eligible,
                  config.grouping(),
                  workers,
                  (left, right) ->
                      measurePair(
                          byCell.get(left), byCell.get(right), localMeasures, now, availableCells))
              : new BarcelonaGrouping.Result(
                  grouping.group(loads, eligible, config.grouping(), scoring), List.of());
      var groups = groupingResult.groups();
      var plansByGroup = new LinkedHashMap<Integer, List<Proposal>>();
      for (var plan : plans) {
        plansByGroup
            .computeIfAbsent(groups.get(plan.cell().id()), ignored -> new ArrayList<>())
            .add(plan);
      }

      // Each route stays with the group containing all of its pickups.
      var ownersByGroup = new LinkedHashMap<Integer, LinkedHashMap<Route, Proposal>>();
      var choices = new HashMap<Integer, CourierGroup>();
      for (var entry : plansByGroup.entrySet()) {
        int group = entry.getKey();
        var owners = new LinkedHashMap<Route, Proposal>();
        ownersByGroup.put(group, owners);
        for (var plan : entry.getValue()) {
          for (var route : plan.candidates()) {
            if (route.orders().stream().anyMatch(id -> groups.get(demand.get(id).cell()) != group))
              continue;
            owners.putIfAbsent(route, plan);
          }
        }
      }
      for (var route : groupingResult.mixedRoutes()) {
        long cell = demand.get(route.orders().getFirst()).cell();
        ownersByGroup.get(groups.get(cell)).putIfAbsent(route, byCell.get(cell));
      }
      if (!shared) {
        for (var entry : ownersByGroup.entrySet()) {
          for (var route : entry.getValue().keySet()) {
            var choice =
                new CourierGroup(
                    entry.getKey(),
                    route.orders().size(),
                    (double) planner.score(route, demand::get) / route.orders().size());
            choices.merge(route.courier(), choice, CourierGroup::better);
          }
        }
      }

      var opened =
          new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
      var solves = new ArrayList<Callable<RouteSelection>>();
      for (var owners : ownersByGroup.values()) {
        if (!shared) {
          owners
              .keySet()
              .removeIf(route -> owners != ownersByGroup.get(choices.get(route.courier()).group()));
        }
        solves.add(() -> selectRoutes(List.copyOf(owners.keySet()), opened));
      }
      try {
        var solutions = workers.invokeAll(solves).iterator();
        for (var entry : plansByGroup.entrySet()) {
          outcomes.addAll(
              claimGroup(
                  entry.getValue(), ownersByGroup.get(entry.getKey()), solutions.next().get()));
        }
      } finally {
        opened.forEach(MatchingSession::close);
      }
    } else {
      for (var plan : plans) outcomes.add(claim(plan));
    }

    for (var outcome : outcomes) apply(outcome, now, round);
  }

  private BarcelonaGrouping.Comparison measurePair(
      Proposal left,
      Proposal right,
      Map<Long, RouteMeasure> localMeasures,
      double now,
      Set<Long> availableCells) {
    var a = localMeasures.computeIfAbsent(left.cell().id(), id -> measureRoutes(left.candidates()));
    var b =
        localMeasures.computeIfAbsent(right.cell().id(), id -> measureRoutes(right.candidates()));
    if (!a.optimal() || !b.optimal()) return BarcelonaGrouping.Comparison.NONE;

    var joint = new ArrayList<>(left.candidates());
    joint.addAll(right.candidates());
    int remainingRoutes = config.grouping().routeLimit() - joint.size();
    List<Route> mixed = List.of();
    if (config.maxOrders() > 1 && remainingRoutes > 0) {
      var orders = new ArrayList<>(left.orders());
      orders.addAll(right.orders());
      var search = findCouriers(orders, now, availableCells);
      var candidates =
          planner.mixedCandidates(
              orders, search.couriers(), now, config.maxOrders(), search::inRange);
      mixed = List.copyOf(candidates.subList(0, Math.min(remainingRoutes, candidates.size())));
      joint.addAll(mixed);
    }
    var merged = measureRoutes(joint);
    if (!merged.optimal()) return BarcelonaGrouping.Comparison.NONE;
    int orderCount =
        (int) joint.stream().flatMap(route -> route.orders().stream()).distinct().count();
    var gain =
        BarcelonaGrouping.Gain.from(
            orderCount,
            a.orders() + b.orders(),
            a.cost() + b.cost(),
            merged.orders(),
            merged.cost());
    if (config.grouping().synergy() == BarcelonaGrouping.Synergy.MEASURED_BINARY) {
      gain = gain.withBinaryCoverage();
    }
    return gain.compareTo(BarcelonaGrouping.Gain.NONE) > 0
        ? new BarcelonaGrouping.Comparison(gain, mixed)
        : BarcelonaGrouping.Comparison.NONE;
  }

  private RouteMeasure measureRoutes(List<Route> candidates) {
    if (candidates.isEmpty()) return new RouteMeasure(true, 0, 0);
    try (var session = routeSession(candidates, this::measurementCost)) {
      return measureRoutes(candidates, session);
    } catch (UnsupportedSolverException rejected) {
      if (config.solver() != AlgorithmPolicy.SCIP && config.solver() != AlgorithmPolicy.HIGHS) {
        throw rejected;
      }
      return measureWithoutPriorities(candidates);
    }
  }

  private RouteMeasure measureWithoutPriorities(List<Route> candidates) {
    // The MIP adapters can reject large coefficients even when node priorities cancel exactly.
    // Use a private engine with zero priorities to measure the same physical costs directly.
    var probe = new MatchingEngine<Integer, Available, Integer, Order, Integer>(v -> v, v -> v);
    var couriers = new HashSet<Integer>();
    var orders = new HashSet<Integer>();
    for (var route : candidates) {
      couriers.add(route.courier());
      orders.addAll(route.orders());
    }
    couriers.forEach(id -> probe.addLeftNode(id, free.get(id), UNIT_CAPACITY));
    orders.forEach(id -> probe.addRightNode(id, demand.get(id), UNIT_CAPACITY));
    try (var session = probe.createMatchingSession(preparation(couriers, orders))) {
      addCandidates(session, candidates, Route::cost);
      return measureRoutes(candidates, session);
    }
  }

  private RouteMeasure measureRoutes(
      List<Route> candidates,
      MatchingSession<Integer, Available, Integer, Order, Integer> session) {
    var solved = solve(session);
    if (solved.status() != Status.OPTIMAL) return new RouteMeasure(false, 0, 0);
    var selected = solved.result().orElseThrow().selectedAssignmentCounts().keySet();
    int orders = 0;
    long cost = 0;
    for (int id : selected) {
      var route = candidates.get(id);
      orders += route.orders().size();
      if (config.solver() != AlgorithmPolicy.HOPCROFT_KARP) cost += route.cost();
    }
    return new RouteMeasure(true, orders, cost);
  }

  private long measurementCost(Route route) {
    // Cancel node priorities so the probe minimizes physical route time after maximizing coverage.
    long cost = route.cost();
    for (int id : route.orders()) {
      var order = demand.get(id);
      cost += nodeOptions(order, order.ready() <= route.started()).getPriority();
    }
    return cost;
  }

  private MatchingSession<Integer, Available, Integer, Order, Integer> routeSession(
      List<Route> candidates, ToLongFunction<Route> cost) {
    var couriers = new HashSet<Integer>();
    var orders = new HashSet<Integer>();
    for (var route : candidates) {
      couriers.add(route.courier());
      orders.addAll(route.orders());
    }
    var session = engine.createMatchingSession(preparation(couriers, orders));
    try {
      addCandidates(session, candidates, cost);
      return session;
    } catch (RuntimeException | Error failure) {
      session.close();
      throw failure;
    }
  }

  private RouteSelection selectRoutes(
      List<Route> candidates,
      ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>> opened) {
    if (candidates.isEmpty()) return new RouteSelection("NO_GROUP_CANDIDATE", 0, null);
    var session = routeSession(candidates, route -> planner.score(route, demand::get));
    opened.add(session);
    long start = capture == null ? 0 : System.nanoTime();
    var solved = solve(session);
    return new RouteSelection(
        solved.status().name(),
        capture == null ? 0 : (System.nanoTime() - start) / 1e6,
        solved.result().orElse(null));
  }

  private List<Outcome> claimGroup(
      List<Proposal> plans, Map<Route, Proposal> owners, RouteSelection selection) {
    var candidates = List.copyOf(owners.keySet());
    var candidatesByCell = new HashMap<Cell, List<Route>>();
    for (var route : candidates) {
      candidatesByCell
          .computeIfAbsent(owners.get(route).cell(), ignored -> new ArrayList<>())
          .add(route);
    }
    var accepted = new HashMap<Cell, List<Route>>();
    var conflicts = new HashMap<Cell, Integer>();
    var result = selection.result();
    if (result != null) {
      for (int id : result.selectedAssignmentCounts().keySet()) {
        var route = candidates.get(id);
        var cell = owners.get(route).cell();
        if (result.consume(id))
          accepted.computeIfAbsent(cell, ignored -> new ArrayList<>()).add(route);
        else conflicts.merge(cell, 1, Integer::sum);
      }
    }

    double solveMs = selection.solveMs();
    var outcomes = new ArrayList<Outcome>();
    for (var plan : plans) {
      var cellCandidates = candidatesByCell.getOrDefault(plan.cell(), List.of());
      boolean survived =
          config.grouping() == null ? !plan.candidates().isEmpty() : !cellCandidates.isEmpty();
      var proposal =
          plan.candidates().isEmpty()
              ? plan
              : new Proposal(
                  plan.cell(),
                  plan.orders(),
                  plan.expandedOrders(),
                  plan.outerRingOrders(),
                  plan.couriers(),
                  config.grouping() == null ? plan.candidates() : cellCandidates,
                  survived ? selection.status() : "NO_GROUP_CANDIDATE",
                  survived ? solveMs : 0,
                  null);
      outcomes.add(
          new Outcome(
              proposal,
              accepted.getOrDefault(plan.cell(), List.of()),
              conflicts.getOrDefault(plan.cell(), 0)));
      if (survived) solveMs = 0;
    }
    return outcomes;
  }

  private record RouteMeasure(boolean optimal, int orders, long cost) {}

  private record RouteSelection(
      String status, double solveMs, MatchingResult<Integer, Integer, Integer> result) {}

  private record CourierGroup(int group, int orders, double costPerOrder) {
    CourierGroup better(CourierGroup other) {
      if (orders != other.orders) return orders > other.orders ? this : other;
      return costPerOrder <= other.costPerOrder ? this : other;
    }
  }

  private static MatchPreparationOptions<Integer, Integer> preparation(
      List<Available> couriers, List<Order> orders) {
    var courierIds = new HashSet<Integer>();
    var orderIds = new HashSet<Integer>();
    for (var courier : couriers) courierIds.add(courier.id());
    for (var order : orders) orderIds.add(order.id());
    return preparation(courierIds, orderIds);
  }

  private static MatchPreparationOptions<Integer, Integer> preparation(
      Set<Integer> couriers, Set<Integer> orders) {
    return new MatchPreparationOptions<Integer, Integer>()
        .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
        .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
        .setLeftNodeSelection(NodeSelection.only(couriers))
        .setRightNodeSelection(NodeSelection.only(orders));
  }

  private void addCandidates(
      MatchingSession<Integer, Available, Integer, Order, Integer> session,
      List<Route> candidates) {
    addCandidates(session, candidates, route -> planner.score(route, demand::get));
  }

  private void addCandidates(
      MatchingSession<Integer, Available, Integer, Order, Integer> session,
      List<Route> candidates,
      ToLongFunction<Route> cost) {
    for (int id = 0; id < candidates.size(); id++) {
      var route = candidates.get(id);
      session.addAssignmentCandidate(
          new AssignmentCandidate<>(
              id, Set.of(route.courier()), Set.copyOf(route.orders()), cost.applyAsLong(route)));
    }
  }

  private MatchingSolveResult<Integer, Integer, Integer> solve(
      MatchingSession<Integer, Available, Integer, Order, Integer> session) {
    var options =
        new SolveOptions()
            .setAlgorithm(config.solver())
            .setObjective(
                config.solver() == AlgorithmPolicy.HOPCROFT_KARP
                    ? ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE
                    : ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST)
            .setTimeLimit(Duration.ofMillis(config.limitMs()));
    long started = System.nanoTime();
    try {
      return session.solve(options);
    } finally {
      solveNanos.add(System.nanoTime() - started);
    }
  }

  private List<Order> ordersFor(Cell cell, double now) {
    int limit =
        config.grouping() == null
            ? BarcelonaRoutes.ORDER_LIMIT
            : Math.min(BarcelonaRoutes.ORDER_LIMIT, config.grouping().orderLimit());
    var orderPriority =
        Comparator.<Order, Boolean>comparing(order -> order.ready() > now)
            .thenComparingInt(Order::appears)
            .thenComparingInt(Order::id);
    if (config.latestPickupPriority()) {
      orderPriority =
          Comparator.comparingLong(planner::latestPickupStart).thenComparing(orderPriority);
    }
    var selected =
        new ArrayList<>(
            pending.get(cell.id()).stream()
                .filter(order -> withinDeadline(order, now))
                .sorted(orderPriority)
                .limit(limit)
                .toList());
    boolean localOnly = config.grouping() != null && config.grouping().synergy().measured();
    if (!localOnly && selected.size() < limit) {
      cell.neighbors().stream()
          .filter(id -> id != cell.id())
          .filter(
              id ->
                  config.grouping() != null
                      || config.crossZoneOrders()
                      || map.cell(id).zone() == cell.zone())
          .map(pending::get)
          .filter(java.util.Objects::nonNull)
          .flatMap(ArrayDeque::stream)
          .filter(order -> withinDeadline(order, now))
          .sorted(orderPriority)
          .limit(limit - selected.size())
          .forEach(selected::add);
    }
    return selected;
  }

  private boolean withinDeadline(Order order, double now) {
    return !config.requireOnTime()
        || now < order.appears() + BarcelonaRoutes.SERVICE_TARGET_SECONDS;
  }

  private static Outcome claim(Proposal proposal) {
    var accepted = new ArrayList<Route>();
    int conflicts = 0;
    var result = proposal.result();
    if (result != null) {
      for (int id : result.selectedAssignmentCounts().keySet()) {
        if (result.consume(id)) accepted.add(proposal.candidates().get(id));
        else conflicts++;
      }
    }
    return new Outcome(proposal, accepted, conflicts);
  }

  private void apply(Outcome outcome, double now, long round) {
    var proposal = outcome.proposal();
    var references = capture == null ? null : new ArrayList<Integer>();
    for (var route : outcome.accepted()) {
      if (!busy.add(route.courier()) || free.remove(route.courier()) == null) {
        throw new IllegalStateException("Duplicate active courier " + route.courier());
      }
      lastAssignment = now;
      if (capture != null) {
        references.add(capture.routes().size());
        capture.routes().add(route);
      }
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
    if (capture == null) return;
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

  private static void planPeakShifts(List<Profile> profiles) {
    int hour = 3600;
    var originals = List.copyOf(profiles);
    var staffing = new int[ORDER_WEIGHTS.length];
    long totalSeconds = 0;
    for (var profile : originals) {
      totalSeconds += profile.end() - profile.start();
      for (int h = 0; h < staffing.length; h++) {
        staffing[h] += shiftCoverage(profile.start(), profile.end(), h);
      }
    }
    var target = new double[staffing.length];
    double secondsPerDemandUnit = (double) totalSeconds / IntStream.of(ORDER_WEIGHTS).sum();
    for (int h = 0; h < target.length; h++) {
      int previous = ORDER_WEIGHTS[(h + target.length - 1) % target.length];
      target[h] = (2 * ORDER_WEIGHTS[h] + previous) * secondsPerDemandUnit / 3;
    }
    for (int pass = 0; pass < 4; pass++) {
      for (var original : originals) {
        if (original.start() == 0) continue;
        var current = profiles.get(original.id());
        int duration = original.end() - original.start();
        int best = current.start();
        double bestScore = shiftScore(staffing, target, current, best);
        int earliest = Math.max(0, original.start() - 3 * hour);
        int latest = Math.min(DAY - duration, original.start() + 3 * hour);
        for (int start = earliest; start <= latest; start += hour / 2) {
          double score = shiftScore(staffing, target, current, start);
          if (score < bestScore) {
            bestScore = score;
            best = start;
          }
        }
        if (best == current.start()) continue;
        for (int h = 0; h < staffing.length; h++) {
          staffing[h] +=
              shiftCoverage(best, best + duration, h)
                  - shiftCoverage(current.start(), current.end(), h);
        }
        profiles.set(
            current.id(),
            new Profile(
                current.id(),
                best,
                best + duration,
                current.startCell(),
                current.zone(),
                current.origin(),
                current.speedKmh()));
      }
    }
  }

  private static double shiftScore(int[] staffing, double[] target, Profile current, int start) {
    int end = start + current.end() - current.start();
    double score = 0;
    for (int h = 0; h < staffing.length; h++) {
      double difference =
          staffing[h]
              - target[h]
              + shiftCoverage(start, end, h)
              - shiftCoverage(current.start(), current.end(), h);
      score += difference * difference;
    }
    return score;
  }

  private static int shiftCoverage(int start, int end, int hour) {
    return Math.max(0, Math.min(end, (hour + 1) * 3600) - Math.max(start, hour * 3600));
  }

  private Profile profile(int id, SplittableRandom random) {
    int segment = random.nextInt(100);
    int start;
    int end;
    if (segment < 3) {
      start = 0;
      end = 7 * 3600;
    } else if (segment < 15) {
      start = 7 * 3600;
      end = 14 * 3600;
    } else if (segment < 45) {
      start = 11 * 3600;
      end = 17 * 3600;
    } else if (segment < 58) {
      start = 14 * 3600;
      end = 21 * 3600;
    } else {
      start = 17 * 3600;
      end = DAY;
    }
    int offset = random.nextInt(0, 45 * 60);
    return profileAt(id, start + (start == 0 ? 0 : offset), Math.min(DAY, end + offset), random);
  }

  private Profile exampleProfile(int id, SplittableRandom random) {
    int shift = weightedIndex(EXAMPLE_SHIFT_SHARES, random);
    int start = EXAMPLE_START + shift * 3 * 3600 + random.nextInt(30 * 60);
    return profileAt(id, start, start + EXAMPLE_SHIFT_SECONDS, random);
  }

  private Profile profileAt(int id, int start, int end, SplittableRandom random) {
    var cell = map.pickup(random);
    int speed =
        switch (random.nextInt(3)) {
          case 0 -> 14;
          case 1 -> 19;
          default -> 24;
        };
    return new Profile(id, start, end, cell.id(), cell.zone(), cell.sample(random), speed);
  }

  private Order order(int id, SplittableRandom random) {
    int hour = weightedIndex(ORDER_WEIGHTS, random);
    int time = hour * 3600 + random.nextInt(3600);
    var pickup = map.pickup(random);
    var destination = map.dropOff(pickup, random);
    return new Order(
        id,
        time,
        time + random.nextInt(MIN_PREPARATION_SECONDS, MAX_PREPARATION_SECONDS + 1),
        pickup.id(),
        pickup.zone(),
        pickup.sample(random),
        destination.id(),
        destination.zone(),
        destination.sample(random));
  }

  private static int weightedIndex(int[] weights, SplittableRandom random) {
    int slot = random.nextInt(IntStream.of(weights).sum());
    int index = 0;
    while (slot >= weights[index]) {
      slot -= weights[index];
      index++;
    }
    return index;
  }

  record Config(
      int orders,
      int couriers,
      int workers,
      int maxOrders,
      int expandBeforeReadySeconds,
      int limitMs,
      long seed,
      AlgorithmPolicy solver,
      Path output,
      int pickupWaitSeconds,
      boolean requireOnTime,
      int roundMs,
      boolean onTimeCost,
      boolean outerRingWhenReady,
      boolean latestPickupPriority,
      boolean crossZoneOrders,
      boolean peakStaffing,
      boolean jointDispatch,
      BarcelonaGrouping.Options grouping) {
    Config(
        int orders,
        int couriers,
        int workers,
        int maxOrders,
        int expandBeforeReadySeconds,
        int limitMs,
        long seed,
        AlgorithmPolicy solver,
        Path output) {
      this(
          orders,
          couriers,
          workers,
          maxOrders,
          expandBeforeReadySeconds,
          limitMs,
          seed,
          solver,
          output,
          BarcelonaRoutes.MAX_PICKUP_WAIT_SECONDS,
          false,
          0,
          false,
          false,
          false,
          false,
          false,
          false,
          null);
    }

    static Config parseExample(String[] args) {
      var options = new ArrayList<>(List.of(args));
      Map.of(
              "solver", "CP_SAT",
              "couriers", "800",
              "pickup-wait-seconds", "300",
              "on-time-cost", "true")
          .forEach(
              (key, value) -> {
                String prefix = "--" + key + "=";
                if (options.stream().noneMatch(option -> option.startsWith(prefix))) {
                  options.add(prefix + value);
                }
              });
      return parse(options.toArray(String[]::new));
    }

    static Config parse(String[] args) {
      var settings = new LinkedHashMap<String, String>();
      for (var arg : args) {
        var parts = arg.split("=", 2);
        if (parts.length != 2
            || !parts[0].startsWith("--")
            || settings.putIfAbsent(parts[0].substring(2), parts[1]) != null) {
          throw new IllegalArgumentException("Expected unique --option=value: " + arg);
        }
      }
      int orders = positive(settings, "orders", 12_000);
      int couriers = positive(settings, "couriers", 500);
      int workers = positive(settings, "workers", DEFAULT_WORKERS);
      if (workers > BarcelonaMap.MAX_WORKERS) {
        throw new IllegalArgumentException(
            "--workers must be between 1 and " + BarcelonaMap.MAX_WORKERS);
      }
      var solver =
          AlgorithmPolicy.valueOf(take(settings, "solver", "SCIP").toUpperCase(Locale.ROOT));
      boolean supportsPooledRoutes =
          solver.bundledCapabilities().contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS);
      int max = positive(settings, "max-orders", supportsPooledRoutes ? 3 : 1);
      int expandBeforeReady = positive(settings, "expand-before-ready-seconds", 300);
      int pickupWait =
          nonnegative(settings, "pickup-wait-seconds", BarcelonaRoutes.MAX_PICKUP_WAIT_SECONDS);
      int roundMs = nonnegative(settings, "round-ms", 0);
      boolean requireOnTime = flag(settings, "require-on-time");
      boolean onTimeCost = flag(settings, "on-time-cost");
      boolean outerRingWhenReady = flag(settings, "outer-ring-when-ready");
      boolean latestPickupPriority = flag(settings, "latest-pickup-priority");
      boolean crossZoneOrders = flag(settings, "cross-zone-orders");
      boolean peakStaffing = flag(settings, "peak-staffing");
      boolean jointDispatch = flag(settings, "joint-dispatch");
      if (jointDispatch && roundMs == 0) {
        throw new IllegalArgumentException("--joint-dispatch requires a positive --round-ms");
      }
      String synergy = take(settings, "synergy", jointDispatch ? "off" : "measured");
      BarcelonaGrouping.Options grouping = null;
      if (!synergy.equals("off")) {
        if (jointDispatch)
          throw new IllegalArgumentException("Choose either --synergy or --joint-dispatch");
        grouping =
            new BarcelonaGrouping.Options(
                BarcelonaGrouping.Synergy.valueOf(
                    synergy.replace('-', '_').toUpperCase(Locale.ROOT)),
                positive(settings, "group-orders", 24),
                positive(settings, "group-routes", 240));
      }
      int limit = positive(settings, "limit-ms", 100);
      long seed = Long.parseLong(take(settings, "seed", "0"));
      var output = Path.of(take(settings, "output", "build/reports/replay/barcelona.json"));
      if (!output.toString().endsWith(".json") && !output.toString().endsWith(".json.gz")) {
        throw new IllegalArgumentException("--output must end in .json or .json.gz");
      }
      if (!settings.isEmpty())
        throw new IllegalArgumentException("Unknown options: " + settings.keySet());
      if (max > BarcelonaRoutes.MAX_ROUTE_ORDERS) {
        throw new IllegalArgumentException(
            "Routes can carry up to " + BarcelonaRoutes.MAX_ROUTE_ORDERS + " orders");
      }
      if (max > 1 && !supportsPooledRoutes) {
        throw new IllegalArgumentException("Pooled routes require SCIP, CP_SAT, or HIGHS");
      }
      return new Config(
          orders,
          couriers,
          workers,
          max,
          expandBeforeReady,
          limit,
          seed,
          solver,
          output,
          pickupWait,
          requireOnTime,
          roundMs,
          onTimeCost,
          outerRingWhenReady,
          latestPickupPriority,
          crossZoneOrders,
          peakStaffing,
          jointDispatch,
          grouping);
    }

    private static boolean flag(Map<String, String> settings, String key) {
      return switch (take(settings, key, "false")) {
        case "true" -> true;
        case "false" -> false;
        default -> throw new IllegalArgumentException("--" + key + " must be true or false");
      };
    }

    private static String take(Map<String, String> settings, String key, String fallback) {
      var value = settings.remove(key);
      return value == null ? fallback : value;
    }

    private static int positive(Map<String, String> settings, String key, int fallback) {
      int value = Integer.parseInt(take(settings, key, Integer.toString(fallback)));
      if (value < 1) throw new IllegalArgumentException(key + " must be positive");
      return value;
    }

    private static int nonnegative(Map<String, String> settings, String key, int fallback) {
      int value = Integer.parseInt(take(settings, key, Integer.toString(fallback)));
      if (value < 0) throw new IllegalArgumentException(key + " cannot be negative");
      return value;
    }
  }

  record Profile(int id, int start, int end, long startCell, int zone, Point origin, int speedKmh) {
    Profile withHours(int start, int end) {
      return new Profile(id, start, end, startCell, zone, origin, speedKmh);
    }
  }

  private record Proposal(
      Cell cell,
      List<Order> orders,
      int expandedOrders,
      int outerRingOrders,
      int couriers,
      List<Route> candidates,
      String status,
      double solveMs,
      MatchingResult<Integer, Integer, Integer> result) {}

  private record Outcome(Proposal proposal, List<Route> accepted, int conflicts) {}

  record DayResult(int assigned, int pending, double wallSeconds) {}

  private record Capture(List<Route> routes, List<Dispatch> dispatches) {}

  record Completion(Recording recording, int completedOrders, long reserveReturnSeconds) {}

  private record ReserveReturn(double at, int courier) {}

  private record RecordedCell(String id, int zone, Point point, List<Point> boundary) {}

  record Dispatch(
      double at,
      long round,
      int worker,
      String cell,
      int orders,
      int expandedOrders,
      int outerRingOrders,
      int couriers,
      int candidates,
      String status,
      double solveMs,
      List<Integer> routes,
      int conflicts) {
    // Checks without couriers omit their empty solver fields to keep the replay small.
    JsonArray compactCourierCheck() {
      var check = new JsonArray(7);
      check.add(at);
      check.add(round);
      check.add(worker);
      check.add(cell);
      check.add(orders);
      check.add(expandedOrders);
      check.add(outerRingOrders);
      return check;
    }
  }

  record Recording(
      int version,
      String solver,
      int minRoundMillis,
      int maxOrders,
      int expandBeforeReadySeconds,
      int pickupWaitSeconds,
      boolean requireOnTime,
      boolean onTimeCost,
      boolean outerRingWhenReady,
      boolean latestPickupPriority,
      boolean crossZoneOrders,
      boolean peakStaffing,
      boolean jointDispatch,
      BarcelonaGrouping.Options grouping,
      String seed,
      int dayStart,
      double duration,
      int acceptedOrders,
      int pendingOrders,
      int territoryResolution,
      int cellResolution,
      int urbanSamples,
      int coveredSamples,
      double wallSeconds,
      double solverSeconds,
      List<BarcelonaMap.Territory> territories,
      List<RecordedCell> cells,
      List<Profile> couriers,
      List<Order> orders,
      List<Route> routes,
      List<Dispatch> dispatches) {}
}
