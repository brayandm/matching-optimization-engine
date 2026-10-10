package io.github.brayandm.matching.core.interfaces;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Optional;

/** Normalizes the cost tie-break for floating-point mixed-integer solver adapters. */
public final class MipCostScale {
  // Leave headroom for floating-point tolerances relative to a one-unit objective difference.
  private static final long MAX_ACTIVITY = 10_000_000;
  private static final MipCostScale UNIT = new MipCostScale(0, BigInteger.ONE);

  private final int decimalScale;
  private final BigInteger divisor;

  private MipCostScale(int decimalScale, BigInteger divisor) {
    this.decimalScale = decimalScale;
    this.divisor = divisor;
  }

  /**
   * Finds an exact integer objective whose possible activity stays within a conservative bound.
   * Multiplying every coefficient by the same positive factor preserves the cost ordering.
   *
   * @param problem the solver input
   * @return the scale, or empty when the cost tie-break is too ill-conditioned
   */
  public static Optional<MipCostScale> of(Problem<?, ?, ?> problem) {
    double activity = 0;
    for (var candidate : problem.assignmentCandidates().values()) {
      double cost = candidate.cost();
      if (cost != Math.rint(cost)) return normalize(problem);
      activity += Math.abs(cost) * candidate.maxUses();
    }
    for (var nodes : java.util.List.of(problem.left(), problem.right())) {
      for (var node : nodes.values()) {
        double priority = node.priority();
        if (priority != Math.rint(priority)) return normalize(problem);
        activity += priority;
      }
    }
    return activity <= MAX_ACTIVITY ? Optional.of(UNIT) : normalize(problem);
  }

  private static Optional<MipCostScale> normalize(Problem<?, ?, ?> problem) {
    var terms = new ArrayList<Term>();
    for (var entry : problem.assignmentCandidates().values()) {
      terms.add(term(entry));
    }
    for (var nodes : java.util.List.of(problem.left(), problem.right())) {
      for (var node : nodes.values()) terms.add(term(node));
    }
    int scale = terms.stream().mapToInt(term -> term.value().scale()).max().orElse(0);
    var divisor = BigInteger.ZERO;
    var activity = BigInteger.ZERO;
    for (var term : terms) {
      var units = term.value().scaleByPowerOfTen(scale).toBigIntegerExact().abs();
      divisor = divisor.gcd(units);
      activity = activity.add(units.multiply(BigInteger.valueOf(term.uses())));
    }
    if (divisor.signum() == 0) return Optional.of(UNIT);
    return activity.compareTo(divisor.multiply(BigInteger.valueOf(MAX_ACTIVITY))) > 0
        ? Optional.empty()
        : Optional.of(new MipCostScale(scale, divisor));
  }

  private static Term term(AssignmentCandidate<?, ?> candidate) {
    return new Term(decimal(candidate.cost()), candidate.maxUses());
  }

  private static Term term(Node node) {
    return new Term(decimal(node.priority()), 1);
  }

  private static BigDecimal decimal(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros();
  }

  /**
   * Converts an input coefficient to the equivalent bounded integer coefficient.
   *
   * @param value a cost or priority from the problem this scale was created for
   * @return the objective coefficient
   */
  public double coefficient(double value) {
    if (this == UNIT || value == 0) return value;
    return decimal(value)
        .scaleByPowerOfTen(decimalScale)
        .toBigIntegerExact()
        .divide(divisor)
        .doubleValue();
  }

  private record Term(BigDecimal value, int uses) {}
}
