"""Benchmark all six solvers on the Barcelona workload and record the same runs for Example."""

import argparse
import csv
import shutil
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from math import ceil
from pathlib import Path

from regional_scale_report import MODULE, SOLVER_NAMES, assert_same_input, chart_label, hours, render_chart

MAIN = "io.github.brayandm.matching.benchmark.BarcelonaExample"
REPO = MODULE.parent
SUITES = {
    "pairs": ("HOPCROFT_KARP", "HUNGARIAN", "MIN_COST_MAX_FLOW"),
    "mip": ("SCIP", "CP_SAT", "HIGHS"),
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


def read_trial(file, orders, fleet, suite):
    with file.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream))
    if (tuple(row["solver"] for row in rows) != SUITES[suite]
            or any(int(row["orders"]) != orders or int(row["completed"]) != orders
                   or int(row["couriers"]) != fleet for row in rows)):
        raise ValueError(f"Incomplete or mismatched results in {file}")
    return rows


def metric_table(rows):
    results = []
    for row in rows:
        times = "".join(
            f'<td>{chart_label(float(row[f"{clock}_{percentile}_s"]), "s")}</td>'
            for clock in ("delivery", "ready_delivery") for percentile in ("p50", "p95", "p99")
        )
        results.append(
            f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>{times}'
            f'<td>{hours(int(row["total_courier_s"]))}</td><td>{hours(float(row["cell_mean_cost_s"]))}</td>'
            f'<td>{int(row["completed"]) - int(row["completed_by_midnight"]):,}</td>'
            f'<td>{float(row["dispatch_s"]):,.1f}</td></tr>'
        )
    return f'''
      <div class="table-scroll" tabindex="0" role="region" aria-label="Delivery and cost metrics">
        <table>
          <colgroup span="1"></colgroup><colgroup span="3"></colgroup>
          <colgroup span="3"></colgroup><colgroup span="4"></colgroup>
          <thead>
            <tr><th scope="col" rowspan="2">Solver</th>
              <th scope="colgroup" colspan="3">Order placed → delivered</th>
              <th scope="colgroup" colspan="3">Order ready → delivered</th>
              <th scope="col" rowspan="2">Courier time (h)</th>
              <th scope="col" rowspan="2">Mean per cell (h)</th>
              <th scope="col" rowspan="2">After midnight</th>
              <th scope="col" rowspan="2">Compute time (s)</th></tr>
            <tr>{'<th scope="col">P50</th><th scope="col">P95</th><th scope="col">P99</th>' * 2}</tr>
          </thead>
          <tbody>{''.join(results)}</tbody>
        </table>
      </div>'''


def render_sweep(orders, fleets, results, jobs, link_prefix=""):
    tabs = []
    panels = []
    summary = []
    for fleet in reversed(fleets):
        pairs, mip = (results[fleet, suite] for suite in SUITES)
        assert_same_input(pairs + mip)
        tabs.append(
            f'<button type="button" role="tab" id="tab-{fleet}" aria-controls="fleet-{fleet}">'
            f'{fleet:,} shifts</button>'
        )
        panels.append(f'''
      <section role="tabpanel" tabindex="0" id="fleet-{fleet}" aria-labelledby="tab-{fleet}">
        <h2>{fleet:,} regular shifts</h2>
        <h3>Simple pairs</h3>{metric_table(pairs)}
        <p><a href="{link_prefix}{fleet}/pairs.csv">Download pair results</a></p>
        <h3>Grouped routes</h3>{metric_table(mip)}
        <p><a href="{link_prefix}{fleet}/mip.csv">Download grouped results</a></p>
      </section>''')
        best_labels = []
        for metric in ("delivery_p95_s", "ready_delivery_p95_s"):
            for rows in (pairs, mip):
                best = min(float(row[metric]) for row in rows)
                best_labels.append(f'<td>{chart_label(best, "s")}</td>')
        summary.append(f'<tr><th scope="row">{fleet:,}</th>{"".join(best_labels)}</tr>')
    timing = ("Trials ran sequentially." if jobs == 1
              else f"Up to {jobs} trials ran concurrently on the same host. CPU timings can reflect contention.")
    return f'''<section id="fleet-sweep" aria-labelledby="fleet-sweep-title">
    <h2 id="fleet-sweep-title">Fleet-size comparison</h2>
    <p>Six solvers dispatch the same {orders:,} orders at each fleet size. The benchmark uses
      a fixed simulated clock and the same reserve policy.</p>
    <p>{timing} Courier time includes reserve returns. Delivery times end at the completed handoff.</p>
    <h3 id="fleet-p95-title">Best delivery P95 by fleet size</h3>
    <p>Total time includes preparation. Ready to delivered starts when the order is ready for pickup.
      Each column shows the lowest P95 in its solver family, so the two clocks can have different winners.</p>
    <div class="table-scroll" tabindex="0" role="region" aria-labelledby="fleet-p95-title">
      <table>
        <colgroup span="1"></colgroup><colgroup span="2"></colgroup><colgroup span="2"></colgroup>
        <thead>
          <tr><th scope="col" rowspan="2">Shifts</th>
            <th scope="colgroup" colspan="2">Total · Order placed → delivered</th>
            <th scope="colgroup" colspan="2">Order ready → delivered</th></tr>
          <tr><th scope="col">Simple pairs</th><th scope="col">Grouped routes</th>
            <th scope="col">Simple pairs</th><th scope="col">Grouped routes</th></tr>
        </thead>
        <tbody>{''.join(summary)}</tbody>
      </table>
    </div>
    <div role="tablist" aria-label="Fleet size" hidden>{''.join(tabs)}</div>
{''.join(panels)}
  </section>
  <script>
    const tablist = document.querySelector('#fleet-sweep [role=tablist]');
    const tabs = Array.from(tablist.querySelectorAll('[role=tab]'));
    function select(index, focus = false) {{
      tabs.forEach((tab, i) => {{
        tab.setAttribute('aria-selected', String(i === index));
        tab.tabIndex = i === index ? 0 : -1;
        document.getElementById(tab.getAttribute('aria-controls')).hidden = i !== index;
      }});
      if (focus) tabs[index].focus();
    }}
    tabs.forEach((tab, i) => {{
      tab.addEventListener('click', () => select(i));
      tab.addEventListener('keydown', (event) => {{
        const next = {{ ArrowLeft:(i + tabs.length - 1) % tabs.length,
          ArrowRight:(i + 1) % tabs.length, Home:0, End:tabs.length - 1 }}[event.key];
        if (next === undefined) return;
        event.preventDefault();
        select(next, true);
      }});
    }});
    select(0);
    tablist.hidden = false;
  </script>'''


def render_fleet(fleet, orders, rows, timing_limit):
    coverage = []
    for row in rows:
        assigned = int(row["assigned"])
        pending = int(row["pending"])
        share = assigned / orders
        coverage.append(
            f'<li><span>{SOLVER_NAMES[row["solver"]]}</span><span class="split-track" aria-hidden="true">'
            f'<span style="--before-width: {share:.4%}"></span></span><strong>{share:.1%}</strong>'
            f'<span class="split-counts">{assigned:,} assigned · {pending:,} pending</span></li>'
        )
    timing = render_chart(rows, "solver_s", "Total solver time",
                          "Cumulative time spent in matching calls on a shared scale across fleets.",
                          "s", "latency", axis_limit=timing_limit, heading="h4")
    table = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>'
        f'<td>{int(row["assigned"]):,}</td>'
        f'<td>{int(row["pending"]):,}</td><td>{float(row["solver_s"]):,.2f}</td></tr>'
        for row in rows
    )
    return f'''<section id="fleet-{fleet}" aria-labelledby="fleet-{fleet}-title">
        <h3 id="fleet-{fleet}-title">{fleet:,} courier shifts</h3>
        <div class="benchmark-charts">
          <figure class="benchmark-chart chart-coverage">
            <figcaption>
              <h4>Order assignment at midnight</h4>
              <p>Each bar shows the share of the workload assigned to a courier.</p>
            </figcaption>
            <div class="split-key"><span>Assigned</span><span class="after">Pending</span></div>
            <ul class="chart-rows">{"".join(coverage)}</ul>
          </figure>
          {timing.strip()}
        </div>
        <div class="table-scroll" tabindex="0" role="region" aria-labelledby="fleet-{fleet}-title">
          <table>
            <thead><tr><th scope="col">Solver</th><th scope="col">Assigned</th>
              <th scope="col">Pending</th><th scope="col">Solver time (s)</th></tr></thead>
            <tbody>{table}</tbody>
          </table>
        </div>
      </section>'''


def render_benchmark(orders, rows, jobs, download):
    fleets = sorted({int(row["couriers"]) for row in rows})
    timing_limit = ceil(max(float(row["solver_s"]) for row in rows) / 100) * 100
    links = "".join(f'<a href="#fleet-{fleet}">{fleet:,} shifts</a>' for fleet in fleets)
    panels = "\n".join(
        render_fleet(fleet, orders, [row for row in rows if int(row["couriers"]) == fleet], timing_limit)
        for fleet in fleets
    )
    timing = ("Suites ran sequentially." if jobs == 1
              else f"Up to {jobs} suites ran concurrently, which can affect elapsed time.")
    return f'''<section id="barcelona-benchmark" aria-labelledby="barcelona-benchmark-title">
      <h2 id="barcelona-benchmark-title">Barcelona · {orders:,} orders</h2>
      <p>Each solver computes synergy and final assignments on the same workload.
        Dispatch repeats at each order arrival or courier availability event while it assigns orders.
        Solver time sums matching calls, including synergy and final assignments. Calls can overlap.
        Replay data comes from the same runs.
        Counts show the state at midnight. {timing}</p>
      <nav class="study-links" aria-label="Fleet sizes">{links}</nav>
      <p><a href="{download}">Download benchmark CSV</a></p>
      {panels}
    </section>'''


def write_report(root, orders, fleets, results, jobs):
    css = REPO / "docs/site"
    for name in ("style.css", "site-nav.css"):
        shutil.copyfile(css / name, root / name)
    rows = [row for fleet in fleets for suite in SUITES for row in results[fleet, suite]]
    with (root / "results.csv").open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=tuple(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    html = f'''<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Barcelona matching benchmark</title>
  <link rel="stylesheet" href="style.css">
  <link rel="stylesheet" href="site-nav.css">
</head>
<body>
  <main class="container benchmark-results">
    <h1 class="page-title">Barcelona matching benchmark</h1>
    {render_benchmark(orders, rows, jobs, "results.csv")}
  </main>
</body>
</html>
'''
    (root / "index.html").write_text(html, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--orders", type=positive, default=12_000)
    parser.add_argument("--fleets", type=fleet_sizes, default="600,700,800")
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
    recordings = MODULE / "build" / ("example-recordings" if args.orders == 12_000
                                     else f"example-recordings-{args.orders}")
    for fleet in args.fleets:
        (root / str(fleet)).mkdir()
    with ThreadPoolExecutor(max_workers=args.jobs) as executor:
        futures = {
            executor.submit(run_trial, runtime, root, recordings, args.orders, fleet, suite, args.heap): (fleet, suite)
            for fleet in reversed(args.fleets) for suite in SUITES
        }
        results = {futures[future]: future.result() for future in as_completed(futures)}
    write_report(root, args.orders, args.fleets, results, args.jobs)
    print(f"Report: {root / 'index.html'}", flush=True)


if __name__ == "__main__":
    main()
