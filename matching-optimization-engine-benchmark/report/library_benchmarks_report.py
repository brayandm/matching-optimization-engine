"""Render Algorithm Benchmarks and Engine Benchmarks from their measured CSVs."""

import argparse
import csv
from collections import Counter, defaultdict
from decimal import Decimal, ROUND_DOWN
from html import escape
from pathlib import Path
from statistics import median


ALGORITHMS = {
    "hopcroft-karp": "Hopcroft–Karp",
    "min-cost-max-flow": "Min-cost max-flow",
    "hungarian": "Hungarian",
    "scip": "SCIP",
    "cp-sat": "CP-SAT",
    "highs": "HiGHS",
}
ALGORITHM_CASES = [(nodes, degree) for nodes in (64, 256, 1024) for degree in (2, 4, 8, 16)]
ENGINE_GRAPH_SIZES = {10_000, 100_000, 1_000_000}
ENGINE_CPUS = [1, 2, 4, 8, 16]
ENGINE_METRICS = (
    "elapsed_seconds", "requests_per_second", "p50_ms", "p95_ms", "p99_ms",
    "graph_load_seconds", "heap_used_after_gc_bytes", "heap_peak_sampled_bytes",
    "index_p50_ms", "engine_p95_ms", "candidates_per_request_p50", "candidates_per_request_p95",
)


def read_csv(path):
    with path.open(newline="", encoding="utf-8") as file:
        reader = csv.DictReader(file)
        return reader.fieldnames, list(reader)


def write_csv(path, fields, rows):
    with path.open("w", newline="", encoding="utf-8") as file:
        writer = csv.DictWriter(file, fieldnames=fields, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def table(title, slug, columns, rows):
    heads = "".join(f'<th scope="col">{escape(column)}</th>' for column in columns)
    body = "\n".join(
        "            <tr>"
        + f'<th scope="row">{escape(row[0])}</th>'
        + "".join(f"<td>{escape(value)}</td>" for value in row[1:])
        + "</tr>"
        for row in rows
    )
    return f"""      <div class="table-scroll" tabindex="0" role="region" aria-labelledby="{slug}">
        <table>
          <caption id="{slug}">{escape(title)}</caption>
          <thead><tr>{heads}</tr></thead>
          <tbody>
{body}
          </tbody>
        </table>
      </div>"""


def chart(title, bars, scale, format_value, scale_label, kind=""):
    items = "\n".join(
        f'            <li><span>{escape(label)}</span>'
        f'<span class="chart-track" aria-hidden="true"><span style="--bar-width: {value / scale:.2%}"></span></span>'
        f'<strong>{format_value(value)}</strong></li>'
        for label, value in bars
    )
    return f"""        <figure class="benchmark-chart {kind}">
          <figcaption><h4>{escape(title)}</h4></figcaption>
          <ul class="chart-rows">
{items}
          </ul>
          <div class="chart-axis" aria-hidden="true"><span>0</span><span>{scale_label}</span></div>
        </figure>"""


def duration_label(milliseconds):
    milliseconds = Decimal(str(milliseconds))
    if milliseconds == 0:
        return "0 ms"
    seconds = milliseconds.scaleb(-3)
    if seconds >= 3_600:
        hours, minutes = divmod(int(seconds // 60), 60)
        return f"{hours} h {minutes} min"
    if seconds >= 60:
        minutes, seconds = divmod(int(seconds), 60)
        return f"{minutes} min {seconds} s"
    for exponent, unit in ((-3, "s"), (0, "ms"), (3, "µs"), (6, "ns")):
        value = milliseconds.scaleb(exponent)
        if value >= 1 or unit == "ns":
            precision = Decimal(1).scaleb(value.adjusted() - 2)
            truncated = value.quantize(precision, rounding=ROUND_DOWN).normalize()
            return f"{truncated:f} {unit}"


def tabs(label, entries):
    buttons = "\n".join(
        f'        <button type="button" role="tab" id="tab-{key}" aria-controls="{key}">{escape(title)}</button>'
        for key, title, _ in entries
    )
    panels = "\n".join(
        f'      <section id="{key}">\n        <h3>{escape(title)}</h3>\n{content}\n      </section>'
        for key, title, content in entries
    )
    return f"""      <div class="benchmark-tabs" role="tablist" aria-label="{label}" hidden>
{buttons}
      </div>
{panels}"""


def environment(row, include_processors=True):
    processors = f"{int(row['available_processors'])} logical processors, " if include_processors else ""
    return (
        f"Java {escape(row['java_version'])}, {escape(row['os'])} {escape(row['architecture'])}, "
        f"{processors}and a "
        f"{int(row['max_heap_bytes']) / 2**30:g} GiB maximum Java heap."
    )


def conclusion(paragraphs):
    body = "\n".join(f"      <p>{paragraph}</p>" for paragraph in paragraphs)
    return f"""    <section class="benchmark-conclusion" id="benchmark-conclusion" aria-labelledby="benchmark-conclusion-title">
      <h2 id="benchmark-conclusion-title">Overall benchmark conclusion</h2>
{body}
    </section>"""


def algorithm_conclusion(rows):
    cases = defaultdict(list)
    for row in rows:
        if row["status"] == "complete":
            cases[(int(row["left_nodes"]), int(row["edges"]))].append(row)
    paragraphs = []
    if cases:
        fastest = [min(case, key=lambda row: Decimal(row["p50_ms"])) for case in cases.values()]
        solver, wins = Counter(row["algorithm"] for row in fastest).most_common(1)[0]
        row = max(
            (row for row in fastest if row["algorithm"] == solver),
            key=lambda row: (int(row["left_nodes"]), int(row["edges"])),
        )
        paragraphs.append(
            f"{ALGORITHMS[solver]} had the lowest median solve time in {wins} of {len(cases)} workloads. "
            f"Its largest winning workload had {int(row['left_nodes']) + int(row['right_nodes']):,} nodes "
            f"and {int(row['edges']):,} edges, with a median of {duration_label(row['p50_ms'])}."
        )
    paragraphs.append(
        "These workloads measure maximum matching coverage with zero edge costs. "
        "Cost optimization and grouped routes require workloads that exercise those features."
    )
    return conclusion(paragraphs)


def algorithm_results(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[row["algorithm"]].append(row)
    if set(groups) != set(ALGORITHMS):
        raise ValueError("Expected results for all six bundled solvers")
    entries = []
    for key, name in ALGORITHMS.items():
        cases = groups[key]
        if [(int(r["left_nodes"]), int(r["edges_per_left"])) for r in cases] != ALGORITHM_CASES:
            raise ValueError(f"Incomplete or unordered workloads for {name}")
        completed = [row for row in cases if row["status"] == "complete"]
        scale = max((float(row["p95_ms"]) for row in completed), default=1)
        figures = []
        for nodes in (64, 256, 1024):
            bars = [
                (f"{int(row['edges']):,} edges · {metric.upper()}", float(row[f"{metric}_ms"]))
                for row in completed if int(row["left_nodes"]) == nodes
                for metric in ("p50", "p95")
            ]
            if bars:
                figures.append(chart(
                    f"{2 * nodes:,} nodes · solve time",
                    bars,
                    scale,
                    duration_label,
                    duration_label(scale),
                    "chart-latency",
                ))
        results = table(
            f"{name} solve times",
            f"results-{key}",
            ("Total nodes", "Edges", "Samples", "P50", "P95", "P99"),
            [
                (f"{int(r['left_nodes']) + int(r['right_nodes']):,}", f"{int(r['edges']):,}",
                 f"{r['completed_solves']} / {r['solves']}",
                 *(duration_label(r[metric]) if r[metric] else "—" for metric in ("p50_ms", "p95_ms", "p99_ms")))
                for r in cases
            ],
        )
        charts = "\n".join(figures)
        entries.append((key, name, f'      <div class="benchmark-charts">\n{charts}\n      </div>\n{results}'))
    row = rows[0]
    largest = next(r for r in rows if int(r["left_nodes"]) == 1024)
    return f"""    <section aria-labelledby="results">
      <h2 id="results">Results</h2>
      <p>Each workload has {row['solves']} measured solves. Before timing, run {row['warmup_solves']} warm-up solves for
        graphs with 128 or 512 nodes and {largest['warmup_solves']} for graphs with 2,048 nodes.
        With {row['solves']} samples, P95 and P99 both show the slowest measured solve.
        The charts share a scale within each solver tab.</p>
      <p>{environment(row)}</p>
{tabs("Solver", entries)}
    </section>
{algorithm_conclusion(rows)}"""


def summarize_engine_runs(rows):
    workloads = defaultdict(list)
    for row in rows:
        workloads[row["nodes"], row["available_processors"]].append(row)
    summaries = []
    for runs in workloads.values():
        if len(runs) != 3:
            raise ValueError("Expected three runs for each engine workload")
        summary = runs[0].copy()
        for field in summary:
            if field in ENGINE_METRICS:
                summary[field] = str(median(Decimal(run[field]) for run in runs))
            elif any(run[field] != summary[field] for run in runs):
                raise ValueError(f"Runs for the same engine workload must use the same {field}")
        summaries.append(summary)
    return summaries


def engine_groups(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[int(row["nodes"])].append(row)
    for nodes, graph in groups.items():
        graph.sort(key=lambda row: int(row["available_processors"]))
        if [int(row["available_processors"]) for row in graph] != ENGINE_CPUS:
            raise ValueError(f"Expected a workload for each CPU count for {nodes:,} nodes")
    if set(groups) != ENGINE_GRAPH_SIZES:
        raise ValueError("Expected results for all three engine graph sizes")
    shared_settings = (
        "virtual_threads", "seed", "nodes_per_request", "buckets_per_request", "bucket_mode",
        "requests", "warmup_requests", "solver_delay_ms", "java_version", "os", "architecture",
        "max_heap_bytes",
    )
    for field in shared_settings:
        if len({row[field] for row in rows}) != 1:
            raise ValueError(f"Engine runs must use the same {field}")
    return dict(sorted(groups.items()))


def heap_gib(byte_count):
    return f"{int(byte_count) / 2**30:.3g}"


def engine_conclusion(groups):
    four_cpu_index = ENGINE_CPUS.index(4)
    speedups = [float(graph[-1]["requests_per_second"]) / float(graph[four_cpu_index]["requests_per_second"])
                for graph in groups.values()]
    largest = groups[max(groups)]
    four_cpu, eight_cpu, sixteen_cpu = largest[four_cpu_index:]
    latencies = [Decimal(row["p95_ms"]) for row in largest[four_cpu_index:]]
    heap_peaks = [int(row["heap_peak_sampled_bytes"]) for row in largest]
    return conclusion([
        f"Throughput scaled nearly linearly from 4 to 16 logical CPUs. Across the three graph sizes, "
        f"quadrupling the CPU count increased requests per second by a factor of "
        f"{min(speedups):.2f} to {max(speedups):.2f}.",
        f"With {int(sixteen_cpu['nodes']):,} nodes, throughput rose from "
        f"{float(four_cpu['requests_per_second']):,.0f} requests per second at 4 CPUs to "
        f"{float(eight_cpu['requests_per_second']):,.0f} at 8 and "
        f"{float(sixteen_cpu['requests_per_second']):,.0f} at 16. "
        f"P95 latency stayed between {duration_label(min(latencies))} and {duration_label(max(latencies))}. "
        f"For that graph, median peak JVM heap usage ranged from {heap_gib(min(heap_peaks))} to "
        f"{heap_gib(max(heap_peaks))} GiB across all tested CPU counts.",
    ])


def engine_results(rows):
    groups = engine_groups(rows)
    throughput_scale = max(float(r["requests_per_second"]) for r in rows)
    latency_scale = max(float(r["p95_ms"]) for r in rows)
    entries = []
    for nodes, graph in groups.items():
        row = graph[0]
        baseline = float(row["requests_per_second"])
        key = f"graph-{nodes}"
        load = (
            f"        <p>{int(row['graph_candidates']):,} candidate pairs. With 1 CPU, the graph loaded in "
            f"{duration_label(Decimal(row['graph_load_seconds']).scaleb(3))}.</p>"
        )
        figures = []
        for title, field, scale, format_value, scale_label, kind in (
            ("Throughput (requests/s)", "requests_per_second", throughput_scale,
             lambda value: f"{value:,.0f}", f"{throughput_scale:,.0f} req/s", ""),
            ("P95 request latency", "p95_ms", latency_scale,
             duration_label, duration_label(latency_scale), "chart-latency"),
        ):
            bars = [
                (r["available_processors"] + (" CPU" if r["available_processors"] == "1" else " CPUs"), float(r[field]))
                for r in graph
            ]
            figures.append(chart(
                title, bars, scale, format_value, scale_label, kind,
            ))
        results = table(
            f"Request and heap measurements for {nodes:,} nodes",
            f"results-{key}",
            ("CPUs", "Requests/s", "Speedup vs. 1 CPU", "P50", "P95", "P99",
             "P95 excluding solver wait", "Median candidate pairs per request",
             "Heap after graph load (GiB)", "Peak sampled heap (GiB)"),
            [
                (r["available_processors"],
                 f"{float(r['requests_per_second']):,.0f}",
                 f"{float(r['requests_per_second']) / baseline:.2f}×",
                 *(duration_label(r[metric]) for metric in ("p50_ms", "p95_ms", "p99_ms")),
                 duration_label(r["engine_p95_ms"]),
                 f"{int(r['candidates_per_request_p50']):,}",
                 heap_gib(r["heap_used_after_gc_bytes"]),
                 heap_gib(r["heap_peak_sampled_bytes"]))
                for r in graph
            ],
        )
        charts = "\n".join(figures)
        content = f'{load}\n      <div class="benchmark-charts">\n{charts}\n      </div>\n{results}'
        entries.append((key, f"{nodes:,} nodes", content))
    row = rows[0]
    return f"""    <section aria-labelledby="results">
      <h2 id="results">Results</h2>
      <p>Each run uses {int(row['virtual_threads']):,} virtual threads. The benchmark uses a simulated solver.
        For each request, it just waits {int(row['solver_delay_ms'])} ms and returns an empty result without computing any matches.
        For each graph size and CPU count, run the benchmark three times and report the median of each
        metric. Each run measures {int(row['requests']):,} requests after {int(row['warmup_requests']):,} warm-up requests.
        Request latency includes the solver wait. To calculate P95 excluding the solver wait, subtract the time
        spent waiting from each request before calculating the percentile.
        The charts use the same scales across graph sizes.</p>
      <p>Heap after graph load is total JVM heap used after loading the graph and running garbage
        collection. Peak sampled heap is the highest total JVM heap use recorded while processing
        requests, with samples taken every 10 ms. Both measurements include the loaded graph.</p>
      <p>{escape(row['cpu_model'])} with {int(row['logical_cpus'])} logical CPUs.
        The benchmark restricts Java to the indicated number of logical CPUs.
        {environment(row, include_processors=False)}</p>
{tabs("Graph size", entries)}
    </section>
{engine_conclusion(groups)}"""


def render_page(directory, renderer):
    _, rows = read_csv(directory / "results.csv")
    page = directory / "index.html"
    start, end = "    <!-- Results -->\n", "    <!-- End results -->"
    before, remaining = page.read_text(encoding="utf-8").split(start, 1)
    _, after = remaining.split(end, 1)
    page.write_text(before + start + renderer(rows) + "\n" + end + after, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("site", type=Path, help="directory containing both benchmark subdirectories")
    parser.add_argument("--algorithms", type=Path, help="copy this algorithm run into the site")
    parser.add_argument("--engine", type=Path, nargs="+", help="merge engine runs into the site")
    parser.add_argument("--engine-cpu-info", type=Path, help="lscpu output for the engine benchmark host")
    args = parser.parse_args()
    if args.engine and not args.engine_cpu_info:
        parser.error("--engine requires --engine-cpu-info")
    if args.algorithms:
        fields, rows = read_csv(args.algorithms)
        if "time_limit_ms" in fields:
            fields.remove("time_limit_ms")
            for row in rows:
                row.pop("time_limit_ms")
        algorithm_results(rows)
        write_csv(args.site / "algorithms/results.csv", fields, rows)
    if args.engine:
        loaded = [read_csv(path) for path in args.engine]
        fields = loaded[0][0]
        if any(header != fields for header, _ in loaded):
            raise ValueError("Engine run CSV schemas differ")
        cpu_info = dict(line.split(":", 1) for line in args.engine_cpu_info.read_text().splitlines() if ":" in line)
        summaries = summarize_engine_runs([row for _, rows in loaded for row in rows])
        for row in summaries:
            row.update(cpu_model=cpu_info["Model name"].strip(), logical_cpus=cpu_info["CPU(s)"].strip(), runs=3)
        groups = engine_groups(summaries)
        write_csv(args.site / "engine/results.csv", fields + ["cpu_model", "logical_cpus", "runs"],
                  (row for graph in groups.values() for row in graph))
    if args.algorithms or not args.engine:
        render_page(args.site / "algorithms", algorithm_results)
    if args.engine or not args.algorithms:
        render_page(args.site / "engine", engine_results)


if __name__ == "__main__":
    main()
