import tempfile
import tkinter as tk
import unittest
from pathlib import Path
from unittest.mock import patch

import letters
import theme
from typewriter import TypewriterDesk


class MiniTypewriterTests(unittest.TestCase):
    def setUp(self):
        self.tempdir = tempfile.TemporaryDirectory()
        self.directory = Path(self.tempdir.name)
        self.patcher = patch.object(letters, "DIRECTORY", self.directory)
        self.patcher.start()
        self.root = tk.Tk()
        self.root.withdraw()
        theme.apply(self.root)
        self.desk = TypewriterDesk(self.root, lambda message: self.fail(f"Unexpected error: {message}"))
        self.desk.sound.set(False)

    def tearDown(self):
        try:
            if self.desk.mini is not None:
                self.desk.mini.destroy()
            self.root.destroy()
        finally:
            self.patcher.stop()
            self.tempdir.cleanup()

    def reload_note(self, note_id):
        store = letters.LetterStore(self.directory / "Typewriter" / "pages.json")
        return next((note for note in store.notes if note.id == note_id), None)

    def test_main_editor_blocks_survive_close_with_mini_open(self):
        self.desk.open_mini()
        note = self.desk.mini_note
        self.desk.open(note)
        pieces = letters.parse_composition(
            '{"pieces":[{"type":"title","text":"Launch Plan"},'
            '{"type":"table","columns":["Task","Owner"],"rows":[["Docs","Alex"]]}]}'
        )
        self.assertTrue(self.desk.insert_composition(pieces, "1.0", "1.0"))
        self.desk.finish_feed()
        self.desk.flush()
        self.assertEqual(len(note.blocks), 2)
        self.assertEqual(str(self.desk.mini_editor.cget("state")), "disabled")
        self.assertFalse(
            self.desk.insert_composition([{"kind": "text", "text": "overwrite"}], "1.0", "end-1c", self.desk.mini_editor)
        )
        self.desk.close()
        reloaded = self.reload_note(note.id)
        self.assertIsNotNone(reloaded)
        self.assertEqual(len(reloaded.blocks), 2)
        self.assertIn("LAUNCH PLAN", reloaded.text)
        self.assertIn("Docs | Alex", reloaded.text)

    def test_struck_quick_letter_is_readonly_in_mini(self):
        self.desk.open_mini()
        note = self.desk.mini_note
        note.glyphs = [{"text": "A", "struck": True, "jitter": 0}, {"text": "B", "struck": False, "jitter": 0}]
        self.desk.store.update(note)
        self.desk.open(note)
        self.desk.flush()
        self.assertEqual(str(self.desk.mini_editor.cget("state")), "disabled")
        self.desk.close_mini(preserve=True)
        reloaded = self.reload_note(note.id)
        self.assertEqual(reloaded.glyphs, note.glyphs)

    def test_plain_mini_edit_saves_and_syncs_to_main_editor(self):
        self.desk.open_mini()
        note = self.desk.mini_note
        self.desk.open(note)
        self.assertEqual(str(self.desk.mini_editor.cget("state")), "normal")
        self.assertTrue(
            self.desk.insert_composition([{"kind": "text", "text": "Synthetic note"}], "1.0", "end-1c", self.desk.mini_editor)
        )
        self.assertEqual(note.text, "Synthetic note")
        self.assertEqual(self.desk.editor.get("1.0", "end-1c"), "Synthetic note")
        self.desk.close()
        reloaded = self.reload_note(note.id)
        self.assertEqual(reloaded.text, "Synthetic note")

    def test_mini_limit_excludes_newlines(self):
        self.desk.open_mini()
        note = self.desk.mini_note
        text = "a" * (letters.LIMIT - 1) + "\n" * 5 + "b" + "c"
        self.desk.insert_composition([{"kind": "text", "text": text}], "1.0", "end-1c", self.desk.mini_editor)
        self.assertEqual(note.character_count, letters.LIMIT)
        self.assertIn("b", note.text)
        self.assertNotIn("c", note.text)

    def test_deleted_and_purged_quick_letter_syncs_mini(self):
        self.desk.open_mini()
        note = self.desk.mini_note
        self.desk.open(note)
        self.desk.store.delete(note)
        self.desk.sync_mini()
        self.assertEqual(str(self.desk.mini_editor.cget("state")), "disabled")
        self.desk.store.purge(note)
        self.desk.sync_mini()
        self.assertIsNone(self.desk.mini)
        self.assertIsNone(self.desk.mini_note)


if __name__ == "__main__":
    unittest.main()
