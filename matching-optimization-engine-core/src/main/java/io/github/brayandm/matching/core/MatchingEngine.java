package io.github.brayandm.matching.core;

import io.github.brayandm.matching.core.MatchingResult.Capacity;
import io.github.brayandm.matching.core.MatchingResult.CapacityChange;
import io.github.brayandm.matching.core.MatchingSession.MatchSnapshot;
import io.github.brayandm.matching.core.exceptions.AssignmentCandidateNotFoundException;
import io.github.brayandm.matching.core.exceptions.CapacityReservationException;
import io.github.brayandm.matching.core.exceptions.ConcurrentMatchingModificationException;
import io.github.brayandm.matching.core.exceptions.InsufficientNodeCapacityException;
import io.github.brayandm.matching.core.exceptions.NodeDeletionInProgressException;
import io.github.brayandm.matching.core.exceptions.NodeNotFoundException;
import io.github.brayandm.matching.core.exceptions.NodeReferencedException;
import io.github.brayandm.matching.core.exceptions.ReservationConflictException;
import io.github.brayandm.matching.core.functions.DeepCloneFunction;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.MatchingEngineOptions;
import io.github.brayandm.matching.core.options.NodeDeletionOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.ExhaustedNodePolicy;
import io.github.brayandm.matching.core.policies.MissingNodePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;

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
  private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
  private final ExhaustedNodePolicy exhaustedNodePolicy;
  private final SolverPlanner solverPlanner = new SolverPlanner();
  private final NodeRegistry<LID, A> leftNodes;
  private final NodeRegistry<RID, B> rightNodes;
  private final ConcurrentHashMap<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates =
      new ConcurrentHashMap<>();
  private final AssignmentCandidateIndex<LID, RID, CID> assignmentCandidateIndex =
      new AssignmentCandidateIndex<>();

  /**
   * Creates an empty engine.
   *
   * @param leftNodeDeepClone copy function for left values
   * @param rightNodeDeepClone copy function for right values
   */
  public MatchingEngine(
      DeepCloneFunction<A> leftNodeDeepClone, DeepCloneFunction<B> rightNodeDeepClone) {
    this(leftNodeDeepClone, rightNodeDeepClone, new MatchingEngineOptions());
  }

  /**
   * Creates an empty engine using the supplied settings.
   *
   * @param leftNodeDeepClone copy function for left values
   * @param rightNodeDeepClone copy function for right values
   * @param options engine settings copied at construction
   */
  public MatchingEngine(
      DeepCloneFunction<A> leftNodeDeepClone,
      DeepCloneFunction<B> rightNodeDeepClone,
      MatchingEngineOptions options) {
    exhaustedNodePolicy = Objects.requireNonNull(options, "options").getExhaustedNodePolicy();
    leftNodes = new NodeRegistry<>("left", leftNodeDeepClone);
    rightNodes = new NodeRegistry<>("right", rightNodeDeepClone);
  }

  /**
   * Registers a solver with this engine. Automatic selection includes it alongside adapters from
   * the runtime classpath. Registered instances may be used concurrently across sessions.
   *
   * @param solver the solver to register
   * @throws IllegalArgumentException if the solver ID is invalid or already in use
   */
  public void registerSolver(MatchingAlgorithm solver) {
    solverPlanner.register(solver);
  }

  /**
   * Creates a hash index for left nodes and populates it from existing values. The name is unique
   * on this side. The extractor must be side effect free and return stable, nonnull keys.
   *
   * @param <K> index key type
   * @param name the nonblank index name
   * @param keyExtractor the function that reads the key from a stored value
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K> void createLeftHashIndex(String name, Function<? super A, ? extends K> keyExtractor) {
    leftNodes.createIndex(name, keyExtractor, null);
  }

  /**
   * Creates an ordered index for left nodes using the natural order of its keys.
   *
   * @param <K> index key type
   * @param name the nonblank index name, unique on this side
   * @param keyExtractor a side effect free function returning stable, nonnull keys
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K extends Comparable<? super K>> void createLeftOrderedIndex(
      String name, Function<? super A, ? extends K> keyExtractor) {
    createLeftOrderedIndex(name, keyExtractor, Comparator.naturalOrder());
  }

  /**
   * Creates and populates an ordered index for left nodes using a custom key order.
   *
   * @param <K> index key type
   * @param name the nonblank index name, unique on this side
   * @param keyExtractor a side effect free function returning stable, nonnull keys
   * @param order the comparator that defines key order and equality for the index
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K> void createLeftOrderedIndex(
      String name, Function<? super A, ? extends K> keyExtractor, Comparator<? super K> order) {
    leftNodes.createIndex(name, keyExtractor, Objects.requireNonNull(order, "order"));
  }

  /**
   * Looks up exact keys in a hash or ordered index on the left side.
   *
   * @param name the index name
   * @param keys the nonnull keys to look up
   * @return an immutable set of matching node IDs
   * @throws IllegalArgumentException if the index is unknown or an ordered key is incompatible
   */
  public Set<LID> findLeftIdsByIndex(String name, Set<?> keys) {
    return leftNodes.indexes.find(name, keys);
  }

  /**
   * Looks up left nodes with keys in the inclusive range of an ordered index.
   *
   * @param name the ordered index name
   * @param from the inclusive lower key according to the index order
   * @param to the inclusive upper key according to the index order
   * @return an immutable set of matching node IDs
   * @throws IllegalArgumentException if the index or range is invalid
   */
  public Set<LID> findLeftIdsByIndex(String name, Object from, Object to) {
    return leftNodes.indexes.find(name, from, to);
  }

  /**
   * Creates a hash index for right nodes and populates it from existing values. The name is unique
   * on this side. The extractor must be side effect free and return stable, nonnull keys.
   *
   * @param <K> index key type
   * @param name the nonblank index name
   * @param keyExtractor the function that reads the key from a stored value
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K> void createRightHashIndex(String name, Function<? super B, ? extends K> keyExtractor) {
    rightNodes.createIndex(name, keyExtractor, null);
  }

  /**
   * Creates an ordered index for right nodes using the natural order of its keys.
   *
   * @param <K> index key type
   * @param name the nonblank index name, unique on this side
   * @param keyExtractor a side effect free function returning stable, nonnull keys
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K extends Comparable<? super K>> void createRightOrderedIndex(
      String name, Function<? super B, ? extends K> keyExtractor) {
    createRightOrderedIndex(name, keyExtractor, Comparator.naturalOrder());
  }

  /**
   * Creates and populates an ordered index for right nodes using a custom key order.
   *
   * @param <K> index key type
   * @param name the nonblank index name, unique on this side
   * @param keyExtractor a side effect free function returning stable, nonnull keys
   * @param order the comparator that defines key order and equality for the index
   * @throws IllegalArgumentException if the name is blank or already used on this side
   */
  public <K> void createRightOrderedIndex(
      String name, Function<? super B, ? extends K> keyExtractor, Comparator<? super K> order) {
    rightNodes.createIndex(name, keyExtractor, Objects.requireNonNull(order, "order"));
  }

  /**
   * Looks up exact keys in a hash or ordered index on the right side.
   *
   * @param name the index name
   * @param keys the nonnull keys to look up
   * @return an immutable set of matching node IDs
   * @throws IllegalArgumentException if the index is unknown or an ordered key is incompatible
   */
  public Set<RID> findRightIdsByIndex(String name, Set<?> keys) {
    return rightNodes.indexes.find(name, keys);
  }

  /**
   * Looks up right nodes with keys in the inclusive range of an ordered index.
   *
   * @param name the ordered index name
   * @param from the inclusive lower key according to the index order
   * @param to the inclusive upper key according to the index order
   * @return an immutable set of matching node IDs
   * @throws IllegalArgumentException if the index or range is invalid
   */
  public Set<RID> findRightIdsByIndex(String name, Object from, Object to) {
    return rightNodes.indexes.find(name, from, to);
  }

  /**
   * Registers a left node.
   *
   * @param id unique left ID
   * @param value node value
   * @param options node options
   * @throws IllegalArgumentException if the ID already exists or the minimum exceeds capacity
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
   * @throws IllegalArgumentException if the ID already exists or the minimum exceeds capacity
   */
  public void addRightNode(RID id, B value, NodeOptions options) {
    rightNodes.add(id, value, options);
  }

  /**
   * Replaces the value of an existing left node.
   *
   * @param id left ID
   * @param value replacement value
   * @throws NodeNotFoundException if the node is absent
   */
  public void updateLeftNode(LID id, A value) {
    leftNodes.update(id, value);
  }

  /**
   * Replaces the value of an existing right node.
   *
   * @param id right ID
   * @param value replacement value
   * @throws NodeNotFoundException if the node is absent
   */
  public void updateRightNode(RID id, B value) {
    rightNodes.update(id, value);
  }

  /**
   * Sets the remaining capacity of a left node.
   *
   * @param id left node ID
   * @param capacity the new nonnegative capacity, including reserved units
   * @throws NodeNotFoundException if the node is absent
   * @throws ReservationConflictException if the new capacity is below the reserved units
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void setLeftNodeCapacity(LID id, int capacity) {
    requireNonnegativeCapacity(capacity);
    changeLeftNodeCapacity(id, ignored -> capacity);
  }

  /**
   * Adds units to the remaining capacity of a left node.
   *
   * @param id left node ID
   * @param amount the nonnegative number of units
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void addLeftNodeCapacity(LID id, int amount) {
    requireNonnegativeCapacity(amount);
    changeLeftNodeCapacity(id, current -> Math.addExact(current, amount));
  }

  /**
   * Subtracts unreserved units from the remaining capacity of a left node.
   *
   * @param id left node ID
   * @param amount the nonnegative number of units
   * @throws NodeNotFoundException if the node is absent
   * @throws InsufficientNodeCapacityException if the amount exceeds remaining capacity
   * @throws ReservationConflictException if the subtraction would remove reserved units
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void subtractLeftNodeCapacity(LID id, int amount) {
    requireNonnegativeCapacity(amount);
    changeLeftNodeCapacity(id, current -> current - amount);
  }

  /**
   * Sets the remaining capacity of a right node.
   *
   * @param id right node ID
   * @param capacity the new nonnegative capacity, including reserved units
   * @throws NodeNotFoundException if the node is absent
   * @throws ReservationConflictException if the new capacity is below the reserved units
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void setRightNodeCapacity(RID id, int capacity) {
    requireNonnegativeCapacity(capacity);
    changeRightNodeCapacity(id, ignored -> capacity);
  }

  /**
   * Adds units to the remaining capacity of a right node.
   *
   * @param id right node ID
   * @param amount the nonnegative number of units
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void addRightNodeCapacity(RID id, int amount) {
    requireNonnegativeCapacity(amount);
    changeRightNodeCapacity(id, current -> Math.addExact(current, amount));
  }

  /**
   * Subtracts unreserved units from the remaining capacity of a right node.
   *
   * @param id right node ID
   * @param amount the nonnegative number of units
   * @throws NodeNotFoundException if the node is absent
   * @throws InsufficientNodeCapacityException if the amount exceeds remaining capacity
   * @throws ReservationConflictException if the subtraction would remove reserved units
   * @throws NodeDeletionInProgressException if the node is being deleted
   */
  public void subtractRightNodeCapacity(RID id, int amount) {
    requireNonnegativeCapacity(amount);
    changeRightNodeCapacity(id, current -> current - amount);
  }

  private void changeLeftNodeCapacity(LID id, IntUnaryOperator change) {
    leftNodes.mutateCapacity(id, change, () -> deleteExhaustedNodes(Set.of(id), Set.of()));
  }

  private void changeRightNodeCapacity(RID id, IntUnaryOperator change) {
    rightNodes.mutateCapacity(id, change, () -> deleteExhaustedNodes(Set.of(), Set.of(id)));
  }

  private static void requireNonnegativeCapacity(int capacity) {
    if (capacity < 0) throw new IllegalArgumentException("Capacity must be nonnegative");
  }

  /**
   * Deletes an unreferenced left node.
   *
   * @param id left ID
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeReferencedException if references block deletion
   * @throws ReservationConflictException if capacity is reserved
   * @throws NodeDeletionInProgressException if deletion is already in progress
   */
  public void deleteLeftNode(LID id) {
    deleteLeftNode(id, new NodeDeletionOptions());
  }

  /**
   * Deletes a left node according to the reference policy.
   *
   * @param id left ID
   * @param options deletion options
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeReferencedException if references block deletion
   * @throws ReservationConflictException if capacity is reserved
   * @throws NodeDeletionInProgressException if deletion is already in progress
   */
  public void deleteLeftNode(LID id, NodeDeletionOptions options) {
    deleteNode(id, leftNodes, assignmentCandidateIndex::forEachLeft, options);
  }

  /**
   * Deletes an unreferenced right node.
   *
   * @param id right ID
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeReferencedException if references block deletion
   * @throws ReservationConflictException if capacity is reserved
   * @throws NodeDeletionInProgressException if deletion is already in progress
   */
  public void deleteRightNode(RID id) {
    deleteRightNode(id, new NodeDeletionOptions());
  }

  /**
   * Deletes a right node according to the reference policy.
   *
   * @param id right ID
   * @param options deletion options
   * @throws NodeNotFoundException if the node is absent
   * @throws NodeReferencedException if references block deletion
   * @throws ReservationConflictException if capacity is reserved
   * @throws NodeDeletionInProgressException if deletion is already in progress
   */
  public void deleteRightNode(RID id, NodeDeletionOptions options) {
    deleteNode(id, rightNodes, assignmentCandidateIndex::forEachRight, options);
  }

  /**
   * Registers a default assignment candidate connecting two existing nodes.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param cost the signed cost
   */
  public void addPairNode(CID id, LID leftId, RID rightId, long cost) {
    addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId, cost));
  }

  /**
   * Adds a pair with one use at zero cost.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   */
  public void addPairNode(CID id, LID leftId, RID rightId) {
    addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId));
  }

  /**
   * Registers a pair with a shared limit on how many times it can be consumed.
   *
   * @param id the assignment candidate ID
   * @param leftId the left node ID
   * @param rightId the right node ID
   * @param options the cost and use limit copied into the candidate
   */
  public void addPairNode(CID id, LID leftId, RID rightId, AssignmentCandidateOptions options) {
    addAssignmentCandidate(AssignmentCandidate.pair(id, leftId, rightId, options));
  }

  /**
   * Registers an assignment candidate whose participants all exist.
   *
   * @param assignmentCandidate default assignment candidate
   */
  public void addAssignmentCandidate(AssignmentCandidate<LID, RID, CID> assignmentCandidate) {
    var registered = assignmentCandidate.copyForRegistration();
    boolean added =
        withParticipantLocks(
            assignmentCandidate.leftIds(),
            assignmentCandidate.rightIds(),
            false,
            () -> {
              write(
                  () -> {
                    if (assignmentCandidates.putIfAbsent(assignmentCandidate.id(), registered)
                        != null)
                      throw new IllegalArgumentException(
                          "Duplicate assignment candidate ID: " + assignmentCandidate.id());
                    assignmentCandidateIndex.add(registered);
                  });
              return true;
            });
    if (!added) throw new IllegalArgumentException("Unknown assignment candidate participant");
  }

  /**
   * Replaces the cost of a registered assignment candidate while keeping its participants.
   *
   * @param id assignment candidate ID
   * @param cost the new signed cost
   * @throws AssignmentCandidateNotFoundException if the candidate is absent
   * @throws ConcurrentMatchingModificationException if the candidate was replaced
   * @throws NodeDeletionInProgressException if a participant is being deleted
   */
  public void updateAssignmentCandidateCost(CID id, long cost) {
    var assignmentCandidate = assignmentCandidates.get(id);
    if (assignmentCandidate == null) throw new AssignmentCandidateNotFoundException(id);

    boolean updated =
        withParticipantLocks(
            assignmentCandidate.leftIds(),
            assignmentCandidate.rightIds(),
            false,
            () -> {
              var registeredAssignmentCandidate = assignmentCandidates.get(id);
              if (registeredAssignmentCandidate == null)
                throw new AssignmentCandidateNotFoundException(id);
              if (registeredAssignmentCandidate != assignmentCandidate)
                throw new ConcurrentMatchingModificationException(
                    "Assignment candidate replaced: " + id);
              write(() -> assignmentCandidate.setCost(cost));
              return true;
            });
    if (!updated) {
      if (assignmentCandidates.get(id) == null) throw new AssignmentCandidateNotFoundException(id);
      throw new ConcurrentMatchingModificationException("Assignment candidate replaced: " + id);
    }
  }

  /**
   * Deletes a registered assignment candidate.
   *
   * @param id assignment candidate ID
   * @throws AssignmentCandidateNotFoundException if the candidate is absent
   * @throws ReservationConflictException if candidate uses are reserved
   * @throws ConcurrentMatchingModificationException if the candidate was replaced
   * @throws NodeDeletionInProgressException if a participant is being deleted
   */
  public void deleteAssignmentCandidate(CID id) {
    var assignmentCandidate = assignmentCandidates.get(id);
    if (assignmentCandidate == null) throw new AssignmentCandidateNotFoundException(id);
    deleteRegisteredAssignmentCandidate(assignmentCandidate, false);
  }

  private void deleteRegisteredAssignmentCandidate(
      AssignmentCandidate<LID, RID, CID> assignmentCandidate, boolean allowDeleting) {
    var id = assignmentCandidate.id();
    boolean participantsLocked =
        withParticipantLocks(
            assignmentCandidate.leftIds(),
            assignmentCandidate.rightIds(),
            allowDeleting,
            () -> {
              var registeredAssignmentCandidate = assignmentCandidates.get(id);
              if (registeredAssignmentCandidate == null) return true;
              if (registeredAssignmentCandidate != assignmentCandidate) {
                if (allowDeleting) return true;
                throw new ConcurrentMatchingModificationException(
                    "Assignment candidate replaced: " + id);
              }
              if (assignmentCandidate.reservedUses() != 0) {
                throw new ReservationConflictException("Reserved assignment candidate: " + id);
              }
              write(() -> removeAssignmentCandidate(assignmentCandidate));
              return true;
            });
    if (!participantsLocked) {
      var registeredAssignmentCandidate = assignmentCandidates.get(id);
      if (registeredAssignmentCandidate == assignmentCandidate)
        throw new IllegalStateException("Missing participant for assignment candidate: " + id);
      if (!allowDeleting && registeredAssignmentCandidate != null)
        throw new ConcurrentMatchingModificationException("Assignment candidate replaced: " + id);
    }
  }

  private void removeAssignmentCandidate(AssignmentCandidate<LID, RID, CID> candidate) {
    if (assignmentCandidates.remove(candidate.id(), candidate)) {
      assignmentCandidateIndex.remove(candidate);
    }
  }

  /**
   * Captures all nodes and registered assignment candidates in one revision.
   *
   * @return the prepared match
   * @throws CapacityReservationException if the captured node capacity could not be reserved
   */
  public MatchingSession<LID, A, RID, B, CID> createMatchingSession() {
    return createMatchingSession(new MatchPreparationOptions<>());
  }

  /**
   * Captures the requested inputs before returning a prepared match.
   *
   * @param options selection and consistency settings
   * @return the prepared match
   * @throws NodeNotFoundException if the missing-node policy rejects an absent node
   * @throws CapacityReservationException if the captured node capacity could not be reserved
   */
  public MatchingSession<LID, A, RID, B, CID> createMatchingSession(
      MatchPreparationOptions<LID, RID> options) {
    var leftSelection = options.getLeftNodeSelection();
    var rightSelection = options.getRightNodeSelection();
    boolean includeDefaultAssignmentCandidates =
        options.getDefaultAssignmentCandidates() == DefaultAssignmentCandidatePolicy.INCLUDE;
    var missingNodePolicy = options.getMissingNodePolicy();
    boolean global = options.getSnapshotMode() == SnapshotLockPolicy.GLOBAL_LOCK;
    var consumptionPolicy = options.getNodeConsumptionPolicy();
    Map<LID, MatchSnapshot.NodeValue<A>> capturedLeft;
    Map<RID, MatchSnapshot.NodeValue<B>> capturedRight;
    var capturedAssignmentCandidates = new HashMap<CID, AssignmentCandidate<LID, RID, CID>>();
    var originalAssignmentCandidates = new HashMap<CID, AssignmentCandidate<LID, RID, CID>>();
    if (global) this.lock.writeLock().lock();
    try {
      var leftIds = leftSelection.isAll() ? leftNodes.copyIds() : leftSelection.getIds();
      var rightIds = rightSelection.isAll() ? rightNodes.copyIds() : rightSelection.getIds();
      capturedLeft =
          leftNodes.capture(leftIds, global, failsForMissingNode(missingNodePolicy, leftSelection));
      capturedRight =
          rightNodes.capture(
              rightIds, global, failsForMissingNode(missingNodePolicy, rightSelection));
      if (includeDefaultAssignmentCandidates) {
        captureAssignmentCandidates(
            capturedLeft.keySet(),
            capturedRight.keySet(),
            !leftSelection.isAll(),
            !rightSelection.isAll(),
            global,
            capturedAssignmentCandidates,
            originalAssignmentCandidates);
      }
    } finally {
      if (global) this.lock.writeLock().unlock();
    }
    // Updates replace the stored value. Clone the captured references outside engine locks.
    leftNodes.cloneCapturedValues(capturedLeft);
    rightNodes.cloneCapturedValues(capturedRight);
    var snapshot = new MatchSnapshot<>(capturedLeft, capturedRight, capturedAssignmentCandidates);
    return new MatchingSession<>(
        snapshot,
        leftNodes.copy,
        rightNodes.copy,
        consumptionPolicy,
        solverPlanner,
        (capacity, change) ->
            changeCapacity(snapshot, originalAssignmentCandidates, capacity, change));
  }

  private void captureAssignmentCandidates(
      Set<LID> selectedLeft,
      Set<RID> selectedRight,
      boolean filterLeft,
      boolean filterRight,
      boolean global,
      Map<CID, AssignmentCandidate<LID, RID, CID>> captured,
      Map<CID, AssignmentCandidate<LID, RID, CID>> originals) {
    Consumer<AssignmentCandidate<LID, RID, CID>> captureCandidate =
        candidate -> {
          var id = candidate.id();
          if (selectedLeft.containsAll(candidate.leftIds())
              && selectedRight.containsAll(candidate.rightIds())
              && (global || assignmentCandidates.get(id) == candidate)) {
            captured.put(id, candidate.deepCopy());
            originals.put(id, candidate);
          }
        };
    if (!filterLeft && !filterRight) {
      assignmentCandidates.values().forEach(captureCandidate);
    } else {
      assignmentCandidateIndex.forEach(
          selectedLeft, selectedRight, filterLeft, filterRight, captureCandidate);
    }
  }

  private boolean changeCapacity(
      MatchSnapshot<LID, A, RID, B, CID> snapshot,
      Map<CID, AssignmentCandidate<LID, RID, CID>> originals,
      Capacity<LID, RID, CID> capacity,
      CapacityChange change) {
    if (capacity.left().isEmpty() && capacity.right().isEmpty() && capacity.edges().isEmpty()) {
      return true;
    }
    var leftIds = new HashSet<>(capacity.left().keySet());
    var rightIds = new HashSet<>(capacity.right().keySet());
    for (var id : capacity.edges().keySet()) {
      var candidate = originals.get(id);
      leftIds.addAll(candidate.leftIds());
      rightIds.addAll(candidate.rightIds());
    }
    return withParticipantLocks(
        leftIds,
        rightIds,
        true,
        () -> {
          if (leftNodes.rejectsCapacityChange(snapshot.left(), capacity.left(), change)
              || rightNodes.rejectsCapacityChange(snapshot.right(), capacity.right(), change)) {
            return false;
          }
          for (var entry : capacity.edges().entrySet()) {
            var candidate = originals.get(entry.getKey());
            if (assignmentCandidates.get(entry.getKey()) != candidate) return false;
            int available =
                switch (change) {
                  case RESERVE, CONSUME -> candidate.availableUses();
                  case RELEASE, CONSUME_RESERVED -> candidate.reservedUses();
                };
            if (entry.getValue() > available) return false;
          }
          write(
              () -> {
                leftNodes.changeCapacity(capacity.left(), change);
                rightNodes.changeCapacity(capacity.right(), change);
                capacity
                    .edges()
                    .forEach((id, count) -> originals.get(id).changeUses(count, change));
                if (exhaustedNodePolicy == ExhaustedNodePolicy.DELETE
                    && (change == CapacityChange.CONSUME
                        || change == CapacityChange.CONSUME_RESERVED)) {
                  deleteExhaustedNodes(capacity.left().keySet(), capacity.right().keySet());
                }
              });
          return true;
        });
  }

  private void deleteExhaustedNodes(Set<LID> changedLeft, Set<RID> changedRight) {
    var exhaustedLeft = leftNodes.exhaustedIds(changedLeft);
    var exhaustedRight = rightNodes.exhaustedIds(changedRight);
    if (exhaustedLeft.isEmpty() && exhaustedRight.isEmpty()) return;

    // Collect before removing to keep iteration independent of bucket changes.
    var candidates = new HashSet<AssignmentCandidate<LID, RID, CID>>();
    exhaustedLeft.forEach(id -> assignmentCandidateIndex.forEachLeft(id, candidates::add));
    exhaustedRight.forEach(id -> assignmentCandidateIndex.forEachRight(id, candidates::add));
    candidates.forEach(this::removeAssignmentCandidate);
    exhaustedLeft.forEach(leftNodes::remove);
    exhaustedRight.forEach(rightNodes::remove);
  }

  private static boolean failsForMissingNode(MissingNodePolicy policy, NodeSelection<?> selection) {
    return policy == MissingNodePolicy.FAIL
        || (policy == MissingNodePolicy.FAIL_IF_EXPLICIT && !selection.isAll());
  }

  // Always acquire left nodes first, then right nodes; sort by registration order within each side.
  // Mutations take the shared graph lock after any participant locks.
  // A GLOBAL_LOCK capture uses the exclusive graph lock alone.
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
      ID id,
      NodeRegistry<ID, T> registry,
      BiConsumer<ID, Consumer<AssignmentCandidate<LID, RID, CID>>> forEachIncident,
      NodeDeletionOptions options) {
    var target = registry.nodes.get(id);
    if (target == null) throw registry.unknown(id);
    List<AssignmentCandidate<LID, RID, CID>> referencingAssignmentCandidates;
    target.lock.lock();
    try {
      if (registry.nodes.get(id) != target) throw registry.unknown(id);
      if (target.deleting) throw registry.deleting(id);
      if (target.reservedCapacity != 0)
        throw new ReservationConflictException("Reserved " + registry.name + " node: " + id);
      referencingAssignmentCandidates = referencingAssignmentCandidates(id, forEachIncident);
      if (!referencingAssignmentCandidates.isEmpty()
          && !options.isDeleteReferencingAssignmentCandidates())
        throw new NodeReferencedException(
            registry.name,
            id,
            referencingAssignmentCandidates.stream().map(AssignmentCandidate::id).toList());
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
      if (!referencingAssignmentCandidates(id, forEachIncident).isEmpty())
        throw new IllegalStateException("Referenced " + registry.name + " node: " + id);
      write(() -> registry.remove(id));
    } finally {
      target.lock.unlock();
    }
  }

  private <ID> List<AssignmentCandidate<LID, RID, CID>> referencingAssignmentCandidates(
      ID id, BiConsumer<ID, Consumer<AssignmentCandidate<LID, RID, CID>>> forEachIncident) {
    var candidates = new ArrayList<AssignmentCandidate<LID, RID, CID>>();
    forEachIncident.accept(
        id,
        candidate -> {
          if (assignmentCandidates.get(candidate.id()) == candidate) candidates.add(candidate);
        });
    return candidates;
  }

  private void write(Runnable action) {
    this.lock.readLock().lock();
    try {
      action.run();
    } finally {
      this.lock.readLock().unlock();
    }
  }

  static void validateMinParticipations(int capacity, int minParticipations) {
    if (minParticipations > capacity) {
      throw new IllegalArgumentException("Minimum participations must not exceed node capacity");
    }
  }

  static final class Node<T> {
    private final ReentrantLock lock = new ReentrantLock();
    private final long lockOrder;
    private T value;
    private boolean deleting;
    private int capacity;
    private int reservedCapacity;
    private final long priority;
    private final int minParticipations;

    Node(T value, NodeOptions options, long lockOrder) {
      this.value = value;
      this.lockOrder = lockOrder;
      capacity = options.getCapacity();
      priority = options.getPriority();
      minParticipations = options.getMinParticipations();
      validateMinParticipations(capacity, minParticipations);
    }

    MatchSnapshot.NodeValue<T> snapshot() {
      return new MatchSnapshot.NodeValue<>(
          value, capacity - reservedCapacity, priority, minParticipations, this);
    }
  }

  private final class NodeRegistry<ID extends Comparable<? super ID>, T> {
    private final String name;
    private final DeepCloneFunction<T> copy;
    private final ConcurrentHashMap<ID, Node<T>> nodes = new ConcurrentHashMap<>();
    private final AtomicLong nextLockOrder = new AtomicLong();
    private final NodeIndexes<ID, T> indexes = new NodeIndexes<>();

    NodeRegistry(String name, DeepCloneFunction<T> copy) {
      this.name = name;
      this.copy = Objects.requireNonNull(copy);
    }

    <K> void createIndex(
        String name, Function<? super T, ? extends K> extractor, Comparator<? super K> order) {
      var graphLock = MatchingEngine.this.lock.writeLock();
      graphLock.lock();
      try {
        indexes.create(name, extractor, order, nodes, node -> node.value);
      } finally {
        graphLock.unlock();
      }
    }

    void add(ID id, T value, NodeOptions options) {
      var node =
          new Node<>(
              Objects.requireNonNull(copy.deepClone(Objects.requireNonNull(value))),
              options,
              nextLockOrder.getAndIncrement());
      MatchingEngine.this.write(
          () ->
              indexes.putNode(
                  id,
                  node.value,
                  () -> {
                    if (nodes.putIfAbsent(id, node) != null)
                      throw new IllegalArgumentException("Duplicate " + name + " node: " + id);
                  }));
    }

    void update(ID id, T value) {
      T replacement = Objects.requireNonNull(copy.deepClone(Objects.requireNonNull(value)));
      mutate(id, node -> indexes.putNode(id, replacement, () -> node.value = replacement));
    }

    void remove(ID id) {
      indexes.removeNode(id, () -> nodes.remove(id));
    }

    boolean lockNodes(Set<ID> ids, List<ReentrantLock> held, boolean allowDeleting) {
      var participants = new ArrayList<Map.Entry<ID, Node<T>>>(ids.size());
      for (ID id : ids) {
        var node = nodes.get(id);
        if (node == null) return false;
        participants.add(Map.entry(id, node));
      }
      participants.sort(Comparator.comparingLong(entry -> entry.getValue().lockOrder));
      for (var participant : participants) {
        var node = participant.getValue();
        node.lock.lock();
        held.add(node.lock);
        if (nodes.get(participant.getKey()) != node) return false;
        if (!allowDeleting && node.deleting) throw deleting(participant.getKey());
      }
      return true;
    }

    void mutate(ID id, Consumer<Node<T>> action) {
      var node = nodes.get(id);
      if (node == null) throw unknown(id);
      node.lock.lock();
      try {
        MatchingEngine.this.write(
            () -> {
              if (nodes.get(id) != node) throw unknown(id);
              action.accept(node);
            });
      } finally {
        node.lock.unlock();
      }
    }

    void mutateCapacity(ID id, IntUnaryOperator change, Runnable deleteExhausted) {
      mutate(
          id,
          node -> {
            if (node.deleting) throw deleting(id);
            int previous = node.capacity;
            int capacity = change.applyAsInt(previous);
            if (capacity < 0) {
              throw new InsufficientNodeCapacityException(name, id, previous, previous - capacity);
            }
            if (capacity < node.reservedCapacity)
              throw new ReservationConflictException(
                  "Capacity below reserved units for " + name + " node: " + id);
            node.capacity = capacity;
            if (previous > 0
                && capacity == 0
                && exhaustedNodePolicy == ExhaustedNodePolicy.DELETE) {
              deleteExhausted.run();
            }
          });
    }

    boolean rejectsCapacityChange(
        Map<ID, MatchSnapshot.NodeValue<T>> captured,
        Map<ID, Integer> units,
        CapacityChange change) {
      for (var entry : units.entrySet()) {
        var node = nodes.get(entry.getKey());
        if (node.deleting || node != captured.get(entry.getKey()).original()) return true;
        int available =
            switch (change) {
              case RESERVE, CONSUME -> node.capacity - node.reservedCapacity;
              case RELEASE, CONSUME_RESERVED -> node.reservedCapacity;
            };
        if (entry.getValue() > available) return true;
      }
      return false;
    }

    void changeCapacity(Map<ID, Integer> units, CapacityChange change) {
      units.forEach(
          (id, count) -> {
            var node = nodes.get(id);
            switch (change) {
              case RESERVE -> node.reservedCapacity += count;
              case RELEASE -> node.reservedCapacity -= count;
              case CONSUME -> node.capacity -= count;
              case CONSUME_RESERVED -> {
                node.reservedCapacity -= count;
                node.capacity -= count;
              }
            }
          });
    }

    Set<ID> exhaustedIds(Set<ID> changedIds) {
      var exhausted = new HashSet<ID>();
      for (ID id : changedIds) {
        var node = nodes.get(id);
        if (node.capacity == 0 && node.reservedCapacity == 0) exhausted.add(id);
      }
      return exhausted;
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
            result.put(id, node.snapshot());
            continue;
          }
          node.lock.lock();
          try {
            if (nodes.get(id) == node) {
              result.put(id, node.snapshot());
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

    void cloneCapturedValues(Map<ID, MatchSnapshot.NodeValue<T>> captured) {
      captured.replaceAll(
          (id, node) ->
              new MatchSnapshot.NodeValue<>(
                  Objects.requireNonNull(copy.deepClone(node.value())),
                  node.capacity(),
                  node.priority(),
                  node.minParticipations(),
                  node.original()));
    }

    NodeDeletionInProgressException deleting(ID id) {
      return new NodeDeletionInProgressException(name, id);
    }

    NodeNotFoundException unknown(ID id) {
      return new NodeNotFoundException(name, id);
    }
  }
}
