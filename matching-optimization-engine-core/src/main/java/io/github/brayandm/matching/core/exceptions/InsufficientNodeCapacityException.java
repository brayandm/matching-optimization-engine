package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that a subtraction exceeds a node’s remaining capacity. */
public final class InsufficientNodeCapacityException extends IllegalArgumentException {
  @Serial private static final long serialVersionUID = 1L;

  /** The affected side, either left or right. */
  private final String side;

  /** The affected node ID. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final Object nodeId;

  /** The remaining capacity including reserved units. */
  private final int remainingCapacity;

  /** The number of units requested for subtraction. */
  private final int requestedAmount;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param side the affected side, either left or right
   * @param nodeId the affected node ID
   * @param remainingCapacity the remaining capacity including reserved units
   * @param requestedAmount the number of units requested for subtraction
   */
  public InsufficientNodeCapacityException(
      String side, Object nodeId, int remainingCapacity, int requestedAmount) {
    super(
        "Cannot subtract "
            + requestedAmount
            + " from remaining capacity "
            + remainingCapacity
            + " for "
            + side
            + " node: "
            + nodeId);
    this.side = side;
    this.nodeId = nodeId;
    this.remainingCapacity = remainingCapacity;
    this.requestedAmount = requestedAmount;
  }

  /** {@return the affected side, either left or right} */
  @SuppressWarnings("unused") // Public API for library callers.
  public String side() {
    return side;
  }

  /** {@return the affected node ID} */
  public Object nodeId() {
    return nodeId;
  }

  /** {@return the remaining capacity including reserved units} */
  public int remainingCapacity() {
    return remainingCapacity;
  }

  /** {@return the number of units requested for subtraction} */
  public int requestedAmount() {
    return requestedAmount;
  }
}
