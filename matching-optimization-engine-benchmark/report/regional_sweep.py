"""Benchmark all six solvers on the Barcelona workload and record the same runs for Example."""

import argparse
import csv
import gzip
import json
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


def replay_metrics(row, recordings):
    solver = row["solver"].lower().replace("_", "-")
    file = recordings / f'{solver}-{row["couriers"]}.json.gz'
    with gzip.open(file, "rt", encoding="utf-8") as source:
        replay = json.load(source)
    if (replay["version"] != 10 or replay["dayStart"] != 28_800 or replay["duration"] != 115_200
            or str(replay["seed"]) != "0" or replay["solver"] != row["solver"]
            or len(replay["orders"]) != int(row["orders"])
            or len(replay["couriers"]) != int(row["couriers"])
            or replay["acceptedOrders"] != int(row["assigned"])
            or replay["pendingOrders"] != int(row["pending"])
            or abs(replay["solverSeconds"] - float(row["solver_s"])) > 1e-6):
        raise ValueError(f"Recording and benchmark row do not match: {file}")

    orders = {order["id"]: order for order in replay["orders"]}
    deliveries = {stop["order"]: stop["departure"]
                  for route in replay["routes"] for stop in route["stops"] if stop["kind"] == "DROP_OFF"}
    if len(deliveries) != replay["acceptedOrders"]:
        raise ValueError(f"Missing delivery times in {file}")
    percentiles = {}
    for start in ("appears", "ready"):
        elapsed = sorted(completed - orders[order][start] for order, completed in deliveries.items())
        for percentile in (50, 95, 99):
            rank = ceil(percentile * len(elapsed) / 100) - 1
            percentiles[f"{start}_p{percentile}_s"] = elapsed[rank] if elapsed else None
    last_delivery = max(deliveries.values(), default=None)
    last_delivery_clock = "—"
    if last_delivery is not None:
        day, local_seconds = divmod(int(last_delivery), 86_400)
        hours, remainder = divmod(local_seconds, 3600)
        minutes, seconds = divmod(remainder, 60)
        last_delivery_clock = f"{hours:02}:{minutes:02}:{seconds:02}" + (" next day" if day else "")
    return {
        **row,
        **percentiles,
        "assigned_by_midnight": sum(len(route["orders"]) for route in replay["routes"] if route["started"] < 86_400),
        "delivered_by_midnight": sum(completed <= 86_400 for completed in deliveries.values()),
        "last_delivery_clock": last_delivery_clock,
        "delivered_within_40": sum(
            completed - orders[order]["appears"] <= 40 * 60 for order, completed in deliveries.items()
        ),
        "route_h": sum(route["finished"] - route["started"] for route in replay["routes"]) / 3600,
        "routes": len(replay["routes"]),
        "pooled_routes": sum(len(route["orders"]) > 1 for route in replay["routes"]),
    }


def split_chart(rows, orders, key, title, explanation, before, after):
    bars = []
    for row in rows:
        count = int(row[key])
        share = count / orders
        bars.append(
            f'<li><span>{SOLVER_NAMES[row["solver"]]}</span><span class="split-track" aria-hidden="true">'
            f'<span style="--before-width: {share:.4%}"></span></span><strong>{share:.1%}</strong>'
            f'<span class="split-counts">{count:,} {before.lower()} · {orders - count:,} {after.lower()}</span></li>'
        )
    return f'''<figure class="benchmark-chart chart-coverage">
            <figcaption>
              <h4>{title}</h4>
              <p>{explanation}</p>
            </figcaption>
            <div class="split-key"><span>{before}</span><span class="after">{after}</span></div>
            <ul class="chart-rows">{"".join(bars)}</ul>
          </figure>'''


FLEET_CHARTS = (
    ("solver_s", "Total solver time", "Cumulative time in matching calls, including synergy and final assignments.",
     "s", "latency", 100),
    ("appears_p95_s", "Delivery P95 from placement", "Measured from placement among completed orders only.",
     "s", "latency", 300),
    ("ready_p95_s", "Delivery P95 from readiness", "Measured from pickup readiness among completed orders only.",
     "s", "latency", 300),
    ("route_h", "Total courier time on routes", "Sum of the time from each assigned route’s start to its last handoff.",
     "h", "effort", 100),
)


def render_fleet_overview(fleet, rows):
    midnight = max(row["delivered_by_midnight"] for row in rows)
    midnight_leaders = ", ".join(SOLVER_NAMES[row["solver"]] for row in rows
                                 if row["delivered_by_midnight"] == midnight)
    completed = [int(row["assigned"]) for row in rows]
    closeout = f"{min(completed):,}"
    if min(completed) != max(completed):
        closeout += f"–{max(completed):,}"
    fastest = min(rows, key=lambda row: float(row["solver_s"]))
    return f'''<div class="fleet-results" id="benchmark-summary-{fleet}">
          <h3 id="fleet-{fleet}-title">{fleet:,} courier shifts</h3>
          <dl class="fleet-metrics">
            <div><dt>Most delivered by midnight</dt><dd><strong>{midnight:,}</strong><span>{midnight_leaders}</span></dd></div>
            <div><dt>Delivered by 08:00</dt><dd><strong>{closeout}</strong><span>Across solvers</span></dd></div>
            <div><dt>Lowest cumulative solver time</dt><dd><strong>{float(fastest["solver_s"]):,.2f} s</strong><span>{SOLVER_NAMES[fastest["solver"]]}</span></dd></div>
          </dl>
        </div>'''


def render_fleet(fleet, orders, rows, limits):
    coverage = split_chart(rows, orders, "assigned_by_midnight", "Order assignment at midnight",
                           "Share of all orders assigned to a courier by midnight.", "Assigned", "Pending")
    delivery = split_chart(rows, orders, "delivered_by_midnight", "Delivery completion at midnight",
                           "Share of all orders handed off to customers by midnight.", "Delivered", "Still open")
    closeout = split_chart(rows, orders, "assigned", "Delivery completion by 08:00",
                           "Share of all orders delivered by the end of the simulation.", "Delivered", "Still open")
    charts = [render_chart(rows, key, title, description, unit, style, axis_limit=limits[key], heading="h4").strip()
              for key, title, description, unit, style, _ in FLEET_CHARTS]
    table = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>'
        f'<td>{row["assigned_by_midnight"]:,}</td><td>{row["delivered_by_midnight"]:,}</td>'
        f'<td>{int(row["assigned"]) - row["delivered_by_midnight"]:,}</td>'
        f'<td>{int(row["assigned"]):,}</td><td>{int(row["pending"]):,}</td>'
        f'<td>{row["last_delivery_clock"]}</td>'
        f'<td>{row["delivered_within_40"]:,} ({row["delivered_within_40"] / orders:.2%})</td>'
        f'<td>{row["routes"]:,}</td><td>{row["pooled_routes"]:,}</td>'
        f'<td>{row["route_h"]:,.2f}</td><td>{float(row["solver_s"]):,.2f}</td></tr>'
        for row in rows
    )
    percentiles = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>' + "".join(
            f'<td>{chart_label(value, "s") if value is not None else "—"}</td>'
            for value in (row[f"{start}_p{p}_s"] for start in ("appears", "ready") for p in (50, 95, 99))
        ) + "</tr>"
        for row in rows
    )
    coverage_by_solver = [int(row["assigned"]) / orders for row in rows]
    coverage_note = (
        "<p>Every solver delivered all orders. Delivery percentiles cover the full workload.</p>"
        if min(coverage_by_solver) == 1
        else "<p>Delivery percentiles only include completed orders. Use the final delivery count to compare coverage.</p>"
    )
    return f'''<section id="fleet-{fleet}" aria-labelledby="fleet-{fleet}-title">
        {render_fleet_overview(fleet, rows)}
        {coverage_note}
        <div class="benchmark-charts">
          {coverage}
          {delivery}
          {closeout}
          {''.join(charts)}
        </div>
        <div class="table-scroll" tabindex="0" role="region" aria-labelledby="fleet-{fleet}-title">
          <table>
            <thead><tr><th scope="col">Solver</th><th scope="col">Assigned before midnight</th>
              <th scope="col">Delivered by midnight</th>
              <th scope="col">Delivered after midnight</th>
              <th scope="col">Delivered by 08:00</th><th scope="col">Pending at 08:00</th>
              <th scope="col">Last delivery</th>
              <th scope="col">Delivered within 40 min</th>
              <th scope="col">Routes</th><th scope="col">Routes with 2+ orders</th>
              <th scope="col">Courier time (h)</th><th scope="col">Solver time (s)</th></tr></thead>
            <tbody>{table}</tbody>
          </table>
        </div>
        <h4 id="fleet-{fleet}-delivery-times">Delivery times among completed orders</h4>
        <p>The 40-minute share uses all {orders:,} orders and measures delivery from placement.
          Both measures include handoffs after midnight. The first percentile clock
          includes preparation. The second starts when the order is ready for pickup.</p>
        <div class="table-scroll" tabindex="0" role="region" aria-labelledby="fleet-{fleet}-delivery-times">
          <table>
            <colgroup span="1"></colgroup><colgroup span="3"></colgroup><colgroup span="3"></colgroup>
            <thead>
              <tr><th scope="col" rowspan="2">Solver</th>
                <th scope="colgroup" colspan="3">From placement</th>
                <th scope="colgroup" colspan="3">From readiness</th></tr>
              <tr>{'<th scope="col">P50</th><th scope="col">P95</th><th scope="col">P99</th>' * 2}</tr>
            </thead>
            <tbody>{percentiles}</tbody>
          </table>
        </div>
      </section>'''


def render_benchmark(orders, rows, jobs, download, recordings):
    rows = [replay_metrics(row, recordings) for row in rows]
    fleets = sorted({int(row["couriers"]) for row in rows}, reverse=True)
    limits = {
        key: max(step, ceil(max(float(row[key] or 0) for row in rows) / step) * step)
        for key, _, _, _, _, step in FLEET_CHARTS
    }
    tabs = "".join(f'<button type="button" role="tab" id="tab-{fleet}" aria-controls="fleet-{fleet}">'
                   f'{fleet:,} shifts</button>' for fleet in fleets)
    panels = "\n".join(
        render_fleet(fleet, orders, [row for row in rows if int(row["couriers"]) == fleet], limits)
        for fleet in fleets
    )
    timing = ("Suites ran sequentially." if jobs == 1
              else f"Up to {jobs} suites ran concurrently, which can affect elapsed time.")
    return f'''<section id="barcelona-benchmark" aria-labelledby="barcelona-benchmark-title">
      <h2 id="barcelona-benchmark-title">Barcelona · {orders:,} orders</h2>
      <p>Each solver computes synergy and final assignments on the same workload, generated with seed 0.
        Dispatch runs when an order arrives, a pending order becomes ready, a courier becomes
        available, or midnight begins. It repeats at that simulated time while it assigns orders.
        Dispatch continues for pending orders after intake closes. Couriers still on duty at
        midnight continue until every order is delivered or until 08:00 the following day.
        For solvers that optimize route cost, every second beyond the 45-minute delivery target
        adds to the route cost.
        Solver time sums matching calls, including synergy and final assignments. Calls can overlap,
        and solver time limits can affect assignments even with the same seed.
        Replay data comes from the same runs.
        The report shows progress at midnight and at the end of the simulation. Delivery percentiles
        and route hours include handoffs after midnight. {timing}</p>
      <p><a href="{download}">Download benchmark CSV</a></p>
      <div class="fleet-tabs" role="tablist" aria-label="Fleet size" hidden>{tabs}</div>
      {panels}
    </section>
    <section class="benchmark-conclusion" id="benchmark-conclusion" aria-labelledby="benchmark-conclusion-title">
      <h2 id="benchmark-conclusion-title">Overall benchmark conclusion</h2>
      <dl class="benchmark-families">
        <div>
          <dt>Single-order matching without costs</dt>
          <dd>Hopcroft–Karp maximizes the number of orders assigned.</dd>
        </div>
        <div>
          <dt>Single-order matching with costs</dt>
          <dd>Hungarian and min-cost max-flow use route costs to choose among assignments that cover the same number of orders.</dd>
        </div>
        <div>
          <dt>Grouped route matching</dt>
          <dd>SCIP and HiGHS use mixed-integer programming (MIP). CP-SAT solves the same grouped assignment problem.</dd>
        </div>
      </dl>
      <div class="benchmark-recommendation">
        <h3>Choose grouped routes with CP-SAT</h3>
        <p>Grouped matching typically takes more computation. It fits delivery because one courier can serve up
          to three orders in one trip. Across the tested fleets, grouped solvers used fewer courier hours.</p>
        <p>The three grouped solvers delivered similar numbers of orders by midnight. CP-SAT had the lowest
          cumulative solver time among them at every tested fleet size.</p>
      </div>
    </section>
    <script>
      (() => {{
        const tablist = document.querySelector('#barcelona-benchmark .fleet-tabs');
        const tabs = Array.from(tablist.querySelectorAll('[role=tab]'));
        const panels = tabs.map(tab => document.getElementById(tab.getAttribute('aria-controls')));
        const overviews = panels.map(panel => panel.querySelector('.fleet-results'));
        panels.forEach((panel, index) => {{
          panel.setAttribute('role', 'tabpanel');
          panel.setAttribute('aria-labelledby', tabs[index].id);
          panel.tabIndex = 0;
        }});

        function select(index, updateUrl = false) {{
          tabs.forEach((tab, position) => {{
            const active = position === index;
            tab.setAttribute('aria-selected', String(active));
            tab.tabIndex = active ? 0 : -1;
            panels[position].hidden = !active;
          }});
          const hash = '#' + panels[index].id;
          if (updateUrl && location.hash !== hash) history.pushState(null, '', hash);
        }}

        function selectFromUrl() {{
          const index = panels.findIndex((panel, position) => '#' + panel.id === location.hash ||
            '#' + panel.querySelector('h3').id === location.hash ||
            '#' + overviews[position].id === location.hash);
          if (index >= 0) select(index);
        }}

        tabs.forEach((tab, index) => {{
          tab.addEventListener('click', () => select(index, true));
          tab.addEventListener('keydown', event => {{
            const next = {{
              ArrowLeft: (index + tabs.length - 1) % tabs.length,
              ArrowRight: (index + 1) % tabs.length,
              Home: 0,
              End: tabs.length - 1
            }}[event.key];
            if (next === undefined) return;
            event.preventDefault();
            select(next, true);
            tabs[next].focus();
          }});
        }});
        window.addEventListener('hashchange', selectFromUrl);
        select(0);
        selectFromUrl();
        tablist.hidden = false;
      }})();
    </script>'''


def write_report(root, orders, fleets, results, jobs, recordings):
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
    {render_benchmark(orders, rows, jobs, "results.csv", recordings)}
  </main>
</body>
</html>
'''
    (root / "index.html").write_text(html, encoding="utf-8")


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
    write_report(root, args.orders, args.fleets, results, args.jobs, recordings)
    print(f"Report: {root / 'index.html'}", flush=True)


if __name__ == "__main__":
    main()
