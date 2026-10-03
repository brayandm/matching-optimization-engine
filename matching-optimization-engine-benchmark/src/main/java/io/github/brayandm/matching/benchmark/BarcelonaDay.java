package io.github.brayandm.matching.benchmark;

import com.google.gson.GsonBuilder;
import com.uber.h3core.H3Core;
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
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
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
import java.util.stream.IntStream;

final class BarcelonaDay {
  static final int DAY = 24 * 3600;
  static final int DEFAULT_WORKERS = 8;
  static final int MIN_ROUND_MILLIS = 500;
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
  private Available[] inventoryCouriers;
  private Order[] inventoryOrders;
  private final List<Order> demand;
  private final Map<Integer, Available> free = new HashMap<>();
  private final Map<Long, ArrayDeque<Order>> pending = new HashMap<>();
  private final Set<Integer> busy = new HashSet<>();
  private final PriorityQueue<Route> finishing =
      new PriorityQueue<>(
          Comparator.comparingDouble(Route::finished).thenComparingInt(Route::courier));
  private final List<Route> routes = new ArrayList<>();
  private final List<Dispatch> dispatches = new ArrayList<>();
  private final List<RoundOverrun> roundOverruns = new ArrayList<>();
  private final Set<Integer> claimedOrders = new HashSet<>();

  BarcelonaDay(Config config) throws IOException {
    map = new BarcelonaMap(config.workers());
    this.config = config;
    planner = new BarcelonaRoutes(config.seed());
    engine.createLeftHashIndex("cell", Available::cell);
    engine.createRightHashIndex("cell", Order::cell);
    var random = new SplittableRandom(config.seed());
    var courierRandom = random.split();
    fleet =
        IntStream.range(0, config.couriers()).mapToObj(id -> profile(id, courierRandom)).toList();
    demand = IntStream.range(0, config.orders()).mapToObj(id -> order(id, random)).toList();
  }

  List<Long> loadRegionalInventory(int perSide) throws IOException {
    inventoryCouriers = new Available[perSide];
    inventoryOrders = new Order[perSide];
    var h3 = H3Core.newInstance();
    long center = h3.latLngToCell(41.65, 0.65, BarcelonaMap.RESOLUTION);
    var cells = h3.gridDisk(center, 45).stream().sorted().toList();
    var bounds = cells.stream().map(cell -> InventoryCell.bounds(h3, cell)).toList();
    if (cells.stream().anyMatch(cell -> map.cell(cell) != null)) {
      throw new IllegalStateException("Inventory area overlaps the active dispatch cells");
    }
    var random = new SplittableRandom(config.seed());
    int[] speeds = {14, 19, 24};
    int size = cells.size();
    for (int index = 0; index < perSide; index++) {
      int id = -index - 1;
      var cell = bounds.get(index % size);
      var courier =
          new Available(
              id, cell.id(), cell.sample(h3, random), speeds[random.nextInt(speeds.length)]);
      var order =
          new Order(
              id,
              0,
              random.nextInt(MIN_PREPARATION_SECONDS, MAX_PREPARATION_SECONDS + 1),
              cell.id(),
              -1,
              cell.sample(h3, random),
              cell.id(),
              -1,
              cell.sample(h3, random));
      inventoryCouriers[index] = courier;
      inventoryOrders[index] = order;
      engine.addLeftNode(id, courier, UNIT_CAPACITY);
      engine.addRightNode(id, order, UNIT_CAPACITY);
    }
    return cells;
  }

  double regionalLookupP95Millis(List<Long> cells, int perSide) throws Exception {
    int size = cells.size();
    var elapsed = new long[size];
    try (var workers = Executors.newFixedThreadPool(config.workers())) {
      var jobs = new ArrayList<Future<?>>();
      for (int worker = 0; worker < config.workers(); worker++) {
        int first = worker;
        jobs.add(
            workers.submit(
                () -> {
                  for (int index = first; index < size; index += config.workers()) {
                    var cell = Set.of(cells.get(index));
                    long started = System.nanoTime();
                    int left = engine.findLeftIdsByIndex("cell", cell).size();
                    int right = engine.findRightIdsByIndex("cell", cell).size();
                    elapsed[index] = System.nanoTime() - started;
                    int expected = perSide / size + (index < perSide % size ? 1 : 0);
                    if (left != expected || right != expected) {
                      throw new IllegalStateException("Unexpected inventory per cell");
                    }
                  }
                }));
      }
      for (var job : jobs) job.get();
    }
    java.util.Arrays.sort(elapsed);
    return elapsed[(int) Math.ceil(size * .95) - 1] / 1e6;
  }

  RegionalDispatch dispatchRegionalInventory(List<Long> cells) throws Exception {
    long started = System.nanoTime();
    var results = new ArrayList<CellDispatch>();
    try (var workers = Executors.newFixedThreadPool(config.workers())) {
      var jobs = new ArrayList<Future<List<CellDispatch>>>();
      for (int worker = 0; worker < config.workers(); worker++) {
        int first = worker;
        jobs.add(
            workers.submit(
                () -> {
                  var dispatched = new ArrayList<CellDispatch>();
                  int occupiedCells = Math.min(cells.size(), inventoryOrders.length);
                  for (int index = first; index < occupiedCells; index += config.workers()) {
                    dispatched.add(dispatchInventoryCell(cells.get(index)));
                  }
                  return dispatched;
                }));
      }
      for (var job : jobs) results.addAll(job.get());
    }
    var ordered = results.stream().mapToLong(CellDispatch::nanos).sorted().toArray();
    return new RegionalDispatch(
        (System.nanoTime() - started) / 1e9,
        results.stream().mapToInt(CellDispatch::assigned).sum(),
        results.stream().mapToInt(CellDispatch::pooled).sum(),
        results.stream().mapToInt(CellDispatch::unsolved).sum(),
        ordered[(int) Math.ceil(ordered.length * .95) - 1] / 1e6);
  }

  private CellDispatch dispatchInventoryCell(long cell) {
    long started = System.nanoTime();
    var key = Set.of(cell);
    var couriers =
        new ArrayList<>(
            engine.findLeftIdsByIndex("cell", key).stream()
                .sorted()
                .map(id -> inventoryCouriers[-id - 1])
                .toList());
    var orders =
        engine.findRightIdsByIndex("cell", key).stream()
            .sorted(Comparator.reverseOrder())
            .map(id -> inventoryOrders[-id - 1])
            .toList();
    int assigned = 0;
    int pooled = 0;
    int unsolved = 0;
    for (int first = 0;
        first < orders.size() && !couriers.isEmpty();
        first += BarcelonaRoutes.ORDER_LIMIT) {
      var batch =
          orders.subList(first, Math.min(orders.size(), first + BarcelonaRoutes.ORDER_LIMIT));
      var candidates =
          planner.candidates(
              batch,
              couriers,
              MAX_PREPARATION_SECONDS,
              config.maxOrders(),
              (courier, order) -> true);
      if (candidates.isEmpty()) continue;
      try (var session = engine.createMatchingSession(preparation(couriers, batch))) {
        addCandidates(session, candidates);
        var solved = solve(session);
        if (solved.status() == Status.NOT_SOLVED) {
          unsolved++;
          continue;
        }
        var result =
            solved
                .result()
                .orElseThrow(
                    () -> new IllegalStateException("Inventory solve returned " + solved.status()));
        var usedCouriers = new HashSet<Integer>();
        for (int id : result.selectedAssignmentCounts().keySet()) {
          var route = candidates.get(id);
          if (!result.consume(id) || !usedCouriers.add(route.courier())) {
            throw new IllegalStateException("Conflicting assignment in inventory cell " + cell);
          }
          assigned += route.orders().size();
          if (route.orders().size() > 1) pooled++;
        }
        couriers.removeIf(courier -> usedCouriers.contains(courier.id()));
      }
    }
    return new CellDispatch(assigned, pooled, unsolved, System.nanoTime() - started);
  }

  record RegionalDispatch(
      double wallSeconds, int assigned, int pooled, int unsolved, double cellP95Millis) {}

  private record CellDispatch(int assigned, int pooled, int unsolved, long nanos) {}

  public static void main(String[] args) throws Exception {
    var config = Config.parse(args);
    var recording = new BarcelonaDay(config).run();
    var output = config.output().toAbsolutePath().normalize();
    Files.createDirectories(output.getParent());
    try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {
      new GsonBuilder().setPrettyPrinting().create().toJson(recording, writer);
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
    long started = System.nanoTime();
    try {
      long nowMillis = 0;
      for (long round = 0; nowMillis < DAY * 1_000L; round++) {
        double now = nowMillis / 1_000.0;
        releaseCouriers(now);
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

        long delay = MIN_ROUND_MILLIS;
        if (!pending.isEmpty() && !free.isEmpty()) {
          long start = System.nanoTime();
          dispatch(workers, now, round);
          long elapsed = System.nanoTime() - start;
          delay = roundDurationMillis(elapsed);
        }
        long nextMillis = nowMillis + delay;
        if (delay > MIN_ROUND_MILLIS) {
          roundOverruns.add(new RoundOverrun(nowMillis, nextMillis, round));
        }
        nowMillis = nextMillis;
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
        7,
        config.solver().name(),
        MIN_ROUND_MILLIS,
        config.maxOrders(),
        config.expandBeforeReadySeconds(),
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
        dispatches,
        roundOverruns);
  }

  static long roundDurationMillis(long elapsedNanos) {
    return Math.max(MIN_ROUND_MILLIS, Math.ceilDiv(elapsedNanos, 1_000_000));
  }

  private void dispatch(List<ExecutorService> workers, double now, long round) throws Exception {
    var availableCells = new HashSet<Long>();
    free.values().forEach(courier -> availableCells.add(courier.cell()));
    var opened =
        new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
    try {
      var proposed = new ArrayList<Future<Proposal>>();
      for (int zone = 0; zone < config.workers(); zone++) {
        var rotation = map.rotation(zone);
        var cell = rotation.get((int) (round % rotation.size()));
        var queue = pending.get(cell.id());
        if (queue != null
            && queue.stream()
                .anyMatch(
                    order ->
                        courierCells(order, now, availableCells).stream()
                            .anyMatch(availableCells::contains))) {
          proposed.add(workers.get(zone).submit(() -> propose(cell, now, availableCells, opened)));
        }
      }
      var plans = new ArrayList<Proposal>();
      for (var future : proposed) plans.add(future.get());
      var attempts = new ArrayList<Future<Outcome>>();
      for (var proposal : plans) {
        attempts.add(workers.get(proposal.cell().zone()).submit(() -> claim(proposal)));
      }
      for (var attempt : attempts) apply(attempt.get(), now, round);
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

  private List<Long> courierCells(Order order, double now, Set<Long> availableCells) {
    var cell = map.cell(order.cell());
    return cellsWithin(
        cell,
        searchRadius(cell, order.ready(), now, config.expandBeforeReadySeconds(), availableCells));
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

  private static void addCandidates(
      MatchingSession<Integer, Available, Integer, Order, Integer> session,
      List<Route> candidates) {
    for (int id = 0; id < candidates.size(); id++) {
      var route = candidates.get(id);
      session.addAssignmentCandidate(
          new AssignmentCandidate<>(
              id, Set.of(route.courier()), Set.copyOf(route.orders()), route.cost()));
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
            pending.get(cell.id()).stream().sorted(orderPriority).limit(limit).toList());
    if (selected.size() < limit) {
      cell.neighbors().stream()
          .filter(id -> id != cell.id() && map.cell(id).zone() == cell.zone())
          .map(pending::get)
          .filter(java.util.Objects::nonNull)
          .flatMap(ArrayDeque::stream)
          .sorted(orderPriority)
          .limit(limit - selected.size())
          .forEach(selected::add);
    }
    return selected;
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
      if (profile.end() > now) {
        var last = route.stops().getLast();
        login(profile, demand.get(last.order()).dropOffCell(), last.point());
      }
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
      Path output) {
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
      if (max > 3) throw new IllegalArgumentException("Routes can carry one to three orders");
      if (!solver.bundledCapabilities().contains(Capability.NODE_PRIORITIES)) {
        throw new IllegalArgumentException("The selected solver must support node priorities");
      }
      if (max > 1
          && !solver.bundledCapabilities().contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS)) {
        throw new IllegalArgumentException("Pooled routes require SCIP, CP_SAT, or HIGHS");
      }
      return new Config(
          orders, couriers, workers, max, expandBeforeReady, limit, seed, solver, output);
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

  private record InventoryCell(long id, double south, double north, double west, double east) {
    static InventoryCell bounds(H3Core h3, long id) {
      var boundary = h3.cellToBoundary(id);
      var latitude = boundary.stream().mapToDouble(point -> point.lat).summaryStatistics();
      var longitude = boundary.stream().mapToDouble(point -> point.lng).summaryStatistics();
      return new InventoryCell(
          id, latitude.getMin(), latitude.getMax(), longitude.getMin(), longitude.getMax());
    }

    Point sample(H3Core h3, SplittableRandom random) {
      double lat;
      double lng;
      do {
        lat = random.nextDouble(south, north);
        lng = random.nextDouble(west, east);
      } while (h3.latLngToCell(lat, lng, BarcelonaMap.RESOLUTION) != id);
      return new Point(lat, lng);
    }
  }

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
      int conflicts) {}

  record RoundOverrun(long atMillis, long endsAtMillis, long round) {}

  record Recording(
      int version,
      String solver,
      int minRoundMillis,
      int maxOrders,
      int expandBeforeReadySeconds,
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
      List<Dispatch> dispatches,
      List<RoundOverrun> roundOverruns) {}
}
