package io.github.brayandm.matching.hungarian;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Solves rectangular unit-capacity assignment with optional unmatched rows. */
public final class HungarianMatchingAlgorithm implements MatchingAlgorithm {
  // See the benchmark module README for the calibration method and measurements.
  private static final double COMPLEXITY_MULTIPLIER = 3.96;

  /** Creates a stateless adapter. */
  public HungarianMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.HUNGARIAN);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.HUNGARIAN.bundledCapabilities();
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
  public double estimateOperations(Problem<?, ?, ?> problem, ObjectivePolicy objective) {
    double rows = Math.min(problem.left().size(), problem.right().size());
    double columns = (double) problem.left().size() + problem.right().size();
    return rows * columns * Math.max(1, rows) + problem.assignmentCandidates().size();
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
    var required = problem.requiredCapabilities(objective);
    if (!capabilities().containsAll(required)) {
      throw new UnsupportedSolverException("Hungarian cannot solve " + required);
    }
    var left = indices(problem.left());
    var right = indices(problem.right());
    boolean transpose = left.size() > right.size();
    int rows = Math.min(left.size(), right.size());
    int columns = Math.max(left.size(), right.size());
    if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
    var matrix = new Matrix<CID>(rows, columns);
    for (var entry : problem.assignmentCandidates().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var edge = entry.getValue();
      if (problem.availableUses(edge) == 0) continue;
      var leftId = edge.leftIds().iterator().next();
      var rightId = edge.rightIds().iterator().next();
      int l = left.get(leftId);
      int r = right.get(rightId);
      var cost = BigDecimal.ZERO;
      if (objective.minimizesCost()) {
        cost =
            BigDecimal.valueOf(edge.cost())
                .subtract(BigDecimal.valueOf(problem.left().get(leftId).priority()))
                .subtract(BigDecimal.valueOf(problem.right().get(rightId).priority()));
      }
      matrix.put(transpose ? r : l, transpose ? l : r, entry.getKey(), cost);
    }
    return matrix.solve(deadline);
  }

  private static <ID> Map<ID, Integer> indices(Map<ID, Node> nodes) {
    var indices = new HashMap<ID, Integer>();
    nodes.forEach((id, node) -> indices.put(id, indices.size()));
    return indices;
  }

  private static final class Matrix<CID> {
    private final int rows;
    private final int realColumns;
    private final BigDecimal[][] costs;
    private final Map<Long, CID> candidates = new HashMap<>();
    private BigDecimal largestCost = BigDecimal.ZERO;

    Matrix(int rows, int realColumns) {
      this.rows = rows;
      this.realColumns = realColumns;
      costs = new BigDecimal[rows][realColumns];
    }

    void put(int row, int column, CID id, BigDecimal cost) {
      if (costs[row][column] == null || cost.compareTo(costs[row][column]) < 0) {
        costs[row][column] = cost;
        candidates.put(key(row, column), id);
        largestCost = largestCost.max(cost.abs());
      }
    }

    private long key(int row, int column) {
      return (long) row * realColumns + column;
    }

    Solution<CID> solve(SolveDeadline deadline) {
      int columns = Math.addExact(realColumns, rows);
      var penalty = largestCost.multiply(BigDecimal.valueOf(2L * rows)).add(BigDecimal.ONE);
      var rowPotential = new BigDecimal[rows + 1];
      var columnPotential = new BigDecimal[columns + 1];
      Arrays.fill(rowPotential, BigDecimal.ZERO);
      Arrays.fill(columnPotential, BigDecimal.ZERO);
      var owner = new int[columns + 1];
      var predecessor = new int[columns + 1];

      for (int row = 1; row <= rows; row++) {
        if (deadline.isExpired()) return selection(owner, false);
        owner[0] = row;
        int column = 0;
        var distance = new BigDecimal[columns + 1];
        var used = new boolean[columns + 1];
        do {
          used[column] = true;
          int from = owner[column];
          int next = 0;
          for (int to = 1; to <= columns; to++) {
            if (deadline.isExpired()) return selection(owner, false);
            if (used[to]) continue;
            var cost = to <= realColumns ? costs[from - 1][to - 1] : penalty;
            if (cost != null) {
              var reduced = cost.subtract(rowPotential[from]).subtract(columnPotential[to]);
              if (distance[to] == null || reduced.compareTo(distance[to]) < 0) {
                distance[to] = reduced;
                predecessor[to] = column;
              }
            }
            if (distance[to] != null && (next == 0 || distance[to].compareTo(distance[next]) < 0)) {
              next = to;
            }
          }
          var delta = distance[next];
          for (int to = 0; to <= columns; to++) {
            if (deadline.isExpired()) return selection(owner, false);
            if (used[to]) {
              rowPotential[owner[to]] = rowPotential[owner[to]].add(delta);
              columnPotential[to] = columnPotential[to].subtract(delta);
            } else if (distance[to] != null) {
              distance[to] = distance[to].subtract(delta);
            }
          }
          column = next;
        } while (owner[column] != 0);
        do {
          int previous = predecessor[column];
          owner[column] = owner[previous];
          column = previous;
        } while (column != 0);
      }

      return selection(owner, true);
    }

    private Solution<CID> selection(int[] owner, boolean optimal) {
      var counts = new HashMap<CID, Integer>();
      for (int column = 1; column <= realColumns; column++) {
        if (owner[column] != 0) {
          counts.put(candidates.get(key(owner[column] - 1, column - 1)), 1);
        }
      }
      var status =
          optimal ? Status.OPTIMAL : counts.isEmpty() ? Status.NOT_SOLVED : Status.FEASIBLE;
      return new Solution<>(status, counts);
    }
  }
}
