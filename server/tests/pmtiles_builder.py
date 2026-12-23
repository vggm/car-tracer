"""Writes a small PMTiles v3 archive of zoom 14 vector tiles with a `roads` layer."""
import gzip
import struct
from pathlib import Path

from app.vector_map import tile_id

ZOOM = 14


def _varint(value: int) -> bytes:
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return bytes(out)


def _number(field: int, value: int) -> bytes:
    return _varint(field << 3) + _varint(value)


def _bytes(field: int, data: bytes) -> bytes:
    return _varint(field << 3 | 2) + _varint(len(data)) + data


def _zigzag(value: int) -> int:
    return value << 1 if value >= 0 else (-value << 1) - 1


def _geometry(line: list[tuple[int, int]]) -> bytes:
    x = y = 0
    commands = []
    for i, (px, py) in enumerate(line):
        if i == 0:
            commands.append(1 << 3 | 1)  # move to
        elif i == 1:
            commands.append((len(line) - 1) << 3 | 2)  # line to
        commands += [_zigzag(px - x), _zigzag(py - y)]
        x, y = px, py
    return b"".join(map(_varint, commands))


def _tile(features: list[tuple[dict, list[tuple[int, int]]]]) -> bytes:
    keys: list[str] = []
    values: list[bytes] = []
    body = b""
    for props, line in features:
        tags = b""
        for key, value in props.items():
            if key not in keys:
                keys.append(key)
            encoded = (_number(7, int(value)) if isinstance(value, bool)
                       else _bytes(1, value.encode()))
            if encoded not in values:
                values.append(encoded)
            tags += _varint(keys.index(key)) + _varint(values.index(encoded))
        body += _bytes(2, _bytes(2, tags) + _number(3, 2) + _bytes(4, _geometry(line)))
    layer = (_bytes(1, b"roads") + body + b"".join(_bytes(3, k.encode()) for k in keys)
             + b"".join(_bytes(4, v) for v in values) + _number(5, 4096))
    return _bytes(3, layer)


def _directory(entries: list[tuple[int, int, int, int]]) -> bytes:
    """Entries are (tile id, run length, length, offset)."""
    out = _varint(len(entries))
    last = 0
    for entry in entries:
        out += _varint(entry[0] - last)
        last = entry[0]
    out += b"".join(_varint(e[1]) for e in entries)
    out += b"".join(_varint(e[2]) for e in entries)
    out += b"".join(_varint(e[3] + 1) for e in entries)
    return gzip.compress(out)


def build_pmtiles(path: Path, tiles: dict, leaf: bool = False) -> None:
    """`tiles` maps (x, y) to a list of (properties, [(px, py), ...]) roads."""
    data = b""
    entries = []
    for number, key in sorted((tile_id(ZOOM, *key), key) for key in tiles):
        blob = gzip.compress(_tile(tiles[key]))
        entries.append((number, 1, len(blob), len(data)))
        data += blob
    leaves = b""
    if leaf:
        leaves = _directory(entries)
        entries = [(entries[0][0], 0, len(leaves), 0)]
    root = _directory(entries)

    header = bytearray(127)
    header[:8] = b"PMTiles\x03"
    root_at = len(header)
    leaves_at = root_at + len(root)
    data_at = leaves_at + len(leaves)
    struct.pack_into("<QQ", header, 8, root_at, len(root))
    struct.pack_into("<QQ", header, 40, leaves_at, len(leaves))
    struct.pack_into("<QQ", header, 56, data_at, len(data))
    header[97] = header[98] = 2  # gzip
    header[99] = 1  # vector tiles
    header[100] = header[101] = ZOOM
    Path(path).write_bytes(bytes(header) + root + leaves + data)
