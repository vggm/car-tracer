import json
import logging
import os

import pytest

from app import drawn_track
from app.drawn_track import TrackDrawer
from app.location import GpsPoint
from app.smooth import smooth_track


def track(n=5):
    return [GpsPoint(i * 1000, 40.0 + i * 0.0001, -3.0, 5.0, 10.0, 0.0) for i in range(n)]


MATCHED = [GpsPoint(0, 40.12345678, -3.12345678, 5.0, 10.0),
           GpsPoint(4000, 40.2, -3.2, 5.0, None)]
DRAWN = [GpsPoint(0, 40.123457, -3.123457, 0.0, None), GpsPoint(4000, 40.2, -3.2, 0.0, None)]


class FakeMap:
    def __init__(self, path):
        pass

    def roads(self, x, y):
        return []


@pytest.fixture
def calls(monkeypatch):
    seen = []
    monkeypatch.setattr(drawn_track, "VectorMap", FakeMap)
    monkeypatch.setattr(drawn_track, "match_track",
                        lambda points, smoothed, roads_at: seen.append(points) or MATCHED)
    return seen


@pytest.fixture
def map_path(tmp_path):
    path = tmp_path / "map.pmtiles"
    path.write_bytes(b"map")
    return path


@pytest.fixture
def cache_dir(tmp_path):
    return tmp_path / "data" / "tracks"


@pytest.fixture
def drawer(map_path, cache_dir):
    return TrackDrawer(map_path, cache_dir)


def test_cache_hit_does_not_recompute_and_gives_the_same_points(drawer, cache_dir, calls):
    assert drawer(track()) == DRAWN
    assert drawer(track()) == DRAWN
    assert len(calls) == 1
    assert [p.name for p in cache_dir.iterdir()] == ["0.json"]


def test_new_points_or_a_new_map_recompute(drawer, map_path, calls):
    drawer(track())
    drawer(track(6))
    map_path.write_bytes(b"newer map")
    drawer(track(6))
    st = map_path.stat()
    os.utime(map_path, ns=(st.st_atime_ns, st.st_mtime_ns + 1))
    drawer(track(6))
    assert len(calls) == 4


@pytest.mark.parametrize("content", [b"{", b"\xff", b"[]", b"{}"])
def test_corrupt_cache_file_is_a_miss(drawer, cache_dir, calls, content):
    drawer(track())
    (cache_dir / "0.json").write_bytes(content)
    assert drawer(track()) == DRAWN
    assert len(calls) == 2
    assert json.loads((cache_dir / "0.json").read_text())["points"]


def test_no_match_draws_and_caches_the_smoothed_track(drawer, cache_dir, calls, monkeypatch):
    monkeypatch.setattr(drawn_track, "match_track", lambda *a: None)
    drawn = drawer(track())
    assert [(p.ts, p.lat, p.lon) for p in drawn] == [
        (p.ts, round(p.lat, 6), round(p.lon, 6)) for p in smooth_track(track())]
    assert (cache_dir / "0.json").exists()


def test_short_track_is_not_matched(drawer, cache_dir, calls):
    assert drawer(track(2)) == track(2)
    assert not calls and not cache_dir.exists()


def test_missing_map_falls_back_and_is_not_cached(tmp_path, cache_dir, calls):
    drawer = TrackDrawer(tmp_path / "absent.pmtiles", cache_dir)
    assert drawer(track()) == smooth_track(track())
    assert not calls and not cache_dir.exists()


def test_failure_falls_back_and_logs_no_coordinates(drawer, cache_dir, calls, monkeypatch, caplog):
    def boom(*a):
        raise ValueError("40.0001 -3.0")

    monkeypatch.setattr(drawn_track, "match_track", boom)
    with caplog.at_level(logging.WARNING):
        assert drawer(track()) == smooth_track(track())
    assert "ValueError" in caplog.text and "40.0" not in caplog.text
    assert not cache_dir.exists()


def test_failed_cache_write_only_warns(map_path, tmp_path, calls, caplog):
    blocker = tmp_path / "file"
    blocker.write_text("")
    with caplog.at_level(logging.WARNING):
        assert TrackDrawer(map_path, blocker / "tracks")(track()) == DRAWN
    assert "track cache write failed" in caplog.text
