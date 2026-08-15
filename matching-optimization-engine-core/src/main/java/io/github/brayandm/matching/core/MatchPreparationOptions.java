package io.github.brayandm.matching.core;

import java.util.Objects;

/**
 * Mutable options for selecting the inputs and snapshot mode of a match.
 *
 * @param <LID> the left node ID type
 * @param <RID> the right node ID type
 */
public final class MatchPreparationOptions<LID, RID> {
  private NodeSelection<LID> leftNodeSelection = NodeSelection.all();
  private NodeSelection<RID> rightNodeSelection = NodeSelection.all();
  private DefaultAssignmentCandidates defaultAssignmentCandidates =
      DefaultAssignmentCandidates.INCLUDE;
  private SnapshotMode snapshotMode = SnapshotMode.GLOBAL_LOCK;

  /**
   * Creates options that include all nodes and registered assignment candidates in one revision.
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
  public DefaultAssignmentCandidates getDefaultAssignmentCandidates() {
    return defaultAssignmentCandidates;
  }

  /**
   * Sets whether to include registered assignment candidates.
   *
   * @param mode the non-null inclusion mode
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setDefaultAssignmentCandidates(
      DefaultAssignmentCandidates mode) {
    defaultAssignmentCandidates = Objects.requireNonNull(mode, "defaultAssignmentCandidates");
    return this;
  }

  /**
   * Returns the consistency guarantee requested for the snapshot.
   *
   * @return the snapshot consistency mode
   */
  public SnapshotMode getSnapshotMode() {
    return snapshotMode;
  }

  /**
   * Sets the snapshot consistency mode.
   *
   * @param mode the non-null snapshot mode
   * @return these options
   */
  public MatchPreparationOptions<LID, RID> setSnapshotMode(SnapshotMode mode) {
    snapshotMode = Objects.requireNonNull(mode, "snapshotMode");
    return this;
  }
}
