package io.github.brayandm.matching.core.options;

import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntBiFunction;
import java.util.function.ToLongBiFunction;

/**
 * Options for generating pair assignment candidates in a prepared match.
 *
 * @param <LID> the left node ID type
 * @param <A> the left node value type
 * @param <RID> the right node ID type
 * @param <B> the right node value type
 * @param <CID> the assignment candidate ID type
 */
public final class PairAssignmentCandidateOptions<LID, A, RID, B, CID> {
  private Predicate<A> leftNodeFilter = value -> true;
  private Predicate<B> rightNodeFilter = value -> true;
  private BiPredicate<A, B> pairNodeFilter = (left, right) -> true;
  private ToLongBiFunction<A, B> pairNodeCost = (left, right) -> 0;
  private ToIntBiFunction<A, B> pairMaxUses = (left, right) -> 1;
  private BiFunction<LID, RID, CID> assignmentCandidateId;

  /** Creates options that accept every left node, right node and pair by default. */
  public PairAssignmentCandidateOptions() {}

  /**
   * Sets the filter for left nodes.
   *
   * @param filter the left node filter
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setLeftNodeFilter(
      Predicate<A> filter) {
    leftNodeFilter = Objects.requireNonNull(filter);
    return this;
  }

  /**
   * Sets the filter for right nodes.
   *
   * @param filter the right node filter
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setRightNodeFilter(
      Predicate<B> filter) {
    rightNodeFilter = Objects.requireNonNull(filter);
    return this;
  }

  /**
   * Sets the filter for pairs of node values.
   *
   * @param filter the pair filter
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setPairNodeFilter(
      BiPredicate<A, B> filter) {
    pairNodeFilter = Objects.requireNonNull(filter);
    return this;
  }

  /**
   * Sets the cost function. The default returns zero for every pair.
   *
   * @param cost the cost function for a pair of node values
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setPairNodeCost(
      ToLongBiFunction<A, B> cost) {
    pairNodeCost = Objects.requireNonNull(cost);
    return this;
  }

  /**
   * Sets the required assignment candidate ID function.
   *
   * @param id the function that computes an ID from the two node IDs
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setAssignmentCandidateId(
      BiFunction<LID, RID, CID> id) {
    assignmentCandidateId = Objects.requireNonNull(id);
    return this;
  }

  /** {@return the filter for left nodes} */
  public Predicate<A> getLeftNodeFilter() {
    return leftNodeFilter;
  }

  /** {@return the filter for right nodes} */
  public Predicate<B> getRightNodeFilter() {
    return rightNodeFilter;
  }

  /** {@return the filter for pairs of node values} */
  public BiPredicate<A, B> getPairNodeFilter() {
    return pairNodeFilter;
  }

  /** {@return the pair cost function, which defaults to zero} */
  public ToLongBiFunction<A, B> getPairNodeCost() {
    return pairNodeCost;
  }

  /**
   * Sets the function that returns a positive use limit for each generated pair.
   *
   * @param maxUses the use limit function
   * @return these options
   */
  public PairAssignmentCandidateOptions<LID, A, RID, B, CID> setPairMaxUses(
      ToIntBiFunction<A, B> maxUses) {
    pairMaxUses = Objects.requireNonNull(maxUses);
    return this;
  }

  /** {@return the pair use limit function, which defaults to one use} */
  public ToIntBiFunction<A, B> getPairMaxUses() {
    return pairMaxUses;
  }

  /** {@return the assignment candidate ID function, or null if unset} */
  public BiFunction<LID, RID, CID> getAssignmentCandidateId() {
    return assignmentCandidateId;
  }
}
