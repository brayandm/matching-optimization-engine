package io.github.brayandm.matching.core.exceptions;

import java.io.Serial;

/** Indicates that an ongoing deletion or a concurrent replacement blocks a mutation. */
public class ConcurrentMatchingModificationException extends IllegalStateException {
  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates an exception describing the failed operation.
   *
   * @param message the reason the operation was blocked
   */
  public ConcurrentMatchingModificationException(String message) {
    super(message);
  }
}
