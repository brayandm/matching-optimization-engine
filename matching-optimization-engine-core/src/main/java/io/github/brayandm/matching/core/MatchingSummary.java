package io.github.brayandm.matching.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An immutable view of the original selection across all nodes in the result's session scope.
 *
 * @param <LID> left node ID type
 * @param <RID> right node ID type
 * @param <CID> assignment candidate ID type
 * @param leftNodes all captured left nodes and their assignments
 * @param rightNodes all captured right nodes and their assignments
 */
public record MatchingSummary<LID, RID, CID>(
    Map<LID, NodeSummary<LID, RID, CID>> leftNodes,
    Map<RID, NodeSummary<LID, RID, CID>> rightNodes) {
  /** Copies the supplied node maps into immutable maps. */
  public MatchingSummary {
    leftNodes = Map.copyOf(leftNodes);
    rightNodes = Map.copyOf(rightNodes);
  }

  /** {@return captured left node IDs with no selected assignments} */
  public Set<LID> unassignedLeftIds() {
    return unassignedIds(leftNodes);
  }

  /** {@return captured right node IDs with no selected assignments} */
  public Set<RID> unassignedRightIds() {
    return unassignedIds(rightNodes);
  }

  /**
   * The original selection and captured capacity for one node. Each selected use of a candidate
   * counts once for this node, including when that candidate has multiple participants.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> assignment candidate ID type
   * @param capturedCapacity capacity available to the matching session
   * @param assignments selected candidates involving this node, with the selected use count of each
   */
  public record NodeSummary<LID, RID, CID>(
      int capturedCapacity, Map<AssignmentCandidate<LID, RID, CID>, Integer> assignments) {
    /** Copies the supplied assignment map into an immutable map. */
    public NodeSummary {
      assignments = Map.copyOf(assignments);
    }

    /** {@return units of this node's capacity used in the original selection} */
    public int assignedCapacity() {
      return assignments.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** {@return units of captured capacity left unused by the original selection} */
    public int unusedCapacity() {
      return capturedCapacity - assignedCapacity();
    }
  }

  static <LID, RID, CID> MatchingSummary<LID, RID, CID> from(
      Map<LID, Integer> leftCapacity,
      Map<RID, Integer> rightCapacity,
      List<AssignmentCandidate<LID, RID, CID>> selected,
      Map<CID, Integer> selectedCounts) {
    return new MatchingSummary<>(
        summarize(leftCapacity, selected, selectedCounts, AssignmentCandidate::leftIds),
        summarize(rightCapacity, selected, selectedCounts, AssignmentCandidate::rightIds));
  }

  private static <ID, LID, RID, CID> Map<ID, NodeSummary<LID, RID, CID>> summarize(
      Map<ID, Integer> capacities,
      List<AssignmentCandidate<LID, RID, CID>> selected,
      Map<CID, Integer> selectedCounts,
      Function<AssignmentCandidate<LID, RID, CID>, Set<ID>> participants) {
    var assignmentsByNode = new HashMap<ID, Map<AssignmentCandidate<LID, RID, CID>, Integer>>();
    for (var candidate : selected) {
      int count = selectedCounts.get(candidate.id());
      for (var id : participants.apply(candidate)) {
        assignmentsByNode.computeIfAbsent(id, key -> new HashMap<>()).put(candidate, count);
      }
    }
    var nodes = HashMap.<ID, NodeSummary<LID, RID, CID>>newHashMap(capacities.size());
    capacities.forEach(
        (id, capacity) ->
            nodes.put(
                id, new NodeSummary<>(capacity, assignmentsByNode.getOrDefault(id, Map.of()))));
    return nodes;
  }

  private static <ID> Set<ID> unassignedIds(Map<ID, ? extends NodeSummary<?, ?, ?>> nodes) {
    return nodes.entrySet().stream()
        .filter(entry -> entry.getValue().assignments().isEmpty())
        .map(Map.Entry::getKey)
        .collect(Collectors.toUnmodifiableSet());
  }
}
