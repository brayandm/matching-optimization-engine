package io.github.brayandm.matching.core;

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

  /**
   * Creates an assignment candidate with defensive copies of both node ID sets.
   *
   * @param id the assignment candidate ID
   * @param leftIds the left node IDs
   * @param rightIds the right node IDs
   * @param cost the signed cost
   * @throws NullPointerException if any ID or set is null
   * @throws IllegalArgumentException if either node ID set is empty
   */
  public AssignmentCandidate(CID id, Set<LID> leftIds, Set<RID> rightIds, long cost) {
    this.id = Objects.requireNonNull(id, "id");
    this.leftIds = Set.copyOf(leftIds);
    this.rightIds = Set.copyOf(rightIds);
    if (this.leftIds.isEmpty() || this.rightIds.isEmpty()) {
      throw new IllegalArgumentException("Both sides must contain at least one node");
    }
    this.cost = cost;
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
   * @param cost the signed cost
   * @return the candidate connecting the two participants
   * @throws NullPointerException if any ID is null
   */
  public static <LID, RID, CID> AssignmentCandidate<LID, RID, CID> pair(
      CID id, LID leftId, RID rightId, long cost) {
    return new AssignmentCandidate<>(id, Set.of(leftId), Set.of(rightId), cost);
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

  /** {@return the current signed cost} */
  public long cost() {
    return cost;
  }

  void setCost(long cost) {
    this.cost = cost;
  }

  /**
   * Copies the current cost and reuses the stable IDs and immutable sets.
   *
   * @return an independent copy of this assignment candidate
   */
  public AssignmentCandidate<LID, RID, CID> deepCopy() {
    return new AssignmentCandidate<>(id, leftIds, rightIds, cost);
  }
}
