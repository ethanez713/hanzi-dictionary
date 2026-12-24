"""Carry word ids from the last packaged pack into the next one.

A word id is a hash of the entry (build.stable_word_id), so CC-CEDICT correcting an entry's
pinyin gives it a new id, while user.db still holds the old one. Each build therefore compares
itself with the pack packaged before it and ships old id -> new id in word_id_alias, which the
app applies on opening the pack.
"""
from __future__ import annotations

import collections
import contextlib
import sqlite3
from collections.abc import Iterable
from pathlib import Path
from typing import NamedTuple


class Word(NamedTuple):
    id: str
    simp: str
    trad: str
    pinyin: str


class PreviousPack(NamedTuple):
    words: list[Word]
    aliases: dict[str, str]


def read_previous(core_db: Path) -> PreviousPack | None:
    if not core_db.exists():
        return None
    with contextlib.closing(sqlite3.connect(core_db)) as conn:
        words = [Word(*row) for row in conn.execute("SELECT id, simp, trad, pinyin FROM word")]
        has_aliases = conn.execute("SELECT 1 FROM sqlite_master WHERE name = 'word_id_alias'").fetchone()
        aliases = dict(conn.execute("SELECT old_id, new_id FROM word_id_alias")) if has_aliases else {}
    return PreviousPack(words, aliases)


def carry_over(previous: PreviousPack, words: Iterable[Word]) -> tuple[dict[str, str], list[Word]]:
    """(old id -> current id, previous words with no clear successor).

    A vanished id goes to the one new entry written the same way. With several candidates the
    word is reported instead: a wrong guess would move someone's schedule to another word."""
    current = {w.id: w for w in words}
    before = {w.id for w in previous.words}
    vanished: dict[tuple[str, str], list[Word]] = collections.defaultdict(list)
    added: dict[tuple[str, str], list[Word]] = collections.defaultdict(list)
    for w in previous.words:
        if w.id not in current:
            vanished[w.simp, w.trad].append(w)
    for w in current.values():
        if w.id not in before:
            added[w.simp, w.trad].append(w)

    renamed: dict[str, str] = {}
    lost: list[Word] = []
    for written, olds in vanished.items():
        news = added[written]
        if len(olds) == 1 and len(news) == 1:
            renamed[olds[0].id] = news[0].id
        else:
            lost += olds

    # Every earlier alias is kept and pointed at the newest id, so an app that skipped a pack
    # still finds its way.
    chained = {old: renamed.get(new, new) for old, new in previous.aliases.items()}
    aliases = {old: new for old, new in {**chained, **renamed}.items() if new in current and old not in current}
    return aliases, lost
