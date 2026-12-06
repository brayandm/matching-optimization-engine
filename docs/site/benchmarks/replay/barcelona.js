import { byId, clock, durationLabel, formatNumber, setText } from "./replay-format.js";
import { createMap, createReplayMap } from "./replay-map.js";
import { indexRecording, lastAt, orderTimings, timingMetrics } from "./replay-recording.js";

function startDay(data, signal) {
  const grouped = Boolean(data.grouping);
  const listen = (element, type, callback, options) =>
    element.addEventListener(type, callback, { ...options, signal });
  let animationFrame;
  signal.addEventListener("abort", () => cancelAnimationFrame(animationFrame), { once: true });
  byId("territory").length = 1;
  byId("territory").value = "all";
  byId("territory").closest("label").hidden = grouped;
  const dayStart = data.dayStart ?? 0;
  const state = { time: dayStart || 13 * 3600, territory: null, route: null, speed: Number(byId("speed").value), playing: false };
  const index = indexRecording(data);
  const { timings, allTimings, routeZones } = index;
  const replayMap = createReplayMap(data, index, state, chooseRoute, renderCounts, signal);
  let selectedFrame = "";
  const details = document.createElement("div");
  details.id = "route-details";
  details.className = "route-details";
  const courierState = document.createElement("p");
  let logKey = "";
  let timingKey = "";
  const timingCells = Object.fromEntries(timingMetrics.map((metric) =>
    [metric, document.querySelectorAll(`[data-timing="${metric}"]`)]));
  let frame = 0;
  let drawn = 0;
  if (!grouped) {
    for (const territory of data.territories) {
      byId("territory").add(new Option(`Worker ${territory.id + 1} · ${territory.name}`, String(territory.id)));
    }
  }
  if (grouped) setText(byId("fit-city"), "Fit city");

  function selectTerritory(id) {
    state.territory = id;
    state.route = null;
    byId("territory").value = id === null ? "all" : String(id);
    replayMap.fit();
    render();
  }

  function selectedTerritory(zone) {
    return state.territory === null || state.territory === zone;
  }

  function renderCounts(counts) {
    const totalOrders = counts.unassigned + counts.preparing + counts.pending + counts.onDelivery + counts.delivered;
    setText(byId("total-orders-count"), formatNumber.format(totalOrders));
    setText(byId("unassigned-count"), formatNumber.format(counts.unassigned));
    setText(byId("preparing-count"), formatNumber.format(counts.preparing));
    setText(byId("pending-count"), formatNumber.format(counts.pending));
    setText(byId("on-delivery-count"), formatNumber.format(counts.onDelivery));
    setText(byId("delivered-count"), formatNumber.format(counts.delivered));
    setText(byId("total-couriers-count"), formatNumber.format(counts.onRoute + counts.free));
    setText(byId("on-route-count"), formatNumber.format(counts.onRoute));
    setText(byId("free-count"), formatNumber.format(counts.free));
  }

  function renderTimings() {
    const scope = state.territory === null ? allTimings : timings[state.territory];
    const counts = timingMetrics.map((metric) => lastAt(scope[metric], state.time, "at") + 1);
    const key = `${state.territory}:${counts.join(":")}`;
    if (key === timingKey) return;
    timingKey = key;
    setText(byId("latency-title"), `Order timings · ${state.territory === null ? "Barcelona" : data.territories[state.territory].name}`);
    timingMetrics.forEach((metric, index) => {
      orderTimings(scope[metric], counts[index]).forEach((value, i) => setText(timingCells[metric][i], value));
    });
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

  function renderSelected() {
    const route = state.route;
    replayMap.renderSelectedCourier();
    const key = route ? String(route.id) : "";
    if (selectedFrame === key) {
      if (route) setText(courierState, courierStatus(route, state.time));
      return;
    }
    selectedFrame = key;
    byId("exit-route").hidden = !route;
    replayMap.showRoute(route);
    details.replaceChildren();
    if (!route) return;
    const courier = data.couriers[route.courier];
    const title = document.createElement("div");
    title.className = "route-summary";
    setText(title, `${(route.meters / 1000).toFixed(2)} km`);
    const shift = document.createElement("p");
    setText(shift, `Shift ${clock(courier.start)}–${clock(courier.end)} · Route ends ${clock(route.finished)}`);
    setText(courierState, courierStatus(route, state.time));
    const stops = document.createElement("ol");
    stops.className = "stop-list";
    stops.start = 0;
    function showStop(point, time) {
      setPlaying(false);
      seek(time);
      replayMap.panTo(point);
    }
    const startItem = document.createElement("li");
    const startTime = document.createElement("time");
    setText(startItem, "Route start");
    setText(startTime, clock(route.started));
    startItem.append(startTime);
    startItem.addEventListener("click", () => showStop(route.origin, route.started));
    stops.append(startItem);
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
    const onlyPooled = byId("pooled-only").checked;
    const key = `${latest}:${state.territory}:${onlyPooled}:${state.route?.id}`;
    if (logKey === key) return;
    logKey = key;
    const list = byId("routes");
    const focusedRoute = list.contains(document.activeElement) ? document.activeElement.dataset.route : undefined;
    const fragment = document.createDocumentFragment();
    let selectedVisible = false;
    function routeRow(route) {
      const item = document.createElement("li");
      const button = document.createElement("button");
      const expanded = state.route === route;
      button.type = "button";
      button.className = "log-row";
      button.dataset.route = route.id;
      button.setAttribute("aria-expanded", String(expanded));
      const title = document.createElement("span");
      const detail = document.createElement("small");
      setText(title, `Courier ${route.courier + 1} · ${route.orders.length} ${route.orders.length === 1 ? "order" : "orders"}`);
      setText(detail, `Worker ${routeZones[route.id] + 1} · ${clock(route.started)}`);
      button.append(title, detail);
      button.addEventListener("click", () => chooseRoute(state.route === route ? null : route));
      item.append(button);
      if (expanded) {
        button.setAttribute("aria-controls", details.id);
        item.append(details);
        selectedVisible = true;
      }
      return item;
    }
    let count = 0;
    for (let i = latest; i >= 0 && count < 24; i--) {
      const route = data.routes[i];
      if (!selectedTerritory(routeZones[i]) || (onlyPooled && route.orders.length === 1)) continue;
      fragment.append(routeRow(route));
      count++;
    }
    if (state.route && !selectedVisible) {
      // Keep map selections and older routes accessible while inspecting them.
      fragment.prepend(routeRow(state.route));
    } else if (!count) {
      const empty = document.createElement("li");
      setText(empty, "No matching routes have started in this view.");
      fragment.append(empty);
    }
    list.replaceChildren(fragment);
    if (focusedRoute !== undefined) {
      list.querySelector(`[data-route="${focusedRoute}"]`)?.focus({preventScroll: true});
    }
  }

  function chooseRoute(route, fitRoute = false) {
    state.route = route;
    render();
    if (fitRoute) replayMap.fitRoute(route);
  }

  function exitRoute() {
    if (!state.route) return;
    state.route = null;
    render();
    byId("fit-city").focus({preventScroll: true});
  }

  function render() {
    byId("timeline").value = state.time;
    const timestamp = clock(state.time, state.speed === 1);
    byId("timeline").setAttribute("aria-valuetext", timestamp);
    setText(byId("clock"), timestamp);
    replayMap.render();
    renderTimings();
    renderSelected();
    renderLog();
  }

  function seek(time) {
    state.time = Math.max(dayStart, Math.min(time, data.duration));
    replayMap.resetAssignments();
    render();
    replayMap.renderAssignments(performance.now());
  }

  function setPlaying(playing) {
    if (playing && state.time >= data.duration) seek(dayStart);
    state.playing = playing;
    frame = 0;
    setText(byId("play"), playing ? "Ⅱ Pause" : "▶ Play");
  }

  function animate(now) {
    if (state.playing) {
      if (frame) state.time = Math.min(data.duration, state.time + (now - frame) * state.speed / 1000);
      frame = now;
      if (now - drawn > 120 || state.time === data.duration) {
        render();
        drawn = now;
      } else if (state.route) replayMap.renderSelectedCourier();
    }
    replayMap.animate(now);
    if (state.playing && state.time >= data.duration) setPlaying(false);
    animationFrame = requestAnimationFrame(animate);
  }

  byId("timeline").min = dayStart;
  byId("timeline").max = data.duration;
  byId("pooled-only").disabled = data.maxOrders === 1;
  if (data.maxOrders === 1) {
    byId("pooled-only").checked = false;
  }
  listen(byId("play"), "click", () => setPlaying(!state.playing));
  const skipButtons = document.querySelectorAll("[data-skip]");
  const skipLength = () => 10 * state.speed;
  for (const button of skipButtons) {
    listen(button, "click", () => {
      frame = 0;
      seek(state.time + Number(button.dataset.skip) * skipLength());
      if (state.playing && state.time >= data.duration) setPlaying(false);
    });
  }
  listen(byId("restart"), "click", () => {
    setPlaying(false);
    if (state.route) {
      state.route = null;
      replayMap.fit();
    }
    seek(dayStart);
  });
  listen(byId("timeline"), "input", (event) => {
    setPlaying(false);
    seek(Number(event.target.value));
  });
  function updateSpeed() {
    state.speed = Number(byId("speed").value);
    frame = 0;
    const skipLabel = durationLabel(skipLength());
    for (const button of skipButtons) {
      const backwards = button.dataset.skip === "-1";
      setText(button, backwards ? `← ${skipLabel}` : `${skipLabel} →`);
      button.setAttribute("aria-label", `Skip ${backwards ? "back" : "forward"} ${skipLabel} in simulated time`);
    }
    setText(byId("clock"), clock(state.time, state.speed === 1));
    setText(byId("speed-scale"), state.speed === 1
      ? "Real time · 1 simulated second per real second"
      : `${durationLabel(state.speed)} simulated per real second`);
  }
  listen(byId("speed"), "change", updateSpeed);
  updateSpeed();
  setPlaying(false);
  listen(byId("territory"), "change", (event) =>
    selectTerritory(event.target.value === "all" ? null : Number(event.target.value)));
  listen(byId("fit-city"), "click", () => replayMap.fit());
  listen(byId("exit-route"), "click", exitRoute);
  listen(byId("pooled-only"), "change", renderLog);
  listen(byId("basemap"), "change", () => replayMap.setBasemap(byId("basemap").checked));
  byId("fullscreen").disabled = !document.fullscreenEnabled;
  listen(byId("fullscreen"), "click", () => {
    const transition = document.fullscreenElement ? document.exitFullscreen() : byId("workspace").requestFullscreen();
    transition.catch(() => { byId("fullscreen").disabled = true; });
  });
  listen(document, "fullscreenchange", () => {
    setText(byId("fullscreen"), document.fullscreenElement ? "Exit full screen" : "Full screen");
  });
  for (const button of document.querySelectorAll("[data-hour]")) {
    listen(button, "click", () => {
      setPlaying(false);
      if (state.route) {
        state.route = null;
        replayMap.fit();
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
  listen(replayMap.container, "dblclick", (event) => {
    if (!state.route || event.target.closest(".leaflet-control")) return;
    event.stopPropagation();
    exitRoute();
  }, { capture: true });
  replayMap.mount();
  renderSelected();
  seek(state.time);
  byId("workspace").querySelectorAll("[inert]").forEach((panel) => { panel.inert = false; });
  animationFrame = requestAnimationFrame(animate);
}

const query = new URLSearchParams(location.search);
for (const name of ["solver", "couriers"]) {
  const field = byId(`scenario-${name}`);
  const value = query.get(name);
  if (Array.from(field.options).some((option) => option.value === value)) field.value = value;
}
async function loadRecording(solver, couriers, signal) {
  const recordingPath = `recordings/${solver}-${couriers}.json.gz`;
  const response = await fetch(recordingPath, { signal });
  if (!response.ok) throw new Error(`HTTP ${response.status}: ${recordingPath}`);

  const bytes = await response.arrayBuffer();
  const prefix = new Uint8Array(bytes);
  // Some hosts serve the file with Content-Encoding and the browser decodes it during fetch.
  const body = prefix[0] === 0x1f && prefix[1] === 0x8b
    ? new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip")))
    : new Response(bytes);
  const data = await body.json();
  if (![7, 8, 9, 10].includes(data.version) || !data.territories.length ||
      data.territories.some(({children}) => children?.length !== 7)) {
    throw new Error("Unsupported or empty Barcelona recording");
  }
  if (data.solver !== solver.toUpperCase().replaceAll("-", "_") ||
      data.couriers.length !== Number(couriers)) {
    throw new Error("Recording does not match the selected scenario");
  }
  return { data, path: recordingPath };
}

function showStreetMap() {
  const { map } = createMap();
  map.setView([41.387, 2.17], 12);
  const resizeObserver = new ResizeObserver(() => map.invalidateSize({ pan: false }));
  resizeObserver.observe(byId("map"));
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
  const solver = byId("scenario-solver").value;
  const couriers = byId("scenario-couriers").value;

  if (updateUrl) {
    const url = new URL(location.href);
    url.searchParams.set("solver", solver);
    url.searchParams.set("couriers", couriers);
    history.replaceState(null, "", url);
  }

  byId("workspace").setAttribute("aria-busy", "true");
  byId("reload-replay").hidden = true;
  byId("load-status").hidden = false;
  setText(byId("load-message"), "Loading the Barcelona day…");

  let replay;
  try {
    const { data, path } = await loadRecording(solver, couriers, signal);
    if (signal.aborted) return;
    removeStreetMap?.();
    removeStreetMap = undefined;
    activeReplay?.abort();
    activeReplay = undefined;
    replay = new AbortController();
    startDay(data, replay.signal);
    activeReplay = replay;
    byId("recording-download").href = path;
    byId("recording-download").hidden = false;
    byId("load-status").hidden = true;
  } catch (error) {
    if (replay && !activeReplay) {
      replay.abort();
      removeStreetMap = showStreetMap();
      for (const panel of byId("workspace").querySelectorAll(".map-toolbar, .playback, .inspector")) {
        panel.inert = true;
      }
      byId("recording-download").hidden = true;
    }
    if (signal.aborted) return;
    setText(byId("load-message"), activeReplay
      ? "Could not load this recording. The previous replay is still available."
      : "Could not load this recording. The street map is still available.");
    byId("reload-replay").hidden = false;
    console.error(error);
  } finally {
    if (!signal.aborted) byId("workspace").setAttribute("aria-busy", "false");
  }
}

for (const name of ["solver", "couriers"]) {
  byId(`scenario-${name}`).addEventListener("change", () => showScenario());
}
byId("reload-replay").addEventListener("click", () => showScenario(false));
void showScenario(false);
