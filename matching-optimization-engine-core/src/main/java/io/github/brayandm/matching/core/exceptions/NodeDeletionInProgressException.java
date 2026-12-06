package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that a node is still registered and has been marked for deletion. */
public final class NodeDeletionInProgressException extends ConcurrentMatchingModificationException {
  @Serial private static final long serialVersionUID = 1L;

  /** The affected side, either left or right. */
  private final String side;

  /** The affected node ID. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final Object nodeId;

  /**
   * Creates an exception for a mutation blocked by an ongoing node deletion.
   *
   * @param side the affected side, either left or right
   * @param nodeId the affected node ID
   */
  public NodeDeletionInProgressException(String side, Object nodeId) {
    super("Deletion in progress for " + side + " node: " + nodeId);
    this.side = side;
    this.nodeId = nodeId;
  }

  /** {@return the affected side, either left or right} */
  @SuppressWarnings("unused") // Public API for library callers.
  public String side() {
    return side;
  }

  /** {@return the affected node ID} */
  @SuppressWarnings("unused") // Exposes the node ID to library consumers.
  public Object nodeId() {
    return nodeId;
  }
}
