package io.github.brayandm.matching.benchmark;

import com.uber.h3core.H3Core;
import io.github.brayandm.matching.benchmark.CourierTrial.Sample;
import io.github.brayandm.matching.benchmark.CourierWorkload.City;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class CourierBenchmark {
  private static final String COLUMNS =
      "population,workers,capacity,algorithm,repeat,seed,cells,requests,empty,optimal,feasible,"
          + "not_solved,infeasible,edges,proposed,claimed,conflicts,offered_eta_s,claimed_eta_s,"
          + "load_s,elapsed_s,requests_s,claims_s,p50_ms,p95_ms,p99_ms,lookup_p95_ms,"
          + "capture_p95_ms,build_p95_ms,solve_p95_ms,claim_p95_ms";
  private static final List<AlgorithmPolicy> SOLVERS =
      List.of(
          AlgorithmPolicy.MIN_COST_MAX_FLOW,
          AlgorithmPolicy.HUNGARIAN,
          AlgorithmPolicy.SCIP,
          AlgorithmPolicy.CP_SAT,
          AlgorithmPolicy.HIGHS);

  private CourierBenchmark() {}

  public static void main(String[] args) throws Exception {
    var config = Config.parse(args);
    var h3 = H3Core.newInstance();
    var output = config.output().toAbsolutePath();
    Files.createDirectories(output);
    var workload = new CourierWorkload(h3, config.cities(), Integer.MAX_VALUE);
    Files.writeString(output.resolve("metadata.txt"), config.metadata(workload));
    workload.writeSample(
        output, Math.min(config.sampleSize(), config.populations().getFirst()), config.seed());
    var warmup = new CourierWorkload(h3, config.cities(), 3);
    try (var csv = new PrintWriter(Files.newBufferedWriter(output.resolve("results.csv")))) {
      csv.println(COLUMNS);
      for (int population : config.populations()) {
        for (int workers : config.workers()) {
          for (int capacity : List.of(1, config.capacity())) {
            for (int repeat = 1; repeat <= config.repeats(); repeat++) {
              long seed = config.seed() + repeat - 1;
              var zones =
                  workload.requests(config.requests(), seed ^ 0xAB90L, config.hotspotPercent());
              for (var solver : config.solvers()) {
                if (capacity > 1
                    && !solver.bundledCapabilities().contains(Capability.NODE_CAPACITY)) continue;
                warmUp(config, warmup, capacity, workers, seed, solver);
                var result =
                    CourierTrial.run(
                        workload,
                        zones,
                        population,
                        capacity,
                        workers,
                        seed,
                        solver,
                        config.limit());
                writeRow(
                    csv,
                    population,
                    workers,
                    capacity,
                    solver,
                    repeat,
                    seed,
                    workload.cellCount(),
                    result);
                csv.flush();
                if (csv.checkError()) throw new IOException("Could not write benchmark CSV");
              }
            }
          }
        }
      }
    }
    System.out.println("Results: " + output);
  }

  private static void warmUp(
      Config config,
      CourierWorkload workload,
      int capacity,
      int workers,
      long seed,
      AlgorithmPolicy solver)
      throws Exception {
    if (config.warmup() == 0) return;
    CourierTrial.run(
        workload,
        workload.requests(config.warmup(), seed ^ 0xF113L, config.hotspotPercent()),
        1_000,
        capacity,
        Math.min(workers, config.warmup()),
        seed,
        solver,
        config.limit());
  }

  private static void writeRow(
      PrintWriter csv,
      int population,
      int workers,
      int capacity,
      AlgorithmPolicy solver,
      int repeat,
      long seed,
      int cells,
      CourierTrial result) {
    long proposed = result.sum(Sample::proposed);
    long claimed = result.sum(Sample::claimedCount);
    int requests = result.samples().size();
    csv.printf(
        Locale.ROOT,
        "%d,%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,"
            + "%.6f,%.6f,%.3f,%.3f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f%n",
        population,
        workers,
        capacity,
        solver,
        repeat,
        seed,
        cells,
        requests,
        result.count(null),
        result.count(Status.OPTIMAL),
        result.count(Status.FEASIBLE),
        result.count(Status.NOT_SOLVED),
        result.count(Status.INFEASIBLE),
        result.sum(Sample::edges),
        proposed,
        claimed,
        proposed - claimed,
        result.sum(Sample::offeredEtaSeconds),
        result.sum(Sample::claimedEtaSeconds),
        result.loadSeconds(),
        result.elapsedSeconds(),
        requests / result.elapsedSeconds(),
        claimed / result.elapsedSeconds(),
        result.percentile(Sample::total, .50, false),
        result.percentile(Sample::total, .95, false),
        result.percentile(Sample::total, .99, false),
        result.percentile(Sample::lookup, .95, false),
        result.percentile(Sample::capture, .95, true),
        result.percentile(Sample::build, .95, true),
        result.percentile(Sample::solve, .95, true),
        result.percentile(Sample::claim, .95, true));
    System.out.printf(
        Locale.ROOT,
        "%,d/side · %d workers · cap %d · %s · %.0f requests/s · %,d claims%n",
        population,
        workers,
        capacity,
        solver,
        requests / result.elapsedSeconds(),
        claimed);
  }

  private record Config(
      List<Integer> populations,
      List<Integer> workers,
      List<AlgorithmPolicy> solvers,
      int requests,
      int repeats,
      int capacity,
      List<City> cities,
      int sampleSize,
      int warmup,
      int hotspotPercent,
      long seed,
      Duration limit,
      Path output) {
    static Config parse(String[] args) {
      var options = new HashMap<String, String>();
      for (var arg : args) {
        var pair = arg.split("=", 2);
        if (pair.length != 2
            || !pair[0].startsWith("--")
            || pair[1].isBlank()
            || options.putIfAbsent(pair[0].substring(2), pair[1]) != null) {
          throw new IllegalArgumentException("Expected unique --option=value, got " + arg);
        }
      }
      var populations = numbers(take(options, "populations", "100000"));
      var workers = numbers(take(options, "workers", "1,4,8"));
      int requests = integer(options, "requests", 160, 1);
      int repeats = integer(options, "repeats", 1, 1);
      int capacity = integer(options, "courier-capacity", 3, 2);
      var cityNames = take(options, "cities", "all");
      var cities =
          cityNames.equalsIgnoreCase("all")
              ? List.of(City.values())
              : Arrays.stream(cityNames.split(",", -1))
                  .map(name -> City.valueOf(name.toUpperCase(Locale.ROOT)))
                  .distinct()
                  .toList();
      int sampleSize = integer(options, "sample-size", 200, 1);
      int warmup = integer(options, "warmup", 16, 0);
      int hotspotPercent = integer(options, "hotspot-percent", 25, 0);
      if (hotspotPercent > 100)
        throw new IllegalArgumentException("hotspot-percent must not exceed 100");
      long seed = Long.parseLong(take(options, "seed", "4271"));
      var limit = Duration.ofMillis(integer(options, "time-limit-ms", 1500, 1));
      var output = Path.of(take(options, "output", "build/reports/courier"));
      var algorithms = take(options, "solvers", "all");
      var solvers =
          algorithms.equals("all")
              ? SOLVERS
              : Arrays.stream(algorithms.split(",", -1))
                  .map(AlgorithmPolicy::valueOf)
                  .distinct()
                  .toList();
      if (!options.isEmpty())
        throw new IllegalArgumentException("Unknown options: " + options.keySet());
      if (!SOLVERS.containsAll(solvers))
        throw new IllegalArgumentException("Expected cost-aware solvers: " + SOLVERS);
      if (workers.stream().anyMatch(n -> n > requests)) {
        throw new IllegalArgumentException("Workers per trial cannot exceed the request count");
      }
      return new Config(
          populations,
          workers,
          solvers,
          requests,
          repeats,
          capacity,
          cities,
          sampleSize,
          warmup,
          hotspotPercent,
          seed,
          limit,
          output);
    }

    private static List<Integer> numbers(String values) {
      return Arrays.stream(values.split(",", -1))
          .map(Integer::parseInt)
          .distinct()
          .peek(number -> requireMinimum(number, values, 1))
          .toList();
    }

    private static int integer(
        Map<String, String> options, String name, int fallback, int minimum) {
      return requireMinimum(
          Integer.parseInt(take(options, name, Integer.toString(fallback))), name, minimum);
    }

    private static int requireMinimum(int value, String name, int minimum) {
      if (value < minimum)
        throw new IllegalArgumentException(name + " must be at least " + minimum);
      return value;
    }

    private static String take(Map<String, String> options, String name, String fallback) {
      return options.containsKey(name) ? options.remove(name) : fallback;
    }

    String metadata(CourierWorkload workload) {
      return """
          date=%s
          cpu=%s
          processors=%d
          os=%s %s
          java=%s
          heap_mib=%d
          seed=%d
          h3_resolution=%d
          city_cells=%s
          warmup=%d
          hotspot_percent=%d
          time_limit_ms=%d
          """
          .formatted(
              Instant.now(),
              cpuName(),
              Runtime.getRuntime().availableProcessors(),
              System.getProperty("os.name"),
              System.getProperty("os.arch"),
              System.getProperty("java.runtime.version"),
              Runtime.getRuntime().maxMemory() / (1024 * 1024),
              seed,
              CourierWorkload.RESOLUTION,
              workload.cellCounts(),
              warmup,
              hotspotPercent,
              limit.toMillis());
    }

    private static String cpuName() {
      var cpuInfo = Path.of("/proc/cpuinfo");
      if (Files.isReadable(cpuInfo)) {
        try (var lines = Files.lines(cpuInfo)) {
          return lines
              .filter(line -> line.startsWith("model name"))
              .map(line -> line.substring(line.indexOf(':') + 1).strip())
              .findFirst()
              .orElse(System.getProperty("os.arch"));
        } catch (IOException e) {
          return System.getProperty("os.arch");
        }
      }
      return System.getProperty("os.arch");
    }
  }
}
