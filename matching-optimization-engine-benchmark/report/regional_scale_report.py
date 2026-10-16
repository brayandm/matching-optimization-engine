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
        "ready_delivery_p95_s",
        "P95 from order readiness",
        "95% of orders were delivered within this time after they were ready for pickup.",
        "s",
        "coverage",
    ),

)


PERCENTILES = ("p50", "p95", "p99")
DELIVERY_CLOCKS = ("delivery", "ready_delivery")


def customer_times(rows, show_p95_range=False):
    cells = []
    for clock in DELIVERY_CLOCKS:
        for percentile in PERCENTILES:
            values = [float(row[f"{clock}_{percentile}_s"]) for row in rows]
            label = chart_label(median(values), "s")
            if show_p95_range and percentile == "p95":
                label += f' [{chart_label(min(values), "s")}–{chart_label(max(values), "s")}]'
            cells.append(f"<td>{label}</td>")
    return "".join(cells)


def customer_headers():
    return "".join(
        f'<th scope="col">{percentile.upper()}</th>' for _ in DELIVERY_CLOCKS for percentile in PERCENTILES
    )


def customer_groups():
    return ('<th scope="colgroup" colspan="3">Order placed → delivered</th>'
            '<th scope="colgroup" colspan="3">Order ready → delivered</th>')


def render_customer_latency(rows):
    data = "".join(
        f'<tr><th scope="row">{SOLVER_NAMES[row["solver"]]}</th>{customer_times([row])}</tr>'
        for row in rows
    )
    return f"""
      <h3 id="customer-latency">Customer delivery times</h3>
      <p>Each row covers all delivered orders. The first clock includes preparation. The second starts
        when the order is ready and includes any remaining wait for a courier, pickup, and delivery.</p>
      <div class="table-scroll" tabindex="0" role="region" aria-labelledby="customer-latency">
        <table class="customer-latency">
          <colgroup span="1"></colgroup><colgroup span="3"></colgroup><colgroup span="3"></colgroup>
          <thead><tr><th scope="col" rowspan="2">Solver</th>{customer_groups()}</tr>
            <tr>{customer_headers()}</tr></thead>
          <tbody>{data}</tbody>
        </table>
      </div>"""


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
        placed, ready = ([float(row[f"{clock}_{percentile}_s"]) for percentile in PERCENTILES]
                         for clock in DELIVERY_CLOCKS)
        if any(values != sorted(values) or values[0] < 0 for values in (placed, ready)):
            raise ValueError(f"Invalid delivery percentiles for {row['solver']}")
        if any(ready_value > placed_value for ready_value, placed_value in zip(ready, placed)):
            raise ValueError(f"Ready-to-delivered percentiles exceed arrival-to-delivered for {row['solver']}")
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
            <th scope="col">Delivery routes (h)</th><th scope="col">Reserve returns (h)</th>
            <th scope="col">Mean per cell (h)</th><th scope="col">Mean per order (min)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
    </section>
"""


def order_cost_label(row):
    return f'{float(row["order_mean_cost_s"]) / 60:,.3f}'


def render_comparison(pairs, mip):
    def ranking_key(row):
        return tuple(float(row[f"ready_delivery_{percentile}_s"]) for percentile in ("p95", "p99", "p50"))

    pair = min(pairs, key=ranking_key)
    grouped = min(mip, key=ranking_key)
    rows = pairs + mip
    family_runs = (("Simple pairs", pair), ("Grouped MIP", grouped))
    winner = min(family_runs, key=lambda entry: ranking_key(entry[1]))
    other = grouped if winner[1] is pair else pair
    winner_row = winner[1]
    win_p95 = float(winner_row["ready_delivery_p95_s"])
    other_p95 = float(other["ready_delivery_p95_s"])
    gap = other_p95 - win_p95
    pair_cost = int(pair["total_courier_s"])
    grouped_cost = int(grouped["total_courier_s"])
    cost_family = "Grouped MIP" if grouped_cost < pair_cost else "Simple pairs"
    cost_result = (
        f"{cost_family} used {1 - min(pair_cost, grouped_cost) / max(pair_cost, grouped_cost):.1%} "
        "less courier time for the same number of deliveries."
        if pair_cost != grouped_cost
        else "The two best service runs used the same courier time."
    )
    mip_p95s = [float(row["ready_delivery_p95_s"]) for row in mip]
    cpu_pair = min(float(row["dispatch_s"]) for row in pairs)
    cpu_mip = min(float(row["dispatch_s"]) for row in mip)
    cpu_result = (
        "The families tied on elapsed simulation time."
        if cpu_pair == cpu_mip
        else f'{"Simple pairs" if cpu_pair < cpu_mip else "Grouped MIP"} ran the simulation in less time.'
    )
    service_result = (
        f"{winner[0]} had the shortest P95 after readiness at {chart_label(win_p95, 's')}. "
        f"The strongest result from the other family was {chart_label(other_p95, 's')}, "
        f"a gap of {chart_label(gap, 's')} ({gap / other_p95:.1%} shorter)."
        if gap else (
            "The two families tied on P95 after readiness. "
            + (f"{winner[0]} led on the next percentile used for ranking."
               if ranking_key(pair) != ranking_key(grouped) else "They also tied on P99 and P50.")
        )
    )
    family_summary = "".join(
        f'<tr><th scope="row">{family}</th>{customer_times([row])}'
        f'<td>{hours(int(row["total_courier_s"]))}</td>'
        f'<td>{chart_label(float(row["last_delivery_s"]), "s")}</td></tr>'
        for family, row in family_runs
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
{render_customer_latency(rows)}
    </section>
    <section id="conclusion" class="study-conclusion" aria-labelledby="conclusion-title">
      <h2 id="conclusion-title">Conclusion</h2>
      <p><strong>Winner on customer delivery time.</strong> {service_result}</p>
      <p>We compare each family’s fastest run by ready-to-delivered P95, with P99 and P50 as tie-breakers.
        Each row below reports all results for that run, including the total courier time and the last delivery.</p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="Best customer delivery result per solver family">
        <table class="customer-latency">
          <colgroup span="1"></colgroup><colgroup span="3"></colgroup><colgroup span="3"></colgroup>
          <colgroup span="2"></colgroup>
          <thead><tr><th scope="col" rowspan="2">Family</th>{customer_groups()}
            <th scope="col" rowspan="2">Courier time (h)</th><th scope="col" rowspan="2">Last delivery elapsed</th>
            </tr><tr>{customer_headers()}</tr></thead>
          <tbody>{family_summary}</tbody>
        </table>
      </div>
      <p><strong>Courier effort for those two runs.</strong> {cost_result}</p>
      <p>By midnight, the selected grouped run had delivered
        {int(grouped["completed_by_midnight"]) / int(grouped["completed"]):.1%} of orders
        and the selected pairs run had delivered {int(pair["completed_by_midnight"]) / int(pair["completed"]):.1%}.
        The rest of the orders are included in the latency percentiles and courier totals.</p>
      <p><strong>Variation within grouped MIP.</strong> Ready-to-delivered P95 ranged from
        {chart_label(min(mip_p95s), "s")} to
        {chart_label(max(mip_p95s), "s")}, a spread of {chart_label(max(mip_p95s) - min(mip_p95s), "s")}.
        The full-scale experiment has one run per solver. The service result applies to these
        strategies in this scenario.</p>
      <p><strong>Fastest to compute.</strong> {cpu_result}
        The best times were {chart_label(cpu_pair, "s")} for pairs and {chart_label(cpu_mip, "s")}
        for grouped MIP. These are elapsed computer times for processing the same day.</p>
      <p>The controlled study below the solver results tests grouping with the same solver over three
        repeats on a smaller region. Demand, shift coverage, and the reserve policy can change the gains.</p>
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
        table.append(
            f'<tr><th scope="row">{SOLVER_NAMES[solver]}</th><td>{max_orders}</td>'
            f'<td>{hours(median(cost))} [{hours(min(cost))}–{hours(max(cost))}]</td>'
            f'<td>{hours(median(int(row["delivery_route_s"]) for row in runs))}</td>'
            f'<td>{hours(median(int(row["reserve_return_s"]) for row in runs))}</td>'
            f'{customer_times(runs, show_p95_range=True)}'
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
        Each delivery percentile is the median of that percentile across the three runs.</p>
      <p><strong>CP-SAT with grouping used {abs(median_reduction):.1%} {direction} total courier time</strong>
        at the median of the three paired comparisons (signed reduction range {lower:.1%}–{upper:.1%}).</p>
{render_grouping_cost(rows)}
      <div class="table-scroll" tabindex="0" role="region" aria-label="Controlled study and repeated measurements">
        <table>
          <colgroup span="5"></colgroup><colgroup span="3"></colgroup><colgroup span="3"></colgroup>
          <colgroup span="1"></colgroup>
          <thead><tr><th scope="col" rowspan="2">Solver</th><th scope="col" rowspan="2">Max orders per route</th>
            <th scope="col" rowspan="2">Courier time (h)</th><th scope="col" rowspan="2">Delivery routes (h)</th>
            <th scope="col" rowspan="2">Reserve returns (h)</th>{customer_groups()}
            <th scope="col" rowspan="2">Simulation (s)</th></tr><tr>{customer_headers()}</tr></thead>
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


SERVICE_SOLVERS = ("MIN_COST_MAX_FLOW", "CP_SAT")
SERVICE_FLEETS = (5000, 6500, 8000)
SERVICE_POLICIES = ("baseline", "eta")
SERVICE_CSV = "service-study.csv"


def render_service_study():
    rows = []
    for solver in SERVICE_SOLVERS:
        for fleet in SERVICE_FLEETS:
            for policy in SERVICE_POLICIES:
                csv_path = REPORTS / f"service-{fleet}-{solver}-{policy}.csv"
                with csv_path.open(encoding="utf-8", newline="") as stream:
                    row, = csv.DictReader(stream)
                if (int(row["couriers"]), row["solver"], row["policy"]) != (fleet, solver, policy):
                    raise ValueError(f"{csv_path}: unexpected experiment configuration")
                rows.append(row)
    if len({row["orders_sha256"] for row in rows}) != 1:
        raise ValueError("Service experiment order inputs differ")
    for fleet in SERVICE_FLEETS:
        fleet_rows = [row for row in rows if int(row["couriers"]) == fleet]
        if len({(row["fleet_sha256"], row["scheduled_s"]) for row in fleet_rows}) != 1:
            raise ValueError(f"Shift inputs differ for {fleet:,} couriers")
    if any(int(row["orders"]) != 120_000 or int(row["completed"]) != 120_000 for row in rows):
        raise ValueError("Every configuration must deliver all 120,000 orders")
    with (SITE / SERVICE_CSV).open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=rows[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)

    def within_target(row):
        return 100 * int(row["within_45"]) / int(row["orders"])

    charts = []
    tables = []
    for solver, family in zip(SERVICE_SOLVERS, ("Simple pairs", "Grouped MIP")):
        data = [row for row in rows if row["solver"] == solver]
        label = SOLVER_NAMES[solver]
        bars = []
        table_rows = []
        for row in data:
            policy = "Delivery ETA" if row["policy"] == "eta" else "Baseline"
            fleet = int(row["couriers"])
            percentage = within_target(row)
            bars.append(
                f'<li class="service-{row["policy"]}"><span>{fleet:,} · {policy}</span>'
                f'<span class="chart-track" aria-hidden="true">'
                f'<span style="--bar-width: {percentage:.4f}%"></span></span>'
                f'<strong>{percentage:.1f}%</strong></li>'
            )
            clocks = "".join(
                f'<td>{chart_label(int(row[f"{clock}_{percentile}_s"]), "s")}</td>'
                for clock in ("placed", "ready") for percentile in PERCENTILES
            )
            cost = int(row["courier_s"])
            table_rows.append(
                f'<tr><th scope="row">{fleet:,} · {policy}</th><td>{percentage:.2f}%</td>{clocks}'
                f'<td>{hours(cost)}</td><td>{hours(cost / int(row["cells"]))}</td>'
                f'<td>{int(row["after_midnight"]):,}</td></tr>'
            )
        charts.append(f"""
        <figure class="benchmark-chart service-chart">
          <figcaption><h3>{family} · {label}</h3>
            <p>Share delivered within 45 minutes of placement.</p></figcaption>
          <ul class="chart-rows">{''.join(bars)}</ul>
          <div class="chart-axis" aria-hidden="true"><span>0%</span><span>50%</span><span>100%</span></div>
        </figure>""")
        tables.append(f"""
      <details class="service-details">
        <summary>{family} · {label} · full results</summary>
        <div class="table-scroll" tabindex="0" role="region" aria-label="{family} service metrics">
          <table>
            <colgroup span="2"></colgroup><colgroup span="3"></colgroup>
            <colgroup span="3"></colgroup><colgroup span="3"></colgroup>
            <thead>
              <tr><th scope="col" rowspan="2">Shifts and policy</th><th scope="col" rowspan="2">Within 45 min</th>
                {customer_groups()}<th scope="col" rowspan="2">Courier time (h)</th>
                <th scope="col" rowspan="2">Mean per cell (h)</th><th scope="col" rowspan="2">After midnight</th></tr>
              <tr>{customer_headers()}</tr>
            </thead>
            <tbody>{''.join(table_rows)}</tbody>
          </table>
        </div>
      </details>""")

    comparisons = []
    for solver in SERVICE_SOLVERS:
        for fleet in SERVICE_FLEETS:
            baseline, eta = (row for row in rows if row["solver"] == solver and int(row["couriers"]) == fleet)
            comparisons.append((within_target(eta) - within_target(baseline), baseline, eta))
    def time_change(seconds):
        sign = "+" if seconds > 0 else "−" if seconds < 0 else ""
        return sign + chart_label(abs(seconds), "s")

    def cost_change_label(change):
        return "<0.01%" if abs(change) < 0.005 else f"{change:+.2f}%"

    deltas = []
    for change, baseline, eta in comparisons:
        p95 = int(eta["placed_p95_s"]) - int(baseline["placed_p95_s"])
        p99 = int(eta["placed_p99_s"]) - int(baseline["placed_p99_s"])
        cost = 100 * (int(eta["courier_s"]) / int(baseline["courier_s"]) - 1)
        deltas.append(
            f'<tr><th scope="row">{SOLVER_NAMES[eta["solver"]]} · {int(eta["couriers"]):,}</th>'
            f'<td>{change:+.2f} pp</td><td>{time_change(p95)}</td><td>{time_change(p99)}</td>'
            f'<td>{escape(cost_change_label(cost))}</td></tr>'
        )

    gain, baseline, eta = max(comparisons, key=lambda comparison: comparison[0])
    best = max(rows, key=within_target)
    best_policy = "delivery ETA" if best["policy"] == "eta" else "the baseline"
    best_p95 = chart_label(int(best["placed_p95_s"]), "s")
    grouped_baseline = [row for row in rows if row["solver"] == "CP_SAT" and row["policy"] == "baseline"]
    grouped_fleet_gain = within_target(grouped_baseline[-1]) - within_target(grouped_baseline[0])
    grouped_policy_gain = comparisons[-1][0]
    target_result = (
        "At least one scenario met the 95% target."
        if within_target(best) >= 95 else "Every scenario fell short of the 95% target."
    )
    improvement = (
        f'The largest gain from changing policy was <strong>{gain:.1f} percentage points</strong>'
        if gain > 0 else
        f'The smallest change from the ETA policy was <strong>{gain:+.1f} percentage points</strong>'
    )
    cost_change = 100 * (int(eta["courier_s"]) / int(baseline["courier_s"]) - 1)
    worst_tail = max(comparisons, key=lambda comparison:
                     int(comparison[2]["placed_p99_s"]) - int(comparison[1]["placed_p99_s"]))
    _, tail_baseline, tail_eta = worst_tail
    tail_change = int(tail_eta["placed_p99_s"]) - int(tail_baseline["placed_p99_s"])
    tail_result = (
        f'The largest P99 regression was <strong>{chart_label(tail_change, "s")}</strong> '
        f'for {SOLVER_NAMES[tail_eta["solver"]]} at {int(tail_eta["couriers"]):,} shifts.'
        if tail_change > 0 else "The P99 did not increase in any tested configuration."
    )
    return f"""
    <section id="service-study" aria-labelledby="service-study-title">
      <h2 id="service-study-title">Fleet size and the 45-minute target</h2>
      <p>Can changes to candidate ranking and route cost improve on-time delivery at the same fleet size?
        Min-cost max-flow represents single-order routes and CP-SAT represents grouped routes. Each solver
        runs both policies with 5,000, 6,500 and 8,000 scheduled shifts. All twelve trials complete the same
        120,000 orders, using the same shifts at each fleet size and the same midnight reserve.</p>
      <p>The delivery ETA policy ranks couriers by predicted direct drop-off completion. For grouped
        candidates it ranks couriers by the latest of the individual direct estimates before evaluating
        stop sequences. Candidate cost adds one second for each second a drop-off exceeds 45 minutes from
        placement, summed over the route. Coverage remains the primary objective. Both policies use the
        same geographic fallback and feasibility rules.</p>
      <div class="benchmark-charts">{''.join(charts)}</div>
      <p>The dashed marker is the 95% goal. Times start at order placement for that target. The tables also
        show percentiles from readiness and modeled courier time, including reserve returns. Scheduled
        shift hours, including idle time, are available in the CSV.</p>
      <h3 id="service-policy-comparison">What changed at the same fleet size</h3>
      <div class="table-scroll" tabindex="0" role="region" aria-labelledby="service-policy-comparison">
        <table>
          <thead><tr><th scope="col">Solver and shifts</th><th scope="col">Within 45 min</th>
            <th scope="col">Placement P95</th><th scope="col">Placement P99</th>
            <th scope="col">Courier time</th></tr></thead>
          <tbody>{''.join(deltas)}</tbody>
        </table>
      </div>
      <p>Changes are delivery ETA minus baseline. A higher share is better. Shorter delivery times
        and less courier time are better.</p>
{''.join(tables)}
      <p>The best observed result was <strong>{within_target(best):.1f}% within 45 minutes</strong> with
        {SOLVER_NAMES[best["solver"]]}, {int(best["couriers"]):,} shifts and {best_policy}, with a placement
        P95 of {best_p95}.
        {improvement} with {SOLVER_NAMES[eta["solver"]]} and {int(eta["couriers"]):,} shifts,
        with a {escape(cost_change_label(cost_change))} change in modeled courier time. {target_result}
        {tail_result} Each configuration was measured once on the same synthetic day.
        The 100 ms solver limit uses actual computer time, which can affect small differences between runs.</p>
      <p>For grouped routes, increasing the baseline fleet from 5,000 to 8,000 shifts changed the share
        on time by {grouped_fleet_gain:+.1f} percentage points. Changing policy at 8,000 shifts changed it
        by {grouped_policy_gain:+.2f} points. Judge the ETA policy alongside P95 and P99 before applying it
        more broadly.</p>
      <p><a href="{SERVICE_CSV}">Download the fleet and delivery-policy results (CSV)</a></p>
    </section>
"""


FLEET_SIZES = (6000, 7000, 8000)


def render_published_fleet():
    from regional_sweep import SUITES, read_trial, render_sweep

    paths = {
        (fleet, suite): f"fleet-sweep/{fleet}/{suite}.csv"
        for fleet in FLEET_SIZES for suite in SUITES
    }
    results = {
        (fleet, suite): read_trial(SITE / path, 120_000, fleet, suite)
        for (fleet, suite), path in paths.items()
    }
    return render_sweep(120_000, FLEET_SIZES, results, jobs=3, link_prefix="fleet-sweep/"), paths.values()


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
    service_study = render_service_study()
    fleet_sweep, fleet_files = render_published_fleet()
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
                 "study-3.csv", "candidate-coverage.csv", SERVICE_CSV, *fleet_files):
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
    <p class="study-question">How do six solvers handle the same demand with 6,000, 7,000 and 8,000 courier shifts?</p>
    <p>The fleet comparison covers 18 full-day runs across 271 H3 cells. Select a fleet to compare all
      six solvers. Earlier experiments appear below under their original workload and scheduling rules.</p>
    <nav class="study-links" aria-label="Study sections">
      <a href="#fleet-sweep">Fleet comparison</a><a href="#methodology">Earlier methodology</a>
      <a href="#service-study">Earlier ETA study</a><a href="#pairs">5,000-shift pairs</a>
      <a href="#mip">5,000-shift grouped MIP</a><a href="#controlled">Controlled study</a>
      <a href="#candidate-study">Candidate sensitivity</a>
      <a href="#comparison">Earlier comparison</a><a href="#conclusion">Earlier conclusion</a>
    </nav>
{fleet_sweep}
    <section aria-labelledby="methodology">
      <h2 id="methodology">Earlier experiments</h2>
      <p>The original solver comparison below uses 5,000 regular shifts and the earlier fixed cell rotation. The ETA study changes route scoring within that earlier dispatch model.</p>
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
        deliveries. Delivery times end when the drop-off handoff is complete. P50, P95 and P99 use
        the nearest-rank method and are calculated separately from order placement and order readiness. Simulation time covers candidate generation, solves, claims and simulated events.
        Solve P95 measures the individual matching calls. Both use actual computer time.</p>
      <p>The CSVs are measured snapshots. The original comparison has one full-scale run per solver and three smaller
        repeats per controlled configuration. Rerun the benchmark to measure changes to the engine or the host.</p>
      <p>The synthetic workload has {int(workload["orders"]) / int(workload["couriers"]):g} orders per scheduled shift.
        The earlier load was based on 12,000 orders and 500 shifts scaled up tenfold.
        Glovo publishes monthly courier counts across its markets and
        describes tracking active couriers and orders for dispatch. Those figures do not give a daily
        order-to-courier ratio for this region. <a href="https://about.glovoapp.com/">Glovo fleet figures</a> ·
        <a href="https://about.glovoapp.com/algorithms/">Glovo dispatch model</a></p>
    </section>
{service_study}{pairs}{mip}{controlled}{candidate_study}{comparison}
  </main>
</body>
</html>
"""
    (SITE / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
