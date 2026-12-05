import { durationLabel, formatNumber } from "./replay-format.js";

export const timingMetrics = ["assigned", "delivered", "ready-to-assigned", "ready-to-delivered"];

export function lastAt(items, second, field) {
  let lo = 0, hi = items.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (items[mid][field] <= second) lo = mid + 1;
    else hi = mid;
  }
  return lo - 1;
}

export function orderTimings(events, count) {
  if (count === 0) return ["0", "—", "—", "—", "—", "—"];
  const seconds = events.slice(0, count).map((event) => event.seconds).sort((a, b) => a - b);
  const mean = seconds.reduce((sum, value) => sum + value, 0) / count;
  const percentile = (fraction) => seconds[Math.ceil(fraction * count) - 1];
  return [formatNumber.format(count), ...[mean, percentile(.5), percentile(.95), percentile(.99),
    seconds[count - 1]].map(durationLabel)];
}

export function indexRecording(data) {
  const workerCount = data.territories.length;
  const perCourier = Array.from({length: data.couriers.length}, () => []);
  const assignment = new Map();
  const pickedUpAt = new Map();
  const deliveredAt = new Map();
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
  data.routes.forEach((route, id) => {
    route.id = id;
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
      const {appears, ready} = data.orders[stop.order];
      addTiming("delivered", stop.order, stop.departure, stop.departure - appears);
      addTiming("ready-to-delivered", stop.order, stop.departure, stop.departure - ready);
    }
  });

  for (const scope of timings) {
    for (const metric of timingMetrics) scope[metric].sort((a, b) => a.at - b.at);
  }

  return { perCourier, assignment, pickedUpAt, deliveredAt, timings, allTimings, routeZones };
}
