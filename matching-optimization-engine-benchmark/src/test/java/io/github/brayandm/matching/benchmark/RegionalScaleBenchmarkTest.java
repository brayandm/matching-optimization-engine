package io.github.brayandm.matching.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Stop;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RegionalScaleBenchmarkTest {
  @Test
  void computesPercentilesFromBothClocksAndRejectsDuplicateDropOffs() {
    var point = new Point(41.65, 0.65);
    var orders =
        IntStream.range(0, 100)
            .mapToObj(id -> new Order(id, 0, 100 - id, 1, 0, point, 1, 0, point))
            .toList();
    var routes =
        IntStream.range(0, 100)
            .mapToObj(
                id ->
                    new Route(
                        id,
                        point,
                        100,
                        201 + id,
                        0,
                        0,
                        List.of(id),
                        List.of(new Stop(id, "DROP_OFF", point, 156 + id, 201 + id, 0))))
            .toList();

    var metrics = RegionalScaleBenchmark.deliveryMetrics(orders, routes, 100);

    assertEquals(new RegionalScaleBenchmark.Percentiles(250, 295, 299), metrics.sinceArrival());
    assertEquals(new RegionalScaleBenchmark.Percentiles(199, 289, 297), metrics.sinceReady());
    assertEquals(100, metrics.completedByMidnight());
    assertEquals(100, metrics.withinTarget());
    var duplicate = new ArrayList<>(routes);
    duplicate.set(99, routes.getFirst());
    assertThrows(
        IllegalStateException.class,
        () -> RegionalScaleBenchmark.deliveryMetrics(orders, duplicate, 100));
  }

  @Test
  void includesDeliveryAtExactlyTheServiceTarget() {
    var point = new Point(41.65, 0.65);
    var orders =
        List.of(
            new Order(0, 100, 200, 1, 0, point, 1, 0, point),
            new Order(1, 100, 200, 1, 0, point, 1, 0, point));
    var routes =
        List.of(
            new Route(
                0,
                point,
                200,
                2800,
                0,
                0,
                List.of(0),
                List.of(new Stop(0, "DROP_OFF", point, 2755, 2800, 0))),
            new Route(
                1,
                point,
                200,
                2801,
                0,
                0,
                List.of(1),
                List.of(new Stop(1, "DROP_OFF", point, 2756, 2801, 0))));

    assertEquals(1, RegionalScaleBenchmark.deliveryMetrics(orders, routes, 2).withinTarget());
  }
}
