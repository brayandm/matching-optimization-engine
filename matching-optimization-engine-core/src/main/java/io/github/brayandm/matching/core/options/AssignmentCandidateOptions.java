package io.github.brayandm.matching.core.options;

/** Mutable options for creating an assignment candidate. */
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
   * Sets the cost per use.
   *
   * @param cost the signed cost per use
   * @return these options
   */
  public AssignmentCandidateOptions setCost(long cost) {
    this.cost = cost;
    return this;
  }

  /** {@return the maximum number of uses} */
  public int getMaxUses() {
    return maxUses;
  }

  /**
   * Sets the maximum number of uses.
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
