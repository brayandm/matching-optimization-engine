package io.github.brayandm.matching.benchmark.delivery;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Cell;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiFunction;

final class BarcelonaGrouping {
  private final Map<Long, Integer> indexByCell = new HashMap<>();
  private final long[] cellsByIndex;
  private final List<Neighbors> neighbors = new ArrayList<>();

  BarcelonaGrouping(List<Cell> cells) {
    cellsByIndex = new long[cells.size()];
    for (int index = 0; index < cells.size(); index++) {
      cellsByIndex[index] = cells.get(index).id();
      indexByCell.put(cellsByIndex[index], index);
    }
    for (int index = 0; index < cells.size(); index++) {
      for (long neighbor : cells.get(index).neighbors()) {
        Integer other = indexByCell.get(neighbor);
        if (other != null && other > index) neighbors.add(new Neighbors(index, other));
      }
    }
  }

  Map<Long, Integer> group(
      Map<Long, Load> loads,
      Map<Long, Set<Integer>> couriers,
      Options options,
      ExecutorService scoring)
      throws Exception {
    int count = indexByCell.size();
    var eligible = new ArrayList<Set<Integer>>(count);
    for (int index = 0; index < count; index++) eligible.add(Set.of());
    couriers.forEach((cell, ids) -> eligible.set(indexByCell.get(cell), ids));

    var tasks = new ArrayList<Future<Edge>>();
    for (var pair : neighbors) {
      var left = eligible.get(pair.left());
      var right = eligible.get(pair.right());
      if (left.isEmpty() || right.isEmpty()) continue;
      tasks.add(
          scoring.submit(
              () -> {
                var gain = new Gain(0, options.synergy().score(left, right));
                return new Edge(pair, new Comparison(gain, List.of()));
              }));
    }
    return merge(tasks, loads, options).groups();
  }

  Result groupByMeasuredGain(
      Map<Long, Load> loads,
      Map<Long, Set<Integer>> couriers,
      Options options,
      ExecutorService workers,
      BiFunction<Long, Long, Comparison> measure)
      throws Exception {
    var cellsByCourier = new HashMap<Integer, List<Integer>>();
    couriers.forEach(
        (cell, ids) ->
            ids.forEach(
                courier ->
                    cellsByCourier
                        .computeIfAbsent(courier, ignored -> new ArrayList<>())
                        .add(indexByCell.get(cell))));
    var pairs = new HashSet<Neighbors>();
    for (var cells : cellsByCourier.values()) {
      int[] sorted = cells.stream().mapToInt(Integer::intValue).toArray();
      Arrays.sort(sorted);
      for (int i = 0; i < sorted.length; i++) {
        for (int j = i + 1; j < sorted.length; j++) {
          pairs.add(new Neighbors(sorted[i], sorted[j]));
        }
      }
    }

    var tasks = new ArrayList<Future<Edge>>();
    for (var pair : pairs) {
      long left = cellsByIndex[pair.left()];
      long right = cellsByIndex[pair.right()];
      if (!loads.containsKey(left) || !loads.containsKey(right)) continue;
      var load = loads.get(left).plus(loads.get(right));
      if (load.exceeds(options)) continue;
      tasks.add(workers.submit(() -> new Edge(pair, measure.apply(left, right))));
    }
    return merge(tasks, loads, options);
  }

  private Result merge(List<Future<Edge>> tasks, Map<Long, Load> loads, Options options)
      throws Exception {
    var sets = new DisjointCells(cellsByIndex.length);
    loads.forEach((cell, load) -> sets.load[indexByCell.get(cell)] = load);
    var edges = new ArrayList<Edge>();
    for (var task : tasks) {
      var edge = task.get();
      if (edge.comparison().gain().compareTo(Gain.NONE) > 0) edges.add(edge);
    }
    edges.sort(
        Comparator.comparing((Edge edge) -> edge.comparison().gain())
            .reversed()
            .thenComparingInt(edge -> edge.pair().left())
            .thenComparingInt(edge -> edge.pair().right()));
    var mixedRoutes = new ArrayList<Route>();
    for (var edge : edges) {
      var routes = edge.comparison().mixedRoutes();
      if (sets.join(edge.pair().left(), edge.pair().right(), routes.size(), options)) {
        mixedRoutes.addAll(routes);
      }
    }

    var groups = new HashMap<Long, Integer>();
    indexByCell.forEach((cell, index) -> groups.put(cell, sets.find(index)));
    return new Result(groups, mixedRoutes);
  }

  enum Synergy {
    COUNT,
    OVERLAP,
    RATIO,
    CP_SAT,
    CP_SAT_EXCLUSIVE,
    MEASURED,
    MEASURED_BINARY;

    boolean measured() {
      return this == CP_SAT
          || this == CP_SAT_EXCLUSIVE
          || this == MEASURED
          || this == MEASURED_BINARY;
    }

    double score(Set<Integer> left, Set<Integer> right) {
      var smaller = left.size() <= right.size() ? left : right;
      var larger = smaller == left ? right : left;
      int shared = 0;
      for (int courier : smaller) {
        if (larger.contains(courier)) shared++;
      }
      if (shared == 0) return 0;
      double ratio = (double) shared / (left.size() + right.size() - shared);
      return switch (this) {
        case COUNT -> shared;
        case OVERLAP -> shared + 0.9 * ratio;
        case RATIO -> ratio;
        case CP_SAT, CP_SAT_EXCLUSIVE, MEASURED, MEASURED_BINARY ->
            throw new IllegalStateException("Measured synergy requires route measurements");
      };
    }
  }

  record Options(Synergy synergy, int orderLimit, int routeLimit) {}

  record Load(int orders, int routes) {
    Load plus(Load other) {
      return new Load(orders + other.orders, routes + other.routes);
    }

    boolean exceeds(Options options) {
      return orders > options.orderLimit() || routes > options.routeLimit();
    }
  }

  private record Neighbors(int left, int right) {}

  private record Edge(Neighbors pair, Comparison comparison) {}

  record Comparison(Gain gain, List<Route> mixedRoutes) {
    static final Comparison NONE = new Comparison(Gain.NONE, List.of());
  }

  record Result(Map<Long, Integer> groups, List<Route> mixedRoutes) {}

  record Gain(double coverage, double cost) implements Comparable<Gain> {
    static final Gain NONE = new Gain(0, 0);

    static Gain from(
        int orders, int separateCount, long separateCost, int jointCount, long jointCost) {
      if (jointCount > separateCount)
        return new Gain((double) (jointCount - separateCount) / orders, 0);
      if (jointCount == separateCount && jointCost < separateCost) {
        return new Gain(0, (double) (separateCost - jointCost) / separateCost);
      }
      return NONE;
    }

    Gain withBinaryCoverage() {
      return coverage > 0 ? new Gain(1, 0) : this;
    }

    @Override
    public int compareTo(Gain other) {
      int byCoverage = Double.compare(coverage, other.coverage);
      return byCoverage == 0 ? Double.compare(cost, other.cost) : byCoverage;
    }
  }

  private static final class DisjointCells {
    private final int[] parent;
    private final int[] size;
    private final Load[] load;

    DisjointCells(int count) {
      parent = new int[count];
      size = new int[count];
      load = new Load[count];
      for (int index = 0; index < count; index++) {
        parent[index] = index;
        size[index] = 1;
        load[index] = new Load(0, 0);
      }
    }

    int find(int index) {
      while (parent[index] != index) {
        parent[index] = parent[parent[index]];
        index = parent[index];
      }
      return index;
    }

    boolean join(int left, int right, int addedRoutes, Options options) {
      int first = find(left);
      int second = find(right);
      if (first == second) return false;
      var total = load[first].plus(load[second]).plus(new Load(0, addedRoutes));
      if (total.exceeds(options)) return false;
      if (size[first] < size[second]) {
        int swap = first;
        first = second;
        second = swap;
      }
      parent[second] = first;
      size[first] += size[second];
      load[first] = total;
      return true;
    }
  }
}
