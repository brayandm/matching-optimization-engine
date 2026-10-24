package io.github.brayandm.matching.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Stop;
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BarcelonaDayTest {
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
    assertEquals(1, BarcelonaDay.searchRadius(cell, 1_000, 699, 300, Set.of(distant)));
    assertEquals(2, BarcelonaDay.searchRadius(cell, 1_000, 700, 300, Set.of(distant)));
    assertEquals(2, BarcelonaDay.searchRadius(cell, 1_000, 999, 300, Set.of(distant)));
    assertEquals(3, BarcelonaDay.searchRadius(cell, 1_000, 1_000, 300, Set.of(distant)));
    assertEquals(2, BarcelonaDay.searchRadius(cell, 1_000, 1_000, 300, Set.of(cell.id(), distant)));
    assertTrue(
        BarcelonaDay.orderNodeOptions(600, true).getPriority()
            > BarcelonaDay.orderNodeOptions(0, false).getPriority());
  }

  @Test
  void roundsMeasuredWorkUpOnlyToTheReplayClockResolution() {
    assertEquals(1, BarcelonaDay.roundDurationMillis(1));
    assertEquals(4, BarcelonaDay.roundDurationMillis(4_000_000));
    assertEquals(501, BarcelonaDay.roundDurationMillis(500_000_001));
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
    var pass = new BarcelonaDay.CellPass(cells);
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
  void keepsDistancesInMetresAndAddsLargerTravelDelaysAtPeakHours() {
    var from = new Point(41.38, 2.171);
    var to = new Point(41.395, 2.188);
    var planner = new BarcelonaRoutes(9);
    assertEquals(from.manhattan(to), planner.distance(from, to));
    assertEquals(planner.distance(from, to), new BarcelonaRoutes(10).distance(from, to));
    assertEquals(0, planner.distance(from, from));

    // At 18 km/h, the base duration for 1 km is 200 seconds.
    int offPeak = planner.travelSeconds(1_000, 18, 12 * 3_600, 42);
    int peak = planner.travelSeconds(1_000, 18, 13 * 3_600, 42);
    assertTrue(offPeak >= 200 && offPeak <= 220);
    assertTrue(peak >= 230 && peak <= 280);
    assertEquals(peak, new BarcelonaRoutes(9).travelSeconds(1_000, 18, 13 * 3_600, 42));
    assertTrue(planner.travelSeconds(1_000, 24, 13 * 3_600, 42) < peak);
  }

  @Test
  void prioritizesEarlierDeliveryWhenTheClosestCourierIsSlower() {
    var pickup = new Point(41.38, 2.171);
    var dropOff = new Point(41.38, 2.211);
    var order = new Order(0, 0, 0, 1, 0, pickup, 1, 0, dropOff);
    var closest = new Available(0, 1, pickup, 14);
    var faster = new Available(1, 1, new Point(41.38, 2.170), 24);
    var couriers = List.of(closest, faster);

    var baseline =
        new BarcelonaRoutes(0).candidates(List.of(order), couriers, 0, 1, (c, o) -> true, 1);
    var eta =
        new BarcelonaRoutes(0, true).candidates(List.of(order), couriers, 0, 1, (c, o) -> true, 1);

    assertEquals(closest.id(), baseline.getFirst().courier());
    assertEquals(faster.id(), eta.getFirst().courier());
    assertTrue(eta.getFirst().finished() < baseline.getFirst().finished());
  }

  @Test
  void chargesEachLateDropOffAgainstItsOwnDeadline() {
    var point = new Point(41.38, 2.171);
    var first = new Order(0, 0, 0, 1, 0, point, 1, 0, point);
    var second = new Order(1, 100, 100, 1, 0, point, 1, 0, point);
    var onTime = new Stop(1, "DROP_OFF", point, 2755, 2800, 0);
    var late = new Stop(0, "DROP_OFF", point, 2795, 2840, 0);
    var route = new Route(0, point, 2000, 2840, 0, 0, List.of(0, 1), List.of(onTime, late));
    var orders = List.of(first, second);

    assertEquals(840, new BarcelonaRoutes(0).score(route, orders::get));
    assertEquals(980, new BarcelonaRoutes(0, true).score(route, orders::get));
  }

  @Test
  void canDeliverTheOlderOrderFirstOnAPooledRoute() {
    var pickup = new Point(41.38, 2.171);
    var recent = new Order(0, 1000, 2000, 1, 0, pickup, 1, 0, new Point(41.38, 2.175));
    var older = new Order(1, 0, 1000, 1, 0, pickup, 1, 0, new Point(41.38, 2.165));
    var orders = List.of(recent, older);
    var courier = new Available(0, 1, pickup, 19);
    var baseline = new BarcelonaRoutes(0).best(courier, orders, 2650);
    var etaPlanner = new BarcelonaRoutes(0, true);
    var eta = etaPlanner.best(courier, orders, 2650);

    assertEquals(
        recent.id(),
        baseline.stops().stream()
            .filter(stop -> stop.kind().equals("DROP_OFF"))
            .findFirst()
            .orElseThrow()
            .order());
    assertEquals(
        older.id(),
        eta.stops().stream()
            .filter(stop -> stop.kind().equals("DROP_OFF"))
            .findFirst()
            .orElseThrow()
            .order());
    assertTrue(etaPlanner.score(eta, orders::get) < etaPlanner.score(baseline, orders::get));
  }

  @Test
  void generatesBoundedCandidatesAndPickupPrecedesEveryDropOff() {
    var planner = new BarcelonaRoutes(9);
    var courier = new Available(1, 0, new Point(41.38, 2.171), 19);
    var first = new Order(1, 0, 60, 0, 0, new Point(41.381, 2.172), 0, 0, new Point(41.383, 2.174));
    var second = new Order(2, 0, 0, 0, 0, new Point(41.381, 2.172), 0, 0, new Point(41.384, 2.175));
    var third = new Order(3, 0, 0, 0, 0, new Point(41.382, 2.173), 0, 0, new Point(41.385, 2.176));
    var route = planner.best(courier, List.of(first, second, third), 0);
    assertNotNull(route);
    checkStops(route);
    assertEquals(6, route.stops().size());

    var orders = new ArrayList<Order>();
    var couriers = new ArrayList<Available>();
    for (int id = 0; id < 12; id++) {
      orders.add(new Order(id, 0, 0, 0, 0, first.pickup(), 0, 0, first.dropOff()));
      couriers.add(new Available(id, 0, courier.point(), 19));
    }
    var candidates = planner.candidates(orders, couriers, 0, 3, (courierOption, order) -> true);
    assertTrue(candidates.size() <= 144);
    assertTrue(candidates.stream().anyMatch(candidate -> candidate.orders().size() == 3));
    assertEquals(
        72, candidates.stream().filter(candidate -> candidate.orders().size() == 1).count());
    assertEquals(
        candidates.size(),
        candidates.stream()
            .map(candidate -> candidate.courier() + ":" + candidate.orders())
            .collect(Collectors.toSet())
            .size());
  }

  @Test
  void waitsForPickupPreparationAndRespectsEachOrdersSearchRange() {
    var planner = new BarcelonaRoutes(9);
    var pickup = new Point(41.38, 2.171);
    var destination = new Point(41.382, 2.173);
    var readyLater = new Order(1, 0, 360, 0, 0, pickup, 0, 0, destination);
    var fresh = new Order(2, 100, 420, 0, 0, pickup, 0, 0, destination);
    var courier = new Available(1, 2, pickup, 19);
    var routes =
        planner.candidates(
            List.of(readyLater, fresh),
            List.of(courier),
            120,
            3,
            (rider, order) -> order.id() == readyLater.id());
    assertEquals(1, routes.size());
    assertEquals(List.of(readyLater.id()), routes.getFirst().orders());
    var pickupStop = routes.getFirst().stops().getFirst();
    assertEquals(120, pickupStop.arrival());
    assertEquals(395, pickupStop.departure());
  }

  @Test
  void rejectsOnlyPickupWaitsOverTenMinutesAndConsidersAnotherCourier() {
    var planner = new BarcelonaRoutes(9);
    var pickup = new Point(41.38, 2.171);
    var far = new Point(41.385, 2.171);
    var order = new Order(1, 0, 900, 0, 0, pickup, 0, 0, pickup);
    var couriers = new ArrayList<Available>();
    for (int id = 0; id < 6; id++) couriers.add(new Available(id, 0, pickup, 19));
    var other = new Available(6, 0, far, 19);
    couriers.add(other);

    assertNull(planner.best(couriers.getFirst(), List.of(order), 299.0));
    var atLimit = planner.best(couriers.getFirst(), List.of(order), 300.0);
    assertNotNull(atLimit);
    assertEquals(600.0, atLimit.pickupWaitSeconds());
    assertEquals(680, atLimit.cost());
    var options = planner.candidates(List.of(order), couriers, 299.0, 1, (rider, item) -> true);
    assertEquals(List.of(other.id()), options.stream().map(Route::courier).toList());
  }

  @Test
  void offersRoutesWithFourOrdersAndPreservesPickupPrecedence() {
    var config =
        BarcelonaDay.Config.parse(
            new String[] {"--max-orders=4", "--pickup-wait-seconds=300", "--require-on-time=true"});
    var planner =
        new BarcelonaRoutes(
            config.seed(),
            false,
            BarcelonaMap.StreetGrid.EIXAMPLE,
            config.pickupWaitSeconds(),
            config.requireOnTime());
    var point = new Point(41.38, 2.171);
    var courier = new Available(1, 0, point, 19);
    var orders =
        java.util.stream.IntStream.range(0, 4)
            .mapToObj(id -> new Order(id, 0, 300, 0, 0, point, 0, 0, point))
            .toList();
    var routes =
        planner.candidates(
            orders, List.of(courier), 300, config.maxOrders(), (rider, item) -> true);
    var route =
        routes.stream()
            .filter(candidate -> candidate.orders().size() == 4)
            .findFirst()
            .orElseThrow();
    var pickedUp = new HashSet<Integer>();
    var delivered = new HashSet<Integer>();
    for (var stop : route.stops()) {
      if (stop.kind().equals("PICKUP")) {
        assertTrue(pickedUp.add(stop.order()));
      } else {
        assertTrue(pickedUp.contains(stop.order()));
        assertTrue(delivered.add(stop.order()));
        assertTrue(stop.departure() <= BarcelonaRoutes.SERVICE_TARGET_SECONDS);
      }
    }
    assertEquals(Set.copyOf(route.orders()), delivered);
  }

  @Test
  void enforcesFiveMinuteWaitAndIncludesDropOffHandoffInDeadline() {
    var planner = new BarcelonaRoutes(9, false, BarcelonaMap.StreetGrid.EIXAMPLE, 300, true);
    var point = new Point(41.38, 2.171);
    var courier = new Available(1, 0, point, 19);
    var order = new Order(1, 0, 900, 0, 0, point, 0, 0, point);

    assertNull(planner.best(courier, List.of(order), 599));
    assertEquals(300.0, planner.best(courier, List.of(order), 600).pickupWaitSeconds());
    assertEquals(2700.0, planner.best(courier, List.of(order), 2620).finished());
    assertNull(planner.best(courier, List.of(order), 2621));
  }

  @Test
  void canReorderPooledStopsToAvoidExcessivePreparationWait() {
    var planner = new BarcelonaRoutes(9);
    var point = new Point(41.38, 2.171);
    var courier = new Available(1, 0, point, 19);
    var early = new Order(1, 0, 300, 0, 0, point, 0, 0, point);
    var late = new Order(2, 0, 920, 0, 0, point, 0, 0, point);

    assertNull(planner.best(courier, List.of(late), 300.0));
    var pooled = planner.best(courier, List.of(late, early), 300.0);
    assertNotNull(pooled);
    assertEquals(early.id(), pooled.stops().getFirst().order());
    assertEquals(List.of(early.id(), late.id()), pooled.orders());
    assertTrue(pooled.pickupWaitSeconds() <= 600);
  }

  @Test
  void rotatesThroughSevenChildrenOfEachWorkerHex() throws Exception {
    var map = new BarcelonaMap(BarcelonaDay.DEFAULT_WORKERS);
    var h3 = H3Core.newInstance();
    var allChildren = new HashSet<Long>();
    for (var territory : map.territories()) {
      long parent = Long.parseUnsignedLong(territory.parent(), 16);
      assertEquals(BarcelonaMap.TERRITORY_RESOLUTION, h3.getResolution(parent));
      var rotation = map.rotation(territory.id());
      assertEquals(7, rotation.size());
      assertEquals(h3.cellToCenterChild(parent, BarcelonaMap.RESOLUTION), rotation.getFirst().id());
      assertEquals(
          Set.copyOf(h3.cellToChildren(parent, BarcelonaMap.RESOLUTION)),
          rotation.stream().map(Cell::id).collect(Collectors.toSet()));
      for (var child : rotation) assertTrue(allChildren.add(child.id()));

      var center = h3.cellToLatLng(rotation.getFirst().id());
      double previous = -1;
      for (var child : rotation.subList(1, rotation.size())) {
        var point = h3.cellToLatLng(child.id());
        double angle =
            (Math.atan2(point.lng - center.lng, point.lat - center.lat) + 2 * Math.PI)
                % (2 * Math.PI);
        assertTrue(angle > previous);
        previous = angle;
      }
    }
    assertEquals(56, allChildren.size());
  }

  @Test
  void outlinesTheUnionOfDispatchCellsForEveryWorkerZone() throws Exception {
    var map = new BarcelonaMap(BarcelonaMap.MAX_WORKERS);
    var h3 = H3Core.newInstance();
    for (var territory : map.territories()) {
      var polygons = territory.polygons();
      assertEquals(1, polygons.length);
      assertEquals(1, polygons[0].length);
      var outline =
          Arrays.stream(polygons[0][0]).map(point -> new LatLng(point[0], point[1])).toList();
      assertTrue(outline.size() > h3.cellToBoundary(territory.parent()).size());
      assertEquals(
          Set.copyOf(territory.children()),
          Set.copyOf(h3.polygonToCellAddresses(outline, List.of(), BarcelonaMap.RESOLUTION)));
    }
  }

  @Test
  void prioritizesAnOlderOrderOverACloserNewerOrder() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "courier", new NodeOptions());
    engine.addRightNode(2, "old", BarcelonaDay.orderNodeOptions(1_000, false));
    engine.addRightNode(3, "new", BarcelonaDay.orderNodeOptions(1_600, false));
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

  @Test
  void preservesExistingTerritoriesWhenEnablingMoreWorkers() throws Exception {
    int defaultWorkers = BarcelonaDay.Config.parse(new String[0]).workers();
    int expandedWorkers = BarcelonaDay.Config.parse(new String[] {"--workers=12"}).workers();
    var original = new BarcelonaMap(defaultWorkers);
    var expanded = new BarcelonaMap(expandedWorkers);
    assertEquals(8, defaultWorkers);
    assertEquals(12, expanded.territories().size());
    assertEquals(84, expanded.cells().size());
    assertEquals(
        original.territories().stream().map(BarcelonaMap.Territory::parent).toList(),
        expanded.territories().stream()
            .limit(defaultWorkers)
            .map(BarcelonaMap.Territory::parent)
            .toList());
    assertTrue(expanded.coveredSamples() > original.coveredSamples());
    assertThrows(
        IllegalArgumentException.class,
        () -> BarcelonaDay.Config.parse(new String[] {"--workers=0"}));
    assertThrows(
        IllegalArgumentException.class,
        () -> BarcelonaDay.Config.parse(new String[] {"--workers=17"}));
    assertThrows(
        IllegalArgumentException.class,
        () -> BarcelonaDay.Config.parse(new String[] {"--output=replay.json.gz"}));

    var largest = new BarcelonaMap(16);
    assertEquals(16, largest.territories().size());
    assertEquals(112, largest.cells().size());
    assertEquals(largest.urbanSamples(), largest.coveredSamples());
    var h3 = H3Core.newInstance();
    var connected = new HashSet<Long>();
    for (var territory : largest.territories()) {
      long parent = Long.parseUnsignedLong(territory.parent(), 16);
      assertTrue(
          connected.isEmpty() || h3.gridDisk(parent, 1).stream().anyMatch(connected::contains));
      assertTrue(connected.add(parent));
    }
    for (var cell : largest.cells()) {
      assertTrue(!cell.locations().isEmpty());
      for (var point : cell.locations()) {
        assertEquals(cell.id(), h3.latLngToCell(point.lat(), point.lng(), BarcelonaMap.RESOLUTION));
      }
    }
  }

  @Test
  void reusesRegionalDemandAndShiftsAcrossSolverFamilies() throws Exception {
    var map = BarcelonaMap.regional(8, 0);
    var pairs =
        new BarcelonaDay.Config(
            500, 12, 8, 1, 300, 100, 0, AlgorithmPolicy.HOPCROFT_KARP, Path.of("unused"));
    var grouped =
        new BarcelonaDay.Config(
            500, 12, 8, 3, 300, 100, 0, AlgorithmPolicy.CP_SAT, Path.of("unused"));
    var pairRun = new BarcelonaDay(pairs, map, 1).runToCompletion(1_000);
    var groupedRun = new BarcelonaDay(grouped, map, 1).runToCompletion(1_000);
    var pairDay = pairRun.recording();
    var groupedDay = groupedRun.recording();
    assertEquals(500, pairRun.completedOrders());
    assertEquals(500, groupedRun.completedOrders());
    assertTrue(pairRun.reserveReturnSeconds() > 0);
    assertTrue(groupedRun.reserveReturnSeconds() > 0);

    assertEquals(271, map.cells().size());
    assertEquals(pairDay.orders(), groupedDay.orders());
    assertEquals(pairDay.couriers(), groupedDay.couriers());
    assertTrue(pairDay.orders().stream().allMatch(order -> order.appears() < order.ready()));
    for (var day : List.of(pairDay, groupedDay)) {
      assertEquals(1_000, day.minRoundMillis());
      assertEquals(day.orders().size(), day.acceptedOrders() + day.pendingOrders());
      assertEquals(0, day.pendingOrders());
      assertTrue(day.duration() > BarcelonaDay.DAY);
      day.routes()
          .forEach(
              route -> {
                var courier = day.couriers().get(route.courier());
                assertTrue(courier.start() <= route.started() && route.started() < courier.end());
                assertTrue(
                    route.orders().stream()
                        .allMatch(id -> day.orders().get(id).appears() <= route.started()));
                assertTrue(route.cost() > 0);
              });
    }
  }

  @Test
  void checksEveryPendingPickupCellWithoutAvailableCouriers() throws Exception {
    var config =
        new BarcelonaDay.Config(
            25, 0, 8, 3, 300, 100, 4271, AlgorithmPolicy.CP_SAT, Path.of("unused"));
    var recording = new BarcelonaDay(config).run();

    assertEquals(config.orders(), recording.pendingOrders());
    assertTrue(recording.routes().isEmpty());
    for (var dispatch : recording.dispatches()) {
      assertEquals("NO_NEARBY_COURIER", dispatch.status());
      assertEquals(0, dispatch.candidates());
    }
    for (var order : recording.orders()) {
      assertTrue(
          recording.dispatches().stream()
              .anyMatch(
                  dispatch ->
                      dispatch.cell().equals(Long.toHexString(order.cell()))
                          && dispatch.at() >= order.appears()));
    }
  }

  @Test
  void runsExpandedTerritoriesWithoutOverlappingCourierRoutesOrDuplicateOrders() throws Exception {
    var config =
        new BarcelonaDay.Config(
            700, 320, 12, 3, 300, 100, 4271, AlgorithmPolicy.SCIP, Path.of("unused"));
    var day = new BarcelonaDay(config);
    var recording = day.run();
    assertEquals(12, recording.territories().size());
    assertEquals(
        12, recording.dispatches().stream().map(BarcelonaDay.Dispatch::worker).distinct().count());
    assertTrue(recording.acceptedOrders() > 0);
    assertEquals(recording.orders().size(), recording.acceptedOrders() + recording.pendingOrders());
    for (var dispatch : recording.dispatches()) {
      assertTrue(
          recording.territories().get(dispatch.worker()).children().contains(dispatch.cell()));
      assertTrue(dispatch.at() < BarcelonaDay.DAY);
    }
    for (var order : recording.orders()) {
      int preparation = order.ready() - order.appears();
      assertTrue(preparation >= 5 * 60 && preparation <= 30 * 60);
    }
    assertEquals(0, recording.minRoundMillis());
    var workersAtTime = new HashSet<Integer>();
    double previousAt = -1;
    for (var dispatch : recording.dispatches()) {
      assertTrue(dispatch.at() >= previousAt);
      if (dispatch.at() > previousAt) workersAtTime.clear();
      assertTrue(workersAtTime.add(dispatch.worker()));
      previousAt = dispatch.at();
    }

    var orders = new HashSet<Integer>();
    var finishByCourier = new HashMap<Integer, Double>();
    var h3 = H3Core.newInstance();
    for (var route : recording.routes()) {
      var courier = recording.couriers().get(route.courier());
      assertTrue(courier.start() <= route.started() && route.started() < courier.end());
      assertTrue(finishByCourier.getOrDefault(route.courier(), 0.0) <= route.started());
      finishByCourier.put(route.courier(), route.finished());
      long origin =
          h3.latLngToCell(route.origin().lat(), route.origin().lng(), BarcelonaMap.RESOLUTION);
      for (int id : route.orders()) {
        assertTrue(orders.add(id));
        var order = recording.orders().get(id);
        int radius =
            order.ready() <= route.started()
                ? 3
                : order.ready() - route.started() <= config.expandBeforeReadySeconds() ? 2 : 1;
        assertTrue(h3.gridDisk(order.cell(), radius).contains(origin));
      }
      double totalPickupWait = 0;
      var previousPoint = route.origin();
      for (var stop : route.stops()) {
        double north = Math.abs(stop.point().lat() - previousPoint.lat()) * 111_320;
        double east = Math.abs(stop.point().lng() - previousPoint.lng()) * 83_600;
        assertEquals(Math.round(Math.sqrt(2) * Math.max(north, east)), stop.legMeters());
        previousPoint = stop.point();
        if (stop.kind().equals("PICKUP")) {
          int ready = recording.orders().get(stop.order()).ready();
          assertEquals(Math.max(ready, stop.arrival()) + 35, stop.departure());
          double wait = Math.max(0, ready - stop.arrival());
          assertTrue(wait <= 600);
          totalPickupWait += wait;
        }
      }
      assertEquals(totalPickupWait, route.pickupWaitSeconds());
      assertEquals(Math.round(route.finished() - route.started()), route.cost());
      checkStops(route);
    }
    assertEquals(orders.size(), recording.acceptedOrders());
  }

  private static void checkStops(Route route) {
    var picked = new HashSet<Integer>();
    var delivered = new HashSet<Integer>();
    double previous = route.started();
    for (var stop : route.stops()) {
      assertTrue(previous <= stop.arrival() && stop.arrival() <= stop.departure());
      previous = stop.departure();
      if (stop.kind().equals("PICKUP")) assertTrue(picked.add(stop.order()));
      else {
        assertTrue(picked.contains(stop.order()));
        assertTrue(delivered.add(stop.order()));
      }
    }
    assertEquals(
        route.meters(), route.stops().stream().mapToLong(BarcelonaRoutes.Stop::legMeters).sum());
    assertEquals(Set.copyOf(route.orders()), delivered);
    assertEquals(route.finished(), previous);
  }
}
