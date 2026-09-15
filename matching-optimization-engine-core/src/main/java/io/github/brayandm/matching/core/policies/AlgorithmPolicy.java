package io.github.brayandm.matching.core.policies;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import java.util.Locale;
import java.util.Set;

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
  /** Solves matching as a mixed-integer program with SCIP. */
  SCIP,
  /** Solves matching as an integer program with OR-Tools CP-SAT. */
  CP_SAT,
  /** Solves matching as a mixed-integer program with HiGHS. */
  HIGHS,
  /** Identifies an adapter outside the bundled policies in an execution plan. */
  CUSTOM;

  /** {@return the lowercase, hyphenated ID corresponding to this policy} */
  public String id() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /**
   * Reports the feature set of this policy's bundled adapter.
   *
   * @return the bundled adapter's capabilities, or an empty set for automatic selection
   */
  public Set<Capability> bundledCapabilities() {
    return switch (this) {
      case AUTO, CUSTOM, HOPCROFT_KARP -> Set.of();
      case HUNGARIAN -> Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS, Capability.NODE_PRIORITIES);
      case MIN_COST_MAX_FLOW ->
          Set.of(
              Capability.NODE_CAPACITY,
              Capability.NODE_MIN_PARTICIPATIONS,
              Capability.NODE_PRIORITIES,
              Capability.ASSIGNMENT_CANDIDATE_COSTS,
              Capability.ASSIGNMENT_CANDIDATE_MULTIPLE_USES);
      case SCIP, CP_SAT, HIGHS -> Set.of(Capability.values());
    };
  }
}
