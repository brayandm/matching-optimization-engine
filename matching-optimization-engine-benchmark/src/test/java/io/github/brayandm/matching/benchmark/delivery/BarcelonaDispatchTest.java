package io.github.brayandm.matching.benchmark.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BarcelonaDispatchTest {
  @Test
  void expandsSearchAsPickupBecomesReady() throws Exception {
    var map = new BarcelonaMap(8);
    var cell =
        map.cells().stream()
            .filter(item -> item.outerNeighbors().size() > item.expandedNeighbors().size())
            .findFirst()
            .orElseThrow();
    long distant =
        cell.outerNeighbors().stream()
            .filter(id -> !cell.expandedNeighbors().contains(id))
            .findFirst()
            .orElseThrow();
    assertEquals(1, BarcelonaDispatch.searchRadius(cell, 1_000, 699, 300, Set.of(distant)));
    assertEquals(2, BarcelonaDispatch.searchRadius(cell, 1_000, 700, 300, Set.of(distant)));
    assertEquals(2, BarcelonaDispatch.searchRadius(cell, 1_000, 999, 300, Set.of(distant)));
    assertEquals(3, BarcelonaDispatch.searchRadius(cell, 1_000, 1_000, 300, Set.of(distant)));
    assertEquals(
        2, BarcelonaDispatch.searchRadius(cell, 1_000, 1_000, 300, Set.of(cell.id(), distant)));
    assertTrue(
        BarcelonaDispatch.orderNodeOptions(600, true).getPriority()
            > BarcelonaDispatch.orderNodeOptions(0, false).getPriority());
  }

  @Test
  void groupingPrefersHigherOverlapAndCapsTheEntireComponent() throws Exception {
    var cells =
        List.of(
            new Cell(1, 0, null, List.of(1L, 2L), List.of(), List.of(), List.of(), List.of()),
            new Cell(2, 0, null, List.of(1L, 2L, 3L), List.of(), List.of(), List.of(), List.of()),
            new Cell(3, 1, null, List.of(2L, 3L), List.of(), List.of(), List.of(), List.of()));
    var grouping = new BarcelonaGrouping(cells);
    var load = new BarcelonaGrouping.Load(2, 10);
    var loads = Map.of(1L, load, 2L, load, 3L, load);
    var couriers = Map.of(1L, Set.of(1, 2, 3, 4), 2L, Set.of(1, 2), 3L, Set.of(1, 2));
    try (var scoring = Executors.newVirtualThreadPerTaskExecutor()) {
      var orderCap = new BarcelonaGrouping.Options(BarcelonaGrouping.Synergy.OVERLAP, 4, 100);
      var routeCap = new BarcelonaGrouping.Options(BarcelonaGrouping.Synergy.OVERLAP, 10, 20);
      for (var options : List.of(orderCap, routeCap)) {
        var groups = grouping.group(loads, couriers, options, scoring);
        assertEquals(groups.get(2L), groups.get(3L));
        assertNotEquals(groups.get(1L), groups.get(2L));
      }
    }
  }

  @Test
  void measuredSynergyConnectsCouriersAcrossAnEmptyCell() throws Exception {
    var cells =
        List.of(
            new Cell(1, 0, null, List.of(1L, 2L), List.of(), List.of(), List.of(), List.of()),
            new Cell(2, 0, null, List.of(1L, 2L, 3L), List.of(), List.of(), List.of(), List.of()),
            new Cell(3, 1, null, List.of(2L, 3L), List.of(), List.of(), List.of(), List.of()));
    var grouping = new BarcelonaGrouping(cells);
    var load = new BarcelonaGrouping.Load(2, 10);
    var options = new BarcelonaGrouping.Options(BarcelonaGrouping.Synergy.CP_SAT, 4, 21);
    var mixed = new Route(7, null, 0, 80, 0, 0, List.of(1, 3), List.of());
    try (var workers = Executors.newSingleThreadExecutor()) {
      var result =
          grouping.groupByMeasuredGain(
              Map.of(1L, load, 3L, load),
              Map.of(1L, Set.of(7), 3L, Set.of(7)),
              options,
              workers,
              (left, right) -> {
                assertEquals(1L, left.longValue());
                assertEquals(3L, right.longValue());
                return new BarcelonaGrouping.Comparison(
                    BarcelonaGrouping.Gain.from(4, 2, 100, 2, 80), List.of(mixed));
              });
      var groups = result.groups();
      assertEquals(groups.get(1L), groups.get(3L));
      assertNotEquals(groups.get(1L), groups.get(2L));
      assertEquals(List.of(mixed), result.mixedRoutes());
      var capped =
          grouping.groupByMeasuredGain(
              Map.of(1L, load, 3L, load),
              Map.of(1L, Set.of(7), 3L, Set.of(7)),
              new BarcelonaGrouping.Options(BarcelonaGrouping.Synergy.CP_SAT, 4, 20),
              workers,
              (left, right) ->
                  new BarcelonaGrouping.Comparison(
                      new BarcelonaGrouping.Gain(1, 0), List.of(mixed)));
      assertNotEquals(capped.groups().get(1L), capped.groups().get(3L));
      assertTrue(capped.mixedRoutes().isEmpty());
    }
    assertEquals(0.20, BarcelonaGrouping.Gain.from(4, 2, 100, 2, 80).cost());
    assertEquals(0.25, BarcelonaGrouping.Gain.from(4, 2, 100, 3, 120).coverage());
    assertEquals(BarcelonaGrouping.Gain.NONE, BarcelonaGrouping.Gain.from(4, 2, 100, 1, 60));
  }

  @Test
  void binarySynergyTreatsAllCoverageGainsEqually() {
    var coverageGain = new BarcelonaGrouping.Gain(1, 0);
    var costGain = new BarcelonaGrouping.Gain(0, 0.20);
    assertEquals(coverageGain, BarcelonaGrouping.Gain.from(4, 2, 100, 3, 120).withBinaryCoverage());
    assertEquals(coverageGain, BarcelonaGrouping.Gain.from(4, 2, 100, 4, 110).withBinaryCoverage());
    assertEquals(costGain, BarcelonaGrouping.Gain.from(4, 2, 100, 2, 80).withBinaryCoverage());
    assertEquals(
        BarcelonaGrouping.Gain.NONE,
        BarcelonaGrouping.Gain.from(4, 2, 100, 1, 60).withBinaryCoverage());
    assertEquals(
        BarcelonaGrouping.Gain.NONE,
        BarcelonaGrouping.Gain.from(4, 2, 100, 2, 100).withBinaryCoverage());
  }

  @Test
  void measuredDispatchRecordsManualConflictsWithoutDoubleAssignments() throws Exception {
    var config =
        BarcelonaConfig.parse(
            new String[] {
              "--orders=350",
              "--couriers=35",
              "--solver=CP_SAT",
              "--round-ms=10000",
              "--limit-ms=1000",
              "--require-on-time=true",
              "--synergy=cp_sat",
              "--group-orders=1"
            });
    var recording = new BarcelonaDay(config).run();

    assertTrue(recording.acceptedOrders() > 0);
    assertTrue(recording.dispatches().stream().anyMatch(dispatch -> dispatch.conflicts() > 0));
    var lastByCourier = new HashMap<Integer, Double>();
    var orders = new HashSet<Integer>();
    for (var route : recording.routes()) {
      assertTrue(route.started() >= lastByCourier.getOrDefault(route.courier(), 0.0));
      lastByCourier.put(route.courier(), route.finished());
      for (int id : route.orders()) assertTrue(orders.add(id));
    }
    assertEquals(recording.acceptedOrders(), orders.size());
  }

  @ParameterizedTest
  @CsvSource({
    "CP_SAT,overlap",
    "CP_SAT,measured",
    "MIN_COST_MAX_FLOW,measured",
    "HOPCROFT_KARP,measured"
  })
  void groupedDispatchSolvesAcrossHexagonsWithoutDuplicateClaims(
      AlgorithmPolicy solver, String synergy) throws Exception {
    var config =
        BarcelonaConfig.parse(
            new String[] {
              "--orders=120",
              "--couriers=20",
              "--solver=" + solver,
              "--round-ms=10000",
              "--limit-ms=1000",
              "--require-on-time=true",
              "--synergy=" + synergy,
              "--group-orders=8",
              "--group-routes=40"
            });
    var recording = new BarcelonaDay(config).run();

    assertEquals(56, recording.cells().size());
    assertEquals(solver.name(), recording.solver());
    assertTrue(recording.acceptedOrders() > 0);
    if (solver == AlgorithmPolicy.MIN_COST_MAX_FLOW || solver == AlgorithmPolicy.HOPCROFT_KARP) {
      assertTrue(recording.routes().stream().allMatch(route -> route.orders().size() == 1));
    }
    assertTrue(recording.dispatches().stream().allMatch(dispatch -> dispatch.conflicts() == 0));
    var lastByCourier = new HashMap<Integer, Double>();
    var orders = new HashSet<Integer>();
    for (var route : recording.routes()) {
      assertTrue(route.started() >= lastByCourier.getOrDefault(route.courier(), 0.0));
      lastByCourier.put(route.courier(), route.finished());
      for (int id : route.orders()) assertTrue(orders.add(id));
    }
    assertEquals(recording.acceptedOrders(), orders.size());
  }

  @Test
  void jointDispatchClaimsEachOrderOnlyOnceAcrossWorkers() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> BarcelonaConfig.parse(new String[] {"--joint-dispatch=true"}));
    var config =
        BarcelonaConfig.parse(
            new String[] {
              "--orders=120",
              "--couriers=20",
              "--solver=CP_SAT",
              "--round-ms=10000",
              "--limit-ms=1000",
              "--require-on-time=true",
              "--joint-dispatch=true"
            });

    var day = new BarcelonaDay(config).run();

    assertTrue(day.jointDispatch());
    assertTrue(day.acceptedOrders() > 0);
    assertTrue(day.dispatches().stream().allMatch(dispatch -> dispatch.conflicts() == 0));
    var delivered = new HashSet<Integer>();
    for (var route : day.routes()) {
      for (var stop : route.stops()) {
        if (stop.kind().equals("DROP_OFF")) {
          assertTrue(delivered.add(stop.order()));
          assertTrue(
              stop.departure()
                  <= day.orders().get(stop.order()).appears()
                      + BarcelonaRoutes.SERVICE_TARGET_SECONDS);
        }
      }
    }
    assertEquals(day.acceptedOrders(), delivered.size());
  }

  @Test
  void visitsEachEligibleCellOnceBeforeRankingAgain() throws Exception {
    var cells = new BarcelonaMap(1).rotation(0);
    var busiest = cells.get(0);
    var small = cells.get(1);
    var blocked = cells.get(2);
    var emptied = cells.get(3);
    var counts =
        new HashMap<>(Map.of(busiest.id(), 30, small.id(), 5, blocked.id(), 100, emptied.id(), 10));
    var pass = new BarcelonaDispatch.CellPass(cells);
    Predicate<Cell> eligible = cell -> cell != blocked;

    assertEquals(busiest, pass.next(cell -> counts.getOrDefault(cell.id(), 0), eligible));
    counts.put(emptied.id(), 0);
    assertEquals(small, pass.next(cell -> counts.getOrDefault(cell.id(), 0), eligible));
    counts.put(small.id(), 40);
    assertEquals(small, pass.next(cell -> counts.getOrDefault(cell.id(), 0), eligible));
    assertEquals(busiest, pass.next(cell -> counts.getOrDefault(cell.id(), 0), eligible));
    assertNull(pass.next(cell -> 0, eligible));
  }

  @Test
  void prioritizesAnOlderOrderOverACloserNewerOrder() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "courier", new NodeOptions());
    engine.addRightNode(2, "old", BarcelonaDispatch.orderNodeOptions(1_000, false));
    engine.addRightNode(3, "new", BarcelonaDispatch.orderNodeOptions(1_600, false));
    try (var session = engine.createMatchingSession()) {
      session.addAssignmentCandidate(new AssignmentCandidate<>("old", Set.of(1), Set.of(2), 1_000));
      session.addAssignmentCandidate(new AssignmentCandidate<>("new", Set.of(1), Set.of(3), 500));
      var solution =
          session.solve(
              new SolveOptions()
                  .setAlgorithm(AlgorithmPolicy.SCIP)
                  .setObjective(ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST));
      try (var result = solution.result().orElseThrow()) {
        assertEquals(Map.of("old", 1), result.selectedAssignmentCounts());
      }
    }
  }
}
