# Matching Optimization Engine benchmarks

## Delivery benchmarks

The published suite runs all six solvers on the same simulated Barcelona day
with 12,000 orders, three fleet sizes (600, 700, and 800 courier shifts), and
seed `0`. The [Delivery Model](../docs/site/benchmarks/replay/model.html)
describes the workload, dispatch algorithm, and recorded metrics.

To generate a standalone report from a custom sweep, run:

```sh
python3 -B matching-optimization-engine-benchmark/report/regional_sweep.py
```

Open the printed `index.html`. Use `--orders`, `--fleets`, and `--output` to
choose a workload and output directory. The default runs suites sequentially.
The sweep keeps its recordings next to its report under `recordings/`.
Run `./gradlew :matching-optimization-engine-benchmark:exampleBenchmark` for
the 18 simulation runs and their raw totals. Run `./gradlew refreshExampleSiteData`
to copy the recordings into `docs/site` and regenerate the benchmark page and
its detailed CSV. Commit the page, CSV, and recordings together.
The Gradle tasks `regionalScalePairs` and `regionalScaleMip` can also run each
suite. They write CSVs to `build/reports/example-benchmark/` and recordings to
`build/regional-scale-recordings/` in this module. They accept
`-PscaleOrders`, `-PscaleCouriers` (a comma-separated list), and
`-PcourierHeap`.

## Delivery simulation

Build and serve the full replay grid, then open `/benchmarks/replay/`.
The simulation defaults to CP-SAT and 600 courier shifts.
The same build updates `/benchmarks/` with charts, tables, and a CSV download
generated from the 18 Barcelona runs.

```sh
./gradlew documentationSite
python3 -m http.server 8001 --bind 127.0.0.1 --directory build/site
```

To capture one scenario, choose a solver and a fleet size. The `barcelonaDay` task
uses the same dispatch loop as the benchmark and records routes and solver
events for the map.

```sh
./gradlew :matching-optimization-engine-benchmark:barcelonaDay \
  --args='--solver=MIN_COST_MAX_FLOW --couriers=700 --output=build/reports/replay/example.json.gz'
```

Each simulation recording is gzip-compressed JSON. The location samples come
from [ESA WorldCover 2021 v200](https://esa-worldcover.org/en/data-access)
under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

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
