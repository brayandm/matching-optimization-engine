package io.github.brayandm.matching.mincostmaxflow;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.interfaces.SolveDeadline;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/** Solves capacitated pair assignments as a minimum-cost flow with lower bounds. */
public final class MinCostMaxFlowMatchingAlgorithm implements MatchingAlgorithm {
  // See the benchmark module README for the calibration method and measurements.
  private static final double COMPLEXITY_MULTIPLIER = 7.69;

  /** Creates a stateless adapter. */
  public MinCostMaxFlowMatchingAlgorithm() {}

  @Override
  public Optional<AlgorithmPolicy> algorithm() {
    return Optional.of(AlgorithmPolicy.MIN_COST_MAX_FLOW);
  }

  @Override
  public boolean supportsTimeLimit() {
    return true;
  }

  @Override
  public Set<Capability> capabilities() {
    return AlgorithmPolicy.MIN_COST_MAX_FLOW.bundledCapabilities();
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
    double nodes = (double) problem.left().size() + problem.right().size();
    double edges = problem.assignmentCandidates().size() + 3 * nodes + 1;
    double units = Math.min(totalCapacity(problem.left()), totalCapacity(problem.right()));
    return edges * (1 + units * Math.log1p(nodes + 4));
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
      throw new UnsupportedSolverException("Min-cost max-flow cannot solve " + required);
    }
    if (exceedsCapacity(problem.left()) || exceedsCapacity(problem.right())) {
      return new Solution<>(Status.INFEASIBLE, Map.of());
    }
    boolean useCosts = objective.minimizesCost();
    var coverageReward = useCosts ? coverageReward(problem, deadline) : BigDecimal.ONE;
    if (coverageReward == null || deadline.isExpired()) {
      return new Solution<>(Status.NOT_SOLVED, Map.of());
    }
    long units = Math.min(totalCapacity(problem.left()), totalCapacity(problem.right()));

    var network = new Network(problem.left().size(), problem.right().size(), units);
    var left = new HashMap<LID, Integer>();
    var right = new HashMap<RID, Integer>();
    for (var entry : problem.left().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      int vertex = network.source + 1 + left.size();
      left.put(entry.getKey(), vertex);
      network.addNode(network.source, vertex, entry.getValue(), useCosts);
    }
    for (var entry : problem.right().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      int vertex = network.sink - problem.right().size() + right.size();
      right.put(entry.getKey(), vertex);
      network.addNode(vertex, network.sink, entry.getValue(), useCosts);
    }

    var arcs = new HashMap<CID, Arc>();
    for (var entry : problem.assignmentCandidates().entrySet()) {
      if (deadline.isExpired()) return new Solution<>(Status.NOT_SOLVED, Map.of());
      var candidate = entry.getValue();
      int limit = problem.availableUses(candidate);
      if (limit == 0) continue;
      int from = left.get(candidate.leftIds().iterator().next());
      int to = right.get(candidate.rightIds().iterator().next());
      var cost = useCosts ? BigDecimal.valueOf(candidate.cost()) : BigDecimal.ZERO;
      arcs.put(entry.getKey(), network.addArc(from, to, limit, cost.subtract(coverageReward)));
    }
    var status = network.solve(deadline);
    if (status == Status.INFEASIBLE) return new Solution<>(status, Map.of());

    var selected = new HashMap<CID, Integer>();
    arcs.forEach(
        (id, arc) -> {
          if (arc.reverse.remaining > 0) selected.put(id, Math.toIntExact(arc.reverse.remaining));
        });
    if (status == Status.OPTIMAL) return new Solution<>(status, selected);
    if (selected.isEmpty() || !isFeasible(problem, selected)) {
      return new Solution<>(Status.NOT_SOLVED, Map.of());
    }
    return new Solution<>(Status.FEASIBLE, selected);
  }

  private static <LID, RID, CID> boolean isFeasible(
      Problem<LID, RID, CID> problem, Map<CID, Integer> selected) {
    var leftLoads = new HashMap<LID, Long>();
    var rightLoads = new HashMap<RID, Long>();
    selected.forEach(
        (id, count) -> {
          var candidate = problem.assignmentCandidates().get(id);
          leftLoads.merge(candidate.leftIds().iterator().next(), (long) count, Long::sum);
          rightLoads.merge(candidate.rightIds().iterator().next(), (long) count, Long::sum);
        });
    return respectsBounds(problem.left(), leftLoads) && respectsBounds(problem.right(), rightLoads);
  }

  private static <ID> boolean respectsBounds(Map<ID, Node> nodes, Map<ID, Long> loads) {
    return nodes.entrySet().stream()
        .allMatch(
            entry -> {
              long load = loads.getOrDefault(entry.getKey(), 0L);
              return load >= entry.getValue().minParticipations()
                  && load <= entry.getValue().capacity();
            });
  }

  private static long totalCapacity(Map<?, Node> nodes) {
    return nodes.values().stream().mapToLong(Node::capacity).sum();
  }

  private static boolean exceedsCapacity(Map<?, Node> nodes) {
    return nodes.values().stream().anyMatch(node -> node.minParticipations() > node.capacity());
  }

  private static <LID, RID> BigDecimal coverageReward(
      Problem<LID, RID, ?> problem, SolveDeadline deadline) {
    var bound = BigDecimal.ZERO;
    for (var candidate : problem.assignmentCandidates().values()) {
      if (deadline.isExpired()) return null;
      bound =
          bound.add(
              BigDecimal.valueOf(candidate.cost())
                  .abs()
                  .multiply(BigDecimal.valueOf(problem.availableUses(candidate))));
    }
    for (var node : problem.left().values()) {
      if (deadline.isExpired()) return null;
      bound = bound.add(BigDecimal.valueOf(node.priority()));
    }
    for (var node : problem.right().values()) {
      if (deadline.isExpired()) return null;
      bound = bound.add(BigDecimal.valueOf(node.priority()));
    }
    // One more unit of coverage always outweighs the entire range of adjusted costs.
    return bound.add(bound).add(BigDecimal.ONE);
  }

  private static final class Arc {
    final int to;
    final BigDecimal cost;
    long remaining;
    Arc reverse;

    Arc(int to, long remaining, BigDecimal cost) {
      this.to = to;
      this.remaining = remaining;
      this.cost = cost;
    }
  }

  private record Visit(int vertex, BigDecimal distance) {}

  private static final class Network {
    private static final int SUPER_SOURCE = 0;
    final int source = 1;
    final int sink;
    private final int superSink;
    private final long[] balance;
    private final List<List<Arc>> edges;
    private final BigDecimal[] potential;

    Network(int left, int right, long units) {
      sink = Math.addExact(Math.addExact(left, right), 2);
      superSink = sink + 1;
      balance = new long[superSink + 1];
      potential = new BigDecimal[balance.length];
      edges = new ArrayList<>(balance.length);
      for (int vertex = 0; vertex < balance.length; vertex++) edges.add(new ArrayList<>());
      balance[source] = units;
      balance[sink] = -units;
      // Bypass carries unused capacity so variable-cardinality solutions are possible.
      addArc(source, sink, units, BigDecimal.ZERO);
    }

    void addNode(int from, int to, Node node, boolean useCosts) {
      if (node.capacity() == 0) return;
      var firstCost = useCosts ? BigDecimal.valueOf(node.priority()).negate() : BigDecimal.ZERO;
      int minimum = node.minParticipations();
      addBoundedArc(from, to, Math.min(1, minimum), 1, firstCost);
      addBoundedArc(from, to, Math.max(0, minimum - 1), node.capacity() - 1, BigDecimal.ZERO);
    }

    private void addBoundedArc(int from, int to, int lower, int upper, BigDecimal cost) {
      balance[from] -= lower;
      balance[to] += lower;
      addArc(from, to, upper - lower, cost);
    }

    Arc addArc(int from, int to, long capacity, BigDecimal cost) {
      var forward = new Arc(to, capacity, cost);
      var reverse = new Arc(from, 0, cost.negate());
      forward.reverse = reverse;
      reverse.reverse = forward;
      edges.get(from).add(forward);
      edges.get(to).add(reverse);
      return forward;
    }

    Status solve(SolveDeadline deadline) {
      long demand = 0;
      for (int vertex = source; vertex <= sink; vertex++) {
        if (deadline.isExpired()) return Status.NOT_SOLVED;
        long units = balance[vertex];
        if (units > 0) {
          addArc(SUPER_SOURCE, vertex, units, BigDecimal.ZERO);
          demand += units;
        } else if (units < 0) {
          addArc(vertex, superSink, -units, BigDecimal.ZERO);
        }
      }

      // Initially all residual arcs go forward in vertex order. This computes feasible
      // potentials in one pass, including when assignment costs or coverage rewards are negative.
      Arrays.fill(potential, BigDecimal.ZERO);
      for (int vertex = 0; vertex < potential.length; vertex++) {
        for (var arc : edges.get(vertex)) {
          if (deadline.isExpired()) return Status.NOT_SOLVED;
          if (arc.remaining > 0) {
            potential[arc.to] = potential[arc.to].min(potential[vertex].add(arc.cost));
          }
        }
      }

      while (demand > 0) {
        var previous = shortestPath(deadline);
        if (previous == null) return Status.NOT_SOLVED;
        if (previous[superSink] == null) return Status.INFEASIBLE;
        long sent = demand;
        for (int to = superSink; to != SUPER_SOURCE; to = previous[to].reverse.to) {
          sent = Math.min(sent, previous[to].remaining);
        }
        for (int to = superSink; to != SUPER_SOURCE; to = previous[to].reverse.to) {
          var arc = previous[to];
          arc.remaining -= sent;
          arc.reverse.remaining += sent;
        }
        demand -= sent;
      }
      return Status.OPTIMAL;
    }

    private Arc[] shortestPath(SolveDeadline deadline) {
      var previous = new Arc[potential.length];
      var distance = new BigDecimal[potential.length];
      var queue = new PriorityQueue<>(Comparator.comparing(Visit::distance));
      distance[SUPER_SOURCE] = BigDecimal.ZERO;
      queue.add(new Visit(SUPER_SOURCE, BigDecimal.ZERO));
      while (!queue.isEmpty()) {
        if (deadline.isExpired()) return null;
        var visit = queue.remove();
        int from = visit.vertex();
        if (visit.distance().compareTo(distance[from]) != 0) continue;
        for (var arc : edges.get(from)) {
          if (deadline.isExpired()) return null;
          if (arc.remaining == 0) continue;
          var next = distance[from].add(arc.cost).add(potential[from]).subtract(potential[arc.to]);
          if (distance[arc.to] == null || next.compareTo(distance[arc.to]) < 0) {
            distance[arc.to] = next;
            previous[arc.to] = arc;
            queue.add(new Visit(arc.to, next));
          }
        }
      }
      for (int vertex = 0; vertex < potential.length; vertex++) {
        if (distance[vertex] != null) potential[vertex] = potential[vertex].add(distance[vertex]);
      }
      return previous;
    }
  }
}
