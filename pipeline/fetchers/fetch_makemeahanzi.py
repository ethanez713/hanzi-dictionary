"""Fetch makemeahanzi dictionary.txt (decomposition, semantic/phonetic etymology fields) and
graphics.txt (brush-stroke outlines).

Per the repo's own COPYING file, dictionary.txt (derived from Unihan+CJKlib) is
LGPL-3.0-or-later, a copyleft license, and graphics.txt (derived from Arphic's Kaiti fonts) is
under the Arphic Public License. The manifest's license is dictionary.txt's; the pack lists the
outlines as a source of their own (pipeline/outlines.py).
https://github.com/skishore/makemeahanzi
"""
from __future__ import annotations

import json
from pathlib import Path

from fetchers.common import git_shallow_clone, manifest_exists, snapshot_dir, start_snapshot, write_manifest

REPO_URL = "https://github.com/skishore/makemeahanzi"
LICENSE = "LGPL-3.0-or-later"

TRACKED_FILES = ["dictionary.txt", "graphics.txt"]


def _already_complete(version: str) -> bool:
    if not manifest_exists("makemeahanzi", version):
        return False
    manifest = json.loads((snapshot_dir("makemeahanzi", version) / "manifest.json").read_text())
    return set(TRACKED_FILES) <= manifest["files"].keys()


def fetch(force: bool = False) -> Path:
    tmp_clone = snapshot_dir("makemeahanzi", "_tmp_clone")
    commit = git_shallow_clone(REPO_URL, tmp_clone)
    version = commit[:12]

    if not force and _already_complete(version):
        print(f"makemeahanzi {version} already fetched, skipping")
        import shutil

        shutil.rmtree(tmp_clone)
        return snapshot_dir("makemeahanzi", version)

    out_dir = start_snapshot("makemeahanzi", version)
    tracked = []
    for name in TRACKED_FILES:
        src = tmp_clone / name
        if not src.exists():
            raise FileNotFoundError(f"expected {name} in makemeahanzi repo, not found")
        dest = out_dir / name
        dest.write_bytes(src.read_bytes())
        tracked.append(dest)

    import shutil

    shutil.rmtree(tmp_clone)

    write_manifest("makemeahanzi", REPO_URL, version, LICENSE, out_dir, tracked)
    print(f"makemeahanzi {version}: {len(tracked)} files -> {out_dir}")
    return out_dir


if __name__ == "__main__":
    fetch()
