"""Saved words must survive CC-CEDICT correcting an entry, which changes its content-hash id."""
import contextlib
import sqlite3
import tempfile
import unittest
from pathlib import Path

from pipeline import word_ids


def word(wid, simp, pinyin, trad=None):
    return word_ids.Word(wid, simp, trad or simp, pinyin)


class CarryOver(unittest.TestCase):
    def carry(self, before, after, aliases=None):
        return word_ids.carry_over(word_ids.PreviousPack(before, aliases or {}), after)

    def test_a_corrected_pinyin_maps_to_the_corrected_entry(self):
        kept = word("wk", "你好", "nǐ hǎo")
        aliases, lost = self.carry([kept, word("wa", "头发", "tóu fā")], [kept, word("wb", "头发", "tóu fa")])
        self.assertEqual(({"wa": "wb"}, []), (aliases, lost))

    def test_a_second_reading_that_is_still_there_is_not_taken_for_the_correction(self):
        other = word("wo", "长大", "cháng dà")
        aliases, _ = self.carry([other, word("wa", "长大", "zhàng dà")], [other, word("wb", "长大", "zhǎng dà")])
        self.assertEqual({"wa": "wb"}, aliases)

    def test_two_possible_successors_are_reported_not_guessed(self):
        gone = word("wa", "行行", "xíng xíng")
        aliases, lost = self.carry([gone], [word("wb", "行行", "háng háng"), word("wc", "行行", "xíng háng")])
        self.assertEqual(({}, [gone]), (aliases, lost))

    def test_a_removed_entry_is_reported(self):
        gone = word("wa", "旧词", "jiù cí")
        self.assertEqual(({}, [gone]), self.carry([gone], [word("wb", "新词", "xīn cí")]))

    def test_earlier_aliases_follow_a_later_correction(self):
        """An app that skips a pack must still get from the first id to the newest."""
        aliases, _ = self.carry([word("wb", "头发", "tóu fa")], [word("wc", "头发", "tóu fà")],
                                aliases={"w000001": "wb", "wa": "wb"})
        self.assertEqual({"w000001": "wc", "wa": "wc", "wb": "wc"}, aliases)

    def test_a_correction_that_is_reverted_leaves_no_alias_for_a_live_id(self):
        aliases, _ = self.carry([word("wb", "头发", "tóu fa")], [word("wa", "头发", "tóu fā")], aliases={"wa": "wb"})
        self.assertEqual({"wb": "wa"}, aliases)


class ReadPrevious(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.pack = Path(tmp.name) / "core.db"

    def test_no_pack_is_none(self):
        self.assertIsNone(word_ids.read_previous(self.pack))
        self.assertFalse(self.pack.exists())

    def test_reads_words_and_aliases_and_tolerates_a_pack_from_before_aliases(self):
        with contextlib.closing(sqlite3.connect(self.pack)) as conn:
            conn.execute("CREATE TABLE word (id, simp, trad, pinyin)")
            conn.execute("INSERT INTO word VALUES ('wa', '头发', '頭髮', 'tóu fa')")
            conn.commit()
            self.assertEqual(word_ids.PreviousPack([word("wa", "头发", "tóu fa", "頭髮")], {}),
                             word_ids.read_previous(self.pack))
            conn.execute("CREATE TABLE word_id_alias (old_id, new_id)")
            conn.execute("INSERT INTO word_id_alias VALUES ('w000001', 'wa')")
            conn.commit()
        self.assertEqual({"w000001": "wa"}, word_ids.read_previous(self.pack).aliases)


if __name__ == "__main__":
    unittest.main()
