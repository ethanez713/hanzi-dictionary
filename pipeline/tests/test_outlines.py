"""The meaning part is coloured by the app's roles, and only when its strokes can be told apart."""
import unittest
import zlib

from pipeline import outlines


def tree(*counts):
    return [[part] for part, count in enumerate(counts) for _ in range(count)]


class MeaningStrokes(unittest.TestCase):
    def test_the_dictionary_radical_is_not_taken_for_the_meaning(self):
        """All three have 青 as their dictionary radical, and it lends each of them its sound."""
        self.assertEqual(
            set(range(8, 12)),
            outlines.meaning_strokes([("青", "phonetic"), ("见", "semantic")], "⿰青见", tree(8, 4)),
        )
        for roles, ids, matches in [
            ([("青", "both"), ("争", "phonetic")], "⿰青争", tree(8, 6)),
            ([("立", "unknown"), ("青", "phonetic")], "⿰立青", tree(5, 8)),
        ]:
            with self.subTest(ids=ids):
                self.assertEqual(set(), outlines.meaning_strokes(roles, ids, matches))

    def test_a_radical_is_found_under_its_other_shape(self):
        self.assertEqual(
            {0, 1, 2}, outlines.meaning_strokes([("水", "semantic"), ("青", "phonetic")], "⿰氵青", tree(3, 8)),
        )
        self.assertEqual({2, 3}, outlines.meaning_strokes([("⻏", "semantic")], "⿰者阝", tree(2, 2)))

    def test_a_part_inside_a_part(self):
        matches = [[0]] * 4 + [[1, 0]] * 4 + [[1, 1]] * 4
        self.assertEqual(
            {8, 9, 10, 11}, outlines.meaning_strokes([("心", "semantic"), ("木", "phonetic")], "⿰木⿱日心", matches),
        )

    def test_a_missing_meaning_part_leaves_the_character_plain(self):
        roles = [("囧", "semantic"), ("月", "semantic")]
        self.assertEqual(set(), outlines.meaning_strokes(roles, "⿰日月", tree(4, 4)))

    def test_strokes_of_no_known_part_stay_plain(self):
        self.assertEqual(
            {0}, outlines.meaning_strokes([("氵", "semantic")], "⿰氵青", [[0], None, [1]]),
        )


class Encoding(unittest.TestCase):
    def test_layout(self):
        raw = zlib.decompress(outlines.encode_strokes(["M 10 -5 Q 12 0 9.6 3 L 10 70 Z"]), -15)
        self.assertEqual(bytes([2, 6, 0, 2, 1, 20, 9, 4, 10, 3, 6, 0, 0x86, 1]), raw)

    def test_a_malformed_path_fails_the_build(self):
        with self.assertRaises(ValueError):
            outlines.encode_strokes(["M 10 5 Q 1 2 3 Z"])


if __name__ == "__main__":
    unittest.main()
