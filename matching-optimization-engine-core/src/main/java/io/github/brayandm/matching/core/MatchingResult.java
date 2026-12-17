package io.github.brayandm.matching.core;

import java.util.Collections;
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
  private final Map<CID, Integer> selectedCounts;
  private final Map<CID, AssignmentCandidate<LID, RID, CID>> selectedById;
  private final Map<AssignmentCandidate<LID, RID, CID>, Integer> pending = new LinkedHashMap<>();
  private final BiPredicate<Capacity<LID, RID, CID>, CapacityChange> change;
  private final boolean reserved;
  private final Capacity<LID, RID, CID> captured;
  private Map<CID, Integer> pendingCounts;
  private MatchingSummary<LID, RID, CID> summary;
  private boolean closed;

  MatchingResult(
      Map<AssignmentCandidate<LID, RID, CID>, Integer> selected,
      Capacity<LID, RID, CID> captured,
      BiPredicate<Capacity<LID, RID, CID>, CapacityChange> change,
      boolean reserved) {
    this.selected = List.copyOf(selected.keySet());
    this.captured = captured;
    this.change = change;
    this.reserved = reserved;
    var counts = new LinkedHashMap<CID, Integer>();
    var candidatesById =
        HashMap.<CID, AssignmentCandidate<LID, RID, CID>>newHashMap(selected.size());
    selected.forEach(
        (candidate, count) -> {
          counts.put(candidate.id(), count);
          candidatesById.put(candidate.id(), candidate);
        });
    selectedById = candidatesById;
    selectedCounts = Collections.unmodifiableMap(counts);
    pendingCounts = selectedCounts;
    pending.putAll(selected);
  }

  /** {@return the selected assignment candidates in selection order, even after closing} */
  public List<AssignmentCandidate<LID, RID, CID>> selectedAssignmentCandidates() {
    return selected;
  }

  /** {@return a map from assignment candidate IDs to selected use counts, even after closing} */
  public Map<CID, Integer> selectedAssignmentCounts() {
    return selectedCounts;
  }

  /** {@return an immutable summary of the original selection and captured node capacities} */
  public synchronized MatchingSummary<LID, RID, CID> summary() {
    if (summary == null) {
      summary = MatchingSummary.from(captured.left(), captured.right(), selected, selectedCounts);
    }
    return summary;
  }

  /**
   * {@return an immutable snapshot of the candidate use counts still pending consumption or
   * release}
   *
   * <p>The map is empty after all uses are consumed or released, including after closing.
   */
  public synchronized Map<CID, Integer> pendingAssignmentCounts() {
    if (pendingCounts == null) {
      var counts = new LinkedHashMap<CID, Integer>();
      pending.forEach((candidate, count) -> counts.put(candidate.id(), count));
      pendingCounts = Collections.unmodifiableMap(counts);
    }
    return pendingCounts;
  }

  /**
   * {@return whether all remaining assignment candidates could be consumed together}
   *
   * @throws IllegalStateException if this result is closed
   */
  public synchronized boolean consume() {
    ensureOpen();
    return consumePending(pending);
  }

  /**
   * Consumes all selected uses of the assignment candidate.
   *
   * @param id the ID of a selected assignment candidate
   * @return whether the assignment candidate was pending and could be consumed
   * @throws IllegalStateException if this result is closed
   */
  public synchronized boolean consume(CID id) {
    ensureOpen();
    var assignmentCandidate = pendingAssignmentCandidate(id);
    return assignmentCandidate != null
        && consumePending(Map.of(assignmentCandidate, pending.get(assignmentCandidate)));
  }

  /**
   * Releases the reservations of all remaining items and discards them.
   *
   * @throws IllegalStateException if this result is closed
   */
  public synchronized void release() {
    ensureOpen();
    releasePending(pending);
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
    if (assignmentCandidate != null)
      releasePending(Map.of(assignmentCandidate, pending.get(assignmentCandidate)));
  }

  /** Releases all pending reservations and closes this result. Repeated calls have no effect. */
  @Override
  public synchronized void close() {
    if (closed) return;
    releasePending(pending);
    closed = true;
  }

  private void ensureOpen() {
    if (closed) throw new IllegalStateException("Matching result is closed");
  }

  private AssignmentCandidate<LID, RID, CID> pendingAssignmentCandidate(CID id) {
    var candidate = selectedById.get(id);
    if (candidate == null) {
      throw new IllegalArgumentException("Unknown selected assignment candidate: " + id);
    }
    return pending.containsKey(candidate) ? candidate : null;
  }

  private boolean consumePending(Map<AssignmentCandidate<LID, RID, CID>, Integer> assignments) {
    if (!change.test(
        Capacity.count(assignments),
        reserved ? CapacityChange.CONSUME_RESERVED : CapacityChange.CONSUME)) {
      return false;
    }
    discard(assignments);
    return true;
  }

  private void releasePending(Map<AssignmentCandidate<LID, RID, CID>, Integer> assignments) {
    if (reserved && !change.test(Capacity.count(assignments), CapacityChange.RELEASE)) {
      throw new IllegalStateException("Could not release reserved capacity");
    }
    discard(assignments);
  }

  private void discard(Map<AssignmentCandidate<LID, RID, CID>, Integer> assignments) {
    if (assignments.isEmpty()) return;
    if (assignments == pending) pending.clear();
    else pending.keySet().removeAll(assignments.keySet());
    pendingCounts = null;
  }

  enum CapacityChange {
    RESERVE,
    RELEASE,
    CONSUME,
    CONSUME_RESERVED
  }

  record Capacity<LID, RID, CID>(
      Map<LID, Integer> left, Map<RID, Integer> right, Map<CID, Integer> edges) {
    static <LID, RID, CID> Capacity<LID, RID, CID> count(
        Map<AssignmentCandidate<LID, RID, CID>, Integer> assignments) {
      var left = new HashMap<LID, Integer>();
      var right = new HashMap<RID, Integer>();
      var edges = new HashMap<CID, Integer>();
      assignments.forEach(
          (candidate, count) -> {
            for (var id : candidate.leftIds()) left.merge(id, count, Math::addExact);
            for (var id : candidate.rightIds()) right.merge(id, count, Math::addExact);
            edges.put(candidate.id(), count);
          });
      return new Capacity<>(left, right, edges);
    }

    Capacity<LID, RID, CID> minus(Capacity<LID, RID, CID> used) {
      return new Capacity<>(subtract(left, used.left), subtract(right, used.right), Map.of());
    }

    Capacity<LID, RID, CID> sharedWithin(
        MatchingSession.MatchSnapshot<LID, ?, RID, ?, CID> snapshot) {
      return new Capacity<>(
          retain(left, snapshot.left()),
          retain(right, snapshot.right()),
          retain(edges, snapshot.assignmentCandidates()));
    }

    private static <ID> Map<ID, Integer> retain(Map<ID, Integer> units, Map<ID, ?> included) {
      var retained = new HashMap<>(units);
      retained.keySet().retainAll(included.keySet());
      return retained;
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
