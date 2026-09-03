package io.github.brayandm.matching.core.policies;

/** Optimization objectives for the matching solver API. */
public enum ObjectivePolicy {
  /** Maximizes the total number of candidate uses. */
  MAXIMIZE_COVERAGE,
  /** Maximizes the number of distinct left nodes covered. */
  MAXIMIZE_LEFT_COVERAGE,
  /** Maximizes the number of distinct right nodes covered. */
  MAXIMIZE_RIGHT_COVERAGE,
  /** Maximizes total candidate uses, then minimizes adjusted cost. */
  MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST,
  /** Maximizes the number of distinct left nodes covered, then minimizes adjusted cost. */
  MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST,
  /** Maximizes the number of distinct right nodes covered, then minimizes adjusted cost. */
  MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST;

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
