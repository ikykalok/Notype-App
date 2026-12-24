from dataclasses import replace
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from context import Snapshot
from history import Run, RunLog, protect
from settings import Settings


class HistoryTests(unittest.TestCase):
    def test_dpapi_round_trip(self):
        data = b"synthetic history fixture"
        encrypted = protect(data)
        self.assertNotIn(data, encrypted)
        self.assertEqual(protect(encrypted, decrypt=True), data)

    def test_retention_is_opt_in_and_encrypted(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "runs.sqlite3"
            store = RunLog(path)
            default = Settings()
            store.configure(default)
            session = Run.create(default, Snapshot(selected="synthetic selection"), "Global", raw="example", audio=b"test")
            store.put(session)
            self.assertFalse(path.exists())
            self.assertFalse(session.audio)
            self.assertFalse(session.selected)
            persisted = Settings(save_history=True, retain_audio=True, retain_context=True)
            store.configure(persisted)
            entry = Run.create(persisted, Snapshot(selected="mock selection"), "Global", raw="synthetic raw", audio=b"fixture")
            store.put(entry)
            self.assertNotIn(b"synthetic raw", path.read_bytes())
            second = RunLog(path)
            second.configure(persisted)
            self.assertEqual(second.items[0], entry)
            self.assertEqual(second.items[0].recording(), b"fixture")
            second.clear()
            self.assertEqual(second.items, [])

    def test_turning_retention_off_can_clean_stored_runs(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "runs.sqlite3"
            on = Settings(save_history=True, retain_audio=True, retain_context=True, vocabulary="Synthetic")
            store = RunLog(path)
            store.configure(on)
            for index in range(3):
                store.put(Run.create(on, Snapshot(selected="mock", nearby="near"), "Global", raw=f"run {index}", audio=b"fixture"))
            log = RunLog(path)
            log.configure(replace(on, history_limit=30, save_history=False))  # Saving is off; nothing is loaded.
            self.assertEqual((log.items, log.saved()), ([], 3))
            log.strip(audio=True)
            log.configure(on)
            self.assertEqual({(run.audio, run.selected) for run in log.items}, {("", "mock")})
            log.strip(context=True)
            again = RunLog(path)
            again.configure(on)
            self.assertEqual({(run.selected, run.nearby, run.vocabulary) for run in again.items}, {("", "", "")})
            self.assertEqual({run.raw for run in again.items}, {"run 0", "run 1", "run 2"})
            again.forget_saved()
            self.assertEqual((again.saved(), len(again.items)), (0, 3))

    def test_the_app_asks_and_respects_the_answer(self):
        import app
        on, off = Settings(save_history=True, retain_audio=True), Settings()
        for answer in (True, False):
            log = Mock(items=["run"], saved=Mock(return_value=2))
            window = SimpleNamespace(settings=off, runlog=log, stop_playback=Mock())
            with patch.object(app.messagebox, "askyesno", return_value=answer) as ask:
                app.Notype.offer_cleanup(window, on)
                app.Notype.offer_cleanup(window, off)  # Nothing was turned off, so nothing is asked.
            self.assertEqual(ask.call_count, 2)
            self.assertEqual((log.forget_saved.called, log.strip.called), (answer, answer))


if __name__ == "__main__":
    unittest.main()
