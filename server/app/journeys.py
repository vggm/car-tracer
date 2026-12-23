"""Journeys ("viajes"): consecutive trips separated by short stops.

Stops of up to AUTO_JOIN_MS join by themselves. Only the exceptions are stored, as times so they
survive recomputation: `journeys` links trips across a longer stop, `journey_cuts` separates them."""
import sqlite3
from dataclasses import dataclass

from app.trips import Trip

AUTO_JOIN_MS = 3 * 3_600_000


@dataclass(frozen=True)
class Journey:
    id: int
    start_ts: int
    end_ts: int


@dataclass(frozen=True)
class Links:
    manual: list[Journey]
    cuts: list[int]


@dataclass(frozen=True)
class Stop:
    start_ts: int
    end_ts: int

    @property
    def duration_ms(self) -> int:
        return self.end_ts - self.start_ts


def _max(values):
    vals = [v for v in values if v is not None]
    return max(vals) if vals else None


@dataclass(frozen=True)
class JourneyView:
    segments: list[Trip]  # oldest first, always 2 or more

    @property
    def id(self) -> str:
        return f"v{self.segments[0].start_ts}"

    @property
    def start_ts(self) -> int:
        return self.segments[0].start_ts

    @property
    def end_ts(self) -> int:
        return self.segments[-1].end_ts

    @property
    def distance_m(self) -> float:
        return sum(s.distance_m for s in self.segments)

    @property
    def drive_ms(self) -> int:
        return sum(s.drive_ms for s in self.segments)

    @property
    def duration_ms(self) -> int:
        return self.end_ts - self.start_ts

    @property
    def avg_kmh(self) -> float:
        if self.drive_ms <= 0:
            return 0.0
        return self.distance_m / (self.drive_ms / 1000.0) * 3.6

    @property
    def max_kmh(self) -> float | None:
        return _max(s.max_kmh for s in self.segments)

    @property
    def coolant_max(self) -> float | None:
        return _max(s.coolant_max for s in self.segments)

    @property
    def rpm_max(self) -> float | None:
        return _max(s.rpm_max for s in self.segments)

    @property
    def has_obd(self) -> bool:
        return any(s.has_obd for s in self.segments)

    @property
    def idle_ms(self) -> int:
        return sum(s.idle_ms for s in self.segments)

    @property
    def coolant_start(self) -> float | None:
        return next((s.coolant_start for s in self.segments if s.coolant_start is not None), None)

    @property
    def rpm_avg(self) -> float | None:
        n = sum(s.rpm_n for s in self.segments)
        if n == 0:
            return None
        return sum((s.rpm_avg or 0.0) * s.rpm_n for s in self.segments) / n

    @property
    def new_dtcs(self) -> list[str] | None:
        lists = [s.new_dtcs for s in self.segments if s.new_dtcs is not None]
        if not lists:
            return None
        return sorted({c for lst in lists for c in lst})

    @property
    def stops(self) -> list[Stop]:
        return [Stop(a.end_ts, b.start_ts) for a, b in zip(self.segments, self.segments[1:])]


Item = Trip | JourneyView


def parse_journey_id(s: str) -> int | None:
    if len(s) > 1 and s[0] == "v" and s[1:].isascii() and s[1:].isdigit() and len(s) <= 19:
        return int(s[1:])
    return None


def load_links(conn: sqlite3.Connection) -> Links:
    return Links(
        [Journey(*r) for r in conn.execute("SELECT id, start_ts, end_ts FROM journeys")],
        [r[0] for r in conn.execute("SELECT ts FROM journey_cuts")],
    )


def _covered(a: Trip, b: Trip, manual: list[Journey]) -> bool:
    return any(j.start_ts <= a.end_ts and j.end_ts >= b.start_ts for j in manual)


def _joined(a: Trip, b: Trip, links: Links) -> bool:
    """Whether the stop between two consecutive trips is joined. A cut always wins."""
    if any(a.end_ts <= ts <= b.start_ts for ts in links.cuts):
        return False
    return b.start_ts - a.end_ts <= AUTO_JOIN_MS or _covered(a, b, links.manual)


def _chains(trips: list[Trip], links: Links) -> list[list[Trip]]:
    """Maximal runs of trips with joined stops, oldest first."""
    chains: list[list[Trip]] = []
    for t in sorted(trips, key=lambda t: t.start_ts):
        if chains and _joined(chains[-1][-1], t, links):
            chains[-1].append(t)
        else:
            chains.append([t])
    return chains


def group_items(trips: list[Trip], links: Links) -> list[Item]:
    """Journeys and loose trips, newest first."""
    return [JourneyView(c) if len(c) > 1 else c[0] for c in reversed(_chains(trips, links))]


def find_journey(trips: list[Trip], links: Links, ts: int) -> JourneyView | None:
    """The journey with a segment that contains `ts`, so ids stay valid when late data arrives."""
    for chain in _chains(trips, links):
        if len(chain) > 1 and any(s.start_ts <= ts <= s.end_ts for s in chain):
            return JourneyView(chain)
    return None


def journey_of(trip: Trip, links: Links, trips: list[Trip]) -> str | None:
    view = find_journey(trips, links, trip.start_ts)
    return None if view is None else view.id


def _pair(trips: list[Trip], id_a: str, id_b: str) -> tuple[Trip, Trip]:
    """The two trips, older first; ValueError unless known, different and consecutive."""
    by_id = {t.id: t for t in trips}
    if id_a not in by_id or id_b not in by_id:
        raise ValueError("unknown trip")
    if id_a == id_b:
        raise ValueError("need two different trips")
    a, b = sorted((by_id[id_a], by_id[id_b]), key=lambda t: t.start_ts)
    if any(a.start_ts < t.start_ts < b.start_ts for t in trips):
        raise ValueError("trips are not consecutive")
    return a, b


def join(conn: sqlite3.Connection, trips: list[Trip], id_a: str, id_b: str, now_ms: int) -> int:
    """Join the stop between two trips; returns the number of the resulting journey's id."""
    a, b = _pair(trips, id_a, id_b)
    conn.execute("BEGIN IMMEDIATE")
    try:
        conn.execute("DELETE FROM journey_cuts WHERE ts BETWEEN ? AND ?", (a.end_ts, b.start_ts))
        links = load_links(conn)
        if not _joined(a, b, links):  # over AUTO_JOIN_MS and no manual link yet
            conn.execute("INSERT INTO journeys(start_ts, end_ts, created_at) VALUES (?,?,?)",
                         (a.start_ts, b.end_ts, now_ms))
            links = load_links(conn)
        conn.execute("COMMIT")
    except BaseException:
        conn.execute("ROLLBACK")
        raise
    return find_journey(trips, links, a.start_ts).segments[0].start_ts


def cut(conn: sqlite3.Connection, trips: list[Trip], id_a: str, id_b: str, now_ms: int) -> None:
    """Separate the journey at the stop between two trips; a stop never gets two cuts."""
    a, b = _pair(trips, id_a, id_b)
    conn.execute(
        "INSERT INTO journey_cuts(ts, created_at) SELECT ?, ?"
        " WHERE NOT EXISTS (SELECT 1 FROM journey_cuts WHERE ts BETWEEN ? AND ?)",
        ((a.end_ts + b.start_ts) // 2, now_ms, a.end_ts, b.start_ts),
    )
