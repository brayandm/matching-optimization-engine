package io.github.brayandm.matching.milp;

import com.google.ortools.Loader;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** OR-Tools adapter for solving matching as a mixed-integer program with SCIP. */
public final class ScipMatchingAlgorithm implements MatchingAlgorithm {
  /** Creates a stateless adapter. */
  public ScipMatchingAlgorithm() {}

  @Override
  public AlgorithmPolicy algorithm() {
    return AlgorithmPolicy.MIP;
  }

  @Override
  public Set<Capability> capabilities() {
    return Set.of(Capability.values());
  }

  @Override
  public double estimateComplexity(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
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
    Objects.requireNonNull(problem);
    Objects.requireNonNull(objective);
    Loader.loadNativeLibraries();
    var solver = MPSolver.createSolver("SCIP");
    if (solver == null)
      throw new UnsupportedSolverException("OR-Tools SCIP backend is unavailable");
    try {
      var left = addNodes(solver, problem.left());
      var right = addNodes(solver, problem.right());
      var uses = new LinkedHashMap<CID, MPVariable>();
      var primary = new LinkedHashMap<MPVariable, Integer>();
      for (var entry : problem.assignmentCandidates().entrySet()) {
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
      var first = readSolution(solver.solve(), uses);
      if (first.status() != Status.OPTIMAL || !objective.minimizesCost()) {
        return first;
      }

      long bestCoverage = 0;
      for (var entry : first.selectedCounts().entrySet()) {
        bestCoverage += (long) entry.getValue() * primary.get(uses.get(entry.getKey()));
      }
      var fixed = solver.makeConstraint(bestCoverage, bestCoverage);
      primary.forEach(fixed::setCoefficient);
      score.clear();
      problem
          .assignmentCandidates()
          .forEach(
              (id, assignmentCandidate) ->
                  score.setCoefficient(uses.get(id), assignmentCandidate.cost()));
      problem
          .left()
          .forEach((id, node) -> score.setCoefficient(left.get(id).covered(), -node.priority()));
      problem
          .right()
          .forEach((id, node) -> score.setCoefficient(right.get(id).covered(), -node.priority()));
      score.setMinimization();
      var refined = readSolution(solver.solve(), uses);
      if (refined.status() == Status.INFEASIBLE) {
        throw new IllegalStateException("SCIP rejected its proven coverage optimum");
      }
      return refined.status() == Status.NOT_SOLVED
          ? new Solution<>(Status.FEASIBLE, first.selectedCounts())
          : refined;
    } finally {
      solver.delete();
    }
  }

  private static <ID> Map<ID, Coverage> addNodes(MPSolver solver, Map<ID, Node> nodes) {
    var coverage = new HashMap<ID, Coverage>();
    nodes.forEach(
        (id, node) -> {
          int minimum = node.minParticipations();
          var covered = solver.makeIntVar(minimum > 0 ? 1 : 0, 1, "");
          // max(1, minimum) * covered <= total uses <= capacity * covered
          var upper = solver.makeConstraint(Double.NEGATIVE_INFINITY, 0);
          var lower = solver.makeConstraint(0, Double.POSITIVE_INFINITY);
          upper.setCoefficient(covered, -node.capacity());
          lower.setCoefficient(covered, -Math.max(1, minimum));
          coverage.put(id, new Coverage(covered, upper, lower));
        });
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
