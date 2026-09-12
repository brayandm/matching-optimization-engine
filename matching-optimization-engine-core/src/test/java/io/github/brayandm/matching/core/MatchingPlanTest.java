package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.MatchingPlan.Alternative;
import io.github.brayandm.matching.core.MatchingPlan.RejectionReason;
import io.github.brayandm.matching.core.MatchingPlan.TimeFormat;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MatchingPlanTest {
  @Test
  void includesAllPlanningInformationWhenPrinted() {
    var plan =
        new MatchingPlan(
            AlgorithmPolicy.MIN_COST_MAX_FLOW,
            ObjectivePolicy.MAXIMIZE_COVERAGE,
            Set.of(Capability.NODE_CAPACITY),
            3_200_000_000.0,
            Optional.of("Intel Core Ultra 7 258V"));
    assertEquals(
        "MatchingPlan[algorithm=MIN_COST_MAX_FLOW, objective=MAXIMIZE_COVERAGE, "
            + "requiredCapabilities=[NODE_CAPACITY], estimatedTime=3.2 s, estimatedSeconds=3.200, "
            + "estimatedComplexity=3.200e+09, calibrationCpu=Intel Core Ultra 7 258V]",
        plan.toString());
  }

  @Test
  void printsCompatibleAlternativesBeforeMissingCapabilities() {
    var slower =
        new Alternative(
            AlgorithmPolicy.HUNGARIAN,
            RejectionReason.SLOWER_ESTIMATE,
            Set.of(),
            OptionalDouble.of(2_000_000_000.0),
            Optional.empty());
    var incompatible =
        new Alternative(
            AlgorithmPolicy.HOPCROFT_KARP,
            RejectionReason.MISSING_CAPABILITIES,
            Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS),
            OptionalDouble.empty(),
            Optional.empty());
    var plan =
        new MatchingPlan(
            AlgorithmPolicy.MIN_COST_MAX_FLOW,
            ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST,
            Set.of(Capability.ASSIGNMENT_CANDIDATE_COSTS),
            1_000_000_000.0,
            Optional.empty(),
            List.of(slower, incompatible));

    assertEquals("1 s", plan.formattedEstimatedTime());
    assertEquals("1 second", plan.formattedEstimatedTime(TimeFormat.LONG));
    assertEquals("2 s", slower.formattedEstimatedTime().orElseThrow());
    assertEquals("2 seconds", slower.formattedEstimatedTime(TimeFormat.LONG).orElseThrow());
    assertEquals(2, slower.estimatedSeconds().orElseThrow());
    assertTrue(incompatible.estimatedSeconds().isEmpty());

    var lines = plan.toString(TimeFormat.LONG).lines().toList();
    assertTrue(lines.get(0).contains("algorithm=MIN_COST_MAX_FLOW"));
    assertTrue(lines.get(0).contains("estimatedTime=1 second"));
    assertTrue(lines.get(1).contains("HUNGARIAN — higher estimated runtime"));
    assertTrue(lines.get(1).contains("estimatedTime=2 seconds"));
    assertTrue(lines.get(2).contains("HOPCROFT_KARP — missing required capabilities"));
    assertTrue(lines.get(2).endsWith("missingCapabilities=[ASSIGNMENT_CANDIDATE_COSTS]"));
  }

  @ParameterizedTest
  @CsvSource({
    "0, 0 ns",
    "0.2, <1 ns",
    "240, 240 ns",
    "999.7, 1 µs",
    "240000, 240 µs",
    "3200000, 3.2 ms",
    "3200000000, 3.2 s",
    "59900000000, 1 min",
    "720000000000, 12 min",
    "7200000000000, 2 h",
    "172800000000000, 2 d",
    "5259600000000000, 2 mo",
    "63115200000000000, 2 yr"
  })
  void formatsTheEstimateInAReadableUnit(double referenceOperations, String expected) {
    var plan =
        new MatchingPlan(
            AlgorithmPolicy.HOPCROFT_KARP,
            ObjectivePolicy.MAXIMIZE_COVERAGE,
            Set.of(),
            referenceOperations);
    assertEquals(expected, plan.formattedEstimatedTime());
    assertEquals(referenceOperations / 1_000_000_000.0, plan.estimatedSeconds());
  }
}
