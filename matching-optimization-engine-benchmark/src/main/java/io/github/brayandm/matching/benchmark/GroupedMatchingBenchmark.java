package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Stream;

/** Measures solvers on the same problems with groups, costs, and capacity constraints. */
public final class GroupedMatchingBenchmark {
  private static final long SEED = 0;
  private static final int WARMUP_SOLVES = 3;
  private static final int MEASURED_SOLVES = 8;
  private static final ObjectivePolicy OBJECTIVE =
      ObjectivePolicy.MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST;

  private GroupedMatchingBenchmark() {}

  public static void main(String[] args) throws IOException {
    if (args.length != 1) {
      throw new IllegalArgumentException("Expected an output CSV path");
    }
    Path output = Path.of(args[0]);
    var solvers =
        Stream.of(AlgorithmPolicy.SCIP, AlgorithmPolicy.CP_SAT, AlgorithmPolicy.HIGHS)
            .map(GroupedMatchingBenchmark::load)
            .toList();
    Files.createDirectories(output.toAbsolutePath().getParent());
    try (var writer = new PrintWriter(Files.newBufferedWriter(output))) {
      writer.println(
          "algorithm,left_nodes,right_nodes,candidates,group_candidates,reusable_candidates,"
              + "nodes_with_minimum,seed,objective,warmup_solves,solves,status,left_participations,"
              + "adjusted_cost,p50_ms,p95_ms,p99_ms,available_processors,max_heap_bytes,"
              + "java_version,os,architecture");
      runSuite(solvers, writer);
      if (writer.checkError()) {
        throw new IOException("Unable to write " + output);
      }
    }
    System.out.println("Results written to " + output);
  }

  private static MatchingAlgorithm load(AlgorithmPolicy policy) {
    return ServiceLoader.load(MatchingAlgorithm.class).stream()
        .map(ServiceLoader.Provider::get)
        .filter(solver -> solver.algorithm().orElse(null) == policy)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("Missing solver " + policy.id()));
  }

  private static void runSuite(List<MatchingAlgorithm> solvers, PrintWriter writer) {
    for (int nodes : new int[] {16, 32, 64, 128}) {
      for (int density : new int[] {2, 4}) {
        int candidates = nodes * density;
        var problem = generate(nodes / 2, candidates);
        System.out.printf("%d nodes, %d candidates%n", nodes, candidates);
        Score expected = null;
        for (var solver : solvers) {
          var measurement = measure(solver, problem);
          var score = measurement.score();
          if (expected != null && !expected.equals(score)) {
            throw new IllegalStateException("Solvers disagreed on the optimum");
          }
          expected = score;
          writeRow(writer, solver, problem, measurement);
          writer.flush();
        }
      }
    }
  }

  private static Problem<Integer, Integer, Integer> generate(int sideSize, int candidateCount) {
    var random = new Random(SEED);
    var left = nodes(random, sideSize);
    var right = nodes(random, sideSize);
    var candidates = new LinkedHashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    var seen = new HashSet<Participants>();
    for (int id = 0; id < sideSize; id++) {
      var participants = new Participants(Set.of(id), Set.of(id));
      seen.add(participants);
      // These disjoint pairs guarantee that all minimum participation constraints can be met.
      candidates.put(
          id,
          new AssignmentCandidate<>(
              participants.left(), participants.right(), 2, random.nextInt(-20, 51)));
    }
    while (candidates.size() < candidateCount) {
      int shape = (candidates.size() - sideSize) % 4;
      var participants =
          new Participants(
              sample(random, sideSize, 1 + shape % 2), sample(random, sideSize, 1 + shape / 2));
      if (seen.add(participants)) {
        candidates.put(
            candidates.size(),
            new AssignmentCandidate<>(
                participants.left(),
                participants.right(),
                random.nextInt(1, 4),
                random.nextInt(-20, 51)));
      }
    }
    return Problem.fromCandidates(left, right, candidates, candidate -> candidate);
  }

  private static Map<Integer, Node> nodes(Random random, int count) {
    var nodes = new LinkedHashMap<Integer, Node>();
    for (int id = 0; id < count; id++) {
      int capacity = random.nextInt(1, 4);
      int minimum = random.nextInt(4) == 0 ? random.nextInt(1, Math.min(2, capacity) + 1) : 0;
      nodes.put(id, new Node(capacity, random.nextInt(11), minimum));
    }
    return nodes;
  }

  private static Set<Integer> sample(Random random, int size, int count) {
    var ids = new HashSet<Integer>();
    while (ids.size() < count) {
      ids.add(random.nextInt(size));
    }
    return ids;
  }

  private static Measurement measure(
      MatchingAlgorithm solver, Problem<Integer, Integer, Integer> problem) {
    var times = new long[MEASURED_SOLVES];
    Score expected = null;
    System.out.printf(
        "  %s: starting %d solves%n", solver.solverId(), WARMUP_SOLVES + times.length);
    for (int i = 0; i < WARMUP_SOLVES + times.length; i++) {
      long start = System.nanoTime();
      var solution = solver.solve(problem, OBJECTIVE);
      long elapsed = System.nanoTime() - start;
      if (solution.status() != Status.OPTIMAL) {
        throw new IllegalStateException(solver.solverId() + " returned " + solution.status());
      }
      var actual = score(problem, solution.selectedCounts());
      if (expected != null && !expected.equals(actual)) {
        throw new IllegalStateException(solver.solverId() + " returned inconsistent objectives");
      }
      expected = actual;
      if (i >= WARMUP_SOLVES) {
        times[i - WARMUP_SOLVES] = elapsed;
      }
      if (elapsed >= 1_000_000_000L) {
        System.out.printf(
            Locale.ROOT,
            "    Solve %d/%d proved optimal in %.3f s%n",
            i + 1,
            WARMUP_SOLVES + times.length,
            elapsed / 1e9);
      }
    }
    Arrays.sort(times);
    System.out.printf(
        Locale.ROOT,
        "  %s: %d optimal solves, median %.3f ms%n",
        solver.solverId(),
        times.length,
        AlgorithmBenchmark.percentileMillis(times, 50));
    return new Measurement(expected, times);
  }

  private static Score score(
      Problem<Integer, Integer, Integer> problem, Map<Integer, Integer> selected) {
    var left = new int[problem.left().size()];
    var right = new int[problem.right().size()];
    int cost = 0;
    for (var entry : selected.entrySet()) {
      var candidate = problem.assignmentCandidates().get(entry.getKey());
      int count = entry.getValue();
      if (candidate == null || count <= 0 || count > candidate.maxUses()) {
        throw new IllegalStateException("Invalid candidate use count for " + entry.getKey());
      }
      cost += (int) candidate.cost() * count;
      candidate.leftIds().forEach(id -> left[id] += count);
      candidate.rightIds().forEach(id -> right[id] += count);
    }
    int adjustedCost =
        cost - coveredPriority(problem.left(), left) - coveredPriority(problem.right(), right);
    return new Score(Arrays.stream(left).sum(), adjustedCost);
  }

  private static int coveredPriority(Map<Integer, Node> nodes, int[] counts) {
    int priority = 0;
    for (var entry : nodes.entrySet()) {
      var node = entry.getValue();
      int count = counts[entry.getKey()];
      if (count < node.minParticipations() || count > node.capacity()) {
        throw new IllegalStateException("Invalid participation count for node " + entry.getKey());
      }
      if (count > 0) {
        priority += (int) node.priority();
      }
    }
    return priority;
  }

  private static void writeRow(
      PrintWriter writer,
      MatchingAlgorithm solver,
      Problem<Integer, Integer, Integer> problem,
      Measurement result) {
    var candidates = problem.assignmentCandidates().values();
    long groups =
        candidates.stream().filter(c -> c.leftIds().size() + c.rightIds().size() > 2).count();
    long reusable = candidates.stream().filter(c -> problem.availableUses(c) > 1).count();
    long minimums =
        problem.left().values().stream().filter(n -> n.minParticipations() > 0).count()
            + problem.right().values().stream().filter(n -> n.minParticipations() > 0).count();
    var runtime = Runtime.getRuntime();
    writer.printf(
        Locale.ROOT,
        "%s,%d,%d,%d,%d,%d,%d,%d,%s,%d,%d,optimal,%d,%d,%.4f,%.4f,%.4f,%d,%d,%s,%s,%s%n",
        solver.algorithm().orElseThrow().id(),
        problem.left().size(),
        problem.right().size(),
        candidates.size(),
        groups,
        reusable,
        minimums,
        SEED,
        OBJECTIVE,
        WARMUP_SOLVES,
        MEASURED_SOLVES,
        result.score().leftParticipations(),
        result.score().adjustedCost(),
        AlgorithmBenchmark.percentileMillis(result.times(), 50),
        AlgorithmBenchmark.percentileMillis(result.times(), 95),
        AlgorithmBenchmark.percentileMillis(result.times(), 99),
        runtime.availableProcessors(),
        runtime.maxMemory(),
        Runtime.version(),
        System.getProperty("os.name"),
        System.getProperty("os.arch"));
  }

  private record Participants(Set<Integer> left, Set<Integer> right) {}

  private record Score(int leftParticipations, int adjustedCost) {}

  private record Measurement(Score score, long[] times) {}
}
