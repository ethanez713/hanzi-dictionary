"""The whole build over a handful of characters: fixture snapshots -> hanzi.db -> packs."""
import contextlib
import io
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from pipeline import build, lookalike, package, qa

FILES = {
    "unihan": {
        "Unihan_Readings.txt": (
            "U+65E5\tkMandarin\trì\n"
            "U+65E5\tkDefinition\tsun; day\n"
            "U+65E5\tkHanyuPinlu\trì(900)\n"
            "U+6708\tkMandarin\tyuè\n"
            "U+660E\tkMandarin\tmíng\n"
            "U+660E\tkHanyuPinlu\tmíng(500)\n"
            "U+5730\tkMandarin\tde dì\n"
            "U+8BF4\tkMandarin\tshuō\n"
            "U+8AAA\tkMandarin\tshuō\n"
        ),
        "Unihan_Variants.txt": "U+8AAA\tkSimplifiedVariant\tU+8BF4\nU+8BF4\tkTraditionalVariant\tU+8AAA\n",
        "Unihan_IRGSources.txt": "U+65E5\tkTotalStrokes\t4\nU+660E\tkTotalStrokes\t8\n",
    },
    "makemeahanzi": {
        "dictionary.txt": json.dumps({"character": "明", "decomposition": "⿰日月"}, ensure_ascii=False) + "\n",
        "graphics.txt": "".join(
            json.dumps({"character": c, "strokes": ["M 0 0 L 5 9 Z"], "medians": []}, ensure_ascii=False) + "\n"
            for c in "明鿿"
        ),
    },
    "cjkvi-ids": {
        "ids.txt": (
            "U+65E5\t日\t⿴囗一\nU+6708\t月\t⿵冂二\nU+660E\t明\t⿰日月\n"
            "U+5730\t地\t⿰土也\nU+8BF4\t说\t⿰讠兑\nU+8AAA\t說\t⿰言兌\n"
        ),
    },
    "opencc": {"STCharacters.txt": "说\t說\n", "TSCharacters.txt": "說\t说\n"},
    "wiktextract": {"zh-single-char.jsonl": ""},
    "hsk": {"complete.min.json": json.dumps([{"s": "说明", "l": ["n3"]}], ensure_ascii=False)},
    "cedict": {"cedict_ts.u8": "說明 说明 [shuo1 ming2] /to explain/\n日 日 [ri4] /sun/\n"},
    "wordfreq": {"zh_cn_full.txt": "说明 120\n"},
    "tatoeba": {
        "cmn_sentences.tsv": "1\tcmn\t请说明。\n",
        "eng_sentences.tsv": "2\teng\tPlease explain.\n",
        "links.csv": "1\t2\n",
    },
}


class BuildEndToEndTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.out = Path(tmp.name) / "build"
        self.snapshots = Path(tmp.name) / "snapshots"
        for source, files in FILES.items():
            self.write_snapshot(source, files)

        self.patch(build, SNAPSHOT_ROOT=self.snapshots, BUILD_DIR=self.out,
                   QUALITY_CACHE=self.out / "no-scores.jsonl")
        self.patch(package, SOURCE_DB=self.out / "hanzi.db", CORE_DB=self.out / "core.db",
                   IDS_DB=self.out / "ids.db", JSONL_DUMP=self.out / "hanzi-dataset.jsonl",
                   HSK_LEVELS=self.out / "hsk-levels.json")
        self.patch(qa, DB_PATH=self.out / "hanzi.db", STATS_PATH=self.out / "build_stats.json")
        # The look-alike dataset only validates against the full Unihan tables.
        self.patch(lookalike, ensure_dataset=lambda unihan_dir: [])

    def patch(self, module, **attributes):
        patcher = mock.patch.multiple(module, **attributes)
        patcher.start()
        self.addCleanup(patcher.stop)

    def write_snapshot(self, source, files, license_="CC0"):
        directory = self.snapshots / source / "v1"
        directory.mkdir(parents=True, exist_ok=True)
        for name, text in files.items():
            (directory / name).write_text(text, encoding="utf-8")
        (directory / "manifest.json").write_text(json.dumps({
            "source": source, "url": "https://example.org", "version": "v1",
            "license": license_, "retrieved_at": "2026-01-01T00:00:00+00:00", "files": {},
        }))

    def quietly(self, step):
        with contextlib.redirect_stdout(io.StringIO()):
            return step()

    def rows(self, db, sql):
        with contextlib.closing(sqlite3.connect(self.out / db)) as conn:
            return conn.execute(sql).fetchall()

    def test_the_pack_holds_the_sources_split_by_license(self):
        self.quietly(build.build)
        self.quietly(package.package)

        self.assertEqual([("U+660E",)], self.rows("core.db", "SELECT glyph_id FROM glyph_fts WHERE glyph_fts MATCH 'pinyin:ming'"))
        self.assertEqual([("说明", "shuō míng", 3)], self.rows("core.db", "SELECT simp, pinyin, hsk FROM word"))
        self.assertEqual([("说明", "请说明。", "Please explain.")], self.rows("core.db", "SELECT simp, zh, en FROM sentence"))
        self.assertEqual({"日", "月"}, {c for (c,) in self.rows("core.db", "SELECT component_id FROM component_use WHERE glyph_id = 'U+660E'")})
        self.assertEqual([("U+8AAA", "U+8BF4")], self.rows("core.db", "SELECT from_glyph, to_glyph FROM variant_edge"))
        self.assertEqual([("makemeahanzi",)], self.rows("core.db", "SELECT DISTINCT source_id FROM decomposition"))
        self.assertEqual([("cjkvi-ids",)], self.rows("ids.db", "SELECT DISTINCT source_id FROM decomposition"))
        self.assertEqual([("U+660E", 0)], self.rows("core.db", "SELECT glyph_id, meaning_strokes FROM glyph_outline"))
        for db in ("core.db", "ids.db"):
            self.assertEqual([(package.SCHEMA_USER_VERSION,)], self.rows(db, "PRAGMA user_version"))
        self.assertTrue(package.JSONL_DUMP.exists())
        self.assertTrue(self.quietly(qa.run_qa))

    def test_mainland_and_taiwan_readings_are_separate(self):
        self.quietly(build.build)
        self.assertEqual({("de",), ("dì",)}, set(self.rows("hanzi.db", "SELECT value FROM reading WHERE glyph_id = 'U+5730'")))

    def test_the_positional_id_map_ships_only_for_the_release_it_was_numbered_from(self):
        self.quietly(build.build)
        self.assertEqual([], self.rows("hanzi.db", "SELECT * FROM word_id_alias"))
        with mock.patch.object(build, "POSITIONAL_ID_CEDICT", "v1"):
            self.quietly(build.build)
        self.assertEqual([("w000001",)], self.rows("hanzi.db", "SELECT old_id FROM word_id_alias"))

    def test_a_rebuild_maps_a_corrected_word_to_its_new_id(self):
        self.quietly(build.build)
        self.quietly(package.package)
        [(before,)] = self.rows("core.db", "SELECT id FROM word")
        self.write_snapshot("cedict", {"cedict_ts.u8": "說明 说明 [shuo1 ming5] /to explain/\n"})
        self.quietly(build.build)
        self.quietly(package.package)
        [(after,)] = self.rows("core.db", "SELECT id FROM word")
        self.assertNotEqual(before, after)
        self.assertEqual([(before, after)], self.rows("core.db", "SELECT old_id, new_id FROM word_id_alias"))

    def test_two_builds_of_the_same_snapshots_are_identical(self):
        dumps = []
        for _ in range(2):
            self.quietly(build.build)
            with contextlib.closing(sqlite3.connect(self.out / "hanzi.db")) as conn:
                dumps.append(list(conn.iterdump()))
        self.assertEqual(*dumps)

    def test_a_restricted_source_blocks_the_open_dump_but_not_the_personal_pack(self):
        self.write_snapshot("tatoeba", FILES["tatoeba"], license_="CC BY-NC-ND 4.0")
        self.quietly(build.build)
        self.quietly(package.package)
        self.assertTrue(package.CORE_DB.exists())
        self.assertFalse(package.JSONL_DUMP.exists())
        self.assertFalse(self.quietly(qa.run_qa))

    def test_a_build_that_dies_leaves_nothing_to_package(self):
        self.quietly(build.build)
        with mock.patch.object(build.load, "load_words", side_effect=MemoryError), self.assertRaises(MemoryError):
            self.quietly(build.build)
        with self.assertRaises(FileNotFoundError):
            self.quietly(package.package)

    def test_a_broken_database_is_refused(self):
        self.quietly(build.build)
        self.quietly(package.package)
        with contextlib.closing(sqlite3.connect(self.out / "hanzi.db")) as conn:
            conn.execute("DELETE FROM word")
            conn.commit()
        with self.assertRaisesRegex(SystemExit, "word: empty"):
            self.quietly(package.package)
        self.assertTrue(package.CORE_DB.exists(), "the last good pack is left alone")


if __name__ == "__main__":
    unittest.main()
