package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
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
  private MatchingAlgorithm solver;
  private String solverId;

  /** Creates options for maximizing coverage with automatic algorithm selection. */
  public SolveOptions() {}

  /** {@return the requested algorithm} */
  public AlgorithmPolicy getAlgorithm() {
    return algorithm;
  }

  /**
   * Selects the algorithm to run.
   *
   * @param algorithm the requested bundled algorithm or automatic selection
   * @return these options
   * @throws IllegalArgumentException if the policy is {@link AlgorithmPolicy#CUSTOM}
   */
  public SolveOptions setAlgorithm(AlgorithmPolicy algorithm) {
    Objects.requireNonNull(algorithm);
    if (algorithm == AlgorithmPolicy.CUSTOM) {
      throw new IllegalArgumentException("Select a custom solver with setSolver or setSolverId");
    }
    this.algorithm = algorithm;
    solver = null;
    solverId = null;
    return this;
  }

  /** {@return the explicitly selected solver instance, when set} */
  public Optional<MatchingAlgorithm> getSolver() {
    return Optional.ofNullable(solver);
  }

  /**
   * Uses a solver instance directly, without registration or discovery. Replaces any previous
   * algorithm selection.
   *
   * @param solver the instance to execute
   * @return these options
   */
  public SolveOptions setSolver(MatchingAlgorithm solver) {
    this.solver = Objects.requireNonNull(solver);
    algorithm = AlgorithmPolicy.AUTO;
    solverId = null;
    return this;
  }

  /** {@return the explicitly requested registered or discovered solver ID, when set} */
  public Optional<String> getSolverId() {
    return Optional.ofNullable(solverId);
  }

  /**
   * Selects one registered or discovered solver by ID. Replaces any previous algorithm selection.
   *
   * @param solverId the nonblank solver ID
   * @return these options
   * @throws IllegalArgumentException if the ID is blank
   */
  public SolveOptions setSolverId(String solverId) {
    Objects.requireNonNull(solverId);
    if (solverId.isBlank()) throw new IllegalArgumentException("Solver ID must not be blank");
    this.solverId = solverId;
    algorithm = AlgorithmPolicy.AUTO;
    solver = null;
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
