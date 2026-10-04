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


def render_chart(rows, key, title, explanation, format_value, unit, chart_type):
    values = [(escape(SOLVER_NAMES[row["solver"]]), float(row[key])) for row in rows]
    peak = max(value for _, value in values)
    magnitude = 10 ** floor(log10(peak)) if peak else 1
    limit = ceil(peak / magnitude) * magnitude if peak else 1
    minimum = min(value for _, value in values)
    leaders = " and ".join(solver for solver, value in values if value == minimum)
    suffix = f" {unit}" if unit else ""
    bars = "\n".join(
        f'          <li><span>{solver}</span><span class="chart-track" aria-hidden="true">'
        f'<span style="--bar-width: {100 * value / limit:.4f}%"></span></span>'
        f'<strong>{format_value(value)}{suffix}</strong></li>'
        for solver, value in values
    )
    axis = "" if peak == 0 else f"""
        <div class="chart-axis" aria-hidden="true">
          <span>0</span><span>{limit / 2:,.6g}</span><span>{limit:,.6g}{suffix}</span>
        </div>"""
    lead = (
        "All solvers tied at zero."
        if peak == 0
        else f"{leaders} recorded the lowest value at {format_value(minimum)}{suffix}."
    )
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


CHARTS = (
    (
        "dispatch_s",
        "Total dispatch time",
        "Wall-clock time for all eight workers to finish matching across the region.",
        lambda value: f"{value:,.2f}",
        "s",
        "dispatch",
    ),
    (
        "cell_p95_ms",
        "P95 time per cell",
        "95% of occupied cells finished within this time, including lookup, route generation, solving, and claims.",
        lambda value: f"{value:,.2f}",
        "ms",
        "latency",
    ),
    (
        "pending",
        "Orders left unassigned",
        "Orders remaining after one dispatch pass. Counts show how many orders each solver missed out of the same starting population.",
        lambda value: f"{value:,.0f}",
        "",
        "coverage",
    ),
)


def render_suite(file_name, title, description):
    with (REPORTS / file_name).open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if not rows:
        raise ValueError(f"No recorded trials in {file_name}")
    result_rows = []
    for row in rows:
        solver = escape(SOLVER_NAMES[row["solver"]])
        assigned = int(row["assigned"])
        pending = int(row["pending"])
        if assigned + pending != int(row["orders"]):
            raise ValueError(f"Unaccounted orders for {solver}")
        inventory = int(row["couriers"]) + int(row["orders"])
        p95 = float(row["cell_p95_ms"])
        result_rows.append(
            f'<tr><th scope="row">{solver}</th><td>{inventory:,}</td>'
            f'<td>{assigned:,}</td><td>{pending:,}</td><td>{int(row["pooled_routes"]):,}</td>'
            f'<td>{int(row["unsolved_batches"]):,}</td>'
            f'<td>{float(row["load_s"]):.2f}</td><td>{float(row["heap_mib"]):.1f}</td>'
            f'<td>{float(row["dispatch_s"]):.2f}</td><td>{p95:.2f}</td>'
            f'<td>{int(row["inventory_cells"]):,}</td><td>{float(row["index_p95_ms"]):.4f}</td></tr>'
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
          <thead><tr><th scope="col">Solver</th><th scope="col">Nodes</th>
            <th scope="col">Assigned</th><th scope="col">Unassigned</th><th scope="col">Pooled routes</th>
            <th scope="col">Unsolved batches</th><th scope="col">Load (s)</th><th scope="col">Heap (MiB)</th>
            <th scope="col">Dispatch (s)</th><th scope="col">P95 cell (ms)</th>
            <th scope="col">Cells</th><th scope="col">P95 index (ms)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
    </section>
"""


def main():
    benchmark_index = (SITE / "index.html").read_text(encoding="utf-8")
    header = next(line for line in benchmark_index.splitlines() if 'data-site-page="benchmarks"' in line)
    pairs = render_suite(
        "pairs.csv", "Simple pair assignments",
        "One courier serves one order per route. Hopcroft–Karp optimizes coverage. "
        "Hungarian and min-cost max-flow also minimize total route duration.",
    )
    mip = render_suite(
        "mip.csv", "Grouped MIP assignments",
        "SCIP, CP-SAT, and HiGHS receive routes with up to three orders per courier. "
        "All three maximize order coverage, then minimize total route duration.",
    )
    html = f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Regional matching benchmarks · Matching Optimization Engine</title>
  <link rel="stylesheet" href="../style.css">
  <link rel="stylesheet" href="../site-nav.css">
</head>
<body>
{header}
  <main class="container benchmark-results">
    <h1 class="page-title">Regional matching benchmarks</h1>
    <p>Six solvers match 500,000 couriers and 500,000 orders spread evenly across 6,211 contiguous H3 cells
      covering about 4,406 km². Increase the population per side to test higher density in the same region.</p>
    <p><a href="#pairs">Simple pairs</a> · <a href="#mip">Grouped MIP</a> ·
      <a href="replay/model.html">Delivery model</a></p>
{pairs}{mip}
    <section aria-labelledby="methodology">
      <h2 id="methodology">Methodology</h2>
      <p>Positions are sampled independently inside each cell. Eight workers verify counts through both indexes,
        then match ready orders within each cell in batches of up to 12. Each courier can be assigned once.
        Each batch has a 100 ms solve budget. Compare solvers within the same suite because the pair and MIP suites
        use different route sets. Bars start at zero and use a separate scale in each chart. Each solver has one measured
        trial, so small gaps in timings can vary between runs.</p>
      <p>Heap is sampled after loading the inventory and requesting garbage collection. Dispatch time covers the
        full regional run. Cell P95 includes lookups, candidate generation, solves, and claims for each occupied
        cell. A cell can take longer than the 100 ms solve budget because it can contain several batches.
        Index P95 measures both spatial lookups for one cell during the parallel index pass.
        An unsolved batch is one for which the solver returned neither a feasible selection nor proof.
        Orders can also go unassigned when the batch has no available courier or eligible candidate for them.</p>
    </section>
  </main>
</body>
</html>
"""
    (SITE / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
