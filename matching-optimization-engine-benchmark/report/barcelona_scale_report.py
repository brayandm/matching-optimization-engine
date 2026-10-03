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
        if assigned + pending != 12_000:
            raise ValueError(f"Unaccounted orders for {solver}")
        inventory = int(row["couriers"]) + int(row["orders"])
        p95 = float(row["round_p95_ms"])
        result_rows.append(
            f'<tr><th scope="row">{solver}</th><td>{inventory:,}</td>'
            f'<td>{assigned:,}</td><td>{pending:,}</td><td>{int(row["pooled_routes"]):,}</td>'
            f'<td>{float(row["load_s"]):.2f}</td><td>{float(row["heap_mib"]):.1f}</td>'
            f'<td>{float(row["dispatch_s"]):.2f}</td><td>{p95:.2f}</td></tr>'
        )
        latency.append((solver, p95))
    maximum = max(value for _, value in latency) or 1
    bars = "".join(
        f"<li><span>{solver}</span><meter min=\"0\" max=\"{maximum}\" value=\"{value}\" "
        f'aria-label="{solver} P95 round latency"></meter><span>{value:.2f} ms</span></li>'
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
            <th scope="col">Load (s)</th><th scope="col">Heap (MiB)</th>
            <th scope="col">Full day (s)</th><th scope="col">P95 round (ms)</th></tr></thead>
          <tbody>{''.join(result_rows)}</tbody>
        </table>
      </div>
      <h3>P95 round latency</h3>
      <ul class="latency-bars">{bars}</ul>
    </section>
"""


def main():
    benchmark_index = (SITE / "index.html").read_text(encoding="utf-8")
    header = next(line for line in benchmark_index.splitlines() if 'data-site-page="benchmarks"' in line)
    pairs = render_suite(
        "pairs.csv", "Simple pair assignments",
        "One courier serves one order per route. Hopcroft–Karp optimizes coverage. "
        "Hungarian and min-cost max-flow also minimize priority-adjusted duration.",
    )
    mip = render_suite(
        "mip.csv", "Grouped MIP assignments",
        "SCIP, CP-SAT, and HiGHS receive routes with up to three orders per courier. "
        "All three maximize order coverage, then minimize priority-adjusted duration.",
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
    <p>Each trial starts with a shared engine indexed across five cities outside the simulated Barcelona service area.
      Half of the indexed nodes are couriers and half are orders. Eight workers dispatch a seeded Barcelona day
      with 12,000 order arrivals and 500 courier shifts.</p>
    <p><a href="#pairs">Simple pairs</a> · <a href="#mip">Grouped MIP</a> ·
      <a href="replay/model.html">Delivery model</a></p>
    {pairs}
    {mip}
    <p>Heap is sampled after inventory load and garbage collection, before dispatch. Full-day time measures
      the wall time to replay the dispatch day. Round P95 includes candidate generation, solves, and claims
      for rounds with pending orders and available couriers. Each row represents one trial.</p>
  </main>
</body>
</html>
"""
    (SITE / "scale.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
