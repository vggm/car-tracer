import test from "node:test";
import assert from "node:assert/strict";
import {
  isLive, stateLabel, directionsUrl, subtitle, agoText,
  distanceM, bearingDeg, turnTo, phoneInfo, boundsAround, approxText, shouldGlide, glide,
  shareText, shareHref,
} from "../../app/web/js/locationlogic.js";

test("isLive", () => {
  for (const s of ["moving", "idle", "engine_off", "stopped"]) assert.equal(isLive(s), true, s);
  for (const s of ["parked", "no_signal", "no_data", "x", undefined]) assert.equal(isLive(s), false, String(s));
});

test("stateLabel", () => {
  assert.equal(stateLabel("moving"), "En marcha");
  assert.equal(stateLabel("idle"), "Parado, motor encendido");
  assert.equal(stateLabel("engine_off"), "Contacto puesto, motor apagado");
  assert.equal(stateLabel("stopped"), "Parado");
  assert.equal(stateLabel("parked"), "Aparcado");
  assert.equal(stateLabel("no_signal"), "Sin señal");
  assert.equal(stateLabel("no_data"), "Sin datos");
});

test("directionsUrl android", () => {
  const u = directionsUrl(40.4168, -3.7038, "Mozilla/5.0 (Linux; Android 14) Chrome");
  assert.equal(u, "geo:40.416800,-3.703800?q=40.416800,-3.703800(Coche)");
});

test("directionsUrl other", () => {
  const u = directionsUrl(40.4168, -3.7038, "Mozilla/5.0 (X11; Linux x86_64)");
  assert.equal(u, "https://www.openstreetmap.org/?mlat=40.416800&mlon=-3.703800#map=18/40.416800/-3.703800");
});

test("agoText", () => {
  assert.equal(agoText(10_000, 16_000), "hace 6 s");
  assert.equal(agoText(0, 5 * 60_000), "hace 5 min");
  assert.equal(agoText(0, (2 * 60 + 15) * 60_000), "hace 2 h 15 min");
  assert.equal(agoText(0, 3 * 3600_000), "hace 3 h");
  assert.equal(agoText(0, 2 * 86400_000), "hace 2 días");
  assert.equal(agoText(0, 86400_000), "hace 1 día");
  assert.equal(agoText(5000, 1000), "hace 0 s");
});

test("subtitle", () => {
  const now = Date.parse("2026-01-15T12:00:00Z");
  const last = now - 6000;
  assert.equal(subtitle({ state: "moving", last_ts: last }, now), "Último dato hace 6 s");
  assert.match(subtitle({ state: "parked", last_ts: now - 3600_000 }, now), /^Desde las \d\d:\d\d · hace 1 h$/);
  assert.match(subtitle({ state: "no_signal", last_ts: now - 3600_000 }, now), /^Desde las \d\d:\d\d · iba en marcha$/);
  assert.equal(subtitle({ state: "no_data", last_ts: null }, now), "");
  assert.equal(subtitle({ state: "parked", last_ts: null }, now), "");
});

// Invented coordinates.
const CAR = { lat: 10, lon: 20 };

test("distanceM", () => {
  assert.equal(distanceM(CAR, CAR), 0);
  assert.ok(Math.abs(distanceM(CAR, { lat: 10.001, lon: 20 }) - 111.2) < 0.1);
});

test("bearingDeg: 0 is north, clockwise", () => {
  assert.ok(Math.abs(bearingDeg(CAR, { lat: 10.001, lon: 20 })) < 0.01);
  assert.ok(Math.abs(bearingDeg(CAR, { lat: 10, lon: 20.001 }) - 90) < 0.01);
  assert.ok(Math.abs(bearingDeg(CAR, { lat: 9.999, lon: 20 }) - 180) < 0.01);
  assert.ok(Math.abs(bearingDeg(CAR, { lat: 10, lon: 19.999 }) - 270) < 0.01);
});

test("turnTo takes the short way round", () => {
  assert.equal(turnTo(350, 10), 370);
  assert.equal(turnTo(10, 350), -10);
  assert.equal(turnTo(370, 20), 380);
  assert.equal(turnTo(null, 270), -90);
});

test("phoneInfo texts", () => {
  const far = (distance, extra = {}) => phoneInfo({ distance, acc: 5, heading: 0, ...extra });
  assert.equal(far(140).title, "A 140 m del coche");
  assert.equal(far(140).sub, "2 min andando · sigue la flecha");
  assert.equal(far(20).sub, "1 min andando · sigue la flecha");
  assert.equal(far(999.4).title, "A 999 m del coche");
  assert.equal(far(999.6).title, "A 1,0 km del coche");
  assert.equal(far(1240).title, "A 1,2 km del coche");
  assert.equal(far(140, { heading: null }).sub, "2 min andando");
});

test("phoneInfo next to the car", () => {
  const at = (distance, acc) => phoneInfo({ distance, acc, heading: 0 });
  assert.equal(at(15, 5).title, "Estás junto al coche");
  assert.equal(at(15, 5).sub, "");
  assert.equal(at(16, 5).near, false);
  assert.equal(at(25, 30).near, true);
  assert.equal(at(31, 30).near, false);
  assert.equal(at(25, 31).near, false); // too vague to say so
  assert.equal(at(15, 200).near, true);
});

test("phoneInfo arrow, line and map", () => {
  const base = { distance: 140, acc: 5, heading: 30 };
  const on = phoneInfo(base);
  assert.deepEqual([on.arrow, on.line, on.map], [true, true, true]);
  assert.equal(phoneInfo({ ...base, heading: null }).arrow, false);
  assert.equal(phoneInfo({ ...base, distance: 10 }).line, false);

  const limit = phoneInfo({ ...base, distance: 2000 });
  assert.equal(limit.map, true);
  const beyond = phoneInfo({ ...base, distance: 2001 });
  assert.deepEqual([beyond.arrow, beyond.line, beyond.map, beyond.sub], [false, false, false, ""]);
  assert.equal(beyond.title, "A 2,0 km del coche");
});

test("boundsAround keeps the car in the centre, so the view does not give away the phone's direction", () => {
  const phone = { lat: 10.001, lon: 19.998 };
  const [[s, w], [n, e]] = boundsAround(CAR, phone);
  assert.ok(Math.abs((s + n) / 2 - CAR.lat) < 1e-9 && Math.abs((w + e) / 2 - CAR.lon) < 1e-9);
  assert.ok(s <= phone.lat && phone.lat <= n && w <= phone.lon && phone.lon <= e);
});

test("approxText: only when parked with a stale or vague point", () => {
  const last = Date.parse("2026-01-15T12:00:00Z");
  const d = (state, age, acc) => ({ state, last_ts: last, point: { ts: last - age, acc_m: acc } });
  assert.equal(approxText(d("parked", 120_000, 30)), "");
  assert.match(approxText(d("parked", 120_001, 5)), /^Posición aproximada: última señal GPS a las \d\d:\d\d$/);
  assert.notEqual(approxText(d("parked", 0, 31)), "");
  assert.equal(approxText(d("moving", 600_000, 45)), "");
  assert.equal(approxText({ state: "parked", last_ts: last, point: null }), "");
});

test("shareText: the car's position, saying when it is approximate", () => {
  const last = Date.parse("2026-01-15T12:00:00Z");
  const d = (acc_m) => ({ state: "parked", last_ts: last, point: { ...CAR, ts: last, acc_m } });
  const url = "https://www.google.com/maps/search/?api=1&query=10.000000,20.000000";
  assert.equal(shareText(d(5)), `El coche está aparcado aquí: ${url}`);
  assert.equal(shareText(d(45)), `El coche está aparcado aquí (posición aproximada): ${url}`);
});

test("shareHref: only for an app that says it can share", () => {
  const text = "a b: https://x/?api=1&query=10,20";
  assert.equal(shareHref(text, "Mozilla/5.0 (Linux; Android 14) CarTracePanel/2"), `cartrace://share?text=${encodeURIComponent(text)}`);
  assert.equal(shareHref(text, "Mozilla/5.0 (Linux; Android 14) Chrome"), null);
});

test("glide: linear from start to end, clamped outside", () => {
  const from = { lat: 10, lon: 20 }, to = { lat: 10.001, lon: 19.998 };
  const near = (a, b) => assert.ok(Math.abs(a.lat - b.lat) < 1e-9 && Math.abs(a.lon - b.lon) < 1e-9, JSON.stringify(a));
  near(glide(from, to, 0, 1000), from);
  near(glide(from, to, 500, 1000), { lat: 10.0005, lon: 19.999 });
  near(glide(from, to, 1000, 1000), to);
  near(glide(from, to, -20, 1000), from);
  near(glide(from, to, 5000, 1000), to);
  near(glide(from, to, 0, 0), to);
});

test("shouldGlide: otherwise the dot jumps", () => {
  const to = { lat: 10.001, lon: 20 };
  const seen = { hidden: false, reducedMotion: false };
  assert.equal(shouldGlide(CAR, to, seen), true);
  assert.equal(shouldGlide(null, to, seen), false); // first fix
  assert.equal(shouldGlide(CAR, to, { ...seen, hidden: true }), false);
  assert.equal(shouldGlide(CAR, to, { ...seen, reducedMotion: true }), false);
  assert.equal(shouldGlide(CAR, { lat: 10.00179, lon: 20 }, seen), true); // 199 m
  assert.equal(shouldGlide(CAR, { lat: 10.00181, lon: 20 }, seen), false); // 201 m
});
