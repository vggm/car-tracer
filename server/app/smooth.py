"""Clean a GPS track for drawing only (panel map, bot route image).

A constant-velocity Kalman filter followed by a Rauch-Tung-Striebel smoother, run on
x and y independently in local metres, using the speed and bearing the GPS reports.
Stops are then collapsed so a parked car does not scribble. Distances and statistics
keep using the raw points."""
import dataclasses
import math
from itertools import groupby

from app.location import GpsPoint

POSITION_VAR = 25.0  # m²
PROCESS_NOISE = 1.0  # how freely the velocity may change: lower is cleaner but cuts corners
STILL_MPS = 0.5  # below this the velocity is zero whatever the bearing says
STILL_VAR = 0.05
STOPPED_MPS = 0.8
MAX_SHIFT_M = 15.0  # or the fix's accuracy, if larger
_M_PER_DEG = 111_320.0

Velocity = tuple[float, float, float] | None  # east m/s, north m/s, variance


def _velocity(p: GpsPoint) -> Velocity:
    if p.speed_mps is None:
        return None
    if p.speed_mps < STILL_MPS:
        return 0.0, 0.0, STILL_VAR
    if p.bearing is None:
        return None
    heading = math.radians(p.bearing)
    return (p.speed_mps * math.sin(heading), p.speed_mps * math.cos(heading),
            0.3 + (0.05 * p.speed_mps) ** 2)


def _smooth_axis(ts: list[int], positions: list[float],
                 velocities: list[tuple[float, float] | None]) -> list[float]:
    """Smoothed positions along one axis; `velocities` holds (value, variance) or None.

    The state is (position, velocity); its covariance is kept as (pp, pv, vv)."""
    x, v = positions[0], velocities[0][0] if velocities[0] else 0.0
    pp, pv, vv = POSITION_VAR, 0.0, 25.0
    forward = []  # per point: (dt, predicted x, v, covariance, filtered x, v, covariance)
    for i, (position, velocity) in enumerate(zip(positions, velocities)):
        dt = (ts[i] - ts[i - 1]) / 1000.0 if i else 0.0
        x += dt * v
        pp, pv, vv = (pp + 2 * dt * pv + dt * dt * vv + PROCESS_NOISE * dt ** 3 / 3,
                      pv + dt * vv + PROCESS_NOISE * dt * dt / 2,
                      vv + PROCESS_NOISE * dt)
        predicted = (x, v, pp, pv, vv)

        kx, kv, error = pp / (pp + POSITION_VAR), pv / (pp + POSITION_VAR), position - x
        x, v = x + kx * error, v + kv * error
        pp, pv, vv = pp - kx * pp, pv - kx * pv, vv - kv * pv
        if velocity is not None:
            value, var = velocity
            kx, kv, error = pv / (vv + var), vv / (vv + var), value - v
            x, v = x + kx * error, v + kv * error
            pp, pv, vv = pp - kx * pv, pv - kx * vv, vv - kv * vv
        forward.append((dt, predicted, (x, v, pp, pv, vv)))

    x, v = forward[-1][2][:2]
    smoothed = [x]
    for i in range(len(forward) - 2, -1, -1):
        dt, (next_x, next_v, a, b, c) = forward[i + 1][:2]
        fx, fv, pp, pv, vv = forward[i][2]
        # correction = filtered covariance · transition' · predicted covariance⁻¹ · difference
        det = a * c - b * b
        u = (c * (x - next_x) - b * (v - next_v)) / det
        w = (a * (v - next_v) - b * (x - next_x)) / det
        x = fx + (pp + dt * pv) * u + pv * w
        v = fv + (pv + dt * vv) * u + vv * w
        smoothed.append(x)
    return smoothed[::-1]


def _stopped(p: GpsPoint) -> bool:
    return p.speed_mps is not None and p.speed_mps < STOPPED_MPS


def _collapse_stops(points: list[GpsPoint]) -> list[GpsPoint]:
    """Turn each run of 2+ stopped points into its mean position, at its first and last ts."""
    out: list[GpsPoint] = []
    for stopped, group in groupby(points, _stopped):
        run = list(group)
        if stopped and len(run) > 1:
            lat = sum(p.lat for p in run) / len(run)
            lon = sum(p.lon for p in run) / len(run)
            run = [dataclasses.replace(p, lat=lat, lon=lon) for p in (run[0], run[-1])]
        out.extend(run)
    return out


def smooth_track(points: list[GpsPoint]) -> list[GpsPoint]:
    """The track to draw, oldest first. Fewer than 3 points are returned unchanged."""
    if len(points) < 3:
        return points
    lat0, lon0 = points[0].lat, points[0].lon
    m_per_deg_lon = _M_PER_DEG * math.cos(math.radians(lat0))
    ts = [p.ts for p in points]
    east = [(p.lon - lon0) * m_per_deg_lon for p in points]
    north = [(p.lat - lat0) * _M_PER_DEG for p in points]
    velocities = [_velocity(p) for p in points]
    smooth_east = _smooth_axis(ts, east, [v and (v[0], v[2]) for v in velocities])
    smooth_north = _smooth_axis(ts, north, [v and (v[1], v[2]) for v in velocities])

    out = []
    for p, x, y, sx, sy in zip(points, east, north, smooth_east, smooth_north):
        shift, limit = math.hypot(sx - x, sy - y), max(MAX_SHIFT_M, p.acc_m)
        if shift > limit:
            sx, sy = x + (sx - x) * limit / shift, y + (sy - y) * limit / shift
        out.append(dataclasses.replace(
            p, lat=lat0 + sy / _M_PER_DEG, lon=lon0 + sx / m_per_deg_lon))
    return _collapse_stops(out)
