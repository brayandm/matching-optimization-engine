package io.github.brayandm.matching.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.H3Core;
import io.github.brayandm.matching.benchmark.CourierWorkload.City;
import io.github.brayandm.matching.benchmark.CourierWorkload.Courier;
import io.github.brayandm.matching.benchmark.CourierWorkload.Delivery;
import io.github.brayandm.matching.benchmark.CourierWorkload.Position;
import io.github.brayandm.matching.benchmark.CourierWorkload.Vehicle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CourierWorkloadTest {
  @Test
  void preparationOverlapsApproachAndEtaIncludesTheTwoStops() {
    var position = new Position(0, 40.4168, -3.7038);
    var courier = new Courier(City.MADRID, position, Vehicle.BIKE);
    assertEquals(115, courier.deliveryEta(new Delivery(City.MADRID, position, position, 0)));
    assertEquals(235, courier.deliveryEta(new Delivery(City.MADRID, position, position, 120)));
  }

  @Test
  void scoresBothLegsUsingTheCourierVehicleAndCityDetour() {
    var origin = new Position(0, 40.4168, -3.7038);
    var pickup = new Position(0, 40.4200, -3.7038);
    var dropOff = new Position(0, 40.4250, -3.7038);
    var delivery = new Delivery(City.MADRID, pickup, dropOff, 0);
    var bike = new Courier(City.MADRID, origin, Vehicle.BIKE);
    var scooter = new Courier(City.MADRID, origin, Vehicle.SCOOTER);
    long expected =
        Math.round(
            (origin.distanceTo(pickup) + pickup.distanceTo(dropOff)) * 1.30 * 3.6 / 14 + 115);
    assertEquals(expected, bike.deliveryEta(delivery));
    assertTrue(scooter.deliveryEta(delivery) < expected);
  }

  @Test
  void reproducesCitySamplesAndOnlyUsesOneFixedResolutionAndNeighborRing(@TempDir Path temp)
      throws Exception {
    var h3 = H3Core.newInstance();
    var cities = List.of(City.MADRID, City.BARCELONA);
    var workload = new CourierWorkload(h3, cities, Integer.MAX_VALUE);
    var first = Files.createDirectory(temp.resolve("first"));
    var second = Files.createDirectory(temp.resolve("second"));
    workload.writeSample(first, 80, 4271);
    workload.writeSample(second, 80, 4271);
    for (String file : List.of("sample-couriers.csv", "sample-deliveries.csv")) {
      assertEquals(Files.readString(first.resolve(file)), Files.readString(second.resolve(file)));
      var data = Files.readAllLines(first.resolve(file));
      assertEquals(81, data.size());
      assertEquals(
          Set.of("MADRID", "BARCELONA"),
          data.stream().skip(1).map(line -> line.split(",")[1]).collect(Collectors.toSet()));
      int cellColumn = file.equals("sample-couriers.csv") ? 5 : 4;
      for (var line : data.subList(1, data.size())) {
        var fields = line.split(",");
        long cell = Long.parseUnsignedLong(fields[cellColumn], 16);
        assertEquals(9, h3.getResolution(cell));
        if (cellColumn == 4) {
          assertEquals(9, h3.getResolution(Long.parseUnsignedLong(fields[7], 16)));
        }
      }
    }

    var zones = workload.requests(40, 100, 25);
    assertEquals(zones, workload.requests(40, 100, 25));
    for (var zone : zones) {
      assertEquals(1, zone.orders().size());
      long center = zone.orders().iterator().next();
      assertTrue(zone.couriers().contains(center));
      assertTrue(Set.copyOf(h3.gridDisk(center, 1)).containsAll(zone.couriers()));
      assertTrue(zone.couriers().stream().allMatch(cell -> h3.getResolution(cell) == 9));
    }
  }
}
