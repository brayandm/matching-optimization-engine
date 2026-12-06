package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that a requested assignment candidate is absent from the engine. */
public final class AssignmentCandidateNotFoundException extends IllegalArgumentException {
  @Serial private static final long serialVersionUID = 1L;

  /** The missing registered assignment candidate ID. */
  @SuppressWarnings({"serial", "RedundantSuppression"}) // javac checks the declared field type.
  private final Object assignmentCandidateId;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param assignmentCandidateId the missing registered assignment candidate ID
   */
  public AssignmentCandidateNotFoundException(Object assignmentCandidateId) {
    super("Unknown assignment candidate: " + assignmentCandidateId);
    this.assignmentCandidateId = assignmentCandidateId;
  }

  /** {@return the missing registered assignment candidate ID} */
  public Object assignmentCandidateId() {
    return assignmentCandidateId;
  }
}
