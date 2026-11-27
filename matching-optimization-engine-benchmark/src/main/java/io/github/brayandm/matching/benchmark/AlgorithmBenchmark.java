package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Random;
import java.util.ServiceLoader;
import java.util.Set;

/** Measures the bundled solver adapters directly on seeded bipartite graph problems. */
public final class AlgorithmBenchmark {
  private static final long SEED = 0;
  private static final int WARMUP_SOLVES = 10;
  private static final int MEASURED_SOLVES = 8;
  private static final int LARGE_GRAPH_NODES_PER_SIDE = 1024;
  private static final int MAX_EDGES_PER_LEFT = 16;
  private static final int LARGE_GRAPH_WARMUP_SOLVES = 2;
  private static final Duration SOLVE_TIME_LIMIT = Duration.ofMinutes(1);
  private static final ObjectivePolicy OBJECTIVE = ObjectivePolicy.MAXIMIZE_COVERAGE;

  private AlgorithmBenchmark() {}

  public static void main(String[] args) throws IOException {
    if (args.length != 1) {
      throw new IllegalArgumentException("Expected an output CSV path");
    }
    Path output = Path.of(args[0]);
    var solvers = new EnumMap<AlgorithmPolicy, MatchingAlgorithm>(AlgorithmPolicy.class);
    ServiceLoader.load(MatchingAlgorithm.class)
        .forEach(
            solver -> solver.algorithm().ifPresent(algorithm -> solvers.put(algorithm, solver)));
    if (solvers.size() != AlgorithmPolicy.values().length) {
      throw new IllegalStateException("The benchmark requires every bundled solver");
    }

    Files.createDirectories(output.toAbsolutePath().getParent());
    try (var writer = new PrintWriter(Files.newBufferedWriter(output))) {
      writer.println(
          "algorithm,left_nodes,right_nodes,edges,edges_per_left,seed,objective,warmup_solves,"
              + "solves,completed_solves,status,p50_ms,p95_ms,p99_ms,"
              + "available_processors,max_heap_bytes,java_version,os,architecture");
      for (var entry : solvers.entrySet()) {
        for (int nodesPerSide : new int[] {64, 256, LARGE_GRAPH_NODES_PER_SIDE}) {
          for (int edgesPerLeft = 2; edgesPerLeft <= MAX_EDGES_PER_LEFT; edgesPerLeft *= 2) {
            runCase(entry.getKey(), entry.getValue(), nodesPerSide, edgesPerLeft, writer);
          }
        }
      }
      if (writer.checkError()) {
        throw new IOException("Unable to write " + output);
      }
    }
    System.out.println("Results written to " + output);
  }

  private static Problem<Integer, Integer, Integer> graph(int nodesPerSide, int edgesPerLeft) {
    var random = new Random(SEED);
    var nodes = new LinkedHashMap<Integer, Node>();
    var edges = new LinkedHashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    for (int left = 0; left < nodesPerSide; left++) {
      nodes.put(left, new Node(1, 0, 0));
      var neighbors = new HashSet<Integer>();
      neighbors.add(left);
      while (neighbors.size() < edgesPerLeft) {
        neighbors.add(random.nextInt(nodesPerSide));
      }
      for (int right : neighbors.stream().sorted().toList()) {
        edges.put(edges.size(), new AssignmentCandidate<>(Set.of(left), Set.of(right), 1, 0));
      }
    }
    return new Problem<>(nodes, nodes, edges);
  }

  private static void runCase(
      AlgorithmPolicy algorithm,
      MatchingAlgorithm solver,
      int nodesPerSide,
      int edgesPerLeft,
      PrintWriter writer) {
    var problem = graph(nodesPerSide, edgesPerLeft);
    int edges = problem.assignmentCandidates().size();
    System.out.printf("%s: %,d nodes, %,d edges%n", algorithm.id(), 2 * nodesPerSide, edges);
    int warmup =
        nodesPerSide >= LARGE_GRAPH_NODES_PER_SIDE ? LARGE_GRAPH_WARMUP_SOLVES : WARMUP_SOLVES;
    boolean unlimited =
        algorithm == AlgorithmPolicy.CP_SAT
            && nodesPerSide == LARGE_GRAPH_NODES_PER_SIDE
            && edgesPerLeft == MAX_EDGES_PER_LEFT;
    var latencies = new long[MEASURED_SOLVES];
    if (!measure(solver, problem, warmup, latencies, unlimited)) {
      System.out.println("Repeating the workload to obtain optimal solutions");
      measure(solver, problem, warmup, latencies, true);
    }
    Arrays.sort(latencies);
    var runtime = Runtime.getRuntime();
    writer.printf(
        Locale.ROOT,
        "%s,%d,%d,%d,%d,%d,%s,%d,%d,%d,complete,%.4f,%.4f,%.4f,%d,%d,%s,%s,%s%n",
        algorithm.id(),
        nodesPerSide,
        nodesPerSide,
        edges,
        edgesPerLeft,
        SEED,
        OBJECTIVE,
        warmup,
        MEASURED_SOLVES,
        latencies.length,
        percentileMillis(latencies, 50),
        percentileMillis(latencies, 95),
        percentileMillis(latencies, 99),
        runtime.availableProcessors(),
        runtime.maxMemory(),
        Runtime.version(),
        System.getProperty("os.name"),
        System.getProperty("os.arch"));
    writer.flush();
  }

  private static boolean measure(
      MatchingAlgorithm solver,
      Problem<Integer, Integer, Integer> problem,
      int warmup,
      long[] latencies,
      boolean unlimited) {
    int attempts = warmup + latencies.length;
    for (int i = 0; i < attempts; i++) {
      long start = System.nanoTime();
      var deadline = unlimited ? SolveDeadline.unlimited() : SolveDeadline.start(SOLVE_TIME_LIMIT);
      var result = solver.solve(problem, OBJECTIVE, deadline);
      long elapsed = System.nanoTime() - start;
      if (!unlimited
          && (result.status() == Status.NOT_SOLVED || result.status() == Status.FEASIBLE)) {
        return false;
      }
      if (result.status() != Status.OPTIMAL
          || result.selectedCounts().size() != problem.left().size()) {
        throw new IllegalStateException("The solver did not return an optimal full matching");
      }
      if (i >= warmup) {
        latencies[i - warmup] = elapsed;
      }
      if (unlimited) {
        System.out.printf(
            Locale.ROOT, "Completed attempt %d/%d in %.2f s%n", i + 1, attempts, elapsed / 1e9);
      }
    }
    return true;
  }

  private static double percentileMillis(long[] sorted, int percentile) {
    int index = (int) Math.ceil(sorted.length * percentile / 100.0) - 1;
    return sorted[index] / 1_000_000.0;
  }
}
