package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Selects the algorithm and objective for a matching solve. */
public final class SolveOptions {
  private AlgorithmPolicy algorithm = AlgorithmPolicy.AUTO;
  private Set<AlgorithmPolicy> allowedAlgorithms = Set.of();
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
    allowedAlgorithms = Set.of();
    solver = null;
    solverId = null;
    return this;
  }

  /** {@return the immutable set of allowed algorithms, or an empty set when no list is set} */
  public Set<AlgorithmPolicy> getAllowedAlgorithms() {
    return allowedAlgorithms;
  }

  /**
   * Enables automatic selection from the given bundled algorithms. Replaces any previous solver
   * selection. Pass {@link AlgorithmPolicy#AUTO} to {@link #setAlgorithm} to remove the
   * restriction.
   *
   * @param algorithms the nonempty set of concrete bundled algorithms to consider
   * @return these options
   * @throws IllegalArgumentException if the set is empty or contains {@code AUTO} or {@code CUSTOM}
   */
  public SolveOptions setAllowedAlgorithms(Set<AlgorithmPolicy> algorithms) {
    if (algorithms.isEmpty()) throw new IllegalArgumentException("Select at least one algorithm");
    var allowed = EnumSet.copyOf(algorithms);
    if (allowed.contains(AlgorithmPolicy.AUTO) || allowed.contains(AlgorithmPolicy.CUSTOM)) {
      throw new IllegalArgumentException("Allowed algorithms must be concrete bundled algorithms");
    }
    setAlgorithm(AlgorithmPolicy.AUTO);
    allowedAlgorithms = Collections.unmodifiableSet(allowed);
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
    Objects.requireNonNull(solver);
    setAlgorithm(AlgorithmPolicy.AUTO);
    this.solver = solver;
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
    setAlgorithm(AlgorithmPolicy.AUTO);
    this.solverId = solverId;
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
