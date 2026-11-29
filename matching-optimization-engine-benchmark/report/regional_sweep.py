"""Benchmark all six solvers on the Barcelona workload and record the same runs for the delivery simulation."""

import argparse
import csv
import gzip
import json
import shutil
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from html import escape
from math import ceil
from pathlib import Path

from regional_scale_report import MODULE, SOLVER_NAMES, assert_same_input, chart_label, hours, render_chart

MAIN = "io.github.brayandm.matching.benchmark.BarcelonaExample"
REPO = MODULE.parent
SUITES = {
    "pairs": ("HOPCROFT_KARP", "HUNGARIAN", "MIN_COST_MAX_FLOW"),
    "mip": ("SCIP", "CP_SAT", "HIGHS"),
}
ENVIRONMENT_FIELDS = ("java_version", "os", "architecture", "max_heap_bytes")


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
    for label, start in (("placement", "appears"), ("ready", "ready")):
        elapsed = sorted(completed - orders[order][start] for order, completed in deliveries.items())
        for percentile in (50, 95, 99):
            rank = ceil(percentile * len(elapsed) / 100) - 1
            percentiles[f"{label}_p{percentile}_s"] = elapsed[rank] if elapsed else None
        percentiles[f"{label}_max_s"] = elapsed[-1] if elapsed else None
    ready_waits = sorted(
        max(0, route["started"] - orders[order]["ready"])
        for route in replay["routes"] for order in route["orders"]
    )
    urgent_assignments = sum(
        isinstance(dispatch, dict) and dispatch["status"] == "URGENT_ASSIGNED"
        for dispatch in replay["dispatches"]
    )
    last_delivery = max(deliveries.values(), default=None)
    last_delivery_clock = "—"
    if last_delivery is not None:
        day, local_seconds = divmod(int(last_delivery), 86_400)
        hours, remainder = divmod(local_seconds, 3600)
        minutes, seconds = divmod(remainder, 60)
        last_delivery_clock = f"{hours:02}:{minutes:02}:{seconds:02}" + (" next day" if day else "")
    delivered_by_midnight = sum(completed <= 86_400 for completed in deliveries.values())
    delivered_within_45 = sum(
        completed - orders[order]["appears"] <= 45 * 60 for order, completed in deliveries.items()
    )
    return {
        **row,
        **percentiles,
        "assigned_by_midnight": sum(len(route["orders"]) for route in replay["routes"] if route["started"] < 86_400),
        "delivered_by_midnight": delivered_by_midnight,
        "delivered_after_midnight": len(deliveries) - delivered_by_midnight,
        "delivered": len(deliveries),
        "last_delivery": last_delivery,
        "last_delivery_clock": last_delivery_clock,
        "ready_to_assigned_p99_s": ready_waits[ceil(0.99 * len(ready_waits)) - 1] if ready_waits else None,
        "ready_to_assigned_max_s": ready_waits[-1] if ready_waits else None,
        "urgent_assignments": urgent_assignments,
        "delivered_within_45": delivered_within_45,
        "delivered_within_45_pct": round(100 * delivered_within_45 / len(orders), 6),
        "route_h": sum(route["finished"] - route["started"] for route in replay["routes"]) / 3600,
        "routes": len(replay["routes"]),
        "pooled_routes": sum(len(route["orders"]) > 1 for route in replay["routes"]),
        "wall_s": replay["wallSeconds"],
    }


def write_benchmark_csv(path, rows):
    fields = (
        "solver", "orders", "couriers", "assigned", "pending", "solver_s",
        "assigned_by_midnight", "delivered_by_midnight", "delivered_after_midnight", "delivered",
        "last_delivery_clock", "delivered_within_45", "delivered_within_45_pct",
        "placement_p50_s", "placement_p95_s", "placement_p99_s", "placement_max_s",
        "ready_p50_s", "ready_p95_s", "ready_p99_s", "ready_max_s",
        "ready_to_assigned_p99_s", "ready_to_assigned_max_s",
        "urgent_assignments", "routes", "pooled_routes", "route_h", "wall_s",
    )
    if all(field in rows[0] for field in ENVIRONMENT_FIELDS):
        fields += ENVIRONMENT_FIELDS
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields, extrasaction="ignore", lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def split_chart(rows, orders, key, title, explanation, before, after, *, show_last_delivery=False):
    bars = []
    for row in rows:
        count = int(row[key])
        share = count / orders
        counts = f"{count:,} {before.lower()} · {orders - count:,} {after.lower()}"
        if show_last_delivery:
            counts += f' · Last delivery {row["last_delivery_clock"]}'
        bars.append(
            f'<li><span>{SOLVER_NAMES[row["solver"]]}</span><span class="split-track" aria-hidden="true">'
            f'<span style="--before-width: {share:.4%}"></span></span><strong>{share:.1%}</strong>'
            f'<span class="split-counts">{counts}</span></li>'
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
    ("placement_p95_s", "Delivery P95 from placement", "Measured from placement among completed orders only.",
     "s", "latency", 300),
    ("ready_p95_s", "Delivery P95 from readiness", "Measured from pickup readiness among completed orders only.",
     "s", "latency", 300),
    ("route_h", "Total courier time on routes", "Sum of the time from each assigned route’s start to its last handoff.",
     "h", "effort", 100),
)


def render_fleet(fleet, orders, rows, limits):
    within_target = split_chart(rows, orders, "delivered_within_45", "Delivery within 45 minutes",
                                "Share of all orders delivered within 45 minutes of placement, including preparation time.",
                                "Within 45 min", "Outside window")
    delivery = split_chart(rows, orders, "delivered_by_midnight", "Delivery completion at midnight",
                           "Share of all orders handed off to customers by midnight.", "Delivered", "Still open",
                           show_last_delivery=True)
    charts = [render_chart(rows, key, title, description, unit, style, axis_limit=limits[key], heading="h4").strip()
              for key, title, description, unit, style, _ in FLEET_CHARTS]
    percentiles = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>' + "".join(
            f'<td>{chart_label(value, "s") if value is not None else "—"}</td>'
            for value in (row[f"{start}_p{p}_s"] for start in ("placement", "ready") for p in (50, 95, 99))
        ) + "</tr>"
        for row in rows
    )
    return f'''<section id="fleet-{fleet}" aria-labelledby="fleet-{fleet}-title">
        <h3 id="fleet-{fleet}-title">{fleet:,} courier shifts</h3>
        <div class="benchmark-charts">
          {within_target}
          {delivery}
          {''.join(charts)}
        </div>
        <div class="table-scroll" tabindex="0" role="region" aria-labelledby="fleet-{fleet}-delivery-times">
          <table>
            <caption id="fleet-{fleet}-delivery-times">Delivery times among completed orders</caption>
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


def render_introduction(orders, rows):
    fleets = sorted({int(row["couriers"]) for row in rows})
    fleet_sizes = ", ".join(f"{fleet:,}" for fleet in fleets[:-1])
    fleet_sizes = f"{fleet_sizes} or {fleets[-1]:,}" if fleet_sizes else f"{fleets[-1]:,}"
    return f'''<p>We simulate {orders:,} delivery orders in Barcelona per run with {fleet_sizes} courier
      shifts. At each fleet size, all solvers handle the same simulated orders and courier shifts.</p>
    <p>We compare delivery times, total courier route hours, and time spent in the solver.
      Some solvers assign one order per route, while others can group up to three orders on a route.</p>'''


def render_benchmark(orders, rows, jobs):
    environment = ""
    if all(rows[0].get(field) for field in ENVIRONMENT_FIELDS):
        java_version, os, architecture, heap = (rows[0][field] for field in ENVIRONMENT_FIELDS)
        environment = (
            f'\n      <p>Java {escape(java_version)}, {escape(os)} {escape(architecture)}, '
            f'and a {int(heap) / 2**30:g} GiB maximum Java heap.</p>'
        )
    delivery_summary = ""
    if all(int(row["delivered"]) == orders for row in rows):
        last = max(rows, key=lambda row: row["last_delivery"])
        last_delivery_time = last["last_delivery_clock"].replace(" next day", " the following day")
        completion_window = " before 03:00" if last["last_delivery"] < (24 + 3) * 3600 else ""
        delivery_summary = (
            f'\n      <p>Every solver delivered all {orders:,} orders at each fleet size{completion_window}.\n'
            f'        The last delivery was at {last_delivery_time}.</p>'
        )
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
    timing = (
        f" Up to {jobs} benchmark suites ran at the same time."
        if jobs > 1 else ""
    )
    smallest_fleet = fleets[-1]
    smallest_rows = [row for row in rows if int(row["couriers"]) == smallest_fleet]
    grouped = [row for row in smallest_rows if row["solver"] in SUITES["mip"]]
    grouped_summary = ""
    if grouped and all(row["placement_p95_s"] is not None for row in grouped):
        slowest_p95 = max(row["placement_p95_s"] for row in grouped)
        grouped_summary = (
            f' With {smallest_fleet:,} shifts, 95% of\n'
            f'        orders arrived within about {round(slowest_p95 / 60)} minutes of placement with grouped routes.'
        )
    cp_sat = next((row for row in grouped if row["solver"] == "CP_SAT"), None)
    solver_summary = ""
    if cp_sat is not None:
        solver_summary = (
            '\n      <p>CP-SAT is the recommended choice for grouped routes at this scale because of its solver speed.\n'
            f'        With {smallest_fleet:,} shifts, CP-SAT used about {cp_sat["route_h"]:,.0f} courier hours and spent '
            f'{chart_label(float(cp_sat["solver_s"]), "s")} in solver calls.</p>'
        )
    return f'''<section id="barcelona-benchmark" aria-labelledby="results">
      <h2 id="results">Results</h2>{delivery_summary}
      <p>Solvers that minimize route cost add a penalty for each second a delivery exceeds 45 minutes
        from placement. Total solver time adds up the time spent comparing cell groupings and choosing
        assignments, including calls that run in parallel.{timing}</p>{environment}
      <div class="fleet-tabs" role="tablist" aria-label="Fleet size" hidden>{tabs}</div>
      {panels}
    </section>
    <section class="benchmark-conclusion" id="benchmark-conclusion" aria-labelledby="benchmark-conclusion-title">
      <h2 id="benchmark-conclusion-title">Overall benchmark conclusion</h2>
      <h3>Grouped routes with CP-SAT</h3>
      <p>Grouping lets one courier deliver up to three orders on a route. Across the tested fleets, grouped
        matching used fewer courier hours.{grouped_summary}</p>
      <p>Route selection uses a yes-or-no decision for each candidate route. Linear constraints ensure
        that each courier and each order appears on at most one selected route. SCIP and HiGHS solve
        this as a mixed-integer programming (MIP) problem. CP-SAT solves the same selection problem
        using constraint programming and SAT techniques.</p>{solver_summary}
      <p>With more candidate routes per dispatch group, CP-SAT may take longer and solver rankings can
        change. In the separate grouped algorithm benchmark with 128 nodes and 512
        candidates, HiGHS reached the same optimum with a median of 4.52 s, compared with 4.67 s for
        CP-SAT. If dispatch groups grow substantially, compare CP-SAT, HiGHS, and SCIP on representative
        delivery workloads using the same time budget. Measure dispatch latency and the quality of
        the assignments each solver returns.</p>
      <p>These results come from simulated orders and routes. Before using this approach in production,
        validate it with real order and courier data, actual road distances, estimated travel times checked
        against observed trips, and restaurant preparation times.</p>
      <p>To adapt the matching to local demand and courier availability, improve how candidate routes are
        generated and test larger sets of routes, couriers, and orders in each solve. Larger H3 cells can
        bring more nearby orders and couriers into the same solve. Measure the effect on courier hours,
        delivery times, and dispatch latency before raising these limits.</p>
    </section>
    <script>
      (() => {{
        const tablist = document.querySelector('#barcelona-benchmark .fleet-tabs');
        const tabs = Array.from(tablist.querySelectorAll('[role=tab]'));
        const panels = tabs.map(tab => document.getElementById(tab.getAttribute('aria-controls')));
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
          const hash = location.hash.replace(/^#benchmark-summary-/, '#fleet-');
          const index = panels.findIndex(panel => '#' + panel.id === hash ||
            '#' + panel.querySelector('h3').id === hash);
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
    rows = [
        replay_metrics(row, recordings)
        for fleet in fleets for suite in SUITES for row in results[fleet, suite]
    ]
    write_benchmark_csv(root / "results.csv", rows)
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
    {render_introduction(orders, rows)}
    <p><a href="results.csv" download>Download benchmark results (CSV)</a></p>
    {render_benchmark(orders, rows, jobs)}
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
