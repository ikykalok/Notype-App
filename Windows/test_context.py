import unittest
from unittest.mock import patch

from context import ContextTask, Snapshot, capture, insertion_target, reactivate_original
from windows_input import NativeField
from settings import Settings


class ContextTests(unittest.TestCase):
    @patch("context.summarize_context", return_value="Synthetic summary")
    @patch("context.capture_image", return_value="synthetic image")
    @patch("context.capture", return_value=Snapshot((1, 2), (1,)))
    def test_screenshot_is_summarized_while_recording(self, _capture, _image, summarize):
        task = ContextTask(Snapshot((1, 2), (1,)), Settings(vision_context=True, context_model="synthetic"), "test")
        self.assertEqual(task.resolve().summary.result(timeout=5), "Synthetic summary")
        self.assertEqual(summarize.call_args.args[2], "test")

    @patch("context.focused_target", return_value=(1, 2))
    @patch("context.capture", return_value=Snapshot((1, 2), (1,), "changed"))
    def test_selection_change_blocks_edit(self, _capture, _focus):
        self.assertIsNone(insertion_target(Snapshot((1, 2), (1,), "original"), True, False))

    @patch("context.focused_target", return_value=(3, 4))
    @patch("context.capture", return_value=Snapshot((3, 4), (3,)))
    def test_focused_and_original_field_modes(self, _capture, _focus):
        original = Snapshot((1, 2), (1,))
        self.assertEqual(insertion_target(original, False, False), (3, 4))
        self.assertIsNone(insertion_target(original, False, True))

    @patch("context.focused_target", return_value=(1, 2))
    @patch("context.capture", return_value=Snapshot((1, 2), (1,), password=True))
    def test_protected_field_blocks_paste(self, _capture, _focus):
        self.assertIsNone(insertion_target(Snapshot(), False, False))

    @patch("context.activate_window", return_value=True)
    @patch("context.insertion_target", return_value=(1, 2))
    @patch("context.native_field")
    @patch("context.user32.GetForegroundWindow", return_value=15)
    def test_original_reactivation_checks_native_state(self, _foreground, field, _target, activate):
        original = NativeField(2, 10, (0, 1), "synthetic")
        snapshot = Snapshot((1, 2), native=original)
        field.return_value = (original, "Synthetic")
        self.assertEqual(reactivate_original(snapshot, None), ((1, 2), 15))
        activate.assert_called_once_with(1)
        activate.reset_mock()
        field.return_value = (NativeField(2, 10, (1, 2), "changed"), "Changed")
        self.assertEqual(reactivate_original(snapshot, None), (None, None))
        activate.assert_not_called()

    @patch("context.window_metadata", return_value=("SyntheticApp", "Document"))
    @patch("context.native_password", return_value=False)
    @patch("context.focused_target", return_value=(1, 2))
    @patch("context.native_field")
    @patch("uiautomation.GetFocusedControl")
    @patch("uiautomation.UIAutomationInitializerInThread")
    def test_capture_richedit_selection_and_nearby_after_crlf_and_emoji(self, _init, get_control, field, _focus, _pw, _meta):
        class FakeControl:
            IsPassword = False
            Name = "Editor"

            def GetRuntimeId(self):
                return (1,)

            def GetPattern(self, _pattern_id):
                return None

        get_control.return_value = FakeControl()
        # With 900 CRLFs before "hello", raw RichEdit offset (1800) lags char index (2700) by 900,
        # pushing "hello" outside the +-800 nearby slice if unmapped.
        prefix = ("x\r\n" * 900) + "😀"
        text = prefix + "hello" + ("z" * 900)
        start = len(prefix.replace("\r\n", "\r").encode("utf-16-le")) // 2
        field.return_value = (NativeField(2, 10, (start, start + 5), "digest", True), text)
        snapshot = capture((1, 2), context=True, edit=True)
        self.assertEqual(snapshot.selected, "hello")
        self.assertIn("hello", snapshot.nearby)
