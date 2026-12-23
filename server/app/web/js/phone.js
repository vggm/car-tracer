// The phone's own position next to the car. Only inside the panel app, which hands
// this page a message port (delivered to the panel's origin alone); in a browser
// nothing here ever runs. The position stays in this page: never put it in a
// request, URL, log or storage.
import { el } from "./ui.js";
import { distanceM, bearingDeg, turnTo, phoneInfo, boundsAround, approxText } from "./locationlogic.js";

let port = null;
let listener = null; // the view on screen: { connected(), message(msg) }

window.addEventListener("message", (e) => {
  if (e.data !== "car-trace-phone" || !e.ports[0]) return;
  port = e.ports[0];
  port.onmessage = (m) => listener?.message(JSON.parse(m.data));
  listener?.connected();
});

const ARROW = `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 2 5 21l7-4 7 4z"/></svg>`;

export function createPhoneView() {
  let car = null, card = null, map = null, mapCard = null;
  let perm = null, pos = null, angle = null;
  let active = false, fitted = false, touched = false;
  let layers = null;

  const block = el("div", { class: "loc-me" });
  const note = el("p", { class: "loc-nogps" });
  const arrow = el("div", { class: "loc-arrow" });
  arrow.innerHTML = ARROW;
  const title = el("div", { class: "loc-dist num" });
  const sub = el("div", { class: "loc-sub" });
  const near = el("div", { class: "loc-near" }, arrow, el("div", {}, title, sub));
  const onTouch = () => { touched = true; };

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

  function clearLayers() {
    if (layers) Object.values(layers).forEach((l) => l.remove());
    layers = null;
    mapCard?.classList.remove("loc-with-me");
  }

  function paintMap(info) {
    if (!map || !info?.map) { clearLayers(); return; }
    const me = [pos.lat, pos.lon], there = [car.point.lat, car.point.lon];
    if (!layers) {
      layers = {
        acc: L.circle(me, { radius: pos.acc_m, className: "loc-acc", interactive: false }).addTo(map),
        line: L.polyline([me, there], { className: "loc-line", interactive: false }),
        dot: L.circleMarker(me, { radius: 9, className: "loc-me-dot", interactive: false }).addTo(map),
      };
      mapCard.classList.add("loc-with-me");
    }
    layers.acc.setLatLng(me).setRadius(pos.acc_m);
    layers.dot.setLatLng(me);
    layers.line.setLatLngs([me, there]);
    if (info.line) layers.line.addTo(map);
    else layers.line.remove();
    if (!fitted && !touched && car.state !== "moving") {
      fitted = true;
      map.fitBounds(boundsAround(car.point, pos), { padding: [30, 30], maxZoom: 17 });
    }
  }

  function paint() {
    if (!port || !card || !car?.point) {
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
      info = phoneInfo({ distance, acc: pos.acc_m, heading: pos.heading, moving: car.state === "moving" });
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

  // Sensors run only while there is a car to point at and the page is on screen.
  function start() {
    if (active || !port || !car?.point || document.visibilityState === "hidden") return;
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
      else { perm = "granted"; pos = msg; }
      paint();
    },
  };
  listener = me;

  return {
    // Called after every repaint of the view; `newCard` is null when there is no data.
    update(data, newCard, newMap, newMapCard) {
      car = data;
      card = newCard;
      if (newMap && newMap !== map) {
        for (const type of ["pointerdown", "wheel", "keydown"]) newMap.getContainer().addEventListener(type, onTouch);
      }
      map = newMap;
      mapCard = newMapCard;
      if (car.point) start(); else stop();
      paint();
    },
    start,
    stop,
    close() {
      // A newer view may already own the port.
      if (listener === me) { stop(); listener = null; }
      layers = null;
    },
  };
}
