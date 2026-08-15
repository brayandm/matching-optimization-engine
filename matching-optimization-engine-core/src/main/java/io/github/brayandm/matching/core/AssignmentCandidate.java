package io.github.brayandm.matching.core;

import java.util.Objects;
import java.util.Set;

/**
 * An assignment candidate that connects two nonempty node sets and is selected as a whole.
 *
 * @param id the assignment candidate ID
 * @param leftIds the immutable set of left node IDs
 * @param rightIds the immutable set of right node IDs
 * @param cost the signed cost of selecting the entire assignment candidate
 * @param <LID> the left node ID type
 * @param <RID> the right node ID type
 * @param <CID> the assignment candidate ID type
 */
public record AssignmentCandidate<LID, RID, CID>(
    CID id, Set<LID> leftIds, Set<RID> rightIds, long cost) {

  /**
   * Creates an assignment candidate with defensive copies of both node ID sets.
   *
   * @throws NullPointerException if any ID or set is null
   * @throws IllegalArgumentException if either node ID set is empty
   */
  public AssignmentCandidate {
    Objects.requireNonNull(id, "id");
    leftIds = Set.copyOf(leftIds);
    rightIds = Set.copyOf(rightIds);
    if (leftIds.isEmpty() || rightIds.isEmpty()) {
      throw new IllegalArgumentException("Both sides must contain at least one node");
    }
  }
}
