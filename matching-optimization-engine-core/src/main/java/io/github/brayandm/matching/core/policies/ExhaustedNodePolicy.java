package io.github.brayandm.matching.core.policies;

/** Determines what happens when a node’s remaining capacity drops to zero. */
public enum ExhaustedNodePolicy {
  /** Keeps the node registered. */
  KEEP,
  /** Removes the node and the assignment candidates that reference it. */
  DELETE
}
