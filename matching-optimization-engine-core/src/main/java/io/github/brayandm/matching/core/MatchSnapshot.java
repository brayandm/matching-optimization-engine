package io.github.brayandm.matching.core;

import java.util.Map;

record MatchSnapshot<LID, A, RID, B, CID>(
    Map<LID, NodeValue<A>> left,
    Map<RID, NodeValue<B>> right,
    Map<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
  MatchSnapshot {
    left = Map.copyOf(left);
    right = Map.copyOf(right);
    assignmentCandidates = Map.copyOf(assignmentCandidates);
  }

  record NodeValue<T>(T value, int capacity, long priority, boolean required) {}
}
