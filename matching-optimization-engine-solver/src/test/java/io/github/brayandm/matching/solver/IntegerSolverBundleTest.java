package io.github.brayandm.matching.solver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingPlan.RejectionReason;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Solution;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.time.Duration;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class IntegerSolverBundleTest {
  private static final ObjectivePolicy COST = ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;

  @ParameterizedTest
  @EnumSource(
      value = AlgorithmPolicy.class,
      names = {"CP_SAT", "HIGHS"})
  void solvesRepeatableGroupsWithMinimumsAndOneTimePriority(AlgorithmPolicy policy) {
    var solver = adapter(policy);
    var problem =
        new Problem<>(
            Map.of(
                1,
                new Node(3, 0, 0),
                2,
                new Node(3, 0, 0),
                3,
                new Node(2, 1.1, 0),
                4,
                new Node(1, 0, 1)),
            Map.of(10, new Node(3, 0, 0), 20, new Node(3, 0, 0)),
            Map.of(
                "cheap", new AssignmentCandidate<>(Set.of(1, 2), Set.of(10, 20), 3, 0.2),
                "priority", new AssignmentCandidate<>(Set.of(1, 3), Set.of(10, 20), 2, 0.8),
                "required", new AssignmentCandidate<>(Set.of(1, 4), Set.of(10, 20), 1, 2)));
    var expected = new Solution<>(Status.OPTIMAL, Map.of("cheap", 1, "priority", 1, "required", 1));
    assertEquals(expected, adapter(AlgorithmPolicy.SCIP).solve(problem, COST));
    assertEquals(expected, solver.solve(problem, COST));

    boolean preserved = false;
    for (int checks = 1; checks < 100; checks++) {
      var left = new AtomicInteger(checks);
      var result =
          solver.solve(problem, COST, () -> left.getAndDecrement() > 0 ? 10_000_000_000L : 0);
      if (result.status() == Status.OPTIMAL) {
        assertEquals(expected, result);
        break;
      }
      if (result.status() == Status.FEASIBLE) {
        assertEquals(
            3, result.selectedCounts().values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(1, result.selectedCounts().get("required"));
        preserved = true;
      } else {
        assertEquals(Status.NOT_SOLVED, result.status());
      }
    }
    assertTrue(preserved, "A timeout between objectives must preserve the coverage incumbent");
  }

  @ParameterizedTest
  @EnumSource(
      value = AlgorithmPolicy.class,
      names = {"CP_SAT", "HIGHS"})
  void honorsExplicitSelectionAndZeroDeadline(AlgorithmPolicy policy) {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    engine.addPairNode("pair", 1, 2);

    try (var session = engine.createMatchingSession()) {
      var options = new SolveOptions().setAlgorithm(policy).setTimeLimit(Duration.ZERO);
      assertEquals(policy, session.plan(options).algorithm().orElseThrow());
      var interrupted = session.solve(options);
      assertEquals(Status.NOT_SOLVED, interrupted.status());
      assertTrue(interrupted.result().isEmpty());

      var solved = session.solve(options.setTimeLimit(Duration.ofSeconds(10)));
      assertEquals(Status.OPTIMAL, solved.status());
      try (var result = solved.result().orElseThrow()) {
        assertEquals(Map.of("pair", 1), result.selectedAssignmentCounts());
      }
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = AlgorithmPolicy.class,
      names = {"CP_SAT", "HIGHS"})
  void reportsAnImpossibleMinimum(AlgorithmPolicy policy) {
    var problem =
        new Problem<>(
            Map.of(1, new Node(2, 0, 2)),
            Map.of(2, new Node(1, 0, 0)),
            Map.of("pair", new AssignmentCandidate<>(Set.of(1), Set.of(2), 1, 0)));
    assertEquals(new Solution<>(Status.INFEASIBLE, Map.of()), adapter(policy).solve(problem, COST));
  }

  @Test
  void cpSatPreservesSmallDecimalCostDifferences() {
    var node = new Node(1, 0, 0);
    var problem =
        new Problem<>(
            Map.of(1, node),
            Map.of(2, node, 3, node),
            Map.of(
                "cheaper", new AssignmentCandidate<>(Set.of(1), Set.of(2), 1, 0.1),
                "pricier",
                    new AssignmentCandidate<>(Set.of(1), Set.of(3), 1, 0.10000000000000002)));
    assertEquals(
        new Solution<>(Status.OPTIMAL, Map.of("cheaper", 1)),
        adapter(AlgorithmPolicy.CP_SAT).solve(problem, COST));
  }

  @Test
  void plannerSkipsCpSatWhenExactCostScalingExceedsItsRange() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions().setCapacity(512));
    engine.addRightNode(2, "right", new NodeOptions().setCapacity(512));
    engine.addPairNode(
        "huge", 1, 2, new AssignmentCandidateOptions().setCost(1L << 53).setMaxUses(512));
    engine.addPairNode("regular", 1, 2, 1);

    try (var session = engine.createMatchingSession()) {
      var options = new SolveOptions().setObjective(COST);
      var cpSat =
          session.plan(options).alternatives().stream()
              .filter(alternative -> alternative.algorithm().orElse(null) == AlgorithmPolicy.CP_SAT)
              .findFirst()
              .orElseThrow();
      assertEquals(RejectionReason.OBJECTIVE_UNSUPPORTED, cpSat.reason());
      assertFalse(cpSat.compatible());
      assertTrue(cpSat.estimatedSeconds().isEmpty());
      assertThrows(
          UnsupportedSolverException.class,
          () -> session.plan(options.setAlgorithm(AlgorithmPolicy.CP_SAT)));
      assertEquals(
          AlgorithmPolicy.CP_SAT,
          session
              .plan(options.setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE))
              .algorithm()
              .orElseThrow());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = AlgorithmPolicy.class,
      names = {"SCIP", "HIGHS"})
  void floatingPointMipPreservesSmallCostDifferencesOrRejectsTheObjective(AlgorithmPolicy policy) {
    var solver = adapter(policy);
    var node = new Node(1, 0, 0);
    for (boolean swapped : new boolean[] {false, true}) {
      var small =
          new Problem<>(
              Map.of(1, node),
              Map.of(2, node, 3, node),
              Map.of(
                  "a",
                  new AssignmentCandidate<>(Set.of(1), Set.of(2), 1, swapped ? 1e-10 : 0),
                  "b",
                  new AssignmentCandidate<>(Set.of(1), Set.of(3), 1, swapped ? 0 : 1e-10)));
      assertTrue(solver.supportsObjective(small, COST));
      assertEquals(
          new Solution<>(Status.OPTIMAL, Map.of(swapped ? "b" : "a", 1)),
          solver.solve(small, COST));
    }

    var large =
        new Problem<>(
            Map.of(1, node),
            Map.of(2, node, 3, node),
            Map.of(
                "a",
                new AssignmentCandidate<>(Set.of(1), Set.of(2), 1, 1_000_000_000_000_000d),
                "b",
                new AssignmentCandidate<>(Set.of(1), Set.of(3), 1, 1_000_000_000_000_001d)));
    assertFalse(solver.supportsObjective(large, COST));
    assertThrows(UnsupportedSolverException.class, () -> solver.solve(large, COST));
    assertEquals(Status.OPTIMAL, solver.solve(large, ObjectivePolicy.MAXIMIZE_COVERAGE).status());
  }

  private static MatchingAlgorithm adapter(AlgorithmPolicy policy) {
    return ServiceLoader.load(MatchingAlgorithm.class).stream()
        .map(ServiceLoader.Provider::get)
        .filter(solver -> solver.algorithm().orElse(null) == policy)
        .findFirst()
        .orElseThrow();
  }
}
