package io.github.brayandm.matching.hopcroftkarp;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Maximizes cardinality on a bipartite graph through shortest augmenting paths. */
public final class HopcroftKarpMatchingAlgorithm implements MatchingAlgorithm {
  // See the benchmark module README for the calibration method and measurements.
  private static final double COMPLEXITY_MULTIPLIER = 34.0;

  /** Creates a stateless adapter. */
  public HopcroftKarpMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.HOPCROFT_KARP);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.HOPCROFT_KARP.bundledCapabilities();
  }

  @Override
  public Optional<String> calibrationCpu() {
    return Optional.of(BUILT_IN_CALIBRATION_CPU);
  }

  @Override
  public double complexityMultiplier() {
    return COMPLEXITY_MULTIPLIER;
  }

  @Override
  public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    double vertices = (double) problem.left().size() + problem.right().size();
    int smallerSide = Math.min(problem.left().size(), problem.right().size());
    return (vertices + problem.assignmentCandidates().size()) * Math.sqrt(Math.max(1, smallerSide));
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
    return solve(problem, objective, SolveDeadline.unlimited());
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective, SolveDeadline deadline) {
    if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
    var required = problem.requiredCapabilities(objective);
    if (!capabilities().containsAll(required)) {
      throw new UnsupportedSolverException("Hopcroft–Karp cannot solve " + required);
    }
    var left = new HashMap<LID, Integer>();
    var right = new HashMap<RID, Integer>();
    var edges = new ArrayList<List<Edge<CID>>>();
    for (LID id : problem.left().keySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      left.put(id, edges.size());
      edges.add(new ArrayList<>());
    }
    for (RID id : problem.right().keySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      right.put(id, right.size());
    }
    for (var entry : problem.assignmentCandidates().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var edge = entry.getValue();
      if (problem.availableUses(edge) > 0) {
        int from = left.get(edge.leftIds().iterator().next());
        int to = right.get(edge.rightIds().iterator().next());
        edges.get(from).add(new Edge<>(to, entry.getKey()));
      }
    }
    return new Matching<>(edges, right.size(), deadline).solve();
  }

  private record Edge<CID>(int to, CID id) {}

  private static final class Matching<CID> {
    private final List<List<Edge<CID>>> edges;
    private final List<Edge<CID>> selected;
    private final int[] owner;
    private final int[] distance;
    private final int[] cursor;
    private final int[] path;
    private final SolveDeadline deadline;

    Matching(List<List<Edge<CID>>> edges, int rightSize, SolveDeadline deadline) {
      this.edges = edges;
      this.deadline = deadline;
      selected = new ArrayList<>(java.util.Collections.nCopies(edges.size(), null));
      owner = new int[rightSize];
      Arrays.fill(owner, -1);
      distance = new int[edges.size()];
      cursor = new int[edges.size()];
      path = new int[edges.size()];
    }

    Solution<CID> solve() {
      while (true) {
        int shortest = layers();
        if (shortest == -1) return selection(false);
        if (shortest == Integer.MAX_VALUE) return selection(true);
        Arrays.fill(cursor, 0);
        for (int from = 0; from < selected.size(); from++) {
          if (deadline.isExpired()) return selection(false);
          if (selected.get(from) == null && !augment(from, shortest)) return selection(false);
        }
      }
    }

    private Solution<CID> selection(boolean optimal) {
      var counts = new HashMap<CID, Integer>();
      for (var edge : selected) {
        if (edge != null) counts.put(edge.id(), 1);
      }
      var status =
          optimal ? Status.OPTIMAL : counts.isEmpty() ? Status.NOT_SOLVED : Status.FEASIBLE;
      return new Solution<>(status, counts);
    }

    private int layers() {
      var queue = new ArrayDeque<Integer>();
      Arrays.fill(distance, Integer.MAX_VALUE);
      for (int from = 0; from < selected.size(); from++) {
        if (deadline.isExpired()) return -1;
        if (selected.get(from) == null) {
          distance[from] = 0;
          queue.add(from);
        }
      }
      int shortest = Integer.MAX_VALUE;
      while (!queue.isEmpty()) {
        if (deadline.isExpired()) return -1;
        int from = queue.remove();
        int next = distance[from] + 1;
        if (next > shortest) continue;
        for (var edge : edges.get(from)) {
          if (deadline.isExpired()) return -1;
          int matched = owner[edge.to()];
          if (matched < 0) {
            shortest = next;
          } else if (next < shortest && distance[matched] == Integer.MAX_VALUE) {
            distance[matched] = next;
            queue.add(matched);
          }
        }
      }
      return shortest;
    }

    private boolean augment(int root, int shortest) {
      if (distance[root] == Integer.MAX_VALUE) return true;
      int depth = 0;
      path[0] = root;
      while (depth >= 0) {
        if (deadline.isExpired()) return false;
        int from = path[depth];
        var neighbors = edges.get(from);
        if (cursor[from] == neighbors.size()) {
          distance[from] = Integer.MAX_VALUE;
          depth--;
          continue;
        }
        var edge = neighbors.get(cursor[from]++);
        int matched = owner[edge.to()];
        int next = distance[from] + 1;
        if (matched < 0 && next == shortest) {
          for (int level = depth; level >= 0; level--) {
            int previous = path[level];
            var replacement = edges.get(previous).get(cursor[previous] - 1);
            selected.set(previous, replacement);
            owner[replacement.to()] = previous;
          }
          return true;
        }
        if (matched >= 0 && next < shortest && distance[matched] == next) {
          path[++depth] = matched;
        }
      }
      return true;
    }
  }
}
