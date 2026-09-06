package io.github.brayandm.matching.hopcroftkarp;

import io.github.brayandm.matching.testing.SolverCorpus;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import java.io.IOException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class HopcroftKarpCorpusTest {
  private static final HopcroftKarpMatchingAlgorithm SOLVER = new HopcroftKarpMatchingAlgorithm();

  @ParameterizedTest(name = "case {0}")
  @MethodSource("cases")
  void reachesTheReferenceOptimum(CorpusCase fixture) {
    SolverCorpus.verify(SOLVER, fixture);
  }

  private static Stream<CorpusCase> cases() throws IOException {
    return SolverCorpus.load(HopcroftKarpCorpusTest.class, "hopcroft-karp.json");
  }
}
