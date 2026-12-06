package io.github.brayandm.matching.milp;

import com.google.ortools.Loader;
import com.google.ortools.linearsolver.MPConstraint;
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

/** OR-Tools adapter for solving matching as a mixed-integer program with SCIP. */
public final class ScipMatchingAlgorithm implements MatchingAlgorithm {
  // See the benchmark module README for the calibration method and measurements.
  private static final double COMPLEXITY_MULTIPLIER = 0.000599;

  /** Creates a stateless adapter. */
  public ScipMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.SCIP);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.SCIP.bundledCapabilities();
  }

  @Override
  public Optional<String> calibrationCpu() {
    return Optional.of(BUILT_IN_CALIBRATION_CPU);
  }

  @Override
  public double complexityMultiplier() {
    return COMPLEXITY_MULTIPLIER;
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
    // Used as a planning heuristic for a general integer program with native startup overhead.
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
    var solver = MPSolver.createSolver("SCIP");
    if (solver == null)
      throw new UnsupportedSolverException("OR-Tools SCIP backend is unavailable");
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
        var use = solver.makeIntVar(0, assignmentCandidate.maxUses(), "use_" + uses.size());
        uses.put(entry.getKey(), use);
        primary.put(
            use,
            objective.coverageWeight(
                assignmentCandidate.leftIds().size(), assignmentCandidate.rightIds().size()));
        assignmentCandidate.leftIds().forEach(id -> left.get(id).add(use));
        assignmentCandidate.rightIds().forEach(id -> right.get(id).add(use));
      }

      var score = solver.objective();
      primary.forEach(score::setCoefficient);
      score.setMaximization();
      var first = readSolution(solveWithinDeadline(solver, deadline), uses);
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
      problem
          .assignmentCandidates()
          .forEach(
              (id, assignmentCandidate) ->
                  score.setCoefficient(
                      uses.get(id), scale.coefficient(assignmentCandidate.cost())));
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
        throw new IllegalStateException("SCIP rejected its proven coverage optimum");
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

  private static MPSolver.ResultStatus solveWithinDeadline(
      MPSolver solver, SolveDeadline deadline) {
    long nanos = deadline.remainingNanos();
    if (nanos == 0) return MPSolver.ResultStatus.NOT_SOLVED;
    if (nanos != Long.MAX_VALUE) {
      // The native API uses whole milliseconds, and zero would remove the limit.
      solver.setTimeLimit(1 + (nanos - 1) / 1_000_000);
    }
    return solver.solve();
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
      MPSolver.ResultStatus outcome, Map<CID, MPVariable> uses) {
    var status =
        switch (outcome) {
          case OPTIMAL -> Status.OPTIMAL;
          case FEASIBLE -> Status.FEASIBLE;
          case INFEASIBLE -> Status.INFEASIBLE;
          case NOT_SOLVED -> Status.NOT_SOLVED;
          default -> throw new IllegalStateException("Unexpected SCIP status: " + outcome);
        };
    var selected = new LinkedHashMap<CID, Integer>();
    if (status == Status.OPTIMAL || status == Status.FEASIBLE) {
      uses.forEach(
          (id, variable) -> {
            int count = Math.toIntExact(Math.round(variable.solutionValue()));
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
