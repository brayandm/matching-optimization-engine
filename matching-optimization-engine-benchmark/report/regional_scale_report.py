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
      <figure class="benchmark-chart chart-{chart_type}">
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
        "pending",
        "Orders left unassigned",
        "Orders still unassigned at midnight, out of the same starting population.",
        "",
        "coverage",
    ),
    (
        "route_cost_s",
        "Total route cost",
        "Sum of modeled courier time for all accepted routes, including travel, pickup wait, and handoffs.",
        "h",
        "dispatch",
        3600,
    ),
    (
        "cell_mean_cost_s",
        "Mean route cost per cell",
        "Total route cost divided by all service cells, including cells with zero accepted routes.",
        "h",
        "latency",
        3600,
    ),
    (
        "order_mean_cost_s",
        "Mean route cost per assigned order",
        "Courier time divided by assigned orders. Use this with coverage to compare efficiency.",
        "min",
        "coverage",
        60,
    ),
)


def read_suite(file_name, expected_count):
    with (REPORTS / file_name).open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if len(rows) != expected_count or len({row["solver"] for row in rows}) != expected_count:
        raise ValueError(f"Incomplete results in {file_name}")
    return rows


def render_suite(rows, file_name, title, description):
    result_rows = []
    for row in rows:
        solver = escape(SOLVER_NAMES[row["solver"]])
        assigned = int(row["assigned"])
        pending = int(row["pending"])
        if assigned + pending != int(row["orders"]):
            raise ValueError(f"Unaccounted orders for {solver}")
        result_rows.append(
            f'<tr><th scope="row">{solver}</th><td>{assigned:,}</td>'
            f'<td>{pending:,}</td><td>{int(row["pooled_routes"]):,}</td>'
            f'<td>{int(row["unsolved_batches"]):,}</td><td>{float(row["dispatch_s"]):.2f}</td>'
            f'<td>{float(row["solve_p95_ms"]):.2f}</td>'
            f'<td>{hours(int(row["route_cost_s"]))}</td>'
            f'<td>{hours(float(row["cell_mean_cost_s"]))}</td>'
            f'<td>{order_cost_label(row)}</td></tr>'
        )
    charts = "".join(render_chart(rows, *metric) for metric in CHARTS)
    shutil.copyfile(REPORTS / file_name, SITE / f"scale-{file_name}")
    return f"""
    <section id="{file_name.removesuffix('.csv')}">
      <h2>{title}</h2>
      <p>{description}</p>
      <div class="benchmark-charts">{charts}
      </div>
      <p><a href="scale-{file_name}">Download CSV</a></p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="{title} results">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Assigned</th>
            <th scope="col">Unassigned</th><th scope="col">Pooled routes</th>
            <th scope="col">Unsolved batches</th><th scope="col">Simulation (s)</th>
            <th scope="col">P95 solve (ms)</th><th scope="col">Total cost (h)</th>
            <th scope="col">Mean cost/cell (h)</th><th scope="col">Mean cost/order (min)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
    </section>
"""


def order_cost_label(row):
    return f'{float(row["order_mean_cost_s"]) / 60:,.3f}' if row["order_mean_cost_s"] else "—"


def render_comparison(pairs, mip):
    def finding(rows, label):
        covered = max(int(row["assigned"]) for row in rows)
        eligible = [row for row in rows if row["order_mean_cost_s"]]
        if not eligible:
            return f"<p><strong>{label}.</strong> No orders were assigned.</p>"
        best = min(float(row["order_mean_cost_s"]) for row in eligible)
        efficient = [row for row in eligible if float(row["order_mean_cost_s"]) == best]
        winners = " and ".join(SOLVER_NAMES[row["solver"]] for row in efficient)
        coverage_winners = " and ".join(
            SOLVER_NAMES[row["solver"]] for row in rows if int(row["assigned"]) == covered
        )
        if winners == coverage_winners:
            return (
                f"<p><strong>{label}.</strong> {winners} reached the highest coverage "
                f"({covered:,} assigned) and used the least courier time per assigned order "
                f"({order_cost_label(efficient[0])} min).</p>"
            )
        return (
            f"<p><strong>{label}.</strong> {winners} had the lowest cost per assigned order "
            f"({order_cost_label(efficient[0])} min). "
            f"{coverage_winners} reached the highest coverage ({covered:,} assigned).</p>"
        )

    rows = pairs + mip
    leaders = [row for row in rows if row["order_mean_cost_s"]]
    result = ""
    if leaders:
        best = min(float(row["order_mean_cost_s"]) for row in leaders)
        winners = [row for row in leaders if float(row["order_mean_cost_s"]) == best]
        names = " and ".join(SOLVER_NAMES[row["solver"]] for row in winners)
        lowest_total = min(int(row["route_cost_s"]) for row in leaders)
        total_names = " and ".join(
            SOLVER_NAMES[row["solver"]] for row in leaders if int(row["route_cost_s"]) == lowest_total
        )
        result = (
            f"<p><strong>Across all six solvers.</strong> {names} used the least modeled courier time "
            f"per assigned order ({order_cost_label(winners[0])} min). "
            f"{total_names} recorded the lowest total route cost at {hours(lowest_total)} h. "
            "The routes available to MIP can include multiple orders, so this result compares the "
            "dispatch strategies as a whole.</p>"
        )
        pair_costs = [float(row["order_mean_cost_s"]) for row in pairs if row["order_mean_cost_s"]]
        if pair_costs and best < min(pair_costs):
            savings = 1 - best / min(pair_costs)
            result += (
                f"<p>The lowest cost across both suites was {savings:.1%} below the lowest "
                "pair-only cost per assigned order.</p>"
            )
    totals = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>'
        f'<td>{int(row["assigned"]) / int(row["orders"]):.2%}</td>'
        f'<td>{hours(int(row["route_cost_s"]))}</td>'
        f'<td>{hours(float(row["cell_mean_cost_s"]))}</td>'
        f'<td>{order_cost_label(row)}</td></tr>'
        for row in rows
    )
    return f"""
    <section id="comparison" aria-labelledby="comparison-title">
      <h2 id="comparison-title">Cost and coverage comparison</h2>
      <p>Total and per-cell costs show how many courier hours the simulated day consumed.
        A solver can spend fewer hours by leaving more orders unassigned, so compare those costs
        alongside coverage and minutes per assigned order.</p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="All solvers by cost and coverage">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Assigned (%)</th>
            <th scope="col">Total cost (h)</th><th scope="col">Mean cost/cell (h)</th>
            <th scope="col">Mean cost/order (min)</th></tr></thead>
          <tbody>{totals}</tbody>
        </table>
      </div>
      {finding(pairs, "Simple pairs")}
      {finding(mip, "Grouped MIP")}
      {result}
    </section>
"""



def main():
    benchmark_index = (SITE / "index.html").read_text(encoding="utf-8")
    header = next(line for line in benchmark_index.splitlines() if 'data-site-page="benchmarks"' in line)
    pair_rows = read_suite("pairs.csv", 3)
    mip_rows = read_suite("mip.csv", 3)
    rows = pair_rows + mip_rows
    for field in ("orders", "couriers", "workers", "cells", "round_ms", "seed", "workload_sha256"):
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
    <p>Six solvers dispatch the same simulated day with {int(workload["orders"]):,} orders,
      {int(workload["couriers"]):,} courier shifts, and {int(workload["cells"]):,} contiguous H3 cells.
      Orders appear throughout the day, with lunch and dinner peaks. Couriers can start a new route
      after their previous one finishes while their shift is still active.</p>
    <p><a href="#pairs">Simple pairs</a> · <a href="#mip">Grouped MIP</a> ·
      <a href="#comparison">Cost and coverage</a> · <a href="replay/model.html">Delivery model</a></p>
{pairs}{mip}
    <section aria-labelledby="methodology">
      <h2 id="methodology">Methodology</h2>
      <p>Every trial uses seed {workload["seed"]}, the same courier shifts, the same order locations and arrival
        times, and a fixed {int(workload["round_ms"]) / 1000:g}-second simulated clock step. Eight workers
        rotate through their geographic zones, propose routes in parallel, and claim them in worker order.
        The report checks a fingerprint of all scheduled inputs across the six trials.</p>
      <p>Order preparation takes 5–30 simulated minutes. The same route planner, nearby-cell searches, and
        wait and detour rules apply to both families. Each solver call has a 100 ms budget. Orders assigned
        before midnight count toward coverage and route cost, including routes that finish after midnight.
        Each solver has one measured trial.</p>
      <p>Chart labels use ~ for rounded durations. The tables and CSV retain finer precision.</p>
      <p>Route cost is modeled courier time from assignment to the final drop-off, including travel,
        pickup waits and handoffs. The reported costs use route durations before applying order priorities.
        An entire route contributes once to the total, even if it serves several orders.
        Mean cost per cell divides by all service cells. Mean cost per order divides by assigned orders.
        Simulation time and solve P95 measure actual computer time.</p>
      <p>The synthetic workload has {int(workload["orders"]) / int(workload["couriers"]):g} orders per scheduled shift.
        The default load keeps the Barcelona example’s ratio and scales both counts by ten.
        Glovo publishes monthly courier counts across its markets and
        describes tracking active couriers and orders for dispatch. Those figures do not give a daily
        order-to-courier ratio for this region. <a href="https://about.glovoapp.com/">Glovo fleet figures</a> ·
        <a href="https://about.glovoapp.com/algorithms/">Glovo dispatch model</a></p>
    </section>
{comparison}
  </main>
</body>
</html>
"""
    (SITE / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
