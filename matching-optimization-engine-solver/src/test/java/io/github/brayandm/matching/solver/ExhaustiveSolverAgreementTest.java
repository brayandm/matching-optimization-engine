package io.github.brayandm.matching.solver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ExhaustiveSolverAgreementTest {
  private static final int NODES_PER_SIDE = 3;

  @ParameterizedTest
  @EnumSource(AlgorithmPolicy.class)
  void agreesWithAnIndependentExhaustiveOracle(AlgorithmPolicy policy) {
    var solver =
        ServiceLoader.load(MatchingAlgorithm.class).stream()
            .map(ServiceLoader.Provider::get)
            .filter(adapter -> adapter.algorithm().orElse(null) == policy)
            .findFirst()
            .orElseThrow();
    var random = new SplittableRandom(0);
    for (var objective : ObjectivePolicy.values()) {
      for (int sample = 0; sample < 16; sample++) {
        var problem = generate(random, solver.capabilities(), sample);
        String label = policy + " " + objective + " sample " + sample + " " + problem;
        var expected = new Oracle(problem, objective).best();
        var result = solver.solve(problem, objective);
        if (expected == null) {
          assertEquals(Status.INFEASIBLE, result.status(), label);
          assertTrue(result.selectedCounts().isEmpty(), label);
        } else {
          assertEquals(Status.OPTIMAL, result.status(), label);
          assertEquals(expected, evaluate(problem, objective, result.selectedCounts()), label);
        }
      }
    }
  }

  private static Problem<Integer, Integer, Integer> generate(
      SplittableRandom random, Set<Capability> features, int sample) {
    var left = nodes(random, features);
    var right = nodes(random, features);
    var candidates = new HashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    // Include an empty graph for every objective and vary density and capabilities after it.
    for (int id = 0; id < (sample == 0 ? 0 : 1 + sample % 7); id++) {
      candidates.put(
          id,
          new AssignmentCandidate<>(
              participants(random, features),
              participants(random, features),
              features.contains(Capability.ASSIGNMENT_CANDIDATE_MULTIPLE_USES)
                  ? random.nextInt(1, 3)
                  : 1,
              features.contains(Capability.ASSIGNMENT_CANDIDATE_COSTS)
                  ? random.nextInt(-8, 9)
                  : 0));
    }
    return new Problem<>(left, right, candidates);
  }

  private static Map<Integer, Node> nodes(SplittableRandom random, Set<Capability> features) {
    var nodes = new HashMap<Integer, Node>();
    for (int id = 0; id < NODES_PER_SIDE; id++) {
      int capacity = random.nextInt(features.contains(Capability.NODE_CAPACITY) ? 3 : 2);
      int minimum =
          features.contains(Capability.NODE_MIN_PARTICIPATIONS) && random.nextInt(4) == 0
              ? random.nextInt(1, 3)
              : 0;
      int priority = features.contains(Capability.NODE_PRIORITIES) ? random.nextInt(6) : 0;
      nodes.put(id, new Node(capacity, priority, minimum));
    }
    return nodes;
  }

  private static Set<Integer> participants(SplittableRandom random, Set<Capability> features) {
    int first = random.nextInt(NODES_PER_SIDE);
    if (!features.contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS) || random.nextBoolean()) {
      return Set.of(first);
    }
    return Set.of(first, (first + random.nextInt(1, NODES_PER_SIDE)) % NODES_PER_SIDE);
  }

  private static Score evaluate(
      Problem<Integer, Integer, Integer> problem,
      ObjectivePolicy objective,
      Map<Integer, Integer> counts) {
    var left = new int[NODES_PER_SIDE];
    var right = new int[NODES_PER_SIDE];
    var leftCovered = new HashSet<Integer>();
    var rightCovered = new HashSet<Integer>();
    long cost = 0;
    int uses = 0;
    for (var entry : counts.entrySet()) {
      var candidate = problem.assignmentCandidates().get(entry.getKey());
      int count = entry.getValue();
      if (candidate == null || count <= 0 || count > candidate.maxUses()) return null;
      uses += count;
      cost += (long) candidate.cost() * count;
      for (var id : candidate.leftIds()) {
        left[id] += count;
        if (leftCovered.add(id)) cost -= (long) problem.left().get(id).priority();
      }
      for (var id : candidate.rightIds()) {
        right[id] += count;
        if (rightCovered.add(id)) cost -= (long) problem.right().get(id).priority();
      }
    }
    if (exceedsNodeLimits(problem.left(), left) || exceedsNodeLimits(problem.right(), right))
      return null;
    int covered =
        switch (objective) {
          case MAXIMIZE_LEFT_COVERAGE, MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST ->
              java.util.Arrays.stream(left).sum();
          case MAXIMIZE_RIGHT_COVERAGE, MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST ->
              java.util.Arrays.stream(right).sum();
          default -> uses;
        };
    return new Score(covered, objective.minimizesCost() ? cost : 0);
  }

  private static boolean exceedsNodeLimits(Map<Integer, Node> nodes, int[] uses) {
    for (var entry : nodes.entrySet()) {
      var node = entry.getValue();
      if (uses[entry.getKey()] < node.minParticipations() || uses[entry.getKey()] > node.capacity())
        return true;
    }
    return false;
  }

  private record Score(int coverage, long cost) {
    boolean improves(Score incumbent) {
      return incumbent == null
          || coverage > incumbent.coverage
          || (coverage == incumbent.coverage && cost < incumbent.cost);
    }
  }

  private static final class Oracle {
    private final Problem<Integer, Integer, Integer> problem;
    private final ObjectivePolicy objective;
    private final List<Integer> ids;
    private final Map<Integer, Integer> counts = new HashMap<>();
    private Score best;

    Oracle(Problem<Integer, Integer, Integer> problem, ObjectivePolicy objective) {
      this.problem = problem;
      this.objective = objective;
      ids = new ArrayList<>(problem.assignmentCandidates().keySet());
    }

    Score best() {
      enumerate(0);
      return best;
    }

    private void enumerate(int index) {
      if (index == ids.size()) {
        var score = evaluate(problem, objective, counts);
        if (score != null && score.improves(best)) best = score;
        return;
      }
      int id = ids.get(index);
      enumerate(index + 1);
      for (int count = 1; count <= problem.assignmentCandidates().get(id).maxUses(); count++) {
        counts.put(id, count);
        enumerate(index + 1);
      }
      counts.remove(id);
    }
  }
}
