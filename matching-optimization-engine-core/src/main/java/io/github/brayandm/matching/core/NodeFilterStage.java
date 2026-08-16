package io.github.brayandm.matching.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Node filtering stage of a captured match. Filters narrow this run in call order.
 *
 * @param <LID> left node ID type
 * @param <A> left value type
 * @param <RID> right node ID type
 * @param <B> right value type
 * @param <CID> assignment candidate ID type
 */
public final class NodeFilterStage<LID, A, RID, B, CID> {
  private MatchSnapshot<LID, A, RID, B, CID> snapshot;

  NodeFilterStage(MatchSnapshot<LID, A, RID, B, CID> snapshot) {
    this.snapshot = snapshot;
  }

  /**
   * Retains matching left nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured left values
   * @return this stage
   */
  public NodeFilterStage<LID, A, RID, B, CID> addLeftNodeFilter(Predicate<A> filter) {
    retain(filtered(snapshot.left(), filter), snapshot.right());
    return this;
  }

  /**
   * Retains matching right nodes and assignment candidates wholly within scope.
   *
   * @param filter a predicate over captured right values
   * @return this stage
   */
  public NodeFilterStage<LID, A, RID, B, CID> addRightNodeFilter(Predicate<B> filter) {
    retain(snapshot.left(), filtered(snapshot.right(), filter));
    return this;
  }

  private static <ID, T> Map<ID, MatchSnapshot.NodeValue<T>> filtered(
      Map<ID, MatchSnapshot.NodeValue<T>> nodes, Predicate<T> filter) {
    Objects.requireNonNull(filter);
    var kept = new HashMap<>(nodes);
    kept.values().removeIf(node -> !filter.test(node.value()));
    return kept;
  }

  private void retain(
      Map<LID, MatchSnapshot.NodeValue<A>> left, Map<RID, MatchSnapshot.NodeValue<B>> right) {
    var kept = new HashMap<>(snapshot.assignmentCandidates());
    kept.values()
        .removeIf(
            a ->
                !left.keySet().containsAll(a.leftIds())
                    || !right.keySet().containsAll(a.rightIds()));
    snapshot = new MatchSnapshot<>(left, right, kept);
  }

  MatchSnapshot<LID, A, RID, B, CID> snapshot() {
    return snapshot;
  }
}
