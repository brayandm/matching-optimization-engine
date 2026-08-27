package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.policies.ExhaustedNodePolicy;
import java.util.Objects;

/** Mutable options copied when constructing a matching engine. */
public final class MatchingEngineOptions {
  private ExhaustedNodePolicy exhaustedNodePolicy = ExhaustedNodePolicy.DELETE;

  /** Creates options that delete exhausted nodes. */
  public MatchingEngineOptions() {}

  /** {@return the policy for nodes whose capacity reaches zero} */
  public ExhaustedNodePolicy getExhaustedNodePolicy() {
    return exhaustedNodePolicy;
  }

  /**
   * Sets the policy for nodes whose capacity reaches zero.
   *
   * @param policy the exhausted node policy
   * @return these options
   */
  public MatchingEngineOptions setExhaustedNodePolicy(ExhaustedNodePolicy policy) {
    exhaustedNodePolicy = Objects.requireNonNull(policy, "exhaustedNodePolicy");
    return this;
  }
}
