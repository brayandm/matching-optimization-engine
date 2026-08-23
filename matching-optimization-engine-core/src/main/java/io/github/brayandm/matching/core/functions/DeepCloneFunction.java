package io.github.brayandm.matching.core.functions;

/**
 * Copies a node value without sharing mutable state with the input. Implementations must be safe to
 * call concurrently and may reuse immutable values.
 *
 * @param <T> the node value type
 */
@FunctionalInterface
public interface DeepCloneFunction<T> {
  /**
   * Returns a non-null copy of the supplied value.
   *
   * @param value the node value to copy
   * @return the copied value
   */
  T deepClone(T value);
}
