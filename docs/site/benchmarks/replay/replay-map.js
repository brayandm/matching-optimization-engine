import { byId, clock } from "./replay-format.js";
import { lastAt } from "./replay-recording.js";

// The replay page loads the bundled Leaflet script before this module runs.
//noinspection JSUnresolvedReference
const L = globalThis.L;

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
const latLng = ({lat, lng}) => [lat, lng];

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

function midpoint(a, b) {
  return L.point((a.x + b.x) / 2, (a.y + b.y) / 2);
}

export function createMap() {
  const map = L.map("map", { preferCanvas: true, minZoom: 9, maxZoom: 19, zoomSnap: .25, zoomControl: false, trackResize: false });
  const zoom = L.control.zoom({ position: "topright" });
  zoom.addTo(map);
  byId("basemap-status").hidden = true;
  const tiles = L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxNativeZoom: 19, maxZoom: 19, referrerPolicy: "strict-origin-when-cross-origin",
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  });
  let tilesLoaded = 0;
  tiles.on("loading", () => { tilesLoaded = 0; });
  tiles.on("tileload", () => {
    tilesLoaded++;
    byId("basemap-status").hidden = true;
  });
  tiles.on("load", () => {
    byId("basemap-status").hidden = tilesLoaded > 0 || !byId("basemap").checked;
  });
  if (byId("basemap").checked) tiles.addTo(map);
  return { map, tiles };
}

/**
 * @param {import("./replay-recording.js").Recording} data
 * @param {ReturnType<import("./replay-recording.js").indexRecording>} index
 * @param {{time: number, territory: ?number, playing: boolean,
 *   route: ?import("./replay-recording.js").RecordedRoute}} state
 * @param {Function} chooseRoute
 * @param {Function} renderCounts
 * @param {AbortSignal} signal
 */
export function createReplayMap(data, index, state, chooseRoute, renderCounts, signal) {
  const { assignment, pickedUpAt, deliveredAt, perCourier, routeZones } = index;
  const { map, tiles } = createMap();
  const resizeObserver = new ResizeObserver(() => {
    map.invalidateSize({ pan: false, debounceMoveend: true });
  });
  signal.addEventListener("abort", () => {
    resizeObserver.disconnect();
    map.off("moveend", onMoveEnd);
    map.remove();
  }, { once: true });
  const RouteArrow = L.Marker.extend({
    /**
     * @this {{getElement: function(): HTMLElement, getLatLng: function(): object,
     *   options: {segment: number[][]}}}
     */
    // Leaflet calls this override as part of the marker lifecycle.
    update() {
      L.Marker.prototype.update.call(this);
      const arrow = this.getElement()?.firstElementChild;
      if (!arrow) return this;

      // Leaflet rounds the line vertices and marker anchor separately at each zoom.
      const [from, to] = this.options.segment.map((point) => map.latLngToLayerPoint(point));
      const offset = midpoint(from, to).subtract(map.latLngToLayerPoint(this.getLatLng()));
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
  const pointLayers = L.layerGroup();
  const selectedLayers = L.layerGroup();
  pointLayers.addTo(map);
  selectedLayers.addTo(map);
  const selectedCourier = L.circleMarker([0, 0], {
    pane: "selected-courier", radius: 9, weight: 3, color: "white",
    fillColor: "#fbbf24", fillOpacity: 1, interactive: false,
  });
  const cells = new Map(data.cells.map((cell) => [cell.id, cell]));
  const workerBounds = new Map();
  const pickupCells = new Map();
  let lastAssignment = -1;
  let markers = new Map();
  const allBounds = L.latLngBounds([]);
  for (const territory of data.territories) {
    const bounds = L.latLngBounds([]);
    for (const id of territory.children) {
      const child = L.polygon(cells.get(id).boundary.map(latLng), {
        renderer: cellRenderer, color: CELL_COLOR, weight: 1, opacity: .58,
        fillColor: CELL_COLOR, fillOpacity: .12, interactive: false,
      });
      child.addTo(map);
      // Orders store numeric cell IDs, while territory children use the same IDs in hexadecimal.
      pickupCells.set(Number.parseInt(id, 16), child);
      bounds.extend(child.getBounds());
    }
    workerBounds.set(territory.id, bounds);
    allBounds.extend(bounds);
  }

  function fit() {
    const bounds = state.territory === null ? allBounds : workerBounds.get(state.territory);
    map.fitBounds(bounds, { padding: [24, 24], maxZoom: 15, animate: false });
  }

  function selectedTerritory(zone) {
    return state.territory === null || state.territory === zone;
  }

  function syncMarker(next, key, point, style, tooltip, onClick) {
    let marker = markers.get(key);
    if (!marker) {
      const created = L.circleMarker(latLng(point), {
        pane: "points", radius: 5, weight: 1.4, color: "white", fillOpacity: 1, ...style,
      });
      created.bindTooltip(tooltip);
      if (onClick) created.on("click", onClick);
      created.addTo(pointLayers);
      marker = created;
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
    const unassignedPickupCells = new Set();
    const mapBounds = map.getBounds().pad(.09);
    let ordersDrawn = 0;
    for (const order of data.orders) {
      if (order.appears > time) continue;
      const route = assignment.get(order.id);
      const assigned = route && route.started <= time;
      if (!assigned) unassignedPickupCells.add(order.cell);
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
    return counts;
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
      addSprite(arrowSprite(color, angle, ratio), midpoint(from, to));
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
      const position = map.unproject(midpoint(a, b), 0);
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

  function showRoute(route) {
    selectedLayers.clearLayers();
    if (!route) return;
    const color = routeColor(route.id);
    const { path, casing, line } = routeGeometry(route, color, "journeys");
    casing.addTo(selectedLayers);
    line.addTo(selectedLayers);
    for (const marker of routeDetails(route, path, color, "journey-arrows", "journey-stops", true)) {
      marker.addTo(selectedLayers);
    }
  }

  function fitRoute(route) {
    map.fitBounds(L.latLngBounds(routePath(route).map(latLng)), { padding: [24, 24], maxZoom: 16, animate: false });
  }

  function panTo(point) {
    map.panTo(latLng(point));
  }

  function setBasemap(visible) {
    if (visible) tiles.addTo(map);
    else {
      map.removeLayer(tiles);
      byId("basemap-status").hidden = true;
    }
  }

  function resetAssignments() {
    routeTraces.clear();
    trailsDirty = true;
    // Preview a fixed slice of the recording when jumping to a new time.
    lastAssignment = lastAt(data.routes, state.time - ASSIGNMENT_PREVIEW_SECONDS, "started");
  }

  function render() {
    renderCounts(renderMap());
    assignmentsDirty = true;
  }

  function animate(now) {
    if (state.playing || routeTraces.size || assignmentsDirty) renderAssignments(now);
  }

  function onMoveEnd() {
    assignmentView = null;
    assignmentsDirty = true;
    renderCounts(renderMap());
  }

  function mount() {
    map.on("moveend", onMoveEnd);
    fit();
    resizeObserver.observe(map.getContainer());
  }

  return { animate, fit, fitRoute, mount, panTo, render, renderAssignments, renderSelectedCourier,
    resetAssignments, setBasemap, showRoute, container: map.getContainer() };
}
