# Matching Optimization Engine benchmarks

## Barcelona scale benchmark

Each trial indexes 500,000 synthetic couriers and 500,000 synthetic orders
across five other cities in the same engine used by the Barcelona simulation.
Eight workers then run the saved replay's seeded 12,000-order workload and
500 courier shifts, using the same H3 searches, pickup rules, traffic model,
and atomic claims. The million nodes stay indexed. The measured dispatches
come from Barcelona; the other cities represent resident inventory.

### Simple pair assignments

One courier serves one order per route. Hopcroft–Karp maximizes coverage.
Hungarian and min-cost max-flow maximize coverage and minimize the
priority-adjusted route duration. Their assignment counts and route choices
reflect those objectives.

```sh
./gradlew :matching-optimization-engine-benchmark:barcelonaScalePairs
```

### Grouped MIP assignments

SCIP, CP-SAT, and HiGHS receive routes carrying one to three orders. Each
uses the coverage-then-cost objective and the same wait and detour rules.

```sh
./gradlew :matching-optimization-engine-benchmark:barcelonaScaleMip
```

The two tasks produce `pairs.csv` and `mip.csv` in
`build/reports/barcelona-scale/` in this module. Use
`-PscalePopulationPerSide=1000` for a smaller run, or
`-PcourierHeap=4g` to change the heap limit. Heap usage is sampled after
loading the inventory and requesting garbage collection, before dispatch.
Round P95 covers the time of dispatch rounds with both pending orders and
free couriers, including candidate generation, solves, and claims.
Generate the two sections, charts, and downloadable CSV files for the site
with `python3 matching-optimization-engine-benchmark/report/barcelona_scale_report.py`
from the repository root. See the [published scale results](../docs/site/benchmarks/scale.html).

## Delivery dispatch

Each trial creates one engine for a synthetic delivery platform covering
Madrid, Barcelona, Valencia, Sevilla, Zaragoza, and Bilbao. Each city has a
fixed service area around its center. Coastal areas use approximate inland
cutoffs. All cells use H3 resolution 9, with a global mean area of about
0.105 km². The same cells are used at every measured population size.

A seeded generator places couriers with bikes, e-bikes, and scooters across
those areas. It creates pickup points at recurring synthetic merchants and
chooses a nearby drop-off in the same service area. The generator favors
short delivery trips and assigns remaining prep times to some orders.
City weights, speeds, service areas, and prep times are synthetic workload
parameters.

A worker draws a random cell and looks up orders by their pickup location.
It looks up couriers in the center and its immediate neighbors, restricted
to the service area. Some requests use central cells so concurrent workers
can compete for the same orders.

The worker uses indexed IDs with `PER_ELEMENT_LOCK` and creates pair candidates
for the captured nodes. Every solver maximizes deliveries, then minimizes
the sum of estimated seconds to drop-off.

```text
delivery ETA = max(courier-to-pickup travel, remaining merchant prep)
             + 40 s at pickup + pickup-to-drop-off travel + 75 s at drop-off

travel time = straight-line distance × city detour factor ÷ vehicle speed
```

Speeds are 14, 19, and 24 km/h for bikes, e-bikes, and scooters. City detour
factors range from 1.20 to 1.32. These are dispatch estimates based on a
synthetic model. Reported solver latency measures actual computation time.
Pair-only runs compare Hungarian, min-cost max-flow, SCIP, CP-SAT, and HiGHS.
The capacity scenario lets a courier claim several deliveries, each scored
as a separate pair. Every order can be claimed once in either scenario.

The engine uses `MANUAL_CONSUME`. Each worker tries
`MatchingResult.consume(candidateId)` for each proposed pair and continues
after a rejection. Accepted pairs consume capacity for the rest of the trial.
The runner checks that no order was accepted twice and that no courier
exceeded capacity.

### Run on your machine

```sh
./gradlew :matching-optimization-engine-benchmark:courierBenchmark \
  --args='--populations=30000,100000 --workers=1,4,8 --requests=64 --warmup=12 --time-limit-ms=750'
```

| Option | Default | Meaning |
| --- | --- | --- |
| `--populations` | `100000` | Comma-separated counts **per side** |
| `--workers` | `1,4,8` | Comma-separated worker counts |
| `--requests` | `160` | Total cell requests per trial across the workers |
| `--repeats` | `1` | Independent trials per configuration |
| `--courier-capacity` | `3` | Courier capacity for the multi-order scenario |
| `--cities` | `all` | Comma-separated city names such as `MADRID,BARCELONA` |
| `--sample-size` | `200` | Maximum number of example couriers and deliveries exported per side |
| `--hotspot-percent` | `25` | Percentage of requests drawn from the shared hotspot |
| `--time-limit-ms` | `1500` | Solver budget per request |
| `--warmup` | `16` | Requests on a separate small engine before each measured trial |
| `--seed` | `4271` | Base seed for positions and cell requests |
| `--solvers` | `all` | Comma-separated `AlgorithmPolicy` names or all five |
| `--output` | `build/reports/courier` | CSV and hardware metadata directory, relative to this module |

Pass `-PcourierHeap=4g` to change the default 3 GiB maximum Java heap.
Each repeat uses the same seed for every solver at a given configuration.
Worker scheduling and which claim wins a conflict can vary. Initial population
load is timed separately. Request throughput includes empty queries.
Report comparisons should include accepted claims, conflicts, empty queries,
solver outcomes, and p95 latency. Higher populations increase the number
of couriers and orders in the same service areas.

### Generate and publish the report

Install Matplotlib in your Python environment and render the static report:

```sh
python3 -m pip install matplotlib
python3 matching-optimization-engine-benchmark/report/courier_report.py
```

The script writes the HTML, two PNG charts, a Markdown summary, underlying
CSV, synthetic courier and delivery samples, and run metadata to `matching-optimization-engine-benchmark/build/reports/courier-site`.
Pass `--input` to read a different run or `--output docs/site/benchmarks` to
refresh the version included in GitHub Pages. The documentation build copies
the measured snapshot without rerunning the benchmark on CI.

View the site locally:

```sh
./gradlew documentationSite
python3 -m http.server 8001 --bind 127.0.0.1 --directory build/site
```

Open `/benchmarks/` on the local server. The Markdown summary is ready to
copy into the root README. The published snapshot and the original data are
also available in [docs/site/benchmarks](../docs/site/benchmarks).

### Replay a Barcelona delivery day

```sh
./gradlew :matching-optimization-engine-benchmark:barcelonaDay \
  --args='--output=../docs/site/benchmarks/replay/barcelona.json'
./gradlew documentationSite
python3 -m http.server 8001 --bind 127.0.0.1 --directory build/site
```

Open `/benchmarks/replay/`. The [delivery model](../docs/site/benchmarks/replay/model.html)
describes the synthetic inputs, node and candidate definitions, indexes,
and route filters used in the replay. The shipped replay simulates a weekday with
12,000 synthetic orders and 500 courier shifts, with more staffing for
dinner and demand peaks at lunch and dinner. The defaults are benchmark
inputs. The [UOC study on Barcelona's delivery market](https://www.uoc.edu/es/news/2021/160-comida-domicilio-riders)
estimated a break-even scale of about 8,000 daily orders in a large city
in 2021. Glovo and Delivery Hero disclosures provide broader context
without a current city-level order and active-courier count. Every order has its own arrival time,
pickup and drop-off. Couriers go online at their scheduled shift start, stop
accepting routes at shift end, and stay on the map until their current route
finishes. An active courier returns from the last drop-off if the shift still
has time remaining.

Each worker owns an H3 resolution 7 macro hex with seven resolution 8
children. The worker visits the center first, then the surrounding children
clockwise from north, including empty cells. Parallel rounds start at least
500 simulated milliseconds apart. A round whose measured processing time
exceeds 500 ms delays the next round until it finishes. The replay shows
this cadence at 1×. The generator represents that schedule in the recording
and runs offline without sleeping between rounds.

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
The model computes Manhattan distance in metres on a rotated grid.
It then converts distance to travel time using the courier’s speed and adds
a seeded delay of 0–10% outside rush hour or 15–40% during simulated rush
hours (08:00–10:00, 13:00–15:00, and 19:00–22:00). The map traces the
modeled paths.

Choose **1× · Real time** to play one simulated second per real second, or
choose a faster rate up to 4,000× to review the whole day. Replay speed
scales the recorded clock. Dispatch and route timestamps have millisecond
resolution. Each dispatch records its measured solve time in milliseconds.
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
| Arrival to assignment | 11,912 | 16 min 40.8 s | 12 min 5.1 s | 49 min 49.1 s | 1 h 23 min 17.1 s | 2 h 53 min 24.1 s |
| Ready to assignment | 11,912 | 5 min 34 s | 0 s | 32 min 51.1 s | 1 h 6 min 28.6 s | 2 h 30 min 22.6 s |
| Arrival to completed delivery | 11,912 | 40 min 57.4 s | 37 min 54.1 s | 1 h 15 min 7.1 s | 1 h 47 min 11.6 s | 3 h 21 min 43.1 s |

The queue peaked at 730 waiting orders at 22:06:05. At midnight,
88 orders were still waiting for assignment. The second ring supplied
couriers for 2,771 orders and the third for 1,456 orders. Couriers arrived before preparation finished
at 3,957 pickups, with a median wait of 5 min 37 s among those pickups.

Set `--workers=12` to activate twelve macro hexes. The default is eight
and the maximum is sixteen. Increasing the count adds adjoining hexes,
with one worker per hex and seven dispatch cells per worker. The replay is
stored as plain UTF-8 JSON and the page loads it directly.

Options are `--orders`, `--couriers`, `--workers`,
`--max-orders`, `--expand-before-ready-seconds`, `--limit-ms`, `--seed`, `--solver`,
and `--output`.
Default solver is SCIP. Use `--max-orders=1` for a single-order scenario, or
choose CP-SAT or HiGHS for pooled routes. The Barcelona workload parameters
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

### Record benchmark events locally

Run a second pass to capture requests, solver timings and claim outcomes.
Workers start in short waves on a smaller scenario, making overlapping
requests easier to inspect without adding recording work to the timed run.

```sh
./gradlew :matching-optimization-engine-benchmark:courierReplay
```

The recording task accepts `--population`, `--workers`, `--requests`,
`--capacity`, `--radius`, `--interval-ms`, `--seed`, `--solver`, `--cities`,
and `--output` as `--key=value`. For example, use
`--cities=MADRID,BARCELONA --solver=HUNGARIAN --capacity=1` for two cities
and one delivery per courier. The defaults are 3,000 nodes per side, 4
workers, 100 requests, capacity 3, H3 radius 7, a 360 ms wave interval,
seed 4271, all six cities, and min-cost max-flow. The JSON is written to
`build/reports/replay/replay.json` inside the module unless an output is given.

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
