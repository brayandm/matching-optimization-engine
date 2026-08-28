package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeDeletionOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AssignmentCandidateLockingTest {
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void cascadeDeletesWholeGroupsOnlyOnSelectedSide(boolean deleteLeft) {
    var engine = new MatchingEngine<Integer, String, Integer, String, Object>(v -> v, v -> v);
    for (int id : Set.of(1, 2, 3)) {
      engine.addLeftNode(id, "L", new NodeOptions());
      engine.addRightNode(id, "R", new NodeOptions());
    }
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("group", Set.of(1, 2), Set.of(1, 2), 0));
    engine.addAssignmentCandidate(new AssignmentCandidate<>("left", Set.of(1), Set.of(3), 0));
    engine.addAssignmentCandidate(new AssignmentCandidate<>("right", Set.of(3), Set.of(1), 0));
    var before = engine.createMatchingSession(manualOptions());
    var options = new NodeDeletionOptions();
    if (deleteLeft) {
      assertThrows(IllegalStateException.class, () -> engine.deleteLeftNode(1, options));
      engine.deleteLeftNode(1, options.setDeleteReferencingAssignmentCandidates(true));
    } else {
      assertThrows(IllegalStateException.class, () -> engine.deleteRightNode(1, options));
      engine.deleteRightNode(1, options.setDeleteReferencingAssignmentCandidates(true));
    }
    var after = engine.createMatchingSession(manualOptions()).snapshot();
    assertEquals(Set.of(deleteLeft ? "right" : "left"), after.assignmentCandidates().keySet());
    assertEquals(Set.of(1, 2, 3), (deleteLeft ? after.right() : after.left()).keySet());
    assertEquals(Set.of(2, 3), (deleteLeft ? after.left() : after.right()).keySet());
    assertEquals(3, before.snapshot().assignmentCandidates().size());
  }

  @Test
  void registrationWaitsForItsParticipantWhileDisjointRegistrationProceeds() throws Exception {
    var capture = new AtomicBoolean();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            v -> {
              if (capture.get() && v.equals("locked")) {
                entered.countDown();
                try {
                  if (!release.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("capture timed out");
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
              }
              return v;
            },
            v -> v);
    engine.addLeftNode(1, "locked", new NodeOptions());
    engine.addLeftNode(2, "free", new NodeOptions());
    engine.addRightNode(1, "one", new NodeOptions());
    engine.addRightNode(2, "two", new NodeOptions());
    capture.set(true);
    try (var threads = Executors.newFixedThreadPool(3)) {
      var snapshot =
          threads.submit(
              () ->
                  engine.createMatchingSession(
                      AssignmentCandidateLockingTest.<Integer, Integer>manualOptions()
                          .setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy.EXCLUDE)
                          .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)));
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var started = new CountDownLatch(1);
        var blocked =
            threads.submit(
                () -> {
                  started.countDown();
                  engine.addAssignmentCandidate(
                      new AssignmentCandidate<>("busy", Set.of(1), Set.of(1), 0));
                });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        threads
            .submit(
                () ->
                    engine.addAssignmentCandidate(
                        new AssignmentCandidate<>("free", Set.of(2), Set.of(2), 0)))
            .get(5, TimeUnit.SECONDS);
        assertThrows(TimeoutException.class, () -> blocked.get(100, TimeUnit.MILLISECONDS));
        release.countDown();
        blocked.get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      snapshot.get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void cascadeRejectsRegistrationWhileWaitingForAnAssignmentParticipant() throws Exception {
    var capture = new AtomicBoolean();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var engine =
        new MatchingEngine<Integer, String, Integer, String, String>(
            value -> {
              if (capture.get() && value.equals("locked")) {
                entered.countDown();
                try {
                  assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
              }
              return value;
            },
            value -> value);
    engine.addLeftNode(1, "locked", new NodeOptions());
    engine.addLeftNode(2, "free", new NodeOptions());
    engine.addRightNode(1, "target", new NodeOptions());
    engine.addAssignmentCandidate(new AssignmentCandidate<>("edge", Set.of(1), Set.of(1), 0));
    var probe = new AssignmentCandidate<>("edge", Set.of(2), Set.of(1), 0);
    var deletionOptions = new NodeDeletionOptions().setDeleteReferencingAssignmentCandidates(true);
    capture.set(true);

    try (var threads = Executors.newFixedThreadPool(3)) {
      var snapshot =
          threads.submit(
              () ->
                  engine.createMatchingSession(
                      AssignmentCandidateLockingTest.<Integer, Integer>manualOptions()
                          .setLeftNodeSelection(NodeSelection.only(Set.of(1)))
                          .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)));
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var deletion = threads.submit(() -> engine.deleteRightNode(1, deletionOptions));
        var rejected =
            threads.submit(
                () -> {
                  long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                  while (System.nanoTime() < deadline) {
                    try {
                      engine.addAssignmentCandidate(probe);
                      throw new AssertionError("registration unexpectedly succeeded");
                    } catch (IllegalArgumentException e) {
                      assertEquals("Duplicate assignment candidate ID: edge", e.getMessage());
                    } catch (IllegalStateException e) {
                      return e.getMessage();
                    }
                    Thread.yield();
                  }
                  throw new AssertionError("deletion never reserved the target node");
                });
        assertEquals("Deletion in progress for right node: 1", rejected.get(5, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> deletion.get(100, TimeUnit.MILLISECONDS));
        release.countDown();
        deletion.get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      snapshot.get(5, TimeUnit.SECONDS);
    }
    var remaining = engine.createMatchingSession(manualOptions()).snapshot();
    assertTrue(remaining.right().isEmpty());
    assertTrue(remaining.assignmentCandidates().isEmpty());
    assertEquals(Set.of(1, 2), remaining.left().keySet());
  }

  @Test
  void overlappingCascadesPreserveUnrelatedAssignmentCandidate() throws Exception {
    try (var threads = Executors.newFixedThreadPool(2)) {
      for (int run = 0; run < 30; run++) {
        var engine = new MatchingEngine<Integer, String, Integer, String, Integer>(v -> v, v -> v);
        for (int id : Set.of(1, 2, 3)) {
          engine.addLeftNode(id, "L", new NodeOptions());
          engine.addRightNode(id, "R", new NodeOptions());
        }
        engine.addAssignmentCandidate(new AssignmentCandidate<>(1, Set.of(1, 2), Set.of(1, 2), 0));
        engine.addAssignmentCandidate(new AssignmentCandidate<>(2, Set.of(2), Set.of(3), 0));
        var cascade = new NodeDeletionOptions().setDeleteReferencingAssignmentCandidates(true);
        var start = new CountDownLatch(1);
        var left =
            threads.submit(
                () -> {
                  start.await();
                  engine.deleteLeftNode(1, cascade);
                  return true;
                });
        var right =
            threads.submit(
                () -> {
                  start.await();
                  engine.deleteRightNode(1, cascade);
                  return true;
                });
        start.countDown();
        assertTrue(left.get(5, TimeUnit.SECONDS));
        assertTrue(right.get(5, TimeUnit.SECONDS));
        assertEquals(
            Set.of(2),
            engine
                .createMatchingSession(manualOptions())
                .snapshot()
                .assignmentCandidates()
                .keySet());
      }
    }
  }

  private static <LID, RID> MatchPreparationOptions<LID, RID> manualOptions() {
    return new MatchPreparationOptions<LID, RID>()
        .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
  }
}
