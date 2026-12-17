# Matching Optimization Engine

Matching Optimization Engine is a Java 21 library for matching two sets of
participants. It supports simple pairs, atomic group assignments, capacities,
minimum participation, and cost optimization. A session captures the inputs
for one run. The engine can select a solver automatically and manage the
capacity reserved by its result.

**[Project website](https://brayandm.github.io/matching-optimization-engine/)**

- [First match](#write-your-first-match)
- [Installation](#install-with-gradle)
- [Public API](#public-api-reference)
- [Online Java reference](https://brayandm.github.io/matching-optimization-engine/api/)
- [Custom solvers](#write-your-own-solver)
- [Domain examples](#work-with-domain-objects)
- [Advanced example](#advanced-example)
- [Delivery simulation](#delivery-simulation)
- [Local development](#try-a-local-development-build)

## Write your first match

Install the solver bundle from Maven Central using
[Gradle](#install-with-gradle) or [Maven](#install-with-maven). Then add a class named
`MatchingEngineExample.java`. This example selects the cheaper candidate
between two equally good coverage options. The default session consumes the
selected capacity automatically.

```java
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;

class MatchingEngineExample {
  public static void main(String[] args) {
    var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
    engine.addLeftNode(1, "Ana", new NodeOptions());
    engine.addRightNode(10, "Inspection", new NodeOptions());
    engine.addRightNode(20, "Review", new NodeOptions());
    engine.addPairNode("inspection", 1, 10, 2);
    engine.addPairNode("review", 1, 20, 5);

    var options = new SolveOptions();
    options.setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
    try (var session = engine.createMatchingSession()) {
      System.out.println(session.plan(options));
      var solved = session.solve(options);
      System.out.println(solved.status());
      solved.result().ifPresent(result -> System.out.println(result.selectedAssignmentCounts()));
    }
  }
}
```

**Dependency version:** `0.2.1`

## Install with Gradle

Add the Maven Central bundle dependency to your application's `build.gradle.kts`.
Use Java 21 or newer.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("io.github.brayandm:matching-optimization-engine-solver:0.2.1")
}
```

## Install with Maven

Add the bundle to the dependencies in your application's `pom.xml`.

```xml
<dependency>
    <groupId>io.github.brayandm</groupId>
    <artifactId>matching-optimization-engine-solver</artifactId>
    <version>0.2.1</version>
</dependency>
```

The bundle installs `core` and all six adapters for `AUTO`.

## Modules

| Module                                         | Java package or purpose                      |
| ---------------------------------------------- | -------------------------------------------- |
| `matching-optimization-engine-solver`          | Bundle that installs all six adapters        |
| `matching-optimization-engine-core`            | `io.github.brayandm.matching.core`           |
| `matching-optimization-engine-hopcroft-karp`   | `io.github.brayandm.matching.hopcroftkarp`   |
| `matching-optimization-engine-hungarian`       | `io.github.brayandm.matching.hungarian`      |
| `matching-optimization-engine-mincost-maxflow` | `io.github.brayandm.matching.mincostmaxflow` |
| `matching-optimization-engine-scip`            | `io.github.brayandm.matching.milp`           |
| `matching-optimization-engine-cp-sat`          | `io.github.brayandm.matching.cpsat`          |
| `matching-optimization-engine-highs`           | `io.github.brayandm.matching.highs`          |

Each solver module registers its own adapter for automatic selection. SCIP,
CP-SAT, and HiGHS load their native backend through OR-Tools when called.
SCIP users migrating from the former MILP artifact should change their
dependency to `matching-optimization-engine-scip` and select it with
`AlgorithmPolicy.SCIP` or the solver ID `scip`.

## Select individual modules with Gradle

Add the modules you need to your application's `build.gradle.kts`.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("io.github.brayandm:matching-optimization-engine-core:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-hopcroft-karp:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-hungarian:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-mincost-maxflow:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-scip:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-cp-sat:0.2.1")
    implementation("io.github.brayandm:matching-optimization-engine-highs:0.2.1")
}
```

## Select individual modules with Maven

Add the modules you need to your application's `pom.xml`.

```xml
<dependencies>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-core</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-hopcroft-karp</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-hungarian</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-mincost-maxflow</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-scip</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-cp-sat</artifactId>
        <version>0.2.1</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-highs</artifactId>
        <version>0.2.1</version>
    </dependency>
</dependencies>
```

## Public API reference

`MatchingEngine<LID, A, RID, B, CID>` and `MatchingSession<LID, A, RID, B, CID>`
use left and right IDs `LID` and `RID`, domain values `A` and `B`, and
candidate IDs `CID`. The public model types are in
`io.github.brayandm.matching.core`, options are in `core.options`, and enums
are in `core.policies` under the same base package.

### Manage nodes and default assignment candidates

A `MatchingEngine<LID, A, RID, B, CID>` holds the base nodes and assignment candidates
used across runs. IDs must be non-null and stable. Each side has
its own ID space, so the same ID can exist on the left and on the right.
Assignment candidate IDs are unique within the base structure.

| Engine method                                                                                                              | Behavior                                                                                                                          |
| -------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `new MatchingEngine<LID, A, RID, B, CID>(DeepCloneFunction<A> leftNodeDeepClone, DeepCloneFunction<B> rightNodeDeepClone)` | Creates an empty engine. Both functions are required.                                                                             |
| `new MatchingEngine(leftCopy, rightCopy, MatchingEngineOptions options)`                                                   | Creates an engine with an explicit exhausted-node policy.                                                                         |
| `registerSolver(MatchingAlgorithm solver)`                                                                                 | Registers a custom solver for this engine's automatic selection and lookup by ID.                                                 |
| `addPairNode(id, leftId, rightId[, costOrOptions])`                                                                        | Registers a pair with default settings, a signed cost, or `AssignmentCandidateOptions`.                                           |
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

An `AssignmentCandidate` exposes `id()`, `leftIds()`, `rightIds()`, `cost()`,
`maxUses()`, `availableUses()`, and `deepCopy()`. The group constructors and
`pair(...)` factories let you supply defaults, a cost, or
`AssignmentCandidateOptions`. Use `getCost()` and `getMaxUses()` to read those
options. A configured use limit must be positive.

Create node options with `new NodeOptions()`.

| Setter                                        | Meaning                                                                                         |
| --------------------------------------------- | ----------------------------------------------------------------------------------------------- |
| `setCapacity(int capacity)`                   | Maximum number of selected candidate uses that may include the node. Defaults to `1`.           |
| `setPriority(long priority)`                  | Nonnegative cost bonus awarded once per covered node. Defaults to `0`.                          |
| `setMinParticipations(int minParticipations)` | Sets the minimum number of selected assignment uses when the node is in scope. Defaults to `0`. |

Read node settings with `getCapacity()`, `getPriority()`, and
`getMinParticipations()`. `NodeDeletionOptions.isDeleteReferencingAssignmentCandidates()`
reports whether cascading deletion is enabled. `MatchingEngineOptions.getExhaustedNodePolicy()`
reports whether exhausted nodes are kept or deleted.

An assignment candidate connects two nonempty subsets and is selected as a
whole. It consumes one unit of capacity from each participant and carries one
signed cost for the entire group or pair.

### Index nodes by domain properties

Register any number of named indexes on either side. Each name is unique
within its side. Both sides can use `"hexagon"` independently.

```java
record HexagonId(int q, int r) {}
record Courier(HexagonId hexagonId, String vehicle, String zone) {}
record Order(HexagonId hexagonId, int priority, Instant createdAt) {}

var engine = new MatchingEngine<Long, Courier, Long, Order, String>(v -> v, v -> v);

engine.createLeftHashIndex("hexagon", Courier::hexagonId);
engine.createLeftHashIndex("vehicle", Courier::vehicle);
engine.createRightHashIndex("hexagon", Order::hexagonId);
engine.createRightOrderedIndex("priority", Order::priority);
engine.createRightOrderedIndex("createdAt", Order::createdAt);
```

The extractor reads the key from the stored value. Registering an index
includes existing nodes. Adding, replacing or deleting a node updates all its
indexes, including when the engine deletes an exhausted node. Each key can
have several node IDs. Extractors must be side effect free and return nonnull,
stable keys.

```java
var center = new HexagonId(0, 0);
var east = new HexagonId(1, 0);
engine.addLeftNode(42L, new Courier(center, "bike", "north"), new NodeOptions());
engine.updateLeftNode(42L, new Courier(east, "bike", "north"));

var couriersAtEast = engine.findLeftIdsByIndex("hexagon", Set.of(east));
// couriersAtEast contains 42L after the position update.
```

Both index types accept a set of exact keys. Ordered indexes also accept an
inclusive range in natural or configured comparator order.

```java
var priority8 = engine.findRightIdsByIndex("priority", Set.of(8));
var chosenPriorities = engine.findRightIdsByIndex("priority", Set.of(2, 8, 20));
var priorityRange = engine.findRightIdsByIndex("priority", 2, 20);
var recentOrders = engine.findRightIdsByIndex("createdAt", from, to);
```

The exact lookup for `2, 8, 20` combines matches for those three keys. Every
lookup returns an immutable `Set` of IDs. An ordered index orders its keys
for range selection. The result set has no ordering guarantee.

#### Index combinations of properties

An immutable record works as a composite hash key. Its fields define the
combination matched by an exact query. Use as many fields as the query needs.

```java
record HexagonVehicle(HexagonId hexagon, String vehicle) {}
record HexagonVehicleZone(HexagonId hexagon, String vehicle, String zone) {}

engine.createLeftHashIndex("hexagonVehicle",
    courier -> new HexagonVehicle(courier.hexagonId(), courier.vehicle()));

engine.createLeftHashIndex("hexagonVehicleZone",
    courier -> new HexagonVehicleZone(
        courier.hexagonId(), courier.vehicle(), courier.zone()));

var bikes = engine.findLeftIdsByIndex("hexagonVehicle",
    Set.of(new HexagonVehicle(center, "bike")));

var northZoneBikes = engine.findLeftIdsByIndex("hexagonVehicleZone",
    Set.of(new HexagonVehicleZone(center, "bike", "north")));
```

Keep a separate `"hexagon"` index if you also search by that single field.
For an ordered composite key, pass a comparator to define the field order:

```java
record PriorityTime(int priority, Instant createdAt) {}

engine.createRightOrderedIndex("priorityTime",
    order -> new PriorityTime(order.priority(), order.createdAt()),
    Comparator.comparingInt(PriorityTime::priority)
        .thenComparing(PriorityTime::createdAt));

var recentPriority8 = engine.findRightIdsByIndex("priorityTime",
    new PriorityTime(8, from),
    new PriorityTime(8, to));
```

#### Prepare a match from index results

```java
var courierIds = engine.findLeftIdsByIndex("hexagon", courierHexagons);
var orderIds = engine.findRightIdsByIndex("hexagon", Set.of(center));

var preparation = new MatchPreparationOptions<Long, Long>()
    .setLeftNodeSelection(NodeSelection.only(courierIds))
    .setRightNodeSelection(NodeSelection.only(orderIds))
    .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
    .setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy.INCLUDE);

try (var session = engine.createMatchingSession(preparation)) {
    System.out.println(session.plan(new SolveOptions()));
}
```

When either side explicitly selects IDs, the engine looks up default
assignment candidates through its adjacency index. It opens only buckets
whose anchor nodes are on the selected sides, then checks all participants
of each candidate group. A preparation that selects all nodes on both sides
can traverse the full default candidate registry.

Each lookup returns a snapshot of the index at the time of that query. A
concurrent update between lookup and session capture may change a node's
index keys. If membership must be checked again, apply a session node filter
using the captured value. Use `MissingNodePolicy.IGNORE` if a selected ID
may be deleted before capture and should be skipped.

### Open a run and filter its nodes

`createMatchingSession` returns a `MatchingSession`. Filters and candidate operations return the same session and apply in call order.

| Method                                                             | Behavior                                                          |
| ------------------------------------------------------------------ | ----------------------------------------------------------------- |
| `createMatchingSession()`                                          | Prepares a match with the default options.                        |
| `createMatchingSession(MatchPreparationOptions<LID, RID> options)` | Captures a run using the supplied preparation options.            |
| `addLeftNodeFilter(Predicate<A> filter)`                           | Narrows the selected left nodes. Multiple filters must all pass.  |
| `addRightNodeFilter(Predicate<B> filter)`                          | Narrows the selected right nodes. Multiple filters must all pass. |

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

Read preparation settings with `getLeftNodeSelection()`, `getRightNodeSelection()`,
`getDefaultAssignmentCandidates()`, `getSnapshotMode()`, `getMissingNodePolicy()`,
and `getNodeConsumptionPolicy()`. A `NodeSelection` exposes `isAll()` and
`getIds()`. An all-node selection resolves its IDs when captured.

An included default assignment candidate is eligible only if **every**
participant remains in scope after node filtering. The solver enforces minimums
for nodes in the final scope.

| Snapshot mode      | Guarantee                                                                                                                                                                                                                                   |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GLOBAL_LOCK`      | Holds the exclusive graph lock while copying all selected nodes and any included default assignment candidates. Adding, updating or deleting any base graph element must wait until copying finishes. The snapshot represents one revision. |
| `PER_ELEMENT_LOCK` | Copies the IDs of all-node selections from the concurrent registries, then copies each selected node under its own lock and copies default assignment candidates from the concurrent registry.                                              |

In either snapshot mode, `FAIL` throws a `NodeNotFoundException` with the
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

### Add assignment candidates for this run

The batch method, result summary, and pending counts described below are
available in the `0.2.0-SNAPSHOT` development build.

Each call uses the nodes currently in the prepared match. You can add explicit
assignment candidates and generate pairs multiple times, before or after
filtering. A later node filter removes any assignment candidate that loses a
participant, including previously generated pairs.

| Method                                                                                          | Behavior                                                                                    |
| ----------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| `addAssignmentCandidate(AssignmentCandidate<LID, RID, CID> assignmentCandidate)`                | Adds a pair or group. All participants must be in the current node scope.                   |
| `addAssignmentCandidates(Collection<AssignmentCandidate<LID, RID, CID>> candidates)`           | Adds a batch of pairs or groups to the session. If any entry is invalid, the batch adds nothing. |
| `generatePairAssignmentCandidates(PairAssignmentCandidateOptions<LID, A, RID, B, CID> options)` | Generates pair assignment candidates using the filters, cost and ID functions in `options`. |

Use the batch method when your application already has a list of eligible pairs,
for example from a routing service:

```java
session.addAssignmentCandidates(List.of(
    AssignmentCandidate.pair("route-1", 1, 10, 12),
    AssignmentCandidate.pair("route-2", 2, 10, 8)));
```

Create generation options with `new PairAssignmentCandidateOptions<>()`.

| Setter                                                   | Behavior                                                               |
| -------------------------------------------------------- | ---------------------------------------------------------------------- |
| `setLeftNodeFilter(Predicate<A> filter)`                 | Optional. Limits which left nodes participate in this generation.      |
| `setRightNodeFilter(Predicate<B> filter)`                | Optional. Limits which right nodes participate in this generation.     |
| `setPairNodeFilter(BiPredicate<A, B> filter)`            | Optional. Tests each combination after applying the node filters.      |
| `setPairNodeCost(ToLongBiFunction<A, B> cost)`           | Optional. Computes the cost from the two node values. Defaults to `0`. |
| `setPairMaxUses(ToIntBiFunction<A, B> maxUses)`          | Optional. Computes a positive use limit. Defaults to `1`.              |
| `setAssignmentCandidateId(BiFunction<LID, RID, CID> id)` | Required. Computes the assignment candidate ID from the two node IDs.  |

The corresponding getters are `getLeftNodeFilter()`, `getRightNodeFilter()`,
`getPairNodeFilter()`, `getPairNodeCost()`, `getPairMaxUses()`, and
`getAssignmentCandidateId()`.

An omitted generation filter accepts all its inputs. Every generated assignment candidate
contains exactly one left node and one right node.

Default, explicit and generated assignment candidates can coexist, with unique
assignment candidate IDs among the current assignment candidates. If a generation
call fails, it adds none of its pairs. The generation filters apply only to
that call. They leave the run's node scope and existing assignment candidates
intact. With `a` left nodes and `b` right nodes passing the generation filters,
the method tests `a × b` pairs. The worst case is still `|A| × |B|` when all
nodes pass.

### Filter assignment candidates

| Method                                                                               | Behavior                                                                                                                                           |
| ------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| `addAssignmentCandidateFilter(Predicate<AssignmentCandidate<LID, RID, CID>> filter)` | Keeps assignment candidates that pass the filter, including default, explicit and generated assignment candidates. Multiple filters must all pass. |

The filter applies to the assignment candidates present when called. You can
apply more filters or add new assignment candidates afterward. A rejected
group assignment candidate is removed as a whole.

Use `addLeftNodeIdFilter`, `addRightNodeIdFilter` and
`addAssignmentCandidateIdFilter` to filter by ID. The node filters also remove
candidates that lose a participant. Use `session.addLeftNode` and
`session.addRightNode` to add nodes that exist only in the session. Their values
are cloned using the corresponding engine copy function. A local node or
candidate cannot reuse an ID captured from the motor, even after filtering it out.

### Create a result and consume capacity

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

| Result method                    | Behavior                                                                                                                |
| -------------------------------- | ----------------------------------------------------------------------------------------------------------------------- |
| `selectedAssignmentCandidates()` | Returns the selected candidates, including after closing the result.                                                    |
| `selectedAssignmentCounts()`     | Returns the original positive use count per selected candidate ID.                                                      |
| `summary()`                      | Returns the original selection grouped by left and right node, including nodes with no assignments.                      |
| `pendingAssignmentCounts()`      | Returns an immutable snapshot of the use counts still pending consumption or release.                                    |
| `consume()` / `consume(id)`      | Attempts to spend all pending uses or the pending uses of one candidate. Returns `false` if consumption cannot proceed. |
| `release()` / `release(id)`      | Discards all pending uses or one candidate's pending uses, freeing any reservations.                                    |
| `close()`                        | Releases pending uses and closes the result. Repeated calls have no effect.                                             |
| `session.close()`                | Closes its result or releases the reservations of an abandoned session.                                                 |

The summary uses the session scope after filtering and adding local nodes. Each
node reports its captured, assigned, and unused capacity, plus the selected
candidates and their use counts. A group uses one unit from each participant per
selected use. The summary remains available after consumption, release, or close.

```java
var solved = session.solve(new SolveOptions());
solved.result().ifPresent(result -> {
  var summary = result.summary();
  System.out.println("Unassigned orders: " + summary.unassignedRightIds());
  summary.leftNodes().forEach((workerId, node) -> {
    System.out.printf("%s: %d of %d units assigned%n",
        workerId, node.assignedCapacity(), node.capturedCapacity());
    node.assignments().forEach((candidate, count) ->
        System.out.printf("  Orders %s, selected uses: %d%n", candidate.rightIds(), count));
  });
});
```

In manual consumption modes, call `pendingAssignmentCounts()` again after
confirming or releasing assignments to see what remains. The map is empty after
successful automatic consumption or after closing the result.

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

| Policy                                    | When the session is created                |
| ----------------------------------------- | ------------------------------------------ |
| `MANUAL_CONSUME`                          | No capacity is reserved.                   |
| `AUTO_RESERVE_MANUAL_CONSUME_AND_RELEASE` | All captured available units are reserved. |
| `AUTO_RESERVE_AUTO_CONSUME` (default)     | All captured available units are reserved. |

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

### Solve a session

`session.solve(SolveOptions options)` uses the nodes and assignment candidates
currently in the session. `SolveOptions` defaults to `AUTO` and
`MAXIMIZE_COVERAGE`. Each solver module supplies an adapter on the runtime
classpath. Install the modules for the algorithms your application needs.

| Solve option                                                     | Behavior                                                                                      |
| ---------------------------------------------------------------- | --------------------------------------------------------------------------------------------- |
| `setAlgorithm(policy)` / `getAlgorithm()`                        | Selects a single bundled algorithm. The getter returns an `Optional`.                         |
| `useAutomaticSolvers()` / `isAutomaticSolverSelection()`         | Restores automatic selection or checks whether it is active.                                  |
| `onlySolvers(solvers...)`                                        | Restricts selection to the given built-in policies, solver instances, or solver classes.      |
| `extendSolvers(solvers...)`                                      | Selects `AUTO` and adds solver instances or classes for these options.                        |
| `setSolver(instance)` / `getSolver()`                            | Uses an adapter instance directly. The getter returns an `Optional`.                          |
| `setSolverId(id)` / `getSolverId()`                              | Selects a registered or discovered solver by its stable ID. The getter returns an `Optional`. |
| `setObjective(objective)` / `getObjective()`                     | Sets or reads the objective. Defaults to `MAXIMIZE_COVERAGE`.                                 |
| `setTimeLimit(duration)` / `getTimeLimit()` / `clearTimeLimit()` | Configures, reads, or removes the optional solve budget.                                      |

Use `onlySolvers(...)` to select one solver or compare a specific list.
Use `extendSolvers(...)` to compare the installed and registered solvers
alongside additional adapters for these options.

```java
var explicit = new SolveOptions().onlySolvers(
    AlgorithmPolicy.HUNGARIAN,
    AlgorithmPolicy.MIN_COST_MAX_FLOW,
    new FastMatchingSolver());

var automatic = new SolveOptions()
    .extendSolvers(new FastMatchingSolver())
    .extendSolvers(OtherMatchingSolver.class);
```

Pass a configured instance or a public class with a public no-argument
constructor. The options instantiate classes when you configure them.
Successive calls to `extendSolvers(...)` accumulate additions. Calling
`onlySolvers(...)`, `setAlgorithm(...)`, `setSolver(...)`, or
`setSolverId(...)` replaces the current selection and clears the additions.
Call `useAutomaticSolvers()` to restore ordinary automatic selection and clear the additions.

| Algorithm           | Supported problems                                                                                      |
| ------------------- | ------------------------------------------------------------------------------------------------------- |
| `HOPCROFT_KARP`     | Unit-capacity pairs when cardinality determines the objective and nodes have no participation minimums. |
| `HUNGARIAN`         | Unit-capacity pairs with optional costs and node priorities, without participation minimums.            |
| `MIN_COST_MAX_FLOW` | Pairs with capacities, repeated uses, participation minimums, costs, and node priorities.               |
| `SCIP`              | All supported problem features, including atomic groups, through SCIP.                                  |
| `CP_SAT`            | All matching features, with adjusted costs represented as scaled integers.                              |
| `HIGHS`             | All supported problem features, including atomic groups, through HiGHS.                                 |

An explicit algorithm request throws `UnsupportedSolverException` when its
adapter is unavailable or cannot solve the requested problem and objective.
`AUTO` throws that exception when the classpath has no compatible adapter.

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

For objectives that minimize adjusted cost, solver planning and execution reject
integer candidate costs and node priorities outside `[-2^53, 2^53]`.
Coverage-only objectives ignore those out-of-range values.
SCIP and HiGHS normalize their cost tie-break to bounded integer coefficients.
If the exact coefficients cannot fit within their supported numerical range,
the planner marks that adapter as incompatible with the cost objective.
Coverage-only objectives do not use those coefficients.

`solve()` returns a `MatchingSolveResult`. Read its `status()` and unwrap its
optional `result()` when a selection was found.

| Status       | Meaning                                                                                            |
| ------------ | -------------------------------------------------------------------------------------------------- |
| `OPTIMAL`    | The solver proved the requested objective optimum.                                                 |
| `FEASIBLE`   | The result contains a valid selection without a proof of optimality.                               |
| `INFEASIBLE` | The solver proved it cannot satisfy the constraints. The session remains open.                     |
| `NOT_SOLVED` | The solver returned no feasible selection and no proof of infeasibility. The session remains open. |

The session owns the result for `OPTIMAL` and `FEASIBLE`.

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
    solveOptions.setAlgorithm(AlgorithmPolicy.SCIP);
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

#### Limit solver runtime

Set a time limit with `new SolveOptions().setTimeLimit(Duration.ofSeconds(2))`.
The budget starts when the selected adapter begins, after session planning.
SCIP, CP-SAT, and HiGHS share the budget between coverage and cost. The built-in
Java solvers check the deadline between optimization steps and preserve completed selections.

If time runs out, `FEASIBLE` carries a selection that satisfies the constraints
without a proof of optimality. `NOT_SOLVED` means no feasible selection is
available and leaves the session open for another solve. A zero duration
requests an immediate stop. The default is unlimited.

The deadline is cooperative. Native solver startup, a step already in progress,
and collecting or reserving the result can extend the total call beyond the
configured duration. OR-Tools 9.15 exposes only optimal HiGHS solutions through
its Java bridge. On interruption, the adapter can return its completed coverage
solution or an empty feasible selection when all node minimums are zero.

#### Preview the execution plan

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
among installed adapters that support every required feature, the objective,
and any time limit. CP-SAT requires exact integer scaling of decimal costs
and priorities within its supported range. When this range is exceeded,
the planner reports `OBJECTIVE_UNSUPPORTED` for CP-SAT.
`plan.estimatedSeconds()` converts the calibrated estimate into an approximate
solve duration in seconds. Use `plan.formattedEstimatedTime()` to display compact
estimates such as `240 µs`, `3.2 s`, or `12 min`. Months and years use an
average 365.25-day year. `plan.calibrationCpu()` reports the hardware used for
calibration. Hopcroft–Karp, Hungarian, min-cost max-flow, and SCIP were measured
on an Intel Core Ultra 7 258V. CP-SAT and HiGHS currently use uncalibrated
heuristics. See the [benchmark report](matching-optimization-engine-benchmark/README.md) for the workloads and measurements.

Use `algorithm()`, `solverId()`, `objective()`, `requiredCapabilities()`,
`estimatedComplexity()`, `estimatedSeconds()`, `formattedEstimatedTime()`,
`calibrationCpu()`, and `alternatives()` to read the plan directly.
`algorithm()` returns an `Optional<AlgorithmPolicy>` for the winner and each
alternative. Use `solverId()` to identify any adapter, including custom solvers.
For each alternative, `reason()`, `missingCapabilities()`, `installed()`,
and `compatible()` explain its eligibility. Its estimate and calibration
accessors return optional values.

With automatic selection, `plan.alternatives()` lists the other algorithms
in scope, including any local additions. If you set an explicit list, the plan
reports only the solvers in that list.
Installed and compatible adapters appear first, ordered by estimated runtime.
They report a longer estimate or an equal estimate resolved by the planner's
tie-break. Algorithms without an adapter on the runtime classpath are marked
`NOT_INSTALLED` and have no runtime estimate. Their missing capabilities, if
any, come from the bundled adapter's feature set. All options missing required
capabilities appear last. An explicit selection limits planning to the requested algorithm, solver ID, or
solver instance.

```java
var options = new SolveOptions()
    .setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST);
var plan = session.plan(options);
System.out.println(plan); // Short units, such as 1 s.
System.out.println(plan.toString(MatchingPlan.TimeFormat.LONG)); // 1 second.
System.out.println(plan.estimatedSeconds());
for (var alternative : plan.alternatives()) {
  System.out.println(alternative.solverId() + " " + alternative.reason().description());
}
```

### Recoverable exceptions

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

Node exceptions with structured node data expose `side()` and `nodeId()`.
`NodeReferencedException.assignmentCandidateIds()` lists the references blocking
deletion. `AssignmentCandidateNotFoundException.assignmentCandidateId()` reports
the missing candidate. `InsufficientNodeCapacityException.remainingCapacity()`
and `requestedAmount()` report the rejected subtraction.

### Options, snapshots, and thread safety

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

## Write your own solver

A custom solver depends on `matching-optimization-engine-core`. Implement
`MatchingAlgorithm` and declare the features your implementation supports.
The default `solverId()` is the implementation's fully qualified class name.
Override it with a stable, unique ID if applications select the solver through
configuration.

### Implement an adapter

This example uses augmenting paths to maximize matches for unit-capacity
pairs. It accepts objectives whose optimum is determined by pair cardinality.
It skips candidates with no available uses and returns the original candidate
IDs. The default capability set is empty, which describes this base case.
The example uses recursion and is intended for small graphs. It inherits
the default estimate of `Double.MAX_VALUE` and does not accept a finite
deadline.

```java
package com.example.matching;

import io.github.brayandm.matching.core.exceptions.UnsupportedSolverException;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class UnitPairSolver implements MatchingAlgorithm {
  @Override
  public String solverId() {
    return "com.example.unit-pair";
  }

  @Override
  public <LID, RID, CID> Solution<CID> solve(
      Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
    if (!capabilities().containsAll(problem.requiredCapabilities(objective))) {
      throw new UnsupportedSolverException("The example supports unit-capacity pairs only");
    }

    var outgoing = new HashMap<LID, List<Edge<LID, RID, CID>>>();
    problem.assignmentCandidates().forEach((id, candidate) -> {
      if (problem.availableUses(candidate) > 0) {
        var left = candidate.leftIds().iterator().next();
        var right = candidate.rightIds().iterator().next();
        outgoing.computeIfAbsent(left, ignored -> new ArrayList<>())
            .add(new Edge<>(left, right, id));
      }
    });

    var matchedRight = new HashMap<RID, Edge<LID, RID, CID>>();
    for (var left : outgoing.keySet()) {
      augment(left, outgoing, matchedRight, new HashSet<>());
    }
    var selected = new HashMap<CID, Integer>();
    matchedRight.values().forEach(edge -> selected.put(edge.id(), 1));
    return new Solution<>(Status.OPTIMAL, selected);
  }

  private static <LID, RID, CID> boolean augment(
      LID left,
      Map<LID, List<Edge<LID, RID, CID>>> outgoing,
      Map<RID, Edge<LID, RID, CID>> matchedRight,
      Set<RID> visited) {
    for (var edge : outgoing.getOrDefault(left, List.of())) {
      if (!visited.add(edge.right())) continue;
      var previous = matchedRight.get(edge.right());
      if (previous == null || augment(previous.left(), outgoing, matchedRight, visited)) {
        matchedRight.put(edge.right(), edge);
        return true;
      }
    }
    return false;
  }

  private record Edge<LID, RID, CID>(LID left, RID right, CID id) {}
}
```

### Select, register, or distribute it

Pass a solver instance directly to plan and solve with that instance. This
mode needs only `core` and the custom implementation.

```java
var options = new SolveOptions().setSolver(new UnitPairSolver());
System.out.println(session.plan(options));
var solved = session.solve(options);
```

Call `engine.registerSolver(new UnitPairSolver())` to let `AUTO` consider it
in that engine. Use `setSolverId("com.example.unit-pair")` when the selection
comes from configuration. Registering the same ID twice is rejected.

To distribute the adapter in a JAR, create the service descriptor
`src/main/resources/META-INF/services/io.github.brayandm.matching.core.interfaces.MatchingAlgorithm`
with the provider's fully qualified name on its own line:

```text
com.example.matching.UnitPairSolver
```

A classpath provider must be public, concrete, and have a public no-argument
constructor. Its JAR must be present at runtime. Registered solver instances
can be used by multiple sessions concurrently.

### Adapter contract

`solve(problem, objective)` is the only abstract method. Every other method
in this table has a default implementation.

| API                                                                 | Responsibility                                                                                                                  |
| ------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| `algorithm()`                                                       | Returns the bundled algorithm as an `Optional`. Custom solvers default to an empty value.                                       |
| `solverId()`                                                        | Supplies the unique ID used by registration, planning and explicit selection.                                                   |
| `capabilities()`                                                    | Declares the additional problem features the solver supports.                                                                   |
| `supportsObjective(problem, objective)`                             | Checks whether the requested objective can be represented for this problem.                                                     |
| `estimateOperations(problem, objective)`                            | Estimates uncalibrated work. Override this to participate meaningfully in automatic ranking.                                    |
| `complexityMultiplier()` / `estimateComplexity(problem, objective)` | Calibrates work to the planner's common scale. The estimate must be finite and nonnegative.                                     |
| `calibrationCpu()`                                                  | Supplies optional hardware metadata for the printed plan.                                                                       |
| `supportsTimeLimit()`                                               | Defaults to `false`. Enable it only when implementing the deadline-aware overload.                                              |
| `solve(problem, objective)`                                         | Solves the immutable problem and returns a status with selected candidate counts.                                               |
| `solve(problem, objective, deadline)`                               | Handles a finite budget when supported. Check `deadline.isExpired()` at safe stopping points and return only a valid incumbent. |

A `SolveDeadline` reports the remaining budget through `remainingNanos()`.
Zero means the budget expired and `Long.MAX_VALUE` means it is unlimited.
`SolveDeadline.start(duration)` starts a budget using a monotonic clock, and
`SolveDeadline.unlimited()` creates one with no limit.

`Problem.left()` and `right()` expose immutable node maps. A solver node
provides `capacity()`, `priority()`, and `minParticipations()`.
`assignmentCandidates()` exposes candidate IDs, participant sets, captured
use limits, and costs. Use `availableUses(candidate)` for a candidate's bound
after applying node capacities and `requiredCapabilities(objective)` to
validate compatibility. `ObjectivePolicy.coverageWeight(leftCount, rightCount)`
gives the primary score for one candidate use. `minimizesCost()` tells the
adapter whether to optimize the secondary objective.

| Capability                           | When an adapter needs it                                                    |
| ------------------------------------ | --------------------------------------------------------------------------- |
| `NODE_CAPACITY`                      | A node has more than one available unit.                                    |
| `NODE_MIN_PARTICIPATIONS`            | A node requires one or more participations.                                 |
| `NODE_PRIORITIES`                    | A cost objective can apply a bonus for covering a node.                     |
| `ASSIGNMENT_CANDIDATE_COSTS`         | Candidate costs can change the best selection at the same primary coverage. |
| `ASSIGNMENT_CANDIDATE_NODE_GROUPS`   | A usable candidate has multiple participants on at least one side.          |
| `ASSIGNMENT_CANDIDATE_MULTIPLE_USES` | A candidate can be used more than once after accounting for node bounds.    |
| `MAXIMIZE_SIDE_PARTICIPATIONS`       | A side objective gives a candidate more than one participation per use.     |

Return positive counts keyed by candidate ID in `Solution.selectedCounts()`.
Use `OPTIMAL` only when the requested objective is proven, `FEASIBLE` for a
valid selection without a proof, and an empty selection with `INFEASIBLE`
or `NOT_SOLVED`. The session validates candidate limits and all node capacities
and minimums before applying results.

## Work with domain objects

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
import io.github.brayandm.matching.core.AssignmentCandidate;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.util.Set;

class DispatchExample {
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

  public static void main(String[] args) {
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
      System.out.println(dispatch.plan(new SolveOptions()));
      freshQuote.close();
      beforeCleanup.close();
      defaultsOnly.close();
      dispatch.close();
  }
}
```

## Delivery simulation

The [interactive delivery simulation](https://brayandm.github.io/matching-optimization-engine/benchmarks/replay/)
replays a Barcelona delivery day from 08:00 to 08:00 with 12,000 orders and
800, 700, or 600 courier shifts. Select any of the six solvers. The replay shows pickup and drop-off points,
active routes, and assignment and delivery timings. The
[delivery model](https://brayandm.github.io/matching-optimization-engine/benchmarks/replay/model.html)
describes the workload, route filters, and matching rules.

## Matching at scale

The [benchmark results](https://brayandm.github.io/matching-optimization-engine/benchmarks/)
compare six solvers on the same Barcelona workload. Each run records the routes
shown in the simulation and reports solver time, order coverage, and delivery times
at 800, 700, and 600 shifts.
See the [benchmark module](matching-optimization-engine-benchmark/README.md#reproduce)
for reproduction commands.

## Try a local development build

Use these steps when contributing to the library or testing changes from your checkout.

With JDK 21, run `./gradlew check publishToMavenLocal` from this checkout.
Use `developmentVersion` from `gradle.properties` in your application's
dependencies. If your application uses Gradle, add `mavenLocal()` before
`mavenCentral()`. Maven uses its local repository by default.

Each specialized solver runs 300 regression cases from its own
`src/test/resources/solver-corpus/` directory. Each JSON stores the full inputs
and the reference selections proven optimal by SCIP. Most problems have at
least 25 nodes on each side and 100 usable candidates.

To run only Hungarian, use
`./gradlew :matching-optimization-engine-hungarian:test`.
To regenerate all references with SCIP, use
`./gradlew :matching-optimization-engine-testing:generateSolverCorpus`.

### Build the documentation site

Run `./gradlew documentationSite` to build the homepage and the combined
Javadoc reference. Open `build/site/index.html` for a local preview.
The [Documentation workflow](.github/workflows/docs.yml) publishes that output
to GitHub Pages from `main` once the repository's Pages source is set to
`GitHub Actions`.
