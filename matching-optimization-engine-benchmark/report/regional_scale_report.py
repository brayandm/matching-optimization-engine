"""Publish the separate regional pair and MIP scale results."""

import csv
import shutil
from hashlib import sha256
from html import escape
from math import ceil, floor, log10
from pathlib import Path
from statistics import median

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
    (
        "delivery_p95_s",
        "P95 customer delivery time",
        "95% of customers received their order within this time after placing it.",
        "s",
        "coverage",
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
    if len(rows) != expected_count or len({(row["solver"], row["max_orders_per_route"]) for row in rows}) != expected_count:
        raise ValueError(f"Incomplete results in {file_name}")
    for row in rows:
        completed = int(row["completed"])
        by_midnight = int(row["completed_by_midnight"])
        if completed != int(row["orders"]) or not 0 <= by_midnight <= completed:
            raise ValueError(f"Incomplete deliveries for {row['solver']}")
        if int(row["total_courier_s"]) != int(row["delivery_route_s"]) + int(row["reserve_return_s"]):
            raise ValueError(f"Unaccounted courier time for {row['solver']}")
        if not 0 <= float(row["delivery_p50_s"]) <= float(row["delivery_p95_s"]):
            raise ValueError(f"Invalid delivery percentiles for {row['solver']}")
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
            f'<td>{hours(int(row["delivery_route_s"]))}</td>'
            f'<td>{hours(int(row["reserve_return_s"]))}</td>'
            f'<td>{hours(float(row["cell_mean_cost_s"]))}</td>'
            f'<td>{order_cost_label(row)}</td>'
            f'<td>{chart_label(float(row["delivery_p50_s"]), "s")}</td>'
            f'<td>{chart_label(float(row["delivery_p95_s"]), "s")}</td></tr>'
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
            <th scope="col">Delivery routes (h)</th><th scope="col">Reserve returns (h)</th>
            <th scope="col">Mean per cell (h)</th><th scope="col">Mean per order (min)</th>
            <th scope="col">Delivery P50</th><th scope="col">Delivery P95</th></tr></thead>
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
        f'<td>{hours(float(row["last_delivery_s"]))}</td>'
        f'<td>{chart_label(float(row["delivery_p50_s"]), "s")}</td>'
        f'<td>{chart_label(float(row["delivery_p95_s"]), "s")}</td></tr>'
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
            <th scope="col">Mean per order (min)</th><th scope="col">Last delivery (h)</th>
            <th scope="col">Delivery P50</th><th scope="col">Delivery P95</th></tr></thead>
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
      <p>The full-scale rankings describe one run per solver. The controlled study isolates grouping using CP-SAT and quantifies variation on a smaller region with the same seed. The two families search different
        route sets because MIP can group deliveries. The comparison measures each solver together
        with its dispatch strategy. The size of the gain may change with demand, shift coverage,
        or the reserve policy.</p>
    </section>
"""


def assert_same_input(rows):
    for field in ("orders", "couriers", "reserve_couriers", "workers", "cells", "round_ms", "seed", "workload_sha256"):
        if len({row[field] for row in rows}) != 1:
            raise ValueError(f"Trial inputs differ in {field}")


def render_grouping_cost(rows):
    examples = []
    for limit in ("1", "3"):
        runs = [row for row in rows if row["solver"] == "CP_SAT" and row["max_orders_per_route"] == limit]
        examples.append(sorted(runs, key=lambda row: int(row["total_courier_s"]))[1])
    scale = max(int(row["total_courier_s"]) for row in examples)
    bars = []
    for limit, row in zip(("1 order", "Up to 3 orders"), examples):
        routes = int(row["delivery_route_s"])
        returns = int(row["reserve_return_s"])
        cost = routes + returns
        bars.append(
            f'<li><span>{limit}</span><span class="split-track" aria-hidden="true" '
            f'style="width: {100 * cost / scale:.4f}%">'
            f'<span style="--before-width: {100 * routes / cost:.4f}%"></span></span>'
            f'<strong>{chart_label(cost / 3600, "h")}</strong>'
            f'<span class="split-counts">{hours(routes)} h on routes · {hours(returns)} h returning</span></li>'
        )
    return f"""
      <figure class="benchmark-chart tradeoff delivery-split">
        <figcaption>
          <h3>Where the courier hours went</h3>
          <p>Each bar shows the CP-SAT run with the median total cost for that route setting.
            Bar lengths share a common scale.</p>
        </figcaption>
        <div class="split-key"><span>Delivery routes</span><span class="after">Reserve returns</span></div>
        <ul class="chart-rows">{''.join(bars)}</ul>
      </figure>"""


def render_controlled_study():
    names = [f"study-{replicate}.csv" for replicate in range(1, 4)]
    replicates = [read_suite(name, 7) for name in names]
    rows = [row for group in replicates for row in group]
    assert_same_input(rows)
    configurations = [
        ("HOPCROFT_KARP", "1"), ("HUNGARIAN", "1"), ("MIN_COST_MAX_FLOW", "1"),
        ("CP_SAT", "1"), ("SCIP", "3"), ("CP_SAT", "3"), ("HIGHS", "3"),
    ]
    table = []
    for solver, max_orders in configurations:
        runs = [row for row in rows if row["solver"] == solver and row["max_orders_per_route"] == max_orders]
        if len({row["replicate"] for row in runs}) != len(replicates) or len(runs) != len(replicates):
            raise ValueError(f"Incomplete repeats for {solver}, max orders {max_orders}")
        cost = [int(row["total_courier_s"]) for row in runs]
        compute = [float(row["dispatch_s"]) for row in runs]
        delivery_tail = [float(row["delivery_p95_s"]) for row in runs]
        table.append(
            f'<tr><th scope="row">{SOLVER_NAMES[solver]}</th><td>{max_orders}</td>'
            f'<td>{hours(median(cost))} [{hours(min(cost))}–{hours(max(cost))}]</td>'
            f'<td>{hours(median(int(row["delivery_route_s"]) for row in runs))}</td>'
            f'<td>{hours(median(int(row["reserve_return_s"]) for row in runs))}</td>'
            f'<td>{chart_label(median(float(row["delivery_p50_s"]) for row in runs), "s")}</td>'
            f'<td>{chart_label(median(delivery_tail), "s")} '
            f'[{chart_label(min(delivery_tail), "s")}–{chart_label(max(delivery_tail), "s")}]</td>'
            f'<td>{median(compute):.2f} [{min(compute):.2f}–{max(compute):.2f}]</td></tr>'
        )
    reductions = []
    for group in replicates:
        cp = {row["max_orders_per_route"]: row for row in group if row["solver"] == "CP_SAT"}
        reductions.append(1 - int(cp["3"]["total_courier_s"]) / int(cp["1"]["total_courier_s"]))
    lower, upper = min(reductions), max(reductions)
    median_reduction = median(reductions)
    direction = "less" if median_reduction >= 0 else "more"
    downloads = " · ".join(f'<a href="{name}">Trial {index}</a>' for index, name in enumerate(names, 1))
    for name in names:
        shutil.copyfile(REPORTS / name, SITE / name)
    workload = rows[0]
    return f"""
    <section id="controlled" aria-labelledby="controlled-title">
      <h2 id="controlled-title">Controlled comparison and repeatability</h2>
      <p>To isolate route grouping, CP-SAT ran with a maximum of one order and again with up to three.
        Both variants used the same route planner, solver objective, and fingerprinted scenario.
        This smaller scenario has {int(workload["orders"]):,} orders, {int(workload["couriers"]):,} regular
        shifts, and {workload["cells"]} cells. Every run completed every order.</p>
      <p>Each configuration ran three times in fresh JVMs with the starting order rotated across runs.
        The seed and input stayed fixed. Brackets show the observed minimum and maximum across runs.
        The ranges quantify run-to-run variation for this scenario.</p>
      <p><strong>CP-SAT with grouping used {abs(median_reduction):.1%} {direction} total courier time</strong>
        at the median of the three paired comparisons (signed reduction range {lower:.1%}–{upper:.1%}).</p>
{render_grouping_cost(rows)}
      <div class="table-scroll" tabindex="0" role="region" aria-label="Controlled study and repeated measurements">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Max orders per route</th>
            <th scope="col">Courier time (h)</th><th scope="col">Delivery routes (h)</th>
            <th scope="col">Reserve returns (h)</th><th scope="col">Delivery P50</th>
            <th scope="col">Delivery P95</th><th scope="col">Simulation (s)</th></tr></thead>
          <tbody>{''.join(table)}</tbody>
        </table>
      </div>
      <p>{downloads}</p>
    </section>
"""


def render_candidate_study():
    filename = "candidate-coverage.csv"
    with (REPORTS / filename).open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    totals = []
    for shape, label in (("spread", "Dispersed pickups"), ("shared", "One shared pickup")):
        selected = [row for row in rows if row["geometry"] == shape]
        batches = sum(int(row["batches"]) for row in selected)
        cap = sum(int(row["covered_with_cap"]) for row in selected)
        full = sum(int(row["covered_without_cap"]) for row in selected)
        affected = sum(int(row["batches_losing_coverage"]) for row in selected)
        totals.append(
            f'<tr><th scope="row">{label}</th><td>{cap:,} / {full:,}</td>'
            f'<td>{affected:,} / {batches:,}</td></tr>'
        )
    shutil.copyfile(REPORTS / filename, SITE / filename)
    return f"""
    <section id="candidate-study" aria-labelledby="candidate-title">
      <h2 id="candidate-title">Candidate limit sensitivity</h2>
      <p>In 1,200 synthetic batches of two to twelve ready orders, the same exact pair solver optimized
        coverage with up to six viable couriers per order and with all twelve available couriers.
        Pickups were either dispersed or concentrated at one location. Every comparison used the same
        orders, courier positions, and route rules. This measures the effect of pruning on one batch.</p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="Effect of the six-courier limit">
        <table>
          <thead><tr><th scope="col">Pickup pattern</th><th scope="col">Orders matched (six / all)</th>
            <th scope="col">Batches losing coverage</th></tr></thead>
          <tbody>{''.join(totals)}</tbody>
        </table>
      </div>
      <p><a href="{filename}">Download results by batch size</a></p>
    </section>
"""


def main():
    benchmark_index = (SITE / "index.html").read_text(encoding="utf-8")
    header = next(line for line in benchmark_index.splitlines() if 'data-site-page="benchmarks"' in line)
    pair_rows = read_suite("pairs.csv", 3)
    mip_rows = read_suite("mip.csv", 3)
    rows = pair_rows + mip_rows
    assert_same_input(rows)
    workload = rows[0]
    controlled = render_controlled_study()
    candidate_study = render_candidate_study()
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
    digest = sha256()
    for name in ("scale-pairs.csv", "scale-mip.csv", "study-1.csv", "study-2.csv",
                 "study-3.csv", "candidate-coverage.csv"):
        digest.update((SITE / name).read_bytes())
    html = f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="benchmark-data-sha256" content="{digest.hexdigest()}">
  <title>Matching at scale · Matching Optimization Engine</title>
  <link rel="stylesheet" href="../style.css">
  <link rel="stylesheet" href="../site-nav.css">
</head>
<body>
{header}
  <main class="container benchmark-results">
    <h1 class="page-title">Matching at scale</h1>
    <p class="study-question">When each simulation delivers all the same orders, how does grouping deliveries
      affect total courier time and when the last order is delivered?</p>
    <p>Six solvers dispatch the same simulated day with {int(workload["orders"]):,} orders,
      {int(workload["couriers"]):,} courier shifts, and {int(workload["cells"]):,} contiguous H3 cells.
      Orders appear throughout the day, with lunch and dinner peaks. Couriers can start a new route
      after their previous one finishes while their shift is still active. At midnight,
      {int(workload["reserve_couriers"]):,} reserve couriers become available to clear unfinished demand.
      Every run ends after the final delivery.</p>
    <nav class="study-links" aria-label="Study sections">
      <a href="#methodology">Methodology</a><a href="#pairs">Simple pairs</a><a href="#mip">Grouped MIP</a>
      <a href="#controlled">Controlled study</a><a href="#candidate-study">Candidate sensitivity</a>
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
        deliveries. Delivery P50 and P95 measure the time between order arrival and completion of its
        drop-off handoff. Simulation time covers candidate generation, solves, claims and simulated events.
        Solve P95 measures the individual matching calls. Both use actual computer time.</p>
      <p>The CSVs are measured snapshots. This report has one full-scale run per solver and three smaller
        repeats per controlled configuration. Rerun the benchmark to measure changes to the engine or the host.</p>
      <p>The synthetic workload has {int(workload["orders"]) / int(workload["couriers"]):g} orders per scheduled shift.
        The default load keeps the Barcelona example’s ratio and scales both counts by ten.
        Glovo publishes monthly courier counts across its markets and
        describes tracking active couriers and orders for dispatch. Those figures do not give a daily
        order-to-courier ratio for this region. <a href="https://about.glovoapp.com/">Glovo fleet figures</a> ·
        <a href="https://about.glovoapp.com/algorithms/">Glovo dispatch model</a></p>
    </section>
{pairs}{mip}{controlled}{candidate_study}{comparison}
  </main>
</body>
</html>
"""
    (SITE / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
