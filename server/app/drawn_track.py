"""The track to draw: smoothed, fitted to the streets of the base map and cached per trip.

Drawing only. Without a map, or if the fit fails, the smoothed track is drawn."""
import json
import logging
import os
import tempfile
from pathlib import Path

from app.location import GpsPoint
from app.smooth import smooth_track
from app.street_match import match_track
from app.vector_map import VectorMap

log = logging.getLogger(__name__)

VERSION = 1  # bump when the drawing changes, to discard cached tracks


def _rows(points: list[GpsPoint]) -> list[list]:
    return [[round(p.lat, 6), round(p.lon, 6), p.ts] for p in points]


def _points(rows: list[list]) -> list[GpsPoint]:
    return [GpsPoint(ts, lat, lon, 0.0, None) for lat, lon, ts in rows]


def _read(path: Path, key: list[int]) -> list[GpsPoint] | None:
    try:
        data = json.loads(path.read_text())
        return _points(data["points"]) if data["key"] == key else None
    except (OSError, ValueError, KeyError, TypeError):
        return None


def _write(path: Path, key: list[int], rows: list[list]) -> None:
    """Atomic: the API and the bot share the cache directory."""
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=path.parent, suffix=".tmp")
        try:
            with os.fdopen(fd, "w") as f:
                json.dump({"key": key, "points": rows}, f)
            os.replace(tmp, path)
        finally:
            Path(tmp).unlink(missing_ok=True)
    except OSError as e:
        log.warning("track cache write failed: %s", type(e).__name__)


class TrackDrawer:
    def __init__(self, map_path: Path, cache_dir: Path) -> None:
        self.map_path = map_path
        self.cache_dir = cache_dir

    def __call__(self, points: list[GpsPoint]) -> list[GpsPoint]:
        if len(points) < 3:
            return smooth_track(points)
        try:
            stat = self.map_path.stat()
            key = [VERSION, points[-1].ts, len(points), stat.st_size, stat.st_mtime_ns]
            path = self.cache_dir / f"{points[0].ts}.json"
            cached = _read(path, key)
            if cached is not None:
                return cached
            smoothed = smooth_track(points)
            matched = match_track(points, smoothed, VectorMap(self.map_path).roads)
            rows = _rows(smoothed if matched is None else matched)
        except Exception as e:
            # type name only: the message may hold coordinates
            log.warning("street matching failed: %s", type(e).__name__)
            return smooth_track(points)
        _write(path, key, rows)
        return _points(rows)
