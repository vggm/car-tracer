import math
import random

from app.location import GpsPoint
from app.smooth import smooth_track

LAT0, LON0 = 40.4168, -3.7038
M_LAT = 111_320.0
M_LON = M_LAT * math.cos(math.radians(LAT0))


def pt(ts, east, north, speed=None, bearing=None, acc=5.0):
    return GpsPoint(ts, LAT0 + north / M_LAT, LON0 + east / M_LON, acc, speed, bearing)


def xy(p):
    return (p.lon - LON0) * M_LON, (p.lat - LAT0) * M_LAT


def sharp_turns(points):
    q = [xy(p) for p in points]
    n = 0
    for a, b, c in zip(q, q[1:], q[2:]):
        h1 = math.degrees(math.atan2(b[0] - a[0], b[1] - a[1]))
        h2 = math.degrees(math.atan2(c[0] - b[0], c[1] - b[1]))
        n += abs((h2 - h1 + 180) % 360 - 180) > 45
    return n


def noisy_drive(sigma=12.0):
    """Driving due north at 10 m/s, one fix every 3 s, with position noise."""
    rng = random.Random(1)
    return [pt(i * 3000, rng.gauss(0, sigma), 30 * i + rng.gauss(0, sigma), 10.0, 0.0, 20.0)
            for i in range(60)]


def test_noisy_straight_drive_is_cleaner_and_closer_to_the_true_line():
    raw = noisy_drive()
    out = smooth_track(raw)
    assert [p.ts for p in out] == [p.ts for p in raw]
    assert sharp_turns(out) < sharp_turns(raw) / 2
    error = lambda ps: sum(abs(xy(p)[0]) for p in ps) / len(ps)
    assert error(out) < error(raw) / 2


def test_real_corner_is_kept():
    v = 30 / 3.6
    step = v * 3
    north = [pt(i * 3000, 0, i * step, v, 0.0) for i in range(11)]
    east = [pt((10 + i) * 3000, i * step, 10 * step, v, 90.0) for i in range(1, 11)]
    out = smooth_track(north + east)
    # an instantaneous turn, the worst case: q = 0.5 rounds it off by about 10 m
    assert min(math.dist(xy(p), (0, 10 * step)) for p in out) < 11


def test_parked_scribble_becomes_two_equal_points():
    rng = random.Random(2)
    drive_in = [pt(i * 3000, 0, 30 * i, 10.0, 0.0) for i in range(5)]
    parked = [pt(i * 3000, rng.gauss(0, 6), 150 + rng.gauss(0, 6), 0.2) for i in range(5, 25)]
    drive_out = [pt(i * 3000, 0, 150 + 30 * (i - 24), 10.0, 0.0) for i in range(25, 30)]
    out = smooth_track(drive_in + parked + drive_out)
    assert len(out) == 5 + 2 + 5
    first, last = out[5], out[6]
    assert (first.ts, last.ts) == (parked[0].ts, parked[-1].ts)
    assert (first.lat, first.lon) == (last.lat, last.lon)
    assert math.dist(xy(first), (0, 150)) < 10


def test_unknown_speed_never_counts_as_stopped():
    raw = [pt(i * 3000, 0, 30 * i) for i in range(10)]
    assert len(smooth_track(raw)) == 10


def test_outlier_moves_at_most_15_m_or_its_accuracy():
    for acc, limit in ((5.0, 15.0), (40.0, 40.0)):
        raw = [pt(i * 3000, 0, 30 * i, 10.0, 0.0) for i in range(10)]
        raw[5] = pt(15_000, 100, 150, 10.0, 0.0, acc)
        moved = math.dist(xy(raw[5]), xy(smooth_track(raw)[5]))
        assert limit - 0.1 < moved <= limit + 0.1


def test_missing_speed_bearing_and_duplicate_timestamps():
    raw = [pt(0, 0, 0), pt(0, 0.5, 0), pt(3000, 0, 30, 10.0), pt(6000, 0, 60, None, 0.0),
           pt(6000, 0, 60.5, 0.1), pt(600_000, 0, 500, 10.0, 0.0)]
    out = smooth_track(raw)
    assert [p.ts for p in out] == [p.ts for p in raw]
    assert all(math.isfinite(p.lat) and math.isfinite(p.lon) for p in out)


def test_fewer_than_3_points_unchanged():
    raw = [pt(0, 0, 0, 0.0), pt(3000, 20, 0, 0.0)]
    for n in range(3):
        assert smooth_track(raw[:n]) == raw[:n]
