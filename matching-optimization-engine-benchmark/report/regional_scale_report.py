"""Render the published Barcelona benchmark and shared regional report charts."""

import csv
import re
import sys
from hashlib import sha256
from html import escape
from math import ceil, floor, log10
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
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


def refresh_example(directory, results, recordings):
    from regional_sweep import render_benchmark, render_introduction, replay_metrics, write_benchmark_csv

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
