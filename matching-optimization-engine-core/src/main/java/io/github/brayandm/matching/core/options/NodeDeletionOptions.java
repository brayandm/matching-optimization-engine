package io.github.brayandm.matching.core.options;

/** Options for deleting a node that participates in default assignment candidates. */
public final class NodeDeletionOptions {
  private boolean deleteReferencingAssignmentCandidates;

  /** Creates options that reject deletion of a referenced node. */
  public NodeDeletionOptions() {}

  /**
   * Returns whether to remove every referencing assignment candidate.
   *
   * @return whether cascading deletion is enabled
   */
  public boolean isDeleteReferencingAssignmentCandidates() {
    return deleteReferencingAssignmentCandidates;
  }

  /**
   * Configures removal of complete referencing assignment candidates during node deletion.
   *
   * @param enabled whether to remove referencing assignment candidates
   * @return these options
   */
  public NodeDeletionOptions setDeleteReferencingAssignmentCandidates(boolean enabled) {
    deleteReferencingAssignmentCandidates = enabled;
    return this;
  }
}
