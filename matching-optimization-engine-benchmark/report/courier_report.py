"""Build the static delivery dispatch benchmark report and shareable charts from a recorded run."""

from __future__ import annotations

import argparse
import csv
from collections import defaultdict
from html import escape
from pathlib import Path
from shutil import copyfile
from statistics import median

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

MODULE = Path(__file__).resolve().parents[1]
SOLVERS = {
    "MIN_COST_MAX_FLOW": ("Min-cost max-flow", "#125795", "o"),
    "HUNGARIAN": ("Hungarian", "#167566", "s"),
    "SCIP": ("SCIP", "#a44327", "^"),
    "CP_SAT": ("CP-SAT", "#69479c", "D"),
    "HIGHS": ("HiGHS", "#8a5b14", "v"),
}
MEASURES = (
    ("claims_s", "Accepted claims / second", "claims.png"),
    ("p95_ms", "p95 request latency (ms)", "latency.png"),
)
TABLE_COLUMNS = (
    ("algorithm", "Solver"),
    ("workers", "Workers"),
    ("requests_s", "Requests/s"),
    ("claims_s", "Claims/s"),
    ("claimed", "Accepted"),
    ("conflicts", "Conflicts"),
    ("mean_claim_eta_s", "Mean claimed ETA (s)"),
    ("empty", "Empty"),
    ("optimal", "Optimal"),
    ("feasible", "Feasible"),
    ("not_solved", "No result"),
    ("p95_ms", "p95 (ms)"),
    ("p99_ms", "p99 (ms)"),
    ("solve_p95_ms", "Solve p95 (ms)"),
    ("load_s", "Load (s)"),
)
INTEGER_FIELDS = {"workers", "claimed", "conflicts", "empty", "optimal", "feasible", "not_solved"}


def read_results(source):
    with (source / "results.csv").open(newline="", encoding="utf-8") as stream:
        rows = list(csv.DictReader(stream))
    if not rows:
        raise ValueError("The benchmark CSV has no trials")
    groups = defaultdict(list)
    for row in rows:
        groups[int(row["population"]), int(row["capacity"]), int(row["workers"]), row["algorithm"]].append(row)

    cases = defaultdict(list)
    for (population, capacity, workers, solver), trials in sorted(groups.items()):
        entry = {"algorithm": solver, "workers": workers, "trials": len(trials)}
        for field in trials[0]:
            if field not in {"algorithm", "population", "capacity", "workers", "seed", "repeat"}:
                entry[field] = median(float(trial[field]) for trial in trials)
        claimed_etas = [
            int(trial["claimed_eta_s"]) / int(trial["claimed"]) for trial in trials if int(trial["claimed"])
        ]
        entry["mean_claim_eta_s"] = median(claimed_etas) if claimed_etas else None
        cases[population, capacity].append(entry)
    meta = dict(line.split("=", 1) for line in (source / "metadata.txt").read_text(encoding="utf-8").splitlines())
    return rows, dict(cases), meta


def draw_chart(cases, metric, title, output):
    cols = min(2, len(cases))
    rows = (len(cases) + cols - 1) // cols
    figure, axes = plt.subplots(rows, cols, figsize=(5.7 * cols, 3.25 * rows + 0.7), squeeze=False)
    figure.patch.set_facecolor("#f5f7fb")
    all_values = [r[metric] for entries in cases.values() for r in entries]
    log_scale = min(all_values) > 0 and max(all_values) / min(all_values) > 20
    handles = {}
    for axis, ((population, capacity), entries) in zip(axes.flat, cases.items()):
        axis.set_title(f"{population:,} per side · courier capacity {capacity}", loc="left", fontsize=10)
        axis.set_facecolor("white")
        axis.set_xticks(sorted({entry["workers"] for entry in entries}))
        if log_scale:
            axis.set_yscale("log")
        axis.grid(axis="y", color="#e1e7f0", linewidth=0.8)
        axis.set_axisbelow(True)
        axis.spines[["top", "right"]].set_visible(False)
        axis.set_xlabel("Concurrent workers")
        axis.set_ylabel(title)
        for key, (label, color, marker) in SOLVERS.items():
            series = sorted((r["workers"], r[metric]) for r in entries if r["algorithm"] == key)
            if series:
                x, y = zip(*series)
                handles[key], = axis.plot(x, y, color=color, label=label, marker=marker, linewidth=2)
    for axis in list(axes.flat)[len(cases):]:
        axis.set_visible(False)
    figure.tight_layout(rect=(0, .09, 1, 1))
    figure.legend([handles[key] for key in SOLVERS if key in handles],
                  [SOLVERS[key][0] for key in SOLVERS if key in handles],
                  loc="lower center", bbox_to_anchor=(.5, .025), ncol=min(5, len(handles)),
                  frameon=False)
    figure.savefig(output, dpi=155, facecolor=figure.get_facecolor())
    plt.close(figure)
    return log_scale


def highlights(cases):
    for (population, capacity), entries in cases.items():
        biggest_pool = max(row["workers"] for row in entries)
        best = max((row for row in entries if row["workers"] == biggest_pool),
                   key=lambda row: row["claims_s"])
        yield population, capacity, best


def format_cell(key, value):
    if key == "algorithm":
        return SOLVERS[value][0]
    if value is None:
        return "—"
    if key in INTEGER_FIELDS:
        return f"{value:,.1f}".removesuffix(".0")
    return f"{value:,.2f}"


def make_tables(cases):
    headings = "".join(f'<th scope="col">{escape(label)}</th>' for _, label in TABLE_COLUMNS)
    for (population, capacity), entries in cases.items():
        rows = []
        for entry in sorted(entries, key=lambda r: (r["workers"], list(SOLVERS).index(r["algorithm"]))):
            row = "".join(f"<td>{escape(format_cell(key, entry[key]))}</td>" for key, _ in TABLE_COLUMNS)
            rows.append(f"<tr>{row}</tr>")
        yield f"""
          <div class="table-scroll" tabindex="0">
            <table>
              <caption>{population:,} couriers and {population:,} orders · capacity {capacity}</caption>
              <thead><tr>{headings}</tr></thead>
              <tbody>{''.join(rows)}</tbody>
            </table>
          </div>
        """


def write_report(output, source, rows, cases, meta):
    charts = []
    for field, title, filename in MEASURES:
        scale = draw_chart(cases, field, title, output / filename)
        label = escape(title + (" · logarithmic y-axis" if scale else ""))
        charts.append(f'<figure><img src="{filename}" alt="{label} by worker count across solver and population groups"><figcaption>{label}</figcaption></figure>')
    summaries = []
    for population, capacity, best in highlights(cases):
        name = SOLVERS[best["algorithm"]][0]
        summaries.append(
            f'{population:,}/side · capacity {capacity} · {best["workers"]} workers | '
            f'{name} | {best["claims_s"]:,.0f} | {best["p95_ms"]:,.2f}'
        )
    markdown = [
        "### Delivery dispatch benchmark snapshot",
        "",
        f'{meta["cpu"]}. {len(rows)} measured trials, '
        f'{min(int(row["requests"]) for row in rows):,} requests per trial in this run.',
        "",
        "| Scenario at largest tested worker count | Most accepted claims/s | Claims/s | p95 request (ms) |",
        "| --- | --- | ---: | ---: |",
        *(f"| {item} |" for item in summaries),
        "",
        "One run characterizes this workload and machine. See the full report for conflicts, empty requests, and solver status.",
        "",
    ]
    (output / "summary.md").write_text("\n".join(markdown), encoding="utf-8")
    best_rows = "".join(f"<tr>{''.join(f'<td>{escape(cell.strip())}</td>' for cell in item.split(' | '))}</tr>" for item in summaries)
    has_replay = (output / "replay/index.html").is_file()
    replay_intro = (
        '<p><a href="replay/">Open the Barcelona delivery replay</a> to inspect eight territories, '
        'courier shifts, and timed delivery routes.</p>'
        if has_replay
        else ""
    )
    site_source = Path(__file__).resolve().parents[2] / "docs/site/benchmarks/index.html"
    site_header = next(line for line in site_source.read_text(encoding="utf-8").splitlines()
                       if 'data-site-page="benchmarks"' in line)
    scale_intro = (
        '<p><a href="scale.html">Barcelona benchmark at one million indexed nodes</a>'
        ' · Separate results for simple pairs and grouped MIP routes.</p>'
        '<h2>Multicity benchmark</h2>'
        if (output / "scale.html").is_file()
        else ""
    )
    (output / "index.html").write_text(
        f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="stylesheet" href="../style.css">
<link rel="stylesheet" href="../site-nav.css">
<title>Delivery dispatch benchmark · Matching Optimization Engine</title>
<style>
main {{ padding-block: 3rem 5rem; }}
h1 {{ font-size: clamp(2rem, 5vw, 3.4rem); }}
h2 {{ margin-top: 2.5rem; }}
p, li {{ line-height: 1.55; }}
figure {{ margin: 1rem 0; }}
figure img {{ display: block; width: 100%; height: auto; }}
figcaption {{ color: #43546b; }}
.table-scroll {{ overflow-x: auto; margin: 1rem 0 1.6rem; }}
table {{ width: 100%; border-collapse: collapse; background: white; font-variant-numeric: tabular-nums; }}
caption {{ text-align: left; padding: .65rem 0; font-weight: 650; }}
th, td {{ padding: .55rem .75rem; border-bottom: 1px solid #d8e0ec; text-align: left; white-space: nowrap; }}
th {{ background: #e7eef8; }}
</style>
</head>
<body>
{site_header}
<main class="container">
<h1>Delivery dispatch benchmark</h1>
{scale_intro}
{replay_intro}
<p>{escape(meta["cpu"])} · {escape(meta["processors"])} logical CPUs · {escape(meta["os"])} · {escape(meta["date"][:10])}</p>
<p>{len(rows)} measured trials. Java {escape(meta["java"])}, up to {escape(meta["heap_mib"])} MiB Java heap.
<a href="results.csv">CSV results</a> · <a href="metadata.txt">Run metadata</a> · <a href="summary.md">Markdown summary</a></p>
<p><a href="sample-couriers.csv">Synthetic couriers</a> · <a href="sample-deliveries.csv">Synthetic delivery orders</a></p>
<p>Service cells by city · {escape(meta["city_cells"].strip("{}").replace("=", " "))}</p>
<h2>Highest claim throughput at the largest worker count</h2>
<div class="table-scroll" tabindex="0"><table>
<thead><tr><th scope="col">Scenario</th><th scope="col">Solver</th><th scope="col">Claims/s</th><th scope="col">p95 request (ms)</th></tr></thead>
<tbody>{best_rows}</tbody>
</table></div>
<h2>Concurrency and latency</h2>
{''.join(charts)}
<h2>Results by scenario</h2>
<p>Values are medians across the recorded repeats. Raw data includes per-phase p95 latency,
solver statuses, and estimated delivery time for proposed and accepted claims.</p>
{''.join(make_tables(cases))}
<h2>Workload</h2>
<ul>
<li>Each trial loads synthetic couriers and delivery orders in fixed Spanish service areas. H3 resolution {escape(meta["h3_resolution"])} is used throughout. The metadata lists the cells per city.</li>
<li>A worker takes orders whose pickup is in one random cell and couriers in that cell and its adjacent cells inside the service area.</li>
<li>The solver maximizes matched deliveries, then minimizes estimated time to drop-off. ETA models the courier approach, remaining merchant prep, the pickup stop, travel to the customer, and the handover. Hungarian runs only with unit courier capacity.</li>
<li>Workers claim each proposed assignment individually. A failed claim counts as a conflict and the worker continues. Accepted claims consume capacity for the remainder of the trial.</li>
<li>Request throughput includes empty queries. Request p95 includes lookup, snapshot, candidate generation, solving, and claims. Load time is reported separately.</li>
<li>{escape(meta["hotspot_percent"])}% of requests draw from a shared hotspot; matching has a {escape(meta["time_limit_ms"])} ms solver budget per request.</li>
</ul>
<p>Concurrent claims can change the snapshots seen by different solvers. These measurements describe this synthetic workload on this machine at the tested scales.</p>
</main>
</body>
</html>
""", encoding="utf-8"
    )
    for filename in ("results.csv", "metadata.txt", "sample-couriers.csv", "sample-deliveries.csv"):
        if (source / filename).resolve() != (output / filename).resolve():
            copyfile(source / filename, output / filename)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, default=MODULE / "build/reports/courier")
    parser.add_argument("--output", type=Path, default=MODULE / "build/reports/courier-site")
    args = parser.parse_args()
    rows, cases, meta = read_results(args.input)
    args.output.mkdir(parents=True, exist_ok=True)
    write_report(args.output, args.input, rows, cases, meta)
    print(args.output / "index.html")


if __name__ == "__main__":
    main()
