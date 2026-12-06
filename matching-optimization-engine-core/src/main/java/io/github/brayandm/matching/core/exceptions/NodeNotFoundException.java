package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that a required node is absent from the engine. */
public final class NodeNotFoundException extends IllegalArgumentException {
  @Serial private static final long serialVersionUID = 1L;

  /** The affected side, either left or right. */
  private final String side;

  /** The affected node ID. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final Object nodeId;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param side the affected side, either left or right
   * @param nodeId the affected node ID
   */
  public NodeNotFoundException(String side, Object nodeId) {
    super("Unknown " + side + " node: " + nodeId);
    this.side = side;
    this.nodeId = nodeId;
  }

  /** {@return the affected side, either left or right} */
  public String side() {
    return side;
  }

  /** {@return the affected node ID} */
  public Object nodeId() {
    return nodeId;
  }
}
