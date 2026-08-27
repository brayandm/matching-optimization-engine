package io.github.brayandm.matching.core.options;

import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.MissingNodePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.Objects;
import java.util.Set;

/**
 * Mutable options for selecting the inputs and snapshot mode of a match.
 *
 * @param <LID> the left node ID type
 * @param <RID> the right node ID type
 */
public final class MatchPreparationOptions<LID, RID> {
  private NodeSelection<LID> leftNodeSelection = NodeSelection.all();
  private NodeSelection<RID> rightNodeSelection = NodeSelection.all();
  private DefaultAssignmentCandidatePolicy defaultAssignmentCandidates =
      DefaultAssignmentCandidatePolicy.INCLUDE;
  private SnapshotLockPolicy snapshotMode = SnapshotLockPolicy.GLOBAL_LOCK;
  private MissingNodePolicy missingNodePolicy = MissingNodePolicy.FAIL_IF_EXPLICIT;

  private NodeConsumptionPolicy nodeConsumptionPolicy =
      NodeConsumptionPolicy.AUTO_RESERVE_AUTO_CONSUME;

  /** {@return the session's node capacity consumption policy} */
  public NodeConsumptionPolicy getNodeConsumptionPolicy() {
    return nodeConsumptionPolicy;
  }

  /**
   * Sets when the session reserves and consumes node capacity.
   *
   * @param policy the node consumption policy
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setNodeConsumptionPolicy(NodeConsumptionPolicy policy) {
    nodeConsumptionPolicy = Objects.requireNonNull(policy, "nodeConsumptionPolicy");
    return this;
  }

  /**
   * Creates options that capture and reserve all nodes and automatically consume the result.
   */
  public MatchPreparationOptions() {}

  /**
   * Returns which left nodes to include.
   *
   * @return the selection of left nodes
   */
  public NodeSelection<LID> getLeftNodeSelection() {
    return leftNodeSelection;
  }

  /**
   * Sets which left nodes to include.
   *
   * @param selection a non-null left node selection
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setLeftNodeSelection(NodeSelection<LID> selection) {
    leftNodeSelection = Objects.requireNonNull(selection, "leftNodeSelection");
    return this;
  }

  /**
   * Returns which right nodes to include.
   *
   * @return the selection of right nodes
   */
  public NodeSelection<RID> getRightNodeSelection() {
    return rightNodeSelection;
  }

  /**
   * Sets which right nodes to include.
   *
   * @param selection a non-null right node selection
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setRightNodeSelection(NodeSelection<RID> selection) {
    rightNodeSelection = Objects.requireNonNull(selection, "rightNodeSelection");
    return this;
  }

  /**
   * Returns the inclusion policy for registered assignment candidates.
   *
   * @return whether to include registered assignment candidates
   */
  public DefaultAssignmentCandidatePolicy getDefaultAssignmentCandidates() {
    return defaultAssignmentCandidates;
  }

  /**
   * Sets whether to include registered assignment candidates.
   *
   * @param mode the non-null inclusion mode
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setDefaultAssignmentCandidates(
      DefaultAssignmentCandidatePolicy mode) {
    defaultAssignmentCandidates = Objects.requireNonNull(mode, "defaultAssignmentCandidates");
    return this;
  }

  /**
   * Returns the consistency guarantee requested for the snapshot.
   *
   * @return the snapshot consistency mode
   */
  public SnapshotLockPolicy getSnapshotMode() {
    return snapshotMode;
  }

  /**
   * Sets the snapshot consistency mode.
   *
   * @param mode the non-null snapshot mode
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setSnapshotMode(SnapshotLockPolicy mode) {
    snapshotMode = Objects.requireNonNull(mode, "snapshotMode");
    return this;
  }

  /**
   * Returns the policy for missing selected nodes.
   *
   * @return the missing node policy
   */
  public MissingNodePolicy getMissingNodePolicy() {
    return missingNodePolicy;
  }

  /**
   * Sets how missing selected nodes are handled in either snapshot mode.
   *
   * @param policy the non-null missing node policy
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setMissingNodePolicy(MissingNodePolicy policy) {
    missingNodePolicy = Objects.requireNonNull(policy, "missingNodePolicy");
    return this;
  }

  /**
   * Immutable selection of all nodes or an explicit set of node IDs on one side of a match.
   *
   * @param <ID> the node ID type
   */
  public static final class NodeSelection<ID> {
    private final boolean all;
    private final Set<ID> ids;

    private NodeSelection(boolean all, Set<ID> ids) {
      this.all = all;
      this.ids = ids;
    }

    /**
     * Selects all nodes on a side.
     *
     * @param <ID> the node ID type
     * @return the selection
     */
    public static <ID> NodeSelection<ID> all() {
      return new NodeSelection<>(true, Set.of());
    }

    /**
     * Selects only the supplied IDs. An empty set selects zero nodes.
     *
     * @param <ID> the node ID type
     * @param ids the IDs to select
     * @return the selection with a defensive copy of the IDs
     * @throws NullPointerException if the set or any ID is null
     */
    public static <ID> NodeSelection<ID> only(Set<ID> ids) {
      return new NodeSelection<>(false, Set.copyOf(ids));
    }

    /**
     * Returns whether this selection includes all nodes on its side.
     *
     * @return whether all nodes are selected
     */
    public boolean isAll() {
      return all;
    }

    /**
     * Returns the explicitly selected IDs.
     *
     * @return an immutable set, empty for an all-nodes selection
     */
    public Set<ID> getIds() {
      return ids;
    }
  }
}
