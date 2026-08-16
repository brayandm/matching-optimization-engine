package io.github.brayandm.matching.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Stores left nodes, right nodes and registered assignment candidates across match runs.
 *
 * @param <LID> left node ID type
 * @param <A> left value type
 * @param <RID> right node ID type
 * @param <B> right value type
 * @param <CID> assignment candidate ID type
 */
public final class MatchingEngine<
    LID extends Comparable<? super LID>, A, RID extends Comparable<? super RID>, B, CID> {
  private final ReentrantReadWriteLock graph = new ReentrantReadWriteLock();
  private final NodeRegistry<LID, A> leftNodes;
  private final NodeRegistry<RID, B> rightNodes;
  private final ConcurrentHashMap<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates =
      new ConcurrentHashMap<>();

  /**
   * Creates an empty engine.
   *
   * @param leftNodeDeepClone copy function for left values
   * @param rightNodeDeepClone copy function for right values
   */
  public MatchingEngine(
      DeepCloneFunction<A> leftNodeDeepClone, DeepCloneFunction<B> rightNodeDeepClone) {
    leftNodes = new NodeRegistry<>("left", leftNodeDeepClone, AssignmentCandidate::leftIds);
    rightNodes = new NodeRegistry<>("right", rightNodeDeepClone, AssignmentCandidate::rightIds);
  }

  /**
   * Registers a left node.
   *
   * @param id unique left ID
   * @param value node value
   * @param options node options
   */
  public void addLeftNode(LID id, A value, NodeOptions options) {
    leftNodes.add(id, value, options);
  }

  /**
   * Registers a right node.
   *
   * @param id unique right ID
   * @param value node value
   * @param options node options
   */
  public void addRightNode(RID id, B value, NodeOptions options) {
    rightNodes.add(id, value, options);
  }

  /**
   * Replaces the value of an existing left node.
   *
   * @param id left ID
   * @param value replacement value
   */
  public void updateLeftNode(LID id, A value) {
    leftNodes.update(id, value);
  }

  /**
   * Replaces the value of an existing right node.
   *
   * @param id right ID
   * @param value replacement value
   */
  public void updateRightNode(RID id, B value) {
    rightNodes.update(id, value);
  }

  /**
   * Deletes an unreferenced left node.
   *
   * @param id left ID
   */
  public void deleteLeftNode(LID id) {
    deleteLeftNode(id, new NodeDeletionOptions());
  }

  /**
   * Deletes a left node according to the reference policy.
   *
   * @param id left ID
   * @param options deletion options
   */
  public void deleteLeftNode(LID id, NodeDeletionOptions options) {
    deleteNode(id, leftNodes, options);
  }

  /**
   * Deletes an unreferenced right node.
   *
   * @param id right ID
   */
  public void deleteRightNode(RID id) {
    deleteRightNode(id, new NodeDeletionOptions());
  }

  /**
   * Deletes a right node according to the reference policy.
   *
   * @param id right ID
   * @param options deletion options
   */
  public void deleteRightNode(RID id, NodeDeletionOptions options) {
    deleteNode(id, rightNodes, options);
  }

  /**
   * Registers an assignment candidate whose participants all exist.
   *
   * @param assignmentCandidate default assignment candidate
   */
  public void addAssignmentCandidate(AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    boolean added =
        withParticipantLocks(
            assignmentCandidate.leftIds(),
            assignmentCandidate.rightIds(),
            false,
            () -> {
              write(
                  () -> {
                    if (assignmentCandidates.putIfAbsent(
                            assignmentCandidate.id(), assignmentCandidate)
                        != null)
                      throw new IllegalArgumentException(
                          "Duplicate assignment candidate ID: " + assignmentCandidate.id());
                  });
              return true;
            });
    if (!added) throw new IllegalArgumentException("Unknown assignment candidate participant");
  }

  /**
   * Deletes a registered assignment candidate.
   *
   * @param id assignment candidate ID
   */
  public void deleteAssignmentCandidate(CID id) {
    var assignmentCandidate = assignmentCandidates.get(id);
    if (assignmentCandidate == null)
      throw new IllegalArgumentException("Unknown assignment candidate: " + id);
    deleteRegisteredAssignmentCandidate(assignmentCandidate, false);
  }

  private void deleteRegisteredAssignmentCandidate(
      AssignmentCandidate<LID, RID, CID> assignmentCandidate, boolean allowDeleting) {
    boolean participantsLocked =
        withParticipantLocks(
            assignmentCandidate.leftIds(),
            assignmentCandidate.rightIds(),
            allowDeleting,
            () -> {
              if (assignmentCandidates.get(assignmentCandidate.id()) == assignmentCandidate) {
                write(() -> assignmentCandidates.remove(assignmentCandidate.id()));
              }
              return true;
            });
    if (!participantsLocked
        && assignmentCandidates.get(assignmentCandidate.id()) == assignmentCandidate) {
      throw new IllegalStateException(
          "Missing participant for assignment candidate: " + assignmentCandidate.id());
    }
  }

  /**
   * Captures all nodes and registered assignment candidates in one revision.
   *
   * @return the prepared filtering stage
   */
  public NodeFilterStage<LID, A, RID, B, CID> prepareMatch() {
    return prepareMatch(new MatchPreparationOptions<>());
  }

  /**
   * Captures the requested inputs before returning a filtering stage.
   *
   * @param options selection and consistency settings
   * @return the prepared filtering stage
   */
  public NodeFilterStage<LID, A, RID, B, CID> prepareMatch(
      MatchPreparationOptions<LID, RID> options) {
    var leftSelection = options.getLeftNodeSelection();
    var rightSelection = options.getRightNodeSelection();
    boolean includeDefaultAssignmentCandidates =
        options.getDefaultAssignmentCandidates() == DefaultAssignmentCandidates.INCLUDE;
    var missingNodePolicy = options.getMissingNodePolicy();
    boolean global = options.getSnapshotMode() == SnapshotMode.GLOBAL_LOCK;
    boolean lockLeftIds = !global && leftSelection.isAll();
    boolean lockRightIds = !global && rightSelection.isAll();
    Set<LID> leftIds = leftSelection.getIds();
    Set<RID> rightIds = rightSelection.getIds();
    if (global) graph.readLock().lock();
    try {
      if (lockLeftIds) leftNodes.idsLock.lock();
      if (lockRightIds) rightNodes.idsLock.lock();
      try {
        if (leftSelection.isAll()) leftIds = leftNodes.copyIds();
        if (rightSelection.isAll()) rightIds = rightNodes.copyIds();
      } finally {
        if (lockRightIds) rightNodes.idsLock.unlock();
        if (lockLeftIds) leftNodes.idsLock.unlock();
      }
      var capturedLeft =
          leftNodes.capture(leftIds, global, missingNodePolicy.failsFor(leftSelection));
      var capturedRight =
          rightNodes.capture(rightIds, global, missingNodePolicy.failsFor(rightSelection));
      var capturedAssignmentCandidates = new HashMap<CID, AssignmentCandidate<LID, RID, CID>>();
      if (includeDefaultAssignmentCandidates) {
        for (var assignmentCandidate : assignmentCandidates.values()) {
          if (capturedLeft.keySet().containsAll(assignmentCandidate.leftIds())
              && capturedRight.keySet().containsAll(assignmentCandidate.rightIds())) {
            capturedAssignmentCandidates.put(assignmentCandidate.id(), assignmentCandidate);
          }
        }
      }
      return new NodeFilterStage<>(
          new MatchSnapshot<>(capturedLeft, capturedRight, capturedAssignmentCandidates));
    } finally {
      if (global) graph.readLock().unlock();
    }
  }

  // Always acquire left nodes first, then right nodes; sort IDs within each side.
  // The global write lock, when required, is acquired last. A GLOBAL_LOCK capture
  // reads under the graph lock alone, so it never waits for participant locks.
  private boolean withParticipantLocks(
      Set<LID> leftIds, Set<RID> rightIds, boolean allowDeleting, BooleanSupplier action) {
    List<ReentrantLock> held = new ArrayList<>();
    try {
      return leftNodes.lockNodes(leftIds, held, allowDeleting)
          && rightNodes.lockNodes(rightIds, held, allowDeleting)
          && action.getAsBoolean();
    } finally {
      for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
    }
  }

  private <ID extends Comparable<? super ID>, T> void deleteNode(
      ID id, NodeRegistry<ID, T> registry, NodeDeletionOptions options) {
    var target = registry.nodes.get(id);
    if (target == null) throw registry.unknown(id);
    List<AssignmentCandidate<LID, RID, CID>> referencingAssignmentCandidates;
    target.lock.lock();
    try {
      if (registry.nodes.get(id) != target) throw registry.unknown(id);
      if (target.deleting) throw registry.deleting(id);
      referencingAssignmentCandidates = registry.referencingAssignmentCandidates(id);
      if (!referencingAssignmentCandidates.isEmpty()
          && !options.isDeleteReferencingAssignmentCandidates())
        throw new IllegalStateException("Referenced " + registry.name + " node: " + id);
      target.deleting = true;
    } finally {
      target.lock.unlock();
    }

    // The reservation blocks external changes to assignment candidates while locks are reacquired.
    for (var assignmentCandidate : referencingAssignmentCandidates) {
      deleteRegisteredAssignmentCandidate(assignmentCandidate, true);
    }
    target.lock.lock();
    try {
      if (!registry.referencingAssignmentCandidates(id).isEmpty())
        throw new IllegalStateException("Referenced " + registry.name + " node: " + id);
      registry.writeIds(() -> registry.nodes.remove(id));
    } finally {
      target.lock.unlock();
    }
  }

  private void write(Runnable action) {
    graph.writeLock().lock();
    try {
      action.run();
    } finally {
      graph.writeLock().unlock();
    }
  }

  private static final class Node<T> {
    private final ReentrantLock lock = new ReentrantLock();
    private T value;
    private boolean deleting;
    private final int capacity;
    private final long priority;
    private final boolean required;

    Node(T value, NodeOptions options) {
      this.value = value;
      capacity = options.getCapacity();
      priority = options.getPriority();
      required = options.isRequired();
    }

    MatchSnapshot.NodeValue<T> snapshot(DeepCloneFunction<T> copy) {
      return new MatchSnapshot.NodeValue<>(
          Objects.requireNonNull(copy.deepClone(value)), capacity, priority, required);
    }
  }

  private final class NodeRegistry<ID extends Comparable<? super ID>, T> {
    private final String name;
    private final DeepCloneFunction<T> copy;
    private final Function<AssignmentCandidate<LID, RID, CID>, Set<ID>> assignmentCandidateNodeIds;
    private final ReentrantLock idsLock = new ReentrantLock();
    private final ConcurrentHashMap<ID, Node<T>> nodes = new ConcurrentHashMap<>();

    NodeRegistry(
        String name,
        DeepCloneFunction<T> copy,
        Function<AssignmentCandidate<LID, RID, CID>, Set<ID>> assignmentCandidateNodeIds) {
      this.name = name;
      this.copy = Objects.requireNonNull(copy);
      this.assignmentCandidateNodeIds = assignmentCandidateNodeIds;
    }

    void add(ID id, T value, NodeOptions options) {
      var node =
          new Node<>(
              Objects.requireNonNull(copy.deepClone(Objects.requireNonNull(value))), options);
      writeIds(
          () -> {
            if (nodes.putIfAbsent(id, node) != null)
              throw new IllegalArgumentException("Duplicate " + name + " node: " + id);
          });
    }

    void update(ID id, T value) {
      T replacement = Objects.requireNonNull(copy.deepClone(Objects.requireNonNull(value)));
      mutate(id, node -> node.value = replacement);
    }

    boolean lockNodes(Set<ID> ids, List<ReentrantLock> held, boolean allowDeleting) {
      for (ID id : ids.stream().sorted().toList()) {
        var node = nodes.get(id);
        if (node == null) return false;
        node.lock.lock();
        held.add(node.lock);
        if (nodes.get(id) != node) return false;
        if (!allowDeleting && node.deleting) throw deleting(id);
      }
      return true;
    }

    void mutate(ID id, Consumer<Node<T>> action) {
      var node = nodes.get(id);
      if (node == null) throw unknown(id);
      node.lock.lock();
      try {
        write(
            () -> {
              if (nodes.get(id) != node) throw unknown(id);
              action.accept(node);
            });
      } finally {
        node.lock.unlock();
      }
    }

    // Membership changes hold this side's lock before taking the graph write lock.
    void writeIds(Runnable action) {
      idsLock.lock();
      try {
        write(action);
      } finally {
        idsLock.unlock();
      }
    }

    Set<ID> copyIds() {
      return Set.copyOf(nodes.keySet());
    }

    Map<ID, MatchSnapshot.NodeValue<T>> capture(
        Set<ID> ids, boolean global, boolean failOnMissing) {
      var result = new HashMap<ID, MatchSnapshot.NodeValue<T>>();
      for (ID id : ids) {
        var node = nodes.get(id);
        if (node != null) {
          if (global) {
            result.put(id, node.snapshot(copy));
            continue;
          }
          node.lock.lock();
          try {
            if (nodes.get(id) == node) {
              result.put(id, node.snapshot(copy));
              continue;
            }
          } finally {
            node.lock.unlock();
          }
        }
        if (failOnMissing) throw unknown(id);
      }
      return result;
    }

    List<AssignmentCandidate<LID, RID, CID>> referencingAssignmentCandidates(ID id) {
      return assignmentCandidates.values().stream()
          .filter(
              assignmentCandidate -> assignmentCandidateNodeIds.apply(assignmentCandidate).contains(id))
          .toList();
    }

    IllegalStateException deleting(ID id) {
      return new IllegalStateException("Deletion in progress for " + name + " node: " + id);
    }

    IllegalArgumentException unknown(ID id) {
      return new IllegalArgumentException("Unknown " + name + " node: " + id);
    }
  }
}
