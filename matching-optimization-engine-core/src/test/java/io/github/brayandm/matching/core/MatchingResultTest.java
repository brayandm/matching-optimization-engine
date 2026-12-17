package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.exceptions.CapacityReservationException;
import io.github.brayandm.matching.core.exceptions.InsufficientNodeCapacityException;
import io.github.brayandm.matching.core.exceptions.ReservationConflictException;
import io.github.brayandm.matching.core.options.AssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchingEngineOptions;
import io.github.brayandm.matching.core.options.NodeDeletionOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.policies.ExhaustedNodePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatchingResultTest {
  @Test
  void summaryIncludesGroupUsesAndUnassignedNodesFromTheFinalSessionScope() {
    var engine = engine(3);
    engine.addRightNodeCapacity(1, 1);
    engine.addRightNode(4, "no capacity", new NodeOptions().setCapacity(0));
    MatchingResult<Integer, Integer, String> result;
    try (var session = engine.createMatchingSession(manualOptions())) {
      session.addRightNodeIdFilter(id -> id != 2);
      session.addLeftNode(2, "local worker", new NodeOptions().setCapacity(2));
      session.addRightNode(3, "unassigned job", new NodeOptions());
      session.addAssignmentCandidate(
          new AssignmentCandidate<>(
              "group", Set.of(1, 2), Set.of(1), new AssignmentCandidateOptions().setMaxUses(2)));

      result = session.createResult(Map.of("group", 2));
      assertEquals(Map.of("group", 2), result.pendingAssignmentCounts());
    }

    engine.addLeftNodeCapacity(1, 5);
    var summary = result.summary();
    var worker = summary.leftNodes().get(1);
    assertEquals(3, worker.capturedCapacity());
    assertEquals(2, worker.assignedCapacity());
    assertEquals(1, worker.unusedCapacity());
    assertEquals(Map.of(result.selectedAssignmentCandidates().getFirst(), 2), worker.assignments());
    assertEquals(0, summary.leftNodes().get(2).unusedCapacity());
    assertEquals(2, summary.rightNodes().get(1).assignedCapacity());
    assertEquals(0, summary.rightNodes().get(4).capturedCapacity());
    assertEquals(Set.of(1, 3, 4), summary.rightNodes().keySet());
    assertEquals(Set.of(3, 4), summary.unassignedRightIds());
    assertTrue(summary.unassignedLeftIds().isEmpty());
    assertTrue(result.pendingAssignmentCounts().isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> summary.leftNodes().clear());
    assertThrows(UnsupportedOperationException.class, () -> worker.assignments().clear());
  }

  @Test
  void competingManualResultsCannotConsumeTheSameEdgeUseWithSpareNodeCapacity() throws Exception {
    var engine = engine(3);
    engine.addRightNodeCapacity(1, 2);
    var start = new CountDownLatch(1);
    try (var first = engine.createMatchingSession(manualOptions());
        var second = engine.createMatchingSession(manualOptions());
        var threads = Executors.newFixedThreadPool(2)) {
      var firstResult = first.createResult(List.of("first"));
      var secondResult = second.createResult(List.of("first"));
      var firstConsume =
          threads.submit(
              () -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return firstResult.consume("first");
              });
      var secondConsume =
          threads.submit(
              () -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return secondResult.consume("first");
              });
      start.countDown();
      assertEquals(!firstConsume.get(5, TimeUnit.SECONDS), secondConsume.get(5, TimeUnit.SECONDS));
    }

    try (var next = engine.createMatchingSession(manualOptions())) {
      assertEquals(0, next.snapshot().assignmentCandidates().get("first").availableUses());
      assertEquals(2, next.snapshot().left().get(1).capacity());
      assertEquals(2, next.snapshot().right().get(1).capacity());
    }
  }

  @Test
  void explicitlyConsumingAnEntirelyLocalPairLeavesTheEngineUnchanged() {
    var engine = engine(3);
    try (var session = engine.createMatchingSession(manualOptions())) {
      session.addLeftNode(2, "local left", new NodeOptions().setCapacity(2));
      session.addRightNode(3, "local right", new NodeOptions().setCapacity(2));
      session.addPairNode("local", 2, 3, new AssignmentCandidateOptions().setMaxUses(2));

      var result = session.createResult(Map.of("local", 2));
      assertTrue(result.consume("local"));
      assertFalse(result.consume("local"));
    }

    try (var next = engine.createMatchingSession(manualOptions())) {
      assertEquals(Set.of(1), next.snapshot().left().keySet());
      assertEquals(Set.of(1, 2), next.snapshot().right().keySet());
      assertEquals(Set.of("first", "second"), next.snapshot().assignmentCandidates().keySet());
      assertEquals(3, next.snapshot().left().get(1).capacity());
    }
  }

  @Test
  void sharedEdgeReservationsAreReleasedOrConsumedWithTheSelectedCounts() {
    var engine = engine(4);
    engine.addRightNodeCapacity(1, 3);
    engine.addPairNode(
        "repeatable", 1, 1, new AssignmentCandidateOptions().setCost(10).setMaxUses(3));
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);

    try (var session = engine.createMatchingSession(options)) {
      var result = session.createResult(Map.of("repeatable", 2));
      assertEquals(Map.of("repeatable", 2), result.selectedAssignmentCounts());
      try (var observer = engine.createMatchingSession(manualOptions())) {
        var captured = observer.snapshot().assignmentCandidates().get("repeatable");
        assertEquals(3, captured.maxUses());
        assertEquals(1, captured.availableUses());
      }
      assertThrows(
          IllegalStateException.class, () -> engine.deleteAssignmentCandidate("repeatable"));
    }

    try (var session = engine.createMatchingSession(options)) {
      assertEquals(3, session.snapshot().assignmentCandidates().get("repeatable").availableUses());
      assertTrue(session.createResult(Map.of("repeatable", 2)).consume("repeatable"));
    }
    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(2, session.snapshot().left().get(1).capacity());
      assertEquals(2, session.snapshot().right().get(1).capacity());
      assertEquals(1, session.snapshot().assignmentCandidates().get("repeatable").maxUses());
      assertEquals(1, session.snapshot().assignmentCandidates().get("repeatable").availableUses());
    }
  }

  @Test
  void losingAnEdgeReservationReleasesTheLosingSessionsNodeReservations() {
    var engine = engine(2);
    engine.addRightNodeCapacity(1, 1);
    engine.addPairNode("contended", 1, 1, new AssignmentCandidateOptions().setMaxUses(2));
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);

    try (var first = engine.createMatchingSession(options)) {
      engine.addLeftNodeCapacity(1, 2);
      engine.addRightNodeCapacity(1, 2);
      try (var second = engine.createMatchingSession(options)) {
        first.createResult(Map.of("contended", 2));
        assertThrows(
            CapacityReservationException.class, () -> second.createResult(Map.of("contended", 2)));
        assertThrows(IllegalStateException.class, () -> second.createResult(List.of()));
        try (var available = engine.createMatchingSession(manualOptions())) {
          assertEquals(2, available.snapshot().left().get(1).capacity());
          assertEquals(2, available.snapshot().right().get(1).capacity());
          assertEquals(
              0, available.snapshot().assignmentCandidates().get("contended").availableUses());
        }
      }
    }
  }

  @Test
  void localNodesAndEdgesValidateTheirLimitsButOnlySharedNodesAreConsumed() {
    var engine = engine(3);
    engine.addRightNodeCapacity(1, 2);
    try (var session = engine.createMatchingSession()) {
      session.addLeftNodeIdFilter(id -> false);
      assertThrows(
          IllegalArgumentException.class,
          () -> session.addLeftNode(1, "duplicate", new NodeOptions()));
      session.addRightNodeIdFilter(id -> id == 1);
      session.addLeftNode(2, "local", new NodeOptions().setCapacity(2));
      session.addRightNode(3, "local right", new NodeOptions().setCapacity(2));
      session.addPairNode("mixed", 2, 1, new AssignmentCandidateOptions().setMaxUses(3));
      session.addPairNode("local", 2, 3);
      session.addAssignmentCandidateIdFilter(id -> !id.equals("local"));
      assertThrows(IllegalArgumentException.class, () -> session.createResult(Map.of("local", 1)));
      assertThrows(IllegalArgumentException.class, () -> session.createResult(Map.of("mixed", 4)));
      assertThrows(IllegalArgumentException.class, () -> session.createResult(Map.of("mixed", 3)));
      assertEquals(
          Map.of("mixed", 2), session.createResult(Map.of("mixed", 2)).selectedAssignmentCounts());
    }
    try (var next = engine.createMatchingSession(manualOptions())) {
      assertEquals(Set.of(1), next.snapshot().left().keySet());
      assertEquals(Set.of(1, 2), next.snapshot().right().keySet());
      assertEquals(3, next.snapshot().left().get(1).capacity());
      assertEquals(1, next.snapshot().right().get(1).capacity());
      assertEquals(Set.of("first", "second"), next.snapshot().assignmentCandidates().keySet());
      assertEquals(1, next.snapshot().assignmentCandidates().get("first").availableUses());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = NodeConsumptionPolicy.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = "MANUAL_CONSUME")
  void failedAutoReservationLeavesOtherParticipantsUnreserved(NodeConsumptionPolicy policy)
      throws Exception {
    var pauseClone = new AtomicBoolean();
    var captured = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            value -> {
              if (pauseClone.getAndSet(false)) {
                captured.countDown();
                try {
                  assertTrue(resume.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  throw new AssertionError(e);
                }
              }
              return value;
            },
            value -> value,
            new MatchingEngineOptions().setExhaustedNodePolicy(ExhaustedNodePolicy.KEEP));
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1, "right", new NodeOptions());
    pauseClone.set(true);

    try (var threads = Executors.newSingleThreadExecutor()) {
      var options =
          new MatchPreparationOptions<Integer, Integer>().setNodeConsumptionPolicy(policy);
      var preparing = threads.submit(() -> engine.createMatchingSession(options));
      try {
        assertTrue(captured.await(5, TimeUnit.SECONDS));
        engine.subtractRightNodeCapacity(1, 1);
      } finally {
        resume.countDown();
      }
      var failure =
          assertThrows(ExecutionException.class, () -> preparing.get(5, TimeUnit.SECONDS));
      var reservationFailure =
          assertInstanceOf(CapacityReservationException.class, failure.getCause());
      assertEquals("Could not reserve the captured node capacity", reservationFailure.getMessage());
    }

    try (var session = engine.createMatchingSession(manualOptions())) {
      assertEquals(1, session.snapshot().left().get(1).capacity());
      assertEquals(0, session.snapshot().right().get(1).capacity());
    }
  }

  @Test
  void competingResultsCannotPartiallyConsumeTheSameCapacity() throws Exception {
    var engine = engine(1);
    var start = new CountDownLatch(1);
    try (var firstSession = engine.createMatchingSession(manualOptions());
        var secondSession = engine.createMatchingSession(manualOptions());
        var first = firstSession.createResult(List.of("first"));
        var second = secondSession.createResult(List.of("second"));
        var threads = Executors.newFixedThreadPool(2)) {
      var firstConsumption =
          threads.submit(
              () -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return first.consume();
              });
      var secondConsumption =
          threads.submit(
              () -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return second.consume();
              });
      start.countDown();
      boolean wonFirst = firstConsumption.get(5, TimeUnit.SECONDS);
      assertEquals(!wonFirst, secondConsumption.get(5, TimeUnit.SECONDS));

      var snapshot = manualSnapshot(engine);
      assertEquals(0, snapshot.left().get(1).capacity());
      assertEquals(wonFirst ? 0 : 1, snapshot.right().get(1).capacity());
      assertEquals(wonFirst ? 1 : 0, snapshot.right().get(2).capacity());
    }
  }

  @Test
  void reservedResultCanReleaseAndConsumeItemsSharingANode() {
    var engine = engine(2);
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    try (var session = engine.createMatchingSession(options);
        var result = session.createResult(List.of("first", "second"))) {
      assertEquals(
          List.of("first", "second"),
          result.selectedAssignmentCandidates().stream().map(AssignmentCandidate::id).toList());
      assertEquals(0, manualSnapshot(engine).left().get(1).capacity());
      assertThrows(IllegalArgumentException.class, () -> result.consume("unknown"));
      assertThrows(IllegalArgumentException.class, () -> result.release("unknown"));
      var pending = result.pendingAssignmentCounts();
      assertSame(pending, result.pendingAssignmentCounts());
      assertThrows(UnsupportedOperationException.class, pending::clear);
      result.release("first");
      var afterRelease = result.pendingAssignmentCounts();
      assertEquals(Map.of("second", 1), afterRelease);
      assertFalse(result.consume("first"));
      result.release("first");
      assertSame(afterRelease, result.pendingAssignmentCounts());
      assertEquals(1, manualSnapshot(engine).left().get(1).capacity());
      assertTrue(result.consume("second"));
      assertFalse(result.consume("second"));
      assertTrue(result.pendingAssignmentCounts().isEmpty());
      assertEquals(Map.of("second", 1), afterRelease);
      assertEquals(Map.of("first", 1, "second", 1), pending);
    }
    var snapshot = manualSnapshot(engine);
    assertEquals(1, snapshot.left().get(1).capacity());
    assertEquals(1, snapshot.right().get(1).capacity());
    assertEquals(0, snapshot.right().get(2).capacity());
  }

  @Test
  void closingOnlyTheSessionReleasesPendingReservationsOnExceptionalExit() {
    var engine = engine(2);
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    var session = engine.createMatchingSession(options);
    var result = session.createResult(List.of("first", "second"));
    var aborted = new IllegalArgumentException("processing aborted");

    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> {
              try (session) {
                assertTrue(result.consume("first"));
                throw aborted;
              }
            });

    assertEquals(aborted, failure);
    assertEquals(0, failure.getSuppressed().length);
    session.close();
    result.close();
    assertThrows(IllegalStateException.class, result::consume);
    assertThrows(IllegalStateException.class, () -> result.consume("second"));
    assertThrows(IllegalStateException.class, result::release);
    assertThrows(IllegalStateException.class, () -> result.release("second"));
    assertEquals(
        List.of("first", "second"),
        result.selectedAssignmentCandidates().stream().map(AssignmentCandidate::id).toList());

    try (var next = engine.createMatchingSession(manualOptions())) {
      assertEquals(1, next.snapshot().left().get(1).capacity());
      assertEquals(0, next.snapshot().right().get(1).capacity());
      assertEquals(1, next.snapshot().right().get(2).capacity());
    }
  }

  @Test
  void autoConsumeReleasesUnusedUnitsAndClosingAnAbandonedSessionReleasesAll() {
    var engine = engine(2);
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.AUTO_RESERVE_AUTO_CONSUME);
    try (var session = engine.createMatchingSession(options)) {
      assertThrows(IllegalStateException.class, () -> engine.deleteLeftNode(1));
      assertEquals(2, session.snapshot().left().get(1).capacity());
    }
    try (var session = engine.createMatchingSession(options)) {
      var result = session.createResult(List.of("first"));
      assertFalse(result.consume("first"));
      assertTrue(result.pendingAssignmentCounts().isEmpty());
    }
    var snapshot = manualSnapshot(engine);
    assertEquals(1, snapshot.left().get(1).capacity());
    assertEquals(0, snapshot.right().get(1).capacity());
    assertEquals(1, snapshot.right().get(2).capacity());
  }

  @Test
  void staleResultCannotConsumeAReplacementNodeWithTheSameId() {
    var engine = engine(1);
    try (var session = engine.createMatchingSession(manualOptions());
        var result = session.createResult(List.of("first"))) {
      var pending = result.pendingAssignmentCounts();
      engine.deleteRightNode(
          1, new NodeDeletionOptions().setDeleteReferencingAssignmentCandidates(true));
      engine.addRightNode(1, "replacement", new NodeOptions());
      assertFalse(result.consume());
      assertSame(pending, result.pendingAssignmentCounts());
      assertEquals(Map.of("first", 1), pending);
    }
    var snapshot = manualSnapshot(engine);
    assertEquals(1, snapshot.left().get(1).capacity());
    assertEquals(1, snapshot.right().get(1).capacity());
  }

  @Test
  void deletePolicyRemovesExhaustedNodesAndAllTheirReferences() {
    var engine =
        engine(2, new MatchingEngineOptions().setExhaustedNodePolicy(ExhaustedNodePolicy.DELETE));
    engine.addLeftNode(2, "other", new NodeOptions());
    engine.addRightNode(3, "other", new NodeOptions());
    engine.addAssignmentCandidate(new AssignmentCandidate<>("unused", Set.of(1), Set.of(3), 0));
    engine.addAssignmentCandidate(new AssignmentCandidate<>("other", Set.of(2), Set.of(3), 0));
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);

    try (var session = engine.createMatchingSession(options);
        var result = session.createResult(List.of("first", "second"))) {
      assertTrue(result.consume("first"));
      var partial = manualSnapshot(engine);
      assertEquals(Set.of(1, 2), partial.left().keySet());
      assertEquals(0, partial.left().get(1).capacity());
      assertEquals(Set.of(2, 3), partial.right().keySet());

      result.release("second");
      var released = manualSnapshot(engine);
      assertEquals(1, released.left().get(1).capacity());
      assertEquals(1, released.right().get(2).capacity());
    }

    try (var session = engine.createMatchingSession(manualOptions());
        var result = session.createResult(List.of("second"))) {
      assertTrue(result.consume());
    }
    var remaining = manualSnapshot(engine);
    assertEquals(Set.of(2), remaining.left().keySet());
    assertEquals(Set.of(3), remaining.right().keySet());
    assertEquals(Set.of("other"), remaining.assignmentCandidates().keySet());
  }

  @Test
  void capacityChangesPreserveReservationsAndRejectNegativeCapacity() {
    var engine = engine(2);
    var options =
        new MatchPreparationOptions<Integer, Integer>()
            .setNodeConsumptionPolicy(
                NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    try (var session = engine.createMatchingSession(options)) {
      assertEquals(2, session.snapshot().left().get(1).capacity());
      assertThrows(ReservationConflictException.class, () -> engine.setLeftNodeCapacity(1, 1));
      assertThrows(
          ReservationConflictException.class, () -> engine.subtractRightNodeCapacity(1, 1));
      engine.addLeftNodeCapacity(1, 2);
      engine.addRightNodeCapacity(1, 2);
      engine.subtractLeftNodeCapacity(1, 1);
      engine.setRightNodeCapacity(1, 2);
      var available = manualSnapshot(engine);
      assertEquals(1, available.left().get(1).capacity());
      assertEquals(1, available.right().get(1).capacity());
    }

    var insufficient =
        assertThrows(
            InsufficientNodeCapacityException.class, () -> engine.subtractLeftNodeCapacity(1, 4));
    assertEquals(1, insufficient.nodeId());
    assertEquals(3, insufficient.remainingCapacity());
    assertEquals(4, insufficient.requestedAmount());
    assertThrows(IllegalArgumentException.class, () -> engine.subtractRightNodeCapacity(1, 3));
    engine.setLeftNodeCapacity(1, 0);
    engine.subtractRightNodeCapacity(1, 2);
    var exhausted = manualSnapshot(engine);
    assertEquals(0, exhausted.left().get(1).capacity());
    assertEquals(0, exhausted.right().get(1).capacity());
  }

  @Test
  void settingOrSubtractingToZeroAppliesTheDeletePolicy() {
    var engine =
        engine(2, new MatchingEngineOptions().setExhaustedNodePolicy(ExhaustedNodePolicy.DELETE));
    engine.subtractRightNodeCapacity(1, 1);
    var afterSubtraction = manualSnapshot(engine);
    assertEquals(Set.of(2), afterSubtraction.right().keySet());
    assertEquals(Set.of("second"), afterSubtraction.assignmentCandidates().keySet());

    engine.setLeftNodeCapacity(1, 0);
    var afterSet = manualSnapshot(engine);
    assertTrue(afterSet.left().isEmpty());
    assertEquals(Set.of(2), afterSet.right().keySet());
    assertTrue(afterSet.assignmentCandidates().isEmpty());
  }

  @Test
  void defaultSessionReservesAndConsumesAndDefaultEngineDeletesExhaustedNodes() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(1, "right", new NodeOptions());
    engine.addAssignmentCandidate(new AssignmentCandidate<>("pair", Set.of(1), Set.of(1), 0));

    try (var session = engine.createMatchingSession()) {
      assertEquals(0, manualSnapshot(engine).left().get(1).capacity());
      var result = session.createResult(List.of("pair"));
      assertFalse(result.consume("pair"));
    }

    var remaining = manualSnapshot(engine);
    assertTrue(remaining.left().isEmpty());
    assertTrue(remaining.right().isEmpty());
    assertTrue(remaining.assignmentCandidates().isEmpty());
  }

  private static MatchingSession.MatchSnapshot<Integer, String, Integer, String, String>
      manualSnapshot(MatchingEngine<Integer, String, Integer, String, String> engine) {
    try (var session = engine.createMatchingSession(manualOptions())) {
      return session.snapshot();
    }
  }

  private MatchingEngine<Integer, String, Integer, String, String> engine(int capacity) {
    return engine(
        capacity, new MatchingEngineOptions().setExhaustedNodePolicy(ExhaustedNodePolicy.KEEP));
  }

  private MatchingEngine<Integer, String, Integer, String, String> engine(
      int capacity, MatchingEngineOptions options) {
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v, options);
    engine.addLeftNode(1, "left", new NodeOptions().setCapacity(capacity));
    engine.addRightNode(1, "first", new NodeOptions());
    engine.addRightNode(2, "second", new NodeOptions());
    engine.addAssignmentCandidate(new AssignmentCandidate<>("first", Set.of(1), Set.of(1), 0));
    engine.addAssignmentCandidate(new AssignmentCandidate<>("second", Set.of(1), Set.of(2), 0));
    return engine;
  }

  private static <LID, RID> MatchPreparationOptions<LID, RID> manualOptions() {
    return new MatchPreparationOptions<LID, RID>()
        .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
  }
}
