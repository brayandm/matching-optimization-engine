package io.github.brayandm.matching.core;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class AssignmentCandidateIndex<LID, RID, CID> {
  private final Adjacency<LID, RID, AssignmentCandidate<LID, RID, CID>> byLeft = new Adjacency<>();
  private final Adjacency<RID, LID, AssignmentCandidate<LID, RID, CID>> byRight = new Adjacency<>();

  void add(AssignmentCandidate<LID, RID, CID> candidate) {
    byLeft.add(candidate.leftIds(), first(candidate.rightIds()), candidate);
    byRight.add(candidate.rightIds(), first(candidate.leftIds()), candidate);
  }

  void remove(AssignmentCandidate<LID, RID, CID> candidate) {
    byLeft.remove(candidate.leftIds(), first(candidate.rightIds()), candidate);
    byRight.remove(candidate.rightIds(), first(candidate.leftIds()), candidate);
  }

  void forEachLeft(LID id, Consumer<AssignmentCandidate<LID, RID, CID>> consumer) {
    byLeft.forEachIncident(id, consumer);
  }

  void forEachRight(RID id, Consumer<AssignmentCandidate<LID, RID, CID>> consumer) {
    byRight.forEachIncident(id, consumer);
  }

  void forEach(
      Set<LID> left,
      Set<RID> right,
      boolean restrictLeft,
      boolean restrictRight,
      Consumer<AssignmentCandidate<LID, RID, CID>> consumer) {
    if (left.isEmpty() || right.isEmpty()) return;
    if (restrictLeft
        && (!restrictRight
            || byLeft.lookupWork(left, right.size()) <= byRight.lookupWork(right, left.size()))) {
      byLeft.forEach(left, right, consumer);
    } else {
      byRight.forEach(right, left, consumer);
    }
  }

  private static <T> T first(Set<T> values) {
    return values.iterator().next();
  }

  private static final class Adjacency<ID, OppositeID, Candidate> {
    private final ConcurrentHashMap<ID, ConcurrentHashMap<OppositeID, Set<Candidate>>> rows =
        new ConcurrentHashMap<>();
    // A group is queried through one participant on each side. Its other participants still
    // need to find it when they are deleted.
    private final ConcurrentHashMap<ID, Set<Candidate>> otherGroupParticipants =
        new ConcurrentHashMap<>();

    void add(Set<ID> ids, OppositeID opposite, Candidate candidate) {
      var anchor = ids.iterator();
      rows.compute(
          anchor.next(),
          (ignored, row) -> {
            if (row == null) row = new ConcurrentHashMap<>(1);
            row.compute(opposite, (key, candidates) -> added(candidates, candidate));
            return row;
          });
      anchor.forEachRemaining(
          id ->
              otherGroupParticipants.compute(
                  id, (key, candidates) -> added(candidates, candidate)));
    }

    void remove(Set<ID> ids, OppositeID opposite, Candidate candidate) {
      var anchor = ids.iterator();
      rows.computeIfPresent(
          anchor.next(),
          (ignored, row) -> {
            row.computeIfPresent(opposite, (key, candidates) -> removed(candidates, candidate));
            return row.isEmpty() ? null : row;
          });
      anchor.forEachRemaining(
          id ->
              otherGroupParticipants.computeIfPresent(
                  id, (key, candidates) -> removed(candidates, candidate)));
    }

    // A single edge is common. Use a concurrent set when a bucket grows beyond one edge.
    private static <C> Set<C> added(Set<C> candidates, C candidate) {
      if (candidates == null) return Set.of(candidate);
      if (candidates.size() == 1) {
        var expanded = ConcurrentHashMap.<C>newKeySet(2);
        expanded.addAll(candidates);
        candidates = expanded;
      }
      candidates.add(candidate);
      return candidates;
    }

    private static <C> Set<C> removed(Set<C> candidates, C candidate) {
      if (!candidates.contains(candidate)) return candidates;
      if (candidates.size() == 1) return null;
      candidates.remove(candidate);
      return candidates;
    }

    void forEachIncident(ID id, Consumer<Candidate> consumer) {
      var row = rows.get(id);
      if (row != null) row.values().forEach(candidates -> candidates.forEach(consumer));
      var others = otherGroupParticipants.get(id);
      if (others != null) others.forEach(consumer);
    }

    long lookupWork(Set<ID> ids, int oppositeSize) {
      long work = ids.size();
      for (var id : ids) {
        var row = rows.get(id);
        if (row != null) work += Math.min(row.size(), oppositeSize);
      }
      return work;
    }

    void forEach(Set<ID> ids, Set<OppositeID> oppositeIds, Consumer<Candidate> consumer) {
      for (var id : ids) {
        var row = rows.get(id);
        if (row == null) continue;
        if (row.size() <= oppositeIds.size()) {
          row.forEach(
              (opposite, candidates) -> {
                if (oppositeIds.contains(opposite)) candidates.forEach(consumer);
              });
        } else {
          for (var opposite : oppositeIds) {
            var candidates = row.get(opposite);
            if (candidates != null) candidates.forEach(consumer);
          }
        }
      }
    }
  }
}
