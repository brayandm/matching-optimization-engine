package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.hopcroftkarp.HopcroftKarpMatchingAlgorithm;
import io.github.brayandm.matching.hungarian.HungarianMatchingAlgorithm;
import io.github.brayandm.matching.milp.ScipMatchingAlgorithm;
import io.github.brayandm.matching.mincostmaxflow.MinCostMaxFlowMatchingAlgorithm;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/** Measures solve time against each adapter's uncalibrated operation estimate. */
public final class SolverCalibration {
  private static final long BATCH_TARGET_NANOS = 25_000_000;
  private static final int WARMUP_BATCHES = 4;
  private static final int MEASURED_BATCHES = 7;
  private static final double REFERENCE_OPERATIONS_PER_SECOND = 1_000_000_000.0;
  private static volatile int consumed;

  private SolverCalibration() {}

  /** Runs the fixed set of calibration workloads and prints TSV measurements and multipliers. */
  public static void main(String[] args) {
    var solvers =
        List.of(
            new HopcroftKarpMatchingAlgorithm(),
            new HungarianMatchingAlgorithm(),
            new MinCostMaxFlowMatchingAlgorithm(),
            new ScipMatchingAlgorithm());
    var workloads =
        List.of(
            workload("unit-16-sparse", 16, 16, 0.16, Kind.UNIT),
            workload("unit-25-sparse", 25, 25, 0.15, Kind.UNIT),
            workload("unit-50-sparse", 50, 50, 0.08, Kind.UNIT),
            workload("unit-100-sparse", 100, 100, 0.035, Kind.UNIT),
            workload("unit-25-dense", 25, 25, 0.85, Kind.UNIT),
            workload("unit-50-dense", 50, 50, 0.80, Kind.UNIT),
            workload("weighted-25-sparse", 25, 25, 0.14, Kind.WEIGHTED),
            workload("weighted-50-sparse", 50, 50, 0.08, Kind.WEIGHTED),
            workload("weighted-25-dense", 25, 25, 0.85, Kind.WEIGHTED),
            workload("weighted-30x75", 30, 75, 0.17, Kind.WEIGHTED),
            workload("capacitated-25-sparse", 25, 25, 0.15, Kind.CAPACITATED),
            workload("capacitated-30-dense", 30, 30, 0.70, Kind.CAPACITATED),
            workload("groups-18-sparse", 18, 18, 0.10, Kind.GROUPS));
    System.out.println(
        "algorithm\tworkload\tcandidates\titerations\testimatedOperations\tmedianNanos\tratio");
    for (var solver : solvers) {
      var algorithm = solver.algorithm().orElseThrow();
      var ratios = new ArrayList<Double>();
      for (var workload : workloads) {
        var required = workload.problem().requiredCapabilities(workload.objective());
        if (!solver.capabilities().containsAll(required)) continue;

        double operations = solver.estimateOperations(workload.problem(), workload.objective());
        int iterations = selectBatchSize(solver, workload);
        for (int i = 0; i < WARMUP_BATCHES; i++) runBatch(solver, workload, iterations);
        var samples = new double[MEASURED_BATCHES];
        for (int i = 0; i < samples.length; i++) {
          samples[i] = (double) runBatch(solver, workload, iterations) / iterations;
        }
        double nanos = median(samples);
        double ratio = (nanos / 1_000_000_000.0) * REFERENCE_OPERATIONS_PER_SECOND / operations;
        ratios.add(ratio);
        System.out.printf(
            Locale.ROOT,
            "%s\t%s\t%d\t%d\t%.6g\t%.6g\t%.6g%n",
            algorithm,
            workload.name(),
            workload.problem().assignmentCandidates().size(),
            iterations,
            operations,
            nanos,
            ratio);
      }
      double multiplier = median(ratios.stream().mapToDouble(Double::doubleValue).toArray());
      System.out.printf(Locale.ROOT, "MULTIPLIER\t%s\t%.8g%n", algorithm, multiplier);
    }
    System.out.printf(Locale.ROOT, "CHECKSUM\t%d%n", consumed);
  }

  private static int selectBatchSize(MatchingAlgorithm solver, Workload workload) {
    int iterations = 1;
    while (iterations < 8192 && runBatch(solver, workload, iterations) < BATCH_TARGET_NANOS) {
      iterations *= 2;
    }
    return iterations;
  }

  private static long runBatch(MatchingAlgorithm solver, Workload workload, int iterations) {
    int totalSelected = 0;
    long start = System.nanoTime();
    for (int i = 0; i < iterations; i++) {
      var result = solver.solve(workload.problem(), workload.objective());
      if (result.status() != Status.OPTIMAL) {
        throw new IllegalStateException(workload.name() + " produced " + result.status());
      }
      totalSelected += result.selectedCounts().size();
    }
    long elapsed = System.nanoTime() - start;
    consumed = totalSelected;
    return elapsed;
  }

  private static double median(double[] samples) {
    Arrays.sort(samples);
    int middle = samples.length / 2;
    return samples.length % 2 == 0 ? (samples[middle - 1] + samples[middle]) / 2 : samples[middle];
  }

  private static Workload workload(
      String name, int leftSize, int rightSize, double density, Kind kind) {
    var random = new Random(18_581L + name.hashCode());
    var left = new LinkedHashMap<Integer, Node>();
    var right = new LinkedHashMap<Integer, Node>();
    var edges = new LinkedHashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    for (int l = 0; l < leftSize; l++) left.put(l, node(kind, l < rightSize));
    for (int r = 0; r < rightSize; r++) right.put(r, node(kind, r < leftSize));
    for (int l = 0; l < leftSize; l++) {
      for (int r = 0; r < rightSize; r++) {
        if (l != r && random.nextDouble() >= density) continue;
        boolean group = kind == Kind.GROUPS && l != r;
        var leftIds = group ? Set.of(l, (l + 1) % leftSize) : Set.of(l);
        int maxUses = kind == Kind.CAPACITATED ? 3 : 1;
        int cost = kind == Kind.UNIT ? 0 : random.nextInt(-25, 26);
        edges.put(edges.size(), new AssignmentCandidate<>(leftIds, Set.of(r), maxUses, cost));
      }
    }
    var objective =
        kind == Kind.UNIT
            ? ObjectivePolicy.MAXIMIZE_COVERAGE
            : ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;
    return new Workload(name, new Problem<>(left, right, edges), objective);
  }

  private static Node node(Kind kind, boolean hasDiagonal) {
    return switch (kind) {
      case UNIT, WEIGHTED -> new Node(1, 0, 0);
      case CAPACITATED -> new Node(4, 2, hasDiagonal ? 1 : 0);
      case GROUPS -> new Node(2, 0, 0);
    };
  }

  private enum Kind {
    UNIT,
    WEIGHTED,
    CAPACITATED,
    GROUPS
  }

  private record Workload(
      String name, Problem<Integer, Integer, Integer> problem, ObjectivePolicy objective) {}
}
