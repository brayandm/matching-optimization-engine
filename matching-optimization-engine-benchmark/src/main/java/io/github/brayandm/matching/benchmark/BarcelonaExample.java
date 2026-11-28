package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

final class BarcelonaExample {
  static final int ORDERS = 12_000;
  static final String FLEETS = "800,700,600";
  private static final String HEADER =
      "solver,orders,couriers,assigned,pending,solver_s,java_version,os,architecture,max_heap_bytes";

  public static void main(String[] args) throws Exception {
    if (args.length < 3 || args.length > 6 || !args[0].equals("benchmark")) {
      throw new IllegalArgumentException(
          "Expected benchmark CSV RECORDINGS [ORDERS [FLEETS [all|pairs|mip|SOLVER]]]");
    }
    var output = Path.of(args[1]).toAbsolutePath().normalize();
    var recordings = Path.of(args[2]).toAbsolutePath().normalize();
    int orders = args.length > 3 ? Integer.parseInt(args[3]) : ORDERS;
    var fleets = (args.length > 4 ? args[4] : FLEETS).split(",");
    var solvers = solvers(args.length > 5 ? args[5] : "all");
    Files.createDirectories(output.getParent());

    int totalRuns = fleets.length * solvers.length;
    int run = 0;
    var environment =
        String.format(
            Locale.ROOT,
            "%s,%s,%s,%d",
            Runtime.version(),
            System.getProperty("os.name"),
            System.getProperty("os.arch"),
            Runtime.getRuntime().maxMemory());
    System.out.printf("Barcelona benchmark · %d runs%n", totalRuns);
    try (var csv = Files.newBufferedWriter(output)) {
      csv.write(HEADER);
      csv.newLine();
      for (String fleet : fleets) {
        int couriers = Integer.parseInt(fleet);
        for (var solver : solvers) {
          System.out.printf("Run %d of %d%n", ++run, totalRuns);
          var config =
              scenario(
                  orders,
                  couriers,
                  solver,
                  recordings.resolve(solver.id() + "-" + couriers + ".json.gz"));
          var recording = BarcelonaDay.record(config);
          String row =
              String.format(
                  Locale.ROOT,
                  "%s,%d,%d,%d,%d,%.6f,%s",
                  solver,
                  orders,
                  couriers,
                  recording.acceptedOrders(),
                  recording.pendingOrders(),
                  recording.solverSeconds(),
                  environment);
          csv.write(row);
          csv.newLine();
          csv.flush();
          System.out.println(row);
        }
      }
    }
    System.out.printf("Benchmark CSV saved to %s%n", output);
  }

  static BarcelonaDay.Config scenario(
      int orders, int couriers, AlgorithmPolicy solver, Path output) {
    return BarcelonaDay.Config.parseExample(
        new String[] {
          "--orders=" + orders,
          "--couriers=" + couriers,
          "--solver=" + solver.name(),
          "--output=" + output
        });
  }

  private static AlgorithmPolicy[] solvers(String selector) {
    return switch (selector) {
      case "all" -> AlgorithmPolicy.values();
      case "pairs", "mip" ->
          Arrays.stream(AlgorithmPolicy.values())
              .filter(
                  solver ->
                      solver
                              .bundledCapabilities()
                              .contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS)
                          == selector.equals("mip"))
              .toArray(AlgorithmPolicy[]::new);
      default -> new AlgorithmPolicy[] {AlgorithmPolicy.valueOf(selector.toUpperCase(Locale.ROOT))};
    };
  }
}
