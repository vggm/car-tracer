import logging
import os
import threading
import time
from collections.abc import Callable
from pathlib import Path

import httpx
from fastapi import FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from app.config import Settings
from app.db import ThreadLocalConnections, connect
from app.drawn_track import TrackDrawer
from app.funnel_guard import FunnelGuardMiddleware
from app.ingest import router
from app.panel import api as panel_api
from app.panel.api import router as panel_router
from app.panel.tiles import tiles_router
from app.tiles import TileCache
from app.trip_cache import TripCache

WEB_DIR = Path(__file__).parent / "web"
log = logging.getLogger(__name__)


def now_ms() -> int:
    return int(time.time() * 1000)


def _warm(app: FastAPI) -> None:
    """Fill the trip cache and alerts memo so the first panel request is fast."""
    try:
        panel_api._alerts(app.state, app.state.readers.get())
    except Exception:
        log.exception("cache warm-up failed")


class _OptionalDirStaticFiles(StaticFiles):
    """StaticFiles that answers 404 (not RuntimeError) when the directory is absent."""

    async def check_config(self) -> None:
        return None


# The web app has no build step or hashed filenames, and the Android WebView's
# heuristic caching kept serving old ES modules for hours after a deploy.
# no-cache = the client may store it but must revalidate (ETag -> 304) every time.
_NO_CACHE = {"Cache-Control": "no-cache"}


class _NoCacheStaticFiles(StaticFiles):
    def file_response(self, *args, **kwargs):
        response = super().file_response(*args, **kwargs)
        response.headers["Cache-Control"] = "no-cache"
        return response


def create_app(
    settings: Settings,
    clock: Callable[[], int] = now_ms,
    http: httpx.Client | None = None,
    warm: bool = False,
) -> FastAPI:
    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
    app.state.settings = settings
    app.state.clock = clock
    app.state.db = connect(settings.db_path)
    app.state.readers = ThreadLocalConnections(settings.db_path)
    app.add_middleware(FunnelGuardMiddleware)
    app.state.trip_cache = TripCache()
    app.state.alerts_memo = None
    if warm:
        threading.Thread(target=_warm, args=(app,), daemon=True, name="warm-cache").start()
    app.include_router(router)
    app.include_router(panel_router)
    tile_dir = Path(os.environ.get("CAR_TRACE_TILE_DIR")
                    or Path(settings.db_path).parent / "tiles")
    tile_dir.mkdir(parents=True, exist_ok=True)
    app.include_router(tiles_router(TileCache(tile_dir, http or httpx.Client())))
    map_dir = Path(os.environ.get("CAR_TRACE_MAP_DIR")
                   or Path(settings.db_path).parent / "maps")
    track_dir = Path(os.environ.get("CAR_TRACE_TRACK_DIR")
                     or Path(settings.db_path).parent / "tracks")
    app.state.draw_track = TrackDrawer(map_dir / "spain.pmtiles", track_dir)
    app.mount("/maps", _OptionalDirStaticFiles(directory=map_dir, check_dir=False), name="maps")
    app.mount("/static", _NoCacheStaticFiles(directory=WEB_DIR), name="static")

    @app.get("/", include_in_schema=False)
    def index():
        return FileResponse(WEB_DIR / "index.html", headers=_NO_CACHE)

    @app.get("/healthz")
    async def healthz():
        return {"ok": True}

    return app
