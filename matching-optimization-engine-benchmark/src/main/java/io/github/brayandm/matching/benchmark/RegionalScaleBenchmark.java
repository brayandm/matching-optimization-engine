package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class RegionalScaleBenchmark {
  private static final int ROUND_MILLIS = 1_000;
  private static final int RESERVE_PER_CELL = 6;
  private static final long SEED = 0;

  private RegionalScaleBenchmark() {}

  public static void main(String[] args) throws Exception {
    var suite = Suite.valueOf(args[0].toUpperCase(Locale.ROOT));
    int orders = Integer.parseInt(args[1]);
    int couriers = Integer.parseInt(args[2]);
    if (orders < 1 || couriers < 1) {
      throw new IllegalArgumentException("Expected positive order and courier counts");
    }
    var defaults = BarcelonaDay.Config.parse(new String[0]);
    var map = BarcelonaMap.regional(defaults.workers(), SEED);
    var output =
        Path.of("build/reports/regional-scale/" + suite.name().toLowerCase(Locale.ROOT) + ".csv");
    Files.createDirectories(output.getParent());
    try (var csv = Files.newBufferedWriter(output)) {
      csv.write(
          "solver,couriers,orders,workers,dispatch_s,completed,completed_by_midnight,pooled_routes,"
              + "unsolved_batches,solve_p95_ms,cells,round_ms,seed,workload_sha256,"
              + "total_courier_s,cell_mean_cost_s,order_mean_cost_s,reserve_couriers,reserve_return_s,last_delivery_s\n");
      for (var solver : suite.solvers) {
        var config =
            new BarcelonaDay.Config(
                orders,
                couriers,
                defaults.workers(),
                suite.maxOrders,
                defaults.expandBeforeReadySeconds(),
                defaults.limitMs(),
                SEED,
                solver,
                defaults.output());
        var completion =
            new BarcelonaDay(config, map, RESERVE_PER_CELL).runToCompletion(ROUND_MILLIS);
        var row = summarize(completion, config, map.cells().size());
        csv.write(row);
        csv.flush();
        System.out.print(row);
      }
    }
  }

  private static String summarize(
      BarcelonaDay.Completion completion, BarcelonaDay.Config config, int cells) throws Exception {
    var day = completion.recording();
    long totalCost =
        day.routes().stream().mapToLong(BarcelonaRoutes.Route::cost).sum()
            + completion.reserveReturnSeconds();
    // Count each order at its own drop-off, including routes that cross midnight.
    long completedByMidnight =
        day.routes().stream()
            .flatMap(route -> route.stops().stream())
            .filter(stop -> stop.kind().equals("DROP_OFF") && stop.departure() <= BarcelonaDay.DAY)
            .count();
    long pooled = day.routes().stream().filter(route -> route.orders().size() > 1).count();
    long unsolved =
        day.dispatches().stream().filter(batch -> batch.status().equals("NOT_SOLVED")).count();
    var solveMillis =
        day.dispatches().stream()
            .filter(batch -> batch.candidates() > 0)
            .mapToDouble(BarcelonaDay.Dispatch::solveMs)
            .sorted()
            .toArray();
    double p95 =
        solveMillis.length == 0 ? 0 : solveMillis[(int) Math.ceil(solveMillis.length * .95) - 1];
    return String.format(
        Locale.ROOT,
        "%s,%d,%d,%d,%.3f,%d,%d,%d,%d,%.2f,%d,%d,%d,%s,%d,%.6f,%.6f,%d,%d,%.3f%n",
        day.solver(),
        config.couriers(),
        config.orders(),
        config.workers(),
        day.wallSeconds(),
        completion.completedOrders(),
        completedByMidnight,
        pooled,
        unsolved,
        p95,
        cells,
        ROUND_MILLIS,
        config.seed(),
        fingerprint(day),
        totalCost,
        (double) totalCost / cells,
        (double) totalCost / completion.completedOrders(),
        day.couriers().size() - config.couriers(),
        completion.reserveReturnSeconds(),
        day.routes().stream().mapToDouble(BarcelonaRoutes.Route::finished).max().orElseThrow());
  }

  private static String fingerprint(BarcelonaDay.Recording day) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    for (var courier : day.couriers()) {
      digest.update(courier.toString().getBytes(StandardCharsets.UTF_8));
    }
    for (var order : day.orders()) {
      digest.update(order.toString().getBytes(StandardCharsets.UTF_8));
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private enum Suite {
    PAIRS(
        1,
        List.of(
            AlgorithmPolicy.HOPCROFT_KARP,
            AlgorithmPolicy.HUNGARIAN,
            AlgorithmPolicy.MIN_COST_MAX_FLOW)),
    MIP(3, List.of(AlgorithmPolicy.SCIP, AlgorithmPolicy.CP_SAT, AlgorithmPolicy.HIGHS));

    final int maxOrders;
    final List<AlgorithmPolicy> solvers;

    Suite(int maxOrders, List<AlgorithmPolicy> solvers) {
      this.maxOrders = maxOrders;
      this.solvers = solvers;
    }
  }
}
