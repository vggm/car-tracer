import math

from app.location import GpsPoint
from app.street_match import match_track
from app.vector_map import TILE_PX, project, unproject

LAT0, LON0 = 40.0, -3.0
M_LAT = 111_320.0
M_LON = M_LAT * math.cos(math.radians(LAT0))


def geo(east, north):
    return LAT0 + north / M_LAT, LON0 + east / M_LON


def xy(p):
    return (p.lon - LON0) * M_LON, (p.lat - LAT0) * M_LAT


def pt(ts, east, north, speed=10.0, bearing=None):
    return GpsPoint(ts, *geo(east, north), 5.0, speed, bearing)


def street(a, b, level=0, oneway=0):
    return project(*geo(*a)), project(*geo(*b)), level, 0.0, oneway


def roads_at(*streets):
    """Serves each street from the tile that holds its middle."""
    def lookup(x, y):
        return [s for s in streets
                if (int((s[0][0] + s[1][0]) / 2) // TILE_PX,
                    int((s[0][1] + s[1][1]) / 2) // TILE_PX) == (x, y)]
    return lookup


def match(points, *streets, smoothed=None):
    return match_track(points, smoothed or points, roads_at(*streets))


def near(p, east, north, tolerance=1.0):
    return math.dist(xy(p), (east, north)) < tolerance


CORNER = (street((0, 0), (200, 0)), street((200, 0), (200, 200)))


def test_a_corner_is_followed_exactly():
    points = [pt(0, 100, 6, bearing=90), pt(3000, 150, -5, bearing=90),
              pt(6000, 185, 8, bearing=90), pt(9000, 207, 30, bearing=0),
              pt(12000, 195, 80, bearing=0)]
    out = match(points, *CORNER)
    assert any(near(p, 200, 0) for p in out)
    for p in out:
        east, north = xy(p)
        assert abs(north) < 0.5 or abs(east - 200) < 0.5


def test_offset_noise_lands_on_the_street():
    points = [pt(i * 3000, 30 * i, 12 + (-1) ** i * 4, bearing=90) for i in range(8)]
    out = match(points, street((-50, 0), (300, 0)))
    assert [p.ts for p in out] == [p.ts for p in points]
    assert all(abs(xy(p)[1]) < 0.5 for p in out)


def test_driving_against_a_oneway_street_is_penalised():
    westward = street((300, 8), (-50, 8), oneway=1)
    two_way = street((-50, -10), (300, -10))
    points = [pt(i * 3000, 30 * i, 3, bearing=90) for i in range(8)]
    assert all(near(p, 30 * i, -10) for i, p in enumerate(match(points, westward, two_way)))


def test_a_oneway_street_is_still_used_when_it_is_the_only_one():
    points = [pt(i * 3000, 30 * i, 3, bearing=90) for i in range(8)]
    out = match(points, street((300, 0), (-50, 0), oneway=1))
    assert all(near(p, 30 * i, 0) for i, p in enumerate(out))


def test_a_bridge_does_not_connect_with_the_street_below():
    points = [pt(0, 20, 0), pt(3000, 60, 0), pt(6000, 100, 40), pt(9000, 100, 80)]
    below, across = street((0, 0), (200, 0)), ((100, -50), (100, 150))
    assert any(near(p, 100, 0) for p in match(points, below, street(*across)))
    assert not any(near(p, 100, 0) for p in match(points, below, street(*across, level=1)))


def test_a_gps_gap_is_routed_along_the_streets():
    out = match([pt(0, 40, 0), pt(30000, 200, 160)], *CORNER)
    assert [near(p, *at) for p, at in zip(out, [(40, 0), (200, 0), (200, 160)])] == [True] * 3
    assert len(out) == 3
    assert 0 < out[1].ts < 30000
    assert (out[1].speed_mps, out[1].bearing, out[1].acc_m) == (None, None, 5.0)


def test_away_from_streets_the_smoothed_position_is_kept():
    points = [pt(i * 3000, 30 * i, 0) for i in range(4)]
    points += [pt(12000 + i * 3000, 90, 60 + 20 * i) for i in range(4)]
    smoothed = [pt(p.ts, xy(p)[0] + 2, xy(p)[1]) for p in points]
    out = match(points, street((-50, 0), (200, 0)), smoothed=smoothed)
    assert near(out[-1], 92, 120)
    assert near(out[0], 0, 0)


def test_first_and_last_ts_are_kept_when_stopped_at_the_ends():
    points = [pt(0, 0, 2, speed=0.0), pt(5000, 0, 2, speed=0.0),
              pt(8000, 40, 2), pt(30000, 200, 160), pt(40000, 200, 161, speed=0.0)]
    out = match(points, *CORNER)
    ts = [p.ts for p in out]
    assert (ts[0], ts[-1]) == (0, 40000)
    assert ts == sorted(ts) and all(type(t) is int for t in ts)
    assert (out[0].lat, out[0].lon) == (out[1].lat, out[1].lon)


def test_roads_connect_across_a_tile_border():
    x, y = project(LAT0, LON0)
    border = (int(x) // TILE_PX + 1) * TILE_PX
    halves = [((border - 600, y), (border, y), 0, 0.0, 0),
              ((border, y), (border + 600, y), 0, 0.0, 0)]
    ends = [GpsPoint(ts, *unproject(px, y), 5.0, 10.0)
            for ts, px in ((0, border - 300), (20000, border + 300))]
    out = match_track(ends, ends, roads_at(*halves))
    assert [round(project(p.lat, p.lon)[0] - border) for p in out] == [-300, 0, 300]


def test_none_without_roads_or_movement():
    moving = [pt(0, 0, 0), pt(3000, 30, 0)]
    assert match(moving) is None
    assert match([pt(0, 0, 0, speed=0.0), pt(3000, 30, 0)], *CORNER) is None
