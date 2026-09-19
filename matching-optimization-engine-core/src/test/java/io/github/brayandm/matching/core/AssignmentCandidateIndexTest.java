package io.github.brayandm.matching.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class AssignmentCandidateIndexTest {
  @Test
  void retainsParallelArcsAndRemovesByCandidateIdentity() {
    var index = new AssignmentCandidateIndex<Integer, Integer, String>();
    var original = AssignmentCandidate.pair("same", 1, 10);
    var parallel = AssignmentCandidate.pair("parallel", 1, 10);
    var replacement = AssignmentCandidate.pair("same", 1, 10);
    index.add(original);
    index.add(parallel);
    assertEquals(Set.of(original, parallel), matches(index, Set.of(1), Set.of(10), true, true));

    index.remove(original);
    index.add(replacement);
    index.remove(original);
    assertEquals(Set.of(replacement, parallel), matches(index, Set.of(1), Set.of(10), true, false));
    assertEquals(Set.of(replacement, parallel), matches(index, Set.of(1), Set.of(10), false, true));

    index.remove(parallel);
    index.remove(replacement);
    assertEquals(Set.of(), matches(index, Set.of(1), Set.of(10), true, true));
    index.add(original);
    assertEquals(Set.of(original), matches(index, Set.of(1), Set.of(10), true, true));
  }

  @Test
  void registersGroupsOnceForLookupAndOnEveryParticipantForDeletion() {
    var index = new AssignmentCandidateIndex<Integer, Integer, String>();
    var group = new AssignmentCandidate<>("group", Set.of(1, 2, 3), Set.of(10, 11));
    index.add(group);

    assertEquals(Set.of(group), matches(index, group.leftIds(), group.rightIds(), true, true));
    assertEquals(Set.of(group), matches(index, group.leftIds(), group.rightIds(), true, false));
    assertEquals(Set.of(group), matches(index, group.leftIds(), group.rightIds(), false, true));
    assertEquals(Set.of(), matches(index, Set.of(), group.rightIds(), true, false));
    assertEquals(Set.of(), matches(index, group.leftIds(), Set.of(), false, true));
    for (int id : group.leftIds()) {
      var incident = new ArrayList<AssignmentCandidate<Integer, Integer, String>>();
      index.forEachLeft(id, incident::add);
      assertEquals(List.of(group), incident);
    }
    for (int id : group.rightIds()) {
      var incident = new ArrayList<AssignmentCandidate<Integer, Integer, String>>();
      index.forEachRight(id, incident::add);
      assertEquals(List.of(group), incident);
    }

    index.remove(group);
    for (int id : group.leftIds())
      index.forEachLeft(
          id,
          ignored -> {
            throw new AssertionError("Removed group still indexed on the left");
          });
    for (int id : group.rightIds())
      index.forEachRight(
          id,
          ignored -> {
            throw new AssertionError("Removed group still indexed on the right");
          });
  }

  @Test
  void indexedLookupsAgreeWithScanningTheAnchorsAfterMixedMutations() {
    var index = new AssignmentCandidateIndex<Integer, Integer, String>();
    var live = new ArrayList<AssignmentCandidate<Integer, Integer, String>>();
    var random = new Random(6127);

    for (int step = 0; step < 300; step++) {
      if (!live.isEmpty() && random.nextInt(3) == 0) {
        index.remove(live.remove(random.nextInt(live.size())));
      } else {
        var candidate =
            new AssignmentCandidate<>(
                Integer.toString(step), randomIds(random, 0), randomIds(random, 10));
        live.add(candidate);
        index.add(candidate);
      }
      var left = randomIds(random, 0);
      var right = randomIds(random, 10);
      var expected =
          live.stream()
              .filter(candidate -> left.contains(candidate.leftIds().iterator().next()))
              .filter(candidate -> right.contains(candidate.rightIds().iterator().next()))
              .collect(Collectors.toSet());
      assertEquals(expected, matches(index, left, right, true, false), "left step " + step);
      assertEquals(expected, matches(index, left, right, false, true), "right step " + step);
      assertEquals(expected, matches(index, left, right, true, true), "both step " + step);
    }
  }

  @Test
  void concurrentChangesToSharedBucketsRetainAllLiveCandidates() throws Exception {
    var index = new AssignmentCandidateIndex<Integer, Integer, String>();
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> addAndRemoveInSharedBucket(index, start, "first"));
      var second = executor.submit(() -> addAndRemoveInSharedBucket(index, start, "second"));
      var expected = new ArrayList<>(first.get(10, TimeUnit.SECONDS));
      expected.addAll(second.get(10, TimeUnit.SECONDS));
      assertEquals(Set.copyOf(expected), matches(index, Set.of(1), Set.of(10), true, false));
      assertEquals(Set.copyOf(expected), matches(index, Set.of(1), Set.of(10), false, true));
    }
  }

  private static List<AssignmentCandidate<Integer, Integer, String>> addAndRemoveInSharedBucket(
      AssignmentCandidateIndex<Integer, Integer, String> index, CyclicBarrier start, String prefix)
      throws Exception {
    start.await(5, TimeUnit.SECONDS);
    var live = new ArrayList<AssignmentCandidate<Integer, Integer, String>>();
    for (int i = 0; i < 100; i++) {
      var candidate = AssignmentCandidate.pair(prefix + i, 1, 10);
      index.add(candidate);
      if (i % 2 == 0) index.remove(candidate);
      else live.add(candidate);
    }
    return live;
  }

  private static Set<Integer> randomIds(Random random, int offset) {
    return random
        .ints(random.nextInt(1, 8), offset, offset + 8)
        .boxed()
        .collect(Collectors.toSet());
  }

  private static Set<AssignmentCandidate<Integer, Integer, String>> matches(
      AssignmentCandidateIndex<Integer, Integer, String> index,
      Set<Integer> left,
      Set<Integer> right,
      boolean restrictLeft,
      boolean restrictRight) {
    var candidates = new ArrayList<AssignmentCandidate<Integer, Integer, String>>();
    index.forEach(left, right, restrictLeft, restrictRight, candidates::add);
    var unique = Set.copyOf(candidates);
    assertEquals(unique.size(), candidates.size(), "Index returned a candidate more than once");
    return unique;
  }
}
