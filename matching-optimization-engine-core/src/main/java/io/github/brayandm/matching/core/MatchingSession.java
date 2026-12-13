package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.MatchingResult.Capacity;
import io.github.brayandm.matching.core.MatchingResult.CapacityChange;
import io.github.brayandm.matching.core.exceptions.CapacityReservationException;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.functions.DeepCloneFunction;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * A captured match that can be filtered and extended in call order.
 *
 * <p>Each operation holds this match's monitor, including while running callbacks.
 *
 * @param <LID> left node ID type
 * @param <A> left value type
 * @param <RID> right node ID type
 * @param <B> right value type
 * @param <CID> assignment candidate ID type
 */
public final class MatchingSession<LID, A, RID, B, CID> implements AutoCloseable {
  private MatchSnapshot<LID, A, RID, B, CID> snapshot;
  private final MatchSnapshot<LID, A, RID, B, CID> sharedSnapshot;
  private final DeepCloneFunction<A> leftCopy;
  private final DeepCloneFunction<B> rightCopy;
  private final NodeConsumptionPolicy consumptionPolicy;
  private final SolverPlanner solverPlanner;
  private final BiPredicate<Capacity<LID, RID, CID>, CapacityChange> changeCapacity;
  private final Capacity<LID, RID, CID> reservation;
  private MatchingResult<LID, RID, CID> result;
  private boolean closed;

  MatchingSession(
      MatchSnapshot<LID, A, RID, B, CID> snapshot,
      DeepCloneFunction<A> leftCopy,
      DeepCloneFunction<B> rightCopy,
      NodeConsumptionPolicy consumptionPolicy,
      SolverPlanner solverPlanner,
      BiPredicate<Capacity<LID, RID, CID>, CapacityChange> changeCapacity) {
    this.snapshot = snapshot;
    this.sharedSnapshot = snapshot;
    this.leftCopy = leftCopy;
    this.rightCopy = rightCopy;
    this.consumptionPolicy = consumptionPolicy;
    this.solverPlanner = solverPlanner;
    this.changeCapacity =
        (capacity, change) -> changeCapacity.test(capacity.sharedWithin(sharedSnapshot), change);
    if (consumptionPolicy == NodeConsumptionPolicy.MANUAL_CONSUME) {
      reservation = new Capacity<>(Map.of(), Map.of(), Map.of());
    } else {
      reservation =
          new Capacity<>(
              capturedCapacity(snapshot.left(), false),
              capturedCapacity(snapshot.right(), false),
              Map.of());
      if (!changeCapacity.test(reservation, CapacityChange.RESERVE)) {
        throw new CapacityReservationException("Could not reserve the captured node capacity");
      }
    }
  }

  /**
   * Creates a result from the selected assignment candidate IDs and finishes preparation. Closing
   * the session closes this result and releases its pending reservations.
   *
   * @param selectedIds the IDs selected by the caller or a solver
   * @return the result with its selected assignment candidates
   * @throws CapacityReservationException if shared assignment uses could not be reserved
   */
  public synchronized MatchingResult<LID, RID, CID> createResult(Collection<CID> selectedIds) {
    ensureOpen();
    var counts = new LinkedHashMap<CID, Integer>();
    for (var id : selectedIds) {
      if (counts.putIfAbsent(id, 1) != null) {
        throw new IllegalArgumentException("Unknown or repeated assignment candidate ID: " + id);
      }
    }
    return createResult(counts);
  }

  /**
   * Creates a result from the number of uses selected for each candidate.
   *
   * @param selectedCounts selected candidate IDs and positive use counts
   * @return the result with the selected counts
   * @throws CapacityReservationException if shared assignment uses could not be reserved
   */
  public synchronized MatchingResult<LID, RID, CID> createResult(Map<CID, Integer> selectedCounts) {
    return createResult(selectedCounts, false);
  }

  private MatchingResult<LID, RID, CID> createResult(
      Map<CID, Integer> selectedCounts, boolean verifyMinimums) {
    ensureOpen();
    var selected = new LinkedHashMap<AssignmentCandidate<LID, RID, CID>, Integer>();
    selectedCounts.forEach(
        (id, count) -> {
          var candidate = snapshot.assignmentCandidates().get(id);
          if (candidate == null) {
            throw new IllegalArgumentException(
                "Unknown or repeated assignment candidate ID: " + id);
          }
          if (count == null || count <= 0 || count > candidate.availableUses()) {
            throw new IllegalArgumentException(
                "Invalid number of uses for assignment candidate: " + id);
          }
          selected.put(candidate.deepCopy(), count);
        });

    var used = Capacity.count(selected);
    var captured =
        new Capacity<LID, RID, CID>(
            capturedCapacity(snapshot.left(), true),
            capturedCapacity(snapshot.right(), true),
            Map.of());
    captured.minus(used); // Validate both shared and local node capacity.
    if (verifyMinimums) {
      verifyMinimums(snapshot.left(), used.left());
      verifyMinimums(snapshot.right(), used.right());
    }
    boolean reserved = consumptionPolicy != NodeConsumptionPolicy.MANUAL_CONSUME;
    var result = new MatchingResult<>(selected, captured, changeCapacity, reserved);
    if (reserved) {
      var unused = reservation.minus(used.sharedWithin(sharedSnapshot));
      var edges = new Capacity<LID, RID, CID>(Map.of(), Map.of(), used.edges());
      if (!changeCapacity.test(edges, CapacityChange.RESERVE)) {
        close();
        throw new CapacityReservationException(
            "Could not reserve the selected assignment candidate uses");
      }
      if (consumptionPolicy == NodeConsumptionPolicy.AUTO_RESERVE_AUTO_CONSUME
          && !result.consume()) {
        releaseReservation(edges);
        close();
        throw new IllegalStateException("Could not consume the reserved capacity");
      }
      releaseReservation(unused);
    }
    this.result = result;
    return result;
  }

  /** Releases the initial reservation or closes the result to release its pending reservations. */
  @Override
  public synchronized void close() {
    if (closed) return;
    if (result == null) {
      releaseReservation(reservation);
    } else {
      result.close();
      result = null;
    }
    closed = true;
  }

  private void ensureOpen() {
    if (closed || result != null) throw new IllegalStateException("Matching session is closed");
  }

  private void releaseReservation(Capacity<LID, RID, CID> capacity) {
    if (!changeCapacity.test(capacity, CapacityChange.RELEASE)) {
      throw new IllegalStateException("Could not release reserved capacity");
    }
  }

  private static <ID, T> Map<ID, Integer> capturedCapacity(
      Map<ID, MatchSnapshot.NodeValue<T>> nodes, boolean includeExhausted) {
    var capacities = new HashMap<ID, Integer>();
    nodes.forEach(
        (id, node) -> {
          if (includeExhausted || node.capacity() > 0) capacities.put(id, node.capacity());
        });
    return capacities;
  }

  /**
   * Adds a left node to this session only.
   *
   * @param id the left node ID
   * @param value the node value
   * @param options node settings
   * @return this session
   * @throws IllegalArgumentException if the ID already exists or the minimum exceeds capacity
   */
  @SuppressWarnings("UnusedReturnValue") // Supports fluent calls by library users.
  public synchronized MatchingSession<LID, A, RID, B, CID> addLeftNode(
      LID id, A value, NodeOptions options) {
    ensureOpen();
    var left = withLocalNode(snapshot.left(), sharedSnapshot.left(), id, value, options, leftCopy);
    snapshot = new MatchSnapshot<>(left, snapshot.right(), snapshot.assignmentCandidates());
    return this;
  }

  /**
   * Adds a right node to this session only.
   *
   * @param id the right node ID
   * @param value the node value
   * @param options node settings
   * @return this session
   * @throws IllegalArgumentException if the ID already exists or the minimum exceeds capacity
   */
  @SuppressWarnings("UnusedReturnValue") // Supports fluent calls by library users.
  public synchronized MatchingSession<LID, A, RID, B, CID> addRightNode(
      RID id, B value, NodeOptions options) {
    ensureOpen();
    var right =
        withLocalNode(snapshot.right(), sharedSnapshot.right(), id, value, options, rightCopy);
    snapshot = new MatchSnapshot<>(snapshot.left(), right, snapshot.assignmentCandidates());
    return this;
  }

  private static <ID, T> Map<ID, MatchSnapshot.NodeValue<T>> withLocalNode(
      Map<ID, MatchSnapshot.NodeValue<T>> nodes,
      Map<ID, ?> sharedNodes,
      ID id,
      T value,
      NodeOptions options,
      DeepCloneFunction<T> copy) {
    Objects.requireNonNull(id, "id");
    if (nodes.containsKey(id) || sharedNodes.containsKey(id)) {
      throw new IllegalArgumentException("Duplicate node ID: " + id);
    }
    int capacity = options.getCapacity();
    int minParticipations = options.getMinParticipations();
    MatchingEngine.validateMinParticipations(capacity, minParticipations);
    var added = new HashMap<>(nodes);
    added.put(
        id,
        new MatchSnapshot.NodeValue<>(
            Objects.requireNonNull(copy.deepClone(Objects.requireNonNull(value))),
            capacity,
            options.getPriority(),
            minParticipations,
            null));
    return added;
  }

  /**
   * Retains left nodes whose IDs match and discards candidates that lose a participant.
   *
   * @param filter a predicate over left node IDs
   * @return this session
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addLeftNodeIdFilter(
      Predicate<LID> filter) {
    ensureOpen();
    retain(filteredIds(snapshot.left(), filter), snapshot.right());
    return this;
  }

  /**
   * Retains right nodes whose IDs match and discards candidates that lose a participant.
   *
   * @param filter a predicate over right node IDs
   * @return this session
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addRightNodeIdFilter(
      Predicate<RID> filter) {
    ensureOpen();
    retain(snapshot.left(), filteredIds(snapshot.right(), filter));
    return this;
  }

  /**
   * Retains assignment candidates whose IDs match.
   *
   * @param filter a predicate over candidate IDs
   * @return this session
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addAssignmentCandidateIdFilter(
      Predicate<CID> filter) {
    ensureOpen();
    snapshot =
        new MatchSnapshot<>(
            snapshot.left(),
            snapshot.right(),
            filteredIds(snapshot.assignmentCandidates(), filter));
    return this;
  }

  private static <ID, T> Map<ID, T> filteredIds(Map<ID, T> values, Predicate<ID> filter) {
    Objects.requireNonNull(filter);
    var kept = new HashMap<>(values);
    kept.keySet().removeIf(filter.negate());
    return kept;
  }

  /**
   * Retains matching left nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured left values
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addLeftNodeFilter(Predicate<A> filter) {
    ensureOpen();
    retain(filtered(snapshot.left(), filter), snapshot.right());
    return this;
  }

  /**
   * Retains matching right nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured right values
   * @return this match
   */
  @SuppressWarnings("UnusedReturnValue") // Supports fluent calls by library users.
  public synchronized MatchingSession<LID, A, RID, B, CID> addRightNodeFilter(Predicate<B> filter) {
    ensureOpen();
    retain(snapshot.left(), filtered(snapshot.right(), filter));
    return this;
  }

  /**
   * Adds an assignment candidate that pairs two nodes in this match.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param cost the signed cost
   * @return this match
   */
  public MatchingSession<LID, A, RID, B, CID> addPairNode(
      CID id, LID leftId, RID rightId, long cost) {
    return addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId, cost));
  }

  /**
   * Adds a pair with one use at zero cost.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @return this session
   */
  @SuppressWarnings("UnusedReturnValue") // Supports fluent calls by library users.
  public MatchingSession<LID, A, RID, B, CID> addPairNode(CID id, LID leftId, RID rightId) {
    return addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId));
  }

  /**
   * Adds a local pair with a limit on how many times it may be selected.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param options the cost and use limit copied into the candidate
   * @return this session
   */
  @SuppressWarnings("UnusedReturnValue") // Supports fluent calls by library users.
  public MatchingSession<LID, A, RID, B, CID> addPairNode(
      CID id, LID leftId, RID rightId, AssignmentCandidateOptions options) {
    return addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId, options));
  }

  /**
   * Adds an assignment candidate to this match using the currently selected nodes.
   *
   * @param assignmentCandidate the assignment candidate to add
   * @return this match
   */
  public MatchingSession<LID, A, RID, B, CID> addAssignmentCandidate(
      AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    return addAssignmentCandidates(Collections.singletonList(assignmentCandidate));
  }

  /**
   * Adds a batch of session-local candidates. If any candidate is invalid, none are added.
   *
   * @param candidates candidates whose participants are in the current session scope
   * @return this session
   * @throws IllegalArgumentException if a candidate ID is already in use, is repeated in the batch,
   *     or a candidate references a participant outside the current scope
   * @throws NullPointerException if the collection or any candidate is null
   * @throws IllegalStateException if the session is closed or already has a result
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addAssignmentCandidates(
      Collection<AssignmentCandidate<LID, RID, CID>> candidates) {
    ensureOpen();
    if (candidates.isEmpty()) return this;
    var assignmentCandidates = new HashMap<>(snapshot.assignmentCandidates());
    for (var candidate : candidates) {
      Objects.requireNonNull(candidate);
      if (hasMissingParticipants(snapshot.left(), snapshot.right(), candidate)) {
        throw new IllegalArgumentException(
            "Assignment candidate participants are outside the match: " + candidate.id());
      }
      addUnique(assignmentCandidates, candidate.deepCopy());
    }
    snapshot = new MatchSnapshot<>(snapshot.left(), snapshot.right(), assignmentCandidates);
    return this;
  }

  /**
   * Generates pair assignment candidates from the currently selected nodes.
   *
   * @param options the filters, cost function and ID function for this call
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> generatePairAssignmentCandidates(
      PairAssignmentCandidateOptions<LID, A, RID, B, CID> options) {
    ensureOpen();
    var leftFilter = options.getLeftNodeFilter();
    var rightFilter = options.getRightNodeFilter();
    var pairFilter = options.getPairNodeFilter();
    var cost = options.getPairNodeCost();
    var maxUses = options.getPairMaxUses();
    var candidateOptions = new AssignmentCandidateOptions();
    var id = Objects.requireNonNull(options.getAssignmentCandidateId(), "assignmentCandidateId");
    var left = filtered(snapshot.left(), leftFilter);
    var right = filtered(snapshot.right(), rightFilter);
    var assignmentCandidates = new HashMap<>(snapshot.assignmentCandidates());
    for (var leftEntry : left.entrySet()) {
      for (var rightEntry : right.entrySet()) {
        var leftValue = leftEntry.getValue().value();
        var rightValue = rightEntry.getValue().value();
        if (pairFilter.test(leftValue, rightValue)) {
          var assignmentCandidate =
              AssignmentCandidate.pair(
                  id.apply(leftEntry.getKey(), rightEntry.getKey()),
                  leftEntry.getKey(),
                  rightEntry.getKey(),
                  candidateOptions
                      .setCost(cost.applyAsLong(leftValue, rightValue))
                      .setMaxUses(maxUses.applyAsInt(leftValue, rightValue)));
          addUnique(assignmentCandidates, assignmentCandidate);
        }
      }
    }
    snapshot = new MatchSnapshot<>(snapshot.left(), snapshot.right(), assignmentCandidates);
    return this;
  }

  /**
   * Removes assignment candidates that fail the filter at the time of this call.
   *
   * @param filter a predicate over the current assignment candidates
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addAssignmentCandidateFilter(
      Predicate<AssignmentCandidate<LID, RID, CID>> filter) {
    ensureOpen();
    Objects.requireNonNull(filter);
    var assignmentCandidates = new HashMap<>(snapshot.assignmentCandidates());
    assignmentCandidates.values().removeIf(filter.negate());
    snapshot = new MatchSnapshot<>(snapshot.left(), snapshot.right(), assignmentCandidates);
    return this;
  }

  private void addUnique(
      Map<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates,
      AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    if (sharedSnapshot.assignmentCandidates().containsKey(assignmentCandidate.id())
        || assignmentCandidates.putIfAbsent(assignmentCandidate.id(), assignmentCandidate)
            != null) {
      throw new IllegalArgumentException(
          "Duplicate assignment candidate ID: " + assignmentCandidate.id());
    }
  }

  private static <ID, T> Map<ID, MatchSnapshot.NodeValue<T>> filtered(
      Map<ID, MatchSnapshot.NodeValue<T>> nodes, Predicate<T> filter) {
    Objects.requireNonNull(filter);
    var kept = new HashMap<>(nodes);
    kept.values().removeIf(node -> !filter.test(node.value()));
    return kept;
  }

  private void retain(
      Map<LID, MatchSnapshot.NodeValue<A>> left, Map<RID, MatchSnapshot.NodeValue<B>> right) {
    var kept = new HashMap<>(snapshot.assignmentCandidates());
    kept.values()
        .removeIf(assignmentCandidate -> hasMissingParticipants(left, right, assignmentCandidate));
    snapshot = new MatchSnapshot<>(left, right, kept);
  }

  private boolean hasMissingParticipants(
      Map<LID, MatchSnapshot.NodeValue<A>> left,
      Map<RID, MatchSnapshot.NodeValue<B>> right,
      AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    return !left.keySet().containsAll(assignmentCandidate.leftIds())
        || !right.keySet().containsAll(assignmentCandidate.rightIds());
  }

  /**
   * Solves the current session and creates a matching result when the solver finds a selection.
   * Without a selection, the session remains open for further preparation or another solve.
   *
   * @param options the algorithm and objective to use
   * @return the solver status and the session-owned result when available
   * @throws IllegalStateException if the session is closed or already has a result
   * @throws IllegalArgumentException if the objective minimizes cost and a captured candidate cost
   *     or node priority exceeds the exactly representable integer range from −2^53 to 2^53
   * @throws UnsupportedSolverException if the requested algorithm is unavailable or incompatible
   * @throws CapacityReservationException if shared assignment uses could not be reserved
   */
  public synchronized MatchingSolveResult<LID, RID, CID> solve(SolveOptions options) {
    ensureOpen();
    var objective = options.getObjective();
    var problem = optimizationProblem(objective.minimizesCost());
    var selection = solverPlanner.select(problem, options);
    var deadline =
        options.getTimeLimit().map(SolveDeadline::start).orElseGet(SolveDeadline::unlimited);
    var solution = selection.adapter().solve(problem, objective, deadline);
    return switch (solution.status()) {
      case OPTIMAL, FEASIBLE ->
          new MatchingSolveResult<>(
              solution.status(), Optional.of(createResult(solution.selectedCounts(), true)));
      case INFEASIBLE, NOT_SOLVED -> new MatchingSolveResult<>(solution.status(), Optional.empty());
    };
  }

  /**
   * Selects an installed solver for the current session without running it or changing
   * reservations.
   *
   * @param options the algorithm policy and objective
   * @return the selected algorithm and its estimate
   * @throws IllegalStateException if the session is closed or already has a result
   * @throws IllegalArgumentException if the objective minimizes cost and a captured candidate cost
   *     or node priority exceeds the exactly representable integer range from −2^53 to 2^53
   * @throws UnsupportedSolverException if no eligible solver is installed
   */
  public synchronized MatchingPlan plan(SolveOptions options) {
    ensureOpen();
    var problem = optimizationProblem(options.getObjective().minimizesCost());
    return solverPlanner.select(problem, options).plan();
  }

  private static <ID> void verifyMinimums(
      Map<ID, ? extends MatchSnapshot.NodeValue<?>> nodes, Map<ID, Integer> counts) {
    nodes.forEach(
        (id, node) -> {
          if (counts.getOrDefault(id, 0) < node.minParticipations()) {
            throw new IllegalStateException(
                "Solver selection falls below minimum participations for node: " + id);
          }
        });
  }

  private MatchingAlgorithm.Problem<LID, RID, CID> optimizationProblem(boolean minimizesCost) {
    return MatchingAlgorithm.Problem.fromCandidates(
        optimizationNodes(snapshot.left(), minimizesCost),
        optimizationNodes(snapshot.right(), minimizesCost),
        snapshot.assignmentCandidates(),
        edge ->
            new MatchingAlgorithm.AssignmentCandidate<>(
                edge.leftIds(),
                edge.rightIds(),
                edge.availableUses(),
                solverCost(edge.cost(), "Candidate cost", minimizesCost)));
  }

  private static <ID> Map<ID, MatchingAlgorithm.Node> optimizationNodes(
      Map<ID, ? extends MatchSnapshot.NodeValue<?>> nodes, boolean minimizesCost) {
    var model = new HashMap<ID, MatchingAlgorithm.Node>();
    nodes.forEach(
        (id, node) ->
            model.put(
                id,
                new MatchingAlgorithm.Node(
                    node.capacity(),
                    solverCost(node.priority(), "Node priority", minimizesCost),
                    node.minParticipations())));
    return model;
  }

  private static double solverCost(long value, String field, boolean minimizesCost) {
    long limit = 1L << 53;
    if (value < -limit || value > limit) {
      // Coverage-only objectives can omit values outside the solver's exact range.
      if (!minimizesCost) return 0;
      throw new IllegalArgumentException(field + " must be between -" + limit + " and " + limit);
    }
    return value;
  }

  synchronized MatchSnapshot<LID, A, RID, B, CID> snapshot() {
    return snapshot;
  }

  record MatchSnapshot<LID, A, RID, B, CID>(
      Map<LID, NodeValue<A>> left,
      Map<RID, NodeValue<B>> right,
      Map<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
    MatchSnapshot {
      left = Collections.unmodifiableMap(left);
      right = Collections.unmodifiableMap(right);
      assignmentCandidates = Collections.unmodifiableMap(assignmentCandidates);
    }

    record NodeValue<T>(
        T value,
        int capacity,
        long priority,
        int minParticipations,
        MatchingEngine.Node<T> original) {}
  }
}
