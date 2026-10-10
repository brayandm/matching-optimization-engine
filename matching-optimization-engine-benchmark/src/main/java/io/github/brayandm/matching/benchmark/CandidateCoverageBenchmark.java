package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.benchmark.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Available;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.BarcelonaRoutes.Route;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.hopcroftkarp.HopcroftKarpMatchingAlgorithm;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

final class CandidateCoverageBenchmark {
  private static final Point CENTER = new Point(41.65, 0.65);
  private static final int COURIERS = 12;
  private static final int BATCHES = 100;
  private static final long CELL = 1;

  private CandidateCoverageBenchmark() {}

  public static void main(String[] args) throws Exception {
    var output = Path.of("build/reports/regional-scale/candidate-coverage.csv");
    Files.createDirectories(output.getParent());
    var random = new SplittableRandom(0);
    var planner = new BarcelonaRoutes(0);
    var solver = new HopcroftKarpMatchingAlgorithm();
    try (var csv = Files.newBufferedWriter(output)) {
      csv.write(
          "geometry,orders_per_batch,couriers_per_batch,batches,covered_with_cap,covered_without_cap,batches_losing_coverage\n");
      for (boolean sharedPickup : List.of(false, true)) {
        for (int size = 2; size <= BarcelonaRoutes.ORDER_LIMIT; size += 2) {
          int limitedTotal = 0;
          int fullTotal = 0;
          int affected = 0;
          for (int batch = 0; batch < BATCHES; batch++) {
            var couriers =
                IntStream.range(0, COURIERS)
                    .mapToObj(id -> new Available(id, CELL, point(random), 19))
                    .toList();
            var orders =
                IntStream.range(0, size)
                    .mapToObj(
                        id ->
                            new Order(
                                id,
                                0,
                                0,
                                CELL,
                                0,
                                sharedPickup ? CENTER : point(random),
                                CELL,
                                0,
                                point(random)))
                    .toList();
            int limited =
                coverage(
                    solver,
                    orders,
                    couriers,
                    planner.candidates(orders, couriers, 0, 1, (courier, order) -> true));
            int full =
                coverage(
                    solver,
                    orders,
                    couriers,
                    planner.candidates(
                        orders, couriers, 0, 1, (courier, order) -> true, couriers.size()));
            if (limited > full) throw new IllegalStateException("Cap improved optimal coverage");
            limitedTotal += limited;
            fullTotal += full;
            if (limited < full) affected++;
          }
          csv.write(
              String.join(
                      ",",
                      sharedPickup ? "shared" : "spread",
                      Integer.toString(size),
                      Integer.toString(COURIERS),
                      Integer.toString(BATCHES),
                      Integer.toString(limitedTotal),
                      Integer.toString(fullTotal),
                      Integer.toString(affected))
                  + "\n");
        }
      }
    }
  }

  private static int coverage(
      HopcroftKarpMatchingAlgorithm solver,
      List<Order> orders,
      List<Available> couriers,
      List<Route> routes) {
    var left =
        couriers.stream().collect(Collectors.toMap(Available::id, courier -> new Node(1, 0, 0)));
    var right = orders.stream().collect(Collectors.toMap(Order::id, order -> new Node(1, 0, 0)));
    var candidates = new LinkedHashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    for (var route : routes) {
      candidates.put(
          candidates.size(),
          new AssignmentCandidate<>(
              Set.of(route.courier()), Set.copyOf(route.orders()), 1, route.cost()));
    }
    var solution =
        solver.solve(
            new Problem<>(left, right, candidates), ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE);
    if (solution.status() != Status.OPTIMAL)
      throw new IllegalStateException("Expected proven pair coverage");
    return solution.selectedCounts().values().stream().mapToInt(Integer::intValue).sum();
  }

  private static Point point(SplittableRandom random) {
    return new Point(
        CENTER.lat() + random.nextDouble(-.004, .004),
        CENTER.lng() + random.nextDouble(-.004, .004));
  }
}
