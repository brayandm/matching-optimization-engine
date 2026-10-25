# Matching Optimization Engine benchmarks

## Matching at scale

Run all six solvers on a Barcelona delivery day with 12,000 orders and
600, 700, and 800 courier shifts. Each run uses seed `4271` and the same
workload as the interactive Example. When an order arrives, a courier starts
a shift, or a courier becomes available again, dispatch repeats at that
timestamp while it continues assigning orders. The clock then jumps to the
next event. Dispatch closes at midnight. Assigned routes may extend past
midnight.

Hexagons generate routes in parallel. Two loaded cells that share a
candidate courier can be compared even if they are nonadjacent. The solver
under test solves both cells separately and then jointly. Synergy measures
the gain in order coverage, with relative route-cost savings used for equal
coverage when the solver supports costs. The coordinator merges positive-gain
pairs up to 24 orders and 240 candidate routes per group, then gives each
courier to one group before the same solver resolves the groups in parallel.

Each benchmark run writes a CSV row and its Example replay. Solver time sums
matching calls for synergy and final assignments, including calls that overlap.
Event processing, route generation, and replay writing are outside that timer.
Pair solvers receive routes for one order. SCIP, CP-SAT, and HiGHS receive
routes for up to three orders.

```sh
python3 -B matching-optimization-engine-benchmark/report/regional_sweep.py
```

Open the printed `index.html`. Use `--orders`, `--fleets`, and `--output` to
choose a workload and output directory. The default runs suites sequentially.
Run `./gradlew :matching-optimization-engine-benchmark:exampleBenchmark` for
the full Example grid and its CSV. The site build uses those same results and
recordings.
The Gradle tasks `regionalScalePairs` and `regionalScaleMip` can also run each
suite. They write CSVs to `build/reports/example-benchmark/` in this module and
accept `-PscaleOrders`, `-PscaleCouriers` (a comma-separated list), and
`-PcourierHeap`.

The following regional studies collect delivery metrics and continue dispatch
with reserve couriers after midnight to clear the backlog.

### Controlled grouping and repeatability

Run the three study tasks to collect fresh-JVM replicates on the same
18,000-order, 750-shift, 37-cell scenario. CP-SAT runs once with one
order per route and once with up to three in each replicate. The other
solvers repeat their original route configuration. The report shows observed
min–max ranges and separates route time from reserve returns.

```sh
./gradlew :matching-optimization-engine-benchmark:regionalStudy1 \
  :matching-optimization-engine-benchmark:regionalStudy2 \
  :matching-optimization-engine-benchmark:regionalStudy3
```

Delivery P50, P95, and P99 use nearest-rank percentiles. The benchmark
measures each percentile from order placement and separately from readiness
through the end of the delivery handoff. The final comparison chooses the
lowest ready-to-delivered P95 within each family, with P99 and P50 breaking
ties, and compares elapsed computation in a separate result.
The six-courier limit sensitivity sweep compares maximum coverage with and
without the limit over 1,200 synthetic batches. It does not change the
full-day candidate generation rules.

```sh
./gradlew :matching-optimization-engine-benchmark:candidateCoverageBenchmark
```

The fleet and delivery ETA experiment uses the full regional workload. Run the
following grid to compare the distance-based baseline and the delivery ETA policy.
Each trial records the 45-minute completion rate and both delivery clocks.

```sh
for shifts in 5000 6500 8000; do
  for solver in MIN_COST_MAX_FLOW CP_SAT; do
    for policy in baseline eta; do
      ./gradlew :matching-optimization-engine-benchmark:regionalService \
        -PscaleCouriers="$shifts" -PserviceSolver="$solver" -PservicePolicy="$policy"
    done
  done
done
```

The following loop compares three dispatch strategies on the same 120,000
orders and 8,000 scheduled couriers.

```sh
for synergy in off overlap measured; do
  ./gradlew :matching-optimization-engine-benchmark:regionalService \
    -PscaleCouriers=8000 -PserviceSolver=CP_SAT -PservicePolicy=baseline -PserviceSynergy="$synergy"
done
```

The default measured strategy uses the standard CSV filenames. Explicit
alternative strategies add their name to the filenames. Grouped runs include
the failed route claim count. Each run uses a fixed one-second dispatch interval.

## Example

Build and serve the full replay grid, then open `/benchmarks/replay/`.
The Example defaults to CP-SAT and 800 courier shifts.
The same build updates `/benchmarks/` with charts, tables, and a CSV download
generated from the 18 Barcelona runs.

```sh
./gradlew documentationSite
python3 -m http.server 8001 --bind 127.0.0.1 --directory build/site
```

To capture one scenario, choose a solver and a fleet size. The `example` task
uses the same dispatch loop as the benchmark and records routes and solver
events for the map.

```sh
./gradlew :matching-optimization-engine-benchmark:example \
  --args='--solver=MIN_COST_MAX_FLOW --couriers=700 --output=build/reports/replay/example.json.gz'
```

For a reduced CP-SAT dispatch experiment, run the same seeds with each strategy.
The first two runs use the original dispatch modes. The next three vary the
synergy score between neighboring hexagons. The last measures the benefit of
grouping with CP-SAT and allows couriers to appear in more than one final group.

```sh
for seed in 4271 4272 4273; do
  for strategy in synergy=off joint-dispatch=true synergy=count synergy=overlap synergy=ratio synergy=cp_sat; do
    ./gradlew :matching-optimization-engine-benchmark:example \
      --args="--solver=CP_SAT --orders=2400 --couriers=100 --seed=$seed --max-orders=3 --pickup-wait-seconds=300 --require-on-time=true --round-ms=10000 --limit-ms=1000 --cross-zone-orders=true --$strategy --output=build/reports/replay/barcelona-$strategy-$seed.json"
  done
done
```

All three seeds use the same demand and staffing in each strategy. The
percentile covers individual solver calls. The wall time is the mean for a
whole simulation, excluding JSON serialization.

| Strategy | Delivered within 45 minutes out of 7,200 | Late deliveries | P95 solver call | Mean simulation |
| --- | ---: | ---: | ---: | ---: |
| Separate territories | 5,712 | 0 | 4.85 ms | 6.69 s |
| Citywide joint solve | 6,029 | 0 | 4.63 ms | 5.71 s |
| Shared courier count | 5,991 | 0 | 3.51 ms | 5.69 s |
| Count with overlap tiebreaker | 6,005 | 0 | 3.47 ms | 5.54 s |
| Overlap ratio | 6,005 | 0 | 4.14 ms | 6.32 s |

Joint dispatch combines the candidates from all workers in one solve per
fixed round. The optional `--peak-staffing=true` adjusts shift start times
to the hourly demand while preserving each courier's shift duration.

`--synergy=measured` tests all pairs that share a courier and meet the group
limits, including nonadjacent pairs. It uses the selected solver. The two
individual solves use disjoint courier sets, and a joint solve can use any
of those couriers. Probes never claim assignments. The score ranks pairs
first by the fraction of candidate orders they cover in addition to the
split reference. For pairs with no coverage difference, it uses the
fraction of total route time saved. A probe that reaches its time limit
without proving optimality contributes no score.

`--synergy=measured-binary` gives every pair that covers more orders
together the same top score. With equal coverage, the score is the
fraction of total route time saved. Covering fewer orders yields zero.

In the earlier experiment (`--synergy=cp_sat --solver=CP_SAT`), final groups
could share couriers. After the parallel solves,
the coordinator consumes the selected routes one at a time in group order.
It records failed claims as conflicts and considers the rest of the routes.
Orders left unassigned can be considered again in a later round.

`--synergy=measured` gives each courier to one group before the final solves.
It favors the group where the
courier can deliver the most orders in a route, then the lowest score per
order.
`--synergy=overlap` uses the same courier selection rule with the cheaper
neighboring-cell score.

In a separate run over the same three seeds, the `cp_sat` mode completed
5,596 of 7,200 orders on time and took 11.78 s per simulation on average.
The overlap mode completed 5,989 orders on time and averaged 5.80 s.
The `cp_sat` mode recorded 7,925 failed route claims across rounds.
Both modes finished every claimed route within the deadline.

Open `/benchmarks/replay/`. The [delivery model](../docs/site/benchmarks/replay/model.html)
describes the synthetic inputs, node and candidate definitions, indexes,
and route filters used in the replay. The default scenario uses CP-SAT for a
weekday with 12,000 synthetic orders and 800 courier shifts, with more staffing
for dinner and demand peaks at lunch and dinner. The other scenarios use the
same orders. The [UOC study on Barcelona's delivery market](https://www.uoc.edu/es/news/2021/160-comida-domicilio-riders)
estimated a break-even scale of about 8,000 daily orders in a large city
in 2021. Every order has its own arrival time, pickup and drop-off.
Couriers go online at their scheduled shift start, stop
accepting routes at shift end, and stay on the map until their current route
finishes. An active courier returns from the last drop-off if the shift still
has time remaining.

The city coordinator checks the 56 H3 resolution 8 cells in each pass.
It generates candidate routes in parallel for cells with eligible pickups.
The selected solver measures the benefit of solving pairs of cells jointly
when the cells share a candidate courier.

The coordinator processes pairs in descending gain and merges them with
union by size and path compression. The defaults cap groups at 24
pending orders and 240 candidate routes. Route counts before deduplication
make the merge limit conservative. If several groups can use a courier,
the coordinator keeps that courier in the group offering the most orders
on a single route, using route cost per order to break ties. The selected
solver resolves the groups in parallel, then the coordinator applies the
claims. If a pass assigns orders, the coordinator repeats at the same
simulated timestamp. A pass that assigns zero orders ends dispatch until
the next order arrival, shift start, or courier release.

Each order starts with its pickup cell and the first H3 ring (6 neighbors).
The second ring adds 12 cells when five minutes or less remain until pickup
readiness. For ready orders, the third ring adds 18 cells if there is no
free courier in the pickup cell or the first two rings. The search stays inside the active service area. Grouped routes respect
each order's own search radius.
Orders leave the queue when an atomic manual claim succeeds.

The simulator models 5–30 minutes of preparation from order arrival. An
early courier waits at the pickup until the order is ready, then spends
35 seconds collecting it. The route inspector shows the ready time and
any resulting wait for each pickup. A route is excluded from the solver
if any stop would require more than five minutes of preparation wait after
the courier arrives or if a handoff would complete more than 45 minutes
after order arrival. Each pickup is checked separately, including on pooled
routes. Pending orders can be considered again while still eligible.

Route generation considers up to 12 orders and keeps up to six nearby
couriers with feasible routes per order or group. It retains individual deliveries plus up to two double groups and
one triple group per anchor, with up to two candidate couriers per group.
It enumerates the compliant pickup/drop-off sequences for each candidate,
rejects group routes that delay a delivery by more than eight minutes versus
the courier's individual route, and submits the cheapest complying sequence.
The solver maximizes orders covered, then minimizes priority-adjusted
route cost. The cost is the duration of the entire route in seconds,
including pickup preparation waits and handoffs. Priority reduces that cost
by one point per second of relative queue time and 5,000 points once ready.
The model computes Manhattan distance in metres on a 45°/135° grid.
It then converts distance to travel time using the courier’s speed and adds
a seeded delay of 0–10% outside rush hour or 15–40% during simulated rush
hours (08:00–10:00, 13:00–15:00, and 19:00–22:00). The map traces the
modeled paths.

Choose **1× · Real time** to play one simulated second per real second, or
choose a faster rate up to 4,000× to review the whole day. Replay speed
scales the recorded clock. Each hexagon with an unassigned pickup darkens and
lightens at a fixed pace, even while the replay is paused. Check and route timestamps have
millisecond resolution. Checks that reach the solver record its measured solve time in milliseconds.
The timing table uses the recorded arrival, pickup readiness, assignment,
and completed handoff timestamps up to the current replay time. Ready-to-assigned
counts zero if a courier was already assigned when the pickup became ready. It shows the mean, nearest-rank P50/P95/P99, maximum, and
sample size for each milestone. Orders count as preparing until ready,
waiting for pickup until they leave the pickup stop, and on delivery until
the handoff is complete.
Couriers on a route count toward its dispatch hex. Free couriers count
where they are available at shift start or as soon as their last route ends.

Set `--workers=12` to activate twelve macro hexes. The default is eight
and the maximum is sixteen. Each macro hex contributes seven dispatch cells.
The published replays use gzip-compressed UTF-8 JSON. In recording version 9,
a dispatch entry of the form
`[at, round, worker, cell, orders, expandedOrders, outerRingOrders]`
records a check that found no courier in range.

Options are `--orders`, `--couriers`, `--workers`,
`--max-orders`, `--expand-before-ready-seconds`, `--pickup-wait-seconds`,
`--require-on-time`, `--round-ms`, `--limit-ms`, `--synergy`,
`--group-orders`, `--group-routes`, `--seed`, `--solver`, and `--output`.
The command uses CP-SAT for the published recording. Use `--max-orders=1` for a single-order scenario,
or select `SCIP` or `HIGHS` for another grouped solver. The Barcelona workload parameters
and timings are generated by the simulator.

The service area uses [ESA WorldCover 2021 v200](https://esa-worldcover.org/en/data-access)
under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The sixteen
adjoining macro hexes start in central Barcelona and can extend into
L’Hospitalet and Badalona. The mask requires at least 62% built-up area,
at most 0.6% mapped water, and at most 30% tree and shrub cover. These
limits apply to each macro outline and to its seven child cells combined.
Each child also needs at least 30% built-up area. Pickups, drop-offs and
courier starting positions are sampled from built-up pixels.

To regenerate the mask, install Python packages `h3`, `numpy`, and
`rasterio`, download the [N39E000 WorldCover GeoTIFF](https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/ESA_WorldCover_10m_2021_v200_N39E000_Map.tif),
and run:

```sh
python3 matching-optimization-engine-benchmark/report/barcelona_urban_mask.py \
  ESA_WorldCover_10m_2021_v200_N39E000_Map.tif \
  matching-optimization-engine-benchmark/src/main/resources/barcelona-urban-hexes.json
```

## Solver complexity calibration

The planner compares estimated work on a scale of **one billion reference
operations per second**. Each adapter supplies an operation estimate and a
measured multiplier.

```text
multiplier         = measuredSeconds / (estimatedOperations / 1_000_000_000)
                    = measuredNanoseconds / estimatedOperations
estimateComplexity = estimatedOperations * multiplier
estimatedSeconds   = estimateComplexity / 1_000_000_000
```

For example, an estimate of 1,000,000 operations predicts 1 ms on the reference
scale. If the solve takes 1 second, the multiplier is 1,000.

## Measurements

Measured on 2026-11-28 with an Intel Core Ultra 7 258V, Linux 7.0.0-44-generic,
Temurin JDK 21.0.13.1, a 512 MiB JVM heap, and OR-Tools 9.15.6755 for SCIP.

| Adapter           | Workloads |     JVM 1 |     JVM 2 |     JVM 3 | Multiplier in code |
| ----------------- | --------: | --------: | --------: | --------: | -----------------: |
| Hopcroft–Karp     |         6 |   34.6242 |   26.7294 |   34.0082 |               34.0 |
| Hungarian         |        10 |   3.48365 |   3.95805 |   3.97039 |               3.96 |
| Min-cost max-flow |        12 |   7.69205 |   7.50445 |   7.86915 |               7.69 |
| SCIP (MIP)        |        13 | 0.0006313 | 0.0005987 | 0.0005808 |           0.000599 |

The benchmark builds deterministic sparse, dense, and rectangular bipartite
problems with 16–100 nodes per side. It includes coverage-only, weighted,
capacitated, and atomic group workloads. Each adapter runs every compatible
workload. Each solve must report `OPTIMAL`.

For each workload, the runner selects a batch size targeting at least 25 ms
(up to 8,192 solves per batch), runs four warm-up batches, and records the
median per-solve time across seven measured batches in [results.tsv](results.tsv).
The timed portion includes the adapter building its model and returning its
result. Workload generation, session planning, reservations, and JVM startup
are outside the measurement. Each invocation starts a new JVM and warms up its
native libraries before measuring.

The value for each JVM is the median of that adapter's
`medianNanos / estimatedOperations` ratios. The source constant is the median
across the three JVMs, rounded to three significant digits. The multiplier
depends on both the workload mix and the adapter's formula. In particular,
SCIP's fourth-power operation estimate is a ranking heuristic and can predict
different magnitudes from measured runtime, especially for unusual group
workloads. Machine load and JVM behavior also affect these numbers.

## Reproduce

Run this command in three separate invocations under similar load and take the
median of the printed `MULTIPLIER` values for each adapter.

```bash
./gradlew :matching-optimization-engine-benchmark:calibrate --console=plain
```
