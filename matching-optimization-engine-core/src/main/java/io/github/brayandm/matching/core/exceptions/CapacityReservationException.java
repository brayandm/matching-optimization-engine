package io.github.brayandm.matching.core.exceptions;

/** Indicates that the requested shared node or assignment capacity could not be reserved. */
public final class CapacityReservationException extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  /**
   * Creates a capacity reservation error.
   *
   * @param message explains which capacity could not be reserved
   */
  public CapacityReservationException(String message) {
    super(message);
  }
}
