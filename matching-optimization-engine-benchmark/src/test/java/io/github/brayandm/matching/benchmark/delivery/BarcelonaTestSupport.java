package io.github.brayandm.matching.benchmark.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import java.util.HashSet;
import java.util.Set;

final class BarcelonaTestSupport {
  private BarcelonaTestSupport() {}

  static void checkStops(Route route) {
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
