package io.github.brayandm.matching.core;

/** Determines how a prepared match locks the base graph while copying its inputs. */
public enum SnapshotMode {
  /**
   * Holds one graph-wide read lock while copying selected nodes and included default assignment
   * candidates. All graph mutations wait until the copy is complete.
   */
  GLOBAL_LOCK,
  /**
   * Traverses the graph without a graph-wide lock. Each selected node and included default
   * assignment candidate is protected against updates and deletion while it is copied. The
   * resulting snapshot can contain elements observed at different times.
   */
  PER_ELEMENT_LOCK
}
