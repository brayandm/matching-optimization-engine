"""Publish the separate regional pair and MIP scale results."""

import csv
import shutil
from html import escape
from math import ceil, floor, log10
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
REPORTS = MODULE / "build/reports/regional-scale"
SITE = MODULE.parent / "docs/site/benchmarks"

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


def render_chart(rows, key, title, explanation, unit, chart_type, divisor=1):
    values = [
        (escape(SOLVER_NAMES[row["solver"]]), float(row[key]) / divisor if row[key] else None)
        for row in rows
    ]
    measured = [value for _, value in values if value is not None]
    peak = max(measured, default=0)
    magnitude = 10 ** floor(log10(peak)) if peak else 1
    limit = ceil(peak / magnitude) * magnitude if peak else 1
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
      <figure class="benchmark-chart chart-{chart_type}{' chart-lollipop' if key == 'last_delivery_s' else ''}">
        <figcaption>
          <h3>{title}</h3>
          <p>{explanation}</p>
        </figcaption>
        <ul class="chart-rows">
{bars}
        </ul>{axis}
        <p class="chart-result">{lead}</p>
      </figure>"""


def hours(seconds):
    return f"{seconds / 3600:,.2f}"


CHARTS = (
    (
        "dispatch_s",
        "Total dispatch time",
        "Wall-clock time for all eight workers to finish matching across the region.",
        "s",
        "dispatch",
    ),
    (
        "solve_p95_ms",
        "P95 solve time",
        "95% of matching calls with candidates completed within this wall-clock time.",
        "ms",
        "latency",
    ),
    (
        "last_delivery_s",
        "Time to last delivery",
        "Simulated time from the start of the day through the last completed delivery.",
        "h",
        "latency",
        3600,
    ),
    (
        "total_courier_s",
        "Total courier time",
        "Modeled time spent on delivery routes and reserve trips back to base.",
        "h",
        "dispatch",
        3600,
    ),

)


def render_delivery_split(rows):
    marks = []
    for row in rows:
        completed = int(row["completed"])
        before = int(row["completed_by_midnight"])
        after = completed - before
        solver = escape(SOLVER_NAMES[row["solver"]])
        marks.append(
            f'<li><span>{solver}</span><span class="split-track" aria-hidden="true">'
            f'<span style="--before-width: {100 * before / completed:.4f}%"></span></span>'
            f'<strong>{before / completed:.1%}</strong>'
            f'<span class="split-counts">{before:,} before · {after:,} after</span></li>'
        )
    return f"""
      <figure class="benchmark-chart chart-coverage delivery-split">
        <figcaption>
          <h3>Delivery completion at midnight</h3>
          <p>Each bar represents the full workload. The split shows how much was delivered
            during the regular day and how much was completed during closeout.</p>
        </figcaption>
        <div class="split-key"><span>By midnight</span><span class="after">After midnight</span></div>
        <ul class="chart-rows">{''.join(marks)}</ul>
      </figure>"""


def render_tradeoff(pairs, mip):
    rows = pairs + mip
    cost_limit = ceil(max(int(row["total_courier_s"]) for row in rows) / 36_000_000) * 10_000
    midnight_origin = all(float(row["last_delivery_s"]) >= 86400 for row in rows)
    origin = 24 if midnight_origin else 0
    finish_limit = max(
        4, ceil(max(float(row["last_delivery_s"]) / 3600 - origin for row in rows) / 4) * 4
    )
    finish_heading = "Last delivery after midnight" if midnight_origin else "Elapsed time to last delivery"
    finish_note = "Midnight is the origin of the finish scale." if midnight_origin else ""
    marks = []
    for family, group in (("pairs", pairs), ("mip", mip)):
        for row in group:
            cost = int(row["total_courier_s"]) / 3600
            elapsed = float(row["last_delivery_s"]) / 3600
            finish_position = (elapsed - origin) / finish_limit
            solver = escape(SOLVER_NAMES[row["solver"]])
            finish = chart_label(elapsed - origin, "h")
            marks.append(
                f'<li class="tradeoff-{family}"><span class="tradeoff-solver">{solver}</span>'
                f'<span class="tradeoff-metric"><span class="tradeoff-track" aria-hidden="true">'
                f'<span style="--mark: {100 * cost / cost_limit:.3f}%"></span></span>'
                f'<strong>{chart_label(cost, "h")}</strong></span>'
                f'<span class="tradeoff-metric"><span class="tradeoff-track" aria-hidden="true">'
                f'<span style="--mark: {100 * finish_position:.3f}%"></span></span>'
                f'<strong>{finish}</strong></span></li>'
            )
    return f"""
      <figure class="benchmark-chart tradeoff">
        <figcaption>
          <h3>Labour versus finishing time</h3>
          <p>Each row shows the same solver on two shared scales. Dots farther left indicate
            less courier time or an earlier last delivery. {finish_note}</p>
        </figcaption>
        <div class="tradeoff-key"><span>Simple pairs</span><span>Grouped MIP</span></div>
        <div class="tradeoff-head">
          <span>Solver</span>
          <span><strong>Total courier time</strong><small>0–{cost_limit:,} h</small></span>
          <span><strong>{finish_heading}</strong><small>0–{finish_limit} h</small></span>
        </div>
        <ul class="tradeoff-rows">{''.join(marks)}</ul>
      </figure>"""


def read_suite(file_name, expected_count):
    with (REPORTS / file_name).open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if len(rows) != expected_count or len({row["solver"] for row in rows}) != expected_count:
        raise ValueError(f"Incomplete results in {file_name}")
    for row in rows:
        completed = int(row["completed"])
        by_midnight = int(row["completed_by_midnight"])
        if completed != int(row["orders"]) or not 0 <= by_midnight <= completed:
            raise ValueError(f"Incomplete deliveries for {row['solver']}")
        row["completed_after_midnight"] = completed - by_midnight
    return rows


def render_suite(rows, file_name, title, description):
    result_rows = []
    for row in rows:
        solver = escape(SOLVER_NAMES[row["solver"]])
        result_rows.append(
            f'<tr><th scope="row">{solver}</th><td>{int(row["completed"]):,}</td>'
            f'<td>{int(row["completed_after_midnight"]):,}</td><td>{int(row["pooled_routes"]):,}</td>'
            f'<td>{float(row["dispatch_s"]):.2f}</td><td>{float(row["solve_p95_ms"]):.2f}</td>'
            f'<td>{hours(float(row["last_delivery_s"]))}</td>'
            f'<td>{hours(int(row["total_courier_s"]))}</td>'
            f'<td>{hours(int(row["reserve_return_s"]))}</td>'
            f'<td>{hours(float(row["cell_mean_cost_s"]))}</td>'
            f'<td>{order_cost_label(row)}</td></tr>'
        )
    charts = "".join(render_chart(rows, *metric) for metric in CHARTS)
    shutil.copyfile(REPORTS / file_name, SITE / f"scale-{file_name}")
    return f"""
    <section id="{file_name.removesuffix('.csv')}">
      <h2>{title}</h2>
      <p>{description}</p>
      <div class="benchmark-charts">{render_delivery_split(rows)}{charts}
      </div>
      <p><a href="scale-{file_name}">Download CSV</a></p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="{title} results">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Delivered</th>
            <th scope="col">After midnight</th><th scope="col">Pooled routes</th>
            <th scope="col">Simulation (s)</th><th scope="col">P95 solve (ms)</th>
            <th scope="col">Last delivery (h)</th><th scope="col">Courier time (h)</th>
            <th scope="col">Reserve returns (h)</th><th scope="col">Mean per cell (h)</th>
            <th scope="col">Mean per order (min)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
    </section>
"""


def order_cost_label(row):
    return f'{float(row["order_mean_cost_s"]) / 60:,.3f}'


def render_comparison(pairs, mip):
    def lowest_cost(rows):
        best = min(int(row["total_courier_s"]) for row in rows)
        names = " and ".join(SOLVER_NAMES[row["solver"]] for row in rows if int(row["total_courier_s"]) == best)
        return names, best

    pair_winner, pair_time = lowest_cost(pairs)
    mip_winner, mip_time = lowest_cost(mip)
    rows = pairs + mip
    overall_winner, overall_time = lowest_cost(rows)
    fastest = min(rows, key=lambda row: float(row["last_delivery_s"]))
    cheapest = min(rows, key=lambda row: int(row["total_courier_s"]))
    finish_gap = float(cheapest["last_delivery_s"]) - float(fastest["last_delivery_s"])
    tradeoff = (
        f"<p>{SOLVER_NAMES[fastest['solver']]} finished {chart_label(finish_gap, 's')} earlier "
        f"than {SOLVER_NAMES[cheapest['solver']]}, using "
        f"{hours(int(fastest['total_courier_s']) - overall_time)} more courier hours.</p>"
        if finish_gap > 0
        else ""
    )
    savings = (
        f"<p>{mip_winner} used {1 - mip_time / pair_time:.2%} less courier time "
        f"than {pair_winner}, with the same number of completed deliveries.</p>"
        if mip_time < pair_time
        else ""
    )
    totals = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>'
        f'<td>{int(row["completed"]):,}</td>'
        f'<td>{hours(int(row["total_courier_s"]))}</td>'
        f'<td>{hours(float(row["cell_mean_cost_s"]))}</td>'
        f'<td>{order_cost_label(row)}</td>'
        f'<td>{hours(float(row["last_delivery_s"]))}</td></tr>'
        for row in rows
    )
    return f"""
    <section id="comparison" aria-labelledby="comparison-title">
      <h2 id="comparison-title">Final comparison</h2>
      <p>Every solver delivered the full workload. Total courier time measures the work spent
        on deliveries and reserve returns. Time to last delivery measures when the final customer
        received their order.</p>
{render_tradeoff(pairs, mip)}
      <div class="table-scroll" tabindex="0" role="region" aria-label="All solvers by cost and completion time">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Delivered</th>
            <th scope="col">Courier time (h)</th><th scope="col">Mean per cell (h)</th>
            <th scope="col">Mean per order (min)</th><th scope="col">Last delivery (h)</th></tr></thead>
          <tbody>{totals}</tbody>
        </table>
      </div>
    </section>
    <section id="conclusion" class="study-conclusion" aria-labelledby="conclusion-title">
      <h2 id="conclusion-title">Conclusion</h2>
      <p><strong>Simple pairs.</strong> {pair_winner} used the least courier time at {hours(pair_time)} h.</p>
      <p><strong>Grouped MIP.</strong> {mip_winner} used the least courier time at {hours(mip_time)} h.</p>
      <p><strong>Across both families.</strong> {overall_winner} used the least courier time
        at {hours(overall_time)} h. {SOLVER_NAMES[fastest["solver"]]} completed the last delivery
        earliest at {hours(float(fastest["last_delivery_s"]))} h after the start of the day.</p>
      {savings}{tradeoff}
      <p>These are results for one synthetic day and one seed. The two families search different
        route sets because MIP can group deliveries. The comparison measures each solver together
        with its dispatch strategy. The size of the gain may change with demand, shift coverage,
        or the reserve policy.</p>
    </section>
"""


def main():
    benchmark_index = (SITE / "index.html").read_text(encoding="utf-8")
    header = next(line for line in benchmark_index.splitlines() if 'data-site-page="benchmarks"' in line)
    pair_rows = read_suite("pairs.csv", 3)
    mip_rows = read_suite("mip.csv", 3)
    rows = pair_rows + mip_rows
    for field in ("orders", "couriers", "reserve_couriers", "workers", "cells", "round_ms", "seed", "workload_sha256"):
        if len({row[field] for row in rows}) != 1:
            raise ValueError(f"Trial inputs differ in {field}")
    workload = rows[0]
    comparison = render_comparison(pair_rows, mip_rows)
    pairs = render_suite(
        pair_rows, "pairs.csv", "Simple pair assignments",
        "One courier serves one order per route. Hopcroft–Karp optimizes coverage. "
        "Hungarian and min-cost max-flow break coverage ties using route duration adjusted by order priority.",
    )
    mip = render_suite(
        mip_rows, "mip.csv", "Grouped MIP assignments",
        "SCIP, CP-SAT, and HiGHS receive routes with up to three orders per courier. "
        "All three maximize order coverage, then minimize route cost adjusted by order priority.",
    )
    html = f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Matching at scale · Matching Optimization Engine</title>
  <link rel="stylesheet" href="../style.css">
  <link rel="stylesheet" href="../site-nav.css">
</head>
<body>
{header}
  <main class="container benchmark-results">
    <h1 class="page-title">Matching at scale</h1>
    <p class="study-question">How does allowing couriers to group deliveries change the labour needed
      and the time of the last delivery when every solver must complete the same workload?</p>
    <p>Six solvers dispatch the same simulated day with {int(workload["orders"]):,} orders,
      {int(workload["couriers"]):,} courier shifts, and {int(workload["cells"]):,} contiguous H3 cells.
      Orders appear throughout the day, with lunch and dinner peaks. Couriers can start a new route
      after their previous one finishes while their shift is still active. At midnight,
      {int(workload["reserve_couriers"]):,} reserve couriers become available to clear unfinished demand.
      Every run ends after the final delivery.</p>
    <nav class="study-links" aria-label="Study sections">
      <a href="#methodology">Methodology</a><a href="#pairs">Simple pairs</a><a href="#mip">Grouped MIP</a>
      <a href="#comparison">Final comparison</a><a href="#conclusion">Conclusion</a>
    </nav>
    <section aria-labelledby="methodology">
      <h2 id="methodology">Methodology</h2>
      <p>Every trial uses seed {workload["seed"]}, the same courier shifts, the same order locations and arrival
        times, and a fixed {int(workload["round_ms"]) / 1000:g}-second simulated clock step. Eight workers
        rotate through their geographic zones, propose routes in parallel, and claim them in worker order.
        The report checks a fingerprint of all scheduled inputs across the six trials.</p>
      <p>Order preparation takes 5–30 simulated minutes. The same route planner, nearby-cell searches, and
        wait and detour rules apply to both families. Each solver call has a 100 ms budget. At midnight, six
        reserve couriers per cell begin serving the backlog under the same solver and routing rules.
        Regular couriers finish routes already in progress. Reserve couriers return to their base cell after each
        route. The time of an order’s drop-off determines whether it was delivered before or after midnight.</p>
      <p>Chart labels use ~ for rounded durations. The tables and CSV retain finer precision.</p>
      <p>Total courier time sums modeled route durations and reserve returns to base, including the final return.
        Route durations include travel, pickup waits, and handoffs. A pooled route contributes its duration once.
        Mean courier time per cell divides by all service cells. Mean courier time per order divides by completed
        deliveries. Simulation time and solve P95 use actual computer time. Each solver has one measured trial.</p>
      <p>The synthetic workload has {int(workload["orders"]) / int(workload["couriers"]):g} orders per scheduled shift.
        The default load keeps the Barcelona example’s ratio and scales both counts by ten.
        Glovo publishes monthly courier counts across its markets and
        describes tracking active couriers and orders for dispatch. Those figures do not give a daily
        order-to-courier ratio for this region. <a href="https://about.glovoapp.com/">Glovo fleet figures</a> ·
        <a href="https://about.glovoapp.com/algorithms/">Glovo dispatch model</a></p>
    </section>
{pairs}{mip}{comparison}
  </main>
</body>
</html>
"""
    (SITE / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
