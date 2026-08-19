package io.github.brayandm.matching.core;

import java.util.Collections;
import java.util.Map;

record MatchSnapshot<LID, A, RID, B, CID>(
    Map<LID, NodeValue<A>> left,
    Map<RID, NodeValue<B>> right,
    Map<CID, AssignmentCandidate<LID, RID, CID>> assignmentCandidates) {
  MatchSnapshot {
    left = Collections.unmodifiableMap(left);
    right = Collections.unmodifiableMap(right);
    assignmentCandidates = Collections.unmodifiableMap(assignmentCandidates);
  }

  record NodeValue<T>(T value, int capacity, long priority, boolean required) {}
}
