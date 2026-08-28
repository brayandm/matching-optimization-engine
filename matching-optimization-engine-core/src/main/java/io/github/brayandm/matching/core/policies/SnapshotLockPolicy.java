package io.github.brayandm.matching.core.policies;

/** Determines how a prepared match locks the base graph while copying its inputs. */
public enum SnapshotLockPolicy {
  /**
   * Holds one exclusive graph lock while copying selected nodes and included default assignment
   * candidates. All graph mutations wait until the copy is complete.
   */
  GLOBAL_LOCK,
  /**
   * Copies selected IDs from the concurrent registries when selecting all nodes, then copies each
   * selected node under its own lock. Copies default assignment candidates from the concurrent
   * registry. Elements can be observed at different times.
   */
  PER_ELEMENT_LOCK
}
