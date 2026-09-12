# Matching Optimization Engine Java API

Design draft for a reusable bipartite matching structure. `LID` and `RID` are
the ID types for the two sides, `A` and `B` are their domain value types, and
`CID` is the assignment candidate ID type.

Import the options classes from `io.github.brayandm.matching.core.options`.

## 1. Manage nodes and default assignment candidates

A `MatchingEngine<LID, A, RID, B, CID>` holds the base nodes and assignment candidates
used across runs. IDs must be non-null and stable. Each side has
its own ID space, so the same ID can exist on the left and on the right.
Assignment candidate IDs are unique within the base structure.

| Engine method                                                                                                              | Behavior                                                                                                                          |
| -------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `new MatchingEngine<LID, A, RID, B, CID>(DeepCloneFunction<A> leftNodeDeepClone, DeepCloneFunction<B> rightNodeDeepClone)` | Creates an empty engine. Both functions are required.                                                                             |
| `addLeftNode(LID id, A value, NodeOptions options)`                                                                        | Registers a left node. Rejects duplicate left IDs.                                                                                |
| `addRightNode(RID id, B value, NodeOptions options)`                                                                       | Registers a right node. Rejects duplicate right IDs.                                                                              |
| `updateLeftNode(LID id, A value)`                                                                                          | Replaces the value of an existing left node. Keeps its ID and options.                                                            |
| `updateRightNode(RID id, B value)`                                                                                         | Replaces the value of an existing right node. Keeps its ID and options.                                                           |
| `deleteLeftNode(LID id)`                                                                                                   | Deletes an existing left node if no default assignment candidate references it.                                                   |
| `deleteRightNode(RID id)`                                                                                                  | Deletes an existing right node under the same rule.                                                                               |
| `deleteLeftNode(LID id, NodeDeletionOptions options)`                                                                      | Deletes the left node and optionally its referencing assignment candidates.                                                       |
| `deleteRightNode(RID id, NodeDeletionOptions options)`                                                                     | Deletes the right node under the same policy.                                                                                     |
| `addAssignmentCandidate(AssignmentCandidate<LID, RID, CID> assignmentCandidate)`                                           | Registers a default assignment candidate. All referenced nodes must exist.                                                        |
| `updateAssignmentCandidateCost(CID id, long cost)`                                                                         | Replaces the cost of a registered assignment candidate and keeps its participants. Prepared snapshots retain their captured cost. |
| `deleteAssignmentCandidate(CID id)`                                                                                        | Removes an existing default assignment candidate.                                                                                 |

Use `setLeftNodeCapacity(id, capacity)`, `addLeftNodeCapacity(id, amount)`,
and `subtractLeftNodeCapacity(id, amount)` to change remaining capacity on the
left. The equivalent methods for the right use `Right` in their names. Remaining
capacity includes reserved units. Changes reject negative values and reductions
below the reserved amount. A reduction to zero applies `ExhaustedNodePolicy`.

Updates and deletions reject unknown IDs. Node deletion rejects references by
default. Pass `new NodeDeletionOptions().setDeleteReferencingAssignmentCandidates(true)`
to remove each referencing assignment candidate in full before deleting the node.
While the deletion is in progress, direct additions and deletions of assignment candidates involving
that node fail with `IllegalStateException`. A snapshot can capture the graph
between individual removals. Other participant nodes and previously prepared
runs keep their state.

Left and right node IDs implement `Comparable`. All IDs need stable equality and
hashing. Operations that need multiple locks acquire the participating left nodes
first, then the right nodes, using a fixed internal order within each side. Locks
are released in reverse. The participants protect the assignment candidate
throughout the operation.

Import `DeepCloneFunction` from `io.github.brayandm.matching.core.functions`.

```java
@FunctionalInterface
public interface DeepCloneFunction<T> {
    T deepClone(T value);
}
```

Use `engine.addPairNode(id, leftId, rightId)` to register a simple pair or
`session.addPairNode(id, leftId, rightId)` to add it to the current session only.
Use `AssignmentCandidate.pair(id, leftId, rightId)` to build the candidate separately.
For assignments involving groups, use
`new AssignmentCandidate<>(id, leftIds, rightIds)`. The engine stores a
copy at registration and `deepCopy()` copies the current cost into a separate
instance. The stable IDs and immutable ID sets can be shared.

Candidates default to one use at zero cost. Pass `AssignmentCandidateOptions`
to configure either value. For example,
`engine.addPairNode(id, leftId, rightId, new AssignmentCandidateOptions().setMaxUses(3))`
allows up to three uses at zero cost. `setCost(long)` sets the signed cost per
use. Pair factories and the group constructor accept the same options.
For generated pairs, `PairAssignmentCandidateOptions.setPairMaxUses(...)`
sets the limit from the two node values.

Create node options with `new NodeOptions()`.

| Setter                                        | Meaning                                                                                         |
| --------------------------------------------- | ----------------------------------------------------------------------------------------------- |
| `setCapacity(int capacity)`                   | Maximum number of selected assignment candidates that may include the node. Defaults to `1`.    |
| `setPriority(long priority)`                  | Nonnegative cost bonus awarded once per covered node. Defaults to `0`.                          |
| `setMinParticipations(int minParticipations)` | Sets the minimum number of selected assignment uses when the node is in scope. Defaults to `0`. |

An assignment candidate connects two nonempty subsets and is selected as a
whole. It consumes one unit of capacity from each participant and carries one
signed cost for the entire group or pair.

## 2. Open a run and filter its nodes

`createMatchingSession` returns a `MatchingSession`. All filters and assignment candidate operations return the same prepared match. Call them in any order.

| Method                                                              | Behavior                                                          |
| ------------------------------------------------------------------- | ----------------------------------------------------------------- |
| `createMatchingSession()`                                           | Prepares a match with the default options.                        |
| `createMatchingSession(MatchPreparationOptions<LID, RID> options)`  | Captures a run using the supplied preparation options.            |
| `addLeftNodeFilter(Predicate<A> filter)`                            | Narrows the selected left nodes. Multiple filters must all pass.  |
| `addRightNodeFilter(Predicate<B> filter)`                           | Narrows the selected right nodes. Multiple filters must all pass. |

Create preparation options with `new MatchPreparationOptions<>()`. Import
`NodeSelection` from `io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection`. Import the
three policy enums from `io.github.brayandm.matching.core.policies`.

| Setter                                                                  | Values and default                                                     |
| ----------------------------------------------------------------------- | ---------------------------------------------------------------------- |
| `setLeftNodeSelection(NodeSelection<LID> selection)`                    | `NodeSelection.all()` (default) or `NodeSelection.only(Set<LID> ids)`. |
| `setRightNodeSelection(NodeSelection<RID> selection)`                   | `NodeSelection.all()` (default) or `NodeSelection.only(Set<RID> ids)`. |
| `setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy mode)` | `INCLUDE` (default) or `EXCLUDE`.                                      |
| `setSnapshotMode(SnapshotLockPolicy mode)`                              | `GLOBAL_LOCK` (default) or `PER_ELEMENT_LOCK`.                         |
| `setMissingNodePolicy(MissingNodePolicy policy)`                        | `FAIL_IF_EXPLICIT` (default), `FAIL`, or `IGNORE`.                     |

An included default assignment candidate is eligible only if **every**
participant remains in scope after node filtering. The solver enforces minimums
for nodes in the final scope.

| Snapshot mode      | Guarantee                                                                                                                                                                                                                                                                         |
| ------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GLOBAL_LOCK`      | Holds the exclusive graph lock while copying all selected nodes and any included default assignment candidates. Adding, updating or deleting any base graph element must wait until copying finishes. The snapshot represents one revision.                                       |
| `PER_ELEMENT_LOCK` | Copies the IDs of all-node selections from the concurrent registries, then copies each selected node under its own lock and copies default assignment candidates from the concurrent registry.                                                                                    |

In either snapshot mode, `FAIL` throws an `IllegalArgumentException` with the
side and ID of a missing node, and `IGNORE` skips it and continues.
`FAIL_IF_EXPLICIT` preserves the default behavior: it fails for missing IDs
from `NodeSelection.only(...)` and skips missing IDs from `NodeSelection.all()`.

Mutations share the graph lock and can run concurrently. A global snapshot
takes that lock exclusively.

With `PER_ELEMENT_LOCK`, concurrent additions can appear while the IDs are
being collected. IDs added after collection are outside the run. If a collected ID is missing when its node is captured, the policy
applies. A default assignment candidate is eligible only if all its participants
were captured. The completed snapshot is isolated from later mutations even when
its elements were observed at different times.

The engine releases its locks before running caller filters or the solver.
Updates and deletions after capture leave the prepared run's snapshot intact.

## 3. Add assignment candidates for this run

Each call uses the nodes currently in the prepared match. You can add explicit
assignment candidates and generate pairs multiple times, before or after
filtering. A later node filter removes any assignment candidate that loses a
participant, including previously generated pairs.

| Method                                                                                          | Behavior                                                                                    |
| ----------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| `addAssignmentCandidate(AssignmentCandidate<LID, RID, CID> assignmentCandidate)`                | Adds a pair or group. All participants must be in the current node scope.                   |
| `generatePairAssignmentCandidates(PairAssignmentCandidateOptions<LID, A, RID, B, CID> options)` | Generates pair assignment candidates using the filters, cost and ID functions in `options`. |

Create generation options with `new PairAssignmentCandidateOptions<>()`.

| Setter                                                   | Behavior                                                               |
| -------------------------------------------------------- | ---------------------------------------------------------------------- |
| `setLeftNodeFilter(Predicate<A> filter)`                 | Optional. Limits which left nodes participate in this generation.      |
| `setRightNodeFilter(Predicate<B> filter)`                | Optional. Limits which right nodes participate in this generation.     |
| `setPairNodeFilter(BiPredicate<A, B> filter)`            | Optional. Tests each combination after applying the node filters.      |
| `setPairNodeCost(ToLongBiFunction<A, B> cost)`           | Optional. Computes the cost from the two node values. Defaults to `0`. |
| `setPairMaxUses(ToIntBiFunction<A, B> maxUses)`          | Optional. Computes a positive use limit. Defaults to `1`.              |
| `setAssignmentCandidateId(BiFunction<LID, RID, CID> id)` | Required. Computes the assignment candidate ID from the two node IDs.  |

An omitted generation filter accepts all its inputs. Every generated assignment candidate
contains exactly one left node and one right node.

Default, explicit and generated assignment candidates can coexist, with unique
assignment candidate IDs among the current assignment candidates. If a generation
call fails, it adds none of its pairs. The generation filters apply only to
that call. They leave the run's node scope and existing assignment candidates
intact. With `a` left nodes and `b` right nodes passing the generation filters,
the method tests `a × b` pairs. The worst case is still `|A| × |B|` when all
nodes pass.

## 4. Filter assignment candidates

| Method                                                                               | Behavior                                                                                                                                           |
| ------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| `addAssignmentCandidateFilter(Predicate<AssignmentCandidate<LID, RID, CID>> filter)` | Keeps assignment candidates that pass the filter, including default, explicit and generated assignment candidates. Multiple filters must all pass. |

The filter applies to the assignment candidates present when called. You can
apply more filters or add new assignment candidates afterwards. A rejected
group assignment candidate is removed as a whole.

Use `addLeftNodeIdFilter`, `addRightNodeIdFilter` and
`addAssignmentCandidateIdFilter` to filter by ID. The node filters also remove
candidates that lose a participant. Use `session.addLeftNode` and
`session.addRightNode` to add nodes that exist only in the session. Their values
are cloned using the corresponding engine copy function. A local node or
candidate cannot reuse an ID captured from the motor, even after filtering it out.

## 5. Create a result and consume capacity

Pass the selected assignment candidate IDs to `session.createResult(ids)`.
This finishes the session and returns a `MatchingResult` with the selected
assignment candidates in input order. The selected IDs must be distinct and
fit the capacity captured by the session. Use this method when you already
have a selection and validate any configured participation minimums yourself.
Use `session.solve(options)` to let a solver choose a selection that satisfies
those minimums.

Use `session.createResult(Map.of("inspection", 2))` to select two uses of
one candidate. `result.selectedAssignmentCounts()` reports the selected
quantities. `consume(id)` and `release(id)` apply to all selected uses for
that ID. Each use counts against the capacity of every participating node.

A registered candidate has shared uses. On a captured candidate, `maxUses()`
reports remaining uses including reservations, and `availableUses()` reports
the unreserved uses at capture time. With auto-reservation,
`createResult` reserves the selected uses of registered candidates. If any of
those uses are no longer available, result creation closes the session,
releases its node reservations and throws `CapacityReservationException`.
With manual consumption, availability is
checked when consuming. Consumption permanently spends the selected shared
uses. Releasing pending uses returns them to other sessions. Registered
candidates with pending reservations cannot be deleted.

Candidates added or generated in the session have a local limit for selection.
Only registered nodes and candidates have shared units to reserve. If a local
candidate includes a shared node, consuming it still uses that node's capacity.

Set `MatchPreparationOptions.setNodeConsumptionPolicy(...)` with
`NodeConsumptionPolicy` from `core.policies`.

| Policy                                    | When the session is created                  | When the result is created                              |
| ----------------------------------------- | -------------------------------------------- | ------------------------------------------------------- |
| `MANUAL_CONSUME`                          | No capacity is reserved.                     | The caller can try to consume each selection.           |
| `AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE` | All captured available units are reserved.   | Unused units are released. The caller decides the rest. |
| `AUTO_RESERVE_AUTO_CONSUME` (default)     | All captured available units are reserved.   | Selected units are consumed and unused units released.  |

If the captured capacity cannot be reserved, `createMatchingSession` throws
`CapacityReservationException` before returning a session. It acquires participant locks
in a fixed order and validates both sides before reserving any units.

Each selected use takes one unit from each participant.
Consuming decreases remaining capacity. Releasing frees reserved units and
discards the selection. The default engine policy is `DELETE`. Pass engine
options with `KEEP` to retain nodes with zero remaining capacity:

```java
var engine = new MatchingEngine<Integer, Worker, Long, Job, String>(
    workerCopy, jobCopy,
    new MatchingEngineOptions().setExhaustedNodePolicy(ExhaustedNodePolicy.KEEP));
```

`DELETE` removes exhausted nodes and all assignment candidates that reference
them once they have zero remaining capacity and zero reserved units. Releasing
a reservation leaves the units available. Nodes registered with zero capacity
stay registered until explicitly removed.

Other sessions capture the remaining unreserved capacity. Automatic
reservation fails if the captured capacity is no longer available.

```java
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import java.util.List;

class MatchingExample {
  static boolean consumeInspection(MatchingEngine<Integer, ?, Long, ?, String> engine) {
    var options = new MatchPreparationOptions<Integer, Long>();
    options.setNodeConsumptionPolicy(NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    try (var session = engine.createMatchingSession(options)) {
      var result = session.createResult(List.of("inspection", "service-bundle"));
      return result.consume("inspection");
    }
  }
}
```

Use `consume()` or `release()` for all pending assignment candidates and pass
an ID for one assignment candidate. A failed consume returns `false` and
changes no capacity. Closing a session before result creation releases its
initial reservation. After result creation, closing the session closes its result
and releases the pending reservations. In the example, this releases the
`service-bundle` reservation and preserves the consumed `inspection` capacity.
Close the result explicitly to release pending reservations sooner. The selected
assignments remain available after closing. Calls to `consume` or `release` on
a closed result throw `IllegalStateException`. Explicit node deletion rejects
nodes with reserved capacity.

## 6. Solve a session

`session.solve(SolveOptions options)` uses the nodes and assignment candidates
currently in the session. `SolveOptions` defaults to `AUTO` and
`MAXIMIZE_COVERAGE`. Each solver module supplies an adapter on the runtime
classpath. Install the modules for the algorithms your application needs.

| Algorithm           | Supported problems                                                                                      |
| ------------------- | ------------------------------------------------------------------------------------------------------- |
| `HOPCROFT_KARP`     | Unit-capacity pairs when cardinality determines the objective and nodes have no participation minimums. |
| `HUNGARIAN`         | Unit-capacity pairs with optional costs and node priorities, without participation minimums.            |
| `MIN_COST_MAX_FLOW` | Pairs with capacities, repeated uses, participation minimums, costs, and node priorities.               |
| `MIP`               | All supported problem features, including atomic groups, through SCIP.                                  |

An explicit algorithm request throws `UnsupportedSolverException` when its
adapter is unavailable or lacks a required capability. `AUTO` throws that
exception when the classpath has no compatible adapter.

| Objective                                    | Behavior                                                                 |
| -------------------------------------------- | ------------------------------------------------------------------------ |
| `MAXIMIZE_COVERAGE`                          | Maximizes total candidate uses.                                          |
| `MAXIMIZE_LEFT_COVERAGE`                     | Maximizes total left node participations.                                |
| `MAXIMIZE_RIGHT_COVERAGE`                    | Maximizes total right node participations.                               |
| `MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST`       | Maximizes total candidate uses, then minimizes adjusted cost.            |
| `MAXIMIZE_LEFT_COVERAGE_THEN_MINIMIZE_COST`  | Maximizes total left node participations, then minimizes adjusted cost.  |
| `MAXIMIZE_RIGHT_COVERAGE_THEN_MINIMIZE_COST` | Maximizes total right node participations, then minimizes adjusted cost. |

The total coverage objectives count every use, including repeat uses of a candidate.
The side-specific objectives multiply each candidate's selected use count by
its number of participants on that side and sum those contributions. For
example, two uses of a candidate with two left participants contribute four
left participations. For pair candidates, each use contributes one to each side.

The solver enforces the minimum participations of each in-scope node. Every use
of an assignment counts once for each participant, including repeated uses of
the same assignment. The minimum must be between zero and the configured
capacity when the node is added. If the available capacity or assignments
cannot meet an in-scope minimum, the solver returns `INFEASIBLE`.

Adjusted cost equals the total cost of the selected assignment candidates minus
the priority of each covered node, counted once.

`solve()` returns a `MatchingSolveResult`. Its `result()` contains a
session-owned `MatchingResult` for `OPTIMAL` or `FEASIBLE` outcomes. For
`INFEASIBLE` or `NOT_SOLVED`, it is empty and the session remains open.

```java
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;

class SolveExample {
  static void solveAndConsume(MatchingEngine<Integer, ?, Long, ?, String> engine) {
    var preparation = new MatchPreparationOptions<Integer, Long>();
    preparation.setNodeConsumptionPolicy(NodeConsumptionPolicy.AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE);
    var solveOptions = new SolveOptions();
    solveOptions.setAlgorithm(AlgorithmPolicy.MIP);
    solveOptions.setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    try (var session = engine.createMatchingSession(preparation)) {
      var solved = session.solve(solveOptions);
      solved.result().ifPresent(result -> result.consume());
    }
  }
}
```

The SCIP adapter supports atomic groups, whole-use capacities and decimal
objective coefficients. `solve()` prepares the solver data internally and applies
the selection using the session's existing reservation and validation rules.

### Use a custom solver

Implement `MatchingAlgorithm` from the core module. Its default solver ID is
the fully qualified implementation class name. Override `solverId()` for a
stable configuration identifier and declare the supported capabilities.
To use an instance directly, pass it to both planning and solving through
the same options.

```text
var options = new SolveOptions().setSolver(new FastMatchingSolver());
var plan = session.plan(options);
var result = session.solve(options);
```

To include the solver in `AUTO`, call
`engine.registerSolver(new FastMatchingSolver())` or distribute it as a
`ServiceLoader` provider for `MatchingAlgorithm`. Use `setSolverId(id)` to
choose a registered or discovered solver from configuration. Solver IDs must
be unique. When an adapter supports finite deadlines, it must override
`supportsTimeLimit()` and implement the deadline-aware `solve` overload.
The session checks solver selections against the captured candidate and node
limits before reserving or consuming capacity.

### Limit solver runtime

Set a time limit with `new SolveOptions().setTimeLimit(Duration.ofSeconds(2))`.
The budget starts when the selected adapter begins, after session planning.
SCIP shares the budget between coverage and cost. The built-in Java solvers
check the deadline between optimization steps and preserve completed selections.

If time runs out, `FEASIBLE` carries a selection that satisfies the constraints
without a proof of optimality. `NOT_SOLVED` means no feasible selection is
available and leaves the session open for another solve. A zero duration
requests an immediate stop. The default is unlimited.

The deadline is cooperative. Native solver startup, a step already in progress,
and collecting or reserving the result can extend the total call beyond the
configured duration.

### Preview the execution plan

`session.plan(SolveOptions options)` reports the chosen algorithm, objective,
required capabilities, estimated work, estimated runtime in seconds, and the
calibration CPU when known. It uses the same selection rules as
`solve()` and leaves the session and its reservations untouched. Both methods
analyze the current session, so filtering nodes or adding candidates can change
the plan.

`MatchingAlgorithm.Problem.requiredCapabilities(objective)` extracts the
requirements from the captured problem. Coverage-only objectives ignore
costs and priorities. Each adapter declares its supported features through
`capabilities()` and returns a nonnegative, finite work estimate through
`estimateComplexity(problem, objective)`. `AUTO` selects the lowest estimate
among installed adapters that support every required feature. Built-in
adapters multiply their operation estimate by a measured calibration constant.
`plan.estimatedSeconds()` converts the calibrated estimate into an approximate
solve duration in seconds. Use `plan.formattedEstimatedTime()` to display compact
estimates such as `240 µs`, `3.2 s`, or `12 min`. Months and years use an
average 365.25-day year. `plan.calibrationCpu()` reports the hardware used for
calibration. The bundled adapters were measured on an Intel Core Ultra 7 258V.
Estimates describe the reference CPU and can vary on other hardware. See the
[benchmark report](benchmark/README.md) for the workloads and measurements.

With automatic selection, `plan.alternatives()` lists the other algorithms.
Installed and compatible adapters appear first, ordered by estimated runtime.
They report a longer estimate or an equal estimate resolved by the planner's
tie-break. Algorithms without an adapter on the runtime classpath are marked
`NOT_INSTALLED` and have no runtime estimate. Their missing capabilities, if
any, come from the bundled adapter's feature set. All options missing required
capabilities appear last. An explicit selection limits planning to the requested algorithm, solver ID, or
solver instance.

```text
var options = new SolveOptions()
    .setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
var plan = session.plan(options);
System.out.println(plan); // Short units, such as 1 s.
System.out.println(plan.toString(MatchingPlan.TimeFormat.LONG)); // 1 second.
System.out.println(plan.estimatedSeconds());
for (var alternative : plan.alternatives()) {
  System.out.println(alternative.algorithm() + " " + alternative.reason().description());
}
```

## Exceptions applications can handle

These exceptions are in `io.github.brayandm.matching.core.exceptions`.

| Exception                                 | When it is thrown                                                                                               |
| ----------------------------------------- | --------------------------------------------------------------------------------------------------------------- |
| `NodeNotFoundException`                   | A node is absent during a registry operation or session capture with a missing-node policy that rejects it.     |
| `NodeDeletionInProgressException`         | A node marked for deletion still exists and blocks a mutation.                                                  |
| `AssignmentCandidateNotFoundException`    | A registered candidate is absent when updating its cost or deleting it.                                         |
| `ReservationConflictException`            | Existing reservations block deletion or a capacity reduction.                                                   |
| `NodeReferencedException`                 | Registered candidates block a node deletion with cascading disabled. The exception exposes their IDs.           |
| `InsufficientNodeCapacityException`       | A subtraction exceeds the node's remaining capacity. The exception exposes the remaining and requested amounts. |
| `ConcurrentMatchingModificationException` | A concurrent change blocks a mutation, including candidate replacement and ongoing node deletion.               |
| `CapacityReservationException`            | A session or result cannot acquire the required node or candidate capacity.                                     |
| `UnsupportedSolverException`              | The requested solver is unavailable or incompatible, or automatic selection finds no compatible adapter.        |

## Options and immutability

Each options setter mutates its object and returns `this` for chaining. The
engine copies the settings when it registers a node, prepares a run or receives
a generation call. Later setter calls affect only future uses. Configure each
options object from one thread at a time, including when passing it to the engine.
Operations on the same prepared match run one at a time, including their
callbacks. Each call is synchronized independently. A chain of calls can
interleave with calls from another thread.

The generation snapshot copies function references. Filters, cost functions and
ID functions should use immutable captured data or other thread-safe state.

The engine uses the corresponding deep-clone function when it registers or
updates a node and again when it prepares a run. Updates replace the stored
value atomically. Session preparation captures the node state under locks and
clones the captured values after releasing those locks. Each function must
return a non-null value that shares no mutable state with its input. It may
reuse immutable values. The caller must
keep the input stable during registration or update and provide functions safe
to call concurrently. Java requires both functions at construction time. The
caller is responsible for their deep-copy behavior.

## Example

Assume `matchingEngine` has type
`MatchingEngine<Integer, Worker, Long, Job, String>`.

```java
void prepareJobMatch(MatchingEngine<Integer, Worker, Long, Job, String> matchingEngine,
               Worker ana, Job job1, Job job2) {
    matchingEngine.addLeftNode(1, ana, new NodeOptions().setCapacity(2).setPriority(25));
    matchingEngine.addRightNode(10L, job1, new NodeOptions().setMinParticipations(1));
    matchingEngine.addRightNode(20L, job2, new NodeOptions());
    matchingEngine.addAssignmentCandidate(new AssignmentCandidate<>(
        "ana-job-1", Set.of(1), Set.of(10L), 30));

    var run = matchingEngine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1))))
        .generatePairAssignmentCandidates(
            new PairAssignmentCandidateOptions<Integer, Worker, Long, Job, String>()
                .setRightNodeFilter(Job::isOpenForNewAssignments)
                .setPairNodeFilter(Worker::canDo)
                .setPairNodeCost(Worker::estimatedMinutesFor)
                .setAssignmentCandidateId((workerId, jobId) -> "generated:" + workerId + ":" + jobId))
        .addLeftNodeFilter(Worker::isAvailable)
        .addAssignmentCandidateFilter(assignmentCandidate -> assignmentCandidate.cost() <= 60);
}
```

To replace a node value, prepare a per-element snapshot, and then remove the node
from the shared structure:

```java
void matchBeforeRemoval(MatchingEngine<Integer, Worker, Long, Job, String> matchingEngine,
                        Worker updatedAna) {
    matchingEngine.updateLeftNode(1, updatedAna);

    var run = matchingEngine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1)))
            .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK));

    matchingEngine.deleteAssignmentCandidate("ana-job-1");
    matchingEngine.deleteLeftNode(1);

}
```

## Advanced example

A dispatch engine reuses its workers, jobs and default assignment candidates
across several prepared matches. The example shows updates, local assignment
candidates and a snapshot that survives deletions.

```java
record Worker(boolean available, Set<String> skills, long hourlyCost) {
    Worker {
        skills = Set.copyOf(skills);
    }

    boolean canDo(Job job) {
        return skills.contains(job.skill());
    }

    long costFor(Job job) {
        return hourlyCost * job.hours();
    }
}

record Job(String skill, boolean open, boolean allowGeneratedPairs, int hours) {}

void runDispatchExamples() {
    var engine = new MatchingEngine<Integer, Worker, Long, Job, String>(
        worker -> new Worker(worker.available(), worker.skills(), worker.hourlyCost()),
        job -> new Job(job.skill(), job.open(), job.allowGeneratedPairs(), job.hours()));

    // Register the shared structure once.
    engine.addLeftNode(1, new Worker(true, Set.of("electrical"), 30),
        new NodeOptions().setCapacity(2).setPriority(25));
    engine.addLeftNode(2, new Worker(true, Set.of("mechanical"), 25),
        new NodeOptions());
    engine.addLeftNode(3, new Worker(false, Set.of("electrical"), 20),
        new NodeOptions());

    engine.addRightNode(10L, new Job("electrical", true, false, 1),
        new NodeOptions().setMinParticipations(1));
    engine.addRightNode(20L, new Job("mechanical", true, true, 1),
        new NodeOptions().setPriority(10));
    engine.addRightNode(30L, new Job("electrical", true, true, 1),
        new NodeOptions());
    engine.addRightNode(40L, new Job("electrical", false, true, 1),
        new NodeOptions());

    engine.addAssignmentCandidate(new AssignmentCandidate<>(
        "inspection", Set.of(1), Set.of(10L), 30));
    engine.addAssignmentCandidate(new AssignmentCandidate<>(
        "closed-job", Set.of(1), Set.of(40L), 15));

    // Run 1. Mix defaults, generated pairs and a one-off group assignment candidate.
    var dispatch = engine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1, 2, 3))))
        .addLeftNodeFilter(Worker::available)
        .addRightNodeFilter(Job::open)
        .generatePairAssignmentCandidates(
            new PairAssignmentCandidateOptions<Integer, Worker, Long, Job, String>()
                .setLeftNodeFilter(worker -> worker.hourlyCost() <= 30)
                .setRightNodeFilter(Job::allowGeneratedPairs)
                .setPairNodeFilter(Worker::canDo)
                .setPairNodeCost(Worker::costFor)
                .setAssignmentCandidateId((workerId, jobId) -> "dispatch:" + workerId + ":" + jobId))
        .addAssignmentCandidate(new AssignmentCandidate<>(
            "service-bundle", Set.of(1, 2), Set.of(20L, 30L), 40))
        .addAssignmentCandidateFilter(assignmentCandidate -> assignmentCandidate.cost() <= 60)
        .addAssignmentCandidateFilter(
            assignmentCandidate -> assignmentCandidate.rightIds().size() <= 2);

    // Replace the worker's rate and the job's duration before preparing a new run.
    engine.updateLeftNode(1, new Worker(true, Set.of("electrical"), 28));
    engine.updateRightNode(30L, new Job("electrical", true, true, 2));

    // Run 2. Price every pair in a narrower scope using the updated values.
    var freshQuote = engine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME)
            .setLeftNodeSelection(NodeSelection.only(Set.of(1)))
            .setRightNodeSelection(NodeSelection.only(Set.of(10L, 30L)))
            .setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy.EXCLUDE)
            .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK))
        .generatePairAssignmentCandidates(
            new PairAssignmentCandidateOptions<Integer, Worker, Long, Job, String>()
                .setPairNodeCost(Worker::costFor)
                .setAssignmentCandidateId((workerId, jobId) -> "quote:" + workerId + ":" + jobId));

    // Run 3. Capture the nodes and default assignment candidates before cleanup.
    var beforeCleanup = engine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME));
    engine.deleteAssignmentCandidate("closed-job");
    engine.deleteRightNode(40L);
    engine.deleteLeftNode(3);

    // beforeCleanup still contains both default assignment candidates.

    // Run 4. A new run sees the cleaned-up structure.
    var defaultsOnly = engine.createMatchingSession(
        new MatchPreparationOptions<Integer, Long>()
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME));
    // Contains inspection. The service bundle and generated pairs were local
    // to their respective matches.
}
```
