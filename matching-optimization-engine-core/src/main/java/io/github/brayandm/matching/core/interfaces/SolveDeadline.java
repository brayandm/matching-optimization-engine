package io.github.brayandm.matching.core.interfaces;

import java.time.Duration;
import java.util.Objects;

/** A shared time budget that solver adapters can check between steps. */
@FunctionalInterface
public interface SolveDeadline {
  /**
   * Returns the time left in nanoseconds. Zero means the deadline has expired and {@link
   * Long#MAX_VALUE} means there is no deadline.
   *
   * @return the nonnegative remaining budget
   */
  long remainingNanos();

  /** {@return whether the time budget is exhausted} */
  default boolean isExpired() {
    return remainingNanos() == 0;
  }

  /** {@return a budget with no time limit} */
  static SolveDeadline unlimited() {
    return () -> Long.MAX_VALUE;
  }

  /**
   * Starts a time budget measured with the monotonic clock.
   *
   * @param timeLimit the nonnegative duration
   * @return the running time budget
   * @throws IllegalArgumentException if the duration is negative
   */
  static SolveDeadline start(Duration timeLimit) {
    Objects.requireNonNull(timeLimit);
    if (timeLimit.isNegative())
      throw new IllegalArgumentException("Time limit must be nonnegative");
    long budget =
        timeLimit.compareTo(Duration.ofNanos(Long.MAX_VALUE - 1)) >= 0
            ? Long.MAX_VALUE - 1
            : timeLimit.toNanos();
    long start = System.nanoTime();
    return () -> Math.max(0, budget - (System.nanoTime() - start));
  }
}
