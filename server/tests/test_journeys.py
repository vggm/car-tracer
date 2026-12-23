import dataclasses

import pytest

from app import db
from app.journeys import (
    AUTO_JOIN_MS, JourneyView, cut, find_journey, group_items, join, journey_of, load_links,
    parse_journey_id,
)
from app.trips import range_trips
from tests.test_trip_text import mk
from tests.test_trips import drive

MIN = 60_000
H3 = 3 * 3_600_000
T0 = 1_762_761_600_000


def trips_at(*gaps, length=5 * MIN):
    """Trips of `length` separated by the given stops, oldest first."""
    out, start = [], T0
    for gap in (0, *gaps):
        start += gap
        out.append(mk(str(start), start, start + length))
        start += length
    return out


@pytest.fixture
def conn(tmp_path):
    return db.connect(str(tmp_path / "j.db"))


def shape(conn, trips):
    """Segments per item, oldest first."""
    items = group_items(trips, load_links(conn))
    return [len(i.segments) if isinstance(i, JourneyView) else 1 for i in reversed(items)]


def rows(conn, table):
    return conn.execute(f"SELECT count(*) FROM {table}").fetchone()[0]


def test_auto_join_boundary(conn):
    assert AUTO_JOIN_MS == H3
    assert shape(conn, trips_at(H3)) == [2]
    assert shape(conn, trips_at(H3 + 1)) == [1, 1]


def test_journey_view(conn):
    a, b, c = trips_at(10 * MIN, 4 * 3_600_000)
    items = group_items([c, a, b], load_links(conn))
    assert items[0] == c and len(items) == 2
    v = items[1]
    assert v.segments == [a, b]
    assert v.id == f"v{a.start_ts}"
    assert v.distance_m == a.distance_m + b.distance_m
    assert v.drive_ms == a.drive_ms + b.drive_ms
    assert v.duration_ms == b.end_ts - a.start_ts
    assert [s.duration_ms for s in v.stops] == [10 * MIN]


def test_midnight_does_not_matter(conn):
    a = mk("a", T0 + 15 * 3_600_000, T0 + 16 * 3_600_000 - 5 * MIN)  # ends 23:55 UTC
    b = mk("b", T0 + 16 * 3_600_000 + 5 * MIN, T0 + 17 * 3_600_000)
    assert shape(conn, [a, b]) == [2]


def test_cut_separates_and_join_rejoins(conn):
    a, b, c = trips_at(10 * MIN, 20 * MIN)
    cut(conn, [a, b, c], b.id, c.id, 1)
    assert shape(conn, [a, b, c]) == [2, 1]
    assert conn.execute("SELECT ts, created_at FROM journey_cuts").fetchone() == (
        (b.end_ts + c.start_ts) // 2, 1)
    assert join(conn, [a, b, c], c.id, b.id, 2) == a.start_ts
    assert shape(conn, [a, b, c]) == [3]
    assert rows(conn, "journey_cuts") == 0 and rows(conn, "journeys") == 0


def test_cut_in_the_middle_of_three_leaves_two_items(conn):
    a, b, c = trips_at(10 * MIN, 20 * MIN)
    cut(conn, [a, b, c], a.id, b.id, 1)
    assert shape(conn, [a, b, c]) == [1, 2]


def test_cut_is_idempotent(conn):
    a, b = trips_at(10 * MIN)
    cut(conn, [a, b], a.id, b.id, 1)
    cut(conn, [a, b], b.id, a.id, 2)
    assert rows(conn, "journey_cuts") == 1
    # a stop that grew since the cut still has only one
    longer = dataclasses.replace(b, start_ts=b.start_ts + MIN, id=str(b.start_ts + MIN))
    cut(conn, [a, longer], a.id, longer.id, 3)
    assert rows(conn, "journey_cuts") == 1


def test_join_long_stop_adds_one_manual_link(conn):
    a, b = trips_at(5 * 3_600_000)
    assert join(conn, [a, b], a.id, b.id, 7) == a.start_ts
    join(conn, [a, b], a.id, b.id, 8)
    assert conn.execute("SELECT start_ts, end_ts, created_at FROM journeys").fetchall() == [
        (a.start_ts, b.end_ts, 7)]
    assert shape(conn, [a, b]) == [2]


def test_cut_wins_over_manual_link_and_can_be_rejoined(conn):
    a, b = trips_at(5 * 3_600_000)
    join(conn, [a, b], a.id, b.id, 1)
    cut(conn, [a, b], a.id, b.id, 2)
    assert shape(conn, [a, b]) == [1, 1]
    join(conn, [a, b], a.id, b.id, 3)
    assert shape(conn, [a, b]) == [2]
    assert rows(conn, "journeys") == 1 and rows(conn, "journey_cuts") == 0


def test_cut_that_falls_in_no_stop_is_ignored(conn):
    a, b = trips_at(10 * MIN)
    conn.execute("INSERT INTO journey_cuts(ts, created_at) VALUES (?, 0)", (a.start_ts + 1,))
    assert shape(conn, [a, b]) == [2]


@pytest.mark.parametrize("operation", [join, cut])
def test_operations_need_two_consecutive_trips(conn, operation):
    a, b, c = trips_at(10 * MIN, 20 * MIN)
    for pair in ((a.id, c.id), (a.id, "999"), (a.id, a.id)):
        with pytest.raises(ValueError):
            operation(conn, [a, b, c], *pair, 1)
    assert rows(conn, "journeys") == 0 and rows(conn, "journey_cuts") == 0


def test_find_by_any_instant_of_a_segment(conn):
    a, b, c = trips_at(10 * MIN, 4 * 3_600_000)
    links = load_links(conn)
    for n in (a.start_ts, a.end_ts, b.start_ts + 1):
        assert find_journey([a, b, c], links, n).segments == [a, b]
    for n in (12, a.end_ts + 1, c.start_ts):  # old id, a stop, a loose trip
        assert find_journey([a, b, c], links, n) is None
    assert journey_of(b, links, [a, b, c]) == f"v{a.start_ts}"
    assert journey_of(c, links, [a, b, c]) is None


def test_late_data_moving_the_start_keeps_the_old_id(conn):
    drive(conn, T0 + 60_000, 300)
    drive(conn, T0 + 600_000, 300, north0=5000)
    trips = range_trips(conn, 0, 10**13)
    old = group_items(trips, load_links(conn))[0]
    drive(conn, T0, 50, session="late", north0=-500)
    trips = range_trips(conn, 0, 10**13)
    found = find_journey(trips, load_links(conn), parse_journey_id(old.id))
    assert found.start_ts == T0 and len(found.segments) == 2


def test_combined_stats(conn):
    drive(conn, 0, 90, rpm=1000, speed=10.0)        # 10 samples
    drive(conn, 320_000, 290, rpm=2000, speed=20.0, north0=5000)  # 30 samples
    a, b = range_trips(conn, 0, 10**12)
    assert (a.rpm_n, b.rpm_n) == (10, 30)
    v = group_items([a, b], load_links(conn))[0]
    assert v.rpm_avg == 1750
    assert v.new_dtcs is None
    assert v.max_kmh == max(a.max_kmh, b.max_kmh)
    assert v.rpm_max == 2000
    assert v.avg_kmh == pytest.approx(v.distance_m / (v.drive_ms / 1000.0) * 3.6)


def test_parse_journey_id():
    assert parse_journey_id("v12") == 12
    for bad in ("12", "v", "vx", "v-1", "v1.5"):
        assert parse_journey_id(bad) is None
