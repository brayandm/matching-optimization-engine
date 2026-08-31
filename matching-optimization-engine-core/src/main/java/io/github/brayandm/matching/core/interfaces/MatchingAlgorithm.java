package io.github.brayandm.matching.core.interfaces;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Solves matching problems independently of the engine's reservation lifecycle. */
public interface MatchingAlgorithm {
  /** {@return the algorithm implemented by this adapter} */
  AlgorithmPolicy algorithm();

  /**
   * Solves an immutable matching problem.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> candidate ID type
   * @param problem nodes and candidate assignments to optimize
   * @param objective primary objective and any cost tie-break
   * @return solver status and selected candidate counts
   */
  <LID, RID, CID> Solution<CID> solve(Problem<LID, RID, CID> problem, ObjectivePolicy objective);

  /**
   * Capacity and coverage settings for a participant.
   *
   * @param capacity available units
   * @param priority cost bonus applied once if covered
   * @param minParticipations minimum selected assignment uses, which may exceed the available
   *     capacity if the node cannot satisfy the minimum
   */
  record Node(int capacity, double priority, int minParticipations) {
    /** Validates node limits and priority. */
    public Node {
      if (capacity < 0) throw new IllegalArgumentException("Capacity must be nonnegative");
      if (minParticipations < 0) {
        throw new IllegalArgumentException("Minimum participations must be nonnegative");
      }
      if (!Double.isFinite(priority) || priority < 0) {
        throw new IllegalArgumentException("Priority must be finite and nonnegative");
      }
    }
  }

  /**
   * An atomic assignment with a bound on how many times it can be selected.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param leftIds participating left nodes
   * @param rightIds participating right nodes
   * @param maxUses available number of whole uses
   * @param cost cost per use, multiplied by the number of selected uses
   */
  record AssignmentCandidate<LID, RID>(
      Set<LID> leftIds, Set<RID> rightIds, int maxUses, double cost) {
    /** Copies participant sets and validates the candidate. */
    public AssignmentCandidate {
      leftIds = Set.copyOf(leftIds);
      rightIds = Set.copyOf(rightIds);
      if (leftIds.isEmpty() || rightIds.isEmpty()) {
        throw new IllegalArgumentException("Both sides must contain at least one participant");
      }
      if (maxUses < 0) throw new IllegalArgumentException("Uses must be nonnegative");
      if (!Double.isFinite(cost)) throw new IllegalArgumentException("Cost must be finite");
    }
  }

  /**
   * The complete immutable input for an optimization run.
   *
   * @param <LID> left node ID type
   * @param <RID> right node ID type
   * @param <CID> candidate ID type
   * @param left left nodes by ID
   * @param right right nodes by ID
   * @param assignmentCandidates assignment candidates by ID
   */
  record Problem<LID, RID, CID>(
      Map<LID, Node> left,
      Map<RID, Node> right,
      Map<CID, AssignmentCandidate<LID, RID>> assignmentCandidates) {
    /** Copies the input maps and validates participant references. */
    public Problem {
      left = Map.copyOf(left);
      right = Map.copyOf(right);
      assignmentCandidates = Map.copyOf(assignmentCandidates);
      for (var entry : assignmentCandidates.entrySet()) {
        var assignmentCandidate = entry.getValue();
        if (!left.keySet().containsAll(assignmentCandidate.leftIds())
            || !right.keySet().containsAll(assignmentCandidate.rightIds())) {
          throw new IllegalArgumentException("Unknown participant in candidate: " + entry.getKey());
        }
      }
    }
  }

  /** Result status reported by a matching algorithm. */
  enum Status {
    /** The requested objective was proven optimal. */
    OPTIMAL,
    /** A valid selection was found without a proof of optimality. */
    FEASIBLE,
    /** No selection can satisfy the constraints. */
    INFEASIBLE,
    /** The solver returned no selection or proof of infeasibility. */
    NOT_SOLVED
  }

  /**
   * The solver outcome and its selected counts.
   *
   * @param <CID> candidate ID type
   * @param status solver outcome
   * @param selectedCounts positive counts by candidate ID, empty when no selection was found
   */
  record Solution<CID>(Status status, Map<CID, Integer> selectedCounts) {
    /** Copies the selected counts. */
    public Solution {
      Objects.requireNonNull(status);
      selectedCounts = Map.copyOf(selectedCounts);
    }
  }
}
