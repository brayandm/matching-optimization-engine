package io.github.brayandm.matching.cpsat;

import io.github.brayandm.matching.testing.SolverCorpus;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import java.io.IOException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CpSatCorpusTest {
  private static final CpSatMatchingAlgorithm SOLVER = new CpSatMatchingAlgorithm();

  @ParameterizedTest(name = "case {0}")
  @MethodSource("cases")
  void reachesTheScipReferenceOptimum(CorpusCase fixture) {
    SolverCorpus.verify(SOLVER, fixture);
  }

  private static Stream<Named<CorpusCase>> cases() throws IOException {
    return SolverCorpus.load(CpSatCorpusTest.class, "min-cost-max-flow.json");
  }
}
