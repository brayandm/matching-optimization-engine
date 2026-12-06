package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Selects the algorithm and objective for a matching solve. */
public final class SolveOptions {
  private Set<AlgorithmPolicy> allowedAlgorithms = Set.of();
  private List<MatchingAlgorithm> explicitSolvers = List.of();
  private List<MatchingAlgorithm> additionalSolvers = List.of();
  private ObjectivePolicy objective = ObjectivePolicy.MAXIMIZE_COVERAGE;

  private Duration timeLimit;
  private String solverId;

  /** Creates options for maximizing coverage with automatic algorithm selection. */
  public SolveOptions() {}

  /** {@return the selected bundled algorithm when it is the only explicit choice} */
  @SuppressWarnings("unused") // Public API for library callers.
  public Optional<AlgorithmPolicy> getAlgorithm() {
    return allowedAlgorithms.size() == 1 && explicitSolvers.isEmpty()
        ? Optional.of(allowedAlgorithms.iterator().next())
        : Optional.empty();
  }

  /**
   * Selects a single bundled algorithm.
   *
   * @param algorithm the algorithm to run
   * @return these options
   */
  public SolveOptions setAlgorithm(AlgorithmPolicy algorithm) {
    return onlySolvers(Objects.requireNonNull(algorithm));
  }

  /** {@return whether automatic selection is active, with or without local additions} */
  public boolean isAutomaticSolverSelection() {
    return allowedAlgorithms.isEmpty() && explicitSolvers.isEmpty() && solverId == null;
  }

  /**
   * Enables automatic selection using the installed and registered solvers.
   *
   * @return these options
   */
  public SolveOptions useAutomaticSolvers() {
    allowedAlgorithms = Set.of();
    explicitSolvers = List.of();
    additionalSolvers = List.of();
    solverId = null;
    return this;
  }

  /** {@return the immutable set of allowed algorithms, or an empty set when no list is set} */
  public Set<AlgorithmPolicy> getAllowedAlgorithms() {
    return allowedAlgorithms;
  }

  /**
   * Limits selection to the given bundled algorithms. Replaces any previous solver selection. Use
   * {@link #useAutomaticSolvers()} to restore automatic selection.
   *
   * @param algorithms the nonempty set of concrete bundled algorithms to consider
   * @return these options
   * @throws IllegalArgumentException if the set is empty
   */
  public SolveOptions setAllowedAlgorithms(Set<AlgorithmPolicy> algorithms) {
    return onlySolvers(algorithms.toArray());
  }

  /**
   * Limits selection to the specified solvers. The planner compares compatible options using their
   * estimated work.
   *
   * @param solvers concrete bundled policies, solver instances, or public classes implementing
   *     {@link MatchingAlgorithm} with a public no-argument constructor
   * @return these options
   * @throws IllegalArgumentException if no solvers are specified or an entry is invalid
   */
  public SolveOptions onlySolvers(Object... solvers) {
    if (solvers.length == 0) throw new IllegalArgumentException("Select at least one solver");
    var policies = EnumSet.noneOf(AlgorithmPolicy.class);
    var instances = new ArrayList<MatchingAlgorithm>();
    for (var entry : solvers) {
      if (entry instanceof AlgorithmPolicy policy) {
        policies.add(policy);
      } else {
        instances.add(solverInstance(entry));
      }
    }
    useAutomaticSolvers();
    allowedAlgorithms = Collections.unmodifiableSet(policies);
    explicitSolvers = List.copyOf(instances);
    return this;
  }

  /**
   * Enables automatic selection and adds solvers for these options alongside the registered and
   * discovered adapters. Successive calls accumulate additions until the selection is replaced.
   *
   * @param solvers solver instances or public classes implementing {@link MatchingAlgorithm} with a
   *     public no-argument constructor
   * @return these options
   * @throws IllegalArgumentException if an entry is invalid
   */
  public SolveOptions extendSolvers(Object... solvers) {
    var additions = new ArrayList<>(additionalSolvers);
    for (var entry : solvers) additions.add(solverInstance(entry));
    useAutomaticSolvers();
    additionalSolvers = List.copyOf(additions);
    return this;
  }

  /** {@return the immutable list of solver instances explicitly selected with onlySolvers} */
  public List<MatchingAlgorithm> getExplicitSolvers() {
    return explicitSolvers;
  }

  /** {@return the immutable list of solver instances added to automatic selection} */
  public List<MatchingAlgorithm> getAdditionalSolvers() {
    return additionalSolvers;
  }

  private static MatchingAlgorithm solverInstance(Object entry) {
    if (entry instanceof MatchingAlgorithm solver) return solver;
    if (entry instanceof Class<?> type && MatchingAlgorithm.class.isAssignableFrom(type)) {
      try {
        return type.asSubclass(MatchingAlgorithm.class).getConstructor().newInstance();
      } catch (ReflectiveOperationException e) {
        throw new IllegalArgumentException("Cannot instantiate solver class " + type.getName(), e);
      }
    }
    throw new IllegalArgumentException("Expected a MatchingAlgorithm instance or class");
  }

  /** {@return the explicitly selected solver instance, when set} */
  @SuppressWarnings("unused") // Public API for library callers.
  public Optional<MatchingAlgorithm> getSolver() {
    return explicitSolvers.size() == 1 && allowedAlgorithms.isEmpty()
        ? Optional.of(explicitSolvers.getFirst())
        : Optional.empty();
  }

  /**
   * Uses a solver instance directly, without registration or discovery. Replaces any previous
   * algorithm selection.
   *
   * @param solver the instance to execute
   * @return these options
   */
  public SolveOptions setSolver(MatchingAlgorithm solver) {
    return onlySolvers(Objects.requireNonNull(solver));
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
    useAutomaticSolvers();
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
