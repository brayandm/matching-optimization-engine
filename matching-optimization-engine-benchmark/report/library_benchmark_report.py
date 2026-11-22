"""Render the library benchmark page from the measured CSV."""

import argparse
import csv
from collections import defaultdict
from html import escape
from pathlib import Path


CASES = (
    (100, 1, "disjoint"),
    (100, 32, "disjoint"),
    (100, 32, "shared"),
    (100, 256, "disjoint"),
    (100, 256, "shared"),
    (500, 32, "disjoint"),
    (500, 32, "shared"),
)


def read_csv(path):
    with path.open(newline="", encoding="utf-8") as file:
        reader = csv.DictReader(file)
        return reader.fieldnames, list(reader)


def case(row):
    return int(row["nodes_per_request"]), int(row["virtual_threads"]), row["traffic"]


def group_by_size(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[int(row["nodes"])].append(row)
    if not groups:
        raise ValueError("No measured benchmark cases")
    for nodes, graph in groups.items():
        if [case(row) for row in graph] != list(CASES):
            raise ValueError(f"Missing, duplicate, or unordered cases for the {nodes:,}-node graph")
    return dict(sorted(groups.items()))


def table(title, slug, columns, rows):
    heads = "".join(f'<th scope="col">{column}</th>' for column in columns)
    body = "\n".join(
        "            <tr>"
        + f'<th scope="row">{row[0]}</th>'
        + "".join(f"<td>{value}</td>" for value in row[1:])
        + "</tr>"
        for row in rows
    )
    return f"""      <div class="table-scroll" tabindex="0" role="region" aria-labelledby="{slug}">
        <table>
          <caption id="{slug}">{title}</caption>
          <thead><tr>{heads}</tr></thead>
          <tbody>
{body}
          </tbody>
        </table>
      </div>"""


def render_workload(groups):
    sizes = [f"{nodes:,}" for nodes in groups]
    size_list = sizes[0] if len(sizes) == 1 else f"{', '.join(sizes[:-1])} and {sizes[-1]}"
    graph = next(reversed(groups.values()))[0]
    return (
        f"    <p>We loaded synthetic bipartite graphs with {size_list} nodes. The largest graph had\n"
        f"      {int(graph['left_nodes']):,} left nodes, {int(graph['right_nodes']):,} right nodes, and\n"
        f"      {int(graph['graph_candidates']):,} candidate pairs. Each request matched 100 or 500 nodes selected\n"
        "      by index. We ran up to 256 virtual threads against the same graph.</p>"
    )


def render_chart(nodes, graph):
    rows = [row for row in graph if int(row["nodes_per_request"]) == 100]
    peak = max(float(row["requests_per_second"]) for row in rows)
    scale = (int(peak) // 1000 + 1) * 1000
    bars = "\n".join(
        f'            <li><span>{row["virtual_threads"]} · {row["traffic"].title()}</span>'
        f'<span class="chart-track" aria-hidden="true"><span style="--bar-width: '
        f'{float(row["requests_per_second"]) / scale:.2%}"></span></span>'
        f'<strong>{float(row["requests_per_second"]):,.0f}</strong></li>'
        for row in rows
    )
    return f"""      <div class="benchmark-charts">
        <figure class="benchmark-chart">
          <figcaption>
            <h3>Throughput on the {nodes:,}-node graph</h3>
            <p>Completed requests per second for 100 nodes per solve, by virtual thread count and traffic pattern.</p>
          </figcaption>
          <ul class="chart-rows">
{bars}
          </ul>
          <div class="chart-axis" aria-hidden="true"><span>0</span><span>{scale:,}</span></div>
        </figure>
      </div>"""


def render_results(groups):
    capacity = table(
        "Graph load and memory",
        "graph-load",
        ("Nodes", "Candidate pairs", "Buckets", "Load time (s)", "Heap after GC (GiB)"),
        (
            (
                f"{nodes:,}",
                f"{int(graph[0]['graph_candidates']):,}",
                f"{int(graph[0]['buckets']):,}",
                f"{float(graph[0]['graph_load_seconds']):.2f}",
                f"{int(graph[0]['heap_used_after_gc_bytes']) / 2**30:.2f}",
            )
            for nodes, graph in groups.items()
        ),
    )
    tables = "\n".join(
        table(
            f"{nodes:,} nodes in the graph",
            f"graph-{nodes}",
            ("Nodes per request", "Virtual threads", "Traffic", "Requests/s", "P50 (ms)", "P95 (ms)", "P99 (ms)"),
            (
                (
                    row["nodes_per_request"],
                    row["virtual_threads"],
                    row["traffic"].title() if row["virtual_threads"] != "1" else "Single thread",
                    f"{float(row['requests_per_second']):,.0f}",
                    *(f"{float(row[metric]):.2f}" for metric in ("p50_ms", "p95_ms", "p99_ms")),
                )
                for row in graph
            ),
        )
        for nodes, graph in groups.items()
    )
    largest = next(reversed(groups))
    baseline = groups[largest][0]
    return f"""    <section aria-labelledby="results">
      <h2 id="results">Results</h2>
      <p>Each row measures {int(baseline["requests"]):,} requests after {int(baseline["warmup_requests"]):,} warm-up requests.
        The runs used Java {escape(baseline["java_version"])}, {escape(baseline["os"])} {escape(baseline["architecture"])},
        {baseline["available_processors"]} logical processors and a {int(baseline["max_heap_bytes"]) / 2**30:g} GiB maximum heap.</p>
{render_chart(largest, groups[largest])}
{capacity}
      <div class="library-result-tables">
{tables}
      </div>
    </section>"""


def replace_block(html, marker, end_marker, content):
    start = f"    <!-- {marker} -->\n"
    end = f"    <!-- {end_marker} -->"
    before, remaining = html.split(start, 1)
    _, after = remaining.split(end, 1)
    return before + start + content + "\n" + end + after


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("site", type=Path, help="directory containing the library benchmark page")
    parser.add_argument("--collect", type=Path, nargs="+", help="replace site CSV with these run files")
    args = parser.parse_args()
    csv_path = args.site / "results.csv"
    if args.collect:
        loaded = [read_csv(path) for path in args.collect]
        fields = loaded[0][0]
        if any(header != fields for header, _ in loaded):
            raise ValueError("Run CSV schemas differ")
        groups = group_by_size([row for _, rows in loaded for row in rows])
        with csv_path.open("w", newline="", encoding="utf-8") as file:
            writer = csv.DictWriter(file, fieldnames=fields, lineterminator="\n")
            writer.writeheader()
            writer.writerows(row for graph in groups.values() for row in graph)
    else:
        _, rows = read_csv(csv_path)
        groups = group_by_size(rows)

    page = args.site / "index.html"
    html = replace_block(page.read_text(encoding="utf-8"), "Workload", "End workload", render_workload(groups))
    html = replace_block(html, "Results", "End results", render_results(groups))
    page.write_text(html, encoding="utf-8")


if __name__ == "__main__":
    main()
