package io.github.brayandm.matching.hungarian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.MatchingPlan.RejectionReason;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.testing.SolverCorpus;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class HungarianCorpusTest {
  private static final HungarianMatchingAlgorithm SOLVER = new HungarianMatchingAlgorithm();

  @Test
  void returnsAFeasiblePartialMatchingWhenTimeRunsOut() {
    SolverCorpus.verifyInterruptedSolve(SOLVER, false);
  }

  @Test
  void plansExplainMissingAdaptersEvenWhenTheyCannotSupportTheProblem() {
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            value -> value, value -> value);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1, "right 1", new NodeOptions());
    engine.addRightNode(2, "right 2", new NodeOptions());
    engine.addPairNode("cheap", 1, 1, 1);
    engine.addPairNode("expensive", 1, 2, 2);

    try (var session = engine.createMatchingSession()) {
      var options =
          new SolveOptions().setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
      var plan = session.plan(options);
      assertEquals(AlgorithmPolicy.HUNGARIAN, plan.algorithm().orElseThrow());
      assertEquals(5, plan.alternatives().size());
      var absentFlow = plan.alternatives().getFirst();
      assertEquals(AlgorithmPolicy.MIN_COST_MAX_FLOW, absentFlow.algorithm().orElseThrow());
      assertEquals(RejectionReason.NOT_INSTALLED, absentFlow.reason());
      assertTrue(absentFlow.compatible());
      assertTrue(absentFlow.estimatedSeconds().isEmpty());

      var absentHopcroftKarp = plan.alternatives().getLast();
      assertEquals(AlgorithmPolicy.HOPCROFT_KARP, absentHopcroftKarp.algorithm().orElseThrow());
      assertEquals(RejectionReason.NOT_INSTALLED, absentHopcroftKarp.reason());
      assertFalse(absentHopcroftKarp.installed());
      assertFalse(absentHopcroftKarp.compatible());
      assertEquals(
          Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS), absentHopcroftKarp.missingCapabilities());
      assertTrue(
          plan.toString()
              .contains(
                  "HOPCROFT_KARP — adapter is not installed, "
                      + "missingCapabilities=[ASSIGNMENT_CANDIDATE_COSTS]"));

      var restricted =
          session.plan(
              options.setAllowedAlgorithms(
                  Set.of(AlgorithmPolicy.HUNGARIAN, AlgorithmPolicy.MIN_COST_MAX_FLOW)));
      assertEquals(AlgorithmPolicy.HUNGARIAN, restricted.algorithm().orElseThrow());
      assertEquals(List.of(absentFlow), restricted.alternatives());
    }
  }

  @ParameterizedTest(name = "case {0}")
  @MethodSource("cases")
  void reachesTheReferenceOptimum(CorpusCase fixture) {
    SolverCorpus.verify(SOLVER, fixture);
  }

  private static Stream<Named<CorpusCase>> cases() throws IOException {
    return SolverCorpus.load(HungarianCorpusTest.class, "hungarian.json");
  }
}
