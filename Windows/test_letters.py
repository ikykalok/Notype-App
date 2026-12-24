import json
from pathlib import Path
import tempfile
import unittest

from letters import Letter, LetterStore, block_text, parse_composition, render_letter


class LetterTests(unittest.TestCase):
    def test_structured_composition(self):
        response = '{"pieces":[{"type":"title","text":"Synthetic title"}, {"type":"table","columns":["A"],"rows":[["B"]]}, {"type":"diagram","nodes":[{"id":"x","label":"Start"},{"id":"y","label":"Finish"}],"edges":[{"from":"x","to":"y"}]}]}'
        pieces = parse_composition(response)
        self.assertEqual([item["kind"] for item in pieces], ["title", "table", "diagram"])
        self.assertEqual(block_text(pieces[0]), "SYNTHETIC TITLE")
        self.assertIn("Start → Finish", block_text(pieces[2]))

    def test_table_rows_match_column_count(self):
        response = json.dumps({"pieces": [{"type": "table", "columns": ["Subject", "Marks"],
                              "rows": [["DBMS", "90", "extra"], ["Python"], ["Math", "85"]]}]})
        table = parse_composition(response)[0]
        self.assertEqual(table["rows"], [["DBMS", "90"], ["Python", ""], ["Math", "85"]])
        self.assertEqual(block_text(table), "Subject | Marks\nDBMS | 90\nPython | \nMath | 85")

    def test_table_skips_empty_and_invalid_rows_but_keeps_zero_and_false(self):
        response = json.dumps({"pieces": [{"type": "table", "columns": ["Name", "Value"],
                              "rows": [[], [" ", "\t"], [None, None], "bad", {"bad": "row"},
                                       [" count ", 0], ["flag", False]]}]})
        table = parse_composition(response)[0]
        self.assertEqual(table["rows"], [["count", "0"], ["flag", "False"]])

    def test_table_normalization_respects_existing_limits(self):
        response = json.dumps({"pieces": [{"type": "table", "columns": ["H" * 120] * 10,
                              "rows": [["V" * 250]] * 35}]})
        table = parse_composition(response)[0]
        self.assertEqual(table["columns"], ["H" * 100] * 8)
        self.assertEqual(table["rows"], [["V" * 200] + [""] * 7] * 30)

    def test_letter_persistence_and_trash(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "pages.json"
            store = LetterStore(path)
            note = store.new()
            note.glyphs = [{"text": "A", "struck": True}, {"text": "B", "struck": False}]
            store.update(note)
            self.assertEqual(note.text, "B")
            store.delete(note)
            restored_store = LetterStore(path)
            self.assertIsNotNone(restored_store.notes[0].deletedAt)
            restored_store.restore(restored_store.notes[0])
            self.assertIsNone(LetterStore(path).notes[0].deletedAt)

    def test_render_page_dimensions(self):
        note = Letter(glyphs=[{"text": "A", "struck": True}, {"text": "B", "struck": False}])
        self.assertEqual(render_letter(note)[0].size, (1190, 1684))


if __name__ == "__main__":
    unittest.main()
