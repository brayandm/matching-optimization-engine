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
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.stream.IntStream;

final class BarcelonaDay {
  static final int DAY = 24 * 3600;
  static final int DEFAULT_WORKERS = 8;
  private static final int[] DEMAND = {
    9, 6, 3, 2, 1, 1, 4, 9, 16, 20, 26, 34, 58, 95, 106, 75, 43, 35, 44, 60, 111, 130, 99, 50
  };
  private static final NodeOptions UNIT_CAPACITY = new NodeOptions();
  private static final int PRIORITY_PER_SECOND = 1;
  private static final int READY_PRIORITY_BONUS = 5_000;
  private static final int MIN_PREPARATION_SECONDS = 5 * 60;
  private static final int MAX_PREPARATION_SECONDS = 30 * 60;
  private final BarcelonaMap map;
  private final Config config;
  private final BarcelonaRoutes planner;
  private final MatchingEngine<Integer, Available, Integer, Order, Integer> engine =
      new MatchingEngine<>(v -> v, v -> v);
  private final List<Profile> fleet;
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
  private final List<Route> routes = new ArrayList<>();
  private final List<Dispatch> dispatches = new ArrayList<>();
  private final Set<Integer> claimedOrders = new HashSet<>();

  BarcelonaDay(Config config) throws IOException {
    this(config, new BarcelonaMap(config.workers()), 0, false, BarcelonaMap.StreetGrid.EIXAMPLE);
  }

  BarcelonaDay(Config config, BarcelonaMap map, int reservePerCell) {
    this(config, map, reservePerCell, false);
  }

  BarcelonaDay(Config config, BarcelonaMap map, int reservePerCell, boolean preferOnTime) {
    this(config, map, reservePerCell, preferOnTime, BarcelonaMap.StreetGrid.REGIONAL);
  }

  private BarcelonaDay(
      Config config,
      BarcelonaMap map,
      int reservePerCell,
      boolean preferOnTime,
      BarcelonaMap.StreetGrid grid) {
    this.map = map;
    this.config = config;
    planner =
        new BarcelonaRoutes(
            config.seed(), preferOnTime, grid, config.pickupWaitSeconds(), config.requireOnTime());
    engine.createLeftHashIndex("cell", Available::cell);
    engine.createRightHashIndex("cell", Order::cell);
    var random = new SplittableRandom(config.seed());
    var courierRandom = random.split();
    var profiles = new ArrayList<Profile>();
    for (int id = 0; id < config.couriers(); id++) profiles.add(profile(id, courierRandom));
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
    var config = Config.parse(args);
    var recording = new BarcelonaDay(config).run();
    var output = config.output().toAbsolutePath().normalize();
    Files.createDirectories(output.getParent());
    var defaultJson = new Gson();
    JsonSerializer<Dispatch> dispatchJson =
        (dispatch, type, context) ->
            dispatch.status().equals("NO_NEARBY_COURIER")
                ? dispatch.compactCourierCheck()
                : defaultJson.toJsonTree(dispatch);
    var json = new GsonBuilder().registerTypeAdapter(Dispatch.class, dispatchJson).create();
    try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {
      json.toJson(recording, writer);
      writer.newLine();
    }
    System.out.printf(
        Locale.ROOT,
        "%s · %,d orders · %,d claimed · %,d pending · %,d pooled routes · %.2f s%n",
        output,
        recording.orders().size(),
        recording.acceptedOrders(),
        recording.pendingOrders(),
        recording.routes().stream().filter(route -> route.orders().size() > 1).count(),
        recording.wallSeconds());
  }

  Recording run() throws Exception {
    return run(config.roundMs(), false);
  }

  Completion runToCompletion(int fixedRoundMillis) throws Exception {
    var recording = run(fixedRoundMillis, true);
    if (completedOrders != demand.size() || recording.pendingOrders() != 0) {
      throw new IllegalStateException("The benchmark must complete every order");
    }
    return new Completion(recording, completedOrders, reserveReturnSeconds);
  }

  private Recording run(int fixedRoundMillis, boolean closeOut) throws Exception {
    var logins =
        new ArrayDeque<>(fleet.stream().sorted(Comparator.comparingInt(Profile::start)).toList());
    var logouts =
        new ArrayDeque<>(fleet.stream().sorted(Comparator.comparingInt(Profile::end)).toList());
    var arrivals =
        new ArrayDeque<>(demand.stream().sorted(Comparator.comparingInt(Order::appears)).toList());
    var preparing =
        new PriorityQueue<Order>(Comparator.comparingInt(Order::ready).thenComparingInt(Order::id));
    var workers =
        IntStream.range(0, config.workers())
            .mapToObj(
                id ->
                    Executors.newSingleThreadExecutor(r -> new Thread(r, "territory-" + (id + 1))))
            .toList();
    boolean fixedClock = fixedRoundMillis > 0;
    var cellPasses =
        IntStream.range(0, config.workers())
            .mapToObj(zone -> new CellPass(map.rotation(zone)))
            .toList();
    var stalledCells = new HashSet<Long>();
    long wakeAt = Long.MAX_VALUE;
    long started = System.nanoTime();
    try {
      long nowMillis = 0;
      for (long round = 0;
          nowMillis < DAY * 1_000L
              || (closeOut && (!arrivals.isEmpty() || !pending.isEmpty() || !finishing.isEmpty()));
          round++) {
        double now = nowMillis / 1_000.0;
        if (nowMillis >= wakeAt) {
          stalledCells.clear();
          wakeAt = Long.MAX_VALUE;
        }
        releaseCouriers(now);
        if (closeOut && !pending.isEmpty() && now - Math.max(DAY, lastAssignment) > 3 * 3600) {
          throw new IllegalStateException("No assignment during three hours of reserve dispatch");
        }
        while (!logouts.isEmpty() && logouts.peek().end() <= now) logout(logouts.remove().id());
        while (!logins.isEmpty() && logins.peek().start() <= now) {
          var profile = logins.remove();
          if (profile.end() > now) login(profile, profile.startCell(), profile.origin());
        }
        while (!arrivals.isEmpty() && arrivals.peek().appears() <= now) {
          var order = arrivals.remove();
          boolean ready = order.ready() <= now;
          engine.addRightNode(order.id(), order, orderNodeOptions(order.appears(), ready));
          if (!ready) preparing.add(order);
          enqueue(order);
        }

        while (!preparing.isEmpty() && preparing.peek().ready() <= now) {
          var order = preparing.remove();
          if (!claimedOrders.contains(order.id())) {
            // Previous round sessions are closed, so the node can be refreshed safely.
            engine.deleteRightNode(order.id());
            engine.addRightNode(order.id(), order, orderNodeOptions(order.appears(), true));
          }
        }

        int previousDispatches = dispatches.size();
        int previousRoutes = routes.size();
        long start = System.nanoTime();
        if (!pending.isEmpty() && (!fixedClock || !free.isEmpty())) {
          dispatch(workers, now, round, fixedClock, stalledCells, cellPasses);
        }
        if (fixedClock) {
          nowMillis += fixedRoundMillis;
        } else if (dispatches.size() > previousDispatches) {
          if (routes.size() > previousRoutes) {
            stalledCells.clear();
          } else {
            // Try the remaining cells before reconsidering a failed batch on the next event.
            wakeAt = nextReplayEvent(now, logins, logouts, arrivals, preparing);
          }
          nowMillis += roundDurationMillis(System.nanoTime() - start);
        } else {
          nowMillis = nextReplayEvent(now, logins, logouts, arrivals, preparing);
          stalledCells.clear();
          wakeAt = Long.MAX_VALUE;
        }
      }
    } finally {
      workers.forEach(ExecutorService::close);
    }
    // Include orders arriving between the last inspection and closing time.
    arrivals.forEach(this::enqueue);
    int pendingOrders = pending.values().stream().mapToInt(ArrayDeque::size).sum();
    if (claimedOrders.size() + pendingOrders != demand.size()) {
      throw new IllegalStateException("Orders must be either claimed or pending");
    }
    double duration = routes.stream().mapToDouble(Route::finished).max().orElse(DAY);
    var cells =
        map.cells().stream()
            .map(
                cell ->
                    new RecordedCell(
                        Long.toHexString(cell.id()), cell.zone(), cell.point(), cell.boundary()))
            .toList();
    return new Recording(
        9,
        config.solver().name(),
        fixedRoundMillis,
        config.maxOrders(),
        config.expandBeforeReadySeconds(),
        config.pickupWaitSeconds(),
        config.requireOnTime(),
        Long.toString(config.seed()),
        Math.max(DAY, duration),
        claimedOrders.size(),
        pendingOrders,
        BarcelonaMap.TERRITORY_RESOLUTION,
        BarcelonaMap.RESOLUTION,
        map.urbanSamples(),
        map.coveredSamples(),
        (System.nanoTime() - started) / 1e9,
        map.territories(),
        cells,
        fleet,
        demand,
        routes,
        dispatches);
  }

  static long roundDurationMillis(long elapsedNanos) {
    return Math.max(1, Math.ceilDiv(elapsedNanos, 1_000_000));
  }

  private long nextReplayEvent(
      double now,
      ArrayDeque<Profile> logins,
      ArrayDeque<Profile> logouts,
      ArrayDeque<Order> arrivals,
      PriorityQueue<Order> preparing) {
    double next = DAY;
    if (!logins.isEmpty()) next = Math.min(next, logins.peek().start());
    if (!logouts.isEmpty()) next = Math.min(next, logouts.peek().end());
    if (!arrivals.isEmpty()) next = Math.min(next, arrivals.peek().appears());
    if (!finishing.isEmpty()) next = Math.min(next, finishing.peek().finished());
    for (var order : preparing) {
      if (claimedOrders.contains(order.id())) continue;
      int ready = order.ready();
      next = Math.min(next, ready);
      int expandAt = ready - config.expandBeforeReadySeconds();
      if (expandAt > now) next = Math.min(next, expandAt);
      int pickupWaitAt = ready - config.pickupWaitSeconds();
      if (pickupWaitAt > now) next = Math.min(next, pickupWaitAt);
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
    // The earliest-ready order has the widest search, which contains all other orders' cells.
    int ready =
        pending.get(cell.id()).stream()
            .filter(order -> withinDeadline(order, now))
            .mapToInt(Order::ready)
            .min()
            .orElseThrow();
    int radius = searchRadius(cell, ready, now, config.expandBeforeReadySeconds(), availableCells);
    return cellsWithin(cell, radius).stream().anyMatch(availableCells::contains);
  }

  private void dispatch(
      List<ExecutorService> workers,
      double now,
      long round,
      boolean fixedClock,
      Set<Long> stalledCells,
      List<CellPass> cellPasses)
      throws Exception {
    var availableCells = new HashSet<Long>();
    free.values().forEach(courier -> availableCells.add(courier.cell()));
    var opened =
        new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
    try {
      var proposed = new ArrayList<Future<Proposal>>();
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
                    candidate ->
                        !stalledCells.contains(candidate.id())
                            && (!fixedClock || hasNearbyCourier(candidate, now, availableCells)));
        if (cell != null) {
          proposed.add(workers.get(zone).submit(() -> propose(cell, now, availableCells, opened)));
        }
      }
      var plans = new ArrayList<Proposal>();
      for (var future : proposed) plans.add(future.get());
      if (fixedClock) {
        for (var proposal : plans) apply(claim(proposal), now, round);
        return;
      }
      var attempts = new ArrayList<Future<Outcome>>();
      for (var proposal : plans) {
        attempts.add(workers.get(proposal.cell().zone()).submit(() -> claim(proposal)));
      }
      int beforeClaims = routes.size();
      for (var attempt : attempts) apply(attempt.get(), now, round);
      if (routes.size() == beforeClaims) {
        for (var plan : plans) stalledCells.add(plan.cell().id());
      }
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
    var cellsByOrder = new HashMap<Integer, Set<Long>>();
    var lookupCells = new HashSet<Long>();
    int expandedOrders = 0;
    int outerRingOrders = 0;
    for (var order : orders) {
      var pickup = map.cell(order.cell());
      int radius =
          searchRadius(
              pickup, order.ready(), now, config.expandBeforeReadySeconds(), availableCells);
      var allowed = Set.copyOf(cellsWithin(pickup, radius));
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
    if (couriers.isEmpty()) {
      return new Proposal(
          cell,
          orders.size(),
          expandedOrders,
          outerRingOrders,
          0,
          List.of(),
          "NO_NEARBY_COURIER",
          0,
          null);
    }
    var candidates =
        planner.candidates(
            orders,
            couriers,
            now,
            config.maxOrders(),
            (courier, order) -> cellsByOrder.get(order.id()).contains(courier.cell()));
    if (candidates.isEmpty()) {
      return new Proposal(
          cell,
          orders.size(),
          expandedOrders,
          outerRingOrders,
          couriers.size(),
          candidates,
          "NO_FEASIBLE_ROUTE",
          0,
          null);
    }
    var session = engine.createMatchingSession(preparation(couriers, orders));
    opened.add(session);
    addCandidates(session, candidates);
    long start = System.nanoTime();
    var solved = solve(session);
    return new Proposal(
        cell,
        orders.size(),
        expandedOrders,
        outerRingOrders,
        couriers.size(),
        candidates,
        solved.status().name(),
        (System.nanoTime() - start) / 1e6,
        solved.result().orElse(null));
  }

  private static MatchPreparationOptions<Integer, Integer> preparation(
      List<Available> couriers, List<Order> orders) {
    return new MatchPreparationOptions<Integer, Integer>()
        .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
        .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
        .setLeftNodeSelection(
            NodeSelection.only(
                couriers.stream().map(Available::id).collect(java.util.stream.Collectors.toSet())))
        .setRightNodeSelection(
            NodeSelection.only(
                orders.stream().map(Order::id).collect(java.util.stream.Collectors.toSet())));
  }

  private void addCandidates(
      MatchingSession<Integer, Available, Integer, Order, Integer> session,
      List<Route> candidates) {
    for (int id = 0; id < candidates.size(); id++) {
      var route = candidates.get(id);
      session.addAssignmentCandidate(
          new AssignmentCandidate<>(
              id,
              Set.of(route.courier()),
              Set.copyOf(route.orders()),
              planner.score(route, demand::get)));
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
    return session.solve(options);
  }

  private List<Order> ordersFor(Cell cell, double now) {
    int limit = BarcelonaRoutes.ORDER_LIMIT;
    var orderPriority =
        Comparator.<Order, Boolean>comparing(order -> order.ready() > now)
            .thenComparingInt(Order::appears)
            .thenComparingInt(Order::id);
    var selected =
        new ArrayList<>(
            pending.get(cell.id()).stream()
                .filter(order -> withinDeadline(order, now))
                .sorted(orderPriority)
                .limit(limit)
                .toList());
    if (selected.size() < limit) {
      cell.neighbors().stream()
          .filter(id -> id != cell.id() && map.cell(id).zone() == cell.zone())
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
    var references = new ArrayList<Integer>();
    for (var route : outcome.accepted()) {
      if (!busy.add(route.courier()) || free.remove(route.courier()) == null) {
        throw new IllegalStateException("Duplicate active courier " + route.courier());
      }
      lastAssignment = now;
      references.add(routes.size());
      routes.add(route);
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
    dispatches.add(
        new Dispatch(
            now,
            round,
            proposal.cell().zone(),
            Long.toHexString(proposal.cell().id()),
            proposal.orders(),
            proposal.expandedOrders(),
            proposal.outerRingOrders(),
            proposal.couriers(),
            proposal.candidates().size(),
            proposal.status(),
            Math.round(proposal.solveMs() * 100) / 100.0,
            references,
            outcome.conflicts()));
  }

  private void releaseCouriers(double now) {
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
      } else if (profile.end() > now) {
        login(profile, demand.get(last.order()).dropOffCell(), last.point());
      }
    }
    while (!returning.isEmpty() && returning.peek().at() <= now) {
      var profile = fleet.get(returning.remove().courier());
      login(profile, profile.startCell(), profile.origin());
    }
  }

  private void login(Profile profile, long cell, Point position) {
    var available = new Available(profile.id(), cell, position, profile.speedKmh());
    engine.addLeftNode(profile.id(), available, UNIT_CAPACITY);
    free.put(profile.id(), available);
  }

  private void logout(int id) {
    if (free.remove(id) != null) engine.deleteLeftNode(id);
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
    var cell = map.pickup(random);
    int speed =
        switch (random.nextInt(3)) {
          case 0 -> 14;
          case 1 -> 19;
          default -> 24;
        };
    return new Profile(
        id,
        start + (start == 0 ? 0 : offset),
        Math.min(DAY, end + offset),
        cell.id(),
        cell.zone(),
        cell.sample(random),
        speed);
  }

  private Order order(int id, SplittableRandom random) {
    int slot = random.nextInt(IntStream.of(DEMAND).sum());
    int hour = 0;
    while (slot >= DEMAND[hour]) slot -= DEMAND[hour++];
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
      int roundMs) {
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
          0);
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
      int max = positive(settings, "max-orders", 3);
      int expandBeforeReady = positive(settings, "expand-before-ready-seconds", 300);
      int pickupWait =
          nonnegative(settings, "pickup-wait-seconds", BarcelonaRoutes.MAX_PICKUP_WAIT_SECONDS);
      int roundMs = nonnegative(settings, "round-ms", 0);
      boolean requireOnTime =
          switch (take(settings, "require-on-time", "false")) {
            case "true" -> true;
            case "false" -> false;
            default ->
                throw new IllegalArgumentException("--require-on-time must be true or false");
          };
      int limit = positive(settings, "limit-ms", 100);
      long seed = Long.parseLong(take(settings, "seed", "4271"));
      var solver =
          AlgorithmPolicy.valueOf(take(settings, "solver", "SCIP").toUpperCase(Locale.ROOT));
      var output = Path.of(take(settings, "output", "build/reports/replay/barcelona.json"));
      if (!output.toString().endsWith(".json")) {
        throw new IllegalArgumentException("--output must end in .json");
      }
      if (!settings.isEmpty())
        throw new IllegalArgumentException("Unknown options: " + settings.keySet());
      if (max > BarcelonaRoutes.MAX_ROUTE_ORDERS) {
        throw new IllegalArgumentException(
            "Routes can carry up to " + BarcelonaRoutes.MAX_ROUTE_ORDERS + " orders");
      }
      if (!solver.bundledCapabilities().contains(Capability.NODE_PRIORITIES)) {
        throw new IllegalArgumentException("The selected solver must support node priorities");
      }
      if (max > 1
          && !solver.bundledCapabilities().contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS)) {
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
          roundMs);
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

  record Profile(
      int id, int start, int end, long startCell, int zone, Point origin, int speedKmh) {}

  private record Proposal(
      Cell cell,
      int orders,
      int expandedOrders,
      int outerRingOrders,
      int couriers,
      List<Route> candidates,
      String status,
      double solveMs,
      MatchingResult<Integer, Integer, Integer> result) {}

  private record Outcome(Proposal proposal, List<Route> accepted, int conflicts) {}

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
      String seed,
      double duration,
      int acceptedOrders,
      int pendingOrders,
      int territoryResolution,
      int cellResolution,
      int urbanSamples,
      int coveredSamples,
      double wallSeconds,
      List<BarcelonaMap.Territory> territories,
      List<RecordedCell> cells,
      List<Profile> couriers,
      List<Order> orders,
      List<Route> routes,
      List<Dispatch> dispatches) {}
}
