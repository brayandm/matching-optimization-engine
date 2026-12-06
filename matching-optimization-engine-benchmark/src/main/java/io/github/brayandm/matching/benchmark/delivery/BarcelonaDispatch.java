package io.github.brayandm.matching.benchmark.delivery;

import static io.github.brayandm.matching.benchmark.delivery.BarcelonaDay.DAY;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingResult;
import io.github.brayandm.matching.core.MatchingSession;
import io.github.brayandm.matching.core.MatchingSolveResult;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

final class BarcelonaDispatch {
  private static final NodeOptions UNIT_CAPACITY = new NodeOptions();
  private static final int PRIORITY_PER_SECOND = 1;
  private static final int READY_PRIORITY_BONUS = 5_000;
  static final int URGENT_READY_WAIT_SECONDS = 20 * 60;

  private final BarcelonaMap map;
  private final BarcelonaConfig config;
  private final BarcelonaRoutes planner;
  private final BarcelonaGrouping grouping;
  private final MatchingEngine<Integer, Available, Integer, Order, Integer> engine;
  private final List<Order> demand;
  // The simulator owns these collections. Only the coordinator writes to them between worker
  // stages.
  private final Map<Integer, Available> free;
  private final Map<Long, ArrayDeque<Order>> pending;
  private final int dayStart;
  private final int dayEnd;
  private final OutcomeSink outcomeSink;
  private final LongAdder solveNanos = new LongAdder();

  BarcelonaDispatch(
      BarcelonaMap map,
      BarcelonaConfig config,
      BarcelonaRoutes planner,
      MatchingEngine<Integer, Available, Integer, Order, Integer> engine,
      List<Order> demand,
      Map<Integer, Available> free,
      Map<Long, ArrayDeque<Order>> pending,
      int dayStart,
      int dayEnd,
      OutcomeSink outcomeSink) {
    this.map = map;
    this.config = config;
    this.planner = planner;
    this.grouping = config.grouping() == null ? null : new BarcelonaGrouping(map.cells());
    this.engine = engine;
    this.demand = demand;
    this.free = free;
    this.pending = pending;
    this.dayStart = dayStart;
    this.dayEnd = dayEnd;
    this.outcomeSink = outcomeSink;
  }

  double solverSeconds() {
    return solveNanos.sum() / 1e9;
  }

  @FunctionalInterface
  interface OutcomeSink {
    void accept(Outcome outcome, double now, long round);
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

  void dispatchUrgent(double now, long round) {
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
      outcomeSink.accept(new Outcome(proposal, List.of(route), 0), now, round);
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

  void dispatch(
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
      for (var proposal : plans) outcomeSink.accept(claim(proposal), now, round);
    } finally {
      opened.forEach(MatchingSession::close);
    }
  }

  static NodeOptions orderNodeOptions(int arrival, boolean ready) {
    // At equal coverage, the common offset cancels and the older order has the larger bonus.
    long agePriority = (long) (DAY - arrival) * PRIORITY_PER_SECOND;
    return new NodeOptions().setPriority(agePriority + (ready ? READY_PRIORITY_BONUS : 0));
  }

  NodeOptions nodeOptions(Order order, boolean ready) {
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
    long start = System.nanoTime();
    var solved = solve(session);
    return new Proposal(
        cell,
        orders,
        search.expandedOrders(),
        search.outerRingOrders(),
        couriers.size(),
        candidates,
        solved.status().name(),
        (System.nanoTime() - start) / 1e6,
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
      for (var plan : plans) outcomeSink.accept(claim(plan), now, round);
      return;
    }
    var opened =
        new ConcurrentLinkedQueue<MatchingSession<Integer, Available, Integer, Order, Integer>>();
    try {
      var solution = selectRoutes(List.copyOf(owners.keySet()), opened);
      for (var outcome : claimGroup(plans, owners, solution))
        outcomeSink.accept(outcome, now, round);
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

  void dispatchGroups(ExecutorService workers, ExecutorService scoring, double now, long round)
      throws Exception {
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

    for (var outcome : outcomes) outcomeSink.accept(outcome, now, round);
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
    try (var result = solved.result().orElseThrow()) {
      int orders = 0;
      long cost = 0;
      for (int id : result.selectedAssignmentCounts().keySet()) {
        var route = candidates.get(id);
        orders += route.orders().size();
        if (config.solver() != AlgorithmPolicy.HOPCROFT_KARP) cost += route.cost();
      }
      return new RouteMeasure(true, orders, cost);
    }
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
    long start = System.nanoTime();
    var solved = solve(session);
    return new RouteSelection(
        solved.status().name(), (System.nanoTime() - start) / 1e6, solved.result().orElse(null));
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
    try (var result = selection.result()) {
      if (result != null) {
        for (int id : result.selectedAssignmentCounts().keySet()) {
          var route = candidates.get(id);
          var cell = owners.get(route).cell();
          if (result.consume(id))
            accepted.computeIfAbsent(cell, ignored -> new ArrayList<>()).add(route);
          else conflicts.merge(cell, 1, Integer::sum);
        }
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
    try (var result = proposal.result()) {
      if (result != null) {
        for (int id : result.selectedAssignmentCounts().keySet()) {
          if (result.consume(id)) accepted.add(proposal.candidates().get(id));
          else conflicts++;
        }
      }
    }
    return new Outcome(proposal, accepted, conflicts);
  }

  record Proposal(
      Cell cell,
      List<Order> orders,
      int expandedOrders,
      int outerRingOrders,
      int couriers,
      List<Route> candidates,
      String status,
      double solveMs,
      MatchingResult<Integer, Integer, Integer> result) {}

  record Outcome(Proposal proposal, List<Route> accepted, int conflicts) {}
}
