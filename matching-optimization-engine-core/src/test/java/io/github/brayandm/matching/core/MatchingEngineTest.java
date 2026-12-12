package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.exceptions.AssignmentCandidateNotFoundException;
import io.github.brayandm.matching.core.exceptions.NodeNotFoundException;
import io.github.brayandm.matching.core.exceptions.NodeReferencedException;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.MissingNodePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatchingEngineTest {
  @ParameterizedTest
  @EnumSource(SnapshotLockPolicy.class)
  void captureOwnsValuesOptionsAndGroupMembership(SnapshotLockPolicy mode) {
    var engine =
        new MatchingEngine<Integer, List<String>, Integer, String, String>(ArrayList::new, v -> v);
    var value = new ArrayList<>(List.of("available"));
    var options = new NodeOptions().setCapacity(2).setPriority(5);
    engine.addLeftNode(1, value, options);
    value.clear();
    options.setCapacity(0);
    engine.addRightNode(1, "one", options);
    engine.addRightNode(2, "two", options);
    var group = new AssignmentCandidate<>("group", Set.of(1), Set.of(1, 2), 4);
    engine.addAssignmentCandidate(group);
    assertThrows(IllegalArgumentException.class, () -> engine.addAssignmentCandidate(group));
    assertThrows(IllegalArgumentException.class, () -> engine.addLeftNode(1, value, options));
    var referenced = assertThrows(NodeReferencedException.class, () -> engine.deleteRightNode(2));
    assertEquals("right", referenced.side());
    assertEquals(2, referenced.nodeId());
    assertEquals(List.of("group"), referenced.assignmentCandidateIds());
    try (var prepared =
        engine.createMatchingSession(
            MatchingEngineTest.<Integer, Integer>manualOptions().setSnapshotMode(mode))) {
      engine.updateLeftNode(1, List.of("busy"));
      engine.updateRightNode(1, "changed");
      engine.deleteAssignmentCandidate("group");
      engine.deleteRightNode(2);
      var missing = assertThrows(NodeNotFoundException.class, () -> engine.deleteRightNode(2));
      assertEquals("right", missing.side());
      assertEquals(2, missing.nodeId());
      engine.deleteLeftNode(1);
      assertEquals(List.of("available"), prepared.snapshot().left().get(1).value());
      assertEquals(2, prepared.snapshot().left().get(1).capacity());
      assertEquals(5, prepared.snapshot().left().get(1).priority());
      assertEquals("one", prepared.snapshot().right().get(1).value());
      var capturedGroup = prepared.snapshot().assignmentCandidates().get("group");
      assertEquals(group.id(), capturedGroup.id());
      assertEquals(group.leftIds(), capturedGroup.leftIds());
      assertEquals(group.rightIds(), capturedGroup.rightIds());
      assertEquals(group.cost(), capturedGroup.cost());
      prepared.addLeftNodeFilter(v -> !v.isEmpty()).addRightNodeFilter("one"::equals);
      assertTrue(prepared.snapshot().assignmentCandidates().isEmpty());
      assertEquals(Set.of(1), prepared.snapshot().right().keySet());
    }
    try (var fresh = engine.createMatchingSession(manualOptions())) {
      assertTrue(fresh.snapshot().left().isEmpty());
    }
  }

  @ParameterizedTest
  @EnumSource(SnapshotLockPolicy.class)
  void updatingAssignmentCandidateCostPreservesPreparedSnapshots(SnapshotLockPolicy mode) {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    var original = new AssignmentCandidate<>("pair", Set.of(1), Set.of(2), 4);
    engine.addAssignmentCandidate(original);
    var options = MatchingEngineTest.<Integer, Integer>manualOptions().setSnapshotMode(mode);

    try (var previous = engine.createMatchingSession(options)) {
      engine.updateAssignmentCandidateCost("pair", -3);
      try (var current = engine.createMatchingSession(options)) {
        var before = previous.snapshot();
        var after = current.snapshot();

        assertEquals(4, original.cost());
        assertEquals(4, before.assignmentCandidates().get("pair").cost());
        var updated = after.assignmentCandidates().get("pair");
        assertEquals(original.id(), updated.id());
        assertEquals(original.leftIds(), updated.leftIds());
        assertEquals(original.rightIds(), updated.rightIds());
        assertEquals(-3, updated.cost());
      }
    }
    var missing =
        assertThrows(
            AssignmentCandidateNotFoundException.class,
            () -> engine.updateAssignmentCandidateCost("missing", 0));
    assertEquals("missing", missing.assignmentCandidateId());
  }

  @Test
  void validatesMinimumParticipationsWhenAddingSharedAndLocalNodes() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    var options = new NodeOptions().setMinParticipations(2);
    assertThrows(IllegalArgumentException.class, () -> options.setMinParticipations(-1));
    assertThrows(IllegalArgumentException.class, () -> engine.addLeftNode(1, "worker", options));

    try (var session = engine.createMatchingSession(manualOptions())) {
      assertThrows(IllegalArgumentException.class, () -> session.addRightNode(10, "job", options));
      session.addRightNode(10, "job", options.setCapacity(2));
      assertEquals(2, session.snapshot().right().get(10).minParticipations());
    }
    engine.addLeftNode(1, "worker", options);
    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(2, session.snapshot().left().get(1).minParticipations());
    }
  }

  @Test
  void matchingSessionFiltersAndGeneratesInCallOrder() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "keep", new NodeOptions());
    engine.addLeftNode(2, "drop", new NodeOptions());
    engine.addRightNode(10, "job", new NodeOptions());
    var options =
        new PairAssignmentCandidateOptions<Integer, String, Integer, String, String>()
            .setPairNodeCost((left, right) -> left.length() + right.length())
            .setAssignmentCandidateId((left, right) -> left + ":" + right);

    try (var run = engine.createMatchingSession(manualOptions())) {
      run.generatePairAssignmentCandidates(options);
      assertEquals(Set.of("1:10", "2:10"), run.snapshot().assignmentCandidates().keySet());
      run.addLeftNodeFilter("keep"::equals);
      assertEquals(Set.of("1:10"), run.snapshot().assignmentCandidates().keySet());
      assertEquals(7, run.snapshot().assignmentCandidates().get("1:10").cost());
      assertThrows(
          IllegalArgumentException.class, () -> run.generatePairAssignmentCandidates(options));
      assertEquals(Set.of("1:10"), run.snapshot().assignmentCandidates().keySet());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              run.addAssignmentCandidate(
                  new AssignmentCandidate<>("outside", Set.of(2), Set.of(10), 0)));

      run.addAssignmentCandidateFilter(assignmentCandidate -> false)
          .generatePairAssignmentCandidates(options)
          .addAssignmentCandidate(new AssignmentCandidate<>("explicit", Set.of(1), Set.of(10), 0));
      assertEquals(Set.of("1:10", "explicit"), run.snapshot().assignmentCandidates().keySet());
    }
    try (var fresh = engine.createMatchingSession(manualOptions())) {
      assertTrue(fresh.snapshot().assignmentCandidates().isEmpty());
    }
  }

  @Test
  void addingCandidatesInBulkValidatesTheEntireBatchBeforeAddingAny() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "worker", new NodeOptions());
    engine.addRightNode(10, "job", new NodeOptions());
    engine.addPairNode("registered", 1, 10);
    var first = AssignmentCandidate.pair("first", 1, 10, 4);
    var group = new AssignmentCandidate<>("group", Set.of(1), Set.of(10, 11));

    try (var session = engine.createMatchingSession(manualOptions())) {
      session.addAssignmentCandidateIdFilter(id -> false);
      assertThrows(
          IllegalArgumentException.class,
          () -> session.addAssignmentCandidates(List.of(first, group)));
      assertThrows(
          IllegalArgumentException.class,
          () -> session.addAssignmentCandidates(List.of(first, first)));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              session.addAssignmentCandidates(
                  List.of(first, AssignmentCandidate.pair("registered", 1, 10))));
      assertTrue(session.snapshot().assignmentCandidates().isEmpty());

      session.addRightNode(11, "local job", new NodeOptions());
      session.addAssignmentCandidates(List.of(first, group));
      first.setCost(99);
      assertEquals(Set.of("first", "group"), session.snapshot().assignmentCandidates().keySet());
      assertEquals(4, session.snapshot().assignmentCandidates().get("first").cost());
      assertEquals(
          Set.of(10, 11),
          session
              .createResult(List.of("group"))
              .selectedAssignmentCandidates()
              .getFirst()
              .rightIds());
    }
    try (var fresh = engine.createMatchingSession(manualOptions())) {
      assertEquals(Set.of("registered"), fresh.snapshot().assignmentCandidates().keySet());
    }
  }

  @Test
  void pairGenerationAppliesBothNodeFiltersAndThePairFilter() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "keep", new NodeOptions());
    engine.addLeftNode(2, "skip", new NodeOptions());
    engine.addRightNode(10, "keep", new NodeOptions());
    engine.addRightNode(20, "other", new NodeOptions());
    engine.addRightNode(30, "skip", new NodeOptions());
    var options =
        new PairAssignmentCandidateOptions<Integer, String, Integer, String, String>()
            .setLeftNodeFilter(value -> !value.equals("skip"))
            .setRightNodeFilter(value -> !value.equals("skip"))
            .setPairNodeFilter((left, right) -> !right.equals("other"))
            .setAssignmentCandidateId((left, right) -> left + ":" + right);
    try (var session = engine.createMatchingSession(manualOptions())) {
      session.generatePairAssignmentCandidates(options);
      assertEquals(Set.of("1:10"), session.snapshot().assignmentCandidates().keySet());
    }
  }

  @Test
  void matchingSessionSerializesFilteringAndSnapshotReads() throws Exception {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    var filterEntered = new CountDownLatch(1);
    var releaseFilter = new CountDownLatch(1);
    var readStarted = new CountDownLatch(1);

    try (var match = engine.createMatchingSession(manualOptions());
        var threads = Executors.newFixedThreadPool(2)) {
      var filtering =
          threads.submit(
              () ->
                  match.addLeftNodeFilter(
                      value -> {
                        filterEntered.countDown();
                        try {
                          assertTrue(releaseFilter.await(10, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                          throw new AssertionError(e);
                        }
                        return false;
                      }));
      try {
        assertTrue(filterEntered.await(5, TimeUnit.SECONDS));
        var reading =
            threads.submit(
                () -> {
                  readStarted.countDown();
                  return match.snapshot();
                });
        assertTrue(readStarted.await(5, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> reading.get(100, TimeUnit.MILLISECONDS));
        releaseFilter.countDown();
        assertTrue(reading.get(5, TimeUnit.SECONDS).left().isEmpty());
        filtering.get(5, TimeUnit.SECONDS);
      } finally {
        releaseFilter.countDown();
      }
    }
  }

  @Test
  void candidateOptionsAreCopiedAndBothPairPathsDefaultToZeroCost() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    engine.addPairNode("plain", 1, 2);
    var options = new AssignmentCandidateOptions().setCost(-4).setMaxUses(3);
    engine.addPairNode("configured", 1, 2, options);
    options.setCost(7).setMaxUses(1);
    assertThrows(IllegalArgumentException.class, () -> options.setMaxUses(0));

    try (var session = engine.createMatchingSession(manualOptions())) {
      session.generatePairAssignmentCandidates(
          new PairAssignmentCandidateOptions<Integer, String, Integer, String, String>()
              .setAssignmentCandidateId((left, right) -> "generated")
              .setPairMaxUses((left, right) -> 2));
      var candidates = session.snapshot().assignmentCandidates();
      assertEquals(0, candidates.get("plain").cost());
      assertEquals(1, candidates.get("plain").maxUses());
      assertEquals(-4, candidates.get("configured").cost());
      assertEquals(3, candidates.get("configured").maxUses());
      assertEquals(0, candidates.get("generated").cost());
      assertEquals(2, candidates.get("generated").maxUses());
    }
  }

  @Test
  void addsPairNodesToTheEngineOrOnlyToTheCurrentSession() {
    var engine = new MatchingEngine<Integer, String, Long, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(10L, "right", new NodeOptions());
    assertThrows(IllegalArgumentException.class, () -> engine.addPairNode("missing", 1, 99L, 0));
    engine.addPairNode("registered", 1, 10L, 25);

    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(session, session.addPairNode("local", 1, 10L, -5));
      assertThrows(IllegalArgumentException.class, () -> session.addPairNode("missing", 1, 99L, 0));
      var pairs = session.snapshot().assignmentCandidates();
      assertEquals(Set.of("registered", "local"), pairs.keySet());
      assertEquals(Set.of(1), pairs.get("local").leftIds());
      assertEquals(Set.of(10L), pairs.get("local").rightIds());
      assertEquals(-5, pairs.get("local").cost());
    }

    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(Set.of("registered"), session.snapshot().assignmentCandidates().keySet());
    }
  }

  @Test
  void validatesSelectionAndAssignmentCandidateParticipants() {
    var engine = new MatchingEngine<Integer, String, Long, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1L, "right", new NodeOptions());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            engine.addAssignmentCandidate(
                new AssignmentCandidate<>("missing", Set.of(1), Set.of(2L), 0)));
    engine.addAssignmentCandidate(new AssignmentCandidate<>("ok", Set.of(1), Set.of(1L), 0));
    var opts =
        MatchingEngineTest.<Integer, Long>manualOptions()
            .setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy.EXCLUDE);
    try (var session = engine.createMatchingSession(opts)) {
      assertTrue(session.snapshot().assignmentCandidates().isEmpty());
    }
    opts.setLeftNodeSelection(NodeSelection.only(Set.of()));
    try (var session = engine.createMatchingSession(opts)) {
      assertTrue(session.snapshot().left().isEmpty());
    }
    opts.setLeftNodeSelection(NodeSelection.only(Set.of(9)));
    assertThrows(
        NodeNotFoundException.class,
        () -> {
          try (var session = engine.createMatchingSession(opts)) {
            throw new AssertionError("Unexpected session: " + session);
          }
        });
  }

  @ParameterizedTest
  @EnumSource(SnapshotLockPolicy.class)
  void ignoreSkipsMissingExplicitIdsOnBothSides(SnapshotLockPolicy mode) {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(2, "right", new NodeOptions());
    var options =
        MatchingEngineTest.<Integer, Integer>manualOptions()
            .setSnapshotMode(mode)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1, 3)))
            .setRightNodeSelection(NodeSelection.only(Set.of(2, 4)))
            .setMissingNodePolicy(MissingNodePolicy.IGNORE);

    try (var session = engine.createMatchingSession(options)) {
      assertEquals(Set.of(1), session.snapshot().left().keySet());
      assertEquals(Set.of(2), session.snapshot().right().keySet());
    }
  }

  @ParameterizedTest
  @EnumSource(MissingNodePolicy.class)
  void allNodeSelectionsFreezeBothSidesBeforeCopying(MissingNodePolicy policy) throws Exception {
    var capturing = new AtomicBoolean();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            value -> {
              if (capturing.get()) {
                entered.countDown();
                try {
                  assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
              }
              return value;
            },
            v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1, "deleted", new NodeOptions());
    engine.addRightNode(2, "kept", new NodeOptions());
    var options =
        MatchingEngineTest.<Integer, Integer>manualOptions()
            .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
            .setMissingNodePolicy(policy);
    capturing.set(true);

    try (var threads = Executors.newFixedThreadPool(2)) {
      var prepared =
          threads.submit(
              () -> {
                try (var session = engine.createMatchingSession(options)) {
                  return session.snapshot();
                }
              });
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        threads
            .submit(
                () -> {
                  engine.deleteRightNode(1);
                  engine.addRightNode(3, "added", new NodeOptions());
                })
            .get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      assertEquals(Set.of(1, 2), prepared.get(5, TimeUnit.SECONDS).right().keySet());
    }
  }

  @Test
  void insertsOnTheSameSideCanProceedConcurrently() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var firstHash = new AtomicBoolean(true);
    class NodeId implements Comparable<NodeId> {
      private final int value;

      NodeId(int value) {
        this.value = value;
      }

      @Override
      public int compareTo(NodeId other) {
        return Integer.compare(value, other.value);
      }

      @Override
      public boolean equals(Object other) {
        return other instanceof NodeId id && value == id.value;
      }

      @Override
      public int hashCode() {
        if (value == 1 && firstHash.getAndSet(false)) {
          entered.countDown();
          try {
            assertTrue(release.await(10, TimeUnit.SECONDS));
          } catch (InterruptedException e) {
            throw new AssertionError(e);
          }
        }
        return value;
      }
    }

    var engine = new MatchingEngine<NodeId, String, Integer, String, String>(v -> v, v -> v);
    var first = new NodeId(1);
    var second = new NodeId(2);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var insertion = threads.submit(() -> engine.addLeftNode(first, "first", new NodeOptions()));
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        threads
            .submit(() -> engine.addLeftNode(second, "second", new NodeOptions()))
            .get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      insertion.get(5, TimeUnit.SECONDS);
    }
    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(Set.of(first, second), session.snapshot().left().keySet());
    }
  }

  @ParameterizedTest
  @EnumSource(SnapshotLockPolicy.class)
  void writerCanProceedDuringCloningWhileSnapshotKeepsCapturedValues(SnapshotLockPolicy mode)
      throws Exception {
    var capturing = new AtomicBoolean();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            value -> {
              if (capturing.get()) {
                entered.countDown();
                try {
                  if (!release.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("capture timed out");
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
              }
              return value;
            },
            v -> v);
    engine.addLeftNode(1, "old", new NodeOptions());
    engine.addRightNode(2, "old", new NodeOptions());
    capturing.set(true);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var snapshot =
          threads.submit(
              () -> {
                try (var session =
                    engine.createMatchingSession(
                        MatchingEngineTest.<Integer, Integer>manualOptions()
                            .setSnapshotMode(mode))) {
                  return session.snapshot();
                }
              });
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        threads.submit(() -> engine.setLeftNodeCapacity(1, 2)).get(5, TimeUnit.SECONDS);
        threads.submit(() -> engine.updateRightNode(2, "new")).get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      var captured = snapshot.get(5, TimeUnit.SECONDS);
      assertEquals(1, captured.left().get(1).capacity());
      assertEquals("old", captured.right().get(2).value());
    }
  }

  private static <LID, RID> MatchPreparationOptions<LID, RID> manualOptions() {
    return new MatchPreparationOptions<LID, RID>()
        .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
  }

  @Test
  void concurrentManualClaimsCannotConsumeMoreThanSharedNodeCapacity() throws Exception {
    int claimants = 16;
    int capacity = 3;
    var engine = new MatchingEngine<Integer, Integer, Integer, Integer, Integer>(v -> v, v -> v);
    engine.addLeftNode(0, 0, new NodeOptions().setCapacity(capacity));
    for (int id = 0; id < claimants; id++) {
      engine.addRightNode(id, id, new NodeOptions());
      engine.addPairNode(id, 0, id);
    }

    var prepared = new CountDownLatch(claimants);
    var claim = new CountDownLatch(1);
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var claims = new ArrayList<Future<Boolean>>();
      for (int id = 0; id < claimants; id++) {
        int candidate = id;
        claims.add(
            threads.submit(
                () -> {
                  try (var session = engine.createMatchingSession(manualOptions());
                      var result = session.createResult(List.of(candidate))) {
                    prepared.countDown();
                    assertTrue(claim.await(10, TimeUnit.SECONDS));
                    return result.consume();
                  }
                }));
      }

      try {
        assertTrue(prepared.await(10, TimeUnit.SECONDS));
      } finally {
        claim.countDown();
      }
      var claimed = new HashSet<Integer>();
      for (int id = 0; id < claimants; id++) {
        if (claims.get(id).get(10, TimeUnit.SECONDS)) {
          claimed.add(id);
        }
      }
      assertEquals(capacity, claimed.size());
      try (var session = engine.createMatchingSession(manualOptions())) {
        var snapshot = session.snapshot();
        assertTrue(snapshot.left().isEmpty());
        assertEquals(claimants - capacity, snapshot.right().size());
        for (int id = 0; id < claimants; id++) {
          assertEquals(!claimed.contains(id), snapshot.right().containsKey(id));
        }
      }
    }
  }

  @Test
  void consumingSeveralNodesDoesNotUseTheIdsNaturalOrder() {
    record NodeId(int value) implements Comparable<NodeId> {
      @Override
      @SuppressWarnings("NullableProblems")
      public int compareTo(NodeId other) {
        throw new AssertionError("Participant locks must not compare IDs");
      }
    }

    var engine = new MatchingEngine<NodeId, String, Integer, String, String>(v -> v, v -> v);
    var first = new NodeId(1);
    var second = new NodeId(2);
    engine.addLeftNode(first, "first", new NodeOptions());
    engine.addLeftNode(second, "second", new NodeOptions());
    engine.addRightNode(1, "right", new NodeOptions());
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("group", Set.of(first, second), Set.of(1), 0));

    try (var session = engine.createMatchingSession(manualOptions());
        var result = session.createResult(List.of("group"))) {
      assertTrue(result.consume());
    }
  }
}
