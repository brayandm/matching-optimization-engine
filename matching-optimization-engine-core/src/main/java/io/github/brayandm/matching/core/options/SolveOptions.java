package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.Objects;

/** Selects the algorithm and objective for a matching solve. */
public final class SolveOptions {
  private AlgorithmPolicy algorithm = AlgorithmPolicy.AUTO;
  private ObjectivePolicy objective = ObjectivePolicy.MAXIMIZE_COVERAGE;

  /** Creates options for maximizing coverage with automatic algorithm selection. */
  public SolveOptions() {}

  /** {@return the requested algorithm} */
  public AlgorithmPolicy getAlgorithm() {
    return algorithm;
  }

  /**
   * Selects the algorithm to run.
   *
   * @param algorithm the requested algorithm
   * @return these options
   */
  public SolveOptions setAlgorithm(AlgorithmPolicy algorithm) {
    this.algorithm = Objects.requireNonNull(algorithm);
    return this;
  }

  /** {@return the requested objective} */
  public ObjectivePolicy getObjective() {
    return objective;
  }

  /**
   * Selects the objective to optimize.
   *
   * @param objective the requested objective
   * @return these options
   */
  public SolveOptions setObjective(ObjectivePolicy objective) {
    this.objective = Objects.requireNonNull(objective);
    return this;
  }
}
