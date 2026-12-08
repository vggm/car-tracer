# 03 · Architecture and decisions

## How the pieces fit together

```
┌─────────── Car ───────────┐               ┌──────────── Homelab ────────────┐
│ ELM327 ──Bluetooth──► App │──HTTPS+token─►│ Data ingestion ──────► Database │
│             (GPS, queue)  │   (Funnel)    │                           │     │
└───────────────────────────┘               │ API + web panel ◄─────────┘│    │
                                            │ Telegram bot ◄─────────────┘    │
                                            └─────────────────────────────────┘
Your browser ──Tailscale──► web panel
Your phone ◄──► Telegram ◄── bot (outbound connection from home)
```

The tablet only sends data outwards. The only thing reachable from the internet is the data ingestion endpoint, protected with a token. The panel is visible only from devices on the Tailscale network, and it is the bot that connects to Telegram, so it opens no ports at home.

## Decisions and discarded alternatives

### Source of the car's data

| Option | Assessment |
| --- | --- |
| **ELM327 over OBD2 (chosen)** | Already tested with Car Scanner and without touching any wiring. Limited to generic OBD2 and slow because of the K-line |
| Comfort CAN bus with an ESP32 or USB-CAN | Would give trip-computer data, but needs electronics and reverse engineering. Remains a future improvement |
| Data from the Junsun's CANBUS box | Discarded: Junsun does not expose it to other apps |

### Technology of the tablet app

| Option | Assessment |
| --- | --- |
| **Native Kotlin app (chosen)** | The critical parts (classic Bluetooth, start on boot, background work) are native to Android. The app is small and has almost no interface |
| Web / PWA | Discarded: Web Bluetooth only speaks BLE (the ELM is classic), a web page does not start by itself and Android suspends it in the background |
| Hybrid with Capacitor | Discarded: the automatic start, the background service and the reconnection would have to be written in Kotlin anyway, with two technologies instead of one |
| Python on the tablet (the previous project) | Discarded: python-obd uses a serial port that does not exist on Android without root |

### What to do with the previous project

The `ocdb-dashboard-app` project (FastAPI + python-obd + React, designed for a PC) does not fit on the tablet, but much of it is reused. The **FastAPI backend** becomes the home server (its roadmap already foresaw a phase of syncing with a server). The **React frontend** was not reused in the end: the panel is a static site with no build step. The **logic** (list of PIDs, fault-code reading, a simulated mode for developing without the car) moves into the Kotlin app. The consumption calculation needs reviewing: if its last resort is to estimate from the air flow (MAF), in a diesel it gives badly wrong values.

### How the tablet reaches the server

| Option | Assessment |
| --- | --- |
| **Tailscale Funnel for data ingestion only (chosen)** | The tablet makes ordinary HTTPS requests, with no VPN. Funnel routes internet traffic to a local service through Tailscale's servers, with an automatic certificate and without opening ports or having a public IP. Encryption terminates in the homelab |
| Tailscale installed on the tablet | Valid and more private, but adds another app that must start by itself and stay alive on the Junsun |

Funnel makes the service **reachable by anyone who knows the URL**, which is why only data ingestion is exposed, protected with a token, and never the panel. If the panel were ever wanted without a VPN, it would need a robust login added.

### How to check from the phone

| Option | Assessment |
| --- | --- |
| **Telegram bot (chosen)** | The bot asks Telegram for new messages (long polling), so it only makes outbound connections. It allows queries (`/donde`, `/estado`, last trip, fault codes) and automatic alerts |
| A mobile app of our own | Discarded: a whole project for something the bot covers |
| Mobile view of the panel | Possible, but requires being connected to Tailscale |

The bot must answer only the owner's chat. Bear in mind that chats with bots are not end-to-end encrypted: Telegram can see the locations it sends.

### How to know where the car is parked

| Option | Assessment |
| --- | --- |
| **The server decides (chosen)** | If it stops receiving data for a few minutes, the car is parked at the last valid GPS point received |
| The tablet decides on reaching 0 km/h | Discarded: the tablet can power down without managing to send anything |

## What each part does (without implementation detail)

**Tablet app.** Starts by itself when the car is switched on and works in the background without interfering with the tablet. Reads the GPS and the ELM327, stores everything in a local queue so that nothing is lost without coverage, and sends it to the server in batches. It has a status and settings screen (server, token, adapter) and a simulated mode for developing without the car.

**Server.** Receives and stores the data; tolerates resends without duplicating. Calculates the trips, the state (moving or parked, and where), the alerts (new fault code, low voltage, high temperature, adapter that will not connect, maintenance due) and the mileage for maintenance.

**Web panel.** Map with the position or the parking spot, list of trips with route and charts, fault codes and alerts, and maintenance.

The panel is already implemented inside the `api` container: a read-only JSON API (`/api/panel/*`) and a static site with no build step (ES modules, with Leaflet and uPlot vendored in the repository). The OpenStreetMap tiles go through the server (`/tiles`, with a cache shared with the bot), so the browser never talks to OSM. Trips are calculated on the fly, with an in-memory cache per session, and the panel's reads use one SQLite connection per thread.

**Bot.** Quick queries from the phone and delivery of alerts.
