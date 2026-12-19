package io.github.brayandm.matching.core.interfaces;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.AbstractMap;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** Solves matching problems independently of the engine's reservation lifecycle. */
public interface MatchingAlgorithm {
  /** CPU used for the current calibration of the bundled solver adapters. */
  String BUILT_IN_CALIBRATION_CPU = "Intel Core Ultra 7 258V";

  /** {@return the CPU used to calibrate this adapter, when known} */
  default Optional<String> calibrationCpu() {
    return Optional.empty();
  }

  /** {@return the bundled algorithm implemented by this adapter, when applicable} */
  default Optional<AlgorithmPolicy> algorithm() {
    return Optional.empty();
  }

  /**
   * Identifies this adapter for registration and for reporting the execution plan. An
   * implementation may override its class name with a stable ID.
   *
   * @return the nonblank adapter ID
   */
  default String solverId() {
    return algorithm().map(AlgorithmPolicy::id).orElseGet(() -> getClass().getName());
  }

  /** {@return whether the adapter supports finite solve deadlines} */
  default boolean supportsTimeLimit() {
    return false;
  }

  /** Features a solver may need to preserve to solve a matching problem. */
  enum Capability {
    /** Nodes with capacity greater than one. */
    NODE_CAPACITY,
    /** Nodes requiring a minimum number of participations. */
    NODE_MIN_PARTICIPATIONS,
    /** Bonuses for covering a node. */
    NODE_PRIORITIES,
    /** Candidate costs that can affect the objective. */
    ASSIGNMENT_CANDIDATE_COSTS,
    /** Atomic candidates with several participants on either side. */
    ASSIGNMENT_CANDIDATE_NODE_GROUPS,
    /** Candidates that can be used more than once at available node capacities. */
    ASSIGNMENT_CANDIDATE_MULTIPLE_USES,
    /** Maximizing side participations when a candidate contributes more than one per use. */
    MAXIMIZE_SIDE_PARTICIPATIONS
  }

  /** {@return the features supported by this adapter} */
  default Set<Capability> capabilities() {
    return Set.of();
  }

  /**
   * Checks whether the requested objective can be represented for this input. The planner checks
   * capabilities and time limits separately.
   *
   * @param problem the input to solve
   * @param objective the requested objective
   * @return whether the adapter can represent this objective
   */
  default boolean supportsObjective(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    return true;
  }

  /** {@return the number of reference operations assigned to one estimated operation} */
  default double complexityMultiplier() {
    return 1.0;
  }

  /**
   * Estimates operations before applying the adapter's calibration multiplier.
   *
   * @param problem the input to solve
   * @param objective the objective to optimize
   * @return a nonnegative heuristic work estimate
   */
  default double estimateOperations(
      Problem<?, ?, ?> problem, @SuppressWarnings("unused") ObjectivePolicy objective) {
    return Double.MAX_VALUE;
  }

  /**
   * Estimates calibrated work on a scale of one billion reference operations per second.
   *
   * @param problem the input to solve
   * @param objective the objective to optimize
   * @return a nonnegative finite estimate, where smaller values are preferred
   */
  default double estimateComplexity(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    return estimateOperations(problem, objective) * complexityMultiplier();
  }

  /**
   * Solves an immutable matching problem.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> candidate ID type
   * @param problem nodes and candidate assignments to optimize
   * @param objective primary objective and any cost tie-break
   * @return solver status and selected candidate counts
   */
  <LID, RID, CID> Solution<CID> solve(Problem<LID, RID, CID> problem, ObjectivePolicy objective);

  /**
   * Solves within a time budget and returns a feasible selection if optimization stops early.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> candidate ID type
   * @param problem the problem to solve
   * @param objective the requested objective
   * @param deadline the shared time budget
   * @return the solver status and any valid selection found
   * @throws UnsupportedSolverException if this adapter does not support a finite time budget
   */
  default <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective, SolveDeadline deadline) {
    if (deadline.remainingNanos() != Long.MAX_VALUE) {
      throw new UnsupportedSolverException(solverId() + " does not support a solve time limit");
    }
    return solve(problem, objective);
  }

  /**
   * Capacity and coverage settings for a participant.
   *
   * @param capacity available units
   * @param priority cost bonus applied once if covered
   * @param minParticipations minimum selected assignment uses, which may exceed the available
   *     capacity if the node cannot satisfy the minimum
   */
  record Node(int capacity, double priority, int minParticipations) {
    /** Validates node limits and priority. */
    public Node {
      if (capacity < 0) throw new IllegalArgumentException("Capacity must be nonnegative");
      if (minParticipations < 0) {
        throw new IllegalArgumentException("Minimum participations must be nonnegative");
      }
      if (!Double.isFinite(priority) || priority < 0) {
        throw new IllegalArgumentException("Priority must be finite and nonnegative");
      }
    }
  }

  /**
   * An atomic assignment with a bound on how many times it can be selected.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param leftIds participating left nodes
   * @param rightIds participating right nodes
   * @param maxUses available number of whole uses
   * @param cost cost per use, multiplied by the number of selected uses
   */
  record AssignmentCandidate<LID, RID>(
      Set<LID> leftIds, Set<RID> rightIds, int maxUses, double cost) {
    /** Copies participant sets and validates the candidate. */
    public AssignmentCandidate {
      leftIds = Set.copyOf(leftIds);
      rightIds = Set.copyOf(rightIds);
      if (leftIds.isEmpty() || rightIds.isEmpty()) {
        throw new IllegalArgumentException("Both sides must contain at least one participant");
      }
      if (maxUses < 0) throw new IllegalArgumentException("Uses must be nonnegative");
      if (!Double.isFinite(cost)) throw new IllegalArgumentException("Cost must be finite");
    }
  }

  /**
   * The complete immutable input for an optimization run.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> candidate ID type
   * @param left left nodes by ID
   * @param right right nodes by ID
   * @param assignmentCandidates assignment candidates by ID
   */
  record Problem<LID, RID, CID>(
      Map<LID, Node> left,
      Map<RID, Node> right,
      Map<CID, AssignmentCandidate<LID, RID>> assignmentCandidates) {
    /** Takes immutable snapshots of the input maps and validates participant references. */
    public Problem {
      left = Map.copyOf(left);
      right = Map.copyOf(right);
      if (!(assignmentCandidates instanceof CandidateMap<?, ?>)) {
        assignmentCandidates = Map.copyOf(assignmentCandidates);
      }
      for (var entry : assignmentCandidates.entrySet()) {
        var assignmentCandidate = entry.getValue();
        if (!left.keySet().containsAll(assignmentCandidate.leftIds())
            || !right.keySet().containsAll(assignmentCandidate.rightIds())) {
          throw new IllegalArgumentException("Unknown participant in candidate: " + entry.getKey());
        }
      }
    }

    /**
     * Builds an immutable problem by converting the values of a candidate map. The source map is
     * independent of the returned problem.
     *
     * @param left left nodes by ID
     * @param right right nodes by ID
     * @param candidates source candidates by ID
     * @param convert conversion to the solver's candidate representation
     * @param <LID> left node ID type
     * @param <RID> right node ID type
     * @param <CID> candidate ID type
     * @param <T> source candidate type
     * @return the immutable problem
     */
    public static <LID, RID, CID, T> Problem<LID, RID, CID> fromCandidates(
        Map<LID, Node> left,
        Map<RID, Node> right,
        Map<CID, T> candidates,
        Function<? super T, AssignmentCandidate<LID, RID>> convert) {
      return new Problem<>(left, right, new CandidateMap<>(candidates, convert));
    }

    private static final class CandidateMap<K, V> extends AbstractMap<K, V> {
      private final Map<K, V> entries;

      private <T> CandidateMap(Map<K, T> source, Function<? super T, V> convert) {
        Objects.requireNonNull(convert);
        var owned = HashMap.<K, V>newHashMap(source.size());
        source.forEach(
            (id, value) ->
                owned.put(
                    Objects.requireNonNull(id), Objects.requireNonNull(convert.apply(value))));
        entries = Collections.unmodifiableMap(owned);
      }

      @Override
      @SuppressWarnings("NullableProblems") // Map.entrySet() guarantees a non-null view.
      public Set<Entry<K, V>> entrySet() {
        return entries.entrySet();
      }

      @Override
      @SuppressWarnings("NullableProblems") // Map.values() guarantees a non-null view.
      public Collection<V> values() {
        return entries.values();
      }

      @Override
      public boolean containsKey(Object key) {
        return entries.containsKey(key);
      }

      @Override
      public V get(Object key) {
        return entries.get(key);
      }

      @Override
      public int size() {
        return entries.size();
      }
    }

    /**
     * Caps a candidate's available uses by the capacity of every participant.
     *
     * @param candidate a candidate in this problem
     * @return the upper bound on its uses
     */
    public int availableUses(AssignmentCandidate<LID, RID> candidate) {
      int uses = candidate.maxUses();
      for (var id : candidate.leftIds()) {
        uses = Math.min(uses, left.get(id).capacity());
      }
      for (var id : candidate.rightIds()) {
        uses = Math.min(uses, right.get(id).capacity());
      }
      return uses;
    }

    /**
     * Extracts the features needed to preserve the requested objective and constraints.
     *
     * @param objective the objective to optimize
     * @return the required capabilities
     */
    public Set<Capability> requiredCapabilities(ObjectivePolicy objective) {
      Objects.requireNonNull(objective);
      var required = EnumSet.noneOf(Capability.class);
      var nodes = Stream.concat(left.values().stream(), right.values().stream());
      nodes.forEach(
          node -> {
            if (node.capacity() > 1) required.add(Capability.NODE_CAPACITY);
            if (node.minParticipations() > 0) required.add(Capability.NODE_MIN_PARTICIPATIONS);
            // A mandatory node's bonus is constant across feasible selections.
            if (objective.minimizesCost()
                && node.capacity() > 0
                && node.minParticipations() == 0
                && node.priority() != 0) {
              required.add(Capability.NODE_PRIORITIES);
            }
          });
      int firstWeight = 0;
      boolean variableWeights = false;
      Double firstCost = null;
      boolean nonzeroCost = false;
      for (var candidate : assignmentCandidates.values()) {
        int limit = availableUses(candidate);
        if (limit == 0) continue;
        if (candidate.leftIds().size() != 1 || candidate.rightIds().size() != 1) {
          required.add(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS);
        }
        if (limit > 1) required.add(Capability.ASSIGNMENT_CANDIDATE_MULTIPLE_USES);
        int weight =
            objective.coverageWeight(candidate.leftIds().size(), candidate.rightIds().size());
        if (weight != 1) required.add(Capability.MAXIMIZE_SIDE_PARTICIPATIONS);
        if (firstWeight == 0) firstWeight = weight;
        variableWeights |= weight != firstWeight;

        if (objective.minimizesCost()) {
          double cost = candidate.cost();
          nonzeroCost |= cost != 0;
          if (firstCost != null && firstCost != cost) {
            required.add(Capability.ASSIGNMENT_CANDIDATE_COSTS);
          }
          if (firstCost == null) firstCost = cost;
        }
      }
      if (variableWeights && nonzeroCost) {
        required.add(Capability.ASSIGNMENT_CANDIDATE_COSTS);
      }
      return Set.copyOf(required);
    }
  }

  /** Result status reported by a matching algorithm. */
  enum Status {
    /** The requested objective was proven optimal. */
    OPTIMAL,
    /** A valid selection was found without a proof of optimality. */
    FEASIBLE,
    /** No selection can satisfy the constraints. */
    INFEASIBLE,
    /** The solver returned no selection or proof of infeasibility. */
    NOT_SOLVED
  }

  /**
   * The solver outcome and its selected counts.
   *
   * @param <CID> candidate ID type
   * @param status solver outcome
   * @param selectedCounts positive counts by candidate ID, empty when no selection was found
   */
  record Solution<CID>(Status status, Map<CID, Integer> selectedCounts) {
    /** Copies the selected counts and validates their consistency with the reported status. */
    public Solution {
      Objects.requireNonNull(status);
      selectedCounts = Map.copyOf(selectedCounts);
      if ((status == Status.INFEASIBLE || status == Status.NOT_SOLVED)
          && !selectedCounts.isEmpty()) {
        throw new IllegalArgumentException("A solver without a result must return no selections");
      }
      if (selectedCounts.values().stream().anyMatch(count -> count <= 0)) {
        throw new IllegalArgumentException("Solver selection counts must be positive");
      }
    }
  }
}
