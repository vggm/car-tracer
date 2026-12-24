// Lógica pura de la vista Ubicación (sin DOM ni Leaflet, para poder probarla en node).
import { hhmm, n1 } from "./fmt.js";

const LIVE = new Set(["moving", "idle", "engine_off", "stopped"]);
const LABELS = {
  moving: "En marcha",
  idle: "Parado, motor encendido",
  engine_off: "Contacto puesto, motor apagado",
  stopped: "Parado",
  parked: "Aparcado",
  no_signal: "Sin señal",
  no_data: "Sin datos",
};

export const isLive = (state) => LIVE.has(state);
export const stateLabel = (state) => LABELS[state] ?? "";

// "hace 6 s", "hace 5 min", "hace 2 h 15 min", "hace 1 día".
export function agoText(ts, now) {
  const s = Math.max(0, Math.floor((now - ts) / 1000));
  if (s < 60) return `hace ${s} s`;
  const min = Math.floor(s / 60);
  if (min < 60) return `hace ${min} min`;
  const h = Math.floor(min / 60);
  if (h < 24) return min % 60 ? `hace ${h} h ${min % 60} min` : `hace ${h} h`;
  const d = Math.floor(h / 24);
  return d === 1 ? "hace 1 día" : `hace ${d} días`;
}

const c6 = (x) => Number(x).toFixed(6);

export function directionsUrl(lat, lon, ua = "") {
  const la = c6(lat), lo = c6(lon);
  if (/Android/i.test(ua)) return `geo:${la},${lo}?q=${la},${lo}(Coche)`;
  return `https://www.openstreetmap.org/?mlat=${la}&mlon=${lo}#map=18/${la}/${lo}`;
}

export function subtitle(data, now) {
  const ts = data.last_ts;
  if (ts === null || ts === undefined) return "";
  if (isLive(data.state)) return `Último dato ${agoText(ts, now)}`;
  if (data.state === "parked") return `Desde las ${hhmm(ts)} · ${agoText(ts, now)}`;
  if (data.state === "no_signal") return `Desde las ${hhmm(ts)} · iba en marcha`;
  return "";
}

// Posición del móvil (app del panel). Todo se calcula en el teléfono.
const MAP_MAX_M = 2000;
const NEAR_M = 15;
const NEAR_MAX_ACC_M = 30;
const WALK_M_PER_MIN = 80;
const GPS_GAP_MS = 120_000; // igual que GPS_GAP_MS en app/location.py
const DOUBT_ACC_M = 30;

const rad = (d) => (d * Math.PI) / 180;

export function distanceM(a, b) {
  const h = Math.sin(rad(b.lat - a.lat) / 2) ** 2
    + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(rad(b.lon - a.lon) / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
}

// Initial bearing in degrees, 0 = north, clockwise.
export function bearingDeg(from, to) {
  const p1 = rad(from.lat), p2 = rad(to.lat), dl = rad(to.lon - from.lon);
  const deg = Math.atan2(Math.sin(dl) * Math.cos(p2),
    Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)) * 180 / Math.PI;
  return (deg + 360) % 360;
}

// Next CSS rotation for `target`, turning the short way from `prev` (null the first time).
export function turnTo(prev, target) {
  const from = prev ?? 0;
  return from + ((((target - from) % 360) + 540) % 360) - 180;
}

export function phoneInfo({ distance, acc, heading }) {
  const m = Math.round(distance);
  const near = distance <= NEAR_M || (acc <= NEAR_MAX_ACC_M && distance <= acc);
  const map = distance <= MAP_MAX_M;
  const arrow = map && heading !== null && heading !== undefined;
  const title = near ? "Estás junto al coche" : `A ${m < 1000 ? `${m} m` : `${n1(distance / 1000)} km`} del coche`;
  const walk = `${Math.max(1, Math.round(distance / WALK_M_PER_MIN))} min andando`;
  const sub = near || !map ? "" : arrow ? `${walk} · sigue la flecha` : walk;
  return { title, sub, near, map, arrow, line: map && !near };
}

// Bounds holding both points with the car in the centre: the map tiles requested
// from the server then depend on how far the phone is, not on where it is.
export function boundsAround(car, phone) {
  const dLat = Math.abs(phone.lat - car.lat), dLon = Math.abs(phone.lon - car.lon);
  return [[car.lat - dLat, car.lon - dLon], [car.lat + dLat, car.lon + dLon]];
}

export function approxText({ state, last_ts, point }) {
  if (state !== "parked" || !point) return "";
  if (last_ts - point.ts <= GPS_GAP_MS && point.acc_m <= DOUBT_ACC_M) return "";
  return `Posición aproximada: última señal GPS a las ${hhmm(point.ts)}`;
}

// What gets shared: where the car is, never where the phone is.
export function shareText(data) {
  const url = `https://www.google.com/maps/search/?api=1&query=${c6(data.point.lat)},${c6(data.point.lon)}`;
  const doubt = approxText(data) ? " (posición aproximada)" : "";
  return `El coche está aparcado aquí${doubt}: ${url}`;
}

// The panel is plain HTTP (no navigator.share): the app opens the share sheet on this link.
export function shareHref(text, ua) {
  return /CarTracePanel\//.test(ua) ? `cartrace://share?text=${encodeURIComponent(text)}` : null;
}

// The dot glides to a new fix, unless there is nothing on screen to start from,
// nobody would see it, motion is unwanted or the jump is too long.
const JUMP_M = 200;

export function shouldGlide(from, to, { hidden, reducedMotion }) {
  return !!from && !hidden && !reducedMotion && distanceM(from, to) <= JUMP_M;
}

// Where the dot is `elapsed` ms into a linear glide of `duration` ms.
export function glide(from, to, elapsed, duration) {
  const k = elapsed >= duration ? 1 : Math.max(0, elapsed / duration);
  return { lat: from.lat + (to.lat - from.lat) * k, lon: from.lon + (to.lon - from.lon) * k };
}
