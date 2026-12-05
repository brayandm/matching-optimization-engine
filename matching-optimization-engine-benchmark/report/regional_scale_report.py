"""Render the published Barcelona benchmark and shared regional report charts."""

import csv
import gzip
import json
import re
import shutil
import sys
from hashlib import sha256
from html import escape
from math import ceil, floor, log10
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
SITE = MODULE.parent / "docs/site/benchmarks"

ENVIRONMENT_FIELDS = ("java_version", "os", "architecture", "max_heap_bytes")
GROUPED_SOLVERS = ("SCIP", "CP_SAT", "HIGHS")

SOLVER_NAMES = {
    "HOPCROFT_KARP": "Hopcroft–Karp",
    "HUNGARIAN": "Hungarian",
    "MIN_COST_MAX_FLOW": "Min-cost max-flow",
    "SCIP": "SCIP",
    "CP_SAT": "CP-SAT",
    "HIGHS": "HiGHS",
}


def chart_label(value, unit, approximate=True):
    if not unit:
        return f"{value:,.0f}"
    if unit == "ms":
        if value < 1:
            return f"{value * 1000:,.0f} µs"
        rounded = round(value, 1)
        prefix = "~" if approximate and rounded != value else ""
        return f"{prefix}{rounded:,.1f}".removesuffix(".0") + " ms"

    seconds = value * {"s": 1, "min": 60, "h": 3600}[unit]
    if seconds >= 1000 * 3600:
        size = 3600
    elif round(seconds) >= 3600:
        size = 60
    else:
        size = 1
    rounded = round(seconds / size) * size
    prefix = "~" if approximate and abs(rounded - seconds) > 1e-8 else ""
    whole_hours, remainder = divmod(rounded, 3600)
    minutes, whole_seconds = divmod(remainder, 60)
    if whole_hours:
        detail = f" {minutes} min" if minutes else ""
        return f"{prefix}{whole_hours:,} h{detail}"
    if minutes:
        detail = f" {whole_seconds} s" if whole_seconds else ""
        return f"{prefix}{minutes} min{detail}"
    return f"{prefix}{whole_seconds} s"


def render_chart(rows, key, title, explanation, unit, chart_type, *, axis_limit, heading):
    values = [
        (escape(SOLVER_NAMES[row["solver"]]), float(row[key]) if row[key] else None)
        for row in rows
    ]
    measured = [value for _, value in values if value is not None]
    peak = max(measured, default=0)
    magnitude = 10 ** floor(log10(peak)) if peak else 1
    limit = axis_limit or (ceil(peak / magnitude) * magnitude if peak else 1)
    minimum = min(measured, default=0)
    leaders = " and ".join(solver for solver, value in values if value == minimum)
    compact = chart_label(minimum, unit)
    bars = "\n".join(
        f'          <li><span>{solver}</span><span class="chart-track" aria-hidden="true">'
        f'<span style="--bar-width: {100 * (value or 0) / limit:.4f}%"></span></span>'
        f'<strong>{chart_label(value, unit) if value is not None else "—"}</strong></li>'
        for solver, value in values
    )
    axis = "" if peak == 0 else f"""
        <div class="chart-axis" aria-hidden="true">
          <span>0</span><span>{chart_label(limit / 2, unit, False)}</span>
          <span>{chart_label(limit, unit, False)}</span>
        </div>"""
    if not measured:
        lead = "No orders were assigned."
    elif peak == 0 and len(measured) == len(rows):
        lead = "All solvers tied at zero."
    elif any(value != minimum and chart_label(value, unit) == compact for value in measured):
        lead = f"{leaders} recorded the lowest value. See the table for differences hidden by rounding."
    else:
        lead = f"{leaders} recorded the lowest value at {compact}."
    return f"""
      <figure class="benchmark-chart chart-{chart_type}">
        <figcaption>
          <{heading}>{title}</{heading}>
          <p>{explanation}</p>
        </figcaption>
        <ul class="chart-rows">
{bars}
        </ul>{axis}
        <p class="chart-result">{lead}</p>
      </figure>"""


def hours(seconds):
    return f"{seconds / 3600:,.2f}"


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
    grouped = [row for row in smallest_rows if row["solver"] in GROUPED_SOLVERS]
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


def write_report(root, orders, rows, jobs, recordings):
    css = MODULE.parent / "docs/site"
    for name in ("style.css", "site-nav.css"):
        shutil.copyfile(css / name, root / name)
    rows = [replay_metrics(row, recordings) for row in rows]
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


def refresh_example(directory, results, recordings):
    filename = "example-benchmark.csv"
    index = directory / "index.html"
    page = index.read_text(encoding="utf-8")
    start = "    <!-- Barcelona benchmark results -->\n"
    end = "    <!-- End Barcelona benchmark results -->"
    before, _, remaining = page.partition(start)
    _, _, after = remaining.partition(end)
    if not after:
        raise ValueError(f"Missing Barcelona benchmark results markers in {index}")
    with results.open(encoding="utf-8", newline="") as source:
        rows = [replay_metrics(row, recordings) for row in csv.DictReader(source)]
    orders = int(rows[0]["orders"])
    intro_start = "    <!-- Barcelona benchmark introduction -->\n"
    intro_end = "    <!-- End Barcelona benchmark introduction -->"
    heading, _, intro = before.partition(intro_start)
    _, _, navigation = intro.partition(intro_end)
    if not navigation:
        raise ValueError(f"Missing Barcelona benchmark introduction markers in {index}")
    before = f"{heading}{intro_start}    {render_introduction(orders, rows)}\n{intro_end}{navigation}"
    example = render_benchmark(orders, rows, 1)
    csv_path = directory / filename
    write_benchmark_csv(csv_path, rows)
    digest = sha256(csv_path.read_bytes()).hexdigest()
    before, updated = re.subn(r'<meta name="benchmark-data-sha256" content="[0-9a-f]{64}">',
                              f'<meta name="benchmark-data-sha256" content="{digest}">', before)
    if updated != 1:
        raise ValueError(f"Missing or duplicate benchmark data digest in {index}")
    index.write_text(f"{before}{start}    {example}\n{end}{after}", encoding="utf-8")


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--refresh-example":
        directory = Path(sys.argv[2])
        refresh_example(directory, Path(sys.argv[3]), directory / "replay/recordings")
    else:
        refresh_example(SITE, MODULE / "build/reports/example-benchmark/results.csv",
                        MODULE / "build/example-recordings")
