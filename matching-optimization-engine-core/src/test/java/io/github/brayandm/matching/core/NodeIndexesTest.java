package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class NodeIndexesTest {
  @Test
  void aFailedBackfillLeavesTheNameAvailableForRetry() {
    var indexes = new NodeIndexes<Integer, String>();
    var nodes = new LinkedHashMap<Integer, String>();
    nodes.put(1, "valid");
    nodes.put(2, "");
    assertThrows(
        IllegalStateException.class,
        () ->
            indexes.create(
                "key",
                value -> {
                  if (value.isEmpty()) throw new IllegalStateException("No key");
                  return value;
                },
                null,
                nodes,
                Function.identity()));
    assertThrows(IllegalArgumentException.class, () -> indexes.find("key", Set.of("valid")));

    indexes.create("key", String::length, null, nodes, Function.identity());
    assertEquals(Set.of(1), indexes.find("key", Set.of(5)));
    assertEquals(Set.of(2), indexes.find("key", Set.of(0)));
  }

  @Test
  void aRejectedNodeMutationLeavesExistingIndexEntriesIntact() {
    var indexes = new NodeIndexes<Integer, String>();
    indexes.create("value", Function.identity(), null, Map.of(1, "old"), Function.identity());
    indexes.create(
        "length", String::length, Comparator.naturalOrder(), Map.of(1, "old"), Function.identity());
    Runnable reject =
        () -> {
          throw new IllegalStateException("Rejected graph mutation");
        };

    assertThrows(IllegalStateException.class, () -> indexes.putNode(1, "replacement", reject));
    assertThrows(IllegalStateException.class, () -> indexes.removeNode(1, reject));
    assertEquals(Set.of(1), indexes.find("value", Set.of("old")));
    assertEquals(Set.of(), indexes.find("value", Set.of("replacement")));
    assertEquals(Set.of(1), indexes.find("length", 3, 3));
  }

  @Test
  void usesComparatorEqualityAndReturnsImmutableIndependentQueryResults() {
    var indexes = new NodeIndexes<Integer, String>();
    indexes.create(
        "cities",
        Function.identity(),
        String.CASE_INSENSITIVE_ORDER.reversed(),
        Map.of(1, "Lima", 2, "lima", 3, "Cali"),
        Function.identity());
    assertEquals(Set.of(1, 2, 3), indexes.find("cities", "LIMA", "cali"));
    assertThrows(IllegalArgumentException.class, () -> indexes.find("cities", "cali", "LIMA"));
    var original = indexes.find("cities", Set.of("lima", "LIMA", "missing"));
    assertEquals(Set.of(1, 2), original);
    assertThrows(UnsupportedOperationException.class, () -> original.add(4));

    indexes.putNode(1, "LIMA", () -> {});
    indexes.removeNode(2, () -> {});
    assertEquals(Set.of(1), indexes.find("cities", Set.of("lima")));
    indexes.removeNode(1, () -> {});
    assertEquals(Set.of(), indexes.find("cities", Set.of("LIMA")));
    assertEquals(Set.of(1, 2), original);
    assertEquals(Set.of(), indexes.find("cities", Set.of()));
  }

  @Test
  void exactAndRangeQueriesAgreeWithAFullScanAfterMixedMutations() {
    var indexes = new NodeIndexes<Integer, Item>();
    var nodes = new HashMap<Integer, Item>();
    indexes.create("area", Item::area, null, nodes, Function.identity());
    indexes.create(
        "priority", Item::priority, Comparator.naturalOrder(), nodes, Function.identity());
    var random = new Random(3841);

    for (int step = 0; step < 400; step++) {
      int id = random.nextInt(40);
      if (random.nextInt(4) == 0) {
        indexes.removeNode(id, () -> nodes.remove(id));
      } else {
        var value = new Item(random.nextInt(6), random.nextInt(10));
        indexes.putNode(id, value, () -> nodes.put(id, value));
      }

      var areas = Set.of(random.nextInt(3), random.nextInt(3, 6));
      var priorities = Set.of(random.nextInt(5), random.nextInt(5, 10));
      var expectedAreas =
          nodes.entrySet().stream()
              .filter(entry -> areas.contains(entry.getValue().area()))
              .map(Map.Entry::getKey)
              .collect(Collectors.toSet());
      var expectedPriorities =
          nodes.entrySet().stream()
              .filter(entry -> priorities.contains(entry.getValue().priority()))
              .map(Map.Entry::getKey)
              .collect(Collectors.toSet());
      var expectedRange =
          nodes.entrySet().stream()
              .filter(entry -> entry.getValue().priority() >= 2 && entry.getValue().priority() <= 7)
              .map(Map.Entry::getKey)
              .collect(Collectors.toSet());

      assertEquals(expectedAreas, indexes.find("area", areas), "hash step " + step);
      assertEquals(expectedPriorities, indexes.find("priority", priorities), "exact step " + step);
      assertEquals(expectedRange, indexes.find("priority", 2, 7), "range step " + step);
    }
  }

  private record Item(int area, int priority) {}
}
