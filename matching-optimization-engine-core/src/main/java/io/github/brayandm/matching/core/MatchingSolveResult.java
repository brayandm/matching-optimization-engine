package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import java.util.Objects;
import java.util.Optional;

/**
 * Solver outcome and the session-owned result when a valid selection was found.
 *
 * @param <LID> left node ID type
 * @param <RID> right node ID type
 * @param <CID> assignment candidate ID type
 * @param status solver outcome
 * @param result the matching result for a feasible or optimal selection
 */
public record MatchingSolveResult<LID, RID, CID>(
    Status status, Optional<MatchingResult<LID, RID, CID>> result) {
  /** Validates that a result is present exactly when the solver found a selection. */
  public MatchingSolveResult {
    Objects.requireNonNull(status);
    Objects.requireNonNull(result);
    if (result.isPresent() != (status == Status.OPTIMAL || status == Status.FEASIBLE)) {
      throw new IllegalArgumentException("Result does not match solver status: " + status);
    }
  }
}
