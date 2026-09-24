package io.github.brayandm.matching.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.H3Core;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BarcelonaDayTest {
  @Test
  void legDistanceAddsSeededDetoursToTheGeographicGrid() {
    var from = new Point(41.38, 2.171);
    var to = new Point(41.395, 2.188);
    long baseline = from.manhattan(to);
    var planner = new BarcelonaRoutes(9);
    long distance = planner.distance(from, to);
    assertEquals(0, planner.distance(from, from));
    assertEquals(distance, new BarcelonaRoutes(9).distance(from, to));
    assertTrue(distance >= Math.round(baseline * 1.04));
    assertTrue(distance <= Math.round(baseline * 1.16));
    assertTrue(new BarcelonaRoutes(10).distance(from, to) != distance);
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
    var candidates = planner.candidates(orders, couriers, 0, 3);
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

      int cursor = 0;
      for (int step = 0; step < 14; step++) {
        int selected = BarcelonaDay.nextEligibleChild(rotation, cursor, cell -> true);
        assertEquals(step % 7, selected);
        cursor = (selected + 1) % rotation.size();
      }
      var temporarilyBlocked = rotation.getFirst();
      assertEquals(
          1, BarcelonaDay.nextEligibleChild(rotation, 0, cell -> !cell.equals(temporarilyBlocked)));
      assertEquals(0, BarcelonaDay.nextEligibleChild(rotation, 2, temporarilyBlocked::equals));
      assertEquals(-1, BarcelonaDay.nextEligibleChild(rotation, 0, cell -> false));
    }
    assertEquals(56, allChildren.size());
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
  void runsExpandedTerritoriesWithoutOverlappingCourierRoutesOrDuplicateOrders() throws Exception {
    var config =
        new BarcelonaDay.Config(
            700, 320, 12, 180, 2, 3, 100, 4271, AlgorithmPolicy.SCIP, Path.of("unused"));
    var recording = new BarcelonaDay(config).run();
    assertEquals(12, recording.territories().size());
    assertEquals(
        12, recording.dispatches().stream().map(BarcelonaDay.Dispatch::worker).distinct().count());
    assertTrue(recording.acceptedOrders() > 0);
    assertEquals(recording.orders().size(), recording.acceptedOrders() + recording.pendingOrders());
    for (var dispatch : recording.dispatches()) {
      assertTrue(
          recording.territories().get(dispatch.worker()).children().contains(dispatch.cell()));
    }
    var orders = new HashSet<Integer>();
    var finishByCourier = new HashMap<Integer, Integer>();
    for (var route : recording.routes()) {
      var courier = recording.couriers().get(route.courier());
      assertTrue(courier.start() <= route.started() && route.started() < courier.end());
      assertTrue(finishByCourier.getOrDefault(route.courier(), 0) <= route.started());
      finishByCourier.put(route.courier(), route.finished());
      for (int order : route.orders()) assertTrue(orders.add(order));
      checkStops(route);
    }
    assertEquals(orders.size(), recording.acceptedOrders());
  }

  private static void checkStops(Route route) {
    var picked = new HashSet<Integer>();
    var delivered = new HashSet<Integer>();
    int previous = route.started();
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
