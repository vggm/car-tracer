# car-trace

Home-made telemetry for a Peugeot 307, shipped as the app **Telemetría 307**: know where the car is, keep the history of its trips and catch mechanical problems early. It uses the Android head unit the car already has, an ELM327 OBD2 adapter and a self-hosted server at home, with no paid services.

![Architecture](docs/architecture.svg)

## What it does

- **Tells you where the car is.** A Telegram bot answers `/donde` with the last position and whether the car is moving or parked.
- **Keeps the trip history.** Every trip can be reviewed with its route, distance, duration and engine data.
- **Watches the engine.** It reads RPM, speed, coolant temperature, load and fault codes through the ELM327.
- **Shows it all in a web panel.** Monthly figures, trips on a map with charts, fault codes and warnings, visible only inside the private network.
- **Loses nothing without coverage.** Readings wait on the tablet and are sent when the connection returns.
- **Stays at home.** The data lives on a self-hosted server; only the data entry point is reachable from the internet.

## How it works

1. The app starts by itself when the car is switched on and works in the background as a foreground service.
2. It reads the GPS position and the engine data (RPM, speed, temperature, load, fault codes) through the ELM327.
3. It stores each reading in a local queue and sends it to the server in batches. Without coverage, the data waits on the tablet and is sent later.
4. The server exposes only the data entry point to the internet, through Tailscale Funnel and protected with a token. Everything else stays inside the private network.
5. The API stores every record in SQLite. A Telegram bot of its own reads from there and answers `/donde` with the last position, saying whether the car is moving or parked.
6. The web panel is served by the same API and can be opened only over Tailscale.

## Tech stack

| Layer | Technology | Why |
| --- | --- | --- |
| Tablet app | Kotlin, Jetpack Compose, Room, OkHttp, coroutines | Classic Bluetooth, start on boot and background work are native to Android |
| Car data | ELM327 over OBD2, classic Bluetooth | Already proven on this car, with no wiring |
| Server | Python 3.12, FastAPI, pydantic, httpx, managed with uv | Reuses the backend of an earlier project |
| Storage | SQLite | Low data volume, and lighter on memory than PostgreSQL |
| Web panel | Static ES modules, Leaflet, uPlot | No build step; the libraries are vendored in the repo |
| Phone access | Telegram bot (long polling) | Only outbound connections, works without a VPN and can deliver alerts |
| Network | Tailscale, with Funnel for the ingest route only | Plain HTTPS from the tablet, with no open ports and no public IP |
| Deployment | Podman with `podman-compose`, two containers | One command brings up the API and the bot |

The reasoning behind each choice, and the options discarded, are in [03 · Architecture and decisions](docs/03-architecture-and-decisions.md).

## Status

| Piece | Status |
| --- | --- |
| Data contract tablet → server | Done ([`docs/contract/ingest-v1.md`](docs/contract/ingest-v1.md)) |
| Ingest server (FastAPI + SQLite) | Done and deployed |
| Telegram bot (`/donde`, `/trayectos`, `/estado`, `/averias`, `/escanear`, `/borrar_averias`) | Done and deployed |
| Android app (GPS, ELM327, queue, upload, live gauges and charts, fault codes, simulated mode) | Done; it starts by itself after the head unit sleeps |
| Test in the car with the real ELM327 | Done |
| Web panel with map, trips, charts, location, fault codes and warnings | Done |
| Push alerts on Telegram and maintenance reminders | Pending |

## Getting started

### Server

Requires Podman with `podman-compose` (or Docker Compose) and Tailscale.

```bash
cp .env.example .env    # fill in the ingest token, the bot token, the chat and the Tailscale IP
podman-compose up -d --build
```

The API listens on port 8090 of `127.0.0.1` and of the Tailscale IP, never on the LAN. So that the tablet can reach it from the internet, publish only the ingest route:

```bash
sudo tailscale funnel --bg --set-path /api/v1/ingest http://127.0.0.1:8090/api/v1/ingest
```

An ingest token can be generated with `python3 -c "import secrets; print(secrets.token_urlsafe(32))"`.

Tests:

```bash
cd server && uv run pytest
```

### Android app

```bash
cd android
./gradlew test assembleDebug
```

Setting up the environment, signing the release and installing on the tablet: [`docs/android-development.md`](docs/android-development.md) and [`docs/tablet-installation.md`](docs/tablet-installation.md).

### Trying it without a car

The app has a simulated mode that generates a made-up trip. From a computer it can also be simulated with:

```bash
CAR_TRACE_INGEST_TOKEN=<token> python3 tools/simulate_drive.py --url https://<server>/api/v1/ingest
```

## Repository layout

| Path | Content |
| --- | --- |
| `android/` | Android app in Kotlin with Jetpack Compose, Room, OkHttp and coroutines. minSdk 33, targetSdk 34 |
| `android/panel/` | The «Car Trace» phone app: opens the web panel full screen in a WebView and shows where the phone is relative to the parked car |
| `server/` | Ingest API, web panel (JSON API in `app/panel/`, static site in `app/web/`) and Telegram bot in Python 3.12 (FastAPI, pydantic, httpx), managed with uv |
| `docker-compose.yml` | Deployment of the two containers (`car-trace-api` and `car-trace-bot`) |
| `tools/simulate_drive.py` | Simulates a trip and sends it to the server (stdlib only) |
| `tools/seed_demo_db.py` | Creates a SQLite database with demo data to try the panel |
| `docs/` | Design, data contract and guides |

## Documentation

| Document | Content |
| --- | --- |
| [01 · Vision and scope](docs/01-vision-and-scope.md) | Goals, what is left out and which data matters |
| [02 · Hardware and vehicle](docs/02-hardware-and-vehicle.md) | Peugeot 307, Junsun tablet, ELM327 and the car's buses |
| [03 · Architecture and decisions](docs/03-architecture-and-decisions.md) | How the pieces fit and why each option was chosen |
| [04 · Limitations and possible solutions](docs/04-limitations-and-solutions.md) | Known or foreseeable problems and how to tackle them |
| [05 · Roadmap and open questions](docs/05-roadmap-and-open-questions.md) | Phases and what is still to be decided |
| [Ingest contract v1](docs/contract/ingest-v1.md) | Format of the batches, validation and server responses |
| [Web panel](docs/web-panel.md) | Views, base map, running it locally and the phone app |
| [Android development](docs/android-development.md) | Environment, build and signing of the app |
| [Tablet installation](docs/tablet-installation.md) | Installing the app and validating it in simulated mode |

<!-- readme-verified: 2026-12-08 @ 2b5483e -->
