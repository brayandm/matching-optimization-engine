package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.MatchingResult.Capacity;
import io.github.brayandm.matching.core.MatchingResult.CapacityChange;
import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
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
  private final NodeConsumptionPolicy consumptionPolicy;
  private final BiPredicate<Capacity<LID, RID>, CapacityChange> changeCapacity;
  private final Capacity<LID, RID> reservation;
  private MatchingResult<LID, RID, CID> result;
  private boolean closed;

  MatchingSession(
      MatchSnapshot<LID, A, RID, B, CID> snapshot,
      NodeConsumptionPolicy consumptionPolicy,
      BiPredicate<Capacity<LID, RID>, CapacityChange> changeCapacity) {
    this.snapshot = snapshot;
    this.consumptionPolicy = consumptionPolicy;
    this.changeCapacity = changeCapacity;
    if (consumptionPolicy == NodeConsumptionPolicy.MANUAL_CONSUME) {
      reservation = new Capacity<>(Map.of(), Map.of());
    } else {
      reservation =
          new Capacity<>(capturedCapacity(snapshot.left()), capturedCapacity(snapshot.right()));
      if (!changeCapacity.test(reservation, CapacityChange.RESERVE)) {
        throw new IllegalStateException("Could not reserve the captured node capacity");
      }
    }
  }

  /**
   * Creates a result from the selected assignment candidate IDs and finishes preparation. Closing
   * the session closes this result and releases its pending reservations.
   *
   * @param selectedIds the IDs selected by the caller or a solver
   * @return the result with its selected assignment candidates
   */
  public synchronized MatchingResult<LID, RID, CID> createResult(Collection<CID> selectedIds) {
    ensureOpen();
    var selected = new ArrayList<AssignmentCandidate<LID, RID, CID>>();
    var seen = new HashSet<CID>();
    for (var id : selectedIds) {
      var assignmentCandidate = snapshot.assignmentCandidates().get(id);
      if (assignmentCandidate == null || !seen.add(id)) {
        throw new IllegalArgumentException("Unknown or repeated assignment candidate ID: " + id);
      }
      selected.add(assignmentCandidate.deepCopy());
    }

    var used = Capacity.count(selected);
    boolean reserved = consumptionPolicy != NodeConsumptionPolicy.MANUAL_CONSUME;
    var captured =
        new Capacity<>(capturedCapacity(snapshot.left()), capturedCapacity(snapshot.right()));
    var unused = (reserved ? reservation : captured).minus(used);
    var result = new MatchingResult<>(selected, changeCapacity, reserved);
    if (consumptionPolicy == NodeConsumptionPolicy.AUTO_RESERVE_AUTO_CONSUME && !result.consume()) {
      throw new IllegalStateException("Could not consume the reserved node capacity");
    }
    if (reserved) releaseReservation(unused);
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

  private void releaseReservation(Capacity<LID, RID> capacity) {
    if (!changeCapacity.test(capacity, CapacityChange.RELEASE)) {
      throw new IllegalStateException("Could not release reserved capacity");
    }
  }

  private static <ID, T> Map<ID, Integer> capturedCapacity(
      Map<ID, MatchSnapshot.NodeValue<T>> nodes) {
    var capacities = new HashMap<ID, Integer>();
    nodes.forEach(
        (id, node) -> {
          if (node.capacity() > 0) capacities.put(id, node.capacity());
        });
    return capacities;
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
  public synchronized MatchingSession<LID, A, RID, B, CID> addRightNodeFilter(Predicate<B> filter) {
    ensureOpen();
    retain(snapshot.left(), filtered(snapshot.right(), filter));
    return this;
  }

  /**
   * Adds a pair assignment candidate using two nodes in this match.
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
   * Adds an assignment candidate to this match using the currently selected nodes.
   *
   * @param assignmentCandidate the assignment candidate to add
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addAssignmentCandidate(
      AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    ensureOpen();
    Objects.requireNonNull(assignmentCandidate);
    if (hasMissingParticipants(snapshot.left(), snapshot.right(), assignmentCandidate)) {
      throw new IllegalArgumentException(
          "Assignment candidate participants are outside the match: " + assignmentCandidate.id());
    }
    var assignmentCandidates = new HashMap<>(snapshot.assignmentCandidates());
    addUnique(assignmentCandidates, assignmentCandidate.deepCopy());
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
    var cost = Objects.requireNonNull(options.getPairNodeCost(), "pairNodeCost");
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
                  cost.applyAsLong(leftValue, rightValue));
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
    if (assignmentCandidates.putIfAbsent(assignmentCandidate.id(), assignmentCandidate) != null) {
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
        T value, int capacity, long priority, boolean required, MatchingEngine.Node<T> original) {}
  }
}
