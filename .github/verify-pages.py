"""Validate the site and data shipped in the GitHub Pages artifact."""

import csv
import gzip
import json
import sys
from collections import defaultdict
from hashlib import sha256
from pathlib import Path


PAIRS = {("HOPCROFT_KARP", 1), ("HUNGARIAN", 1), ("MIN_COST_MAX_FLOW", 1)}
MIP = {("SCIP", 3), ("CP_SAT", 3), ("HIGHS", 3)}
FLEETS = (800, 700, 600)
OPEN, MIDNIGHT, CLOSE = 28_800, 86_400, 115_200
INTAKE_END = 23 * 3600
LAST_SHIFT_START = 20 * 3600
SHIFT_DURATION = 7 * 3600
URGENT_READY_WAIT = 20 * 60


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_csv(path):
    with path.open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream))


def verify_benchmarks(directory):
    example = read_csv(directory / "example-benchmark.csv")
    require(len(example) == len(FLEETS) * len(PAIRS | MIP) and
            {(row["solver"], int(row["couriers"])) for row in example}
            == {(solver, fleet) for solver, _ in PAIRS | MIP for fleet in FLEETS},
            "Invalid Barcelona benchmark grid")
    require(all(int(row["orders"]) == 12_000 and 0 <= int(row["assigned"]) <= 12_000 and
                int(row["assigned"]) + int(row["pending"]) == 12_000 and float(row["solver_s"]) > 0
                for row in example), "Invalid Barcelona benchmark totals")

    html = (directory / "index.html").read_text(encoding="utf-8")
    for fragment in ("barcelona-benchmark", "benchmark-conclusion", *(f"fleet-{fleet}" for fleet in FLEETS),
                     *(f"fleet-{fleet}-title" for fleet in FLEETS)):
        require(f'id="{fragment}"' in html, f"Report is missing the {fragment} section")
    for fragment in ("fleet-sweep", "pairs", "mip", "controlled", "candidate-study", "service-study",
                     "comparison", "conclusion"):
        require(f'id="{fragment}"' not in html, f"Report includes the retired {fragment} study section")
    require("8,000 shifts" not in html and "120,000 orders" not in html,
            "Report includes fleet or order counts from the previous workload")
    filename = "example-benchmark.csv"
    require(f'href="{filename}"' in html, f"Report is missing the download for {filename}")
    digest = sha256((directory / filename).read_bytes()).hexdigest()
    require(f'name="benchmark-data-sha256" content="{digest}"' in html,
            "The rendered report is stale relative to its CSV download")


def verify_replay(path, solver, fleet, result):
    with gzip.open(path, "rt", encoding="utf-8") as file:
        data = json.load(file)
    require(data["version"] == 10 and data["dayStart"] == OPEN and data["duration"] == CLOSE,
            f"{path.name}: invalid 08:00 to 08:00 replay window")
    require(data["onTimeCost"] and not data["requireOnTime"], "45 minutes must be a delivery target")
    require(data["solver"] == solver and data["seed"] == "0" and len(data["couriers"]) == fleet and
            len(data["orders"]) == 12_000 and data["minRoundMillis"] == 0 and
            data["grouping"]["synergy"] == "MEASURED", f"{path.name}: wrong scenario")
    courier_by_id = {entry["id"]: entry for entry in data["couriers"]}
    order_by_id = {entry["id"]: entry for entry in data["orders"]}
    require(len(courier_by_id) == len(data["couriers"]), "Duplicate courier IDs")
    require(len(order_by_id) == len(data["orders"]), "Duplicate order IDs")
    require(all(OPEN <= order["appears"] < INTAKE_END for order in order_by_id.values()),
            "Order intake occurred outside 08:00 to 23:00")
    require(all(OPEN <= courier["start"] < MIDNIGHT and courier["start"] < courier["end"] <= CLOSE
                for courier in courier_by_id.values()), "Courier shift is outside the simulated day")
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
    require(int(result["assigned"]) == data["acceptedOrders"]
            and int(result["pending"]) == data["pendingOrders"]
            and abs(float(result["solver_s"]) - data["solverSeconds"]) < 0.000001,
            "The benchmark and replay must describe the same run")
    require(len(delivered) == data["acceptedOrders"]
            and len(order_by_id) == len(delivered) + data["pendingOrders"], "Replay totals disagree")
    final_handoff = max((route["finished"] for route in data["routes"]), default=OPEN)
    expected_end = max(MIDNIGHT, final_handoff) if data["pendingOrders"] == 0 else CLOSE
    require(all(courier["end"] == (expected_end if courier["start"] >= LAST_SHIFT_START
                                  else courier["start"] + SHIFT_DURATION)
                for courier in courier_by_id.values()), "Courier shifts ended at the wrong time")

    events = {MIDNIGHT}
    events.update(entry["start"] for entry in courier_by_id.values())
    events.update(entry["appears"] for entry in order_by_id.values())
    events.update(entry["ready"] for entry in order_by_id.values())
    events.update(route["finished"] for route in data["routes"]
                  if route["finished"] < courier_by_id[route["courier"]]["end"])
    starts_by_order = {order: route["started"] for route in data["routes"] for order in route["orders"]}
    events.update(urgent_at for order in order_by_id.values()
                  if (urgent_at := order["ready"] + URGENT_READY_WAIT)
                  <= starts_by_order.get(order["id"], CLOSE))
    references = []
    previous_at = -1
    previous_round = -1
    matched = False
    cells_in_round = set()
    for dispatch in data["dispatches"]:
        if isinstance(dispatch, list):
            at, round_id, worker, cell, _, _, _ = dispatch
            routes = ()
            urgent = False
        else:
            at, round_id, worker, cell, routes = (dispatch[key] for key in ("at", "round", "worker", "cell", "routes"))
            urgent = dispatch["status"] == "URGENT_ASSIGNED"
        require(cell in territory_cells.get(worker, ()),
                "Dispatch references a cell outside its territory")
        require(previous_at <= at < CLOSE and at in events, "Dispatch is out of order or has no trigger")
        if round_id != previous_round:
            require(round_id > previous_round, "Dispatch rounds are out of order")
            require(at != previous_at or matched, "A dispatch pass with no match was retried")
            cells_in_round.clear()
            matched = False
        if urgent:
            require(len(routes) == 1, "An urgent assignment must reference one route")
        else:
            require(cell not in cells_in_round, "Cell dispatched twice in one regular matching round")
            cells_in_round.add(cell)
        previous_at = at
        previous_round = round_id
        matched |= bool(routes)
        for index in routes:
            require(0 <= index < len(data["routes"])
                    and data["routes"][index]["started"] == at, "Invalid route reference")
            if urgent:
                orders = data["routes"][index]["orders"]
                require(len(orders) == 1 and order_by_id[orders[0]]["ready"] + URGENT_READY_WAIT <= at,
                        "An urgent route must serve one order past the urgency threshold")
            references.append(index)
    require(sorted(references) == list(range(len(data["routes"]))), "Dispatch route references are incomplete")


def main():
    site = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("build/site")
    for asset in ("index.html", "style.css", "site-nav.css", "api/index.html",
                  "benchmarks/replay/index.html", "benchmarks/replay/model.html",
                  "benchmarks/replay/barcelona.js", "benchmarks/replay/vendor/leaflet.js",
                  "benchmarks/replay/replay-format.js", "benchmarks/replay/replay-map.js",
                  "benchmarks/replay/replay-recording.js"):
        require((site / asset).is_file(), f"Missing Pages asset: {asset}")
    directory = site / "benchmarks"
    verify_benchmarks(directory)
    results = {(row["solver"], int(row["couriers"])): row
               for row in read_csv(directory / "example-benchmark.csv")}
    recordings = directory / "replay/recordings"
    expected = {f"{solver.lower().replace('_', '-')}-{fleet}.json.gz": (solver, fleet)
                for solver, fleet in results}
    require({path.name for path in recordings.glob("*.json.gz")} == expected.keys(),
            "The site must include exactly one recording for each benchmark run")
    for filename, (solver, fleet) in expected.items():
        verify_replay(recordings / filename, solver, fleet, results[solver, fleet])
    print(f"Verified Pages assets, matching benchmarks, and the {len(results)} simulation recordings")


if __name__ == "__main__":
    main()
