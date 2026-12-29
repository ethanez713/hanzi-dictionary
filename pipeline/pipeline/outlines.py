"""Brush-stroke outlines of the characters in the pack, and which strokes carry the meaning.

The outlines are makemeahanzi's graphics.txt (Arphic Public License). Its sibling
dictionary.txt says which part of the decomposition each stroke belongs to; which part is the
*meaning* part is the app's own component_use, never the dictionary radical, because the two
differ on characters like 靓 (radical 青, meaning 见).
"""
from __future__ import annotations

import json
import re
import zlib
from collections.abc import Iterable
from pathlib import Path

from pipeline.radicals import RADICAL_PARENT

GRAPHICS_LICENSE = "Arphic Public License"
MAX_MASKED_STROKES = 63  # the mask is a signed 64-bit column

# One shape under several code points; RADICAL_PARENT holds only the forms that abbreviate a character.
_SAME_SHAPE = {"⻏": "阝", "⻖": "阝", "⺩": "𤣩", "王": "𤣩"}
_IDS_ARITY = {**{op: 2 for op in "⿰⿱⿴⿵⿶⿷⿸⿹⿺⿻"}, "⿲": 3, "⿳": 3}
_COMMANDS = {"M": (0, 1), "L": (1, 1), "Q": (2, 2), "C": (3, 3)}
_TOKEN = re.compile(r"[A-Za-z]|-?\d+(?:\.\d+)?")


def _varint(value: int) -> bytes:
    zigzag = value * 2 if value >= 0 else -value * 2 - 1
    out = bytearray()
    while zigzag >= 0x80:
        out.append(zigzag & 0x7F | 0x80)
        zigzag >>= 7
    out.append(zigzag)
    return bytes(out)


def _segments(path: str) -> list[tuple[str, list[int]]]:
    segments: list[tuple[str, list[int]]] = []
    for token in _TOKEN.findall(path):
        if token == "Z":
            continue
        if token.isalpha():
            segments.append((token, []))
        else:
            segments[-1][1].append(round(float(token)))
    return segments


def encode_strokes(paths: list[str]) -> bytes:
    """Deflated: stroke count, then per stroke its segment count, one command byte per segment
    and every coordinate as a zigzag varint delta from the previous point, x and y in turn.
    `decodeStrokes` in the app's :core reads it back."""
    raw = bytearray(_varint(len(paths)))
    for path in paths:
        segments = _segments(path)
        raw += _varint(len(segments))
        raw += bytes(_COMMANDS[command][0] for command, _ in segments)
        x = y = 0
        for command, coordinates in segments:
            if len(coordinates) != 2 * _COMMANDS[command][1]:
                raise ValueError(f"{command} with {len(coordinates)} coordinates in {path!r}")
            for px, py in zip(coordinates[::2], coordinates[1::2]):
                raw += _varint(px - x) + _varint(py - y)
                x, y = px, py
    deflate = zlib.compressobj(9, zlib.DEFLATED, -15)
    return deflate.compress(bytes(raw)) + deflate.flush()


def _part_paths(ids: str) -> dict[str, list[tuple[int, ...]]]:
    """Each character in [ids] with the tree positions it stands at: ⿰氵青 → 氵 (0,), 青 (1,)."""
    parts: dict[str, list[tuple[int, ...]]] = {}
    pending: list[tuple[int, ...]] = [()]
    for char in ids:
        if not pending:
            break
        here = pending.pop()
        if char in _IDS_ARITY:
            pending += [(*here, child) for child in reversed(range(_IDS_ARITY[char]))]
        else:
            parts.setdefault(char, []).append(here)
    return parts


def _shape(char: str) -> str:
    folded = _SAME_SHAPE.get(char, char)
    return RADICAL_PARENT.get(folded, folded)


def _strokes_of(component: str, parts: dict[str, list[tuple[int, ...]]], matches: list[list[int] | None]) -> set[int]:
    places = [place for char, found in parts.items() if _shape(char) == _shape(component) for place in found]
    return {
        i for i, match in enumerate(matches)
        if match is not None and any(tuple(match[: len(place)]) == place for place in places if place)
    }


def meaning_strokes(roles: Iterable[tuple[str, str]], ids: str, matches: list[list[int] | None]) -> set[int]:
    """The strokes of the parts [roles] calls purely semantic. Empty when any such part can't be
    found in [ids], or shares strokes with a part that carries sound: half a colouring would
    say something false about the rest."""
    parts = _part_paths(ids)
    meaning: set[int] = set()
    other: set[int] = set()
    for component, function in roles:
        strokes = _strokes_of(component, parts, matches)
        if function != "semantic":
            other |= strokes
        elif strokes:
            meaning |= strokes
        else:
            return set()
    return set() if meaning & other else meaning


def outline_rows(
    snapshot: Path, glyph_ids: dict[str, str], component_use: Iterable[tuple],
) -> list[tuple[str, bytes, int]]:
    """(glyph id, encoded strokes, meaning-stroke bitmask) for the characters in [glyph_ids]."""
    roles: dict[str, list[tuple[str, str]]] = {}
    for glyph_id, component, _, function, *_ in component_use:
        roles.setdefault(glyph_id, []).append((component, function))
    decomposed = {
        entry["character"]: entry
        for entry in map(json.loads, (snapshot / "dictionary.txt").open(encoding="utf-8"))
    }
    rows = []
    for graphic in map(json.loads, (snapshot / "graphics.txt").open(encoding="utf-8")):
        glyph_id = glyph_ids.get(graphic["character"])
        if glyph_id is None:
            continue
        strokes = graphic["strokes"]
        entry = decomposed.get(graphic["character"], {})
        matches = entry.get("matches") or []
        red: set[int] = set()
        if len(matches) == len(strokes) <= MAX_MASKED_STROKES:
            red = meaning_strokes(roles.get(glyph_id, []), entry.get("decomposition", ""), matches)
        rows.append((glyph_id, encode_strokes(strokes), sum(1 << i for i in red)))
    return rows
