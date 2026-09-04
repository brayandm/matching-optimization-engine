package io.github.brayandm.matching.core.policies;

/** Optimization objectives for the matching solver API. */
public enum ObjectivePolicy {
  /** Maximizes the total number of candidate uses. */
  MAXIMIZE_COVERAGE,
  /** Maximizes total left node participations. */
  MAXIMIZE_LEFT_COVERAGE,
  /** Maximizes total right node participations. */
  MAXIMIZE_RIGHT_COVERAGE,
  /** Maximizes total candidate uses, then minimizes adjusted cost. */
  MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST,
  /** Maximizes total left node participations, then minimizes adjusted cost. */
  MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST,
  /** Maximizes total right node participations, then minimizes adjusted cost. */
  MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST;

  /**
   * Returns the primary objective contribution of one use of an assignment candidate.
   *
   * @param leftParticipants the number of left participants in the candidate
   * @param rightParticipants the number of right participants in the candidate
   * @return the coverage contributed by one use
   */
  public int coverageWeight(int leftParticipants, int rightParticipants) {
    return switch (this) {
      case MAXIMIZE_LEFT_COVERAGE, MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST -> leftParticipants;
      case MAXIMIZE_RIGHT_COVERAGE, MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST -> rightParticipants;
      default -> 1;
    };
  }

  /** {@return whether to minimize adjusted cost after maximizing coverage} */
  public boolean minimizesCost() {
    return switch (this) {
      case MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST,
          MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST,
          MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST ->
          true;
      default -> false;
    };
  }
}
