# Web panel

A read-only panel served by the `api` container, with no login:

- **Overview (Resumen):** the month's figures (km, trips and time at the wheel), a heat map of the last year and bars for the last 12 months.
- **Trips (Trayectos):** list and detail with a map of the route and synchronised charts. Consecutive trips separated by a stop of up to 3 h (midnight included) form one journey by themselves. «Separar aquí», on each stop of a journey, separates it there, and «Unir», in the list, joins it again or links trips across a longer stop. Trips themselves never change; only these exceptions are stored (`journey_cuts` and `journeys`), and the Telegram bot shows the same journeys.
- **Fault codes (Averías):** active and pending codes, with history.
- **Warnings (Avisos):** six kinds derived from the data: new fault code, hot engine, low battery, abnormal charging voltage, trip without engine data and missing data.
- **Location (Ubicación):** where the car is now. Parked, it shows the spot, a button to get directions and another to share it (see below); moving, it shows the live position with speed and rpm. In the phone app it also shows where you are relative to the parked car (see below).

It opens at `http://<tailscale-ip>:8090/` and is reachable only through Tailscale: Funnel exposes the ingest route alone and any other returns 404. The maps use OpenStreetMap tiles downloaded by the server; the browser never connects to OSM.

**Own base map:** by default the trip map uses a Protomaps vector extract (mainland Spain and the Balearic Islands, maximum zoom 14, about 1.7 GB) served by the API itself from `data/maps/spain.pmtiles` (`/maps/spain.pmtiles`, with Range requests). It is not in git; to (re)generate it with the `pmtiles` CLI:

```
pmtiles extract https://build.protomaps.com/<YYYYMMDD>.pmtiles data/maps/spain.pmtiles --bbox=-9.6,35.9,4.5,43.9 --maxzoom=14
```

Without the file, the panel uses OSM only. A «Protomaps / OSM» selector over the map remembers the chosen layer. The sun/moon button in the bar switches between light and dark theme (by default it follows the system) and remembers the choice.

**Dragging the map:** maps are made with `createMap` (`js/basemap.js`), which paints one extra screen of lines on each side and loads tiles while the finger moves. Leaflet's defaults cut the lines at 10 % beyond the view and, on phones, load tiles only when the finger lifts.

**Drawn track:** the line on the map, and the bot's route image, is a cleaned copy of the GPS points, made in two steps:

1. `server/app/smooth.py` removes zigzags and turns each stop into a single spot.
2. `server/app/street_match.py` fits it to the streets of the own base map, which `vector_map.py` reads from `spain.pmtiles`. It picks the most likely street from the position, the heading and how the streets connect. Where there is no street nearby, such as an unmapped car park, the smoothed line is kept. With very bad GPS it can still choose a neighbouring street.

It applies to old trips too. The stored points never change, and trip km, speeds and statistics use the original ones; only the approximate figures of a range selected on the chart come from the drawn line. The first time a trip is opened the server takes about half a second to fit it (about 4 s for a very long one). The result is then kept in `data/tracks/` (`CAR_TRACE_TRACK_DIR`), one file per trip; it is redone when the trip gets new points, the map file changes or `VERSION` in `drawn_track.py` goes up, and the folder can be deleted at any time. Without the map file only the first step is done.

To try it locally with demo data:

```bash
cd server
uv run python ../tools/seed_demo_db.py /tmp/demo.db
CAR_TRACE_INGEST_TOKEN=demo CAR_TRACE_DB=/tmp/demo.db CAR_TRACE_TZ=Europe/Madrid uv run python -m app
```

The panel is then at `http://localhost:8000/`. To see the vector map locally add `CAR_TRACE_MAP_DIR=<dir with spain.pmtiles>`; without it only OSM is used and tracks are not fitted to the streets.

## Phone app for the panel

GrapheneOS does not install the site as an app, so `android/panel` is a minimal wrapper: a full-screen WebView with the panel. Links to other sites open in the browser. Without a connection to the panel it shows a notice with «Reintentar». Changes to the site arrive without rebuilding the APK.

**Where the phone is.** The panel is plain HTTP, so the browser offers no geolocation; in a normal browser the location view has nothing extra. In the app, the view shows «Mostrar dónde estoy» until the location permission is granted and afterwards starts by itself. It shows the distance to the car, the walking time and an arrow that follows the phone's compass, and up to 2 km a blue dot with its accuracy circle and a dotted line to the car. The dot glides from one position to the next. All of this appears only while the car is parked: in any other state (moving, stopped, ignition on or no signal) the view shows just the car and the app stops the location and the compass. The car counts as parked 5 minutes after its last data. While it is moving the map follows the car until you touch it; opening the view again makes it follow once more. If the parked car's last GPS point is over 2 minutes older than its last data, or worse than 30 m, the app says the position is approximate.

The position never leaves the phone: no request, URL, log or storage carries it. The app hands the page a message port with `WebView.postWebMessage`, which only delivers it to the panel's own origin, and runs location and compass only while the location view is on screen and the car is parked. The map is fitted with the car in the centre, so the tiles asked from the server depend on the distance to the phone, not on the direction.

**Sharing the parked car.** «Compartir ubicación» sends a short text with a Google Maps link to the parked spot, so the other person needs neither the panel nor Tailscale. It is a fixed point, not live tracking, and never includes the phone's position; when the car's position is approximate the text says so. In the app (0.3.0 or later) it opens Android's share sheet: the page links to `cartrace://share?text=…`, which the app intercepts, and knows it can from the `CarTracePanel/` token in the user agent. In a browser or an older app the button copies the text instead.

The panel URL does not go into git: it is set in `android/local.properties` (`panel.url=http://<tailscale-host>:8090/`) and is the only host the app allows HTTP without TLS for. To build the signed APK:

```bash
cd android
./gradlew :panel:assembleRelease
```
