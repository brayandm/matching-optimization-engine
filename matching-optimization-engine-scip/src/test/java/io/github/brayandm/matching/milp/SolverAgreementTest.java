package io.github.brayandm.matching.milp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingPlan;
import io.github.brayandm.matching.core.MatchingPlan.Alternative;
import io.github.brayandm.matching.core.MatchingPlan.RejectionReason;
import io.github.brayandm.matching.core.MatchingSession;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.mincostmaxflow.MinCostMaxFlowMatchingAlgorithm;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SolverAgreementTest {
  private final MatchingAlgorithm scip = new ScipMatchingAlgorithm();

  @Test
  void aZeroTimeLimitLeavesTheSessionOpenForAllAdapters() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(0, "left", new NodeOptions());
    engine.addRightNode(0, "right", new NodeOptions());
    engine.addPairNode("pair", 0, 0);
    try (var session = engine.createMatchingSession()) {
      var options = new SolveOptions();
      assertThrows(
          IllegalArgumentException.class, () -> options.setTimeLimit(Duration.ofNanos(-1)));
      var automatic = session.solve(options.setTimeLimit(Duration.ZERO));
      assertEquals(Status.NOT_SOLVED, automatic.status());
      assertTrue(automatic.result().isEmpty());
      for (var algorithm :
          List.of(
              AlgorithmPolicy.HOPCROFT_KARP,
              AlgorithmPolicy.HUNGARIAN,
              AlgorithmPolicy.MIN_COST_MAX_FLOW,
              AlgorithmPolicy.SCIP)) {
        var interrupted =
            session.solve(options.setAlgorithm(algorithm).setTimeLimit(Duration.ZERO));
        assertEquals(Status.NOT_SOLVED, interrupted.status(), algorithm.name());
        assertTrue(interrupted.result().isEmpty());
      }
      var solved = session.solve(options.clearTimeLimit());
      assertEquals(Status.OPTIMAL, solved.status());
      try (var selection = solved.result().orElseThrow()) {
        assertEquals(Map.of("pair", 1), selection.selectedAssignmentCounts());
      }
    }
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
    var objective = ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;

    boolean foundIncumbent = false;
    for (int steps = 0; steps < 20; steps++) {
      var remaining = new AtomicInteger(steps);
      var result =
          scip.solve(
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

  @Test
  void flowRejectsCompetingMandatoryNodesWhenTheirCommonNeighborHasOneSlot() {
    var problem =
        new Problem<>(
            Map.of(0, new Node(1, 0, 1), 1, new Node(1, 0, 1)),
            Map.of(0, new Node(1, 0, 0)),
            Map.of(
                0, new AssignmentCandidate<>(Set.of(0), Set.of(0), 1, 0),
                1, new AssignmentCandidate<>(Set.of(1), Set.of(0), 1, 0)));
    for (var objective : ObjectivePolicy.values()) {
      var scipSolution = scip.solve(problem, objective);
      var flow = new MinCostMaxFlowMatchingAlgorithm().solve(problem, objective);
      assertEquals(Status.INFEASIBLE, scipSolution.status());
      assertEquals(Status.INFEASIBLE, flow.status());
      assertTrue(flow.selectedCounts().isEmpty());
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
    assertEquals(Map.of(0, 2, 1, 1), scip.solve(problem, leftCost).selectedCounts());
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
      assertChoosesLowestEstimate(
          session,
          ObjectivePolicy.MAXIMIZE_COVERAGE,
          AlgorithmPolicy.HOPCROFT_KARP,
          AlgorithmPolicy.HUNGARIAN,
          AlgorithmPolicy.MIN_COST_MAX_FLOW,
          AlgorithmPolicy.SCIP);
      var costObjective = ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;
      var cost = new SolveOptions().setObjective(costObjective);
      assertEquals(
          Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS), session.plan(cost).requiredCapabilities());
      assertThrows(
          UnsupportedSolverException.class,
          () ->
              session.plan(
                  new SolveOptions()
                      .setObjective(costObjective)
                      .setAlgorithm(AlgorithmPolicy.HOPCROFT_KARP)));
      assertChoosesLowestEstimate(
          session,
          costObjective,
          AlgorithmPolicy.HUNGARIAN,
          AlgorithmPolicy.MIN_COST_MAX_FLOW,
          AlgorithmPolicy.SCIP);
      var rejected = session.plan(cost).alternatives().getLast();
      assertEquals(AlgorithmPolicy.HOPCROFT_KARP, rejected.algorithm().orElseThrow());
      assertEquals(RejectionReason.MISSING_CAPABILITIES, rejected.reason());
      assertEquals(Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS), rejected.missingCapabilities());
      assertTrue(rejected.estimatedComplexity().isEmpty());

      for (int l = 0; l < 32; l++) {
        for (int r = 0; r < 32; r++) {
          if (l != r) session.addPairNode(l + ":" + r, l, r, l * r);
        }
      }
      assertChoosesLowestEstimate(
          session,
          costObjective,
          AlgorithmPolicy.HUNGARIAN,
          AlgorithmPolicy.MIN_COST_MAX_FLOW,
          AlgorithmPolicy.SCIP);

      session.addAssignmentCandidate(
          new io.github.brayandm.matching.core.AssignmentCandidate<>(
              "group", Set.of(0, 1), Set.of(0), 0));
      var groupPlan = session.plan(cost);
      assertEquals(AlgorithmPolicy.SCIP, groupPlan.algorithm().orElseThrow());
      assertEquals(5, groupPlan.alternatives().size());
      assertTrue(
          groupPlan.alternatives().stream()
              .filter(Alternative::installed)
              .allMatch(
                  alternative ->
                      alternative
                          .missingCapabilities()
                          .contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS)));
      assertTrue(
          session
              .plan(new SolveOptions().setAlgorithm(AlgorithmPolicy.SCIP))
              .alternatives()
              .isEmpty());
    }
  }

  @Test
  void explainsTiesInTheEstimatedRuntime() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    try (var session = engine.createMatchingSession()) {
      var plan = session.plan(new SolveOptions());
      assertEquals(AlgorithmPolicy.HOPCROFT_KARP, plan.algorithm().orElseThrow());
      var tied = plan.alternatives().getFirst();
      assertEquals(AlgorithmPolicy.HUNGARIAN, tied.algorithm().orElseThrow());
      assertEquals(RejectionReason.TIE_BREAK, tied.reason());
      assertEquals(plan.estimatedSeconds(), tied.estimatedSeconds().orElseThrow());
    }
  }

  private static void assertChoosesLowestEstimate(
      MatchingSession<?, ?, ?, ?, ?> session,
      ObjectivePolicy objective,
      AlgorithmPolicy... eligible) {
    var automatic = session.plan(new SolveOptions().setObjective(objective));
    double lowest =
        Stream.of(eligible)
            .map(
                algorithm ->
                    session.plan(
                        new SolveOptions().setObjective(objective).setAlgorithm(algorithm)))
            .mapToDouble(MatchingPlan::estimatedComplexity)
            .min()
            .orElseThrow();
    assertEquals(lowest, automatic.estimatedComplexity());
    assertEquals(lowest / 1_000_000_000.0, automatic.estimatedSeconds());
    assertEquals("Intel Core Ultra 7 258V", automatic.calibrationCpu().orElseThrow());
    assertTrue(
        Stream.of(eligible)
            .anyMatch(algorithm -> algorithm == automatic.algorithm().orElseThrow()));
    var compatible =
        automatic.alternatives().stream()
            .filter(Alternative::installed)
            .filter(Alternative::compatible)
            .toList();
    assertEquals(eligible.length - 1, compatible.size());
    var estimates =
        compatible.stream().mapToDouble(a -> a.estimatedSeconds().orElseThrow()).boxed().toList();
    assertEquals(estimates.stream().sorted().toList(), estimates);
    assertEquals(compatible, automatic.alternatives().subList(0, compatible.size()));
    assertTrue(
        compatible.stream()
            .allMatch(
                alternative ->
                    List.of(RejectionReason.SLOWER_ESTIMATE, RejectionReason.TIE_BREAK)
                        .contains(alternative.reason())));
  }
}
