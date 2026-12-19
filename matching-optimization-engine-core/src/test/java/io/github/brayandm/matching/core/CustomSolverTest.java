package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Solution;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class CustomSolverTest {
  @Test
  void convertedCandidatesRemainImmutableAndRespectAllParticipantCapacities() {
    var left = Map.of(1, new Node(4, 0, 0), 2, new Node(2, 0, 0));
    var right = Map.of(3, new Node(3, 0, 0));
    var candidate = new AssignmentCandidate<>(Set.of(1, 2), Set.of(3), 5, 0);
    var source = new HashMap<>(Map.of("group", candidate));
    var problem = Problem.fromCandidates(left, right, source, Function.identity());

    source.clear();
    assertEquals(Map.of("group", candidate), problem.assignmentCandidates());
    var entry = problem.assignmentCandidates().entrySet().iterator().next();
    assertThrows(UnsupportedOperationException.class, () -> entry.setValue(candidate));
    assertEquals(2, problem.availableUses(candidate));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Problem.fromCandidates(
                Map.of(1, new Node(4, 0, 0)),
                right,
                Map.of("group", candidate),
                Function.identity()));
  }

  @Test
  void rejectsContradictoryAdapterOutcomesBeforeTheyReachTheEngine() {
    for (var status : Set.of(Status.INFEASIBLE, Status.NOT_SOLVED)) {
      assertThrows(IllegalArgumentException.class, () -> new Solution<>(status, Map.of("pair", 1)));
    }
    for (int count : new int[] {0, -1}) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new Solution<>(Status.FEASIBLE, Map.of("pair", count)));
    }
    assertTrue(new Solution<>(Status.OPTIMAL, Map.of()).selectedCounts().isEmpty());
    assertTrue(new Solution<>(Status.FEASIBLE, Map.of()).selectedCounts().isEmpty());
  }

  @Test
  void plansAndRunsTheSuppliedInstanceWithoutInstallingAnAdapter() {
    var engine = engine();
    var solver = new SinglePairSolver("example.direct", 10, false);
    var options = new SolveOptions().setSolver(solver);
    try (var session = engine.createMatchingSession()) {
      var plan = session.plan(options);
      assertTrue(plan.algorithm().isEmpty());
      assertEquals(solver.solverId(), plan.solverId());
      assertTrue(plan.toString().startsWith("MatchingPlan[solverId=example.direct,"));
      assertTrue(plan.alternatives().isEmpty());
      assertEquals(0, solver.invocations);

      var solved = session.solve(options);
      try (var result = solved.result().orElseThrow()) {
        assertEquals(Map.of("pair", 1), result.selectedAssignmentCounts());
      }
      assertEquals(1, solver.invocations);
    }
  }

  @Test
  void registersCustomSolversForAutomaticSelectionOrSelectionById() {
    var engine = engine();
    engine.registerSolver(new SinglePairSolver("example.first", 10, false));
    engine.registerSolver(new SinglePairSolver("example.second", 20, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> engine.registerSolver(new SinglePairSolver("example.first", 5, false)));

    try (var session = engine.createMatchingSession()) {
      var automatic = session.plan(new SolveOptions());
      assertEquals("example.first", automatic.solverId());
      assertEquals("example.second", automatic.alternatives().getFirst().solverId());
      assertTrue(automatic.alternatives().getFirst().algorithm().isEmpty());

      var options = new SolveOptions().setSolverId("example.second");
      assertEquals("example.second", session.plan(options).solverId());
      assertTrue(session.plan(options).alternatives().isEmpty());
      assertThrows(
          UnsupportedSolverException.class,
          () -> session.plan(options.setTimeLimit(Duration.ofSeconds(1))));
    }
  }

  @Test
  void rejectsCostsAndPrioritiesBeyondTheExactlyRepresentableIntegerRange() {
    long limit = 1L << 53;
    var options =
        new SolveOptions()
            .setSolver(new SinglePairSolver("example.precision", 10, false))
            .setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    for (long cost : new long[] {-limit, limit}) {
      var engine = engine();
      engine.addPairNode("boundary", 1, 1, cost);
      try (var session = engine.createMatchingSession()) {
        assertEquals("example.precision", session.plan(options).solverId());
      }
    }
    for (long cost : new long[] {-limit - 1, limit + 1}) {
      var engine = engine();
      engine.addPairNode("rounded", 1, 1, cost);
      try (var session = engine.createMatchingSession()) {
        assertThrows(IllegalArgumentException.class, () -> session.plan(options));
        assertThrows(IllegalArgumentException.class, () -> session.solve(options));
      }
    }
    var engine = engine();
    engine.addLeftNode(2, "excess priority", new NodeOptions().setPriority(limit + 1));
    try (var session = engine.createMatchingSession()) {
      assertThrows(IllegalArgumentException.class, () -> session.solve(options));
    }
  }

  @Test
  void onlyRequiresPrioritySupportForOptionalNodes() {
    var required = Map.of(1, new Node(1, 5, 1));
    var optional = Map.of(1, new Node(1, 5, 0));
    var candidates = Map.of("pair", new AssignmentCandidate<>(Set.of(1), Set.of(1), 1, 0));
    var objective = ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST;

    assertEquals(
        Set.of(Capability.NODE_MIN_PARTICIPATIONS),
        new Problem<>(required, required, candidates).requiredCapabilities(objective));
    assertEquals(
        Set.of(Capability.NODE_MIN_PARTICIPATIONS, Capability.NODE_PRIORITIES),
        new Problem<>(required, optional, candidates).requiredCapabilities(objective));
  }

  @Test
  void plansAndSolvesCoverageWithCostsAndPrioritiesBeyondTheSolverRange() {
    var options = new SolveOptions().setSolver(new SinglePairSolver("example.coverage", 10, false));
    for (var objective : ObjectivePolicy.values()) {
      if (objective.minimizesCost()) continue;
      var engine = engine();
      engine.addLeftNode(2, "excess priority", new NodeOptions().setPriority(Long.MAX_VALUE));
      engine.updateAssignmentCandidateCost("pair", Long.MIN_VALUE);
      options.setObjective(objective);
      try (var session = engine.createMatchingSession()) {
        assertEquals("example.coverage", session.plan(options).solverId());
        var solved = session.solve(options);
        assertEquals(Status.OPTIMAL, solved.status());
        try (var result = solved.result().orElseThrow()) {
          assertEquals(Map.of("pair", 1), result.selectedAssignmentCounts());
        }
      }
    }
  }

  @Test
  void rejectsAnInvalidSolverSelectionWithoutFinishingTheSession() {
    var engine = engine();
    engine.addLeftNode(2, "must match", new NodeOptions().setMinParticipations(1));
    engine.addRightNode(2, "second right", new NodeOptions());
    engine.addPairNode("mandatory", 2, 2);
    try (var session = engine.createMatchingSession()) {
      var invalid = new SinglePairSolver("example.invalid", 10, true);
      var options = new SolveOptions().setSolver(invalid);
      assertThrows(IllegalStateException.class, () -> session.solve(options));
      // Manual result creation retains its existing contract after a failed solver invocation.
      try (var result = session.createResult(Map.of("pair", 1, "mandatory", 1))) {
        assertEquals(Map.of("pair", 1, "mandatory", 1), result.selectedAssignmentCounts());
      }
    }
  }

  private static MatchingEngine<Integer, String, Integer, String, String> engine() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1, "right", new NodeOptions());
    engine.addPairNode("pair", 1, 1);
    return engine;
  }

  private static final class SinglePairSolver implements MatchingAlgorithm {
    private final String id;
    private final double estimate;
    private final boolean returnEmpty;
    private int invocations;

    SinglePairSolver(String id, double estimate, boolean returnEmpty) {
      this.id = id;
      this.estimate = estimate;
      this.returnEmpty = returnEmpty;
    }

    @Override
    public String solverId() {
      return id;
    }

    @Override
    public Set<Capability> capabilities() {
      return Set.of(
          Capability.NODE_MIN_PARTICIPATIONS,
          Capability.ASSIGNMENT_CANDIDATE_COSTS,
          Capability.NODE_PRIORITIES);
    }

    @Override
    public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
      return estimate;
    }

    @Override
    public <LID, RID, CID> Solution<CID> solve(
        Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
      invocations++;
      return new Solution<>(
          Status.OPTIMAL,
          returnEmpty
              ? Map.of()
              : Map.of(problem.assignmentCandidates().keySet().iterator().next(), 1));
    }
  }
}
