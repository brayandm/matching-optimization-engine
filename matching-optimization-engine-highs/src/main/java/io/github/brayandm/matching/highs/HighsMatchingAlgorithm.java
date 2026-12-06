package io.github.brayandm.matching.highs;

import com.google.ortools.Loader;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPModelRequest;
import com.google.ortools.linearsolver.MPSolutionResponse;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MipCostScale;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** OR-Tools adapter for solving matching as a mixed-integer program with HiGHS. */
public final class HighsMatchingAlgorithm implements MatchingAlgorithm {
  /** Creates a stateless adapter. */
  public HighsMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.HIGHS);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.HIGHS.bundledCapabilities();
  }

  @Override
  public boolean supportsObjective(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    return !objective.minimizesCost() || MipCostScale.of(problem).isPresent();
  }

  @Override
  public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    double variables =
        (double) problem.left().size()
            + problem.right().size()
            + problem.assignmentCandidates().size();
    // Conservative planning heuristic until this adapter has its own calibration.
    return 1_000_000 + Math.pow(variables, 4);
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
    return solve(problem, objective, SolveDeadline.unlimited());
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective, SolveDeadline deadline) {
    if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
    Objects.requireNonNull(problem);
    Objects.requireNonNull(objective);
    var costScale =
        objective.minimizesCost()
            ? MipCostScale.of(problem)
                .orElseThrow(
                    () ->
                        new UnsupportedSolverException(
                            "Cost coefficients exceed the supported MIP precision"))
            : null;
    Loader.loadNativeLibraries();
    var solver = MPSolver.createSolver("HIGHS_MIXED_INTEGER_PROGRAMMING");
    if (solver == null)
      throw new UnsupportedSolverException("OR-Tools HiGHS backend is unavailable");
    try {
      var left = addNodes(solver, problem.left(), deadline);
      if (left == null) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var right = addNodes(solver, problem.right(), deadline);
      if (right == null) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var uses = new LinkedHashMap<CID, MPVariable>();
      var primary = new LinkedHashMap<MPVariable, Integer>();
      for (var entry : problem.assignmentCandidates().entrySet()) {
        if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
        var assignmentCandidate = entry.getValue();
        // The same variable is attached to every participant, so a group is atomic.
        int limit = problem.availableUses(assignmentCandidate);
        if (limit == 0) continue;
        var use = solver.makeIntVar(0, limit, "use_" + uses.size());
        uses.put(entry.getKey(), use);
        primary.put(
            use,
            objective.coverageWeight(
                assignmentCandidate.leftIds().size(), assignmentCandidate.rightIds().size()));
        assignmentCandidate.leftIds().forEach(id -> left.get(id).add(use));
        assignmentCandidate.rightIds().forEach(id -> right.get(id).add(use));
      }

      if (uses.isEmpty()) {
        return new Solution<>(
            hasRequiredNodes(problem) ? Status.INFEASIBLE : Status.OPTIMAL, Map.of());
      }
      var score = solver.objective();
      primary.forEach(score::setCoefficient);
      score.setMaximization();
      var first = readSolution(solveWithinDeadline(solver, deadline), uses);
      if (first.status() == Status.NOT_SOLVED && !hasRequiredNodes(problem)) {
        return new Solution<>(Status.FEASIBLE, Map.of());
      }
      if (first.status() != Status.OPTIMAL || !objective.minimizesCost()) {
        return first;
      }

      var incumbent = new Solution<>(Status.FEASIBLE, first.selectedCounts());
      if (deadline.isExpired()) return incumbent;
      long bestCoverage = 0;
      for (var entry : first.selectedCounts().entrySet()) {
        bestCoverage += (long) entry.getValue() * primary.get(uses.get(entry.getKey()));
      }
      var fixed = solver.makeConstraint(bestCoverage, bestCoverage);
      primary.forEach(fixed::setCoefficient);
      var scale = Objects.requireNonNull(costScale);
      score.clear();
      uses.forEach(
          (id, use) ->
              score.setCoefficient(
                  use, scale.coefficient(problem.assignmentCandidates().get(id).cost())));
      problem
          .left()
          .forEach(
              (id, node) ->
                  score.setCoefficient(
                      left.get(id).covered(), -scale.coefficient(node.priority())));
      problem
          .right()
          .forEach(
              (id, node) ->
                  score.setCoefficient(
                      right.get(id).covered(), -scale.coefficient(node.priority())));
      score.setMinimization();
      var refined = readSolution(solveWithinDeadline(solver, deadline), uses);
      if (refined.status() == Status.INFEASIBLE) {
        throw new IllegalStateException("HiGHS rejected its proven coverage optimum");
      }
      if (refined.status() == Status.NOT_SOLVED) return incumbent;
      if (refined.status() == Status.FEASIBLE
          && adjustedCost(problem, incumbent.selectedCounts())
                  .compareTo(adjustedCost(problem, refined.selectedCounts()))
              < 0) {
        return incumbent;
      }
      return refined;
    } finally {
      solver.delete();
    }
  }

  private static MPSolutionResponse solveWithinDeadline(MPSolver solver, SolveDeadline deadline) {
    var request =
        MPModelRequest.newBuilder()
            .setModel(solver.exportModelToProto())
            .setSolverType(MPModelRequest.SolverType.HIGHS_MIXED_INTEGER_PROGRAMMING)
            .setSolverSpecificParameters(
                "output_flag=false,log_to_console=false,mip_rel_gap=0,mip_abs_gap=0,threads=1");
    long nanos = deadline.remainingNanos();
    if (nanos == 0) return MPSolutionResponse.getDefaultInstance();
    if (nanos != Long.MAX_VALUE) {
      request.setSolverTimeLimitSeconds(nanos / 1_000_000_000.0);
    }
    var result = MPSolver.solveWithProto(request.build());
    if (!result.hasStatus() && nanos == Long.MAX_VALUE) {
      throw new IllegalStateException("HiGHS did not complete: " + result.getStatusStr());
    }
    return result;
  }

  private static boolean hasRequiredNodes(Problem<?, ?, ?> problem) {
    return problem.left().values().stream().anyMatch(node -> node.minParticipations() > 0)
        || problem.right().values().stream().anyMatch(node -> node.minParticipations() > 0);
  }

  private static <LID, RID, CID> BigDecimal adjustedCost(
      Problem<LID, RID, CID> problem, Map<CID, Integer> selected) {
    var left = new HashSet<LID>();
    var right = new HashSet<RID>();
    var cost = BigDecimal.ZERO;
    for (var entry : selected.entrySet()) {
      var candidate = problem.assignmentCandidates().get(entry.getKey());
      left.addAll(candidate.leftIds());
      right.addAll(candidate.rightIds());
      cost =
          cost.add(
              BigDecimal.valueOf(candidate.cost()).multiply(BigDecimal.valueOf(entry.getValue())));
    }
    for (LID id : left) cost = cost.subtract(BigDecimal.valueOf(problem.left().get(id).priority()));
    for (RID id : right)
      cost = cost.subtract(BigDecimal.valueOf(problem.right().get(id).priority()));
    return cost;
  }

  private static <ID> Map<ID, Coverage> addNodes(
      MPSolver solver, Map<ID, Node> nodes, SolveDeadline deadline) {
    var coverage = new HashMap<ID, Coverage>();
    for (var entry : nodes.entrySet()) {
      if (deadline.isExpired()) return null;
      var node = entry.getValue();
      int minimum = node.minParticipations();
      var covered = solver.makeIntVar(minimum > 0 ? 1 : 0, 1, "");
      // max(1, minimum) * covered <= total uses <= capacity * covered
      var upper = solver.makeConstraint(Double.NEGATIVE_INFINITY, 0);
      var lower = solver.makeConstraint(0, Double.POSITIVE_INFINITY);
      upper.setCoefficient(covered, -node.capacity());
      lower.setCoefficient(covered, -Math.max(1, minimum));
      coverage.put(entry.getKey(), new Coverage(covered, upper, lower));
    }
    return coverage;
  }

  private static <CID> Solution<CID> readSolution(
      MPSolutionResponse outcome, Map<CID, MPVariable> uses) {
    if (!outcome.hasStatus()) return new Solution<>(Status.NOT_SOLVED, Map.of());
    var status =
        switch (outcome.getStatus()) {
          case MPSOLVER_OPTIMAL -> Status.OPTIMAL;
          case MPSOLVER_FEASIBLE ->
              outcome.getVariableValueCount() > 0 ? Status.FEASIBLE : Status.NOT_SOLVED;
          case MPSOLVER_INFEASIBLE -> Status.INFEASIBLE;
          case MPSOLVER_NOT_SOLVED, MPSOLVER_UNKNOWN_STATUS -> Status.NOT_SOLVED;
          default ->
              throw new IllegalStateException(
                  "HiGHS " + outcome.getStatus() + ": " + outcome.getStatusStr());
        };
    var selected = new LinkedHashMap<CID, Integer>();
    if (status == Status.OPTIMAL || status == Status.FEASIBLE) {
      uses.forEach(
          (id, variable) -> {
            int count = Math.toIntExact(Math.round(outcome.getVariableValue(variable.index())));
            if (count > 0) selected.put(id, count);
          });
    }
    return new Solution<>(status, selected);
  }

  private record Coverage(MPVariable covered, MPConstraint upper, MPConstraint lower) {
    void add(MPVariable use) {
      upper.setCoefficient(use, 1);
      lower.setCoefficient(use, 1);
    }
  }
}
