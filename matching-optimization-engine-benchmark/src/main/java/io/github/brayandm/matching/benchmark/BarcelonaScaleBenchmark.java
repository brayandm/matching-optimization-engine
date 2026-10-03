package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

final class BarcelonaScaleBenchmark {
  private BarcelonaScaleBenchmark() {}

  public static void main(String[] args) throws Exception {
    var suite = Suite.valueOf(args[0].toUpperCase(Locale.ROOT));
    int perSide = args.length > 1 ? Integer.parseInt(args[1]) : 500_000;
    if (perSide < 1) throw new IllegalArgumentException("Expected a positive node count per side");
    var output =
        Path.of("build/reports/barcelona-scale/" + suite.name().toLowerCase(Locale.ROOT) + ".csv");
    Files.createDirectories(output.getParent());
    try (var csv = Files.newBufferedWriter(output)) {
      csv.write(
          "solver,couriers,orders,workers,load_s,heap_mib,dispatch_s,assigned,pending,pooled_routes,unsolved_batches,cell_p95_ms,inventory_cells,index_p95_ms\n");
      for (var solver : suite.solvers) {
        var row = trial(suite, solver, perSide);
        csv.write(row);
        csv.flush();
        System.out.print(row);
      }
    }
  }

  private static String trial(Suite suite, AlgorithmPolicy solver, int perSide) throws Exception {
    var defaults = BarcelonaDay.Config.parse(new String[0]);
    var config =
        new BarcelonaDay.Config(
            defaults.orders(),
            defaults.couriers(),
            defaults.workers(),
            suite.maxOrders,
            defaults.expandBeforeReadySeconds(),
            defaults.limitMs(),
            defaults.seed(),
            solver,
            defaults.output());
    var day = new BarcelonaDay(config);
    long start = System.nanoTime();
    var cells = day.loadRegionalInventory(perSide);
    double loadSeconds = (System.nanoTime() - start) / 1e9;
    System.gc();
    var runtime = Runtime.getRuntime();
    double heap = (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576.0;
    double indexP95 = day.regionalLookupP95Millis(cells, perSide);
    var dispatch = day.dispatchRegionalInventory(cells);
    return String.format(
        Locale.ROOT,
        "%s,%d,%d,%d,%.3f,%.1f,%.3f,%d,%d,%d,%d,%.3f,%d,%.4f%n",
        solver,
        perSide,
        perSide,
        config.workers(),
        loadSeconds,
        heap,
        dispatch.wallSeconds(),
        dispatch.assigned(),
        perSide - dispatch.assigned(),
        dispatch.pooled(),
        dispatch.unsolved(),
        dispatch.cellP95Millis(),
        cells.size(),
        indexP95);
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
