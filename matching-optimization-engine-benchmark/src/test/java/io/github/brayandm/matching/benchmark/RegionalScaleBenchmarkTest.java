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
    var duplicate = new ArrayList<>(routes);
    duplicate.set(99, routes.getFirst());
    assertThrows(
        IllegalStateException.class,
        () -> RegionalScaleBenchmark.deliveryMetrics(orders, duplicate, 100));
  }
}
