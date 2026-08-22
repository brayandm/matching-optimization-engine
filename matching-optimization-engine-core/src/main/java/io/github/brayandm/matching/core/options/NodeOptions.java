package io.github.brayandm.matching.core.options;

/** Mutable options for registering a left or right node. */
public final class NodeOptions {
  private int capacity = 1;
  private long priority;
  private boolean required;

  /** Creates options for a node with one slot, zero priority and no coverage requirement. */
  public NodeOptions() {}

  /**
   * Returns the maximum number of selected assignment candidates for this node.
   *
   * @return the capacity
   */
  public int getCapacity() {
    return capacity;
  }

  /**
   * Sets the maximum number of selected assignment candidates for this node.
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
   * Returns whether this node must be covered when it is in scope.
   *
   * @return whether coverage is required
   */
  public boolean isRequired() {
    return required;
  }

  /**
   * Sets whether this node must be covered when it is in scope.
   *
   * @param required whether coverage is required
   * @return these options
   */
  public NodeOptions setRequired(boolean required) {
    this.required = required;
    return this;
  }
}
