package io.github.brayandm.matching.core.policies;

/** Controls when a session reserves and consumes node capacity. */
public enum NodeConsumptionPolicy {
  /** Reserves capacity when creating the session and consumes the selected units on completion. */
  AUTO_RESERVE_AUTO_CONSUME,
  /**
   * Reserves capacity when creating the session and lets the caller consume or release the result.
   */
  AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE,
  /** Leaves capacity available until the caller attempts to consume a result. */
  MANUAL_CONSUME
}
