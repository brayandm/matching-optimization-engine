export const byId = (id) => document.getElementById(id);
const formatDuration = new Intl.NumberFormat("en", {maximumFractionDigits: 1});
export const formatNumber = new Intl.NumberFormat("en");
export function setText(node, value) {
  if (node.textContent !== String(value)) node.textContent = value;
}

export function clock(seconds, showTenths = false) {
  const hour = String(Math.floor(seconds / 3600) % 24).padStart(2, "0");
  const minute = String(Math.floor(seconds / 60) % 60).padStart(2, "0");
  const second = String(Math.floor(seconds) % 60).padStart(2, "0");
  const tenth = showTenths ? `.${Math.floor(seconds * 10) % 10}` : "";
  return `${hour}:${minute}:${second}${tenth}${seconds >= 86400 ? " +1d" : ""}`;
}

export function durationLabel(seconds) {
  const rounded = Math.round(seconds * 10) / 10;
  const hours = Math.floor(rounded / 3600);
  const minutes = Math.floor(rounded / 60) % 60;
  const remainder = Math.round((rounded % 60) * 10) / 10;
  const secondsLabel = `${formatDuration.format(remainder)} s`;
  if (hours) return `${hours} h ${minutes} min ${secondsLabel}`;
  if (minutes) return `${minutes} min ${secondsLabel}`;
  return secondsLabel;
}
