package io.github.brayandm.matching.milp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Solution;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.hopcroftkarp.HopcroftKarpMatchingAlgorithm;
import io.github.brayandm.matching.hungarian.HungarianMatchingAlgorithm;
import io.github.brayandm.matching.mincostmaxflow.MinCostMaxFlowMatchingAlgorithm;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SolverAgreementTest {
  private final MatchingAlgorithm scip = new ScipMatchingAlgorithm();
  private final List<MatchingAlgorithm> adapters =
      List.of(
          new HopcroftKarpMatchingAlgorithm(),
          new HungarianMatchingAlgorithm(),
          new MinCostMaxFlowMatchingAlgorithm());

  @Test
  void agreesWithScipOnSmallPairProblemsForEveryObjective() {
    var random = new Random(4233);
    for (int trial = 0; trial < 42; trial++) {
      var left = nodes(random, trial % 3);
      var right = nodes(random, trial % 3);
      var candidates = new HashMap<Integer, AssignmentCandidate<Integer, Integer>>();
      int edgeCount = random.nextInt(1, 19);
      for (int i = 0; i < edgeCount; i++) {
        int cost = random.nextInt(-8, 9);
        candidates.put(
            i,
            new AssignmentCandidate<>(
                Set.of(random.nextInt(left.size())),
                Set.of(random.nextInt(right.size())),
                random.nextInt(4),
                cost));
      }
      var problem = new Problem<>(left, right, candidates);
      for (var objective : ObjectivePolicy.values()) {
        var expected = scip.solve(problem, objective);
        for (var adapter : adapters) {
          if (!adapter.capabilities().containsAll(problem.requiredCapabilities(objective)))
            continue;
          var result = adapter.solve(problem, objective);
          String context = adapter.algorithm() + " " + objective + " trial " + trial;
          assertEquals(expected.status(), result.status(), context);
          assertEquals(
              score(problem, objective, expected), score(problem, objective, result), context);
        }
      }
    }
  }

  @Test
  void sideCoverageCountsRepeatedPairUsesWithCostTieBreak() {
    var problem =
        new Problem<>(
            Map.of(0, new Node(3, 0, 1)),
            Map.of(0, new Node(3, 0, 0), 1, new Node(1, 4, 0)),
            Map.of(
                0, new AssignmentCandidate<>(Set.of(0), Set.of(0), 3, 5),
                1, new AssignmentCandidate<>(Set.of(0), Set.of(1), 1, 5)));
    var leftCost = ObjectivePolicy.MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST;
    var totalCost = ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;
    var flow = new MinCostMaxFlowMatchingAlgorithm();

    assertEquals(
        Set.of(
            Capability.ASSIGNMENT_CANDIDATE_MULTIPLE_USES,
            Capability.NODE_CAPACITY,
            Capability.NODE_MIN_PARTICIPATIONS,
            Capability.NODE_PRIORITIES),
        problem.requiredCapabilities(leftCost));
    assertEquals(Map.of(0, 2, 1, 1), flow.solve(problem, leftCost).selectedCounts());
    assertEquals(Map.of(0, 2, 1, 1), flow.solve(problem, totalCost).selectedCounts());
    assertEquals(
        score(problem, leftCost, scip.solve(problem, leftCost)),
        score(problem, leftCost, flow.solve(problem, leftCost)));
  }

  @Test
  void repeatedGroupUsesContributeTheSizeOfTheSelectedSide() {
    var problem =
        new Problem<>(
            Map.of(0, new Node(3, 0, 0), 1, new Node(2, 0, 0)),
            Map.of(0, new Node(3, 0, 0)),
            Map.of(
                0, new AssignmentCandidate<>(Set.of(0), Set.of(0), 3, 0),
                1, new AssignmentCandidate<>(Set.of(0, 1), Set.of(0), 2, 5)));
    var left = ObjectivePolicy.MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST;
    var right = ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST;

    assertTrue(
        problem.requiredCapabilities(left).contains(Capability.MAXIMIZE_SIDE_PARTICIPATIONS));
    assertEquals(Map.of(0, 1, 1, 2), scip.solve(problem, left).selectedCounts());
    assertEquals(Map.of(0, 3), scip.solve(problem, right).selectedCounts());
  }

  @Test
  void automaticPlanningFiltersByFeaturesAndComparesWork() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    for (int i = 0; i < 32; i++) {
      engine.addLeftNode(i, "left", new NodeOptions());
      engine.addRightNode(i, "right", new NodeOptions());
      engine.addPairNode("pair" + i, i, i, i);
    }

    try (var session = engine.createMatchingSession()) {
      assertEquals(AlgorithmPolicy.HOPCROFT_KARP, session.plan(new SolveOptions()).algorithm());
      var cost =
          new SolveOptions().setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
      var sparse = session.plan(cost);
      var forcedHungarian =
          session.plan(
              new SolveOptions()
                  .setObjective(cost.getObjective())
                  .setAlgorithm(AlgorithmPolicy.HUNGARIAN));
      assertEquals(AlgorithmPolicy.MIN_COST_MAX_FLOW, sparse.algorithm());
      assertEquals(Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS), sparse.requiredCapabilities());
      assertTrue(sparse.estimatedComplexity() < forcedHungarian.estimatedComplexity());

      for (int l = 0; l < 32; l++) {
        for (int r = 0; r < 32; r++) {
          if (l != r) session.addPairNode(l + ":" + r, l, r, l * r);
        }
      }
      assertEquals(AlgorithmPolicy.HUNGARIAN, session.plan(cost).algorithm());

      session.addAssignmentCandidate(
          new io.github.brayandm.matching.core.AssignmentCandidate<>(
              "group", Set.of(0, 1), Set.of(0), 0));
      assertEquals(AlgorithmPolicy.MIP, session.plan(cost).algorithm());
    }
  }

  private static Map<Integer, Node> nodes(Random random, int mode) {
    var nodes = new HashMap<Integer, Node>();
    int size = random.nextInt(1, 6);
    for (int i = 0; i < size; i++) {
      int capacity = mode == 0 ? random.nextInt(4) : random.nextInt(2);
      int minimum = mode == 0 && random.nextBoolean() ? random.nextInt(capacity + 2) : 0;
      int priority = mode == 1 ? 0 : random.nextInt(9);
      nodes.put(i, new Node(capacity, priority, minimum));
    }
    return nodes;
  }

  private static Score score(
      Problem<Integer, Integer, Integer> problem,
      ObjectivePolicy objective,
      Solution<Integer> solution) {
    var left = new HashMap<Integer, Integer>();
    var right = new HashMap<Integer, Integer>();
    double cost = 0;
    long coverage = 0;
    for (var entry : solution.selectedCounts().entrySet()) {
      var candidate = problem.assignmentCandidates().get(entry.getKey());
      int count = entry.getValue();
      assertTrue(count > 0 && count <= candidate.maxUses());
      candidate.leftIds().forEach(id -> left.merge(id, count, Integer::sum));
      candidate.rightIds().forEach(id -> right.merge(id, count, Integer::sum));
      cost += candidate.cost() * count;
      coverage +=
          (long) count
              * objective.coverageWeight(candidate.leftIds().size(), candidate.rightIds().size());
    }
    if (solution.status() == MatchingAlgorithm.Status.OPTIMAL) {
      validateLoads(problem.left(), left);
      validateLoads(problem.right(), right);
    }
    for (int id : left.keySet()) cost -= problem.left().get(id).priority();
    for (int id : right.keySet()) cost -= problem.right().get(id).priority();
    return new Score(coverage, objective.minimizesCost() ? cost : 0);
  }

  private static void validateLoads(Map<Integer, Node> nodes, Map<Integer, Integer> load) {
    nodes.forEach(
        (id, node) -> {
          int count = load.getOrDefault(id, 0);
          assertTrue(count >= node.minParticipations() && count <= node.capacity());
        });
  }

  private record Score(long coverage, double cost) {}
}
