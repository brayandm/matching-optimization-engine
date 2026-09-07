package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Selects the algorithm and objective for a matching solve. */
public final class SolveOptions {
  private AlgorithmPolicy algorithm = AlgorithmPolicy.AUTO;
  private ObjectivePolicy objective = ObjectivePolicy.MAXIMIZE_COVERAGE;

  private Duration timeLimit;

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

  /** {@return the optional time limit for running the selected solver} */
  public Optional<Duration> getTimeLimit() {
    return Optional.ofNullable(timeLimit);
  }

  /**
   * Sets the time limit for running the solver. A zero duration requests an immediate stop.
   *
   * @param timeLimit the nonnegative duration
   * @return these options
   * @throws IllegalArgumentException if the duration is negative
   */
  public SolveOptions setTimeLimit(Duration timeLimit) {
    Objects.requireNonNull(timeLimit);
    if (timeLimit.isNegative())
      throw new IllegalArgumentException("Time limit must be nonnegative");
    this.timeLimit = timeLimit;
    return this;
  }

  /** {@return these options after removing the time limit} */
  public SolveOptions clearTimeLimit() {
    timeLimit = null;
    return this;
  }
}
