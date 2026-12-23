import pytest

from app.vector_map import TILE_PX, VectorMap, project, unproject
from tests.pmtiles_builder import build_pmtiles

X, Y = 8000, 6200
LEFT, TOP = X * TILE_PX, Y * TILE_PX


def road(kind="minor_road", line=((0, 100), (200, 100)), **props):
    return {"kind": kind, **props}, list(line)


def roads_of(tmp_path, features, leaf=False):
    path = tmp_path / "map.pmtiles"
    build_pmtiles(path, {(X, Y): features}, leaf=leaf)
    return VectorMap(path).roads(X, Y)


@pytest.mark.parametrize("leaf", [False, True])
def test_roads_are_returned_in_global_pixels(tmp_path, leaf):
    roads = roads_of(tmp_path, [road(line=[(0, 100), (200, 100), (200, 300)])], leaf)
    assert roads == [
        ((LEFT, TOP + 100), (LEFT + 200, TOP + 100), 0, 0.0, 0),
        ((LEFT + 200, TOP + 100), (LEFT + 200, TOP + 300), 0, 0.0, 0),
    ]


def test_level_penalty_and_oneway(tmp_path):
    roads = roads_of(tmp_path, [
        road(is_bridge=True, oneway="yes"),
        road(is_tunnel=True, oneway="-1"),
        road("path", kind_detail="track", oneway="no"),
    ])
    assert [r[2:] for r in roads] == [(1, 0.0, 1), (-1, 0.0, -1), (0, 1.8, 0)]


def test_ways_a_car_cannot_use_are_ignored(tmp_path):
    assert roads_of(tmp_path, [
        road("path", kind_detail="footway"),
        road("path"),
        road("rail"),
        road("other", kind_detail="pier"),
        road("minor_road", kind_detail="busway"),
    ]) == []


def test_segments_are_clipped_to_the_tile(tmp_path):
    roads = roads_of(tmp_path, [
        road(line=[(-64, 10), (4160, 10)]),
        road(line=[(-50, 20), (-10, 20)]),  # only in the tile's buffer
        road(line=[(5, 5), (5, 5)]),  # zero length
    ])
    assert roads == [((LEFT, TOP + 10), (LEFT + TILE_PX, TOP + 10), 0, 0.0, 0)]


def test_absent_tile_has_no_roads(tmp_path):
    path = tmp_path / "map.pmtiles"
    build_pmtiles(path, {(X, Y): [road()]})
    assert VectorMap(path).roads(X + 1, Y) == []
    assert VectorMap(path).roads(X - 1, Y) == []


def test_missing_file_and_unknown_compression(tmp_path):
    with pytest.raises(OSError):
        VectorMap(tmp_path / "none.pmtiles")
    path = tmp_path / "map.pmtiles"
    build_pmtiles(path, {(X, Y): [road()]})
    data = bytearray(path.read_bytes())
    data[97] = 3  # brotli
    path.write_bytes(bytes(data))
    with pytest.raises(ValueError):
        VectorMap(path)


def test_projection_round_trip():
    lat, lon = unproject(*project(40.4168, -3.7038))
    assert (lat, lon) == pytest.approx((40.4168, -3.7038))
