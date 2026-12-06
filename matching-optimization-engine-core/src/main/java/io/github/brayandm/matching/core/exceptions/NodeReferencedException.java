package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;
import java.util.List;

/** Indicates that registered assignment candidates block a non-cascading node deletion. */
public final class NodeReferencedException extends IllegalStateException {
  @Serial private static final long serialVersionUID = 1L;

  /** The affected side, either left or right. */
  private final String side;

  /** The affected node ID. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final Object nodeId;

  /** The IDs of the candidates referencing the node. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final List<?> assignmentCandidateIds;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param side the affected side, either left or right
   * @param nodeId the affected node ID
   * @param assignmentCandidateIds the IDs of the candidates referencing the node
   */
  public NodeReferencedException(String side, Object nodeId, List<?> assignmentCandidateIds) {
    super("Referenced " + side + " node: " + nodeId);
    this.side = side;
    this.nodeId = nodeId;
    this.assignmentCandidateIds = List.copyOf(assignmentCandidateIds);
  }

  /** {@return the affected side, either left or right} */
  public String side() {
    return side;
  }

  /** {@return the affected node ID} */
  public Object nodeId() {
    return nodeId;
  }

  /** {@return the IDs of the candidates referencing the node} */
  public List<?> assignmentCandidateIds() {
    return assignmentCandidateIds;
  }
}
