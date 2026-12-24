import unittest
from unittest.mock import patch

import assistant
import context
from context import Snapshot
from pipeline import process_request, process_text
from prompts import SPEECH_PROMPT, TONES
from provider import ProviderError, cleanup
from routing import place
from settings import Settings
from transcript import distrust_empty, executed_instruction
from voice_profile import names
from windows_input import get_shortcuts


def reply(text):
    return {"choices": [{"message": {"content": text}}]}


class WrongWindowTests(unittest.TestCase):
    def strayed(self, original, target, title="Inbox", identity=(1,)):
        with patch.object(context, "focused_target", return_value=target), \
                patch.object(context, "window_metadata", return_value=("app", title)), \
                patch.object(context, "capture", return_value=Snapshot(target, identity)):
            return context.strayed(original)

    def test_another_window_is_never_typed_into(self):
        self.assertTrue(self.strayed(Snapshot((1, 2), (1,), title="Inbox"), (9, 2)))

    def test_same_window_is_accepted(self):
        self.assertFalse(self.strayed(Snapshot((1, 2), (1,), title="Inbox"), (1, 3)))

    def test_another_conversation_needs_a_new_title_and_a_new_field(self):
        original = Snapshot((1, 2), (1,), title="Inbox")
        self.assertTrue(self.strayed(original, (1, 2), "Other chat", (2,)))
        self.assertFalse(self.strayed(original, (1, 2), "(1) Inbox", (1,)))
        self.assertFalse(self.strayed(original, (1, 2), "Inbox", (2,)))

    def test_unknown_starting_window_keeps_the_old_behavior(self):
        self.assertFalse(self.strayed(Snapshot(), (9, 2)))


class SpeechAndToneTests(unittest.TestCase):
    def sent(self, **arguments):
        with patch("provider.completion_request", return_value=reply("Fine.")) as request:
            cleanup("fine", "key", **arguments)
        messages = request.call_args.args[0]["messages"]
        return messages[0]["content"], messages[1]["content"]

    def test_changes_of_mind_and_tone_reach_the_model(self):
        prompt, _ = self.sent(place="chat")
        self.assertIn(SPEECH_PROMPT.strip(), prompt)
        self.assertIn(TONES["chat"], prompt)

    def test_custom_prompts_are_not_extended_with_the_built_in_rules(self):
        self.assertNotIn(SPEECH_PROMPT.strip(), self.sent(custom_prompt="Only fix commas.")[0])

    def test_about_you_is_sent_only_when_filled_in(self):
        self.assertNotIn("ABOUT_SPEAKER", "".join(self.sent()))
        self.assertIn("Works on Zyntrix", self.sent(about="Works on Zyntrix")[1])

    def test_taking_everything_back_is_not_a_failure(self):
        spoken = "please tell the whole team that the meeting on friday has been moved to monday scratch that"
        self.assertFalse(distrust_empty(spoken))
        self.assertTrue(distrust_empty(spoken.removesuffix(" scratch that")))
        self.assertFalse(executed_instruction("write the long report about budgets and hiring scratch that lunch at noon",
                                              "Lunch at noon."))

    def test_places(self):
        self.assertEqual([place("Discord", ""), place("chrome", "Inbox - Gmail"), place("Code", "main.py"), place("notepad", "x")],
                         ["chat", "email", "code", ""])

    def test_tone_can_be_turned_off(self):
        for wanted, expected in ((True, "chat"), (False, "")):
            with patch("pipeline.cleanup", return_value="Hi") as clean:
                process_text("hi", Settings(match_tone=wanted), "key", Snapshot(place="chat"), "Global")
            self.assertEqual(clean.call_args.kwargs["place"], expected)

    def test_names_ignore_sentence_starts_and_days(self):
        self.assertEqual(dict(names("Dinner with Wrenlow on Friday. Wrenlow likes Zyntrix, Juniper and Marlow Street.")),
                         {"Wrenlow": 1, "Zyntrix": 1, "Juniper": 1, "Marlow Street": 1})


class AssistantTests(unittest.TestCase):
    def test_actions(self):
        self.assertEqual(assistant.parse('```{"action":"write","text":"On my way."}```'), assistant.Action("write", "On my way."))
        self.assertEqual(assistant.parse('{"action":"find","query":"budget"}').text, "budget")

    def test_anything_unexpected_is_refused(self):
        for bad in ("Sure!", '{"action":"send","text":"x"}', '{"action":"write","text":""}', '{"action":"write","text":5}', "[]"):
            with self.assertRaises(ProviderError):
                assistant.parse(bad)

    def test_selection_is_material_and_the_request_is_separate(self):
        with patch("assistant.completion_request", return_value=reply('{"action":"write","text":"Late."}')) as request, \
                patch("pipeline.speech_to_text", return_value="reply that I'll be late"):
            raw, action = process_request(b"", Settings(), "key", "key", Snapshot(selected="Where are you?"))
        self.assertEqual((raw, action.text), ("reply that I'll be late", "Late."))
        self.assertIn('"SELECTED_TEXT": "Where are you?"', request.call_args.args[0]["messages"][1]["content"])

    def test_ask_shortcut_must_be_distinct(self):
        self.assertIn("ask", get_shortcuts(Settings()))
        with self.assertRaises(ValueError):
            get_shortcuts(Settings(ask=Settings().hold))


if __name__ == "__main__":
    unittest.main()
