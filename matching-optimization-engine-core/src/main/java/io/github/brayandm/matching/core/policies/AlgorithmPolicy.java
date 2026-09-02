package io.github.brayandm.matching.core.policies;

/** Algorithms for the matching solver API. */
public enum AlgorithmPolicy {
  /** Chooses the compatible installed algorithm with the lowest estimated work. */
  AUTO,
  /** Solves unit-capacity pair assignments by maximizing cardinality. */
  HOPCROFT_KARP,
  /** Solves pair assignments using min-cost max-flow. */
  MIN_COST_MAX_FLOW,
  /** Solves compatible unit-capacity pair assignments using the Hungarian algorithm. */
  HUNGARIAN,
  /** Solves matching as an integer program, including atomic group assignments. */
  MIP
}
