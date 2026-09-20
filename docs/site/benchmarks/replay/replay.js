"use strict";

const $ = (id) => document.getElementById(id);
const MODEL_SECONDS_PER_PLAYBACK_SECOND = 20;
const COLORS = { courier: "#1d62b6", order: "#cd7a08", claim: "#008476", conflict: "#c53066", zone: "#3979cb" };
const CITY_NAMES = { MADRID: "Madrid", BARCELONA: "Barcelona", VALENCIA: "Valencia",
  SEVILLA: "Sevilla", ZARAGOZA: "Zaragoza", BILBAO: "Bilbao" };

function formatTime(seconds) {
  const whole = Math.max(0, Math.floor(seconds));
  return `${String(Math.floor(whole / 60)).padStart(2, "0")}:${String(whole % 60).padStart(2, "0")}`;
}

function text(node, value) {
  if (node.textContent !== String(value)) node.textContent = value;
}

function statusAt(request, time) {
  if (time >= request.end) return request.status;
  if (request.solved && time >= request.solved) return "Claiming";
  if (request.built && time >= request.built) return "Solving";
  if (request.captured && time >= request.captured) return "Candidate graph";
  return time >= request.start ? "Looking up nodes" : "Scheduled";
}

function interpolate(from, to, elapsed, duration) {
  const fraction = Math.max(0, Math.min(1, duration > 0 ? elapsed / duration : 1));
  return from.map((value, dimension) => value + (to[dimension] - value) * fraction);
}

function deliveryPosition(claim, courier, order, time) {
  const elapsed = time - claim.at;
  if (elapsed < claim.approach) return interpolate(courier.position, order.pickup, elapsed, claim.approach);
  if (elapsed < claim.departure) return order.pickup;
  return interpolate(order.pickup, order.dropOff, elapsed - claim.departure, claim.arrival - claim.departure);
}

function startReplay(data) {
  if (data.version !== 1 || !data.requests.length || !data.cells.length) {
    throw new Error("Unrecognized or empty replay");
  }
  $("workspace").hidden = false;
  $("run-notes").hidden = false;
  $("load-status").hidden = true;
  const shapes = new Map(data.cells.map((cell) => [cell.id, cell]));
  const ordered = [...data.requests].sort((a, b) => a.start - b.start);
  const cityData = new Map();
  for (const cell of data.cells) {
    if (!cityData.has(cell.city)) {
      cityData.set(cell.city, { cells: [], requests: [], couriers: [], orders: [], claims: [] });
    }
    cityData.get(cell.city).cells.push(cell);
  }
  for (const request of ordered) {
    const city = cityData.get(request.city);
    city.requests.push(request);
    city.claims.push(...request.claims.map((claim) => ({ ...claim, request: request.id })));
  }
  for (const city of cityData.values()) city.claims.sort((a, b) => a.at - b.at);
  data.couriers.forEach((courier, id) => cityData.get(courier.city).couriers.push({ ...courier, id }));
  data.orders.forEach((order, id) => cityData.get(order.city).orders.push({ ...order, id }));
  for (const city of cityData.keys()) $("city").add(new Option(CITY_NAMES[city] || city, city));
  $("timeline").max = data.duration;
  text($("recording"), `${data.algorithm.replaceAll("_", " ")} · ${data.workers} workers · Capacity ${data.capacity} · ${data.couriers.length.toLocaleString()} couriers · H3 ${data.resolution} · Seed ${data.seed}`);

  const map = L.map("map", { maxZoom: 19, minZoom: 5, zoomControl: false, preferCanvas: true });
  L.control.zoom({ position: "topright" }).addTo(map);
  const resizeObserver = new ResizeObserver(() => map.invalidateSize({ debounceMoveend: true }));
  resizeObserver.observe($("map"));
  const tiles = L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxZoom: 19, maxNativeZoom: 19, referrerPolicy: "strict-origin-when-cross-origin",
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  }).addTo(map);
  const coverage = L.layerGroup().addTo(map);
  const nodes = L.layerGroup().addTo(map);
  const search = L.layerGroup().addTo(map);
  const routes = L.layerGroup().addTo(map);
  const routeLayers = new Map();
  for (const [pane, zIndex] of [["coverage", 410], ["nodes", 420], ["search", 430], ["routes", 440]]) {
    map.createPane(pane).style.zIndex = zIndex;
  }
  const state = { time: ordered[0].start, city: null, request: null, claim: null, playing: false, speed: 1 };
  let detailsKey = "";
  let markersKey = "";
  let searchKey = null;
  let frameAt = 0;
  let previousFrame = 0;
  let requestButtons = new Map();
  let cityBounds;

  function changeCity(cityId, fit = true) {
    state.city = cityId;
    $("city").value = cityId;
    const city = cityData.get(cityId);
    markersKey = "";
    detailsKey = "";
    cityBounds = L.latLngBounds(city.cells.flatMap((cell) => cell.boundary));
    coverage.clearLayers();
    for (const cell of city.cells) {
      L.polygon(cell.boundary, { pane: "coverage", color: "#5b81ad", weight: .65, opacity: .40,
        fillColor: "#b1cce3", fillOpacity: .07, interactive: false }).addTo(coverage);
    }
    requestButtons = new Map();
    const log = document.createDocumentFragment();
    const ticks = document.createDocumentFragment();
    for (const request of city.requests) {
      const row = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "log-row";
      button.dataset.request = request.id;
      const label = document.createElement("span");
      const title = document.createElement("strong");
      const summary = document.createElement("small");
      text(title, `Request ${request.id + 1} · Worker ${request.worker + 1}`);
      const accepted = request.claims.filter((claim) => claim.accepted).length;
      text(summary, `${accepted} accepted · ${request.claims.length - accepted} conflicts`);
      const time = document.createElement("time");
      text(time, formatTime(request.start));
      label.append(title, summary);
      button.append(label, time);
      button.addEventListener("click", () => selectRequest(request));
      row.append(button);
      log.append(row);
      requestButtons.set(request.id, button);
      const tick = document.createElement("i");
      tick.style.left = `${100 * request.start / data.duration}%`;
      ticks.append(tick);
    }
    $("requests").replaceChildren(log);
    $("ticks").replaceChildren(ticks);
    text($("log-count"), `${city.requests.length} in city`);
    if (fit) fitCity();
  }

  function fitCity() {
    map.stop();
    map.fitBounds(cityBounds, { padding: [22, 24], maxZoom: 14, animate: false });
  }

  function setPlaying(playing) {
    if (playing && state.time >= data.duration) seek(0);
    state.playing = playing;
    previousFrame = 0;
    text($("play"), playing ? "Ⅱ Pause" : "▶ Play");
    $("play").setAttribute("aria-label", playing ? "Pause playback" : "Play simulation");
  }

  function selectRequest(request) {
    setPlaying(false);
    if (state.city !== request.city) changeCity(request.city);
    state.request = request;
    state.claim = null;
    seek(request.end);
    const cell = shapes.get(request.cell);
    if (cell) map.fitBounds(L.latLngBounds(cell.boundary), { padding: [55, 55], maxZoom: 15 });
  }

  function selectClaim(request, claim, row) {
    setPlaying(false);
    state.request = request;
    const courier = data.couriers[claim.courier];
    const order = data.orders[claim.order];
    state.claim = claim;
    $("details").querySelectorAll(".match-row").forEach((button) => {
      button.setAttribute("aria-pressed", String(button === row || (row === null && Number(button.dataset.order) === claim.order)));
    });
    map.fitBounds(L.latLngBounds([courier.position, order.pickup, order.dropOff]),
      { padding: [45, 50], maxZoom: 16 });
    render();
  }

  function seek(time) {
    state.time = Math.max(0, Math.min(time, data.duration));
    render();
  }

  function drawNodes(city, claims) {
    const key = `${state.city}:${claims.length}`;
    if (markersKey === key) return;
    markersKey = key;
    nodes.clearLayers();
    const takenOrders = new Set();
    const assigned = new Map();
    for (const claim of claims) {
      takenOrders.add(claim.order);
      assigned.set(claim.courier, (assigned.get(claim.courier) || 0) + 1);
    }
    for (const courier of city.couriers) {
      if ((assigned.get(courier.id) || 0) >= data.capacity) continue;
      L.circleMarker(courier.position, { pane: "nodes", radius: 3, weight: 1, color: "#fff",
        fillColor: COLORS.courier, fillOpacity: .7 })
        .bindTooltip(`Courier ${courier.id} · ${courier.vehicle.replaceAll("_", " ").toLowerCase()}`)
        .addTo(nodes);
    }
    for (const order of city.orders) {
      if (takenOrders.has(order.id)) continue;
      L.circleMarker(order.pickup, { pane: "nodes", radius: 3, weight: 1, color: "#fff",
        fillColor: COLORS.order, fillOpacity: .73 })
        .bindTooltip(`Order ${order.id} pickup · Prep ${order.readyIn} s`).addTo(nodes);
    }
  }

  function drawSearch(request) {
    const key = request?.id ?? null;
    if (searchKey === key) return;
    searchKey = key;
    search.clearLayers();
    if (!request) return;
    for (const id of request.ring) {
      const cell = shapes.get(id);
      const center = id === request.cell;
      L.polygon(cell.boundary, { pane: "search", color: center ? "#174a9d" : COLORS.zone, weight: center ? 3 : 1.4,
        fillColor: COLORS.zone, opacity: .93, fillOpacity: center ? .28 : .13, interactive: false })
        .addTo(search);
    }
  }

  function createRoute(requestId, claim, focus) {
    const courier = data.couriers[claim.courier];
    const order = data.orders[claim.order];
    const color = claim.accepted ? COLORS.claim : COLORS.conflict;
    const tooltip = `Order ${claim.order} · Courier ${claim.courier} · ${claim.accepted ? "Accepted" : "Conflict"} · ETA ${formatTime(claim.eta)}`;
    const group = L.layerGroup().addTo(routes);
    const inspect = () => {
      const request = data.requests[requestId];
      const recorded = request.claims.find((item) => item.courier === claim.courier && item.order === claim.order);
      if (recorded) selectClaim(request, recorded, null);
    };
    L.polyline([courier.position, order.pickup], { pane: "routes", color, weight: focus ? 4 : 2,
      opacity: focus ? .97 : .50, dashArray: "5 7" }).bindTooltip(tooltip).on("click", inspect).addTo(group);
    if (!claim.accepted) return { group, focus };
    L.polyline([order.pickup, order.dropOff], { pane: "routes", color, weight: focus ? 4 : 2,
      opacity: focus ? .93 : .58 }).bindTooltip(tooltip).on("click", inspect).addTo(group);
    L.circleMarker(order.dropOff, { pane: "routes", radius: focus ? 5 : 3, weight: 2, color, fillOpacity: .7 })
      .bindTooltip(`Drop-off · Order ${claim.order}`).on("click", inspect).addTo(group);
    const marker = L.circleMarker(courier.position, { pane: "routes", radius: focus ? 7 : 5,
      color: "white", weight: 2, fillColor: color, fillOpacity: 1 }).bindTooltip(tooltip).on("click", inspect);
    return { group, focus, marker, courier, order };
  }

  function drawRoutes(accepted, request) {
    const desired = new Map();
    const add = (requestId, claim, focus) => {
      desired.set(`${requestId}:${claim.courier}:${claim.order}`, { requestId, claim, focus });
    };
    for (const claim of accepted.filter((claim) => state.time - claim.at <= claim.eta).slice(-32)) {
      add(claim.request, claim, false);
    }
    for (const claim of request?.claims || []) {
      if (claim.at <= state.time) add(request.id, claim, state.claim === null || state.claim === claim);
    }
    for (const [key, layer] of routeLayers) {
      if (!desired.has(key)) {
        routes.removeLayer(layer.group);
        routeLayers.delete(key);
      }
    }
    for (const [key, { requestId, claim, focus }] of desired) {
      let layer = routeLayers.get(key);
      if (!layer || layer.focus !== focus) {
        if (layer) routes.removeLayer(layer.group);
        layer = createRoute(requestId, claim, focus);
        routeLayers.set(key, layer);
      }
      if (!layer.marker) continue;
      if (state.time - claim.at <= claim.eta) {
        layer.marker.setLatLng(deliveryPosition(claim, layer.courier, layer.order, state.time));
        if (!layer.group.hasLayer(layer.marker)) layer.marker.addTo(layer.group);
      } else {
        layer.group.removeLayer(layer.marker);
      }
    }
  }

  function drawDetails(request) {
    const target = $("details");
    const claims = request?.claims.filter((claim) => claim.at <= state.time) || [];
    const key = request ? `${request.id}:${statusAt(request, state.time)}:${claims.length}` : "empty";
    if (detailsKey === key) return;
    detailsKey = key;
    target.replaceChildren();
    if (!request) {
      const message = document.createElement("p");
      text(message, "No request in this city has started. Select one in the log to jump to it.");
      target.append(message);
      return;
    }
    const title = document.createElement("div");
    title.className = "request-title";
    text(title, `Request ${request.id + 1} · Worker ${request.worker + 1}`);
    const status = document.createElement("p");
    const done = request.solved > 0 && state.time >= request.solved;
    const duration = done ? ` · solver ${request.runtimeMs.toFixed(2)} ms` : "";
    text(status, `${formatTime(request.start)} · ${statusAt(request, state.time)}${duration}`);
    const metrics = document.createElement("div");
    metrics.className = "metric-line";
    const available = state.time >= request.lookup;
    text(metrics, available ? `${request.courierCount} couriers · ${request.orderCount} pickups${request.built && state.time >= request.built ? ` · ${request.edges} edges` : ""}` : "");
    target.append(title, status, metrics);
    if (!claims.length) return;
    const list = document.createElement("ul");
    list.className = "matches";
    for (const claim of claims) {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "match-row";
      button.dataset.order = claim.order;
      button.setAttribute("aria-pressed", String(state.claim === claim));
      const label = document.createElement("span");
      const detail = document.createElement("small");
      const outcome = document.createElement("strong");
      text(label, `C${claim.courier} → O${claim.order} `);
      text(detail, `ETA ${formatTime(claim.eta)}`);
      label.append(detail);
      outcome.className = claim.accepted ? "accepted" : "conflict";
      text(outcome, claim.accepted ? "Accepted" : "Conflict");
      button.append(label, outcome);
      button.addEventListener("click", () => selectClaim(request, claim, button));
      item.append(button);
      list.append(item);
    }
    target.append(list);
  }

  function render() {
    const globalRequest = ordered.findLast((request) => request.start <= state.time);
    if ($("follow").checked && state.playing && globalRequest && globalRequest.city !== state.city) {
      state.request = null;
      state.claim = null;
      changeCity(globalRequest.city);
    }
    const city = cityData.get(state.city);
    const latest = city.requests.findLast((request) => request.start <= state.time);
    const selected = state.request || latest;
    const attempts = city.claims.filter((claim) => claim.at <= state.time);
    const accepted = attempts.filter((claim) => claim.accepted);
    text($("request-count"), city.requests.filter((request) => request.start <= state.time).length);
    text($("claim-count"), accepted.length);
    text($("conflict-count"), attempts.length - accepted.length);
    text($("clock"), `${formatTime(state.time)} / ${formatTime(data.duration)}`);
    text($("phase"), state.time <= data.dispatchEnd ? "Dispatch window" : "Delivery ETA projection");
    $("timeline").value = state.time;
    $("timeline").setAttribute("aria-valuetext", formatTime(state.time));
    for (const [id, button] of requestButtons) {
      button.setAttribute("aria-pressed", String(id === selected?.id));
    }
    drawNodes(city, accepted);
    drawSearch(selected);
    drawRoutes(accepted, selected);
    drawDetails(selected);
  }

  function step(direction) {
    const requests = cityData.get(state.city).requests;
    const current = state.request || requests.findLast((request) => request.start <= state.time);
    const index = requests.indexOf(current);
    const target = requests[index < 0 ? 0 : Math.max(0, Math.min(requests.length - 1, index + direction))];
    if (target) selectRequest(target);
  }

  function animate(frame) {
    if (state.playing) {
      if (previousFrame) {
        state.time = Math.min(data.duration,
          state.time + (frame - previousFrame) / 1000 * MODEL_SECONDS_PER_PLAYBACK_SECOND * state.speed);
      }
      previousFrame = frame;
      if (frame - frameAt >= 65 || state.time >= data.duration) {
        render();
        frameAt = frame;
      }
      if (state.time >= data.duration) setPlaying(false);
    }
    requestAnimationFrame(animate);
  }

  $("play").addEventListener("click", () => {
    if (!state.playing) {
      state.request = null;
      state.claim = null;
    }
    setPlaying(!state.playing);
  });
  $("previous").addEventListener("click", () => step(-1));
  $("next").addEventListener("click", () => step(1));
  $("restart").addEventListener("click", () => {
    setPlaying(false);
    state.request = null;
    state.claim = null;
    seek(0);
  });
  $("timeline").addEventListener("input", (event) => {
    setPlaying(false);
    state.request = null;
    state.claim = null;
    seek(Number(event.target.value));
  });
  $("speed").addEventListener("change", (event) => { state.speed = Number(event.target.value); });
  $("fit-city").addEventListener("click", fitCity);
  $("city").addEventListener("change", (event) => {
    $("follow").checked = false;
    state.request = null;
    state.claim = null;
    changeCity(event.target.value);
    render();
  });
  $("basemap").addEventListener("change", (event) => {
    if (event.target.checked) tiles.addTo(map);
    else map.removeLayer(tiles);
  });
  $("fullscreen").disabled = !document.fullscreenEnabled;
  $("fullscreen").addEventListener("click", () => {
    const change = document.fullscreenElement ? document.exitFullscreen() : $("map-panel").requestFullscreen();
    change.catch(() => { $("fullscreen").disabled = true; });
  });
  document.addEventListener("fullscreenchange", () => {
    map.invalidateSize();
    text($("fullscreen"), document.fullscreenElement ? "Exit full screen" : "Full screen");
  });
  document.addEventListener("keydown", (event) => {
    if (event.target !== document.body || event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.key === " ") {
      event.preventDefault();
      $("play").click();
    } else if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
      event.preventDefault();
      step(event.key === "ArrowLeft" ? -1 : 1);
    }
  });

  changeCity(ordered[0].city);
  render();
  requestAnimationFrame(animate);
}

fetch("replay.json")
  .then((response) => {
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    return response.json();
  })
  .then(startReplay)
  .catch((error) => {
    $("workspace").hidden = true;
    $("run-notes").hidden = true;
    $("load-status").hidden = false;
    text($("load-status"), "Could not load the recording. Serve the documentation directory over HTTP and reload.");
    console.error(error);
  });
