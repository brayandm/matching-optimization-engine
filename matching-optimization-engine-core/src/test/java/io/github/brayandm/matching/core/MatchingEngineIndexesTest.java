package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.brayandm.matching.core.exceptions.NodeReferencedException;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeDeletionOptions;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatchingEngineIndexesTest {
  @Test
  void maintainsNamedIndexesOnBothSidesAndBackfillsExistingNodes() {
    var engine = new MatchingEngine<Integer, Place, Integer, Place, String>(v -> v, v -> v);
    var start = new Place("central", 2, "bike");
    var other = new Place("east", 8, "bike");
    engine.addLeftNode(1, start, new NodeOptions());
    engine.addRightNode(1, other, new NodeOptions());
    engine.createLeftHashIndex("area", Place::area);
    engine.createLeftHashIndex(
        "areaVehicleRank", p -> new Composite(p.area(), p.vehicle(), p.rank()));
    engine.createLeftOrderedIndex("rank", Place::rank);
    engine.createRightOrderedIndex("rank", Place::rank);
    engine.createRightHashIndex("area", Place::area);
    engine.addRightNode(2, start, new NodeOptions());
    engine.addLeftNode(2, start, new NodeOptions());

    assertEquals(Set.of(1, 2), engine.findLeftIdsByIndex("area", Set.of("central")));
    assertEquals(Set.of(1, 2), engine.findRightIdsByIndex("rank", Set.of(2, 8, 20)));
    assertEquals(Set.of(1, 2), engine.findRightIdsByIndex("rank", 2, 8));
    assertEquals(Set.of(2), engine.findRightIdsByIndex("area", Set.of("central")));
    assertEquals(Set.of(1), engine.findRightIdsByIndex("rank", 8, 8));

    engine.updateLeftNode(1, other);
    assertEquals(Set.of(2), engine.findLeftIdsByIndex("rank", Set.of(2)));
    assertEquals(Set.of(1), engine.findLeftIdsByIndex("area", Set.of("east")));
    assertEquals(
        Set.of(1),
        engine.findLeftIdsByIndex("areaVehicleRank", Set.of(new Composite("east", "bike", 8))));

    engine.deleteLeftNode(1);
    engine.setRightNodeCapacity(1, 0);
    assertEquals(Set.of(), engine.findLeftIdsByIndex("area", Set.of("east")));
    assertEquals(Set.of(), engine.findRightIdsByIndex("rank", Set.of(8)));
  }

  @Test
  void supportsOrderedCompositeKeysAndRejectsInvalidQueries() {
    var engine = new MatchingEngine<Integer, Place, Integer, Place, String>(v -> v, v -> v);
    engine.createLeftHashIndex("area", Place::area);
    engine.createLeftOrderedIndex(
        "ordered",
        p -> new Composite(p.area(), p.vehicle(), p.rank()),
        Comparator.comparing(Composite::area)
            .thenComparing(Composite::vehicle)
            .thenComparingInt(Composite::rank));
    engine.addLeftNode(1, new Place("central", 2, "bike"), new NodeOptions());
    engine.addLeftNode(2, new Place("central", 5, "bike"), new NodeOptions());
    engine.addLeftNode(3, new Place("central", 8, "bike"), new NodeOptions());
    var first = new Composite("central", "bike", 2);
    var last = new Composite("central", "bike", 8);
    assertEquals(Set.of(1, 3), engine.findLeftIdsByIndex("ordered", Set.of(first, last)));
    assertEquals(Set.of(1, 2, 3), engine.findLeftIdsByIndex("ordered", first, last));
    assertThrows(
        IllegalArgumentException.class, () -> engine.findLeftIdsByIndex("ordered", last, first));
    assertThrows(
        IllegalArgumentException.class, () -> engine.findLeftIdsByIndex("ordered", Set.of(42)));
    assertThrows(IllegalArgumentException.class, () -> engine.findLeftIdsByIndex("area", "a", "z"));
    assertThrows(
        IllegalArgumentException.class, () -> engine.findRightIdsByIndex("area", Set.of("a")));
    assertThrows(
        IllegalArgumentException.class, () -> engine.createLeftHashIndex("area", Place::rank));
  }

  @Test
  void failedExtractionLeavesAllIndexesAndTheStoredValueIntact() {
    var engine = new MatchingEngine<Integer, Place, Integer, Place, String>(v -> v, v -> v);
    var start = new Place("central", 2, "bike");
    var bad = new Place("east", 8, null);
    engine.createLeftHashIndex("area", Place::area);
    engine.createLeftHashIndex("vehicle", Place::vehicle);
    engine.addLeftNode(1, start, new NodeOptions());
    assertThrows(NullPointerException.class, () -> engine.updateLeftNode(1, bad));
    assertThrows(NullPointerException.class, () -> engine.addLeftNode(2, bad, new NodeOptions()));
    assertEquals(Set.of(1), engine.findLeftIdsByIndex("area", Set.of("central")));
    assertEquals(Set.of(), engine.findLeftIdsByIndex("area", Set.of("east")));
    try (var session = engine.createMatchingSession()) {
      assertEquals(Set.of(1), session.snapshot().left().keySet());
      assertEquals(start, session.snapshot().left().get(1).value());
    }
  }

  @Test
  void concurrentNodeMovesRemainVisibleInOneBucketPerIndex() throws Exception {
    var engine = new MatchingEngine<Integer, Place, Integer, Place, String>(v -> v, v -> v);
    var first = new Place("central", 2, "bike");
    var second = new Place("east", 8, "bike");
    engine.createLeftHashIndex("area", Place::area);
    engine.addLeftNode(1, first, new NodeOptions());
    try (var executor = Executors.newFixedThreadPool(2)) {
      var writer =
          executor.submit(
              () -> {
                for (int i = 0; i < 300; i++) engine.updateLeftNode(1, i % 2 == 0 ? second : first);
              });
      var reader =
          executor.submit(
              () -> {
                for (int i = 0; i < 300; i++) {
                  assertEquals(
                      Set.of(1), engine.findLeftIdsByIndex("area", Set.of("central", "east")));
                }
              });
      writer.get(5, TimeUnit.SECONDS);
      reader.get(5, TimeUnit.SECONDS);
    }
    assertEquals(Set.of(1), engine.findLeftIdsByIndex("area", Set.of("central")));
    assertEquals(Set.of(), engine.findLeftIdsByIndex("area", Set.of("east")));
  }

  @ParameterizedTest
  @EnumSource(SnapshotLockPolicy.class)
  void capturesOnlyRegisteredEdgesWithinTheSelectedSets(SnapshotLockPolicy mode) {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    for (int id = 1; id <= 3; id++) engine.addLeftNode(id, "scope", new NodeOptions());
    for (int id = 10; id < 30; id++)
      engine.addRightNode(id, id == 10 ? "scope" : "outside", new NodeOptions());
    engine.createLeftHashIndex("area", String::toString);
    engine.createRightHashIndex("area", String::toString);
    for (int id = 11; id < 30; id++) engine.addPairNode("outside-" + id, 1, id);
    engine.addPairNode("pair", 1, 10);
    engine.addPairNode("parallel", 1, 10);
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("inside-group", Set.of(1, 2), Set.of(10)));
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("outside-group", Set.of(1, 2), Set.of(10, 11)));
    var preparation =
        new MatchPreparationOptions<Integer, Integer>()
            .setSnapshotMode(mode)
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(
                NodeSelection.only(engine.findLeftIdsByIndex("area", Set.of("scope"))))
            .setRightNodeSelection(
                NodeSelection.only(engine.findRightIdsByIndex("area", Set.of("scope"))));
    try (var session = engine.createMatchingSession(preparation)) {
      assertEquals(
          Set.of("pair", "parallel", "inside-group"),
          session.snapshot().assignmentCandidates().keySet());
    }

    engine.deleteAssignmentCandidate("pair");
    engine.addPairNode("pair", 1, 11);
    assertThrows(NodeReferencedException.class, () -> engine.deleteLeftNode(2));
    engine.deleteLeftNode(
        2, new NodeDeletionOptions().setDeleteReferencingAssignmentCandidates(true));
    preparation.setLeftNodeSelection(NodeSelection.only(Set.of(1, 3)));
    try (var session = engine.createMatchingSession(preparation)) {
      assertEquals(Set.of("parallel"), session.snapshot().assignmentCandidates().keySet());
    }
  }

  @Test
  void doesNotCheckEndpointsOfEdgesOutsideTheSelectedPairBuckets() {
    var engine = new MatchingEngine<Integer, String, ObservedId, String, String>(v -> v, v -> v);
    var selected = new ObservedId(1, new AtomicInteger());
    var outside = new ObservedId(2, new AtomicInteger());
    engine.addLeftNode(1, "left", new NodeOptions());
    engine.addRightNode(selected, "right", new NodeOptions());
    engine.addRightNode(outside, "outside", new NodeOptions());
    engine.addPairNode("selected", 1, selected);
    engine.addPairNode("unrelated", 1, outside);
    var preparation =
        new MatchPreparationOptions<Integer, ObservedId>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1)))
            .setRightNodeSelection(NodeSelection.only(Set.of(selected)));

    outside.hashCalls().set(0);
    try (var session = engine.createMatchingSession(preparation)) {
      assertEquals(Set.of("selected"), session.snapshot().assignmentCandidates().keySet());
      assertEquals(0, outside.hashCalls().get());
    }
  }

  @Test
  void consumingAPairRemovesExhaustedNodesAndTheirGroupsFromBothIndexes() {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.createLeftHashIndex("area", String::toString);
    engine.createRightHashIndex("area", String::toString);
    engine.addLeftNode(1, "used", new NodeOptions());
    engine.addLeftNode(2, "kept", new NodeOptions());
    engine.addRightNode(10, "used", new NodeOptions());
    engine.addRightNode(11, "kept", new NodeOptions());
    engine.addPairNode("consumed", 1, 10);
    engine.addPairNode("untouched", 2, 11);
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("left-group", Set.of(1, 2), Set.of(11)));
    engine.addAssignmentCandidate(
        new AssignmentCandidate<>("right-group", Set.of(2), Set.of(10, 11)));
    try (var session = engine.createMatchingSession();
        var result = session.createResult(Set.of("consumed"))) {
      assertEquals(Set.of("consumed"), result.selectedAssignmentCounts().keySet());
    }

    assertEquals(Set.of(), engine.findLeftIdsByIndex("area", Set.of("used")));
    assertEquals(Set.of(), engine.findRightIdsByIndex("area", Set.of("used")));
    engine.addLeftNode(1, "replacement", new NodeOptions());
    engine.addRightNode(10, "replacement", new NodeOptions());
    var preparation =
        new MatchPreparationOptions<Integer, Integer>()
            .setLeftNodeSelection(NodeSelection.only(Set.of(1, 2)))
            .setRightNodeSelection(NodeSelection.only(Set.of(10, 11)));
    try (var session = engine.createMatchingSession(preparation)) {
      assertEquals(Set.of("untouched"), session.snapshot().assignmentCandidates().keySet());
    }
  }

  private record ObservedId(int value, AtomicInteger hashCalls) implements Comparable<ObservedId> {
    @Override
    public int compareTo(ObservedId other) {
      return Integer.compare(value, other.value);
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof ObservedId id && value == id.value;
    }

    @Override
    public int hashCode() {
      hashCalls.incrementAndGet();
      return value;
    }
  }

  private record Place(String area, int rank, String vehicle) {}

  private record Composite(String area, String vehicle, int rank) {}
}
