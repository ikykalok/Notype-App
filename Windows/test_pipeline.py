from concurrent.futures import Future
import unittest
from unittest.mock import patch

from context import Snapshot
from pipeline import COOLDOWNS, process_text
from provider import ProviderError
from routing import RunningApp, macro_text, route_transcript, split_submit
from settings import Settings


class RoutingTests(unittest.TestCase):
    def test_route_to_running_application_and_preserve_terminal_words(self):
        terminal = RunningApp("WindowsTerminal", 12)
        result = route_transcript("Type in terminal, git status", [terminal])
        self.assertEqual((result.text, result.app), ("git status", terminal))
        self.assertTrue(result.terminal)
        self.assertIsNone(route_transcript("Let's discuss this in Terminal", [terminal]))

    def test_route_to_apps_whose_process_name_differs_from_the_spoken_name(self):
        apps = [RunningApp("ms-teams", 1), RunningApp("POWERPNT", 2), RunningApp("sublime_text", 3),
                RunningApp("pycharm64", 4), RunningApp("notepad", 5)]
        for spoken, app in (("Send this to Teams, synthetic update", apps[0]),
                            ("Paste it in PowerPoint: synthetic title", apps[1]),
                            ("Type it in Sublime, synthetic note", apps[2]),
                            ("Write it in PyCharm, synthetic comment", apps[3]),
                            ("Type it in Notepad, synthetic line", apps[4])):
            self.assertEqual(route_transcript(spoken, apps).app, app, spoken)
        self.assertIsNone(route_transcript("Send this to Te, synthetic update", apps))
        self.assertIsNone(route_transcript("Type it in Notes, synthetic line", apps))

    def test_trailing_command_needs_its_own_clause(self):
        slack, terminal = RunningApp("slack", 1), RunningApp("WindowsTerminal", 2)
        apps = [slack, terminal]
        for said, text, app in (("Running late, sorry! Send it to Slack.", "Running late, sorry!", slack),
                                ("git status, type it in the terminal.", "git status", terminal),
                                ("Standup moved to eleven; send it to Slack.", "Standup moved to eleven", slack),
                                ("npm run dev then type it in the terminal", "npm run dev", terminal)):
            result = route_transcript(said, apps)
            self.assertEqual((result.text, result.app), (text, app), said)
        for said in ("I'll send it to Slack.", "Please don't paste this in Slack.",
                     "Don't type it in the terminal.", "Let me know before you send this to Slack.",
                     "I need to send it to Slack.", "If you want, I can paste it in Slack."):
            self.assertIsNone(route_transcript(said, apps), said)

    def test_google_and_macros(self):
        self.assertTrue(route_transcript("Search green apples on Google", []).google)
        self.assertEqual(macro_text("My address!", "my address => Synthetic street"), "Synthetic street")
        self.assertEqual(split_submit("synthetic command, press enter", True), ("synthetic command", True))
        self.assertEqual(split_submit("press enter", False), ("press enter", False))


class PipelineTests(unittest.TestCase):
    @patch("pipeline.cleanup", side_effect=[ProviderError("failed"), "Clean text"])
    def test_fallback(self, cleanup):
        result = process_text("raw text", Settings(fallback_model="fallback"), "test", Snapshot(), "Global")
        self.assertEqual(result.text, "Clean text")
        self.assertEqual(cleanup.call_args.args[3], "fallback")

    @patch("pipeline.cleanup", side_effect=ProviderError("failed"))
    def test_edit_failure_does_not_return_instruction_as_replacement(self, _):
        with self.assertRaises(ProviderError):
            process_text("make shorter", Settings(edit_mode=True), "test", Snapshot(selected="Synthetic"), "Global")

    @patch("pipeline.cleanup", return_value="Clean")
    def test_smart_format_is_off_where_line_breaks_are_unsafe(self, cleanup):
        for settings, snapshot, expected in ((Settings(), Snapshot(), True), (Settings(), Snapshot(terminal=True), False),
                                             (Settings(insertion_method="Unicode typing"), Snapshot(), False)):
            process_text("raw text", settings, "test", snapshot, "Global")
            self.assertIs(cleanup.call_args.kwargs["smart_format"], expected)

    @patch("pipeline.CONTEXT_WAIT", 0)
    @patch("pipeline.cleanup", return_value="Clean")
    def test_unfinished_screenshot_summary_never_delays_text(self, cleanup):
        summary = Future()
        process_text("raw text", Settings(), "test", Snapshot(nearby="near", image="x", summary=summary), "Global")
        self.assertEqual(cleanup.call_args.kwargs["context"], "near")
        summary.set_result("summary")
        process_text("raw text", Settings(), "test", Snapshot(nearby="near", image="x", summary=summary), "Global")
        self.assertEqual(cleanup.call_args.kwargs["context"], "summary")

    @patch("pipeline.cleanup")
    def test_macro_does_not_call_cleanup(self, cleanup):
        result = process_text("my signature", Settings(macros="my signature => Synthetic"), "test", Snapshot(), "Global")
        self.assertEqual(result.text, "Synthetic")
        cleanup.assert_not_called()

    @patch("pipeline.cleanup", side_effect=[ProviderError("limited", 429, 60), "Fallback one", "Fallback two"])
    def test_rate_limit_cooldown_uses_fallback_for_next_run(self, cleanup):
        settings = Settings(cleanup_model="synthetic-primary", fallback_model="synthetic-backup")
        try:
            self.assertEqual(process_text("test", settings, "key", Snapshot(), "Global").text, "Fallback one")
            self.assertEqual(process_text("test again", settings, "key", Snapshot(), "Global").text, "Fallback two")
            self.assertEqual([call.args[3] for call in cleanup.call_args_list],
                             ["synthetic-primary", "synthetic-backup", "synthetic-backup"])
        finally:
            COOLDOWNS.clear()

    @patch("provider.request_json",
           side_effect=[
               {"choices": [{"message": {"content": "<think>only reasoning</think>"}}]},
               {"choices": [{"message": {"content": "Clean fallback."}}]},
           ])
    def test_think_only_primary_triggers_fallback(self, _request):
        settings = Settings(cleanup_model="qwen/qwen3.8-27b", fallback_model="synthetic-backup")
        result = process_text("short synthetic text", settings, "key", Snapshot(), "Global")
        self.assertEqual(result.text, "Clean fallback.")
        self.assertIn("fallback", result.warning.lower())


if __name__ == "__main__":
    unittest.main()
