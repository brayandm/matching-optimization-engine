package io.github.brayandm.matching.core;

/** Determines what happens when a selected node is missing during match preparation. */
public enum MissingNodePolicy {
  /** Fails for explicitly selected IDs and skips missing nodes when selecting all. */
  FAIL_IF_EXPLICIT,
  /** Fails preparation with the side and ID of the missing node. */
  FAIL,
  /** Skips missing nodes and continues preparation. */
  IGNORE;

  boolean failsFor(NodeSelection<?> selection) {
    return this == FAIL || (this == FAIL_IF_EXPLICIT && !selection.isAll());
  }
}
