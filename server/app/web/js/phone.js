// The phone's own position next to the car. Only inside the panel app, which hands
// this page a message port (delivered to the panel's origin alone); in a browser
// nothing here ever runs. The position stays in this page: never put it in a
// request, URL, log or storage.
import { el } from "./ui.js";
import { distanceM, bearingDeg, turnTo, phoneInfo, boundsAround, approxText, shouldGlide, glide } from "./locationlogic.js";

let port = null;
let listener = null; // the view on screen: { connected(), message(msg) }

window.addEventListener("message", (e) => {
  if (e.data !== "car-trace-phone" || !e.ports[0]) return;
  port = e.ports[0];
  port.onmessage = (m) => listener?.message(JSON.parse(m.data));
  listener?.connected();
});

const GLIDE_MAX_MS = 1000;
const ARROW = `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 2 5 21l7-4 7 4z"/></svg>`;

export function createPhoneView() {
  let car = null, card = null, map = null, mapCard = null;
  let perm = null, pos = null, angle = null;
  let active = false, fitted = false, touched = false;
  let layers = null, drawn = ""; // drawn: what the layers were last painted from
  // The dot: where it is on screen, the fix it is heading to and when that one came.
  let shown = null, goal = null, fixAt = 0, frame = 0, zooming = false;

  const block = el("div", { class: "loc-me" });
  const note = el("p", { class: "loc-nogps" });
  const arrow = el("div", { class: "loc-arrow" });
  arrow.innerHTML = ARROW;
  const title = el("div", { class: "loc-dist num" });
  const sub = el("div", { class: "loc-sub" });
  const near = el("div", { class: "loc-near" }, arrow, el("div", {}, title, sub));
  const onTouch = () => { touched = true; };
  // The phone's position and distance are shown only next to a parked car.
  const parked = () => car?.state === "parked" && !!car.point;

  const action = (text, message, cls) =>
    el("button", { class: cls, type: "button", onclick: () => port.postMessage(message) }, text);
  const text = (value) => el("p", { class: "loc-sub" }, value);
  // Rebuilt only when the permission state changes, not on every reading.
  const content = {
    prompt: action("Mostrar dónde estoy", "ask", "btn loc-ask"),
    denied: el("div", {}, text("Sin permiso para usar tu ubicación."), action("Abrir ajustes", "settings", "btn loc-ask")),
    off: text("La ubicación del móvil está desactivada."),
    searching: text("Buscando tu posición…"),
    near,
  };

  function stopGlide() {
    cancelAnimationFrame(frame);
    frame = 0;
  }

  // Never during a zoom: positions projected in the middle of a pinch land in the wrong place.
  function draw() {
    if (!layers || zooming) return;
    const at = [shown.lat, shown.lon];
    layers.acc.setLatLng(at);
    layers.dot.setLatLng(at);
    layers.line.setLatLngs([at, [car.point.lat, car.point.lon]]);
  }

  // Takes the dot from where it is on screen to a new fix.
  function moveTo(fix) {
    const from = shown, since = performance.now();
    const duration = Math.min(since - fixAt, GLIDE_MAX_MS);
    goal = fix;
    fixAt = since;
    stopGlide();
    const hidden = document.visibilityState === "hidden";
    const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (!shouldGlide(from, fix, { hidden, reducedMotion })) { shown = fix; return; }
    const step = (now) => {
      shown = glide(from, fix, now - since, duration);
      draw();
      frame = now - since < duration ? requestAnimationFrame(step) : 0;
    };
    frame = requestAnimationFrame(step);
  }

  function clearLayers() {
    stopGlide();
    shown = goal = null;
    drawn = "";
    if (layers) Object.values(layers).forEach((l) => l.remove());
    layers = null;
    mapCard?.classList.remove("loc-with-me");
  }

  function paintMap(info) {
    if (!map || !info?.map) { clearLayers(); return; }
    if (zooming) return; // painted again on zoomend
    const there = [car.point.lat, car.point.lon];
    // A new heading alone leaves the layers alone.
    const key = [pos.lat, pos.lon, pos.acc_m, ...there, info.line].join();
    if (key !== drawn) {
      drawn = key;
      if (!goal || goal.lat !== pos.lat || goal.lon !== pos.lon) moveTo(pos);
      if (!layers) {
        const at = [shown.lat, shown.lon];
        layers = {
          acc: L.circle(at, { radius: pos.acc_m, className: "loc-acc", interactive: false }).addTo(map),
          line: L.polyline([at, there], { className: "loc-line", interactive: false }),
          dot: L.circleMarker(at, { radius: 9, className: "loc-me-dot", interactive: false }).addTo(map),
        };
        mapCard.classList.add("loc-with-me");
      }
      layers.acc.setRadius(pos.acc_m);
      draw();
      if (info.line) layers.line.addTo(map);
      else layers.line.remove();
    }
    if (!fitted && !touched) {
      fitted = true;
      map.fitBounds(boundsAround(car.point, pos), { padding: [30, 30], maxZoom: 17 });
    }
  }

  function paint() {
    if (!port || !card || !parked()) {
      block.remove();
      note.remove();
      clearLayers();
      return;
    }
    note.textContent = approxText(car);
    if (note.textContent) card.insertBefore(note, card.querySelector(".loc-go")); // null: at the end
    else note.remove();

    let info = null;
    if (pos) {
      const distance = distanceM(pos, car.point);
      info = phoneInfo({ distance, acc: pos.acc_m, heading: pos.heading });
      title.textContent = info.title;
      sub.textContent = info.sub;
      arrow.hidden = !info.arrow;
      if (info.arrow) {
        angle = turnTo(angle, bearingDeg(pos, car.point) - pos.heading);
        arrow.style.transform = `rotate(${angle}deg)`;
      }
    }
    const shown = content[pos ? "near" : perm === "granted" ? "searching" : perm];
    if (!shown) block.remove();
    else {
      if (block.firstChild !== shown) block.replaceChildren(shown);
      if (card.firstChild !== block) card.prepend(block);
    }
    paintMap(info);
  }

  const onZoomStart = () => { zooming = true; };
  const onZoomEnd = () => { zooming = false; paint(); draw(); };

  function watch(m, on) {
    for (const type of ["pointerdown", "wheel", "keydown"]) {
      m.getContainer()[on ? "addEventListener" : "removeEventListener"](type, onTouch);
    }
    const listen = on ? "on" : "off";
    m[listen]("zoomstart", onZoomStart);
    m[listen]("zoomend", onZoomEnd);
  }

  // Sensors run only while there is a parked car to point at and the page is on screen.
  function start() {
    if (active || !port || !parked() || document.visibilityState === "hidden") return;
    active = true;
    port.postMessage("start");
  }

  function stop() {
    if (active) port.postMessage("stop");
    active = false;
  }

  const me = {
    connected() { active = false; start(); paint(); },
    message(msg) {
      if (msg.perm) { perm = msg.perm; if (perm !== "granted") pos = null; }
      else { perm = "granted"; pos = parked() ? msg : null; } // a late reading is dropped
      paint();
    },
  };
  listener = me;

  return {
    // Called after every repaint of the view; `newCard` is null when there is no data.
    update(data, newCard, newMap, newMapCard) {
      car = data;
      card = newCard;
      if (newMap !== map) {
        if (map) { watch(map, false); clearLayers(); }
        zooming = false;
        if (newMap) watch(newMap, true);
      }
      map = newMap;
      mapCard = newMapCard;
      if (parked()) start();
      else {
        stop();
        pos = null; // too old for the next parking
        fitted = false;
      }
      paint();
    },
    start,
    stop,
    close() {
      // A newer view may already own the port.
      if (listener === me) { stop(); listener = null; }
      stopGlide();
      if (map) watch(map, false);
      map = layers = null;
    },
  };
}
