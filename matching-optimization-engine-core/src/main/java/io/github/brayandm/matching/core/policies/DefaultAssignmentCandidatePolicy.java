package io.github.brayandm.matching.core.policies;

/** Controls whether a prepared match uses assignment candidates registered in the engine. */
public enum DefaultAssignmentCandidatePolicy {
  /** Includes registered assignment candidates whose participants are all in scope. */
  INCLUDE,
  /** Excludes all registered assignment candidates from this match. */
  EXCLUDE
}
