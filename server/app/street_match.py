"""Fit a drive to the streets of the base map, for drawing only.

A hidden Markov model picks, for each moving point, a position on a nearby street (or
"off street"), so that the route between consecutive picks is about as long as the
straight line the GPS saw. Positions are global pixels of app.vector_map."""
import dataclasses
import heapq
import math
from collections.abc import Callable, Iterator
from dataclasses import dataclass

from app.location import GpsPoint
from app.smooth import STOPPED_MPS
from app.vector_map import TILE_PX, WORLD, Point, Road, project, unproject

_EARTH_M = 40_075_016.7

CELL = 256  # px, side of the grid used to find things nearby
CORRIDOR_CELLS = 2  # roads are loaded this many cells around the drive
JOIN_PX = 1.6  # points this close are the same junction
_NODE_CELL = 4

RADIUS_M = 50.0
MAX_CANDIDATES = 10
MIN_SIGMA_M = 7.0
ACC_SIGMA = 0.7  # how much of the reported accuracy is taken as position error
HEADING_MIN_MPS = 2.0  # below this the bearing is unreliable
HEADING_SCALE_DEG = 25.0
MAX_HEADING_COST = 8.0
WRONG_WAY_COST = 3.0
OFF_STREET_COST = 20.0
ENTER_OFF_STREET_COST = 12.0
BETA_M = 10.0  # route longer or shorter than the straight line, per unit of cost
# Against a one-way street is only discouraged: forbidding it sends the line elsewhere
# whenever the map or a manoeuvre disagrees.
REVERSE_FACTOR = 2.0
REVERSE_NOISE_M = 12.0  # moving back less than this is GPS noise
LONG_GAP_S = 8.0

SPUR_M = 25.0
SPUR_COS = -0.98

Cell = tuple[int, int]


def _cells(a: Point, b: Point, pad: float = 0.0) -> Iterator[Cell]:
    """Grid cells covered by the bounding box of a segment."""
    for i in range(int(min(a[0], b[0]) - pad) // CELL, int(max(a[0], b[0]) + pad) // CELL + 1):
        for j in range(int(min(a[1], b[1]) - pad) // CELL,
                       int(max(a[1], b[1]) + pad) // CELL + 1):
            yield i, j


def _corridor_cells(path: list[Point]) -> set[Cell]:
    around = range(-CORRIDOR_CELLS, CORRIDOR_CELLS + 1)
    cells: set[Cell] = set()
    for a, b in zip(path, path[1:]):
        steps = int(math.dist(a, b) // CELL) + 1
        for k in range(steps + 1):
            x = int(a[0] + (b[0] - a[0]) * k / steps) // CELL
            y = int(a[1] + (b[1] - a[1]) * k / steps) // CELL
            cells.update((x + dx, y + dy) for dx in around for dy in around)
    return cells


def _corridor_roads(path: list[Point], roads_at: Callable[[int, int], list[Road]]) -> list[Road]:
    cells = _corridor_cells(path)
    per_tile = TILE_PX // CELL
    tiles = sorted({(x // per_tile, y // per_tile) for x, y in cells})
    return [road for tile in tiles for road in roads_at(*tile)
            if any(cell in cells for cell in _cells(road[0], road[1]))]


def _cuts(roads: list[Road]) -> list[set[float]]:
    """Where to split each road (0..1): where another one ends on it, or crosses it at
    ground level. Bridges and tunnels only connect at endpoints."""
    grid: dict[Cell, list[int]] = {}
    for i, road in enumerate(roads):
        for cell in _cells(road[0], road[1], 2):
            grid.setdefault(cell, []).append(i)

    cuts = [{0.0, 1.0} for _ in roads]
    for i, (a, b, level, _, _) in enumerate(roads):
        dx, dy = b[0] - a[0], b[1] - a[1]
        length2 = dx * dx + dy * dy
        near = dict.fromkeys(j for cell in _cells(a, b, 2) for j in grid[cell] if j != i)
        for j in near:
            c, d, other_level = roads[j][:3]
            for q in (c, d):
                t = ((q[0] - a[0]) * dx + (q[1] - a[1]) * dy) / length2
                if 0 < t < 1 and math.hypot(a[0] + t * dx - q[0],
                                            a[1] + t * dy - q[1]) < JOIN_PX:
                    cuts[i].add(t)
            if j <= i or level != 0 or other_level != 0:
                continue
            ex, ey = d[0] - c[0], d[1] - c[1]
            cross = dx * ey - dy * ex
            if not cross:
                continue
            t = ((c[0] - a[0]) * ey - (c[1] - a[1]) * ex) / cross
            u = ((c[0] - a[0]) * dy - (c[1] - a[1]) * dx) / cross
            if 0 < t < 1 and 0 < u < 1:
                cuts[i].add(t)
                cuts[j].add(u)
    return cuts


@dataclass(frozen=True)
class _Edge:
    u: int
    v: int
    length: float  # px
    penalty: float
    oneway: int  # 1 allows u -> v only, -1 allows v -> u only

    @property
    def forward_factor(self) -> float:
        return REVERSE_FACTOR if self.oneway == -1 else 1.0

    @property
    def backward_factor(self) -> float:
        return REVERSE_FACTOR if self.oneway == 1 else 1.0


class _Network:
    """Roads joined into a graph."""

    def __init__(self, roads: list[Road]):
        self.nodes: list[Point] = []
        self.edges: list[_Edge] = []
        self.links: list[list[tuple[int, float]]] = []  # per node: (neighbour, cost in px)
        self._node_grid: dict[Cell, list[int]] = {}
        self._edge_grid: dict[Cell, list[int]] = {}
        for (a, b, _, penalty, oneway), cuts in zip(roads, _cuts(roads)):
            ids = [self._node((a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])))
                   for t in sorted(cuts)]
            for u, v in zip(ids, ids[1:]):
                if u != v:
                    self._add_edge(u, v, penalty, oneway)

    def _node(self, p: Point) -> int:
        cx, cy = int(p[0]) // _NODE_CELL, int(p[1]) // _NODE_CELL
        for i in (cx - 1, cx, cx + 1):
            for j in (cy - 1, cy, cy + 1):
                for n in self._node_grid.get((i, j), ()):
                    if math.dist(self.nodes[n], p) <= JOIN_PX:
                        return n
        self.nodes.append(p)
        self.links.append([])
        self._node_grid.setdefault((cx, cy), []).append(len(self.nodes) - 1)
        return len(self.nodes) - 1

    def _add_edge(self, u: int, v: int, penalty: float, oneway: int) -> None:
        a, b = self.nodes[u], self.nodes[v]
        edge = _Edge(u, v, math.dist(a, b), penalty, oneway)
        for cell in _cells(a, b, 2):
            self._edge_grid.setdefault(cell, []).append(len(self.edges))
        self.edges.append(edge)
        self.links[u].append((v, edge.length * edge.forward_factor))
        self.links[v].append((u, edge.length * edge.backward_factor))

    def at(self, edge: int, t: float) -> Point:
        a, b = self.nodes[self.edges[edge].u], self.nodes[self.edges[edge].v]
        return a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])

    def near(self, p: Point, radius: float) -> list[tuple[float, int, float]]:
        """(distance, edge, position 0..1 on it) of the edges within `radius`."""
        found: dict[int, tuple[float, int, float]] = {}
        for cell in _cells((p[0] - radius, p[1] - radius), (p[0] + radius, p[1] + radius)):
            for e in self._edge_grid.get(cell, ()):
                if e in found:
                    continue
                a, b = self.nodes[self.edges[e].u], self.nodes[self.edges[e].v]
                along = (p[0] - a[0]) * (b[0] - a[0]) + (p[1] - a[1]) * (b[1] - a[1])
                t = max(0.0, min(1.0, along / self.edges[e].length ** 2))
                found[e] = (math.dist(self.at(e, t), p), e, t)
        return sorted(hit for hit in found.values() if hit[0] <= radius)


@dataclass(frozen=True)
class _Candidate:
    cost: float  # emission cost
    edge: int | None = None  # None: off street
    t: float = 0.0


Back = tuple[int, list[int]]  # previous candidate, nodes passed on the way from it


def _heading_cost(net: _Network, edge: _Edge, p: GpsPoint) -> float:
    if p.bearing is None or p.speed_mps is None or p.speed_mps <= HEADING_MIN_MPS:
        return 0.0
    a, b = net.nodes[edge.u], net.nodes[edge.v]
    street = math.degrees(math.atan2(b[0] - a[0], a[1] - b[1]))  # y grows southwards
    diff = abs((street - p.bearing + 180) % 360 - 180)  # against the u -> v direction
    cost = min((min(diff, 180 - diff) / HEADING_SCALE_DEG) ** 2 / 2, MAX_HEADING_COST)
    if (edge.oneway == 1 and diff > 90) or (edge.oneway == -1 and diff < 90):
        cost += WRONG_WAY_COST
    return cost


def _candidates(net: _Network, p: GpsPoint, at: Point, m_per_px: float) -> list[_Candidate]:
    sigma = max(MIN_SIGMA_M, ACC_SIGMA * p.acc_m)
    found = []
    for distance, e, t in net.near(at, RADIUS_M / m_per_px):
        edge = net.edges[e]
        cost = ((distance * m_per_px) ** 2 / (2 * sigma * sigma)
                + _heading_cost(net, edge, p) + edge.penalty)
        found.append(_Candidate(cost, e, t))
    found.sort(key=lambda c: (c.cost, c.edge, c.t))
    return found[:MAX_CANDIDATES] + [_Candidate(OFF_STREET_COST)]


def _dijkstra(net: _Network, start: dict[int, float], targets: set[int],
              limit: float) -> tuple[dict[int, float], dict[int, int | None]]:
    """Cost of the settled nodes, and each one's predecessor."""
    cost = dict(start)
    previous: dict[int, int | None] = dict.fromkeys(start)
    queue = [(d, n) for n, d in cost.items()]
    heapq.heapify(queue)
    settled: dict[int, float] = {}
    left = len(targets)
    while queue and left:
        d, n = heapq.heappop(queue)
        if n in settled:
            continue
        if d > limit:
            break
        settled[n] = d
        left -= n in targets
        for other, step in net.links[n]:
            if d + step < cost.get(other, math.inf):
                cost[other] = d + step
                previous[other] = n
                heapq.heappush(queue, (d + step, other))
    return settled, previous


def _along_edge(edge: _Edge, t_from: float, t_to: float, m_per_px: float) -> float:
    """Cost in px of moving between two positions of the same edge."""
    moved = (t_to - t_from) * edge.length
    factor = edge.forward_factor if moved >= 0 else edge.backward_factor
    # "back" is against the allowed direction of a one-way edge
    if factor > 1 and abs(moved) * m_per_px < REVERSE_NOISE_M:
        factor = 1.0
    return abs(moved) * factor


def _route(net: _Network, start: _Candidate, ends: list[_Candidate], limit: float,
           m_per_px: float) -> list[tuple[float, list[int]] | None]:
    """For each on-street candidate of `ends`, the cost in px and nodes of the way there
    from `start`; None for the off-street one and those further than `limit`."""
    origin = net.edges[start.edge]
    seeds = {origin.u: start.t * origin.length * origin.backward_factor,
             origin.v: (1 - start.t) * origin.length * origin.forward_factor}
    targets = {n for c in ends if c.edge is not None
               for n in (net.edges[c.edge].u, net.edges[c.edge].v)}
    settled, previous = _dijkstra(net, seeds, targets, limit)

    routes: list[tuple[float, list[int]] | None] = []
    for end in ends:
        if end.edge is None:
            routes.append(None)
            continue
        edge = net.edges[end.edge]
        best, last = math.inf, None
        if end.edge == start.edge:
            best = _along_edge(edge, start.t, end.t, m_per_px)
        for node, rest in ((edge.u, end.t * edge.length * edge.forward_factor),
                           (edge.v, (1 - end.t) * edge.length * edge.backward_factor)):
            if node in settled and settled[node] + rest < best:
                best, last = settled[node] + rest, node
        if best > limit:
            routes.append(None)
            continue
        nodes = []
        while last is not None:
            nodes.append(last)
            last = previous[last]
        routes.append((best, nodes[::-1]))
    return routes


def _step(net: _Network, before: list[_Candidate], costs: list[float],
          after: list[_Candidate], gap_m: float, limit: float,
          m_per_px: float) -> tuple[list[float], list[Back]]:
    """One Viterbi step: the best way into each candidate of the next point."""
    best = [math.inf] * len(after)
    back: list[Back] = [(0, [])] * len(after)
    for a, (start, cost) in enumerate(zip(before, costs)):
        if start.edge is None:
            options = [(0.0 if c.edge is None else ENTER_OFF_STREET_COST, []) for c in after]
        else:
            options = [
                (ENTER_OFF_STREET_COST, []) if end.edge is None
                else None if route is None
                else (abs(route[0] * m_per_px - gap_m) / BETA_M, route[1])
                for end, route in zip(after, _route(net, start, after, limit, m_per_px))
            ]
        for b, option in enumerate(options):
            if option is None:
                continue
            total = cost + option[0] + after[b].cost
            if total < best[b]:
                best[b], back[b] = total, (a, option[1])
    return best, back


def _viterbi(net: _Network, moving: list[GpsPoint], at: list[Point],
             m_per_px: float) -> list[tuple[_Candidate, list[int]]]:
    """Per point: the chosen candidate and the nodes passed since the previous one."""
    layers = [_candidates(net, p, xy, m_per_px) for p, xy in zip(moving, at)]
    costs = [c.cost for c in layers[0]]
    history: list[list[Back]] = []
    for i in range(1, len(moving)):
        gap_m = math.dist(at[i], at[i - 1]) * m_per_px
        long_gap = (moving[i].ts - moving[i - 1].ts) / 1000 >= LONG_GAP_S
        limit_m = 2.2 * gap_m + 250 if long_gap else 1.6 * gap_m + 60
        costs, back = _step(net, layers[i - 1], costs, layers[i], gap_m,
                            limit_m / m_per_px, m_per_px)
        history.append(back)

    chosen = min(range(len(costs)), key=costs.__getitem__)
    path: list[tuple[_Candidate, list[int]]] = []
    for i in range(len(moving) - 1, 0, -1):
        previous, nodes = history[i - 1][chosen]
        path.append((layers[i][chosen], nodes))
        chosen = previous
    path.append((layers[0][chosen], []))
    return path[::-1]


@dataclass(frozen=True)
class _Vertex:
    xy: Point
    fix: GpsPoint | None = None  # the moving point matched here; None for a street vertex
    off_street: bool = False


def _despur(line: list[_Vertex], m_per_px: float) -> list[_Vertex]:
    """Remove short out-and-back tips, left by a fix next to a junction."""
    changed = True
    while changed:
        changed = False
        out: list[_Vertex] = []
        for p in line:
            while len(out) > 1:
                a, b = out[-2].xy, out[-1].xy
                ux, uy = b[0] - a[0], b[1] - a[1]
                vx, vy = p.xy[0] - b[0], p.xy[1] - b[1]
                lu, lv = math.hypot(ux, uy), math.hypot(vx, vy)
                if (out[-1].off_street or not lu or not lv or min(lu, lv) * m_per_px > SPUR_M
                        or (ux * vx + uy * vy) / lu / lv > SPUR_COS):
                    break
                out.pop()
                changed = True
            out.append(p)
        line = out
    return line


def _to_points(line: list[_Vertex]) -> list[GpsPoint]:
    """GPS points of the line, which starts and ends at a matched one. Street vertices get
    a ts in proportion to the distance between their matched neighbours."""
    out: list[GpsPoint] = []
    pending: list[Point] = []
    previous: _Vertex | None = None
    for vertex in line:
        if vertex.fix is None:
            pending.append(vertex.xy)
            continue
        if pending:
            stops = [previous.xy, *pending, vertex.xy]
            lengths = [math.dist(a, b) for a, b in zip(stops, stops[1:])]
            total, done = sum(lengths), 0.0
            start, span = previous.fix.ts, vertex.fix.ts - previous.fix.ts
            for xy, length in zip(pending, lengths):
                done += length
                ts = start + round(span * done / total) if total else start
                out.append(GpsPoint(ts, *unproject(*xy), previous.fix.acc_m, None, None))
            pending = []
        lat, lon = unproject(*vertex.xy)
        out.append(dataclasses.replace(vertex.fix, lat=lat, lon=lon))
        previous = vertex
    return out


def match_track(points: list[GpsPoint], smoothed: list[GpsPoint],
                roads_at: Callable[[int, int], list[Road]]) -> list[GpsPoint] | None:
    """The track to draw along the streets, from the raw `points` (oldest first) and their
    smooth_track. None when it cannot be matched: draw `smoothed` then."""
    moving = [p for p in points if p.speed_mps is None or p.speed_mps >= STOPPED_MPS]
    if len(moving) < 2:
        return None
    at = [project(p.lat, p.lon) for p in moving]
    roads = _corridor_roads(at, roads_at)
    if not roads:
        return None
    net = _Network(roads)
    m_per_px = _EARTH_M * math.cos(math.radians(moving[0].lat)) / WORLD

    off_street = {p.ts: project(p.lat, p.lon) for p in smoothed}
    line: list[_Vertex] = []
    for p, raw, (candidate, nodes) in zip(moving, at, _viterbi(net, moving, at, m_per_px)):
        line += [_Vertex(net.nodes[n]) for n in nodes]
        if candidate.edge is None:
            line.append(_Vertex(off_street.get(p.ts, raw), p, True))
        else:
            line.append(_Vertex(net.at(candidate.edge, candidate.t), p))

    out = _to_points(_despur(line, m_per_px))
    # the panel shows the arrival time of the last point, also when the car was stopped
    if out[0].ts != points[0].ts:
        out.insert(0, dataclasses.replace(out[0], ts=points[0].ts))
    if out[-1].ts != points[-1].ts:
        out.append(dataclasses.replace(out[-1], ts=points[-1].ts))
    return out
