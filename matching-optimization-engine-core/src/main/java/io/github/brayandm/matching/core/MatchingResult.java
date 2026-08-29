package io.github.brayandm.matching.core;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * The selected assignment candidates of a matching session and their capacity operations.
 *
 * @param <LID> left node ID type
 * @param <RID> right node ID type
 * @param <CID> assignment candidate ID type
 */
public final class MatchingResult<LID, RID, CID> implements AutoCloseable {
  private final List<AssignmentCandidate<LID, RID, CID>> selected;
  private final Map<CID, AssignmentCandidate<LID, RID, CID>> pending = new LinkedHashMap<>();
  private final BiPredicate<Capacity<LID, RID>, CapacityChange> change;
  private final boolean reserved;
  private boolean closed;

  MatchingResult(
      List<AssignmentCandidate<LID, RID, CID>> selected,
      BiPredicate<Capacity<LID, RID>, CapacityChange> change,
      boolean reserved) {
    this.selected = List.copyOf(selected);
    this.change = change;
    this.reserved = reserved;
    for (var assignmentCandidate : selected) {
      pending.put(assignmentCandidate.id(), assignmentCandidate);
    }
  }

  /** {@return the selected assignment candidates in selection order, even after closing} */
  public List<AssignmentCandidate<LID, RID, CID>> selectedAssignmentCandidates() {
    return selected;
  }

  /**
   * {@return whether all remaining assignment candidates could be consumed together}
   *
   * @throws IllegalStateException if this result is closed
   */
  public synchronized boolean consume() {
    ensureOpen();
    return consumePending(List.copyOf(pending.values()));
  }

  /**
   * Consumes one unit from every participant of the selected assignment candidate.
   *
   * @param id the ID of a selected assignment candidate
   * @return whether the assignment candidate was pending and could be consumed
   * @throws IllegalStateException if this result is closed
   */
  public synchronized boolean consume(CID id) {
    ensureOpen();
    var assignmentCandidate = pendingAssignmentCandidate(id);
    return assignmentCandidate != null && consumePending(List.of(assignmentCandidate));
  }

  /**
   * Releases the reservations of all remaining items and discards them.
   *
   * @throws IllegalStateException if this result is closed
   */
  public synchronized void release() {
    ensureOpen();
    releasePending(List.copyOf(pending.values()));
  }

  /**
   * Releases an item's reservation and discards it.
   *
   * @param id the ID of a selected assignment candidate
   * @throws IllegalStateException if this result is closed
   */
  public synchronized void release(CID id) {
    ensureOpen();
    var assignmentCandidate = pendingAssignmentCandidate(id);
    if (assignmentCandidate != null) releasePending(List.of(assignmentCandidate));
  }

  /** Releases all pending reservations and closes this result. Repeated calls have no effect. */
  @Override
  public synchronized void close() {
    if (closed) return;
    releasePending(List.copyOf(pending.values()));
    closed = true;
  }

  private void ensureOpen() {
    if (closed) throw new IllegalStateException("Matching result is closed");
  }

  private AssignmentCandidate<LID, RID, CID> pendingAssignmentCandidate(CID id) {
    var assignmentCandidate = pending.get(id);
    if (assignmentCandidate == null && selected.stream().noneMatch(item -> item.id().equals(id))) {
      throw new IllegalArgumentException("Unknown selected assignment candidate: " + id);
    }
    return assignmentCandidate;
  }

  private boolean consumePending(
      Collection<AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
    var capacity = Capacity.count(assignmentCandidates);
    if (!change.test(
        capacity, reserved ? CapacityChange.CONSUME_RESERVED : CapacityChange.CONSUME)) {
      return false;
    }
    discard(assignmentCandidates);
    return true;
  }

  private void releasePending(Collection<AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
    if (reserved && !change.test(Capacity.count(assignmentCandidates), CapacityChange.RELEASE)) {
      throw new IllegalStateException("Could not release reserved capacity");
    }
    discard(assignmentCandidates);
  }

  private void discard(Collection<AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
    for (var assignmentCandidate : assignmentCandidates) pending.remove(assignmentCandidate.id());
  }

  enum CapacityChange {
    RESERVE,
    RELEASE,
    CONSUME,
    CONSUME_RESERVED
  }

  record Capacity<LID, RID>(Map<LID, Integer> left, Map<RID, Integer> right) {
    static <LID, RID, CID> Capacity<LID, RID> count(
        Collection<AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
      var left = new HashMap<LID, Integer>();
      var right = new HashMap<RID, Integer>();
      for (var assignmentCandidate : assignmentCandidates) {
        for (var id : assignmentCandidate.leftIds()) left.merge(id, 1, Math::addExact);
        for (var id : assignmentCandidate.rightIds()) right.merge(id, 1, Math::addExact);
      }
      return new Capacity<>(left, right);
    }

    Capacity<LID, RID> minus(Capacity<LID, RID> used) {
      return new Capacity<>(subtract(left, used.left), subtract(right, used.right));
    }

    private static <ID> Map<ID, Integer> subtract(
        Map<ID, Integer> available, Map<ID, Integer> used) {
      var remaining = new HashMap<>(available);
      remaining.values().removeIf(value -> value == 0);
      used.forEach(
          (id, amount) -> {
            int units = remaining.getOrDefault(id, 0) - amount;
            if (units < 0)
              throw new IllegalArgumentException("Insufficient captured capacity: " + id);
            if (units == 0) remaining.remove(id);
            else remaining.put(id, units);
          });
      return remaining;
    }
  }
}
