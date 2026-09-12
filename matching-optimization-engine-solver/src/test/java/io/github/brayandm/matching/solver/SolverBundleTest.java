package io.github.brayandm.matching.solver;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class SolverBundleTest {
  @Test
  void discoversTheBundledAdaptersAndACustomProviderWithItsOwnId() {
    var installed =
        ServiceLoader.load(MatchingAlgorithm.class).stream()
            .map(ServiceLoader.Provider::get)
            .map(MatchingAlgorithm::solverId)
            .collect(Collectors.toSet());
    assertEquals(
        Set.of("hopcroft-karp", "hungarian", "min-cost-max-flow", "mip", "example.discovered"),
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
