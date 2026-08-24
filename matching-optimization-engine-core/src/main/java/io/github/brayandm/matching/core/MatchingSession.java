package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
public final class MatchingSession<LID, A, RID, B, CID> {
  private MatchSnapshot<LID, A, RID, B, CID> snapshot;

  MatchingSession(MatchSnapshot<LID, A, RID, B, CID> snapshot) {
    this.snapshot = snapshot;
  }

  /**
   * Retains matching left nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured left values
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addLeftNodeFilter(
      Predicate<A> filter) {
    retain(filtered(snapshot.left(), filter), snapshot.right());
    return this;
  }

  /**
   * Retains matching right nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured right values
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addRightNodeFilter(
      Predicate<B> filter) {
    retain(snapshot.left(), filtered(snapshot.right(), filter));
    return this;
  }

  /**
   * Adds an assignment candidate to this match using the currently selected nodes.
   *
   * @param assignmentCandidate the assignment candidate to add
   * @return this match
   */
  public synchronized MatchingSession<LID, A, RID, B, CID> addAssignmentCandidate(
      AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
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
              new AssignmentCandidate<>(
                  id.apply(leftEntry.getKey(), rightEntry.getKey()),
                  Set.of(leftEntry.getKey()),
                  Set.of(rightEntry.getKey()),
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
    kept.values().removeIf(
        assignmentCandidate -> hasMissingParticipants(left, right, assignmentCandidate));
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

    record NodeValue<T>(T value, int capacity, long priority, boolean required) {}
  }
}
