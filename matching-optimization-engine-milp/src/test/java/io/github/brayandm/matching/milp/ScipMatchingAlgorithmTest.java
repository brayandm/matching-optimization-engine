package io.github.brayandm.matching.milp;

import static io.github.brayandm.matching.core.policies.ObjectivePolicy.MAXIMIZE_COVERAGE;
import static io.github.brayandm.matching.core.policies.ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;
import static io.github.brayandm.matching.core.policies.ObjectivePolicy.MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST;
import static io.github.brayandm.matching.core.policies.ObjectivePolicy.MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScipMatchingAlgorithmTest {
  private final MatchingAlgorithm algorithm = new ScipMatchingAlgorithm();

  @Test
  void solvesSessionInputAndReturnsCountsTheSessionCanConsume() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions().setCapacity(3));
    engine.addRightNode(10, "job", new NodeOptions().setCapacity(4).setRequired(true));
    engine.addPairNode("repeat", 1, 10, new AssignmentCandidateOptions().setMaxUses(2));
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);

    try (var session = engine.createMatchingSession(options)) {
      var solution =
          session.solve(
              new SolveOptions().setAlgorithm(AlgorithmPolicy.MIP).setObjective(MAXIMIZE_COVERAGE));
      assertEquals(AlgorithmPolicy.MIP, algorithm.algorithm());
      assertEquals(Status.OPTIMAL, solution.status());
      var result = solution.result().orElseThrow();
      assertEquals(Map.of("repeat", 2), result.selectedAssignmentCounts());
      assertTrue(result.consume());
    }
  }

  @Test
  void sessionCanRetryAfterAnUnavailableAlgorithmOrAnInfeasibleSolve() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions().setRequired(true));
    try (var session = engine.createMatchingSession()) {
      assertThrows(
          UnsupportedSolverException.class,
          () -> session.solve(new SolveOptions().setAlgorithm(AlgorithmPolicy.HUNGARIAN)));
      var infeasible = session.solve(new SolveOptions());
      assertEquals(Status.INFEASIBLE, infeasible.status());
      assertTrue(infeasible.result().isEmpty());

      session.addRightNode(2, "job", new NodeOptions());
      session.addPairNode("local", 1, 2);
      var solved = session.solve(new SolveOptions());
      assertEquals(Status.OPTIMAL, solved.status());
      assertEquals(Map.of("local", 1), solved.result().orElseThrow().selectedAssignmentCounts());
      assertThrows(IllegalStateException.class, () -> session.solve(new SolveOptions()));
    }
  }

  @Test
  void choosesAnAtomicGroupAccordingToTheRequestedSide() {
    var unit = new Node(1, 0, false);
    var problem =
        new Problem<>(
            Map.of(1, unit, 2, unit),
            Map.of(10, unit, 20, unit),
            Map.of(
                "left", new AssignmentCandidate<>(Set.of(1, 2), Set.of(10), 1, 100),
                "right", new AssignmentCandidate<>(Set.of(1), Set.of(10, 20), 1, 0)));

    var left = algorithm.solve(problem, MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST);
    var right = algorithm.solve(problem, MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST);
    assertEquals(Status.OPTIMAL, left.status());
    assertEquals(Status.OPTIMAL, right.status());
    assertEquals(Map.of("left", 1), left.selectedCounts());
    assertEquals(Map.of("right", 1), right.selectedCounts());
  }

  @Test
  void minimizesDecimalCostAfterMaximizingUsesAndAwardsPriorityOncePerNode() {
    var preferred = new Node(2, 0.75, false);
    var job = new Node(2, 0, false);
    var problem =
        new Problem<>(
            Map.of(1, preferred, 2, preferred),
            Map.of(10, job),
            Map.of(
                "cheaper", new AssignmentCandidate<>(Set.of(1), Set.of(10), 2, 0.2),
                "pricier", new AssignmentCandidate<>(Set.of(2), Set.of(10), 2, 0.4)));

    var solution = algorithm.solve(problem, MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    assertEquals(Status.OPTIMAL, solution.status());
    assertEquals(Map.of("cheaper", 1, "pricier", 1), solution.selectedCounts());
  }

  @Test
  void maximizesUsesThenMinimizesCostAcrossOverlappingRepeatableGroups() {
    var problem =
        new Problem<>(
            Map.of(1, new Node(4, 0, false), 2, new Node(3, 0, false)),
            Map.of(10, new Node(4, 0, false), 20, new Node(3, 0, false)),
            Map.of(
                "left-group", new AssignmentCandidate<>(Set.of(1, 2), Set.of(10), 2, 2),
                "right-budget", new AssignmentCandidate<>(Set.of(1), Set.of(10, 20), 1, 4),
                "right-standard", new AssignmentCandidate<>(Set.of(1), Set.of(10, 20), 3, 9),
                "pair", new AssignmentCandidate<>(Set.of(2), Set.of(20), 3, 1)));

    var solution = algorithm.solve(problem, MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);

    assertEquals(Status.OPTIMAL, solution.status());
    // Five uses saturate all four nodes. The cheaper right group can supply only one use.
    assertEquals(
        Map.of("left-group", 2, "right-budget", 1, "right-standard", 1, "pair", 1),
        solution.selectedCounts());
  }

  @Test
  void coversARequiredNodeAndPrefersAMoreExpensiveGroupWithHighPriority() {
    var right = Map.of(10, new Node(3, 0, false), 20, new Node(3, 0, false));
    var groups =
        Map.of(
            "cheap", new AssignmentCandidate<>(Set.of(1, 2), Set.of(10, 20), 3, 2),
            "priority", new AssignmentCandidate<>(Set.of(1, 3), Set.of(10, 20), 2, 8),
            "required", new AssignmentCandidate<>(Set.of(1, 4), Set.of(10, 20), 1, 20));
    var withoutPriority =
        Map.of(
            1,
            new Node(3, 0, false),
            2,
            new Node(3, 0, false),
            3,
            new Node(2, 0, false),
            4,
            new Node(1, 0, true));
    var withPriority =
        Map.of(
            1,
            new Node(3, 0, false),
            2,
            new Node(3, 0, false),
            3,
            new Node(2, 10, false),
            4,
            new Node(1, 0, true));

    var baseline =
        algorithm.solve(
            new Problem<>(withoutPriority, right, groups), MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    var prioritized =
        algorithm.solve(
            new Problem<>(withPriority, right, groups), MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);

    assertEquals(Status.OPTIMAL, baseline.status());
    assertEquals(Map.of("cheap", 2, "required", 1), baseline.selectedCounts());
    assertEquals(Status.OPTIMAL, prioritized.status());
    // The bonus offsets one expensive use. Repeating that group adds cost without another bonus.
    assertEquals(Map.of("cheap", 1, "priority", 1, "required", 1), prioritized.selectedCounts());
  }

  @Test
  void reportsInfeasibleWhenRequiredCoverageCannotBeSatisfied() {
    var problem =
        new Problem<Integer, Integer, String>(
            Map.of(1, new Node(1, 0, true)), Map.of(10, new Node(1, 0, false)), Map.of());

    var solution = algorithm.solve(problem, MAXIMIZE_COVERAGE);
    assertEquals(Status.INFEASIBLE, solution.status());
    assertTrue(solution.selectedCounts().isEmpty());
  }

  @Test
  void returnsAnOptimalEmptyResultForAnEmptyProblem() {
    var problem = new Problem<Integer, Integer, String>(Map.of(), Map.of(), Map.of());
    var solution = algorithm.solve(problem, MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    assertEquals(Status.OPTIMAL, solution.status());
    assertTrue(solution.selectedCounts().isEmpty());
  }
}
