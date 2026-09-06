package io.github.brayandm.matching.hopcroftkarp;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Maximizes cardinality on a bipartite graph through shortest augmenting paths. */
public final class HopcroftKarpMatchingAlgorithm implements MatchingAlgorithm {
  /** Creates a stateless adapter. */
  public HopcroftKarpMatchingAlgorithm() {}

  @Override
  public AlgorithmPolicy algorithm() {
    return AlgorithmPolicy.HOPCROFT_KARP;
  }

  @Override
  public double estimateComplexity(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    double vertices = (double) problem.left().size() + problem.right().size();
    int smallerSide = Math.min(problem.left().size(), problem.right().size());
    return (vertices + problem.assignmentCandidates().size()) * Math.sqrt(Math.max(1, smallerSide));
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
    var required = problem.requiredCapabilities(objective);
    if (!capabilities().containsAll(required)) {
      throw new UnsupportedSolverException("Hopcroft–Karp cannot solve " + required);
    }
    var left = new HashMap<LID, Integer>();
    var right = new HashMap<RID, Integer>();
    var edges = new ArrayList<List<Edge<CID>>>();
    problem
        .left()
        .keySet()
        .forEach(
            id -> {
              left.put(id, edges.size());
              edges.add(new ArrayList<>());
            });
    problem.right().keySet().forEach(id -> right.put(id, right.size()));
    problem
        .assignmentCandidates()
        .forEach(
            (id, edge) -> {
              if (problem.availableUses(edge) > 0) {
                int from = left.get(edge.leftIds().iterator().next());
                int to = right.get(edge.rightIds().iterator().next());
                edges.get(from).add(new Edge<>(to, id));
              }
            });
    return new Solution<>(Status.OPTIMAL, new Matching<>(edges, right.size()).solve());
  }

  private record Edge<CID>(int to, CID id) {}

  private static final class Matching<CID> {
    private final List<List<Edge<CID>>> edges;
    private final List<Edge<CID>> selected;
    private final int[] owner;
    private final int[] distance;
    private final int[] cursor;
    private final int[] path;

    Matching(List<List<Edge<CID>>> edges, int rightSize) {
      this.edges = edges;
      selected = new ArrayList<>(java.util.Collections.nCopies(edges.size(), null));
      owner = new int[rightSize];
      Arrays.fill(owner, -1);
      distance = new int[edges.size()];
      cursor = new int[edges.size()];
      path = new int[edges.size()];
    }

    Map<CID, Integer> solve() {
      int shortest;
      while ((shortest = layers()) != Integer.MAX_VALUE) {
        Arrays.fill(cursor, 0);
        for (int from = 0; from < selected.size(); from++) {
          if (selected.get(from) == null) augment(from, shortest);
        }
      }
      var counts = new HashMap<CID, Integer>();
      for (var edge : selected) {
        if (edge != null) counts.put(edge.id(), 1);
      }
      return counts;
    }

    private int layers() {
      var queue = new ArrayDeque<Integer>();
      Arrays.fill(distance, Integer.MAX_VALUE);
      for (int from = 0; from < selected.size(); from++) {
        if (selected.get(from) == null) {
          distance[from] = 0;
          queue.add(from);
        }
      }
      int shortest = Integer.MAX_VALUE;
      while (!queue.isEmpty()) {
        int from = queue.remove();
        int next = distance[from] + 1;
        if (next > shortest) continue;
        for (var edge : edges.get(from)) {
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

    private void augment(int root, int shortest) {
      if (distance[root] == Integer.MAX_VALUE) return;
      int depth = 0;
      path[0] = root;
      while (depth >= 0) {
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
          return;
        }
        if (matched >= 0 && next < shortest && distance[matched] == next) {
          path[++depth] = matched;
        }
      }
    }
  }
}
