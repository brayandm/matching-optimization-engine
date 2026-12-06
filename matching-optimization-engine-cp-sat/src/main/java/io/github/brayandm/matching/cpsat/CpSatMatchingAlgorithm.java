package io.github.brayandm.matching.cpsat;

import com.google.ortools.Loader;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;
import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Solves integer matching problems with OR-Tools CP-SAT. */
public final class CpSatMatchingAlgorithm implements MatchingAlgorithm {
  /** Creates a stateless adapter. */
  public CpSatMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.CP_SAT);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.CP_SAT.bundledCapabilities();
  }

  @Override
  public boolean supportsObjective(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    return !objective.minimizesCost() || CpSatCosts.scale(problem) != null;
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
    var costs = objective.minimizesCost() ? CpSatCosts.scale(problem) : null;
    if (objective.minimizesCost() && costs == null) {
      throw new UnsupportedSolverException("CP-SAT cannot represent the adjusted cost as integers");
    }

    Loader.loadNativeLibraries();
    var model = new CpModel();
    var left = createLoads(problem.left());
    var right = createLoads(problem.right());
    var uses = new LinkedHashMap<CID, IntVar>();
    var coverage = LinearExpr.newBuilder();
    var adjusted = LinearExpr.newBuilder();
    for (var entry : problem.assignmentCandidates().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var candidate = entry.getValue();
      int limit = problem.availableUses(candidate);
      if (limit == 0) continue;
      var use = model.newIntVar(0, limit, "");
      var id = entry.getKey();
      uses.put(id, use);
      coverage.addTerm(
          use, objective.coverageWeight(candidate.leftIds().size(), candidate.rightIds().size()));
      candidate.leftIds().forEach(node -> left.get(node).add(use));
      candidate.rightIds().forEach(node -> right.get(node).add(use));
      if (costs != null) adjusted.addTerm(use, costs.candidates().get(id));
    }
    if (constraintSetupTimedOut(model, problem.left(), left, deadline)
        || constraintSetupTimedOut(model, problem.right(), right, deadline)) {
      return new Solution<>(Status.NOT_SOLVED, Map.of());
    }

    var primary = coverage.build();
    model.maximize(primary);
    var solver = new CpSolver();
    // Stronger linear relaxations help prove the coverage bound on sparse matching graphs.
    solver.getParameters().setNumSearchWorkers(1).setLinearizationLevel(2);
    var first = solveModel(model, solver, uses, deadline);
    if (first.status() != Status.OPTIMAL || costs == null) return first;

    var incumbent = new Solution<>(Status.FEASIBLE, first.selectedCounts());
    if (deadline.isExpired()) return incumbent;
    model.addEquality(primary, solver.value(primary));
    long incumbentCost = solver.value(adjusted.build());
    incumbentCost += addPriorities(model, solver, adjusted, problem.left(), left, costs.left());
    incumbentCost += addPriorities(model, solver, adjusted, problem.right(), right, costs.right());
    var secondary = adjusted.build();
    // Preserve the first solution's cost bound even when the second solve is interrupted.
    model.addLessOrEqual(secondary, incumbentCost);
    uses.values().forEach(use -> model.addHint(use, solver.value(use)));
    model.minimize(secondary);
    var refined = solveModel(model, solver, uses, deadline);
    if (refined.status() == Status.INFEASIBLE) {
      throw new IllegalStateException("CP-SAT rejected its proven coverage optimum");
    }
    return refined.status() == Status.NOT_SOLVED ? incumbent : refined;
  }

  private static <ID> Map<ID, LinearExprBuilder> createLoads(Map<ID, Node> nodes) {
    var loads = new LinkedHashMap<ID, LinearExprBuilder>();
    nodes.keySet().forEach(id -> loads.put(id, LinearExpr.newBuilder()));
    return loads;
  }

  private static <ID> boolean constraintSetupTimedOut(
      CpModel model,
      Map<ID, Node> nodes,
      Map<ID, LinearExprBuilder> loads,
      SolveDeadline deadline) {
    for (var entry : nodes.entrySet()) {
      if (deadline.isExpired()) return true;
      var node = entry.getValue();
      var load = loads.get(entry.getKey()).build();
      model.addGreaterOrEqual(load, node.minParticipations());
      model.addLessOrEqual(load, node.capacity());
    }
    return false;
  }

  private static <ID> long addPriorities(
      CpModel model,
      CpSolver solver,
      LinearExprBuilder objective,
      Map<ID, Node> nodes,
      Map<ID, LinearExprBuilder> loads,
      Map<ID, Long> priorities) {
    long incumbentCost = 0;
    for (var entry : priorities.entrySet()) {
      var id = entry.getKey();
      var load = loads.get(id).build();
      var covered = model.newBoolVar("");
      model.addLessOrEqual(
          LinearExpr.newBuilder().add(load).addTerm(covered, -nodes.get(id).capacity()), 0);
      model.addGreaterOrEqual(LinearExpr.newBuilder().add(load).addTerm(covered, -1), 0);
      boolean wasCovered = solver.value(load) > 0;
      model.addHint(covered, wasCovered);
      long cost = entry.getValue();
      objective.addTerm(covered, cost);
      if (wasCovered) incumbentCost += cost;
    }
    return incumbentCost;
  }

  private static <CID> Solution<CID> solveModel(
      CpModel model, CpSolver solver, Map<CID, IntVar> uses, SolveDeadline deadline) {
    long remaining = deadline.remainingNanos();
    if (remaining == 0) return new Solution<>(Status.NOT_SOLVED, Map.of());
    if (remaining != Long.MAX_VALUE) {
      solver.getParameters().setMaxTimeInSeconds(remaining / 1_000_000_000.0);
    }
    CpSolverStatus outcome = solver.solve(model);
    var status =
        switch (outcome) {
          case OPTIMAL -> Status.OPTIMAL;
          case FEASIBLE -> Status.FEASIBLE;
          case INFEASIBLE -> Status.INFEASIBLE;
          case UNKNOWN -> Status.NOT_SOLVED;
          default -> throw new IllegalStateException("CP-SAT " + outcome + ": " + model.validate());
        };
    var selected = new LinkedHashMap<CID, Integer>();
    if (status == Status.OPTIMAL || status == Status.FEASIBLE) {
      uses.forEach(
          (id, use) -> {
            int count = Math.toIntExact(solver.value(use));
            if (count > 0) selected.put(id, count);
          });
    }
    return new Solution<>(status, selected);
  }
}
