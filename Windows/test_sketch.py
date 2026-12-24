"""Synthetic tables and diagrams, drawn and edited in a hidden letter."""

from pathlib import Path
import tempfile
import tkinter as tk
import unittest
from unittest.mock import patch

from PIL import ImageFont

import letters
from letters import parse_composition, resource_path
from sketch import arrange, levels, render_block
import theme
from typewriter import TypewriterDesk

REPLY = ('{"pieces":[{"type":"text","text":"Plan"},{"type":"table","columns":["Day","Task"],"rows":[["Monday","Sow"]]},'
         '{"type":"diagram","title":"Flow","nodes":[{"id":"a","label":"Start"},{"id":"b","label":"Ready?","shape":"diamond"},'
         '{"id":"c","label":"Wait"},{"id":"d","label":"Go"}],"edges":[{"from":"a","to":"b"},{"from":"b","to":"c","label":"no"},'
         '{"from":"c","to":"b"},{"from":"b","to":"d","label":"yes"}]}]}')


class LayoutTests(unittest.TestCase):
    def test_loops_do_not_push_steps_apart(self):
        block = parse_composition(REPLY)[2]
        self.assertEqual(levels(block["nodes"], block["edges"]), {"a": 0, "b": 1, "c": 2, "d": 2})
        ring = [{"from": "a", "to": "b"}, {"from": "b", "to": "a"}, {"from": "a", "to": "a"}]
        self.assertEqual(levels([{"id": "a"}, {"id": "b"}], ring), {"a": 0, "b": 1})

    def test_boxes_never_overlap(self):
        chain = {"nodes": [{"id": str(index)} for index in range(12)],
                 "edges": [{"from": str(index), "to": str(index + 1)} for index in range(11)]}
        boxes, size = arrange(chain, 10)
        corners = {box[:2] for box in boxes.values()}
        self.assertEqual(len(corners), 12)
        self.assertTrue(all(box[2] <= size[0] and box[3] <= size[1] for box in boxes.values()))

    def test_size_is_fixed_while_drawing(self):
        font = ImageFont.truetype(str(resource_path("Fonts/SpecialElite-Regular.ttf")), 16)
        for block in parse_composition(REPLY)[1:]:
            sizes = {render_block(block, 400, font, "#ffffff", "#000000", progress).size for progress in (0, .5, 1)}
            self.assertEqual(len(sizes), 1)


class DeskTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        for change in (patch.object(letters, "DIRECTORY", Path(self.directory.name)),
                       patch.object(theme, "motion_enabled", return_value=False)):
            change.start()
            self.addCleanup(change.stop)
        self.root = tk.Tk()
        self.root.withdraw()
        self.addCleanup(self.root.destroy)
        theme.apply(self.root)
        self.desk = TypewriterDesk(self.root, self.fail)
        self.desk.sound.set(False)
        self.desk.new()
        self.desk.insert_composition(parse_composition(REPLY), "1.0", "1.0")
        self.desk.finish_feed()
        self.desk.flush()

    def kinds(self):
        self.root.update()
        self.desk.flush()
        return [block["kind"] for block in self.desk.current.blocks]

    def test_dictated_blocks_are_drawn_saved_and_reopened(self):
        self.assertEqual(self.kinds(), ["table", "diagram"])
        self.assertEqual(len(self.desk.pictures()), 2)
        self.assertIn("Start → Ready?", self.desk.current.text)
        self.assertIn("Day | Task", self.desk.written("1.0", "end-1c"))
        self.desk.open(self.desk.current)
        self.assertEqual(self.kinds(), ["table", "diagram"])

    def test_delete_and_undo_keep_picture_and_marker_together(self):
        editor = self.desk.editor
        marker = list(self.desk.drawings)[1]
        editor.edit_separator()
        editor.delete(editor.search(marker, "1.0", elide=True))
        self.assertEqual((self.kinds(), len(self.desk.pictures())), (["table"], 1))
        editor.edit_undo()
        self.assertEqual((self.kinds(), len(self.desk.pictures())), (["table", "diagram"], 2))
        editor.delete(self.desk.shown_as(marker))  # The Delete key removes the picture first.
        self.assertEqual((self.kinds(), len(self.desk.pictures())), (["table"], 1))


if __name__ == "__main__":
    unittest.main()
