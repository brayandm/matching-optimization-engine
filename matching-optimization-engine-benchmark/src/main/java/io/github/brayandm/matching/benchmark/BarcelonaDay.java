package io.github.brayandm.matching.benchmark;

import com.google.gson.GsonBuilder;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingResult;
import io.github.brayandm.matching.core.MatchingSession;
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
import java.util.stream.IntStream;

final class BarcelonaDay {
  static final int DAY = 24 * 3600;
  static final int DEFAULT_WORKERS = 8;
  private static final int[] DEMAND = {
    9, 6, 3, 2, 1, 1, 4, 9, 16, 20, 26, 34, 58, 95, 106, 75, 43, 35, 44, 60, 111, 130, 99, 50
  };
  private static final NodeOptions UNIT_CAPACITY = new NodeOptions();
  private static final int PRIORITY_PER_SECOND = 5;
  private static final int MIN_PREPARATION_SECONDS = 180;
  private static final int MAX_PREPARATION_SECONDS = 480;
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
          Comparator.comparingInt(Route::finished).thenComparingInt(Route::courier));
  private final List<Route> routes = new ArrayList<>();
  private final List<Dispatch> dispatches = new ArrayList<>();
  private final List<CellScan> cellScans = new ArrayList<>();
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
    var expansions = new ArrayDeque<Order>();
    var workers =
        IntStream.range(0, config.workers())
            .mapToObj(
                id ->
                    Executors.newSingleThreadExecutor(r -> new Thread(r, "territory-" + (id + 1))))
            .toList();
    long started = System.nanoTime();
    try {
      long round = 0;
      while (true) {
        int now = DAY;
        if (!arrivals.isEmpty()) now = Math.min(now, arrivals.peek().appears());
        if (!logins.isEmpty()) now = Math.min(now, logins.peek().start());
        if (!logouts.isEmpty()) now = Math.min(now, logouts.peek().end());
        if (!finishing.isEmpty()) now = Math.min(now, finishing.peek().finished());
        while (!expansions.isEmpty() && claimedOrders.contains(expansions.peek().id())) {
          expansions.remove();
        }
        if (!expansions.isEmpty()) now = (int) Math.min(now, expansionAt(expansions.peek()));
        if (now == DAY) break;

        boolean workChanged = releaseCouriers(now);
        while (!logouts.isEmpty() && logouts.peek().end() <= now) logout(logouts.remove().id());
        while (!logins.isEmpty() && logins.peek().start() <= now) {
          var profile = logins.remove();
          if (profile.end() > now) {
            login(profile, profile.startCell(), profile.origin());
            workChanged = true;
          }
        }
        while (!arrivals.isEmpty() && arrivals.peek().appears() <= now) {
          var order = arrivals.remove();
          engine.addRightNode(order.id(), order, orderNodeOptions(order.appears()));
          enqueue(order);
          expansions.add(order);
          workChanged = true;
        }
        while (!expansions.isEmpty() && expansionAt(expansions.peek()) <= now) {
          workChanged |= !claimedOrders.contains(expansions.remove().id());
        }
        if (workChanged) round = dispatchUntilIdle(workers, now, round);
      }
    } finally {
      workers.forEach(ExecutorService::close);
    }
    int pendingOrders = pending.values().stream().mapToInt(ArrayDeque::size).sum();
    if (claimedOrders.size() + pendingOrders != demand.size()) {
      throw new IllegalStateException("Orders must be either claimed or pending");
    }
    int duration = routes.stream().mapToInt(Route::finished).max().orElse(DAY);
    var cells =
        map.cells().stream()
            .map(
                cell ->
                    new RecordedCell(
                        Long.toHexString(cell.id()), cell.zone(), cell.point(), cell.boundary()))
            .toList();
    return new Recording(
        5,
        config.solver().name(),
        config.maxOrders(),
        config.expandAfterSeconds(),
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
        cellScans);
  }

  private long dispatchUntilIdle(List<ExecutorService> workers, int now, long round)
      throws Exception {
    if (pending.isEmpty() || free.isEmpty()) return round;
    int cellsPerWorker = map.rotation(0).size();
    int withoutClaims = 0;
    long firstRound = round;
    var endsUs = new ArrayList<Long>();
    long start = System.nanoTime();
    while (!pending.isEmpty() && !free.isEmpty() && withoutClaims < cellsPerWorker) {
      withoutClaims = dispatch(workers, now, round++) ? 0 : withoutClaims + 1;
      long elapsedUs = (System.nanoTime() - start + 999) / 1_000;
      endsUs.add(elapsedUs);
    }
    cellScans.add(new CellScan(now, firstRound, List.copyOf(endsUs)));
    return round;
  }

  private boolean dispatch(List<ExecutorService> workers, int now, long round) throws Exception {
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
            && courierCells(queue.getFirst(), now).stream().anyMatch(availableCells::contains)) {
          proposed.add(workers.get(zone).submit(() -> propose(cell, now, opened)));
        }
      }
      var plans = new ArrayList<Proposal>();
      for (var future : proposed) plans.add(future.get());
      var attempts = new ArrayList<Future<Outcome>>();
      for (var proposal : plans) {
        attempts.add(workers.get(proposal.cell().zone()).submit(() -> claim(proposal)));
      }
      boolean claimed = false;
      for (var attempt : attempts) {
        var outcome = attempt.get();
        apply(outcome, now, round);
        claimed |= !outcome.accepted().isEmpty();
      }
      return claimed;
    } finally {
      opened.forEach(MatchingSession::close);
    }
  }

  static NodeOptions orderNodeOptions(int arrival) {
    // At equal coverage, the common offset cancels and the older order has the larger bonus.
    return new NodeOptions().setPriority((long) (DAY - arrival) * PRIORITY_PER_SECOND);
  }

  private void enqueue(Order order) {
    pending.computeIfAbsent(order.cell(), ignored -> new ArrayDeque<>()).add(order);
  }

  private long expansionAt(Order order) {
    return (long) order.appears() + config.expandAfterSeconds();
  }

  private List<Long> courierCells(Order order, int now) {
    var cell = map.cell(order.cell());
    return now >= expansionAt(order) ? cell.expandedNeighbors() : cell.neighbors();
  }

  private Proposal propose(
      Cell cell,
      int now,
      ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>> opened) {
    var orders = ordersFor(cell);
    var cellsByOrder = new HashMap<Integer, Set<Long>>();
    var lookupCells = new HashSet<Long>();
    int expandedOrders = 0;
    for (var order : orders) {
      var allowed = Set.copyOf(courierCells(order, now));
      cellsByOrder.put(order.id(), allowed);
      lookupCells.addAll(allowed);
      if (now >= expansionAt(order)) expandedOrders++;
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
    var preparation =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
            .setLeftNodeSelection(
                NodeSelection.only(
                    couriers.stream()
                        .map(Available::id)
                        .collect(java.util.stream.Collectors.toSet())))
            .setRightNodeSelection(
                NodeSelection.only(
                    orders.stream().map(Order::id).collect(java.util.stream.Collectors.toSet())));
    var session = engine.createMatchingSession(preparation);
    opened.add(session);
    for (int id = 0; id < candidates.size(); id++) {
      var route = candidates.get(id);
      session.addAssignmentCandidate(
          new AssignmentCandidate<>(
              id, Set.of(route.courier()), Set.copyOf(route.orders()), route.meters()));
    }
    var options =
        new SolveOptions()
            .setAlgorithm(config.solver())
            .setObjective(ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST)
            .setTimeLimit(Duration.ofMillis(config.limitMs()));
    long start = System.nanoTime();
    var solved = session.solve(options);
    return new Proposal(
        cell,
        orders.size(),
        expandedOrders,
        couriers.size(),
        candidates,
        solved.status().name(),
        (System.nanoTime() - start) / 1e6,
        solved.result().orElse(null));
  }

  private List<Order> ordersFor(Cell cell) {
    int limit = BarcelonaRoutes.ORDER_LIMIT;
    var selected = new ArrayList<>(pending.get(cell.id()).stream().limit(limit).toList());
    if (selected.size() < limit) {
      cell.neighbors().stream()
          .filter(id -> id != cell.id() && map.cell(id).zone() == cell.zone())
          .map(pending::get)
          .filter(java.util.Objects::nonNull)
          .flatMap(ArrayDeque::stream)
          .sorted(Comparator.comparingInt(Order::appears).thenComparingInt(Order::id))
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

  private void apply(Outcome outcome, int now, long round) {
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
            proposal.couriers(),
            proposal.candidates().size(),
            proposal.status(),
            Math.round(proposal.solveMs() * 100) / 100.0,
            references,
            outcome.conflicts()));
  }

  private boolean releaseCouriers(int now) {
    boolean released = false;
    while (!finishing.isEmpty() && finishing.peek().finished() <= now) {
      var route = finishing.remove();
      var profile = fleet.get(route.courier());
      busy.remove(route.courier());
      if (profile.end() > now) {
        var last = route.stops().getLast();
        login(profile, demand.get(last.order()).dropOffCell(), last.point());
        released = true;
      }
    }
    return released;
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
      int expandAfterSeconds,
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
      int expandAfter = positive(settings, "expand-after-seconds", 60);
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
      return new Config(orders, couriers, workers, max, expandAfter, limit, seed, solver, output);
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
      int couriers,
      List<Route> candidates,
      String status,
      double solveMs,
      MatchingResult<Integer, Integer, Integer> result) {}

  private record Outcome(Proposal proposal, List<Route> accepted, int conflicts) {}

  private record RecordedCell(String id, int zone, Point point, List<Point> boundary) {}

  record Dispatch(
      int at,
      long round,
      int worker,
      String cell,
      int orders,
      int expandedOrders,
      int couriers,
      int candidates,
      String status,
      double solveMs,
      List<Integer> routes,
      int conflicts) {}

  record CellScan(int at, long firstRound, List<Long> endsUs) {}

  record Recording(
      int version,
      String solver,
      int maxOrders,
      int expandAfterSeconds,
      String seed,
      int duration,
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
      List<CellScan> cellScans) {}
}
