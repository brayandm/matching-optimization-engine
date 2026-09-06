package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that an existing reservation blocks a mutation. */
public final class ReservationConflictException extends IllegalStateException {
  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param message the reason the operation was blocked
   */
  public ReservationConflictException(String message) {
    super(message);
  }
}
