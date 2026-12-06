package io.github.brayandm.matching.benchmark.delivery;

import static io.github.brayandm.matching.benchmark.delivery.BarcelonaTestSupport.checkStops;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.uber.h3core.H3Core;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BarcelonaDayTest {
  @Test
  void benchmarkWritesTimingAndReplayFromOneRun(@TempDir Path temp) throws Exception {
    var csv = temp.resolve("results.csv");
    BarcelonaExample.main(
        new String[] {
          "benchmark", csv.toString(), temp.toString(), "120", "10", "MIN_COST_MAX_FLOW"
        });
    var line = Files.readAllLines(csv).getLast().split(",");
    try (var replay =
        new InputStreamReader(
            new GZIPInputStream(Files.newInputStream(temp.resolve("min-cost-max-flow-10.json.gz"))),
            StandardCharsets.UTF_8)) {
      var recording = JsonParser.parseReader(replay).getAsJsonObject();
      assertEquals("0", recording.get("seed").getAsString());
      assertEquals(recording.get("acceptedOrders").getAsInt(), Integer.parseInt(line[3]));
      assertEquals(recording.get("pendingOrders").getAsInt(), Integer.parseInt(line[4]));
      assertTrue(Double.parseDouble(line[5]) > 0);
      assertEquals(recording.get("solverSeconds").getAsDouble(), Double.parseDouble(line[5]), 1e-6);

      var routes = recording.getAsJsonArray("routes");
      var orders = recording.getAsJsonArray("orders");
      var groupsStarted = new HashSet<Long>();
      int urgent = 0;
      for (var entry : recording.getAsJsonArray("dispatches")) {
        if (entry.isJsonArray()) {
          groupsStarted.add(entry.getAsJsonArray().get(1).getAsLong());
          continue;
        }
        var dispatch = entry.getAsJsonObject();
        long round = dispatch.get("round").getAsLong();
        if (!dispatch.get("status").getAsString().equals("URGENT_ASSIGNED")) {
          groupsStarted.add(round);
          continue;
        }
        urgent++;
        assertFalse(groupsStarted.contains(round));
        assertEquals(0, dispatch.get("solveMs").getAsDouble());
        var routeIds = dispatch.getAsJsonArray("routes");
        assertEquals(1, routeIds.size());
        var route = routes.get(routeIds.get(0).getAsInt()).getAsJsonObject();
        var orderIds = route.getAsJsonArray("orders");
        assertEquals(1, orderIds.size());
        var order = orders.get(orderIds.get(0).getAsInt()).getAsJsonObject();
        double ready = order.get("ready").getAsDouble();
        double started = route.get("started").getAsDouble();
        assertTrue(started - ready >= 20 * 60);
      }
      assertTrue(urgent > 0);
    }
  }

  @Test
  void repeatsSuccessfulEventPassesWithoutAdvancingTheClock() throws Exception {
    var config =
        BarcelonaExample.scenario(
            600, 45, AlgorithmPolicy.MIN_COST_MAX_FLOW, Path.of("replay.json.gz"));
    var recording = new BarcelonaDay(config).run();

    var events = new HashSet<Double>();
    recording.orders().forEach(order -> events.add((double) order.appears()));
    recording.couriers().forEach(courier -> events.add((double) courier.start()));
    recording.routes().stream()
        .filter(route -> route.finished() < recording.couriers().get(route.courier()).end())
        .forEach(route -> events.add(route.finished()));

    double time = -1;
    long round = -1;
    boolean matched = false;
    boolean repeated = false;
    for (var dispatch : recording.dispatches()) {
      assertTrue(events.contains(dispatch.at()));
      assertTrue(dispatch.at() >= time);
      if (dispatch.round() != round) {
        if (dispatch.at() == time) {
          assertTrue(matched);
          repeated = true;
        }
        time = dispatch.at();
        round = dispatch.round();
        matched = false;
      }
      matched |= !dispatch.routes().isEmpty();
    }
    assertTrue(repeated);
  }

  @Test
  void skipsDispatchWithoutAvailableCouriers() throws Exception {
    var config =
        new BarcelonaConfig(25, 0, 8, 3, 300, 100, 0, AlgorithmPolicy.CP_SAT, Path.of("unused"));
    var recording = new BarcelonaDay(config).run();

    assertEquals(config.orders(), recording.pendingOrders());
    assertTrue(recording.routes().isEmpty());
    assertTrue(recording.dispatches().isEmpty());
  }

  @Test
  void runsExpandedTerritoriesWithoutOverlappingCourierRoutesOrDuplicateOrders() throws Exception {
    var config =
        new BarcelonaConfig(700, 320, 12, 3, 300, 100, 0, AlgorithmPolicy.SCIP, Path.of("unused"));
    var day = new BarcelonaDay(config);
    var recording = day.run();
    assertEquals(12, recording.territories().size());
    assertEquals(
        12,
        recording.dispatches().stream()
            .map(BarcelonaRecording.Dispatch::worker)
            .distinct()
            .count());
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
    var cellsInRound = new HashSet<String>();
    double previousAt = -1;
    long previousRound = -1;
    for (var dispatch : recording.dispatches()) {
      assertTrue(dispatch.at() >= previousAt);
      assertTrue(dispatch.round() >= previousRound);
      if (dispatch.round() != previousRound) cellsInRound.clear();
      assertTrue(cellsInRound.add(dispatch.cell()));
      previousAt = dispatch.at();
      previousRound = dispatch.round();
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
}
