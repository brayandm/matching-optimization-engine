package io.github.brayandm.matching.benchmark.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Cell;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BarcelonaScenarioTest {
  @Test
  void peakStaffingMovesShiftsWithoutChangingHoursOrDemand() throws Exception {
    var common =
        new String[] {"--orders=120", "--couriers=20", "--solver=CP_SAT", "--round-ms=10000"};
    var withPeak = Arrays.copyOf(common, common.length + 1);
    withPeak[common.length] = "--peak-staffing=true";

    var baseline = new BarcelonaDay(BarcelonaConfig.parse(common)).run();
    var peak = new BarcelonaDay(BarcelonaConfig.parse(withPeak)).run();

    assertEquals(baseline.orders(), peak.orders());
    assertEquals(baseline.couriers().size(), peak.couriers().size());
    boolean moved = false;
    for (int i = 0; i < baseline.couriers().size(); i++) {
      var before = baseline.couriers().get(i);
      var after = peak.couriers().get(i);
      moved |= before.start() != after.start();
      assertEquals(before.end() - before.start(), after.end() - after.start());
      assertEquals(before.origin(), after.origin());
      assertEquals(before.speedKmh(), after.speedKmh());
      assertTrue(after.start() >= 0);
      assertTrue(after.end() <= BarcelonaDay.DAY);
    }
    assertTrue(moved);
  }

  @Test
  void zeroStepsKeepDropOffInPickupCellWhenNeighborsAreAvailable() throws Exception {
    var map = new BarcelonaMap(BarcelonaDay.DEFAULT_WORKERS);
    var pickup = map.cells().getFirst();
    assertTrue(
        pickup.neighbors().stream()
            .anyMatch(id -> id != pickup.id() && !map.cell(id).locations().isEmpty()));

    long seed = 12;
    assertEquals(0, new SplittableRandom(seed).nextInt(9));
    assertEquals(pickup.id(), map.dropOff(pickup, new SplittableRandom(seed)).id());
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
  void preservesExistingTerritoriesWhenEnablingMoreWorkers() throws Exception {
    int defaultWorkers = BarcelonaConfig.parse(new String[0]).workers();
    int expandedWorkers = BarcelonaConfig.parse(new String[] {"--workers=12"}).workers();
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
        IllegalArgumentException.class, () -> BarcelonaConfig.parse(new String[] {"--workers=0"}));
    assertThrows(
        IllegalArgumentException.class, () -> BarcelonaConfig.parse(new String[] {"--workers=17"}));
    assertThrows(
        IllegalArgumentException.class,
        () -> BarcelonaConfig.parse(new String[] {"--output=replay.zip"}));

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
      assertFalse(cell.locations().isEmpty());
      for (var point : cell.locations()) {
        assertEquals(cell.id(), h3.latLngToCell(point.lat(), point.lng(), BarcelonaMap.RESOLUTION));
      }
    }
  }

  @Test
  void reusesRegionalDemandAndShiftsAcrossSolverFamilies() throws Exception {
    var map = BarcelonaMap.regional();
    var unusedOutput = Path.of("unused");
    var pairs =
        new BarcelonaConfig(
            500, 12, 8, 1, 300, 100, 0, AlgorithmPolicy.HOPCROFT_KARP, unusedOutput);
    var grouped =
        new BarcelonaConfig(500, 12, 8, 3, 300, 100, 0, AlgorithmPolicy.CP_SAT, unusedOutput);
    var pairRun = new BarcelonaDay(pairs, map, 1).runToCompletion();
    var groupedRun = new BarcelonaDay(grouped, map, 1).runToCompletion();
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
}
