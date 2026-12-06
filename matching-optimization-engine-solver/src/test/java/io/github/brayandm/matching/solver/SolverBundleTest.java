package io.github.brayandm.matching.solver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingPlan;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.EnumSet;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SolverBundleTest {
  @Test
  void mixesPoliciesAndLocalSolversAndExtendsAutomaticSelection() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    engine.addPairNode("pair", 1, 2);
    var fast = new FastSolver();
    var options = new SolveOptions().onlySolvers(AlgorithmPolicy.SCIP, fast, OtherSolver.class);

    try (var session = engine.createMatchingSession()) {
      var plan = session.plan(options);
      assertFalse(options.isAutomaticSolverSelection());
      assertEquals(fast.solverId(), plan.solverId());
      assertEquals(
          Set.of(AlgorithmPolicy.SCIP.id(), OtherSolver.class.getName()),
          plan.alternatives().stream()
              .map(MatchingPlan.Alternative::solverId)
              .collect(Collectors.toSet()));

      options.onlySolvers(OtherSolver.class);
      assertEquals(OtherSolver.class.getName(), session.plan(options).solverId());
      options.extendSolvers(fast);
      assertTrue(options.isAutomaticSolverSelection());
      var extended = session.plan(options);
      assertEquals(fast.solverId(), extended.solverId());
      var ids = extended.alternatives().stream().map(MatchingPlan.Alternative::solverId).toList();
      assertTrue(ids.containsAll(Set.of("hungarian", "example.discovered")));
      assertFalse(ids.contains(OtherSolver.class.getName()));

      options.extendSolvers(OtherSolver.class).extendSolvers(fast);
      var accumulated = session.plan(options);
      assertEquals(fast.solverId(), accumulated.solverId());
      assertTrue(
          accumulated.alternatives().stream()
              .anyMatch(alternative -> alternative.solverId().equals(OtherSolver.class.getName())));
      var defaultPlan = session.plan(new SolveOptions());
      assertFalse(
          Stream.concat(
                  Stream.of(defaultPlan.solverId()),
                  defaultPlan.alternatives().stream().map(MatchingPlan.Alternative::solverId))
              .anyMatch(fast.solverId()::equals));

      try (var result = session.solve(options).result().orElseThrow()) {
        assertEquals(Map.of("pair", 1), result.selectedAssignmentCounts());
      }
    }
  }

  @Test
  void rejectsInvalidSolverArgumentsWithoutReplacingTheSelection() {
    var fast = new FastSolver();
    var options = new SolveOptions().onlySolvers(fast);
    assertThrows(IllegalArgumentException.class, options::onlySolvers);
    assertThrows(IllegalArgumentException.class, () -> options.onlySolvers(String.class));
    assertThrows(
        IllegalArgumentException.class, () -> options.onlySolvers(MatchingAlgorithm.class));
    assertThrows(IllegalArgumentException.class, () -> options.extendSolvers(AlgorithmPolicy.SCIP));
    assertEquals(fast, options.getExplicitSolvers().getFirst());
  }

  @Test
  void comparesAndRunsOnlyAllowedAlgorithms() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    engine.addRightNode(3, "right", new NodeOptions());
    engine.addPairNode("cheap", 1, 2, 1);
    engine.addPairNode("expensive", 1, 3, 2);
    var allowed = EnumSet.of(AlgorithmPolicy.HUNGARIAN, AlgorithmPolicy.MIN_COST_MAX_FLOW);
    var options =
        new SolveOptions()
            .setSolverId("example.discovered")
            .setAllowedAlgorithms(allowed)
            .setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    allowed.clear();
    try (var session = engine.createMatchingSession()) {
      var plan = session.plan(options);
      assertEquals(1, plan.alternatives().size());
      var other = plan.alternatives().getFirst();
      assertEquals(
          options.getAllowedAlgorithms(),
          Set.of(plan.algorithm().orElseThrow(), other.algorithm().orElseThrow()));
      assertTrue(plan.estimatedComplexity() <= other.estimatedComplexity().orElseThrow());
      var restricted = options.getAllowedAlgorithms();
      options.setAllowedAlgorithms(Set.of(AlgorithmPolicy.HOPCROFT_KARP));
      assertThrows(UnsupportedSolverException.class, () -> session.solve(options));
      options.useAutomaticSolvers();
      assertTrue(options.isAutomaticSolverSelection());
      assertTrue(options.getAllowedAlgorithms().isEmpty());
      assertTrue(session.plan(options).alternatives().size() > 1);
      options.setAllowedAlgorithms(Set.of(AlgorithmPolicy.HUNGARIAN));
      options.setSolverId("example.discovered");
      assertTrue(options.getAllowedAlgorithms().isEmpty());

      options.setAllowedAlgorithms(restricted);
      try (var result = session.solve(options).result().orElseThrow()) {
        assertEquals(Map.of("cheap", 1), result.selectedAssignmentCounts());
      }
    }
  }

  @Test
  void discoversTheBundledAdaptersAndACustomProviderWithItsOwnId() {
    var installed =
        ServiceLoader.load(MatchingAlgorithm.class).stream()
            .map(ServiceLoader.Provider::get)
            .map(MatchingAlgorithm::solverId)
            .collect(Collectors.toSet());
    assertEquals(
        Set.of(
            "hopcroft-karp",
            "hungarian",
            "min-cost-max-flow",
            "scip",
            "cp-sat",
            "highs",
            "example.discovered"),
        installed);

    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    var options = new SolveOptions().setSolverId("example.discovered");
    try (var session = engine.createMatchingSession()) {
      var plan = session.plan(options);
      assertTrue(plan.algorithm().isEmpty());
      assertEquals("example.discovered", plan.solverId());
      var solved = session.solve(options);
      assertEquals(MatchingAlgorithm.Status.OPTIMAL, solved.status());
      solved.result().orElseThrow().close();
    }
  }

  public static class FastSolver implements MatchingAlgorithm {
    @Override
    public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
      return 0;
    }

    @Override
    public <LID, RID, CID> Solution<CID> solve(
        Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
      return new Solution<>(
          Status.OPTIMAL, Map.of(problem.assignmentCandidates().keySet().iterator().next(), 1));
    }
  }

  public static final class OtherSolver extends FastSolver {
    @Override
    public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
      return 1;
    }
  }

  public static final class DiscoveredSolver implements MatchingAlgorithm {
    @Override
    public String solverId() {
      return "example.discovered";
    }

    @Override
    public <LID, RID, CID> Solution<CID> solve(
        Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
      return new Solution<>(Status.OPTIMAL, Map.of());
    }
  }
}
