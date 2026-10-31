"use strict";

const $ = (id) => document.getElementById(id);
const CELL_COLOR = "#225eaa";
const ROUTE_COLORS = [
  "#154d9c", "#086c62", "#653aa3", "#962d5a", "#9a4612",
  "#17627c", "#4c641d", "#a1323b", "#4949a0", "#68502d",
];
const ASSIGNMENT_HOLD_MS = 2000;
const ASSIGNMENT_FADE_MS = 2000;
const ASSIGNMENT_PREVIEW_SECONDS = 14;
const ACTIVE_TRAIL_OPACITY = .16;
const ACTIVE_TRAIL_WIDTH = 1;
// Match the chevron in .direction-icon, centered on its route segment.
const arrowOutline = new Path2D("M -7.48 -10 L 4 0 -7.48 10 -10 5.6 -4.12 0 -10 -5.6 Z");
const arrowFill = new Path2D("M -7.34 -8.6 L 2.46 0 -7.34 8.6 -8.74 5.8 -2.58 0 -8.74 -5.8 Z");
// Visual grid fitted to the directions of Gran Via and Carrer de Tarragona.
const STREET_GRID_ANGLE = Math.PI / 4;
const STREET_GRID_COS = Math.cos(STREET_GRID_ANGLE);
const STREET_GRID_SIN = Math.sin(STREET_GRID_ANGLE);

function routeColor(id) {
  // Mix the route ID so consecutive assignments don't follow the palette order.
  const hash = Math.imul(id + 1, 0x9e3779b1);
  return ROUTE_COLORS[((hash ^ (hash >>> 16)) >>> 0) % ROUTE_COLORS.length];
}
const CITY_COLOR = "#396283";
const formatDuration = new Intl.NumberFormat("en", {maximumFractionDigits: 1});
const formatNumber = new Intl.NumberFormat("en");
const latLng = ({lat, lng}) => [lat, lng];

function setText(node, value) {
  if (node.textContent !== String(value)) node.textContent = value;
}

function clock(seconds, showTenths = false) {
  const hour = String(Math.floor(seconds / 3600) % 24).padStart(2, "0");
  const minute = String(Math.floor(seconds / 60) % 60).padStart(2, "0");
  const second = String(Math.floor(seconds) % 60).padStart(2, "0");
  const tenth = showTenths ? `.${Math.floor(seconds * 10) % 10}` : "";
  return `${hour}:${minute}:${second}${tenth}${seconds >= 86400 ? " +1d" : ""}`;
}

function unitPosition(route, now) {
  let previous = route.origin;
  let departure = route.started;
  for (const stop of route.stops) {
    if (now < stop.arrival) {
      const elapsed = Math.max(0, now - departure);
      return alongLeg(previous, stop.point, elapsed / Math.max(1, stop.arrival - departure));
    }
    if (now < stop.departure) return stop.point;
    previous = stop.point;
    departure = stop.departure;
  }
  return previous;
}

function legBend(from, to) {
  const east = (to.lng - from.lng) * 83600;
  const north = (to.lat - from.lat) * 111320;
  const first = STREET_GRID_COS * east + STREET_GRID_SIN * north;
  const second = STREET_GRID_COS * north - STREET_GRID_SIN * east;
  const bend = {
    lat: from.lat + STREET_GRID_SIN * first / 111320,
    lng: from.lng + STREET_GRID_COS * first / 83600,
  };
  return { bend, split: Math.abs(first) / (Math.abs(first) + Math.abs(second) || 1) };
}

function alongLeg(from, to, fraction) {
  const { bend, split } = legBend(from, to);
  const a = fraction < split ? from : bend;
  const b = fraction < split ? bend : to;
  const part = fraction < split ? fraction / split : (fraction - split) / (1 - split || 1);
  return { lat: a.lat + (b.lat - a.lat) * part, lng: a.lng + (b.lng - a.lng) * part };
}

function lastAt(items, second, field) {
  let lo = 0, hi = items.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (items[mid][field] <= second) lo = mid + 1;
    else hi = mid;
  }
  return lo - 1;
}

function durationLabel(seconds) {
  const rounded = Math.round(seconds * 10) / 10;
  const hours = Math.floor(rounded / 3600);
  const minutes = Math.floor(rounded / 60) % 60;
  const remainder = Math.round((rounded % 60) * 10) / 10;
  const secondsLabel = `${formatDuration.format(remainder)} s`;
  if (hours) return `${hours} h ${minutes} min ${secondsLabel}`;
  if (minutes) return `${minutes} min ${secondsLabel}`;
  return secondsLabel;
}

function orderTimings(events, count) {
  if (count === 0) return ["0", "—", "—", "—", "—", "—"];
  const seconds = events.slice(0, count).map((event) => event.seconds).sort((a, b) => a - b);
  const mean = seconds.reduce((sum, value) => sum + value, 0) / count;
  const percentile = (fraction) => seconds[Math.ceil(fraction * count) - 1];
  return [formatNumber.format(count), ...[mean, percentile(.5), percentile(.95), percentile(.99),
    seconds[count - 1]].map(durationLabel)];
}

function createMap() {
  const map = L.map("map", { preferCanvas: true, minZoom: 9, maxZoom: 19, zoomSnap: .25, zoomControl: false, trackResize: false });
  L.control.zoom({ position: "topright" }).addTo(map);
  $("basemap-status").hidden = true;
  const tiles = L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxNativeZoom: 19, maxZoom: 19, referrerPolicy: "strict-origin-when-cross-origin",
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  });
  let tilesLoaded = 0;
  tiles.on("loading", () => { tilesLoaded = 0; });
  tiles.on("tileload", () => {
    tilesLoaded++;
    $("basemap-status").hidden = true;
  });
  tiles.on("load", () => {
    $("basemap-status").hidden = tilesLoaded > 0 || !$("basemap").checked;
  });
  if ($("basemap").checked) tiles.addTo(map);
  return { map, tiles };
}

function startDay(data, signal) {
  const workerCount = data.territories.length;
  const grouped = Boolean(data.grouping);
  const { map, tiles } = createMap();
  const listen = (element, type, callback, options) =>
    element.addEventListener(type, callback, { ...options, signal });
  let animationFrame;
  const resizeObserver = new ResizeObserver(() => {
    map.invalidateSize({ pan: false, debounceMoveend: true });
  });
  signal.addEventListener("abort", () => {
    cancelAnimationFrame(animationFrame);
    resizeObserver.disconnect();
    map.off("moveend", onMoveEnd);
    map.remove();
  }, { once: true });
  $("territory").length = 1;
  $("territory").value = "all";
  $("territory").closest("label").hidden = grouped;
  $("workers").replaceChildren();
  const RouteArrow = L.Marker.extend({
    update() {
      L.Marker.prototype.update.call(this);
      const arrow = this.getElement()?.firstElementChild;
      if (!arrow) return this;

      // Leaflet rounds the line vertices and marker anchor separately at each zoom.
      const [from, to] = this.options.segment.map((point) => map.latLngToLayerPoint(point));
      const midpoint = from.add(to).divideBy(2);
      const offset = midpoint.subtract(map.latLngToLayerPoint(this.getLatLng()));
      arrow.style.setProperty("--arrow-x", `${offset.x}px`);
      arrow.style.setProperty("--arrow-y", `${offset.y}px`);
      arrow.style.setProperty("--angle", `${Math.atan2(to.y - from.y, to.x - from.x)}rad`);
      return this;
    },
  });
  for (const [pane, z] of [
    ["cells", 420], ["assignments", 425],
    ["points", 430], ["assignment-details", 435], ["journeys", 440], ["journey-arrows", 442],
    ["selected-courier", 445], ["journey-stops", 450],
  ]) {
    map.createPane(pane).style.zIndex = z;
  }
  // Leaflet keeps its canvas elements mounted even after the visible paths are removed.
  for (const pane of ["assignments", "assignment-details", "journeys", "journey-arrows", "selected-courier"]) {
    map.getPane(pane).style.pointerEvents = "none";
  }
  const cellRenderer = L.svg({ pane: "cells" });
  // Draw faint trails separately so they don't need repainting on every fade frame.
  const assignmentCanvases = ["assignments", "assignments", "assignment-details"].map((pane) =>
    L.DomUtil.create("canvas", "leaflet-zoom-hide", map.getPane(pane)));
  const assignmentContexts = assignmentCanvases.map(canvas => canvas.getContext("2d"));
  const routeTraces = new Map();
  const arrowSprites = new Map();
  const stopSprites = new Map();
  let assignmentView = null;
  let assignmentsDirty = true;
  let trailsDirty = true;
  let nextTrailFinish = Infinity;
  const pointLayers = L.layerGroup().addTo(map);
  const selectedLayers = L.layerGroup().addTo(map);
  const selectedCourier = L.circleMarker([0, 0], {
    pane: "selected-courier", radius: 9, weight: 3, color: "white",
    fillColor: "#fbbf24", fillOpacity: 1, interactive: false,
  });
  const cells = new Map(data.cells.map((cell) => [cell.id, cell]));
  const workerBounds = new Map();
  const buttons = new Map();
  const perWorker = Array.from({length: workerCount}, () => []);
  const cityDispatches = [];
  const pickupCells = new Map();
  const perCourier = Array.from({length: data.couriers.length}, () => []);
  const assignment = new Map();
  const pickedUpAt = new Map();
  const deliveredAt = new Map();
  const timingMetrics = ["assigned", "ready-to-assigned", "delivered"];
  const timings = Array.from({length: workerCount + 1}, () =>
    Object.fromEntries(timingMetrics.map((metric) => [metric, []])));
  const allTimings = timings.at(-1);
  function addTiming(metric, id, at, seconds) {
    const order = data.orders[id];
    const event = { at, seconds };
    allTimings[metric].push(event);
    timings[order.zone][metric].push(event);
  }
  const routeZones = data.routes.map((route) => data.orders[route.orders[0]].zone);
  for (const entry of data.dispatches) {
    let dispatch = entry;
    if (Array.isArray(entry)) {
      const [at, , worker, cell, , expandedOrders, outerRingOrders] = entry;
      dispatch = { at, worker, cell, expandedOrders, outerRingOrders, status: "NO_NEARBY_COURIER" };
    }
    if (grouped) cityDispatches.push(dispatch);
    else perWorker[dispatch.worker].push(dispatch);
  }
  data.routes.forEach((route, id) => {
    perCourier[route.courier].push(route);
    for (const order of route.orders) {
      assignment.set(order, route);
      const {appears, ready} = data.orders[order];
      addTiming("assigned", order, route.started, route.started - appears);
      const at = Math.max(route.started, ready);
      addTiming("ready-to-assigned", order, at, at - ready);
    }
    for (const stop of route.stops) {
      if (stop.kind === "PICKUP") {
        pickedUpAt.set(stop.order, stop.departure);
        continue;
      }
      deliveredAt.set(stop.order, stop.departure);
      addTiming("delivered", stop.order, stop.departure, stop.departure - data.orders[stop.order].appears);
    }
  });

  for (const scope of timings) {
    for (const metric of timingMetrics) scope[metric].sort((a, b) => a.at - b.at);
  }

  const dayStart = data.dayStart ?? 0;
  const lastHandoff = data.routes.reduce((last, route) => Math.max(last, route.finished), 86400);
  const state = { time: dayStart || 13 * 3600, territory: null, route: null, speed: Number($("speed").value), playing: false };
  let lastAssignment = -1;
  let markers = new Map();
  let selectedFrame = "";
  let logKey = "";
  let timingKey = "";
  const timingCells = Object.fromEntries(timingMetrics.map((metric) =>
    [metric, document.querySelectorAll(`[data-timing="${metric}"]`)]));
  let frame = 0;
  let drawn = 0;
  const allBounds = L.latLngBounds([]);
  for (const territory of data.territories) {
    const bounds = L.latLngBounds([]);
    for (const id of territory.children) {
      const child = L.polygon(cells.get(id).boundary.map(latLng), {
        renderer: cellRenderer, color: CELL_COLOR, weight: 1, opacity: .58,
        fillColor: CELL_COLOR, fillOpacity: .12, interactive: false,
      }).addTo(map);
      // Orders store numeric cell IDs, while territory children use the same IDs in hexadecimal.
      pickupCells.set(Number.parseInt(id, 16), child);
      bounds.extend(child.getBounds());
    }
    workerBounds.set(territory.id, bounds);
    allBounds.extend(bounds);
    if (grouped) continue;
    $("territory").add(new Option(`Worker ${territory.id + 1} · ${territory.name}`, territory.id));

    const item = document.createElement("li");
    const button = document.createElement("button");
    button.type = "button";
    button.className = "worker-button";
    button.style.setProperty("--territory", CELL_COLOR);
    const title = document.createElement("strong");
    const detail = document.createElement("small");
    setText(title, territory.name);
    button.append(title, detail);
    button.addEventListener("click", () => selectTerritory(territory.id));
    item.append(button);
    $("workers").append(item);
    buttons.set(territory.id, { button, detail });
  }

  if (grouped) {
    setText($("fit-city"), "Fit city");
    setText($("dispatch-title"), "City dispatch");
  } else {
    setText($("dispatch-title"), "Dispatch workers");
  }

  function fit() {
    const bounds = state.territory === null ? allBounds : workerBounds.get(state.territory);
    map.fitBounds(bounds, { padding: [24, 24], maxZoom: 15, animate: false });
  }

  function selectTerritory(id) {
    state.territory = id;
    state.route = null;
    $("territory").value = id === null ? "all" : String(id);
    fit();
    render();
  }

  function selectedTerritory(zone) {
    return state.territory === null || state.territory === zone;
  }

  function syncMarker(next, key, point, style, tooltip, onClick) {
    let marker = markers.get(key);
    if (!marker) {
      marker = L.circleMarker(latLng(point), {
        pane: "points", radius: 5, weight: 1.4, color: "white", fillOpacity: 1, ...style,
      }).bindTooltip(tooltip);
      if (onClick) marker.on("click", onClick);
      marker.addTo(pointLayers);
    } else {
      marker.setLatLng(latLng(point));
    }
    markers.delete(key);
    next.set(key, marker);
  }

  function renderMap() {
    const time = state.time;
    const next = new Map();
    const counts = { unassigned: 0, preparing: 0, pending: 0, onDelivery: 0, free: 0, onRoute: 0, delivered: 0 };
    const unassignedByZone = new Array(workerCount).fill(0);
    const unassignedPickupCells = new Set();
    const mapBounds = map.getBounds().pad(.09);
    let ordersDrawn = 0;
    for (const order of data.orders) {
      if (order.appears > time) continue;
      const route = assignment.get(order.id);
      const assigned = route && route.started <= time;
      if (!assigned) {
        unassignedByZone[order.zone]++;
        unassignedPickupCells.add(order.cell);
      }
      if (!selectedTerritory(order.zone)) continue;
      if (deliveredAt.get(order.id) <= time) {
        counts.delivered++;
        continue;
      }
      const pickedUp = pickedUpAt.get(order.id) <= time;
      let pickupPhase, pickupColor;
      if (!assigned) {
        counts.unassigned++;
        pickupPhase = "Unassigned";
        pickupColor = "#657382";
      } else if (pickedUp) {
        counts.onDelivery++;
      } else if (time < order.ready) {
        counts.preparing++;
        pickupPhase = "Preparing";
        pickupColor = "#8051a8";
      } else {
        counts.pending++;
        pickupPhase = "Waiting pickup";
        pickupColor = "#cf7810";
      }
      if (ordersDrawn >= 1000) continue;
      const showPickup = !pickedUp && mapBounds.contains(latLng(order.pickup));
      const showDropOff = assigned && mapBounds.contains(latLng(order.dropOff));
      if (!showPickup && !showDropOff) continue;
      ordersDrawn++;
      const orderLabel = `Order ${order.id + 1}`;
      const arrived = `Arrived ${clock(order.appears)}`;
      const onClick = assigned ? () => chooseRoute(route, true) : undefined;
      if (showPickup) {
        syncMarker(next, `pickup:${order.id}:${pickupPhase}`, order.pickup, { fillColor: pickupColor },
          `${orderLabel} · Pickup · ${pickupPhase} · ${arrived} · Ready ${clock(order.ready)}`, onClick);
      }
      if (showDropOff) {
        const assignedAt = ` · Assigned ${clock(route.started)}`;
        const pickup = pickedUp ? ` · Picked up ${clock(pickedUpAt.get(order.id))}` : "";
        syncMarker(next, `drop-off:${order.id}:${pickedUp}`, order.dropOff, { fillColor: "#a32e48" },
          `${orderLabel} · Drop-off · Waiting for delivery · ${arrived}${assignedAt}${pickup}`, onClick);
      }
    }

    for (const courier of data.couriers) {
      if (courier.start > time) continue;
      const entries = perCourier[courier.id];
      const route = entries[lastAt(entries, time, "started")];
      const active = route && route.finished > time;
      if (!active && time >= courier.end) continue;
      const last = route?.stops.at(-1);
      const zone = active ? routeZones[route.id] : last ? data.orders[last.order].dropOffZone : courier.zone;
      if (!selectedTerritory(zone)) continue;
      if (active) counts.onRoute++;
      else counts.free++;
      const point = active ? unitPosition(route, time) : last?.point || courier.origin;
      if (!mapBounds.contains(latLng(point))) continue;
      if (active) {
        syncMarker(next, `r${route.id}`, point, { fillColor: "#008476" },
          `Courier ${courier.id + 1} · ${route.orders.length} orders`,
        () => chooseRoute(route));
      } else {
        syncMarker(next, `c${courier.id}`, point, { fillColor: "#175cbb" },
          `Courier ${courier.id + 1} · Shift ${clock(courier.start)}–${clock(courier.end)}`);
      }
    }
    for (const marker of markers.values()) pointLayers.removeLayer(marker);
    markers = next;
    for (const [id, cell] of pickupCells) {
      cell.getElement()?.classList.toggle("unassigned-pickup-cell", unassignedPickupCells.has(id));
    }
    setText($("unassigned-count"), formatNumber.format(counts.unassigned));
    setText($("preparing-count"), formatNumber.format(counts.preparing));
    setText($("pending-count"), formatNumber.format(counts.pending));
    setText($("on-delivery-count"), formatNumber.format(counts.onDelivery));
    setText($("free-count"), formatNumber.format(counts.free));
    setText($("on-route-count"), formatNumber.format(counts.onRoute));
    setText($("delivered-count"), formatNumber.format(counts.delivered));
    for (const [id, {button, detail}] of buttons) {
      button.setAttribute("aria-pressed", String(state.territory === id));
      setText(detail, `W${id + 1} · ${unassignedByZone[id]} unassigned`);
    }
  }

  function renderTimings() {
    const scope = state.territory === null ? allTimings : timings[state.territory];
    const counts = timingMetrics.map((metric) => lastAt(scope[metric], state.time, "at") + 1);
    const key = `${state.territory}:${counts.join(":")}`;
    if (key === timingKey) return;
    timingKey = key;
    setText($("latency-title"), `Order timings · ${state.territory === null ? "Barcelona" : data.territories[state.territory].name}`);
    timingMetrics.forEach((metric, index) => {
      orderTimings(scope[metric], counts[index]).forEach((value, i) => setText(timingCells[metric][i], value));
    });
  }

  function renderDispatch() {
    if (state.time >= 86400 && dayStart === 0) {
      setText($("worker-info"), "Dispatch closed at midnight.");
      return;
    }
    if (state.time >= 86400 && data.pendingOrders === 0 && state.time >= lastHandoff) {
      setText($("worker-info"), "All orders delivered. Courier shifts have ended.");
      return;
    }
    if (grouped) {
      const latest = cityDispatches[lastAt(cityDispatches, state.time, "at")];
      setText($("worker-info"), latest
        ? `Latest pickup-cell check at ${clock(latest.at)}`
        : "No pickup cells checked yet.");
      return;
    }
    if (state.territory === null) {
      setText($("worker-info"), "Select a worker to see its latest pickup-cell check.");
      return;
    }
    const history = perWorker[state.territory];
    const recent = history[lastAt(history, state.time, "at")];
    if (!recent) {
      setText($("worker-info"), "This worker has not checked a pickup cell yet.");
      return;
    }
    const lastCell = data.territories[state.territory].children.indexOf(recent.cell) + 1;
    const result = {
      NO_NEARBY_COURIER: "No available courier in range",
      NO_FEASIBLE_ROUTE: "No route within the pickup wait limit",
    }[recent.status] ?? `${recent.candidates} candidate routes · ${recent.solveMs.toFixed(1)} ms solver · ${recent.conflicts} conflicts`;
    setText($("worker-info"), `Last check in pickup cell ${lastCell}/7 at ${clock(recent.at)} · ${recent.expandedOrders} orders searched beyond ring 1 · ${recent.outerRingOrders} reached ring 3 · ${result}`);
  }

  function renderAssignments(now) {
    const latestAssignment = lastAt(data.routes, state.time, "started");
    while (lastAssignment < latestAssignment) {
      lastAssignment++;
      routeTraces.set(lastAssignment, { shownAt: now });
      assignmentsDirty = true;
    }
    for (const [id, trace] of routeTraces) {
      const fadeElapsed = now - trace.shownAt - ASSIGNMENT_HOLD_MS;
      if (fadeElapsed > 0) assignmentsDirty = true;
      if (fadeElapsed < ASSIGNMENT_FADE_MS) break;
      routeTraces.delete(id);
      if (data.routes[id].finished > state.time && selectedTerritory(routeZones[id])) trailsDirty = true;
    }
    if (state.time >= nextTrailFinish || assignmentView?.territory !== state.territory) trailsDirty = true;
    if (!assignmentsDirty && !trailsDirty) return;
    if (!assignmentView) {
      const size = map.getSize();
      const origin = map.containerPointToLayerPoint([0, 0]);
      const ratio = window.devicePixelRatio || 1;
      assignmentCanvases.forEach((canvas, index) => {
        canvas.width = Math.ceil(size.x * ratio);
        canvas.height = Math.ceil(size.y * ratio);
        canvas.style.width = `${size.x}px`;
        canvas.style.height = `${size.y}px`;
        L.DomUtil.setPosition(canvas, origin);
        assignmentContexts[index].scale(ratio, ratio);
      });
      assignmentView = { size, origin, ratio, territory: state.territory };
    }
    const [trails, lines, details] = assignmentContexts;
    const { size } = assignmentView;
    if (trailsDirty) renderActiveTrails(trails);
    if (!assignmentsDirty) return;
    assignmentsDirty = false;
    lines.clearRect(0, 0, size.x, size.y);
    details.clearRect(0, 0, size.x, size.y);
    lines.lineCap = lines.lineJoin = "round";
    for (const [id, trace] of routeTraces) {
      const route = data.routes[id];
      if (route === state.route || !selectedTerritory(routeZones[id])) continue;
      const color = routeColor(id);
      if (trace.view !== assignmentView) {
        trace.view = assignmentView;
        trace.geometry = projectAssignment(route, color);
      }
      const progress = Math.max(0, (now - trace.shownAt - ASSIGNMENT_HOLD_MS) / ASSIGNMENT_FADE_MS);
      const level = 1 - progress * progress * (3 - 2 * progress);
      const { line, sprites } = trace.geometry;
      const trailOpacity = route.finished > state.time ? ACTIVE_TRAIL_OPACITY : 0;
      lines.lineWidth = 7;
      lines.strokeStyle = "white";
      lines.globalAlpha = .92 * level;
      lines.stroke(line);
      lines.lineWidth = ACTIVE_TRAIL_WIDTH + (4 - ACTIVE_TRAIL_WIDTH) * level;
      lines.strokeStyle = color;
      lines.globalAlpha = trailOpacity + (.95 - trailOpacity) * level;
      lines.stroke(line);

      details.globalAlpha = level;
      for (const {image, x, y, width, height} of sprites) {
        details.drawImage(image, x, y, width, height);
      }
    }
  }

  function renderActiveTrails(context) {
    const {size} = assignmentView;
    context.clearRect(0, 0, size.x, size.y);
    context.globalAlpha = ACTIVE_TRAIL_OPACITY;
    context.lineWidth = ACTIVE_TRAIL_WIDTH;
    context.lineCap = context.lineJoin = "round";
    nextTrailFinish = Infinity;
    for (const routes of perCourier) {
      const route = routes[lastAt(routes, state.time, "started")];
      if (!route || route.finished <= state.time || routeTraces.has(route.id) ||
          !selectedTerritory(routeZones[route.id])) continue;
      context.strokeStyle = routeColor(route.id);
      context.stroke(assignmentLine(routePath(route).map(projectAssignmentPoint)));
      nextTrailFinish = Math.min(nextTrailFinish, route.finished);
    }
    assignmentView.territory = state.territory;
    trailsDirty = false;
  }

  function projectAssignmentPoint(point) {
    return map.latLngToLayerPoint(latLng(point)).subtract(assignmentView.origin);
  }

  function assignmentLine(vertices) {
    const line = new Path2D();
    line.moveTo(vertices[0].x, vertices[0].y);
    for (const {x, y} of vertices.slice(1)) line.lineTo(x, y);
    return line;
  }

  function projectAssignment(route, color) {
    const {size, ratio} = assignmentView;
    const path = routePath(route);
    const vertices = path.map(projectAssignmentPoint);
    const line = assignmentLine(vertices);
    const sprites = [];
    function addSprite(image, point) {
      const width = image.width / ratio, height = image.height / ratio;
      const x = point.x - width / 2, y = point.y - height / 2;
      if (x + width >= 0 && y + height >= 0 && x <= size.x && y <= size.y) {
        sprites.push({ image, x, y, width, height });
      }
    }
    for (const [start, end] of routeArrows(path)) {
      const from = vertices[start], to = vertices[end];
      const angle = Math.atan2(to.y - from.y, to.x - from.x);
      addSprite(arrowSprite(color, angle, ratio), from.add(to).divideBy(2));
    }
    for (const { point, visits } of routeStops(route)) {
      const label = visits.map(({ number }) => number).join("·");
      addSprite(stopSprite(label, color, ratio), projectAssignmentPoint(point));
    }
    return { line, sprites };
  }

  function arrowSprite(color, angle, ratio) {
    const degrees = Math.round(angle * 180 / Math.PI);
    const key = `${color}:${degrees}:${ratio}`;
    if (arrowSprites.has(key)) return arrowSprites.get(key);
    const sprite = document.createElement("canvas");
    sprite.width = sprite.height = Math.ceil(32 * ratio);
    const context = sprite.getContext("2d");
    context.translate(sprite.width / 2, sprite.height / 2);
    context.scale(ratio, ratio);
    context.rotate(degrees * Math.PI / 180);
    context.fillStyle = "white";
    context.fill(arrowOutline);
    context.fillStyle = color;
    context.fill(arrowFill);
    arrowSprites.set(key, sprite);
    return sprite;
  }

  function stopSprite(label, color, ratio) {
    const key = `${label}:${color}:${ratio}`;
    if (stopSprites.has(key)) return stopSprites.get(key);
    const sprite = document.createElement("canvas");
    const radius = 11 + 3 * (label.length - 1);
    sprite.width = sprite.height = Math.ceil(2 * (radius + 4) * ratio);
    const context = sprite.getContext("2d");
    context.translate(sprite.width / 2, sprite.height / 2);
    context.scale(ratio, ratio);
    context.beginPath();
    context.arc(0, 0, radius, 0, 2 * Math.PI);
    context.fillStyle = color;
    context.shadowColor = "#16283a44";
    context.shadowBlur = 3 * ratio;
    context.shadowOffsetY = ratio;
    context.fill();
    context.shadowColor = "transparent";
    context.lineWidth = 1.5;
    context.strokeStyle = "white";
    context.stroke();
    context.fillStyle = "white";
    context.font = "750 11px 'Helvetica Neue', Arial, sans-serif";
    context.textAlign = "center";
    context.textBaseline = "middle";
    context.fillText(label, 0, 0);
    stopSprites.set(key, sprite);
    return sprite;
  }

  function routePath(route) {
    const path = [route.origin];
    for (const stop of route.stops) {
      path.push(legBend(path.at(-1), stop.point).bend, stop.point);
    }
    return path;
  }

  function routeGeometry(route, color, pane) {
    const path = routePath(route);
    const coordinates = path.map(latLng);
    const casing = L.polyline(coordinates, { pane, color: "white", weight: 7, opacity: .92, interactive: false, smoothFactor: 0 });
    const line = L.polyline(coordinates, { pane, color, weight: 4, opacity: .95, interactive: false, smoothFactor: 0 });
    return { path, casing, line };
  }

  function routeArrows(path) {
    const arrows = [];
    for (let i = 0; i + 2 < path.length; i += 2) {
      const [start, bend, end] = path.slice(i, i + 3);
      const from = map.project(latLng(start), 0);
      const turn = map.project(latLng(bend), 0);
      const to = map.project(latLng(end), 0);
      const firstIsLonger = from.distanceTo(turn) >= turn.distanceTo(to);
      if (map.distance(latLng(bend), latLng(firstIsLonger ? start : end)) < 70) continue;
      arrows.push(firstIsLonger ? [i, i + 1] : [i + 1, i + 2]);
    }
    return arrows;
  }

  function routeStops(route) {
    const stops = [
      { point: route.origin, arrival: route.started, kind: "Route start" },
      ...route.stops.map((stop) => ({
        ...stop, kind: stop.kind === "PICKUP" ? "Pickup" : "Drop-off",
      })),
    ];
    const stopsAtPoint = new Map();
    stops.forEach(({ point, arrival, kind }, number) => {
      const key = `${point.lat}:${point.lng}`;
      if (!stopsAtPoint.has(key)) stopsAtPoint.set(key, { point, visits: [] });
      stopsAtPoint.get(key).visits.push({ number, arrival, kind });
    });
    return [...stopsAtPoint.values()];
  }

  function routeDetails(route, path, color, arrowPane, stopPane, interactive = false) {
    const markers = routeArrows(path).map(([start, end]) => {
      const segment = [path[start], path[end]].map(latLng);
      const [a, b] = segment.map(point => map.project(point, 0));
      const position = map.unproject(a.add(b).divideBy(2), 0);
      return new RouteArrow(position, { pane: arrowPane, segment, interactive: false, keyboard: false, icon: L.divIcon({
        className: "direction-icon", iconSize: [20, 20], iconAnchor: [10, 10],
        html: `<span aria-hidden="true" style="--arrow:${color}"></span>`,
      }) });
    });
    for (const { point, visits } of routeStops(route)) {
      const label = visits.map(({ number }) => number).join("·");
      const size = 22 + 6 * (label.length - 1);
      const marker = L.marker(latLng(point), { pane: stopPane, interactive,
        keyboard: interactive, zIndexOffset: 1000, icon: L.divIcon({
          className: "stop-number", iconSize: [size, size], iconAnchor: [size / 2, size / 2],
          html: `<span style="--stop:${color}">${label}</span>`,
        }),
      });
      if (interactive) {
        marker.bindTooltip(visits.map(({ number, arrival, kind }) =>
          `Stop ${number} · ${kind} · ${clock(arrival)}`).join("<br>"));
      }
      markers.push(marker);
    }
    return markers;
  }

  function courierStatus(route, time) {
    if (time < route.started) return "Scheduled";
    if (time >= route.finished) return "Route complete";
    const afterShift = time >= data.couriers[route.courier].end;
    const stop = route.stops.find((stop) => stop.kind === "PICKUP" &&
      stop.arrival <= time && time < data.orders[stop.order].ready);
    const status = afterShift ? "Finishing route after shift end" : "On route";
    return stop ? `${status} · Waiting for preparation until ${clock(data.orders[stop.order].ready)}` : status;
  }

  function renderSelectedCourier() {
    const route = state.route;
    const time = state.time;
    if (!route || time < route.started || time >= route.finished) {
      selectedCourier.remove();
      return;
    }
    const atStop = route.stops.some((stop) => stop.arrival <= time && time < stop.departure);
    selectedCourier.setLatLng(latLng(unitPosition(route, time)));
    selectedCourier.setRadius(atStop ? 16 : 9);
    if (!map.hasLayer(selectedCourier)) selectedCourier.addTo(map);
  }

  function renderSelected() {
    const route = state.route;
    renderSelectedCourier();
    const key = route ? String(route.id) : "";
    if (selectedFrame === key) {
      if (route) setText($("courier-state"), courierStatus(route, state.time));
      return;
    }
    selectedFrame = key;
    $("exit-route").hidden = !route;
    selectedLayers.clearLayers();
    const details = $("route-details");
    details.replaceChildren();
    if (!route) {
      const message = document.createElement("p");
      setText(message, "Select a route or a courier on route to inspect the numbered stops.");
      details.append(message);
      return;
    }
    const color = routeColor(route.id);
    const courier = data.couriers[route.courier];
    const title = document.createElement("div");
    title.className = "route-summary";
    setText(title, `Courier ${route.courier + 1} · ${route.orders.length} orders · ${(route.meters / 1000).toFixed(2)} km`);
    const shift = document.createElement("p");
    setText(shift, `Shift ${clock(courier.start)}–${clock(courier.end)} · Route ends ${clock(route.finished)}`);
    const courierState = document.createElement("p");
    courierState.id = "courier-state";
    setText(courierState, courierStatus(route, state.time));
    const stops = document.createElement("ol");
    stops.className = "stop-list";
    stops.start = 0;
    function showStop(point, time) {
      setPlaying(false);
      seek(time);
      map.panTo(latLng(point));
    }
    const startItem = document.createElement("li");
    const startTime = document.createElement("time");
    setText(startItem, "Route start");
    setText(startTime, clock(route.started));
    startItem.append(startTime);
    startItem.addEventListener("click", () => showStop(route.origin, route.started));
    stops.append(startItem);
    const { path, casing, line } = routeGeometry(route, color, "journeys");
    casing.addTo(selectedLayers);
    line.addTo(selectedLayers);
    for (const marker of routeDetails(route, path, color, "journey-arrows", "journey-stops", true)) {
      marker.addTo(selectedLayers);
    }
    for (const stop of route.stops) {
      const kind = stop.kind === "PICKUP" ? "Pickup" : "Drop-off";
      const item = document.createElement("li");
      const time = document.createElement("time");
      setText(item, `${kind} · Order ${stop.order + 1}`);
      const leg = stop.legMeters === undefined ? "" : ` · ${formatNumber.format(stop.legMeters)} m`;
      setText(time, `${clock(stop.arrival)}${leg}`);
      item.append(time);
      if (stop.kind === "PICKUP") {
        const ready = data.orders[stop.order].ready;
        const wait = Math.max(0, ready - stop.arrival);
        const timing = document.createElement("small");
        timing.className = "pickup-timing";
        setText(timing, `Ready ${clock(ready)}${wait ? ` · ${durationLabel(wait)} prep wait` : ""}`);
        item.append(timing);
      }
      item.addEventListener("click", () => showStop(stop.point, stop.arrival));
      stops.append(item);
    }
    details.append(title, shift, courierState, stops);
  }

  function renderLog() {
    const latest = lastAt(data.routes, state.time, "started");
    const onlyPooled = $("pooled-only").checked;
    const key = `${latest}:${state.territory}:${onlyPooled}:${state.route?.id}`;
    if (logKey === key) return;
    logKey = key;
    const list = $("routes");
    const fragment = document.createDocumentFragment();
    let count = 0;
    for (let i = latest; i >= 0 && count < 24; i--) {
      const route = data.routes[i];
      if (!selectedTerritory(routeZones[i]) || (onlyPooled && route.orders.length === 1)) continue;
      count++;
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "log-row";
      button.dataset.route = route.id;
      button.setAttribute("aria-pressed", String(state.route === route));
      const title = document.createElement("span");
      const detail = document.createElement("small");
      setText(title, `Courier ${route.courier + 1} · ${route.orders.length} orders`);
      setText(detail, `Worker ${routeZones[i] + 1} · ${clock(route.started)}`);
      button.append(title, detail);
      button.addEventListener("click", () => chooseRoute(route));
      item.append(button);
      fragment.append(item);
    }
    if (!count) {
      const empty = document.createElement("li");
      setText(empty, "No matching routes have started in this view.");
      fragment.append(empty);
    }
    list.replaceChildren(fragment);
  }

  function chooseRoute(route, fitRoute = false) {
    state.route = route;
    render();
    if (fitRoute) {
      map.fitBounds(L.latLngBounds(routePath(route).map(latLng)), { padding: [24, 24], maxZoom: 16, animate: false });
    }
  }

  function exitRoute() {
    if (!state.route) return;
    state.route = null;
    render();
    $("fit-city").focus({preventScroll: true});
  }

  function render() {
    $("timeline").value = state.time;
    const timestamp = clock(state.time, state.speed === 1);
    $("timeline").setAttribute("aria-valuetext", timestamp);
    setText($("clock"), timestamp);
    renderMap();
    assignmentsDirty = true;
    renderTimings();
    renderDispatch();
    renderSelected();
    renderLog();
  }

  function seek(time) {
    state.time = Math.max(dayStart, Math.min(time, data.duration));
    routeTraces.clear();
    trailsDirty = true;
    // Preview a fixed slice of the recording when jumping to a new time.
    lastAssignment = lastAt(data.routes, state.time - ASSIGNMENT_PREVIEW_SECONDS, "started");
    render();
    renderAssignments(performance.now());
  }

  function setPlaying(playing) {
    if (playing && state.time >= data.duration) seek(dayStart);
    state.playing = playing;
    frame = 0;
    setText($("play"), playing ? "Ⅱ Pause" : "▶ Play");
  }

  function animate(now) {
    if (state.playing) {
      if (frame) state.time = Math.min(data.duration, state.time + (now - frame) * state.speed / 1000);
      frame = now;
      if (now - drawn > 120 || state.time === data.duration) {
        render();
        drawn = now;
      } else if (state.route) renderSelectedCourier();
    }
    if (state.playing || routeTraces.size || assignmentsDirty) renderAssignments(now);
    if (state.playing && state.time >= data.duration) setPlaying(false);
    animationFrame = requestAnimationFrame(animate);
  }

  data.routes.forEach((route, id) => { route.id = id; });
  $("timeline").min = dayStart;
  $("timeline").max = data.duration;
  setText($("dispatch-cadence"), `Shading pulses over cells with unassigned pickups. Courier search expands to ring 2 within ${durationLabel(data.expandBeforeReadySeconds)} of readiness. A ready order can reach ring 3 if nobody is closer.`);
  const solverLabel = $("scenario-solver").selectedOptions[0].textContent;
  $("pooled-only").disabled = data.maxOrders === 1;
  if (data.maxOrders === 1) {
    $("pooled-only").checked = false;
  }
  const closeTime = dayStart ? "08:00 next day" : "midnight";
  setText($("recording"), `${solverLabel} · ${formatNumber.format(data.orders.length)} arrivals · ${formatNumber.format(data.acceptedOrders)} assigned · ${formatNumber.format(data.pendingOrders)} unassigned at ${closeTime} · ${formatNumber.format(data.couriers.length)} courier shifts`);
  listen($("play"), "click", () => setPlaying(!state.playing));
  const skipButtons = document.querySelectorAll("[data-skip]");
  const skipLength = () => 10 * state.speed;
  for (const button of skipButtons) {
    listen(button, "click", () => {
      frame = 0;
      seek(state.time + Number(button.dataset.skip) * skipLength());
      if (state.playing && state.time >= data.duration) setPlaying(false);
    });
  }
  listen($("restart"), "click", () => {
    setPlaying(false);
    if (state.route) {
      state.route = null;
      fit();
    }
    seek(dayStart);
  });
  listen($("timeline"), "input", (event) => {
    setPlaying(false);
    seek(Number(event.target.value));
  });
  function updateSpeed() {
    state.speed = Number($("speed").value);
    frame = 0;
    const skipLabel = durationLabel(skipLength());
    for (const button of skipButtons) {
      const backwards = button.dataset.skip === "-1";
      setText(button, backwards ? `← ${skipLabel}` : `${skipLabel} →`);
      button.setAttribute("aria-label", `Skip ${backwards ? "back" : "forward"} ${skipLabel} in simulated time`);
    }
    setText($("clock"), clock(state.time, state.speed === 1));
    setText($("speed-scale"), state.speed === 1
      ? "Real time · 1 simulated second per real second"
      : `${durationLabel(state.speed)} simulated per real second`);
  }
  listen($("speed"), "change", updateSpeed);
  updateSpeed();
  setPlaying(false);
  listen($("territory"), "change", (event) =>
    selectTerritory(event.target.value === "all" ? null : Number(event.target.value)));
  listen($("fit-city"), "click", () => fit());
  listen($("exit-route"), "click", exitRoute);
  listen($("pooled-only"), "change", renderLog);
  listen($("basemap"), "change", () => {
    if ($("basemap").checked) tiles.addTo(map);
    else {
      map.removeLayer(tiles);
      $("basemap-status").hidden = true;
    }
  });
  $("fullscreen").disabled = !document.fullscreenEnabled;
  listen($("fullscreen"), "click", () => {
    const transition = document.fullscreenElement ? document.exitFullscreen() : $("workspace").requestFullscreen();
    transition.catch(() => { $("fullscreen").disabled = true; });
  });
  listen(document, "fullscreenchange", () => {
    setText($("fullscreen"), document.fullscreenElement ? "Exit full screen" : "Full screen");
  });
  for (const button of document.querySelectorAll("[data-hour]")) {
    listen(button, "click", () => {
      setPlaying(false);
      if (state.route) {
        state.route = null;
        fit();
      }
      seek(Number(button.dataset.hour) * 3600);
    });
  }
  listen(document, "keydown", (event) => {
    if (event.key === "Escape" && state.route) {
      event.preventDefault();
      exitRoute();
      return;
    }
    if (event.target !== document.body || event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.key === " ") {
      event.preventDefault();
      setPlaying(!state.playing);
    }
  });
  listen(map.getContainer(), "dblclick", (event) => {
    if (!state.route || event.target.closest(".leaflet-control")) return;
    event.stopPropagation();
    exitRoute();
  }, { capture: true });
  function onMoveEnd() {
    assignmentView = null;
    assignmentsDirty = true;
    renderMap();
  }
  map.on("moveend", onMoveEnd);
  fit();
  resizeObserver.observe($("map"));
  renderSelected();
  seek(state.time);
  $("workspace").querySelectorAll("[inert]").forEach((panel) => { panel.inert = false; });
  animationFrame = requestAnimationFrame(animate);
}

const query = new URLSearchParams(location.search);
for (const name of ["solver", "couriers"]) {
  const field = $(`scenario-${name}`);
  const value = query.get(name);
  if (Array.from(field.options).some((option) => option.value === value)) field.value = value;
}
async function loadRecording(solver, couriers, signal) {
  const file = `${solver}-${couriers}.json.gz`;
  let recordingPath = `recordings/${file}`;
  const isDefaultScenario = solver === "cp-sat" && couriers === "800";
  const localPreview = ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname) &&
    /\/docs\/site\/benchmarks\/replay\/(?:index\.html)?$/.test(location.pathname);
  if (localPreview) {
    // A server rooted at the checkout can serve each recording as soon as the benchmark writes it.
    recordingPath = `../../../../matching-optimization-engine-benchmark/build/example-recordings/${file}`;
  }
  let response = await fetch(recordingPath, { signal, cache: localPreview ? "no-store" : "default" });
  const fallback = response.status === 404 && isDefaultScenario;
  if (fallback) {
    recordingPath = "barcelona.json.gz";
    response = await fetch(recordingPath, { signal });
  }
  if (!response.ok) throw new Error(`HTTP ${response.status}: ${recordingPath}`);

  const bytes = await response.arrayBuffer();
  const prefix = new Uint8Array(bytes);
  // Some hosts serve the file with Content-Encoding and the browser decodes it during fetch.
  const body = prefix[0] === 0x1f && prefix[1] === 0x8b
    ? new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip")))
    : new Response(bytes);
  return { data: await body.json(), path: recordingPath, fallback };
}

function showStreetMap() {
  const { map } = createMap();
  map.setView([41.387, 2.17], 12);
  const resizeObserver = new ResizeObserver(() => map.invalidateSize({ pan: false }));
  resizeObserver.observe($("map"));
  return () => {
    resizeObserver.disconnect();
    map.remove();
  };
}

let removeStreetMap = showStreetMap();
let activeReplay;
let pendingRecording;

async function showScenario(updateUrl = true) {
  pendingRecording?.abort();
  pendingRecording = new AbortController();
  const { signal } = pendingRecording;
  const solver = $("scenario-solver").value;
  const couriers = $("scenario-couriers").value;

  if (updateUrl) {
    const url = new URL(location.href);
    url.searchParams.set("solver", solver);
    url.searchParams.set("couriers", couriers);
    history.replaceState(null, "", url);
  }

  $("workspace").setAttribute("aria-busy", "true");
  $("reload-replay").hidden = true;
  $("load-status").hidden = false;
  setText($("load-message"), "Loading the Barcelona day…");

  try {
    const { data, path, fallback } = await loadRecording(solver, couriers, signal);
    if (signal.aborted) return;
    if (![7, 8, 9, 10].includes(data.version) || !data.territories.length ||
        data.territories.some(({children}) => children?.length !== 7)) {
      throw new Error("Unsupported or empty Barcelona recording");
    }
    if (data.solver !== solver.toUpperCase().replaceAll("-", "_") ||
        data.couriers.length !== Number(couriers)) {
      throw new Error("Recording does not match the selected scenario");
    }
    removeStreetMap?.();
    removeStreetMap = undefined;
    activeReplay?.abort();
    activeReplay = undefined;
    const replay = new AbortController();
    try {
      startDay(data, replay.signal);
    } catch (error) {
      replay.abort();
      removeStreetMap = showStreetMap();
      for (const panel of $("workspace").querySelectorAll(".map-toolbar, .playback, .inspector")) {
        panel.inert = true;
      }
      $("recording-download").hidden = true;
      $("fallback-recording").hidden = true;
      throw error;
    }
    activeReplay = replay;
    $("recording-download").href = path;
    $("recording-download").hidden = false;
    $("fallback-recording").hidden = !fallback;
    $("load-status").hidden = true;
  } catch (error) {
    if (signal.aborted) return;
    setText($("load-message"), activeReplay
      ? "Could not load this recording. The previous replay is still available."
      : "Could not load this recording. The street map is still available.");
    $("reload-replay").hidden = false;
    console.error(error);
  } finally {
    if (!signal.aborted) $("workspace").setAttribute("aria-busy", "false");
  }
}

for (const name of ["solver", "couriers"]) {
  $(`scenario-${name}`).addEventListener("change", () => showScenario());
}
$("reload-replay").addEventListener("click", () => showScenario(false));
showScenario(false);
