package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import java.util.Objects;
import java.util.Set;

/**
 * An assignment candidate that connects two nonempty node sets and is selected as a whole.
 *
 * @param <LID> the left node ID type
 * @param <RID> the right node ID type
 * @param <CID> the assignment candidate ID type
 */
public final class AssignmentCandidate<LID, RID, CID> {
  private final CID id;
  private final Set<LID> leftIds;
  private final Set<RID> rightIds;
  private volatile long cost;
  private int capacity;
  private int reservedCapacity;

  /**
   * Creates an assignment candidate with defensive copies of both node ID sets.
   *
   * @param id the assignment candidate ID
   * @param leftIds the left node IDs
   * @param rightIds the right node IDs
   * @param cost the signed cost per selected use
   * @throws NullPointerException if any ID or set is null
   * @throws IllegalArgumentException if either node ID set is empty
   */
  public AssignmentCandidate(CID id, Set<LID> leftIds, Set<RID> rightIds, long cost) {
    this(id, leftIds, rightIds, cost, 1);
  }

  /**
   * Creates a candidate with one use at zero cost.
   *
   * @param id the assignment candidate ID
   * @param leftIds the left node IDs
   * @param rightIds the right node IDs
   */
  public AssignmentCandidate(CID id, Set<LID> leftIds, Set<RID> rightIds) {
    this(id, leftIds, rightIds, 0, 1);
  }

  /**
   * Creates a candidate with the given use limit and cost per use.
   *
   * @param id the assignment candidate ID
   * @param leftIds the left node IDs
   * @param rightIds the right node IDs
   * @param options the settings copied at construction
   */
  public AssignmentCandidate(
      CID id, Set<LID> leftIds, Set<RID> rightIds, AssignmentCandidateOptions options) {
    this(id, leftIds, rightIds, options.getCost(), options.getMaxUses());
  }

  private AssignmentCandidate(CID id, Set<LID> leftIds, Set<RID> rightIds, long cost, int maxUses) {
    this.id = Objects.requireNonNull(id, "id");
    this.leftIds = Set.copyOf(leftIds);
    this.rightIds = Set.copyOf(rightIds);
    if (this.leftIds.isEmpty() || this.rightIds.isEmpty()) {
      throw new IllegalArgumentException("Both sides must contain at least one node");
    }
    this.cost = cost;
    this.capacity = maxUses;
  }

  /**
   * Creates an assignment candidate with one participant on each side.
   *
   * @param <LID> the left node ID type
   * @param <RID> the right node ID type
   * @param <CID> the assignment candidate ID type
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param cost the signed cost per selected use
   * @return the candidate connecting the two participants
   * @throws NullPointerException if any ID is null
   */
  public static <LID, RID, CID> AssignmentCandidate<LID, RID, CID> pair(
      CID id, LID leftId, RID rightId, long cost) {
    return new AssignmentCandidate<>(id, Set.of(leftId), Set.of(rightId), cost);
  }

  /**
   * Creates a pair with one use at zero cost.
   *
   * @param <LID> the left node ID type
   * @param <RID> the right node ID type
   * @param <CID> the assignment candidate ID type
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @return the pair connecting the two participants
   */
  public static <LID, RID, CID> AssignmentCandidate<LID, RID, CID> pair(
      CID id, LID leftId, RID rightId) {
    return new AssignmentCandidate<>(id, Set.of(leftId), Set.of(rightId));
  }

  /**
   * Creates a pair with the given use limit and cost per use.
   *
   * @param <LID> the left node ID type
   * @param <RID> the right node ID type
   * @param <CID> the assignment candidate ID type
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param options the settings copied at construction
   * @return the pair connecting the two participants
   */
  public static <LID, RID, CID> AssignmentCandidate<LID, RID, CID> pair(
      CID id, LID leftId, RID rightId, AssignmentCandidateOptions options) {
    return new AssignmentCandidate<>(id, Set.of(leftId), Set.of(rightId), options);
  }

  /** {@return the assignment candidate ID} */
  public CID id() {
    return id;
  }

  /** {@return the immutable left node IDs} */
  public Set<LID> leftIds() {
    return leftIds;
  }

  /** {@return the immutable right node IDs} */
  public Set<RID> rightIds() {
    return rightIds;
  }

  /** {@return the current signed cost per selected use} */
  public long cost() {
    return cost;
  }

  /** {@return the remaining capacity represented by this candidate, including reserved uses} */
  public synchronized int maxUses() {
    return capacity;
  }

  /** {@return the number of uses available when this candidate was captured} */
  public synchronized int availableUses() {
    return capacity - reservedCapacity;
  }

  synchronized int reservedUses() {
    return reservedCapacity;
  }

  // Participant locks protect the transaction. The monitor keeps the pair of counters
  // consistent for snapshots that read the candidate without participant locks.
  synchronized void changeUses(int count, MatchingResult.CapacityChange change) {
    switch (change) {
      case RESERVE -> reservedCapacity += count;
      case RELEASE -> reservedCapacity -= count;
      case CONSUME -> capacity -= count;
      case CONSUME_RESERVED -> {
        reservedCapacity -= count;
        capacity -= count;
      }
    }
  }

  void setCost(long cost) {
    this.cost = cost;
  }

  synchronized AssignmentCandidate<LID, RID, CID> copyForRegistration() {
    return new AssignmentCandidate<>(id, leftIds, rightIds, cost, capacity - reservedCapacity);
  }

  /**
   * Copies the current cost and capacity counters and reuses the stable IDs and immutable sets.
   *
   * @return an independent copy of this assignment candidate
   */
  public synchronized AssignmentCandidate<LID, RID, CID> deepCopy() {
    var copy = new AssignmentCandidate<>(id, leftIds, rightIds, cost, capacity);
    copy.reservedCapacity = reservedCapacity;
    return copy;
  }
}
