package io.github.brayandm.matching.hungarian;

import io.github.brayandm.matching.testing.SolverCorpus;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import java.io.IOException;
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

  @ParameterizedTest(name = "case {0}")
  @MethodSource("cases")
  void reachesTheReferenceOptimum(CorpusCase fixture) {
    SolverCorpus.verify(SOLVER, fixture);
  }

  private static Stream<Named<CorpusCase>> cases() throws IOException {
    return SolverCorpus.load(HungarianCorpusTest.class, "hungarian.json");
  }
}
