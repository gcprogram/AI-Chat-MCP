"""Nachrichten, die der Companion am Handy von selbst geschickt hat („Nudge me“), in Chat-Dateien und im Verlauf für das Modell."""
import tempfile
import unittest
from pathlib import Path

from chat_app.chatlog import load_chat, save_json
from chat_app.config import Config
from chat_app.context import NUDGE, Message
from chat_app.persona import Persona, load_persona, save_persona
from chat_app.session import ChatSession, return_note


class NudgeTest(unittest.TestCase):
    def test_chat_file_keeps_nudges_apart(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "a.aichat"
            messages = [Message("user", "Hi"), Message("assistant", "Hallo"), Message("assistant", "Noch da?", NUDGE),
                        Message("assistant", "Na dann.", NUDGE)]
            save_json(path, messages, "mia", "du")
            self.assertEqual(messages, load_chat(path, set(), set()).messages)

    def test_model_sees_one_assistant_message(self):
        wire = [{"role": "user", "content": "a"}, {"role": "assistant", "content": "b"}, {"role": "assistant", "content": "c"},
                {"role": "assistant", "content": "", "tool_calls": [1]}, {"role": "user", "content": "d"}]
        merged = ChatSession._merge_assistant(wire)
        self.assertEqual(["a", "b\n\nc", "", "d"], [m["content"] for m in merged])

    def test_model_learns_that_it_wrote_in_vain(self):
        session = ChatSession(Config(user_name="Tom"), Persona(name="Mia"))
        session.history = [Message("user", "Hi"), Message("assistant", "Hallo"), Message("assistant", "Noch da?", NUDGE),
                           Message("assistant", "Leb wohl.", NUDGE), Message("user", "Ja!")]
        last = session.request_messages()[-1]["content"]
        self.assertIn("2-mal vergeblich", last)
        self.assertTrue(last.endswith("\n\nJa!"))
        session.history += [Message("assistant", "Endlich."), Message("user", "Tut mir leid.")]
        self.assertEqual("Tut mir leid.", session.request_messages()[-1]["content"])
        self.assertIn("zurückgewinnen", return_note(3, "Tom", True))
        self.assertIn("win you back", return_note(3, "Tom", False))

    def test_persona_file_only_mentions_it_when_used(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            for hours in (0, 24):
                save_persona(Persona(id="mia", name="Mia", nudge_hours=hours), folder)
                self.assertEqual(hours, load_persona("mia", folder).nudge_hours)
                self.assertEqual(hours > 0, "nudge_hours" in next(folder.glob("mia.*")).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
