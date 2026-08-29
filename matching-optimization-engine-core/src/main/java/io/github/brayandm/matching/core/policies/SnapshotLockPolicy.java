package io.github.brayandm.matching.core.policies;

/** Determines how a prepared match locks the base graph while capturing its inputs. */
public enum SnapshotLockPolicy {
  /**
   * Holds one exclusive graph lock while capturing selected node state and included default
   * assignment candidates. Node values are cloned after the lock is released.
   */
  GLOBAL_LOCK,
  /**
   * Copies selected IDs from the concurrent registries when selecting all nodes, then captures each
   * selected node under its own lock. Captures default assignment candidates from the concurrent
   * registry. Elements can be observed at different times. Node values are cloned outside the
   * locks.
   */
  PER_ELEMENT_LOCK
}
