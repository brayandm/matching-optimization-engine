package io.github.brayandm.matching.core.options;

/**
 * Mutable options for creating an assignment candidate. Selecting it {@code n} times contributes
 * {@code n * cost} to the objective before any node priority bonuses. For example, choosing a
 * candidate twice at a cost of {@code 25} per use contributes {@code 50}.
 */
public final class AssignmentCandidateOptions {
  private long cost;
  private int maxUses = 1;

  /** Creates options for one use at zero cost. */
  public AssignmentCandidateOptions() {}

  /** {@return the signed cost per use} */
  public long getCost() {
    return cost;
  }

  /**
   * Sets the cost charged for each selected use. Defaults to zero.
   *
   * @param cost the signed cost per use
   * @return these options
   */
  public AssignmentCandidateOptions setCost(long cost) {
    this.cost = cost;
    return this;
  }

  /** {@return the initial limit on how many times the candidate can be used} */
  public int getMaxUses() {
    return maxUses;
  }

  /**
   * Sets the initial limit on how many times the candidate can be used. Defaults to one. Each use
   * takes one unit of capacity from every participating node.
   *
   * @param maxUses the positive maximum number of uses
   * @return these options
   * @throws IllegalArgumentException if the maximum is less than one
   */
  public AssignmentCandidateOptions setMaxUses(int maxUses) {
    if (maxUses < 1) throw new IllegalArgumentException("Maximum uses must be positive");
    this.maxUses = maxUses;
    return this;
  }
}
