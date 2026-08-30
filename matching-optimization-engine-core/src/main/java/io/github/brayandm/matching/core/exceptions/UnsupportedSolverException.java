package io.github.brayandm.matching.core.exceptions;

/** Indicates that the requested solver is unavailable or incompatible with the problem. */
public final class UnsupportedSolverException extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  /**
   * Creates a solver compatibility error.
   *
   * @param message explains why the solver cannot run
   */
  public UnsupportedSolverException(String message) {
    super(message);
  }
}
