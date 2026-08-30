package io.github.brayandm.matching.core.policies;

/** Algorithms for the planned matching solver API. */
public enum AlgorithmPolicy {
  /** Solves pair assignments using min-cost max-flow. */
  MIN_COST_MAX_FLOW,
  /** Solves compatible unit-capacity pair assignments using the Hungarian algorithm. */
  HUNGARIAN,
  /** Solves matching as an integer program, including atomic group assignments. */
  MIP
}
