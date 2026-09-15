package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.MatchingPlan.Alternative;
import io.github.brayandm.matching.core.MatchingPlan.RejectionReason;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class SolverPlanner {
  private static final Set<AlgorithmPolicy> BUNDLED_POLICIES =
      Collections.unmodifiableSet(
          EnumSet.complementOf(EnumSet.of(AlgorithmPolicy.AUTO, AlgorithmPolicy.CUSTOM)));

  private final Map<String, MatchingAlgorithm> registered = new ConcurrentHashMap<>();

  void register(MatchingAlgorithm solver) {
    add(registered, solverId(solver), solver);
  }

  Selection select(Problem<?, ?, ?> problem, SolveOptions options) {
    var objective = options.getObjective();
    var required = problem.requiredCapabilities(objective);
    boolean timed = options.getTimeLimit().isPresent();
    if (options.getSolver().isPresent()) {
      var solver = options.getSolver().orElseThrow();
      var candidate = assess(solverId(solver), solver, problem, required, objective, timed);
      return select(required, objective, List.of(candidate), Set.of(), candidate.id());
    }

    var requested = options.getAlgorithm();
    var requestedId = options.getSolverId();
    boolean automatic = requested == AlgorithmPolicy.AUTO && requestedId.isEmpty();
    var allowed = options.getAllowedAlgorithms();
    var selectedPolicies = automatic ? allowed : Set.of(requested);
    var installed = new LinkedHashMap<>(registered);
    for (var solver : ServiceLoader.load(MatchingAlgorithm.class)) {
      add(installed, solverId(solver), solver);
    }
    var candidates =
        installed.entrySet().stream()
            .filter(
                entry ->
                    requestedId.isPresent()
                        ? requestedId.orElseThrow().equals(entry.getKey())
                        : selectedPolicies.isEmpty()
                            || selectedPolicies.contains(entry.getValue().algorithm()))
            .map(
                entry ->
                    assess(entry.getKey(), entry.getValue(), problem, required, objective, timed))
            .sorted(
                Comparator.comparingDouble(Candidate::estimate)
                    .thenComparing(candidate -> candidate.solver().algorithm())
                    .thenComparing(Candidate::id))
            .toList();
    var policiesInScope = allowed.isEmpty() ? BUNDLED_POLICIES : allowed;
    var reportedPolicies = automatic ? policiesInScope : Set.<AlgorithmPolicy>of();
    var description = allowed.isEmpty() ? requestedId.orElse(requested.name()) : allowed.toString();
    return select(required, objective, candidates, reportedPolicies, description);
  }

  private static Selection select(
      Set<Capability> required,
      ObjectivePolicy objective,
      List<Candidate> candidates,
      Set<AlgorithmPolicy> reportedPolicies,
      String requested) {
    if (candidates.isEmpty()) {
      throw new UnsupportedSolverException("No solver installed for " + requested);
    }
    var winner = candidates.getFirst();
    if (winner.rejection() != null) {
      if (reportedPolicies.isEmpty()) {
        String reason =
            winner.missing().isEmpty()
                ? "was rejected because the " + winner.rejection().description()
                : "does not support " + winner.missing();
        throw new UnsupportedSolverException(requested + " " + reason);
      }
      throw new UnsupportedSolverException(
          "No installed solver can run for "
              + required
              + " among "
              + requested
              + " ("
              + winner.rejection().description()
              + ")");
    }
    return new Selection(required, objective, candidates, reportedPolicies);
  }

  private static Candidate assess(
      String id,
      MatchingAlgorithm solver,
      Problem<?, ?, ?> problem,
      Set<Capability> required,
      ObjectivePolicy objective,
      boolean timed) {
    var missing = missingCapabilities(required, solver.capabilities());
    if (!missing.isEmpty()) {
      return new Candidate(
          id, solver, missing, RejectionReason.MISSING_CAPABILITIES, Double.POSITIVE_INFINITY);
    }
    if (timed && !solver.supportsTimeLimit()) {
      return new Candidate(
          id, solver, missing, RejectionReason.TIME_LIMIT_UNSUPPORTED, Double.POSITIVE_INFINITY);
    }
    if (!solver.supportsObjective(problem, objective)) {
      return new Candidate(
          id, solver, missing, RejectionReason.OBJECTIVE_UNSUPPORTED, Double.POSITIVE_INFINITY);
    }
    double estimate = solver.estimateComplexity(problem, objective);
    if (!Double.isFinite(estimate) || estimate < 0) {
      throw new IllegalStateException("Invalid complexity estimate from " + id);
    }
    return new Candidate(id, solver, missing, null, estimate);
  }

  private static String solverId(MatchingAlgorithm solver) {
    Objects.requireNonNull(solver, "solver");
    var id = Objects.requireNonNull(solver.solverId(), "solverId");
    var algorithm = Objects.requireNonNull(solver.algorithm(), "algorithm");
    if (id.isBlank() || algorithm == AlgorithmPolicy.AUTO) {
      throw new IllegalArgumentException(
          "A solver must have a nonblank ID and a concrete algorithm");
    }
    return id;
  }

  private static void add(
      Map<String, MatchingAlgorithm> adapters, String id, MatchingAlgorithm solver) {
    if (adapters.putIfAbsent(id, solver) != null) {
      throw new IllegalArgumentException("Duplicate solver ID: " + id);
    }
  }

  private static Set<Capability> missingCapabilities(
      Set<Capability> required, Set<Capability> supported) {
    var missing = EnumSet.noneOf(Capability.class);
    missing.addAll(required);
    missing.removeAll(supported);
    return missing;
  }

  private record Candidate(
      String id,
      MatchingAlgorithm solver,
      Set<Capability> missing,
      RejectionReason rejection,
      double estimate) {
    Alternative rejectedAgainst(double winnerEstimate) {
      if (rejection != null) {
        return new Alternative(
            solver.algorithm(), rejection, missing, OptionalDouble.empty(), Optional.empty(), id);
      }
      var reason =
          Double.compare(estimate, winnerEstimate) == 0
              ? RejectionReason.TIE_BREAK
              : RejectionReason.SLOWER_ESTIMATE;
      return new Alternative(
          solver.algorithm(),
          reason,
          Set.of(),
          OptionalDouble.of(estimate),
          solver.calibrationCpu(),
          id);
    }
  }

  record Selection(
      Set<Capability> required,
      ObjectivePolicy objective,
      List<Candidate> candidates,
      Set<AlgorithmPolicy> reportedPolicies) {
    MatchingAlgorithm adapter() {
      return candidates.getFirst().solver();
    }

    MatchingPlan plan() {
      var winner = candidates.getFirst();
      var alternatives = new ArrayList<Alternative>();
      candidates.stream()
          .skip(1)
          .map(candidate -> candidate.rejectedAgainst(winner.estimate()))
          .forEach(alternatives::add);
      if (!reportedPolicies.isEmpty()) {
        var installed = EnumSet.noneOf(AlgorithmPolicy.class);
        candidates.forEach(candidate -> installed.add(candidate.solver().algorithm()));
        for (var policy : reportedPolicies) {
          if (installed.contains(policy)) continue;
          alternatives.add(
              new Alternative(
                  policy,
                  RejectionReason.NOT_INSTALLED,
                  missingCapabilities(required, policy.bundledCapabilities()),
                  OptionalDouble.empty(),
                  Optional.empty()));
        }
        alternatives.sort(Comparator.comparingInt(Selection::availabilityOrder));
      }
      return new MatchingPlan(
          adapter().algorithm(),
          objective,
          required,
          winner.estimate(),
          adapter().calibrationCpu(),
          alternatives,
          winner.id());
    }

    private static int availabilityOrder(Alternative alternative) {
      if (!alternative.compatible()) return 2;
      return alternative.estimatedComplexity().isPresent() ? 0 : 1;
    }
  }
}
