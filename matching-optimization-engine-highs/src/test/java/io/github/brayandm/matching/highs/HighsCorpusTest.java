package io.github.brayandm.matching.highs;

import io.github.brayandm.matching.testing.SolverCorpus;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import java.io.IOException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class HighsCorpusTest {
  private static final HighsMatchingAlgorithm SOLVER = new HighsMatchingAlgorithm();

  @ParameterizedTest(name = "case {0}")
  @MethodSource("cases")
  void reachesTheScipReferenceOptimum(CorpusCase fixture) {
    SolverCorpus.verify(SOLVER, fixture);
  }

  private static Stream<Named<CorpusCase>> cases() throws IOException {
    return SolverCorpus.load(HighsCorpusTest.class, "min-cost-max-flow.json");
  }
}
