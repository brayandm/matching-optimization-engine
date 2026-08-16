package io.github.brayandm.matching.core;

/** Determines how a prepared match locks the base graph while copying its inputs. */
public enum SnapshotMode {
  /**
   * Holds one graph-wide read lock while copying selected nodes and included default assignment candidates.
   * All graph mutations wait until the copy is complete.
   */
  GLOBAL_LOCK,
  /**
   * Collects IDs under a brief membership lock for each side that selects all nodes. After
   * releasing those locks, it copies each selected node under its own lock and reads immutable
   * default assignment candidates from the concurrent registry. Elements can be observed at
   * different times.
   */
  PER_ELEMENT_LOCK
}
