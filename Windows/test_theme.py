"""Motion, waveform, overlay and page navigation behavior with synthetic widgets."""

from types import SimpleNamespace
import time
import tkinter as tk
from tkinter import ttk
import unittest
from unittest.mock import patch

import overlay
import theme
from settings import Settings


class MotionTests(unittest.TestCase):
    def test_silence_is_flat_and_quiet_speech_moves(self):
        self.assertEqual([theme.bar_amplitude(0, 1, index, 3.0) for index in range(9)], [0] * 9)
        self.assertGreater(theme.bar_amplitude(.05, 1, 4, 3.0), .03)
        for level in (float("nan"), -1, 50):
            self.assertTrue(0 <= theme.bar_amplitude(level, 1, 4, 3.0) <= 1)

    def test_spring_settles_and_survives_a_stalled_frame(self):
        spring = overlay.Spring(0, .3, .72)
        for _ in range(120):
            spring.update(1, 1 / 60)
        self.assertAlmostEqual(spring.value, 1, places=2)
        spring.update(0, .5)
        self.assertTrue(-1 < spring.value < 2)


class OverlayTests(unittest.TestCase):
    def setUp(self):
        self.overlay = overlay.RecordingOverlay(None)
        self.addCleanup(self.overlay.close)
        if not self.overlay.handle:
            self.skipTest("No interactive window station")

    def test_every_style_records_processes_and_leaves_without_taking_focus(self):
        foreground = overlay.user32.GetForegroundWindow()
        capture = SimpleNamespace(level=.4, started=time.monotonic() - 65)
        for style in ("Notch", "Pill", "Compact"):
            with self.subTest(style=style), patch.object(theme, "motion_enabled", return_value=False):
                self.overlay.show(None, Settings(overlay_style=style))
                self.overlay.tick(capture)
                self.assertTrue(overlay.user32.IsWindowVisible(self.overlay.handle))
                self.assertEqual(self.overlay.elapsed, 65)
                self.overlay.process()
                self.overlay.tick()
                self.overlay.finish(False, "Not inserted")
                self.overlay.tick()
                self.assertTrue(self.overlay.visible)
                self.overlay.hide()
                self.overlay.tick()
                self.assertFalse(overlay.user32.IsWindowVisible(self.overlay.handle))
        self.assertNotEqual(self.overlay.handle, overlay.user32.GetForegroundWindow())
        self.assertIsNotNone(foreground)

    def test_new_recording_replaces_a_leaving_overlay(self):
        self.overlay.show(None, Settings())
        self.overlay.hide()
        self.overlay.show(None, Settings())
        self.assertEqual(self.overlay.phase, "recording")

    def test_hidden_overlay_ignores_outcomes(self):
        self.overlay.show(None, Settings(show_overlay=False))
        self.overlay.process()
        self.overlay.finish()
        self.overlay.tick()
        self.assertFalse(self.overlay.visible)


class WidgetTests(unittest.TestCase):
    def setUp(self):
        self.root = tk.Tk()
        self.addCleanup(self.root.destroy)
        self.root.withdraw()
        theme.apply(self.root)
        patcher = patch.object(theme, "motion_enabled", return_value=False)
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_window_fits_the_screen_at_high_scaling(self):
        with patch.object(theme, "scale", 4.0):
            theme.size_window(self.root, (1040, 740), (900, 620))
        self.root.update_idletasks()
        self.assertLessEqual(self.root.minsize()[0], self.root.winfo_screenwidth())
        self.assertLessEqual(self.root.minsize()[1], self.root.winfo_screenheight())

    def test_hidden_page_gives_up_focus(self):
        pages = theme.Pages(self.root)
        first, second = ttk.Frame(pages), ttk.Frame(pages)
        editor = tk.Text(first)
        pages.add(first, "First", "")
        pages.add(second, "Second", "")
        theme.Navigation(self.root, pages)
        pages.select(first)
        with patch.object(pages, "focus_get", return_value=editor), patch.object(pages.navigation, "take_focus") as focus:
            pages.select(second)
        focus.assert_called_once()
        self.assertEqual((first.winfo_manager(), second.winfo_manager()), ("", "place"))

    def test_switch_and_row_click_change_the_setting(self):
        card, variable = theme.Card(self.root), tk.BooleanVar(value=False)
        card.switch("Synthetic setting", variable, "Synthetic hint")
        row = card.rows[0]
        row.top, row.bottom = 0, 40
        card.click(SimpleNamespace(y=10))
        self.assertTrue(variable.get())
        self.assertEqual(row.control.position, 8)
        card.destroy()
        variable.set(False)


if __name__ == "__main__":
    unittest.main()
