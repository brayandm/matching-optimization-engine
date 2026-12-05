"""Benchmark all six solvers on the Barcelona workload and record the same runs for the delivery simulation."""

import argparse
import csv
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

from regional_scale_report import GROUPED_SOLVERS, MODULE, write_report

MAIN = "io.github.brayandm.matching.benchmark.delivery.BarcelonaExample"
REPO = MODULE.parent
SUITES = {
    "pairs": ("HOPCROFT_KARP", "HUNGARIAN", "MIN_COST_MAX_FLOW"),
    "mip": GROUPED_SOLVERS,
}


def positive(value):
    count = int(value)
    if count < 1:
        raise argparse.ArgumentTypeError("expected a positive integer")
    return count


def fleet_sizes(value):
    try:
        if ":" in value:
            start, end, step = map(positive, value.split(":"))
            if start > end or (end - start) % step:
                raise ValueError
            return list(range(start, end + 1, step))
        fleets = [positive(item) for item in value.split(",")]
        if len(set(fleets)) != len(fleets):
            raise ValueError
        return sorted(fleets)
    except (ValueError, argparse.ArgumentTypeError) as error:
        raise argparse.ArgumentTypeError("use a unique list or an inclusive START:END:STEP range") from error


def run_trial(runtime, root, recordings, orders, fleet, suite, heap):
    java, classpath = runtime
    directory = root / str(fleet)
    print(f"Starting {fleet:,} shifts · {suite}", flush=True)
    with (directory / f"{suite}.log").open("w", encoding="utf-8") as log:
        file = directory / f"{suite}.csv"
        command = [java, f"-Xmx{heap}", "-cp", classpath, MAIN, "benchmark",
                   str(file), str(recordings), str(orders), str(fleet), suite]
        result = subprocess.run(command, cwd=directory, stdout=log, stderr=subprocess.STDOUT)
        if result.returncode:
            raise RuntimeError(f"{fleet:,} shifts · {suite} failed. See {log.name}.")
    with file.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream))
    if (len(rows) != len(SUITES[suite]) or {row["solver"] for row in rows} != set(SUITES[suite])
            or any(int(row["orders"]) != orders or int(row["couriers"]) != fleet
                   or int(row["assigned"]) + int(row["pending"]) != orders for row in rows)):
        raise ValueError(f"Incomplete or mismatched results in {file}")
    print(f"Finished {fleet:,} shifts · {suite}", flush=True)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--orders", type=positive, default=12_000)
    parser.add_argument("--fleets", type=fleet_sizes, default="800,700,600")
    parser.add_argument("--jobs", type=positive, default=1, help="parallel JVMs, 1 for comparable compute timings")
    parser.add_argument("--heap", default="3g", help="maximum heap per benchmark JVM")
    parser.add_argument("--output", type=Path, help="new output directory")
    parser.add_argument("--runtime-manifest", type=Path, help="reuse a JVM and classpath from regionalBenchmarkRuntime")
    args = parser.parse_args()
    if args.output:
        root = args.output.resolve()
        root.mkdir(parents=True, exist_ok=False)
    else:
        build = MODULE / "build"
        build.mkdir(exist_ok=True)
        root = Path(tempfile.mkdtemp(prefix="regional-sweep-", dir=build))
    print(f"Results directory: {root}", flush=True)
    manifest = args.runtime_manifest or root / "runtime.txt"
    if not args.runtime_manifest:
        subprocess.run(
            [str(REPO / "gradlew"), ":matching-optimization-engine-benchmark:regionalBenchmarkRuntime",
             f"-PregionalRuntimeFile={manifest}", "--console=plain"], cwd=REPO, check=True
        )
    runtime = manifest.read_text(encoding="utf-8").splitlines()
    recordings = root / "recordings"
    for fleet in args.fleets:
        (root / str(fleet)).mkdir()
    with ThreadPoolExecutor(max_workers=args.jobs) as executor:
        futures = {
            executor.submit(run_trial, runtime, root, recordings, args.orders, fleet, suite, args.heap): (fleet, suite)
            for fleet in reversed(args.fleets) for suite in SUITES
        }
        results = {futures[future]: future.result() for future in as_completed(futures)}
    rows = [row for fleet in args.fleets for suite in SUITES for row in results[fleet, suite]]
    write_report(root, args.orders, rows, args.jobs, recordings)
    print(f"Report: {root / 'index.html'}", flush=True)


if __name__ == "__main__":
    main()
