# Matching Optimization Engine benchmarks

## Matching at scale

Each trial simulates a full day with 120,000 orders and 5,000 courier shifts
over one contiguous H3 resolution 8 disk of 271 cells. Pickup cells and shift
origins are sampled evenly across the region. The arrival profile has lunch
and dinner peaks. Orders take 5–30 simulated minutes to prepare, and couriers
return to the available pool when they complete a route during their shift.

All solvers receive seed `0` and the same orders and shifts, verified by a
workload fingerprint. Each of the eight workers ranks its cells by pending order
count at the start of each pass and checks each eligible cell once. Workers propose in parallel and claim in worker order at fixed
one-second simulated intervals. The replay uses the same ranked passes and
advances its clock by elapsed dispatch time. The synthetic workload
uses 24 orders per regular shift. Glovo publishes monthly courier counts across
its markets, which cannot establish the daily ratio for this region.
[Glovo fleet figures](https://about.glovoapp.com/)

At midnight, six reserve couriers per cell start to clear the backlog.
Regular couriers finish routes in progress. Reserve couriers return to their
base after each route, spending simulated time on the return trip. All solvers
continue under the same rules until every order has been delivered. The report
rejects results with incomplete deliveries.

### Simple pair assignments

One courier serves one order per route. Hopcroft–Karp maximizes coverage.
Hungarian and min-cost max-flow maximize coverage and minimize the
route duration adjusted by order priority.

```sh
./gradlew :matching-optimization-engine-benchmark:regionalScalePairs
```

### Grouped MIP assignments

SCIP, CP-SAT, and HiGHS receive routes carrying one to three orders. Each
uses the coverage-then-cost objective and the same wait and detour rules.

```sh
./gradlew :matching-optimization-engine-benchmark:regionalScaleMip
```

The two tasks produce `pairs.csv` and `mip.csv` in
`build/reports/regional-scale/`. Override the workload with
`-PscaleOrders=5000 -PscaleCouriers=500` for a shorter run, and use the same
parameters for both suites. Set `-PcourierHeap=4g` to change the heap limit.

Total courier time sums modeled route durations and reserve returns to base.
Route durations include travel, pickup waits and handoffs. Mean courier time per
cell uses all service cells as the denominator, and mean time per order divides
by completed deliveries. The comparison also shows deliveries after midnight
and elapsed time to the last delivery. Solve P95 measures matching calls with
candidates using actual computer time.

### Fleet-size sweep

Run all six solvers with the same workload at 6,000, 7,000 and 8,000
regular shifts. The report opens on 8,000 and includes a tab and CSV downloads
for every tested fleet. The output directory also contains per-suite logs.

```sh
python3 -B matching-optimization-engine-benchmark/report/regional_sweep.py \
  --orders 120000 --fleets 6000:8000:1000 \
  --output matching-optimization-engine-benchmark/build/fleet-sweep
```

`--fleets` also accepts a comma-separated list such as `6000,7000,8000`.
Use `--jobs 3` to run up to three suites in parallel. The default runs one at
a time for more comparable compute timings. `--heap` sets the limit for
each JVM. The output path must be new. Without `--output`, the script creates
a unique directory under the module's `build/`. Open the printed
`index.html` path once the run finishes.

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

Generate the report, charts, and downloadable CSV files with
`python3 matching-optimization-engine-benchmark/report/regional_scale_report.py`
from the repository root. See the [published scale results](../docs/site/benchmarks/index.html).

## Barcelona example

```sh
./gradlew :matching-optimization-engine-benchmark:barcelonaDay \
  --args='--solver=CP_SAT --orders=12000 --couriers=800 --output=../docs/site/benchmarks/replay/barcelona.json'
./gradlew documentationSite
python3 -m http.server 8001 --bind 127.0.0.1 --directory build/site
```

Open `/benchmarks/replay/`. The [delivery model](../docs/site/benchmarks/replay/model.html)
describes the synthetic inputs, node and candidate definitions, indexes,
and route filters used in the replay. The shipped replay uses CP-SAT to simulate a weekday with
12,000 synthetic orders and 800 courier shifts, with more staffing for
dinner and demand peaks at lunch and dinner. The defaults are benchmark
inputs. The [UOC study on Barcelona's delivery market](https://www.uoc.edu/es/news/2021/160-comida-domicilio-riders)
estimated a break-even scale of about 8,000 daily orders in a large city
in 2021. Glovo and Delivery Hero disclosures provide broader context
without a current city-level order and active-courier count. Every order has its own arrival time,
pickup and drop-off. Couriers go online at their scheduled shift start, stop
accepting routes at shift end, and stay on the map until their current route
finishes. An active courier returns from the last drop-off if the shift still
has time remaining.

Each worker owns seven H3 resolution 8 cells grouped by their common H3
resolution 7 parent. At the start of a pass, each worker orders its cells
by pending pickups, highest first. Each cell that still has unassigned pickups
gets a courier search. After the pass, the worker ranks cells again. Workers
compute in parallel and the next round starts after the measured dispatch time,
rounded up to milliseconds. Once all pending cells have been tried without
further assignments, the replay clock jumps to the next event that can change
availability or eligibility.

Each order starts with its pickup cell and the first H3 ring (6 neighbors).
The second ring adds 12 cells when five minutes or less remain until pickup
readiness. For ready orders, the third ring adds 18 cells if there is no
free courier in the pickup cell or the first two rings. The search stays inside the active service area and can cross worker
boundaries. Grouped routes respect each order's own search radius.
Orders leave the queue when an atomic manual claim succeeds.

The simulator models 5–30 minutes of preparation from order arrival. An
early courier waits at the pickup until the order is ready, then spends
35 seconds collecting it. The route inspector shows the ready time and
any resulting wait for each pickup. A route is excluded from the solver
if any stop would require more than 10 minutes of preparation wait after
the courier arrives. Each pickup is checked separately, including on pooled
routes. Orders without a feasible route remain queued for later rounds.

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
sample size for each milestone. The worker selector scopes orders by pickup
hex. Orders count as preparing until ready, waiting for pickup until they
leave the pickup stop, and on delivery until the handoff is complete.
Couriers on a route count toward its dispatch hex. Free couriers count
where they are available at shift start or as soon as their last route ends.

| Time interval | Orders | Mean | P50 | P95 | P99 | Max |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Arrival to assignment | 11,971 | 6 min 19.4 s | 3 min 53 s | 21 min 16 s | 36 min 13 s | 1 h 32 min 51 s |
| Ready to assignment | 11,971 | 38.2 s | 0 s | 2 min 7 s | 18 min 50 s | 1 h 16 min 3 s |
| Arrival to completed delivery | 11,971 | 32 min 52.5 s | 32 min 42 s | 51 min 25 s | 1 h 3 min 41 s | 2 h 7 min 35 s |

The queue peaked at 389 waiting orders at 21:58:40. At midnight,
29 orders were still waiting for assignment. The second ring supplied
couriers for 1,209 orders and the third for 339 orders. Couriers arrived before preparation finished
at 7,798 pickups, with a median wait of 7 min 23 s among those pickups.

Set `--workers=12` to activate twelve macro hexes. The default is eight
and the maximum is sixteen. Increasing the count adds adjoining hexes,
with one worker per hex and seven dispatch cells per worker. The replay is
stored as plain UTF-8 JSON and the page loads it directly.
In recording version 9, a dispatch entry of the form
`[at, round, worker, cell, orders, expandedOrders, outerRingOrders]`
records a check that found no courier in range.

Options are `--orders`, `--couriers`, `--workers`,
`--max-orders`, `--expand-before-ready-seconds`, `--limit-ms`, `--seed`, `--solver`,
and `--output`.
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
