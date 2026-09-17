package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * The solver selected for a session and the inputs to that decision.
 *
 * @param algorithm the selected bundled algorithm, when applicable
 * @param objective the objective being planned
 * @param requiredCapabilities the features the algorithm must support
 * @param estimatedComplexity the selected adapter's calibrated work estimate
 * @param calibrationCpu the CPU used to calibrate the estimate, when supplied by the adapter
 * @param alternatives the other adapters considered, with runnable ones ordered by estimated time
 *     before unavailable or incompatible ones
 * @param solverId the selected adapter's stable identifier
 */
public record MatchingPlan(
    Optional<AlgorithmPolicy> algorithm,
    ObjectivePolicy objective,
    Set<Capability> requiredCapabilities,
    double estimatedComplexity,
    Optional<String> calibrationCpu,
    List<Alternative> alternatives,
    String solverId) {
  /** Copies the required capabilities and alternatives. */
  public MatchingPlan {
    Objects.requireNonNull(algorithm);
    requiredCapabilities = Set.copyOf(requiredCapabilities);
    Objects.requireNonNull(calibrationCpu);
    alternatives = List.copyOf(alternatives);
    Objects.requireNonNull(solverId);
  }

  /**
   * Creates a plan without CPU calibration metadata.
   *
   * @param algorithm the selected algorithm
   * @param objective the objective being planned
   * @param requiredCapabilities the features the algorithm must support
   * @param estimatedComplexity the selected adapter's work estimate
   */
  public MatchingPlan(
      AlgorithmPolicy algorithm,
      ObjectivePolicy objective,
      Set<Capability> requiredCapabilities,
      double estimatedComplexity) {
    this(algorithm, objective, requiredCapabilities, estimatedComplexity, Optional.empty());
  }

  /**
   * Creates a plan with CPU calibration metadata and no alternatives.
   *
   * @param algorithm the selected algorithm
   * @param objective the objective being planned
   * @param requiredCapabilities the features the algorithm must support
   * @param estimatedComplexity the selected adapter's work estimate
   * @param calibrationCpu the CPU used to calibrate the estimate, when known
   */
  @SuppressWarnings("OptionalUsedAsFieldOrParameterType") // Matches the record component type.
  public MatchingPlan(
      AlgorithmPolicy algorithm,
      ObjectivePolicy objective,
      Set<Capability> requiredCapabilities,
      double estimatedComplexity,
      Optional<String> calibrationCpu) {
    this(
        algorithm, objective, requiredCapabilities, estimatedComplexity, calibrationCpu, List.of());
  }

  /**
   * Creates a plan using the policy's ID.
   *
   * @param algorithm the selected algorithm
   * @param objective the objective being planned
   * @param requiredCapabilities the features the algorithm must support
   * @param estimatedComplexity the selected adapter's work estimate
   * @param calibrationCpu the CPU used to calibrate the estimate, when known
   * @param alternatives the other adapters considered
   */
  @SuppressWarnings("OptionalUsedAsFieldOrParameterType") // Matches the record component type.
  public MatchingPlan(
      AlgorithmPolicy algorithm,
      ObjectivePolicy objective,
      Set<Capability> requiredCapabilities,
      double estimatedComplexity,
      Optional<String> calibrationCpu,
      List<Alternative> alternatives) {
    this(
        Optional.of(algorithm),
        objective,
        requiredCapabilities,
        estimatedComplexity,
        calibrationCpu,
        alternatives,
        algorithm.id());
  }

  /** {@return the estimated solver runtime in seconds} */
  public double estimatedSeconds() {
    return estimatedComplexity / 1_000_000_000.0;
  }

  /**
   * Formats the estimated runtime in an appropriate unit from nanoseconds to years.
   *
   * @return a compact duration such as {@code 240 µs}, {@code 3.2 s}, or {@code 12 min}
   */
  public String formattedEstimatedTime() {
    return formattedEstimatedTime(TimeFormat.SHORT);
  }

  /**
   * Formats the estimated duration using abbreviations or full English unit names.
   *
   * @param format the desired unit format
   * @return the formatted estimate
   */
  public String formattedEstimatedTime(TimeFormat format) {
    return formatTime(estimatedComplexity, format);
  }

  private static String formatTime(double nanos, TimeFormat format) {
    Objects.requireNonNull(format);
    if (nanos > 0 && nanos < 1) return "<1 " + EstimateUnit.NANOSECONDS.label(format, 1);
    var units = EstimateUnit.values();
    var unit = units[0];
    for (int i = 1; i < units.length; i++) {
      var next = units[i];
      if (nanos < next.nanos - unit.nanos / 2) break;
      unit = next;
    }

    double value = nanos / unit.nanos;
    if (value >= 1_000_000)
      return String.format(Locale.ROOT, "%.0e %s", value, unit.label(format, value));
    double rounded = value < 10 ? Math.round(value * 10) / 10.0 : Math.round(value);
    String pattern = rounded == Math.rint(rounded) ? "%.0f %s" : "%.1f %s";
    return String.format(Locale.ROOT, pattern, rounded, unit.label(format, rounded));
  }

  @Override
  @SuppressWarnings("NullableProblems")
  public String toString() {
    return toString(TimeFormat.SHORT);
  }

  /**
   * Displays the selected solver first, followed by the alternatives.
   *
   * @param format the desired unit format for all runtime estimates
   * @return the formatted plan
   */
  public String toString(TimeFormat format) {
    var solverLabel =
        algorithm.filter(policy -> policy.id().equals(solverId)).isPresent()
            ? "algorithm"
            : "solverId";
    var summary =
        String.format(
            Locale.ROOT,
            "MatchingPlan[%s=%s, objective=%s, requiredCapabilities=%s, "
                + "estimatedTime=%s, estimatedSeconds=%.4g, estimatedComplexity=%.4g, calibrationCpu=%s]",
            solverLabel,
            displayAlgorithm(algorithm, solverId),
            objective,
            requiredCapabilities.stream().sorted().toList(),
            formattedEstimatedTime(format),
            estimatedSeconds(),
            estimatedComplexity,
            calibrationCpu.orElse("unknown"));
    var report = new StringBuilder(summary);
    for (var alternative : alternatives) {
      report.append(System.lineSeparator()).append("  - ").append(alternative.describe(format));
    }
    return report.toString();
  }

  /** The unit style for a human-readable runtime estimate. */
  public enum TimeFormat {
    /** Use abbreviations such as {@code 1 s}. */
    SHORT,
    /** Use full English names such as {@code 1 second}. */
    LONG
  }

  /** Explains why an adapter was considered but not selected. */
  public enum RejectionReason {
    /** The chosen adapter had a lower estimate. */
    SLOWER_ESTIMATE("higher estimated runtime"),
    /** The estimates were equal and the planner's tie-break favored the winner. */
    TIE_BREAK("equal estimate, tie-break favored the selected adapter"),
    /** The problem requires features the adapter does not support. */
    MISSING_CAPABILITIES("missing required capabilities"),
    /** No adapter for this policy was found in the runtime classpath. */
    NOT_INSTALLED("adapter is not installed"),
    /** The adapter cannot honor the requested time limit. */
    TIME_LIMIT_UNSUPPORTED("adapter does not support a solve time limit"),
    /** The problem's objective is outside the adapter's representable range. */
    OBJECTIVE_UNSUPPORTED("adapter cannot represent this objective");

    private final String description;

    RejectionReason(String description) {
      this.description = description;
    }

    /** {@return a human-readable explanation} */
    public String description() {
      return description;
    }
  }

  /**
   * An algorithm considered by the planner and the reason it was rejected.
   *
   * @param algorithm the rejected bundled algorithm, when applicable
   * @param reason the reason it was rejected
   * @param missingCapabilities the required capabilities absent from the installed adapter, or from
   *     the bundled adapter when it is not installed
   * @param estimatedComplexity the calibrated work estimate, present for installed, compatible
   *     adapters
   * @param calibrationCpu the CPU used to calibrate the estimate, when known
   * @param solverId the alternative adapter's stable identifier
   */
  public record Alternative(
      Optional<AlgorithmPolicy> algorithm,
      RejectionReason reason,
      Set<Capability> missingCapabilities,
      OptionalDouble estimatedComplexity,
      Optional<String> calibrationCpu,
      String solverId) {
    /** Copies the missing capabilities and validates the optional values. */
    public Alternative {
      Objects.requireNonNull(algorithm);
      missingCapabilities = Set.copyOf(missingCapabilities);
      Objects.requireNonNull(estimatedComplexity);
      Objects.requireNonNull(calibrationCpu);
      Objects.requireNonNull(solverId);
      boolean canRun =
          reason != RejectionReason.NOT_INSTALLED
              && reason != RejectionReason.TIME_LIMIT_UNSUPPORTED
              && reason != RejectionReason.OBJECTIVE_UNSUPPORTED
              && missingCapabilities.isEmpty();
      if (canRun != estimatedComplexity.isPresent()) {
        throw new IllegalArgumentException("Only installed, compatible adapters have an estimate");
      }
    }

    /**
     * Creates an alternative using the policy's ID.
     *
     * @param algorithm the rejected algorithm
     * @param reason the reason it was rejected
     * @param missingCapabilities the required features unavailable in the adapter
     * @param estimatedComplexity the calibrated estimate when the adapter can run
     * @param calibrationCpu the CPU used for calibration, when known
     */
    @SuppressWarnings("OptionalUsedAsFieldOrParameterType") // Matches the record component types.
    public Alternative(
        AlgorithmPolicy algorithm,
        RejectionReason reason,
        Set<Capability> missingCapabilities,
        OptionalDouble estimatedComplexity,
        Optional<String> calibrationCpu) {
      this(
          Optional.of(algorithm),
          reason,
          missingCapabilities,
          estimatedComplexity,
          calibrationCpu,
          algorithm.id());
    }

    /** {@return whether an adapter for this algorithm was found in the runtime classpath} */
    public boolean installed() {
      return reason != RejectionReason.NOT_INSTALLED;
    }

    /** {@return whether the adapter supports the problem and its requested time limit} */
    public boolean compatible() {
      return missingCapabilities.isEmpty()
          && reason != RejectionReason.TIME_LIMIT_UNSUPPORTED
          && reason != RejectionReason.OBJECTIVE_UNSUPPORTED;
    }

    /** {@return the estimated runtime in seconds, when the adapter was installed and compatible} */
    public OptionalDouble estimatedSeconds() {
      return estimatedComplexity.isPresent()
          ? OptionalDouble.of(estimatedComplexity.getAsDouble() / 1_000_000_000.0)
          : OptionalDouble.empty();
    }

    /** {@return the compact runtime estimate, when the adapter was installed and compatible} */
    public Optional<String> formattedEstimatedTime() {
      return formattedEstimatedTime(TimeFormat.SHORT);
    }

    /**
     * Formats the runtime estimate for an installed, compatible adapter.
     *
     * @param format the desired unit format
     * @return the formatted estimate, when available
     */
    public Optional<String> formattedEstimatedTime(TimeFormat format) {
      Objects.requireNonNull(format);
      return estimatedComplexity.isPresent()
          ? Optional.of(formatTime(estimatedComplexity.getAsDouble(), format))
          : Optional.empty();
    }

    private String describe(TimeFormat format) {
      var summary = displayAlgorithm(algorithm, solverId) + " — " + reason.description();
      if (estimatedComplexity.isEmpty()) {
        return missingCapabilities.isEmpty()
            ? summary
            : summary + ", missingCapabilities=" + missingCapabilities.stream().sorted().toList();
      }
      return String.format(
          Locale.ROOT,
          "%s, estimatedTime=%s, estimatedSeconds=%.4g, estimatedComplexity=%.4g, calibrationCpu=%s",
          summary,
          formattedEstimatedTime(format).orElseThrow(),
          estimatedSeconds().orElseThrow(),
          estimatedComplexity.orElseThrow(),
          calibrationCpu.orElse("unknown"));
    }
  }

  @SuppressWarnings("OptionalUsedAsFieldOrParameterType") // Matches the record component type.
  private static String displayAlgorithm(Optional<AlgorithmPolicy> algorithm, String solverId) {
    return algorithm
        .filter(policy -> policy.id().equals(solverId))
        .map(AlgorithmPolicy::name)
        .orElse(solverId);
  }

  private enum EstimateUnit {
    NANOSECONDS("ns", "nanosecond", 1.0),
    MICROSECONDS("µs", "microsecond", 1_000.0),
    MILLISECONDS("ms", "millisecond", 1_000_000.0),
    SECONDS("s", "second", 1_000_000_000.0),
    MINUTES("min", "minute", 60 * SECONDS.nanos),
    HOURS("h", "hour", 60 * MINUTES.nanos),
    DAYS("d", "day", 24 * HOURS.nanos),
    MONTHS("mo", "month", 365.25 * DAYS.nanos / 12),
    YEARS("yr", "year", 12 * MONTHS.nanos);

    private final String symbol;
    private final String fullName;
    private final double nanos;

    EstimateUnit(String symbol, String fullName, double nanos) {
      this.symbol = symbol;
      this.fullName = fullName;
      this.nanos = nanos;
    }

    String label(TimeFormat format, double value) {
      if (format == TimeFormat.SHORT) return symbol;
      return value == 1 ? fullName : fullName + "s";
    }
  }
}
