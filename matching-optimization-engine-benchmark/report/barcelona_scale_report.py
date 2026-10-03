"""Publish the separate Barcelona pair and MIP scale results."""

import csv
import shutil
from html import escape
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
REPORTS = MODULE / "build/reports/barcelona-scale"
SITE = MODULE.parent / "docs/site/benchmarks"

SOLVER_NAMES = {
    "HOPCROFT_KARP": "Hopcroft–Karp",
    "HUNGARIAN": "Hungarian",
    "MIN_COST_MAX_FLOW": "Min-cost max-flow",
    "SCIP": "SCIP",
    "CP_SAT": "CP-SAT",
    "HIGHS": "HiGHS",
}


def render_suite(file_name, title, description):
    with (REPORTS / file_name).open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if not rows:
        raise ValueError(f"No recorded trials in {file_name}")
    result_rows = []
    latency = []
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
        latency.append((solver, p95))
    maximum = max(value for _, value in latency) or 1
    bars = "".join(
        f"<li><span>{solver}</span><meter min=\"0\" max=\"{maximum}\" value=\"{value}\" "
        f'aria-label="{solver} P95 cell latency"></meter><span>{value:.2f} ms</span></li>'
        for solver, value in latency
    )
    shutil.copyfile(REPORTS / file_name, SITE / f"scale-{file_name}")
    return f"""
    <section id="{file_name.removesuffix('.csv')}">
      <h2>{title}</h2>
      <p>{description}</p>
      <p><a href="scale-{file_name}">Download CSV</a></p>
      <div class="table-scroll" tabindex="0" role="region" aria-label="{title} results">
        <table>
          <thead><tr><th scope="col">Solver</th><th scope="col">Indexed nodes</th>
            <th scope="col">Assigned</th><th scope="col">Pending</th><th scope="col">Pooled routes</th>
            <th scope="col">Unsolved batches</th><th scope="col">Load (s)</th><th scope="col">Heap (MiB)</th>
            <th scope="col">Regional dispatch (s)</th><th scope="col">P95 cell (ms)</th>
            <th scope="col">Inventory cells</th><th scope="col">P95 index (ms)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
      <h3>P95 cell latency</h3>
      <ul class="latency-bars">{bars}</ul>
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
  <title>Barcelona scale benchmarks · Matching Optimization Engine</title>
  <link rel="stylesheet" href="../style.css">
  <link rel="stylesheet" href="../site-nav.css">
  <style>
    main {{ padding-block: 2rem 4rem; }}
    section {{ margin-block: 2rem; }}
    .table-scroll {{ overflow-x: auto; }}
    table {{ width: 100%; border-collapse: collapse; background: white; }}
    th, td {{ text-align: left; padding: .6rem; border-bottom: 1px solid #d8e0ec; white-space: nowrap; }}
    .latency-bars {{ padding: 0; list-style: none; max-width: 34rem; }}
    .latency-bars li {{ display: grid; grid-template-columns: minmax(7rem, 1fr) 1fr auto; align-items: center; gap: .5rem; }}
    .latency-bars meter {{ width: 100%; }}
  </style>
</head>
<body>
{header}
  <main class="container">
    <h1>Barcelona scale benchmarks</h1>
    <p>Each trial loads a single contiguous H3 region of 6,211 cells (about 4,406 km²), with an even number of couriers and orders per cell.
      Each position is sampled independently inside its cell. Workers query both indexes in every cell to verify the distribution and measure lookup latency.
      Eight workers dispatch the indexed inventory. Each worker handles whole cells and considers their orders
      once in batches of at most 12, with a 100 ms solve budget per batch. All orders are ready when dispatch starts.
      Routes stay within a cell, and each courier can be assigned once.</p>
    <p><a href="#pairs">Simple pairs</a> · <a href="#mip">Grouped MIP</a> ·
      <a href="replay/model.html">Delivery model</a></p>
    {pairs}
    {mip}
    <p>Heap is sampled after inventory load and garbage collection, before dispatch. Dispatch time measures the full regional run.
      Cell P95 includes lookups, candidate generation, solves, and claims for each occupied cell. Index P95 measures both spatial lookups for one
      inventory cell, with eight workers running in parallel. Unsolved batches are those for which the solver
      returned no feasible selection or proof. Each row represents one trial.</p>
  </main>
</body>
</html>
"""
    (SITE / "scale.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
