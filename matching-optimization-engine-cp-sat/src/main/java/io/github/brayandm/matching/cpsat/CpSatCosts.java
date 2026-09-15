package io.github.brayandm.matching.cpsat;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

record CpSatCosts<LID, RID, CID>(
    Map<LID, Long> left, Map<RID, Long> right, Map<CID, Long> candidates) {
  // Leave headroom for CP-SAT's domain and expression overflow checks.
  private static final BigInteger MAX_ACTIVITY = BigInteger.valueOf(Long.MAX_VALUE / 4);

  static <LID, RID, CID> CpSatCosts<LID, RID, CID> scale(Problem<LID, RID, CID> problem) {
    var left = priorities(problem.left());
    var right = priorities(problem.right());
    var candidates = new HashMap<CID, Term>();
    problem
        .assignmentCandidates()
        .forEach(
            (id, candidate) -> {
              int limit = problem.availableUses(candidate);
              if (limit > 0) candidates.put(id, new Term(decimal(candidate.cost()), limit));
            });

    var terms =
        Stream.of(left.values(), right.values(), candidates.values())
            .flatMap(java.util.Collection::stream)
            .toList();
    int scale = terms.stream().mapToInt(term -> term.coefficient().scale()).max().orElse(0);
    // Strip the common factor after placing all coefficients on the same decimal scale.
    var divisor = BigInteger.ZERO;
    var activity = BigInteger.ZERO;
    for (var term : terms) {
      var coefficient = term.integerAtScale(scale).abs();
      divisor = divisor.gcd(coefficient);
      activity = activity.add(coefficient.multiply(BigInteger.valueOf(term.limit())));
    }
    if (divisor.signum() == 0) divisor = BigInteger.ONE;
    if (activity.compareTo(MAX_ACTIVITY.multiply(divisor)) > 0) return null;
    return new CpSatCosts<>(
        integers(left, scale, divisor),
        integers(right, scale, divisor),
        integers(candidates, scale, divisor));
  }

  private static <ID> Map<ID, Term> priorities(Map<ID, Node> nodes) {
    var terms = new HashMap<ID, Term>();
    nodes.forEach(
        (id, node) -> {
          // A mandatory node's bonus is constant across feasible solutions.
          if (node.capacity() > 0 && node.minParticipations() == 0 && node.priority() != 0) {
            terms.put(id, new Term(decimal(-node.priority()), 1));
          }
        });
    return terms;
  }

  private static BigDecimal decimal(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros();
  }

  private static <ID> Map<ID, Long> integers(Map<ID, Term> terms, int scale, BigInteger divisor) {
    var coefficients = new HashMap<ID, Long>();
    terms.forEach(
        (id, term) ->
            coefficients.put(id, term.integerAtScale(scale).divide(divisor).longValueExact()));
    return coefficients;
  }

  private record Term(BigDecimal coefficient, int limit) {
    BigInteger integerAtScale(int scale) {
      return coefficient.scaleByPowerOfTen(scale).toBigIntegerExact();
    }
  }
}
