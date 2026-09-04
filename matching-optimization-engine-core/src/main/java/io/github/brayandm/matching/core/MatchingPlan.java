package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.Set;

/**
 * The solver selected for a session and the inputs to that decision.
 *
 * @param algorithm the selected algorithm
 * @param objective the objective being planned
 * @param requiredCapabilities the features the algorithm must support
 * @param estimatedComplexity the selected adapter's estimate of work
 */
public record MatchingPlan(
    AlgorithmPolicy algorithm,
    ObjectivePolicy objective,
    Set<Capability> requiredCapabilities,
    double estimatedComplexity) {
  /** Copies the required capabilities. */
  public MatchingPlan {
    requiredCapabilities = Set.copyOf(requiredCapabilities);
  }
}
