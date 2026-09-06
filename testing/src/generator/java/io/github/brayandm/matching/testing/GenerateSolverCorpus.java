package io.github.brayandm.matching.testing;

import static io.github.brayandm.matching.testing.SolverCorpus.CASES_PER_ADAPTER;
import static io.github.brayandm.matching.testing.SolverCorpus.JSON;
import static io.github.brayandm.matching.testing.SolverCorpus.SMALL_CASES;
import static io.github.brayandm.matching.testing.SolverCorpus.evaluate;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.stream.JsonWriter;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.AssignmentCandidate;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Node;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Problem;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.milp.ScipMatchingAlgorithm;
import io.github.brayandm.matching.testing.SolverCorpus.CorpusCase;
import io.github.brayandm.matching.testing.SolverCorpus.Reference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

public final class GenerateSolverCorpus {
  private static final ScipMatchingAlgorithm SCIP = new ScipMatchingAlgorithm();

  private GenerateSolverCorpus() {}

  public static void main(String[] args) throws IOException {
    var project = Path.of(args[0]);
    for (var adapter : Adapter.values()) {
      var directory =
          Files.createDirectories(
              project
                  .resolve("matching-optimization-engine-" + adapter.moduleName)
                  .resolve("src/test/resources/solver-corpus"));
      var cases = new ArrayList<CorpusCase>();
      for (int index = 0; index < CASES_PER_ADAPTER; index++) {
        var input = generate(adapter, index);
        var result = SCIP.solve(input.problem(), input.objective());
        assertEquals(Status.OPTIMAL, result.status(), adapter + " case " + index);
        var score = evaluate(input.problem(), input.objective(), result.selectedCounts());
        var reference =
            new Reference(result.status(), score, new TreeMap<>(result.selectedCounts()));
        cases.add(new CorpusCase(index, input.objective(), input.problem(), reference));
      }
      try (var writer =
          new JsonWriter(Files.newBufferedWriter(directory.resolve(adapter.fileName)))) {
        writer.setIndent("  ");
        writer.beginArray();
        for (var fixture : cases) {
          writeCase(writer, fixture);
        }
        writer.endArray();
      }
    }
  }

  private static void writeCase(JsonWriter writer, CorpusCase fixture) throws IOException {
    writer.beginObject();
    writer.name("id").value(fixture.id());
    writer.name("objective").value(fixture.objective().name());
    writer.name("problem").beginObject();
    writeEntries(writer, "left", fixture.problem().left());
    writeEntries(writer, "right", fixture.problem().right());
    writeEntries(writer, "assignmentCandidates", fixture.problem().assignmentCandidates());
    writer.endObject();
    writer.name("reference").jsonValue(JSON.toJson(fixture.reference()));
    writer.endObject();
  }

  private static void writeEntries(JsonWriter writer, String name, Map<Integer, ?> entries)
      throws IOException {
    writer.name(name).beginObject();
    for (var entry : new TreeMap<>(entries).entrySet()) {
      writer.name(entry.getKey().toString()).jsonValue(JSON.toJson(entry.getValue()));
    }
    writer.endObject();
  }

  private static Input generate(Adapter adapter, int index) {
    var random = new Random(7_831_159L + 1009L * index + adapter.seedOffset);
    boolean small = index < SMALL_CASES;
    int leftSize = small ? random.nextInt(1, 14) : random.nextInt(25, 33);
    int rightSize = small ? random.nextInt(1, 15) : random.nextInt(25, 35);
    if (index >= 240) {
      leftSize = random.nextInt(36, 46);
      rightSize = random.nextInt(36, 51);
    } else if (small && index % 25 == 0) {
      leftSize = 0;
    } else if (small && index % 25 == 1) {
      rightSize = 0;
    }
    boolean capacitated = adapter == Adapter.MIN_COST_MAX_FLOW && index % 5 != 0;
    boolean weighted = adapter != Adapter.HOPCROFT_KARP;
    var objective = ObjectivePolicy.values()[index % ObjectivePolicy.values().length];
    boolean variedCosts = weighted || (!objective.minimizesCost() && index % 2 == 0);
    double density =
        switch (index % 5) {
          case 0 -> 0.08;
          case 1 -> 0.15;
          case 2 -> 0.4;
          case 3 -> 0.75;
          default -> 1.0;
        };

    var left = nodes(random, leftSize, capacitated, weighted, small);
    var right = nodes(random, rightSize, capacitated, weighted, small);
    var candidates = new LinkedHashMap<Integer, AssignmentCandidate<Integer, Integer>>();
    if (small && index % 25 == 2) {
      return new Input(new Problem<>(left, right, candidates), objective);
    }
    if (leftSize > 0 && rightSize > 0) {
      var l = left.get(0);
      var r = right.get(0);
      left.put(0, new Node(Math.max(1, l.capacity()), l.priority(), 0));
      right.put(0, new Node(Math.max(1, r.capacity()), r.priority(), 0));
    }
    double commonCost = index % 2 == 0 ? 0 : random.nextInt(-40, 41) / 4.0;
    // A backbone supplies a feasible witness for every positive minimum generated below.
    for (int id = 0; id < Math.min(leftSize, rightSize); id++) {
      if (capacitated && random.nextBoolean()) {
        var l = left.get(id);
        var r = right.get(id);
        int limit = Math.min(l.capacity(), r.capacity());
        if (limit > 0) {
          int count = random.nextInt(1, limit + 1);
          left.put(id, new Node(l.capacity(), l.priority(), random.nextInt(1, count + 1)));
          right.put(id, new Node(r.capacity(), r.priority(), random.nextInt(count + 1)));
          addCandidate(candidates, id, id, count, random.nextInt(-40, 41) / 4.0);
        }
      }
    }
    if (leftSize > 0 && rightSize > 0) {
      double firstCost = variedCosts ? random.nextInt(-40, 41) / 4.0 : commonCost;
      addCandidate(candidates, 0, 0, 1, firstCost);
    }
    if (!small) {
      int edgeCount = index >= 240 ? random.nextInt(180, 321) : random.nextInt(100, 201);
      addLargeCaseEdges(random, left, right, candidates, edgeCount, variedCosts, commonCost);
      return new Input(new Problem<>(left, right, candidates), objective);
    }
    for (int l = 0; l < leftSize; l++) {
      for (int r = 0; r < rightSize; r++) {
        if (random.nextDouble() >= density) continue;
        int alternatives = index % 4 == 0 ? random.nextInt(1, 4) : 1;
        for (int variant = 0; variant < alternatives; variant++) {
          int uses = random.nextInt(0, 6);
          double cost = variedCosts ? random.nextInt(-40, 41) / 4.0 : commonCost;
          addCandidate(candidates, l, r, uses, cost);
        }
      }
    }
    return new Input(new Problem<>(left, right, candidates), objective);
  }

  private static void addLargeCaseEdges(
      Random random,
      Map<Integer, Node> left,
      Map<Integer, Node> right,
      Map<Integer, AssignmentCandidate<Integer, Integer>> candidates,
      int edgeCount,
      boolean variedCosts,
      double commonCost) {
    var pairs = new ArrayList<Integer>();
    for (int l : left.keySet()) {
      for (int r : right.keySet()) {
        if (l != r && left.get(l).capacity() > 0 && right.get(r).capacity() > 0) {
          pairs.add(l * right.size() + r);
        }
      }
    }
    Collections.shuffle(pairs, random);
    for (int i = 0; i < edgeCount; i++) {
      int pair = pairs.get(i);
      double cost = variedCosts ? random.nextInt(-40, 41) / 4.0 : commonCost;
      addCandidate(
          candidates, pair / right.size(), pair % right.size(), random.nextInt(1, 6), cost);
    }
  }

  private static Map<Integer, Node> nodes(
      Random random, int size, boolean capacitated, boolean weighted, boolean small) {
    var nodes = new LinkedHashMap<Integer, Node>();
    for (int id = 0; id < size; id++) {
      int capacity =
          small ? random.nextInt(capacitated ? 6 : 2) : random.nextInt(1, capacitated ? 6 : 2);
      double priority = weighted ? random.nextInt(0, 25) / 4.0 : 0;
      nodes.put(id, new Node(capacity, priority, 0));
    }
    return nodes;
  }

  private static void addCandidate(
      Map<Integer, AssignmentCandidate<Integer, Integer>> candidates,
      int left,
      int right,
      int uses,
      double cost) {
    candidates.put(
        candidates.size(), new AssignmentCandidate<>(Set.of(left), Set.of(right), uses, cost));
  }

  private enum Adapter {
    HOPCROFT_KARP("hopcroft-karp", 0, "hopcroft-karp.json"),
    HUNGARIAN("hungarian", 1_000_003, "hungarian.json"),
    MIN_COST_MAX_FLOW("mincost-maxflow", 2_000_003, "min-cost-max-flow.json");

    private final String moduleName;
    private final long seedOffset;
    private final String fileName;

    Adapter(String moduleName, long seedOffset, String fileName) {
      this.moduleName = moduleName;
      this.seedOffset = seedOffset;
      this.fileName = fileName;
    }
  }

  private record Input(Problem<Integer, Integer, Integer> problem, ObjectivePolicy objective) {}
}
