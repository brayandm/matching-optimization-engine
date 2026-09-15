package io.github.brayandm.matching.solver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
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
import org.junit.jupiter.api.Test;

class SolverBundleTest {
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
      assertEquals(options.getAllowedAlgorithms(), Set.of(plan.algorithm(), other.algorithm()));
      assertTrue(plan.estimatedComplexity() <= other.estimatedComplexity().orElseThrow());
      var restricted = options.getAllowedAlgorithms();
      options.setAllowedAlgorithms(Set.of(AlgorithmPolicy.HOPCROFT_KARP));
      assertThrows(UnsupportedSolverException.class, () -> session.solve(options));
      options.setAlgorithm(AlgorithmPolicy.AUTO);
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
      assertEquals(AlgorithmPolicy.CUSTOM, plan.algorithm());
      assertEquals("example.discovered", plan.solverId());
      var solved = session.solve(options);
      assertEquals(MatchingAlgorithm.Status.OPTIMAL, solved.status());
      solved.result().orElseThrow().close();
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
