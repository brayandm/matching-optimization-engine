"""Validate the site and data shipped in the GitHub Pages artifact."""

import csv
import json
import sys
from collections import defaultdict
from hashlib import sha256
from pathlib import Path


PAIRS = {("HOPCROFT_KARP", 1), ("HUNGARIAN", 1), ("MIN_COST_MAX_FLOW", 1)}
MIP = {("SCIP", 3), ("CP_SAT", 3), ("HIGHS", 3)}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_csv(path):
    with path.open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream))


def validate_group(rows, expected, label):
    configurations = {(row["solver"], int(row["max_orders_per_route"])) for row in rows}
    require(len(rows) == len(expected) and configurations == expected, f"{label}: invalid solver grid")
    for row in rows:
        count = int(row["orders"])
        completed = int(row["completed"])
        hours = int(row["total_courier_s"])
        require(count > 0 and completed == count, f"{label}: incomplete deliveries")
        require(0 <= int(row["completed_by_midnight"]) <= completed, f"{label}: invalid midnight count")
        require(hours == int(row["delivery_route_s"]) + int(row["reserve_return_s"]),
                f"{label}: inconsistent courier time")
        require(abs(hours / int(row["cells"]) - float(row["cell_mean_cost_s"])) < 0.000001,
                f"{label}: inconsistent per-cell cost")
        require(abs(hours / count - float(row["order_mean_cost_s"])) < 0.000001,
                f"{label}: inconsistent per-order cost")
        placed = [float(row[f"delivery_{p}_s"]) for p in ("p50", "p95", "p99")]
        ready = [float(row[f"ready_delivery_{p}_s"]) for p in ("p50", "p95", "p99")]
        require(all(0 <= values[0] <= values[1] <= values[2] for values in (placed, ready)),
                f"{label}: invalid delivery percentiles")
        require(all(a >= b for a, b in zip(placed, ready)),
                f"{label}: readiness percentile exceeds placement percentile")


def workload_signature(row):
    fields = ("orders", "couriers", "reserve_couriers", "workers", "cells",
              "round_ms", "seed", "workload_sha256")
    return tuple(row[field] for field in fields)


def verify_benchmarks(directory):
    pairs = read_csv(directory / "scale-pairs.csv")
    mip = read_csv(directory / "scale-mip.csv")
    validate_group(pairs, PAIRS, "pairs")
    validate_group(mip, MIP, "MIP")
    require(len({workload_signature(row) for row in pairs + mip}) == 1, "Full-scale workloads differ")

    study = []
    for repeat in range(1, 4):
        rows = read_csv(directory / f"study-{repeat}.csv")
        validate_group(rows, PAIRS | MIP | {("CP_SAT", 1)}, f"study {repeat}")
        require(all(int(row["replicate"]) == repeat for row in rows), "Mismatched replicate ID")
        study.extend(rows)
    require(len({workload_signature(row) for row in study}) == 1, "Controlled workloads differ")

    candidates = read_csv(directory / "candidate-coverage.csv")
    require({(row["geometry"], int(row["orders_per_batch"])) for row in candidates}
            == {(shape, size) for shape in ("shared", "spread") for size in range(2, 13, 2)}
            and len(candidates) == 12, "Invalid candidate experiment grid")
    for row in candidates:
        batches = int(row["batches"])
        require(0 <= int(row["covered_with_cap"]) <= int(row["covered_without_cap"])
                <= int(row["orders_per_batch"]) * batches
                and 0 <= int(row["batches_losing_coverage"]) <= batches,
                "Invalid candidate coverage totals")

    service = read_csv(directory / "service-study.csv")
    require(len(service) == 12 and
            {(int(row["couriers"]), row["solver"], row["policy"]) for row in service}
            == {(fleet, solver, policy) for fleet in (5000, 6500, 8000)
                for solver in ("MIN_COST_MAX_FLOW", "CP_SAT") for policy in ("baseline", "eta")},
            "Invalid service experiment grid")
    require(len({row["orders_sha256"] for row in service}) == 1, "Service order inputs differ")
    for fleet in (5000, 6500, 8000):
        rows = [row for row in service if int(row["couriers"]) == fleet]
        require(len({(row["fleet_sha256"], row["scheduled_s"]) for row in rows}) == 1,
                f"Service shift inputs differ for {fleet} couriers")
    for row in service:
        orders = int(row["orders"])
        require(orders == 120_000 and int(row["completed"]) == orders and
                0 <= int(row["within_45"]) <= orders and 0 <= int(row["after_midnight"]) <= orders,
                "Invalid service completion totals")
        placed = [int(row[f"placed_{p}_s"]) for p in ("p50", "p95", "p99")]
        ready = [int(row[f"ready_{p}_s"]) for p in ("p50", "p95", "p99")]
        require(placed == sorted(placed) and ready == sorted(ready) and
                all(a >= b >= 0 for a, b in zip(placed, ready)), "Invalid service percentiles")
        require((int(row["within_45"]) * 100 >= 95 * orders) == (placed[1] <= 2700),
                "Service P95 disagrees with the on-time total")

    fleet_files = []
    for fleet in (6000, 7000, 8000):
        names = [f"fleet-sweep/{fleet}/{suite}.csv" for suite in ("pairs", "mip")]
        fleet_pairs, fleet_mip = (read_csv(directory / name) for name in names)
        validate_group(fleet_pairs, PAIRS, f"fleet {fleet} pairs")
        validate_group(fleet_mip, MIP, f"fleet {fleet} MIP")
        rows = fleet_pairs + fleet_mip
        require(all(int(row["orders"]) == 120_000 and int(row["couriers"]) == fleet for row in rows)
                and len({workload_signature(row) for row in rows}) == 1,
                f"Invalid or mismatched workload for fleet {fleet}")
        fleet_files.extend(names)

    html = (directory / "index.html").read_text(encoding="utf-8")
    for fragment in ("fleet-sweep", "fleet-6000", "fleet-7000", "fleet-8000", "pairs", "mip", "controlled", "candidate-study", "service-study", "comparison", "conclusion"):
        require(f'id="{fragment}"' in html, f"Report is missing the {fragment} section")
    digest = sha256()
    for name in ("scale-pairs.csv", "scale-mip.csv", "study-1.csv", "study-2.csv",
                 "study-3.csv", "candidate-coverage.csv", "service-study.csv", *fleet_files):
        require(f'href="{name}"' in html, f"Report is missing the download for {name}")
        digest.update((directory / name).read_bytes())
    require(f'name="benchmark-data-sha256" content="{digest.hexdigest()}"' in html,
            "The rendered report is stale relative to its CSV downloads")


def verify_replay(path):
    data = json.loads(path.read_text(encoding="utf-8"))
    require(data["version"] == 8, "Replay schema is incompatible with the viewer")
    courier_by_id = {entry["id"]: entry for entry in data["couriers"]}
    order_by_id = {entry["id"]: entry for entry in data["orders"]}
    require(len(courier_by_id) == len(data["couriers"]), "Duplicate courier IDs")
    require(len(order_by_id) == len(data["orders"]), "Duplicate order IDs")
    territory_cells = {entry["id"]: set(entry["children"]) for entry in data["territories"]}
    cell_ids = {entry["id"] for entry in data["cells"]}
    require(all(len(entry["children"]) == 7 and set(entry["children"]) <= cell_ids
                for entry in data["territories"]), "A territory references invalid cells")

    delivered = set()
    routes_by_courier = defaultdict(list)
    for route in data["routes"]:
        courier = courier_by_id[route["courier"]]
        start, finish = route["started"], route["finished"]
        require(courier["start"] <= start < courier["end"], "Route starts outside courier shift")
        require(start < finish <= data["duration"], "Route has an invalid time interval")
        routes_by_courier[route["courier"]].append((start, finish))
        budget = set(route["orders"])
        require(len(budget) == len(route["orders"]) and 1 <= len(budget) <= data["maxOrders"],
                "Route has an invalid order count")
        picked = set()
        dropped = set()
        previous = start
        for stop in route["stops"]:
            order_id = stop["order"]
            order = order_by_id[order_id]
            require(order_id in budget and order["appears"] <= start,
                    "Route contains an unknown or not-yet-arrived order")
            require(previous <= stop["arrival"] <= stop["departure"], "Stop timestamps go backward")
            previous = stop["departure"]
            if stop["kind"] == "PICKUP":
                expected = max(stop["arrival"], order["ready"]) + 35
                require(order_id not in picked and abs(stop["departure"] - expected) < 0.000001,
                        "Pickup was repeated or left before preparation")
                picked.add(order_id)
            else:
                require(stop["kind"] == "DROP_OFF" and order_id in picked
                        and order_id not in dropped and order_id not in delivered
                        and abs(stop["departure"] - stop["arrival"] - 45) < 0.000001,
                        "Drop-off is missing a pickup or was repeated")
                dropped.add(order_id)
                delivered.add(order_id)
        require(picked == dropped == budget and previous == finish, "Route did not complete as recorded")

    for intervals in routes_by_courier.values():
        intervals.sort()
        require(all(first[1] <= second[0] for first, second in zip(intervals, intervals[1:])),
                "Courier routes overlap")
    require(len(delivered) == data["acceptedOrders"]
            and len(order_by_id) == len(delivered) + data["pendingOrders"], "Replay totals disagree")

    references = []
    previous_at = -1
    workers_at_time = set()
    for dispatch in data["dispatches"]:
        worker = dispatch["worker"]
        at = dispatch["at"]
        require(dispatch["cell"] in territory_cells.get(worker, ()),
                "Dispatch references a cell outside its worker zone")
        require(previous_at <= at < 86_400, "Dispatch timestamps are out of order or past midnight")
        if at != previous_at:
            workers_at_time.clear()
        require(worker not in workers_at_time, "Worker dispatched twice in one round")
        workers_at_time.add(worker)
        previous_at = at
        for index in dispatch["routes"]:
            require(0 <= index < len(data["routes"])
                    and data["routes"][index]["started"] == dispatch["at"], "Invalid route reference")
            references.append(index)
    require(sorted(references) == list(range(len(data["routes"]))), "Dispatch route references are incomplete")


def main():
    site = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("build/site")
    for asset in ("index.html", "style.css", "site-nav.css", "api/index.html",
                  "benchmarks/replay/index.html", "benchmarks/replay/model.html",
                  "benchmarks/replay/barcelona.js", "benchmarks/replay/vendor/leaflet.js"):
        require((site / asset).is_file(), f"Missing Pages asset: {asset}")
    verify_benchmarks(site / "benchmarks")
    verify_replay(site / "benchmarks/replay/barcelona.json")
    print("Verified Pages assets, matching benchmarks, and Barcelona replay")


if __name__ == "__main__":
    main()
