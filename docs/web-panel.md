# Web panel

A read-only panel served by the `api` container, with no login:

- **Overview (Resumen):** the month's figures (km, trips and time at the wheel), a heat map of the last year and bars for the last 12 months.
- **Trips (Trayectos):** list and detail with a map of the route and synchronised charts. Consecutive trips separated by a stop of up to 3 h (midnight included) form one journey by themselves. «Separar aquí», on each stop of a journey, separates it there, and «Unir», in the list, joins it again or links trips across a longer stop. Trips themselves never change; only these exceptions are stored (`journey_cuts` and `journeys`), and the Telegram bot shows the same journeys.
- **Fault codes (Averías):** active and pending codes, with history.
- **Warnings (Avisos):** six kinds derived from the data: new fault code, hot engine, low battery, abnormal charging voltage, trip without engine data and missing data.
- **Location (Ubicación):** where the car is now. Parked, it shows the spot and a button to get directions; moving, it shows the live position with speed and rpm.

It opens at `http://<tailscale-ip>:8090/` and is reachable only through Tailscale: Funnel exposes the ingest route alone and any other returns 404. The maps use OpenStreetMap tiles downloaded by the server; the browser never connects to OSM.

**Own base map:** by default the trip map uses a Protomaps vector extract (mainland Spain and the Balearic Islands, maximum zoom 14, about 1.7 GB) served by the API itself from `data/maps/spain.pmtiles` (`/maps/spain.pmtiles`, with Range requests). It is not in git; to (re)generate it with the `pmtiles` CLI:

```
pmtiles extract https://build.protomaps.com/<YYYYMMDD>.pmtiles data/maps/spain.pmtiles --bbox=-9.6,35.9,4.5,43.9 --maxzoom=14
```

Without the file, the panel uses OSM only. A «Protomaps / OSM» selector over the map remembers the chosen layer. The sun/moon button in the bar switches between light and dark theme (by default it follows the system) and remembers the choice.

To try it locally with demo data:

```bash
cd server
uv run python ../tools/seed_demo_db.py /tmp/demo.db
CAR_TRACE_INGEST_TOKEN=demo CAR_TRACE_DB=/tmp/demo.db CAR_TRACE_TZ=Europe/Madrid uv run python -m app
```

The panel is then at `http://localhost:8000/`. To see the vector map locally add `CAR_TRACE_MAP_DIR=<dir with spain.pmtiles>`; without it only OSM is used.

## Phone app for the panel

GrapheneOS does not install the site as an app, so `android/panel` is a minimal wrapper: a full-screen WebView with the panel. Links to other sites open in the browser. Without a connection to the panel it shows a notice with «Reintentar». Changes to the site arrive without rebuilding the APK.

The panel URL does not go into git: it is set in `android/local.properties` (`panel.url=http://<tailscale-host>:8090/`) and is the only host the app allows HTTP without TLS for. To build the signed APK:

```bash
cd android
./gradlew :panel:assembleRelease
```
