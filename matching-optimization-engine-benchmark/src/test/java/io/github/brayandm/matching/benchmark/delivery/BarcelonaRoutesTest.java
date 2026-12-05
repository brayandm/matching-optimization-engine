package io.github.brayandm.matching.benchmark.delivery;

import static io.github.brayandm.matching.benchmark.delivery.BarcelonaTestSupport.checkStops;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Stop;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BarcelonaRoutesTest {
  @Test
  void pairProbeGeneratesOnlyMixedRoutesAcrossBothOrderBatches() {
    var planner = new BarcelonaRoutes(0);
    var point = new Point(41.38, 2.17);
    var courier = new Available(0, 1, point, 19);
    var orders =
        java.util.stream.IntStream.range(0, 2 * BarcelonaRoutes.ORDER_LIMIT)
            .mapToObj(
                id -> {
                  long cell = 1 + id % 2;
                  return new Order(id, 0, 0, cell, 0, point, cell, 0, point);
                })
            .toList();
    var routes = planner.mixedCandidates(orders, List.of(courier), 0, 3, (c, order) -> true);
    assertTrue(routes.stream().anyMatch(route -> route.orders().size() == 2));
    assertTrue(routes.stream().anyMatch(route -> route.orders().size() == 3));
    assertTrue(
        routes.stream()
            .allMatch(
                route ->
                    route.orders().stream().map(id -> orders.get(id).cell()).distinct().count()
                        == 2));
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
        BarcelonaConfig.parse(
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
}
