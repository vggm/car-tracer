"""Streets of the base map, read from its PMTiles v3 archive (Mapbox Vector Tiles).

Positions are global pixels at zoom 14: tile number * 4096 + position inside the tile."""
import functools
import gzip
import math
import struct
from bisect import bisect_right
from collections.abc import Iterator
from pathlib import Path
from typing import BinaryIO

ZOOM = 14
TILE_PX = 4096
WORLD = 2 ** ZOOM * TILE_PX

Point = tuple[float, float]
Road = tuple[Point, Point, int, float, int]  # a, b, level, penalty, oneway

_STREET_KINDS = {"highway", "major_road", "minor_road", "other"}
_PATH_DETAILS = {"track", "pedestrian"}  # the only paths a car may be on
_IGNORED_DETAILS = {"ladder", "busway", "raceway", "pier"}
PATH_PENALTY = 1.8
_ONEWAY = {"yes": 1, "-1": -1}

_HEADER_BYTES = 127
_NO_COMPRESSION, _GZIP = 1, 2
_MAX_DEPTH = 4  # root plus leaf directories
_LEAF_CACHE = 64

# tile ids, run lengths, byte lengths, offsets
Directory = tuple[list[int], list[int], list[int], list[int]]


def project(lat: float, lon: float) -> Point:
    merc = math.asinh(math.tan(math.radians(lat)))
    return (lon + 180) / 360 * WORLD, (1 - merc / math.pi) / 2 * WORLD


def unproject(x: float, y: float) -> tuple[float, float]:
    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y / WORLD))))
    return lat, x / WORLD * 360 - 180


def _varint(data: bytes, i: int) -> tuple[int, int]:
    """The varint starting at `i` and the index after it."""
    value = shift = 0
    while True:
        byte = data[i]
        i += 1
        value |= (byte & 127) << shift
        shift += 7
        if byte < 128:
            return value, i


def _varints(data: bytes) -> Iterator[int]:
    i = 0
    while i < len(data):
        value, i = _varint(data, i)
        yield value


def _fields(data: bytes) -> Iterator[tuple[int, int | bytes]]:
    """(field number, value) of each field of a protobuf message."""
    i = 0
    while i < len(data):
        key, i = _varint(data, i)
        number, wire = key >> 3, key & 7
        if wire == 0:
            value, i = _varint(data, i)
        else:
            if wire == 2:
                size, i = _varint(data, i)
            elif wire in (1, 5):
                size = 8 if wire == 1 else 4
            else:
                raise ValueError("unsupported protobuf wire type")
            value, i = data[i:i + size], i + size
        yield number, value


def _zigzag(value: int) -> int:
    return (value >> 1) ^ -(value & 1)


def _lines(commands: list[int]) -> list[list[tuple[int, int]]]:
    """Decode MVT geometry commands: 1 move to, 2 line to, 7 close path."""
    lines: list[list[tuple[int, int]]] = []
    i = x = y = 0
    while i < len(commands):
        command, count = commands[i] & 7, commands[i] >> 3
        i += 1
        if command == 7:
            lines[-1].append(lines[-1][0])
            continue
        for _ in range(count):
            x += _zigzag(commands[i])
            y += _zigzag(commands[i + 1])
            i += 2
            if command == 1:
                lines.append([(x, y)])
            else:
                lines[-1].append((x, y))
    return lines


def _value(data: bytes) -> object:
    for number, value in _fields(data):
        if number == 1:
            return value.decode()
        if number == 6:
            return _zigzag(value)
        if number == 7:
            return bool(value)
        return value
    return None


def _clip(a: Point, b: Point) -> tuple[Point, Point] | None:
    """The part of the segment inside the tile, so neighbouring tiles meet at the border."""
    t0, t1 = 0.0, 1.0
    dx, dy = b[0] - a[0], b[1] - a[1]
    for p, q in ((-dx, a[0]), (dx, TILE_PX - a[0]), (-dy, a[1]), (dy, TILE_PX - a[1])):
        if p == 0:
            if q < 0:
                return None
        elif p < 0:
            t0 = max(t0, q / p)
        else:
            t1 = min(t1, q / p)
    if t0 >= t1:
        return None
    return (a[0] + t0 * dx, a[1] + t0 * dy), (a[0] + t1 * dx, a[1] + t1 * dy)


def _penalty(kind: object, detail: object) -> float | None:
    """Extra matching cost of a road, or None if a car cannot be on it."""
    if detail in _IGNORED_DETAILS:
        return None
    if kind in _STREET_KINDS:
        return 0.0
    if kind == "path" and detail in _PATH_DETAILS:
        return PATH_PENALTY
    return None


def _layer_roads(layer: list[tuple[int, int | bytes]], x: int, y: int) -> list[Road]:
    keys = [v.decode() for n, v in layer if n == 3]
    values = [_value(v) for n, v in layer if n == 4]
    scale = TILE_PX / next((v for n, v in layer if n == 5), TILE_PX)
    left, top = x * TILE_PX, y * TILE_PX
    roads: list[Road] = []
    for number, data in layer:
        if number != 2:
            continue
        feature = dict(_fields(data))
        tags = list(_varints(feature.get(2, b"")))
        props = {keys[k]: values[v] for k, v in zip(tags[::2], tags[1::2])}
        penalty = _penalty(props.get("kind"), props.get("kind_detail"))
        if penalty is None:
            continue
        level = 1 if props.get("is_bridge") else -1 if props.get("is_tunnel") else 0
        oneway = _ONEWAY.get(props.get("oneway"), 0)
        for line in _lines(list(_varints(feature.get(4, b"")))):
            line = [(px * scale, py * scale) for px, py in line]
            for start, end in zip(line, line[1:]):
                segment = _clip(start, end)
                if segment is None or segment[0] == segment[1]:
                    continue
                (ax, ay), (bx, by) = segment
                roads.append(((ax + left, ay + top), (bx + left, by + top),
                              level, penalty, oneway))
    return roads


def decode_roads(tile: bytes, x: int, y: int) -> list[Road]:
    """The roads of an uncompressed vector tile."""
    roads: list[Road] = []
    for number, data in _fields(tile):
        if number == 3:
            layer = list(_fields(data))
            if (1, b"roads") in layer:
                roads += _layer_roads(layer, x, y)
    return roads


def tile_id(z: int, x: int, y: int) -> int:
    """PMTiles tile id: all lower zooms first, then the Hilbert curve position."""
    d = 0
    s = 2 ** z // 2
    while s > 0:
        rx = 1 if x & s else 0
        ry = 1 if y & s else 0
        d += s * s * ((3 * rx) ^ ry)
        if ry == 0:
            if rx:
                x, y = s - 1 - x, s - 1 - y
            x, y = y, x
        s //= 2
    return (4 ** z - 1) // 3 + d


def _decompress(data: bytes, compression: int) -> bytes:
    return gzip.decompress(data) if compression == _GZIP else data


def _parse_directory(data: bytes) -> Directory:
    values = _varints(data)
    count = next(values)
    ids, last = [], 0
    for _ in range(count):
        last += next(values)
        ids.append(last)
    runs = [next(values) for _ in range(count)]
    lengths = [next(values) for _ in range(count)]
    offsets: list[int] = []
    for i in range(count):
        value = next(values)
        # 0 means "right after the previous entry"
        offsets.append(offsets[-1] + lengths[i - 1] if value == 0 and i else value - 1)
    return ids, runs, lengths, offsets


class VectorMap:
    """A PMTiles archive. The file is opened per use, so threads can share an instance."""

    def __init__(self, path: Path):
        self._path = Path(path)
        with self._path.open("rb") as f:
            header = f.read(_HEADER_BYTES)
            if len(header) < _HEADER_BYTES or header[:8] != b"PMTiles\x03":
                raise ValueError("not a PMTiles v3 archive")
            root_at, root_size = struct.unpack_from("<QQ", header, 8)
            self._leaves_at, = struct.unpack_from("<Q", header, 40)
            self._tiles_at, = struct.unpack_from("<Q", header, 56)
            self._directory_compression, self._tile_compression = header[97], header[98]
            for compression in (self._directory_compression, self._tile_compression):
                if compression not in (_NO_COMPRESSION, _GZIP):
                    raise ValueError("unsupported PMTiles compression")
            self._root = self._read_directory(f, root_at, root_size)
        self._leaf = functools.lru_cache(maxsize=_LEAF_CACHE)(self._load_leaf)

    def roads(self, x: int, y: int) -> list[Road]:
        """Roads of a zoom 14 tile; empty when the archive does not have it."""
        tile = self._tile(tile_id(ZOOM, x, y))
        return decode_roads(tile, x, y) if tile is not None else []

    def _read_directory(self, f: BinaryIO, offset: int, size: int) -> Directory:
        f.seek(offset)
        return _parse_directory(_decompress(f.read(size), self._directory_compression))

    def _load_leaf(self, offset: int, size: int) -> Directory:
        with self._path.open("rb") as f:
            return self._read_directory(f, self._leaves_at + offset, size)

    def _tile(self, wanted: int) -> bytes | None:
        directory = self._root
        for _ in range(_MAX_DEPTH):
            ids, runs, lengths, offsets = directory
            i = bisect_right(ids, wanted) - 1
            if i < 0:
                return None
            if runs[i] == 0:  # a leaf directory
                directory = self._leaf(offsets[i], lengths[i])
                continue
            if wanted >= ids[i] + runs[i]:
                return None
            with self._path.open("rb") as f:
                f.seek(self._tiles_at + offsets[i])
                return _decompress(f.read(lengths[i]), self._tile_compression)
        return None
