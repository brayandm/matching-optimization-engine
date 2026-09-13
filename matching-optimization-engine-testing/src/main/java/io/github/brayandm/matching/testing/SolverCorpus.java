package io.github.brayandm.matching.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;

public final class SolverCorpus {
  static final int CASES_PER_ADAPTER = 300;
  static final int SMALL_CASES = 60;
  static final Gson JSON = new Gson();

  private SolverCorpus() {}

  public static Stream<Named<CorpusCase>> load(Class<?> testClass, String fileName)
      throws IOException {
    var resource = "/solver-corpus/" + fileName;
    try (var reader =
        new InputStreamReader(
            Objects.requireNonNull(testClass.getResourceAsStream(resource), resource),
            StandardCharsets.UTF_8)) {
      var fixtures = JSON.fromJson(reader, CorpusCase[].class);
      assertEquals(CASES_PER_ADAPTER, fixtures.length, resource);
      assertEquals(
          CASES_PER_ADAPTER - SMALL_CASES,
          Arrays.stream(fixtures).filter(SolverCorpus::isLarge).count(),
          resource);
      for (int index = 0; index < fixtures.length; index++) {
        assertEquals(index, fixtures[index].id(), resource);
      }
      return Arrays.stream(fixtures)
          .map(fixture -> Named.of(Integer.toString(fixture.id()), fixture));
    }
  }

  public static void verify(MatchingAlgorithm solver, CorpusCase fixture) {
    var problem = fixture.problem();
    var objective = fixture.objective();
    var reference = fixture.reference();
    assertEquals(Status.OPTIMAL, reference.status(), "Frozen SCIP status");
    assertEquals(
        reference.score(),
        evaluate(problem, objective, reference.selectedCounts()),
        "Frozen SCIP selection");
    assertTrue(
        solver.capabilities().containsAll(problem.requiredCapabilities(objective)),
        "The fixture must exercise the requested adapter");
    var actual = solver.solve(problem, objective);
    assertEquals(Status.OPTIMAL, actual.status(), "Adapter status");
    assertEquals(
        reference.score(),
        evaluate(problem, objective, actual.selectedCounts()),
        "Adapter optimum");
  }

  public static void verifyInterruptedSolve(MatchingAlgorithm solver, boolean mandatoryNode) {
    var unit = new Node(1, 0, 0);
    var problem =
        new Problem<>(
            Map.of(0, unit, 1, unit, 2, new Node(1, 0, mandatoryNode ? 1 : 0)),
            Map.of(0, unit, 1, unit, 2, unit),
            Map.of(
                0, new AssignmentCandidate<>(Set.of(0), Set.of(0), 1, 0),
                1, new AssignmentCandidate<>(Set.of(1), Set.of(1), 1, 0),
                2, new AssignmentCandidate<>(Set.of(2), Set.of(2), 1, 0)));
    var objective = ObjectivePolicy.MAXIMIZE_COVERAGE;
    boolean foundPartial = false;
    for (int steps = 0; steps < 1_000; steps++) {
      var remaining = new AtomicInteger(steps);
      var result = solver.solve(problem, objective, () -> remaining.getAndDecrement() > 0 ? 1 : 0);
      switch (result.status()) {
        case NOT_SOLVED -> assertTrue(result.selectedCounts().isEmpty());
        case FEASIBLE -> {
          long coverage = evaluate(problem, objective, result.selectedCounts()).coverage();
          assertTrue(coverage > 0 && coverage <= 3);
          foundPartial |= coverage < 3;
        }
        case OPTIMAL -> {
          assertEquals(3, evaluate(problem, objective, result.selectedCounts()).coverage());
          assertTrue(foundPartial, "Exhausting the budget must preserve a partial matching");
          return;
        }
        case INFEASIBLE -> throw new AssertionError("This problem is feasible");
      }
    }
    throw new AssertionError("The deadline was never long enough for optimization to finish");
  }

  private static boolean isLarge(CorpusCase fixture) {
    var problem = fixture.problem();
    return problem.left().size() >= 25
        && problem.right().size() >= 25
        && problem.assignmentCandidates().values().stream()
                .filter(candidate -> problem.availableUses(candidate) > 0)
                .count()
            >= 100;
  }

  static Score evaluate(
      Problem<Integer, Integer, Integer> problem,
      ObjectivePolicy objective,
      Map<Integer, Integer> selection) {
    var leftLoads = new LinkedHashMap<Integer, Long>();
    var rightLoads = new LinkedHashMap<Integer, Long>();
    long uses = 0;
    double adjustedCost = 0;
    for (var entry : selection.entrySet()) {
      var candidate = problem.assignmentCandidates().get(entry.getKey());
      assertNotNull(candidate, "Unknown candidate " + entry.getKey());
      int count = entry.getValue();
      assertTrue(
          count > 0 && count <= candidate.maxUses(),
          "Invalid uses for candidate " + entry.getKey());
      candidate.leftIds().forEach(id -> leftLoads.merge(id, (long) count, Long::sum));
      candidate.rightIds().forEach(id -> rightLoads.merge(id, (long) count, Long::sum));
      uses += count;
      adjustedCost += candidate.cost() * count;
    }
    adjustedCost -= coveredPriority(problem.left(), leftLoads, "left");
    adjustedCost -= coveredPriority(problem.right(), rightLoads, "right");
    long coverage =
        switch (objective) {
          case MAXIMIZE_LEFT_COVERAGE, MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST ->
              leftLoads.values().stream().mapToLong(Long::longValue).sum();
          case MAXIMIZE_RIGHT_COVERAGE, MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST ->
              rightLoads.values().stream().mapToLong(Long::longValue).sum();
          default -> uses;
        };
    return new Score(coverage, objective.minimizesCost() ? adjustedCost : 0);
  }

  private static double coveredPriority(
      Map<Integer, Node> nodes, Map<Integer, Long> loads, String side) {
    double priority = 0;
    for (var entry : nodes.entrySet()) {
      var node = entry.getValue();
      long count = loads.getOrDefault(entry.getKey(), 0L);
      assertTrue(
          count >= node.minParticipations() && count <= node.capacity(),
          side + " node " + entry.getKey() + " has invalid load " + count);
      if (count > 0) priority += node.priority();
    }
    return priority;
  }

  public record CorpusCase(
      int id,
      ObjectivePolicy objective,
      Problem<Integer, Integer, Integer> problem,
      Reference reference) {}

  public record Reference(Status status, Score score, Map<Integer, Integer> selectedCounts) {}

  public record Score(long coverage, double adjustedCost) {}
}
