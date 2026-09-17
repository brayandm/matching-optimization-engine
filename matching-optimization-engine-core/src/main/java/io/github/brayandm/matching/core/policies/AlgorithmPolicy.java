package io.github.brayandm.matching.core.policies;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import java.util.Locale;
import java.util.Set;

/** Algorithms implemented by bundled solver adapters. */
public enum AlgorithmPolicy {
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
  HIGHS;

  /** {@return the lowercase, hyphenated ID corresponding to this policy} */
  public String id() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /**
   * Reports the feature set of this policy's bundled adapter.
   *
   * @return the bundled adapter's capabilities
   */
  public Set<Capability> bundledCapabilities() {
    return switch (this) {
      case HOPCROFT_KARP -> Set.of();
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
