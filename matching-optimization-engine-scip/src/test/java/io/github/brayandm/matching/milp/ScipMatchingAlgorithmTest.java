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
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScipMatchingAlgorithmTest {
  private final MatchingAlgorithm algorithm = new ScipMatchingAlgorithm();

  @Test
  void solvesSessionInputAndReturnsCountsTheSessionCanConsume() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions().setCapacity(3));
    engine.addRightNode(10, "job", new NodeOptions().setCapacity(4).setMinParticipations(2));
    engine.addPairNode("repeat", 1, 10, new AssignmentCandidateOptions().setMaxUses(2));
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);

    try (var session = engine.createMatchingSession(options)) {
      var solution =
          session.solve(
              new SolveOptions()
                  .setAlgorithm(AlgorithmPolicy.SCIP)
                  .setObjective(MAXIMIZE_COVERAGE));
      assertEquals(AlgorithmPolicy.SCIP, algorithm.algorithm().orElseThrow());
      assertEquals(Status.OPTIMAL, solution.status());
      try (var result = solution.result().orElseThrow()) {
        assertEquals(Map.of("repeat", 2), result.selectedAssignmentCounts());
        assertTrue(result.consume());
      }
    }
  }

  @Test
  void inScopeMinimumUsesAvailableCapacityAndBecomesFeasibleAfterRelease() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions().setCapacity(2));
    engine.addRightNode(10, "job", new NodeOptions().setCapacity(2).setMinParticipations(2));
    engine.addPairNode("repeat", 1, 10, new AssignmentCandidateOptions().setMaxUses(2));
    var reserve =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    var manual =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);

    try (var reserved = engine.createMatchingSession(reserve);
        var blocked = engine.createMatchingSession(manual)) {
      assertEquals(Status.INFEASIBLE, blocked.solve(new SolveOptions()).status());
      assertEquals(Status.OPTIMAL, reserved.solve(new SolveOptions()).status());
    }

    try (var available = engine.createMatchingSession(manual)) {
      var solution = available.solve(new SolveOptions());
      assertEquals(Status.OPTIMAL, solution.status());
      try (var result = solution.result().orElseThrow()) {
        assertEquals(Map.of("repeat", 2), result.selectedAssignmentCounts());
      }
    }
  }

  @Test
  void sessionCanRetryAfterAnIncompatibleAlgorithmOrAnInfeasibleSolve() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions().setCapacity(2));
    try (var session = engine.createMatchingSession()) {
      session.addRightNode(2, "job", new NodeOptions().setMinParticipations(2).setCapacity(2));
      assertThrows(
          UnsupportedSolverException.class,
          () -> session.solve(new SolveOptions().setAlgorithm(AlgorithmPolicy.HUNGARIAN)));
      session.addPairNode("local", 1, 2);
      var infeasible = session.solve(new SolveOptions());
      assertEquals(Status.INFEASIBLE, infeasible.status());
      assertTrue(infeasible.result().isEmpty());

      session.addPairNode("second", 1, 2);
      var solved = session.solve(new SolveOptions());
      assertEquals(Status.OPTIMAL, solved.status());
      try (var result = solved.result().orElseThrow()) {
        assertEquals(Map.of("local", 1, "second", 1), result.selectedAssignmentCounts());
        assertThrows(IllegalStateException.class, () -> session.solve(new SolveOptions()));
      }
    }
  }

  @Test
  void choosesAnAtomicGroupAccordingToTheRequestedSide() {
    var unit = new Node(1, 0, 0);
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
    var preferred = new Node(2, 0.75, 0);
    var job = new Node(2, 0, 0);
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
            Map.of(1, new Node(4, 0, 0), 2, new Node(3, 0, 0)),
            Map.of(10, new Node(4, 0, 0), 20, new Node(3, 0, 0)),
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
    var right = Map.of(10, new Node(3, 0, 0), 20, new Node(3, 0, 0));
    var groups =
        Map.of(
            "cheap", new AssignmentCandidate<>(Set.of(1, 2), Set.of(10, 20), 3, 2),
            "priority", new AssignmentCandidate<>(Set.of(1, 3), Set.of(10, 20), 2, 8),
            "required", new AssignmentCandidate<>(Set.of(1, 4), Set.of(10, 20), 1, 20));
    var withoutPriority =
        Map.of(
            1, new Node(3, 0, 0), 2, new Node(3, 0, 0), 3, new Node(2, 0, 0), 4, new Node(1, 0, 1));
    var withPriority =
        Map.of(
            1,
            new Node(3, 0, 0),
            2,
            new Node(3, 0, 0),
            3,
            new Node(2, 10, 0),
            4,
            new Node(1, 0, 1));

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
            Map.of(1, new Node(1, 0, 1)), Map.of(10, new Node(1, 0, 0)), Map.of());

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

  @Test
  void scipKeepsTheCoverageIncumbentWhenTheSharedBudgetExpires() {
    var node = new Node(1, 0, 0);
    var problem =
        new Problem<>(
            Map.of(0, node),
            Map.of(0, node),
            Map.of(
                0, new AssignmentCandidate<>(Set.of(0), Set.of(0), 1, 3),
                1, new AssignmentCandidate<>(Set.of(0), Set.of(0), 1, 1)));
    var objective = MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;

    boolean foundIncumbent = false;
    for (int steps = 0; steps < 20; steps++) {
      var remaining = new AtomicInteger(steps);
      var result =
          algorithm.solve(
              problem,
              objective,
              () -> remaining.getAndDecrement() > 0 ? Duration.ofSeconds(5).toNanos() : 0);
      if (result.status() == Status.FEASIBLE) {
        assertEquals(
            1, result.selectedCounts().values().stream().mapToInt(Integer::intValue).sum());
        foundIncumbent = true;
      } else if (result.status() == Status.OPTIMAL) {
        assertEquals(Map.of(1, 1), result.selectedCounts());
        assertTrue(foundIncumbent, "The cost pass must share the remaining coverage budget");
        return;
      } else {
        assertEquals(Status.NOT_SOLVED, result.status());
        assertTrue(result.selectedCounts().isEmpty());
      }
    }
    throw new AssertionError("SCIP did not complete with both passes enabled");
  }
}
