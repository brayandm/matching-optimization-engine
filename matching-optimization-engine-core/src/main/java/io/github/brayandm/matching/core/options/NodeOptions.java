package io.github.brayandm.matching.core.options;

/** Mutable options for registering a left or right node. */
public final class NodeOptions {
  private int capacity = 1;
  private long priority;
  private int minParticipations;

  /** Creates options for a node with one slot, zero priority and no coverage requirement. */
  public NodeOptions() {}

  /**
   * Returns the maximum number of selected assignment uses for this node.
   *
   * @return the capacity
   */
  public int getCapacity() {
    return capacity;
  }

  /**
   * Sets the maximum number of selected assignment uses for this node.
   *
   * @param capacity the nonnegative capacity
   * @return these options
   * @throws IllegalArgumentException if capacity is negative
   */
  public NodeOptions setCapacity(int capacity) {
    if (capacity < 0) {
      throw new IllegalArgumentException("Capacity must be nonnegative");
    }
    this.capacity = capacity;
    return this;
  }

  /**
   * Returns the cost bonus awarded once when this node is covered.
   *
   * @return the priority
   */
  public long getPriority() {
    return priority;
  }

  /**
   * Sets the cost bonus awarded once when this node is covered.
   *
   * @param priority the nonnegative cost bonus
   * @return these options
   * @throws IllegalArgumentException if priority is negative
   */
  public NodeOptions setPriority(long priority) {
    if (priority < 0) {
      throw new IllegalArgumentException("Priority must be nonnegative");
    }
    this.priority = priority;
    return this;
  }

  /**
   * Returns the minimum number of selected assignment uses for this node.
   *
   * @return the minimum, or zero if participation is optional
   */
  public int getMinParticipations() {
    return minParticipations;
  }

  /**
   * Sets the minimum number of selected assignment uses when this node is in scope. The minimum
   * must be at most the configured capacity when the node is added.
   *
   * @param minParticipations the nonnegative minimum
   * @return these options
   * @throws IllegalArgumentException if the minimum is negative
   */
  public NodeOptions setMinParticipations(int minParticipations) {
    if (minParticipations < 0) {
      throw new IllegalArgumentException("Minimum participations must be nonnegative");
    }
    this.minParticipations = minParticipations;
    return this;
  }
}
