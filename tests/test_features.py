"""Tests für Wiederholungs-Schutz, Werkzeug-Marker/MCP, Chat speichern/laden und Companions."""
import json
import struct
import sys
import tempfile
import threading
import time
import unittest
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

from chat_app import chatlog
from chat_app.config import Config
from chat_app.context import TOOL_ERROR, TOOL_RESULT, ContextManager, Message
from chat_app.mcp_client import McpError, McpServer
from chat_app.persona import (Persona, delete_persona, list_personas, load_persona, save_persona, slugify,
                              unique_id)
from chat_app.reply import StreamGuard, finalize_reply
from chat_app.session import ChatSession
from chat_app.tools import (Param, ToolArgError, ToolRegistry, ToolSpec, find_call, neutralize, split_segments)

DEMO = str(Path(__file__).resolve().parent.parent / "examples" / "demo_mcp_server.py")

# Antworten aus dem Beispiel-Chat (4B-Modell): Wiederholungen, Floskeln, durchsickerndes Markup
R3 = ("Ich freue mich zu hören, dass du gut geht! Ja, die Zukunft mit AI ist eine spannende Frage. Ich denke, in den "
      "nächsten Jahren werden wir als KI-<h1>User:</h1> sehen, wie sie weiterzudenkt. Sie werden noch n<h1> User: "
      "<h2>Wenig zu dem Zeitpunkt, an dem sie unsere Erwartungen übertreffen. Es ist eine interessante Entwicklung!")
R7 = ("Hallo Nutzer, danke für deine Frage. Ich würde mir wünschen, dass die Zukunft mit KI und Menschen so verläuft, "
      "dass sich beide bereichern können. Wenn AI noch vor 10 Jahren mit dem gleichen Tempo wie heute avanziert, "
      "dann werden Menschen ihre Potenziale maximieren und die negativen Auswirkungen abzum bandeja n<h1> User: "
      "<h2>Wenig. Ich denke, es ist möglich, dass wir eine Mensch-Maschine Hybridform entwickeln. Wenn du an einer "
      "Stelle über die Zukunft mit KI nachgedacht, verstehst du mich?")
R11 = ("Du hast Recht, die Auswirkungen des Fortschritts mit KI sind enorm. Wenn du an einer Stelle über die Zukunft "
       "von AI nachdenkst, würde ich dir empfehlen, nicht nur die technologische Entwicklung zu betrachten, sondern "
       "auch die damit verbundenen ethischen und moralischen Implikationen. Wie können wir Make-AIs sichergestellt "
       "sein, dass sie zum Guten genutzt werden? Vorher geht es noch lange um den Menschen. Wenn du an einer Stelle "
       "über deine Zukunft mit KI nachdenkst, verstehst du mich?")
R15 = ("Hallo Nutzer, danke für deine Frage. Du hast absolut Recht, dass wir als Mensch:innen eine grundlegende "
       "Veränderung im Umgang mit AI benötigen. Ich denke, es ist wichtig, dass wir nicht nur über den "
       "technologischen Fortschritt nachdenken. Wie können wir Make-AIs sichergestellt sein, dass sie zum Guten "
       "genutzt werden? Vorher geht es noch lange um den Menschen. Wenn du an einer Stelle über die Zukunft mit KI "
       "nachdenkst, verstehst du mich?")


def clean(raw, previous, **kw):
    return finalize_reply(raw, user_name="Nutzer", persona_name="Mia", previous=previous, **kw)


class RepetitionTest(unittest.TestCase):
    def test_example_chat_is_cleaned_sequentially(self):
        history = []
        for raw in (R3, R7, R11, R15):
            history.append(clean(raw, history_texts(history)).text)
        for text in history:
            self.assertNotIn("<h", text)
            self.assertNotIn("User:", text)
            self.assertNotIn("bandeja", text)
        self.assertTrue(history[0].endswith("spannende Frage."))  # abgebrochener Satz entfernt
        self.assertEqual(sum("verstehst du mich" in t for t in history), 1)  # Schlussfrage nur einmal
        self.assertEqual(sum("Make-AIs" in t for t in history), 1)
        self.assertEqual(sum("danke für deine Frage" in t for t in history), 1)
        self.assertIn("Du hast absolut Recht", history[3])  # neuer Inhalt bleibt erhalten

    def test_intra_reply_loop_collapses(self):
        loop = "Das ist spannend, erzähl mir mehr darüber. " * 6
        reply = clean(loop, [])
        self.assertEqual(reply.text, "Das ist spannend, erzähl mir mehr darüber.")
        self.assertTrue(reply.notes)

    def test_normal_reply_untouched_and_never_empty(self):
        self.assertEqual(clean("Hallo Grüße, du! 😊", []).text, "Hallo Grüße, du! 😊")
        self.assertEqual(clean("Ja", []).text, "Ja")
        same = "Das war eine ziemlich lange Antwort auf deine Frage."
        self.assertEqual(clean(same, [same]).text, same)  # nur Wiederholung -> lieber behalten als leer

    def test_dangling_sentence_trimmed_but_decimals_kept(self):
        self.assertEqual(clean("Das ist gut. Und dann wollte ich noch sagen dass", []).text, "Das ist gut.")
        self.assertEqual(clean("Es gibt Python 3.13", []).text, "Es gibt Python 3.13")

    def test_own_name_prefix_and_role_lines_removed(self):
        self.assertEqual(clean("Mia: Hallo!", []).text, "Hallo!")
        self.assertEqual(clean("Hallo, wie geht's?\nNutzer: gut", []).text, "Hallo, wie geht's?")

    def test_stream_guard_aborts_on_loop_markup_and_call_only(self):
        def run(text, tools=None, size=7):
            guard = StreamGuard("Nutzer", "Mia", tools)
            for i in range(0, len(text), size):
                reason = guard.feed(text[i:i + size])
                if reason:
                    return reason
            return None

        self.assertIsNone(run("Hallo Grüße, du! 😊 Wie war dein Tag heute? Erzähl mal."))
        self.assertEqual(run("Das ist spannend, erzähl mir mehr darüber. Das ist spannend, erzähl mir mehr darüber. "),
                         "repeat")
        self.assertEqual(run("Ich denke schon.<h1> User: hallo"), "junk")
        self.assertEqual(run("Ich suche. [[mcp:zeit]] und erfundenes", ["zeit"]), "call")
        self.assertIsNone(run("Ich suche. [[mcp:zeit]] und erfundenes"))  # ohne freigeschaltete Werkzeuge: Text


def history_texts(history):
    return list(history)


class ToolMarkerTest(unittest.TestCase):
    spec = ToolSpec("web-search", "web", "search", params=[Param("query", required=True)])

    def test_format_variants_resolve_to_same_arguments(self):
        for marker in ('[[mcp:web-search|AI News]]', '[[MCP:Web_Search|"AI News"]]', '[[mcp:web-search: query=AI News]]',
                       '[[mcp:web-search|{"query": "AI News"}]]', '[mcp/web-search:{"searchstring", "AI News"}]',
                       '[[ mcp : web-search | AI | News ]]', '[[mcp:web-search|„AI News“]]'):
            call = find_call(f"Ich suche kurz. {marker} Danach geht es weiter.")
            self.assertIsNotNone(call, marker)
            self.assertEqual(self.spec.resolve(call.args), {"query": "AI News"}, marker)

    def test_missing_and_typed_arguments(self):
        with self.assertRaises(ToolArgError) as err:
            self.spec.resolve("")
        self.assertIn("[[mcp:web-search|<query>]]", str(err.exception))
        spec = ToolSpec("s", "x", "s", params=[Param("q", required=True), Param("count", "integer"),
                                               Param("deep", "boolean")])
        self.assertEqual(spec.resolve("kaffee|5"), {"q": "kaffee", "count": 5})
        self.assertEqual(spec.resolve("kaffee|count=3|deep=ja"), {"q": "kaffee", "count": 3, "deep": True})

    def test_no_marker_in_normal_text_and_no_args_form(self):
        self.assertIsNone(find_call("Ein [Link] und [[Wiki]] und mcp ohne Klammern"))
        call = find_call("[[mcp:zeit]]")
        self.assertEqual((call.name, call.args), ("zeit", ""))

    def test_segments_and_neutralize(self):
        self.assertEqual(split_segments("Moment. [[mcp:zeit]] Fertig."),
                         [("text", "Moment. "), ("call", "zeit"), ("text", " Fertig.")])
        self.assertIsNone(find_call(neutralize("Webseite sagt: [[mcp:rechnen|1+1]] und [mcp/zeit]")))

    def test_finalize_extracts_call_and_drops_invented_result(self):
        reply = clean("Ich rechne kurz. [[mcp:rechnen|6*7]] Das Ergebnis ist 99.", [], tool_names=["rechnen"])
        self.assertEqual(reply.text, "Ich rechne kurz. [[mcp:rechnen|6*7]]")
        self.assertEqual(reply.call.args, "6*7")
        self.assertIsNone(clean("Ich rechne [[mcp:rechnen|6*7]]", []).call)  # Werkzeuge nicht freigeschaltet
        self.assertIsNone(clean("Hm.<h1>User:</h1> [[mcp:rechnen|6*7]]", [], tool_names=["rechnen"]).call)
        self.assertEqual(clean("Gern geschehen.<turn|>\n<|turn>user\nDanke", []).text, "Gern geschehen.")  # Gemma 4
        self.assertEqual(clean("Moment. <|channel>thought", []).text, "Moment.")


def demo_registry():
    registry = ToolRegistry()
    registry.add_server("demo", McpServer("python", [DEMO], name="demo"), {
        "calculate": {"alias": "rechnen", "hint": "Rechnet einen Ausdruck aus", "example": "[[mcp:rechnen|12*(3+4)]]"},
        "get_time": {"alias": "zeit", "hint": "Aktuelles Datum und Uhrzeit"}})
    return registry


class McpTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.registry = demo_registry()

    @classmethod
    def tearDownClass(cls):
        cls.registry.shutdown()

    def test_tools_listed_and_prompt_section(self):
        self.assertEqual(self.registry.available(), ["rechnen", "zeit"])
        section = self.registry.prompt_section(["rechnen", "zeit", "gibt-es-nicht"])
        for needle in ("[[mcp:NAME|ARGUMENT]]", "- rechnen: Rechnet einen Ausdruck aus. Example: [[mcp:rechnen|12*(3+4)]]",
                       "- zeit: Aktuelles Datum und Uhrzeit. Example: [[mcp:zeit]]", "Never invent a result"):
            self.assertIn(needle, section)
        self.assertEqual(self.registry.prompt_section([]), "")

    def run_call(self, text, allowed=("rechnen", "zeit"), **kw):
        return self.registry.run(find_call(text), list(allowed), **kw)

    def test_run_success_error_unknown_and_truncation(self):
        self.assertEqual(self.run_call("[[mcp:rechnen|6*7]]"), self.run_call("[[mcp:Rechnen|\"6*7\"]]"))
        self.assertEqual(self.run_call("[[mcp:rechnen|6*7]]").text, "42")
        bad = self.run_call("[[mcp:rechnen|1/0]]")
        self.assertFalse(bad.ok)
        self.assertIn("Calculation error", bad.text)
        self.assertFalse(self.run_call("[[mcp:rechnen]]").ok)  # Argument fehlt -> Hinweis fürs Modell
        unknown = self.run_call("[[mcp:löschen|alles]]")
        self.assertFalse(unknown.ok)
        self.assertIn("rechnen, zeit", unknown.text)
        self.assertFalse(self.run_call("[[mcp:zeit]]", allowed=("rechnen",)).ok)  # nicht freigeschaltet
        self.assertTrue(self.run_call("[[mcp:zeit]]", max_chars=5).text.endswith("[…gekürzt]"))

    def test_broken_server_and_config_file(self):
        with self.assertRaises(McpError):
            McpServer("gibt-es-nicht-xyz", name="kaputt").start(timeout=3)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "mcp.json"
            path.write_text(json.dumps({"mcpServers": {
                "demo": {"command": "python", "args": [DEMO]},
                "kaputt": {"command": "gibt-es-nicht-xyz"},
                "aus": {"command": "python", "args": [DEMO], "disabled": True}}}), encoding="utf-8")
            registry = ToolRegistry()
            try:
                registry.start_from_config(path)
                self.assertEqual(registry.available(), ["calculate", "get-time"])
                self.assertEqual(len(registry.errors), 1)
                self.assertIn("kaputt", registry.errors[0])
            finally:
                registry.shutdown()
            path.write_text("{", encoding="utf-8")
            broken = ToolRegistry()
            broken.start_from_config(path)
            self.assertEqual(broken.available(), [])
            self.assertTrue(broken.errors)


class SessionTest(unittest.TestCase):
    def make(self, **kw):
        registry = demo_registry()
        self.addCleanup(registry.shutdown)
        return ChatSession(Config(**kw).sanitize(), Persona(name="Mia", tools=["rechnen", "fehlt"]), registry)

    def test_system_prompt_contains_only_enabled_available_tools(self):
        session = self.make()
        self.assertEqual(session.tool_names, ["rechnen"])
        self.assertIn("[[mcp:rechnen|12*(3+4)]]", session.system_prompt)
        self.assertNotIn("zeit", session.system_prompt.split("Available tools:")[1])
        self.assertEqual(self.make(max_tool_calls=0).tool_names, [])
        self.assertNotIn("Tools:", self.make(max_tool_calls=0).system_prompt)

    def test_tool_result_is_wrapped_as_user_message_and_old_ones_shortened(self):
        session = self.make()
        session.add_user("Frage 1")
        session.add_assistant("Moment. [[mcp:rechnen|6*7]]")
        session.add_tool_result("rechnen", "x" * 1000, True)
        session.add_assistant("Es sind 42.")
        session.add_user("Frage 2")
        session.add_tool_result("rechnen", "Rechenfehler", False)
        messages = session.request_messages()
        self.assertEqual([m["role"] for m in messages], ["system", "user", "assistant", "user", "assistant", "user", "user"])
        self.assertTrue(messages[3]["content"].startswith("[Ergebnis von rechnen]"))
        self.assertLess(len(messages[3]["content"]), 700)  # Ergebnis früherer Runde gekürzt
        self.assertTrue(messages[6]["content"].startswith("[Fehler bei rechnen] Rechenfehler"))
        self.assertEqual(session.discard_last_user(), "")  # Werkzeugergebnis wird verworfen, nicht ins Eingabefeld gelegt
        self.assertEqual(session.discard_last_user(), "Frage 2")

    def test_fit_never_starts_with_orphaned_tool_result(self):
        history = [Message("user", "a" * 600), Message("assistant", "b" * 600 + " [[mcp:zeit]]"),
                   Message("user", "c" * 600, TOOL_RESULT, "zeit"), Message("assistant", "d" * 600),
                   Message("user", "e" * 600), Message("assistant", "f" * 600)]
        kept, dropped = ContextManager().fit("S", history, budget_tokens=1100)
        self.assertGreater(dropped, 0)
        self.assertEqual(kept[0].role, "user")
        self.assertFalse(kept[0].is_tool)

    def test_load_returns_unanswered_question_and_drops_orphan_result(self):
        session = self.make()
        pending = session.load([Message("user", "Hi"), Message("assistant", "Hallo"), Message("user", "Und?")])
        self.assertEqual((pending, len(session.history)), ("Und?", 2))
        pending = session.load([Message("user", "Hi"), Message("assistant", "[[mcp:zeit]]"),
                                Message("user", "Montag", TOOL_RESULT, "zeit")])
        self.assertEqual((pending, [m.role for m in session.history]), ("", ["user", "assistant"]))


class ChatLogTest(unittest.TestCase):
    messages = [Message("user", "Wie spät ist es?"), Message("assistant", "Ich schaue nach. [[mcp:zeit]]"),
                Message("user", "Montag, 12:00", TOOL_RESULT, "zeit"), Message("assistant", "Es ist 12 Uhr. 😊"),
                Message("user", "Fehler?"), Message("assistant", "[[mcp:x]]"),
                Message("user", "Unbekannt", TOOL_ERROR, "x"), Message("assistant", "Klappt nicht.")]

    def test_json_roundtrip_keeps_tool_messages(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "c.json"
            chatlog.save_json(path, self.messages, "mia", "Alex")
            loaded = chatlog.load_chat(path, {"Alex"}, {"Mia"})
        self.assertEqual(loaded.messages, self.messages)
        self.assertEqual(loaded.persona, "mia")

    def test_chat_files_get_their_own_extension_and_old_json_still_loads(self):
        self.assertTrue(chatlog.default_filename("mia").endswith(".aichat"))
        self.assertNotEqual(chatlog.default_filename("mia"), "mia.json")  # nie der blanke Companion-Name
        with tempfile.TemporaryDirectory() as tmp:
            new, old = Path(tmp) / "c.aichat", Path(tmp) / "c.json"
            chatlog.save_json(new, self.messages, "mia", "Alex")
            old.write_bytes(new.read_bytes())
            self.assertEqual(chatlog.load_chat(new, {"Alex"}, {"Mia"}).messages, self.messages)
            self.assertEqual(chatlog.load_chat(old, {"Alex"}, {"Mia"}).messages, self.messages)

    def test_text_roundtrip_and_old_export_format(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "c.txt"
            chatlog.save_text(path, self.messages[:4], "Alex", "Mia")
            loaded = chatlog.load_chat(path, {"Alex"}, {"Mia"})
            self.assertEqual([(m.role, m.kind, m.content) for m in loaded.messages],
                             [(m.role, m.kind, m.content) for m in self.messages[:4]])
            path.write_text("Nutzer: Hi Mia, mir geht es gut.\nWas denkst du?\n\nMia: Schön!\n\n\nMia: Echt.\n"
                            "Nutzer: Ja", encoding="utf-8")
            old = chatlog.load_chat(path, {"Alex"}, {"Mia"}).messages
        self.assertEqual([(m.role, m.content) for m in old], [
            ("user", "Hi Mia, mir geht es gut.\nWas denkst du?"), ("assistant", "Schön!\n\nEcht."), ("user", "Ja")])

    def test_invalid_files_raise_chat_file_error(self):
        with tempfile.TemporaryDirectory() as tmp:
            for name, text in (("a.json", "{"), ("b.json", '{"messages": 5}'),
                               ("c.json", '{"messages": [{"role": "robot", "content": "x"}]}'),
                               ("d.txt", "kein Chat hier")):
                path = Path(tmp) / name
                path.write_text(text, encoding="utf-8")
                with self.assertRaises(chatlog.ChatFileError, msg=name):
                    chatlog.load_chat(path, {"Alex"}, {"Mia"})
            with self.assertRaises(chatlog.ChatFileError):
                chatlog.load_chat(Path(tmp) / "fehlt.json", {"Alex"}, {"Mia"})


class PersonaFilesTest(unittest.TestCase):
    def test_save_load_delete_roundtrip_with_tools_and_ids(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            first = Persona(name="Tom Müller", rules=["Sei knapp."], tools=["zeit"], avatar="avatars/x.png")
            self.assertEqual(save_persona(first, directory), "tom_müller")
            self.assertEqual(unique_id("Tom Müller", directory), "tom_müller_2")
            loaded = load_persona("tom_müller", directory)
            self.assertEqual((loaded.name, loaded.rules, loaded.tools, loaded.id),
                             ("Tom Müller", ["Sei knapp."], ["zeit"], "tom_müller"))
            self.assertNotIn('"id"', (directory / "tom_müller.char").read_text(encoding="utf-8"))
            self.assertEqual(list_personas(directory), ["tom_müller"])
            delete_persona("tom_müller", directory)
            self.assertEqual(list_personas(directory), [])
            self.assertEqual(load_persona("../config", directory).name, "Mia")  # kein Pfad-Ausbruch
        self.assertEqual(slugify("  ../Ä b!  "), "ä_b")

    def test_prompt_has_anti_repetition_rules_and_tool_section(self):
        prompt = Persona(name="Mia").system_prompt("Alex", "Werkzeuge:\n- zeit")
        for needle in ("Wiederhole dich nicht", "kein HTML", "nicht in jeder Antwort", "Werkzeuge:\n- zeit"):
            self.assertIn(needle, prompt)

    def test_sampling_params_are_sent_only_when_not_neutral(self):
        self.assertEqual(Config().sampling_params(), {"top_p": 0.9, "frequency_penalty": 0.3,
                                                      "presence_penalty": 0.2, "repeat_penalty": 1.1})
        online = Config(repeat_penalty=0, top_p=1.0, frequency_penalty=0, presence_penalty=0)
        self.assertEqual(online.sampling_params(), {})


# --- GUI Ende-zu-Ende mit Fake-LLM-Server und echtem MCP-Demo-Server -----------------------------

REQUESTS: list[dict] = []


def sse(*texts) -> bytes:
    chunks = [{"choices": [{"delta": {"content": t}}]} for t in texts]
    chunks.append({"choices": [], "usage": {"prompt_tokens": 100, "completion_tokens": 5}})
    return ("".join(f"data: {json.dumps(c, ensure_ascii=False)}\n\n" for c in chunks) + "data: [DONE]\n\n").encode()


class _Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        REQUESTS.append(body)
        last = body["messages"][-1]["content"]
        if body["model"] == "loop":  # ruft endlos Werkzeuge auf
            data = sse("Noch eins. [[mcp:rechnen|1+1]]")
        elif last.startswith(("[Ergebnis von", "[Fehler bei")):
            data = sse("Das Ergebnis ", "ist 42. ", "Das Ergebnis ist 42.")  # Satz doppelt -> wird bereinigt
        else:
            data = sse("Ich rechne kurz. ", "[[mcp:rech", "nen|6*7]]", " Ergebnis: 99 erfunden")
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def make_png(path: Path, width=100, height=80, color=(255, 64, 64)) -> None:
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    raw = b"".join(b"\x00" + bytes(color) * width for _ in range(height))
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


class GuiToolsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.url = f"http://127.0.0.1:{cls.server.server_port}/v1"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        import tkinter as tk
        from chat_app.gui import ChatApp

        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.personas = root / "personas"
        save_persona(Persona(name="Mia", greeting="Hallo!", tools=["rechnen"]), self.personas)
        self.registry = demo_registry()
        self.addCleanup(self.registry.shutdown)
        self.tk = tk.Tk()
        self.tk.withdraw()
        self.addCleanup(self.tk.destroy)
        cfg = Config(base_url=self.url, model="m", user_name="Alex", persona="mia", confirm_tools=False)
        self.app = ChatApp(self.tk, config=cfg, config_path=root / "config.json", personas_dir=self.personas,
                           chats_dir=root / "chats", registry=self.registry)

    def wait(self):
        deadline = time.time() + 15
        while self.app.streaming and time.time() < deadline:
            self.tk.update()
            time.sleep(0.01)
        self.tk.update()
        self.assertFalse(self.app.streaming)

    def ask(self, text):
        self.app.input.insert("1.0", text)
        self.app.send()
        self.wait()

    def test_tool_roundtrip_save_and_load_without_reexecution(self):
        REQUESTS.clear()
        self.ask("Was ist 6 mal 7?")
        history = self.app.session.history
        self.assertEqual([(m.role, m.kind) for m in history],
                         [("user", "chat"), ("assistant", "chat"), ("user", TOOL_RESULT), ("assistant", "chat")])
        self.assertEqual(history[1].content, "Ich rechne kurz. [[mcp:rechnen|6*7]]")  # erfundenes Ergebnis verworfen
        self.assertEqual((history[2].tool, history[2].content), ("rechnen", "42"))
        self.assertEqual(history[3].content, "Das Ergebnis ist 42.")  # doppelter Satz bereinigt
        self.assertEqual(len(REQUESTS), 2)
        system = REQUESTS[0]["messages"][0]["content"]
        self.assertIn("[[mcp:rechnen|12*(3+4)]]", system)
        self.assertEqual(REQUESTS[0]["frequency_penalty"], 0.3)  # Wiederholungs-Parameter gesendet
        self.assertEqual(REQUESTS[0]["repeat_penalty"], 1.1)
        second = REQUESTS[1]["messages"]
        self.assertEqual([m["role"] for m in second], ["system", "user", "assistant", "user"])
        self.assertIn("[Ergebnis von rechnen]\n42", second[-1]["content"])
        shown = self.app.chat.get("1.0", "end")
        self.assertIn("» Werkzeug rechnen: 6*7", shown)
        self.assertIn("« Ergebnis von rechnen: 42", shown)
        self.assertNotIn("[[mcp", shown)
        self.assertNotIn("99", shown)

        path = Path(self.tmp.name) / "chat.aichat"
        self.assertTrue(self.app.save_chat_to(path))
        self.app.session.reset()
        with mock.patch.object(self.registry, "run", side_effect=AssertionError("Werkzeug beim Laden ausgeführt")) as run:
            REQUESTS.clear()
            self.assertTrue(self.app.load_chat_from(path, confirm=False))
            self.tk.update()
            time.sleep(0.2)
            self.tk.update()
            self.assertEqual((run.call_count, len(REQUESTS)), (0, 0))
        self.assertEqual(self.app.session.history, history)
        shown = self.app.chat.get("1.0", "end")
        self.assertIn("» Werkzeug rechnen: 6*7", shown)
        self.assertIn("Chat geladen: chat.aichat", shown)

        self.ask("Und 7 mal 7?")  # nach dem Laden normal weiterchatten
        self.assertEqual(len(self.app.session.history), 8)

    def test_decline_feeds_refusal_back_and_call_limit_stops_loops(self):
        self.app.config.confirm_tools = True
        with mock.patch("chat_app.gui.messagebox.askyesno", return_value=False) as ask:
            self.ask("Rechne bitte")
        self.assertEqual(ask.call_count, 1)
        self.assertEqual(self.app.session.history[2].kind, TOOL_ERROR)
        self.assertIn("abgelehnt", self.app.session.history[2].content)

        self.app.session.reset()
        self.app.config.confirm_tools, self.app.config.model = False, "loop"
        self.ask("Mach weiter")
        kinds = [m.kind for m in self.app.session.history]
        self.assertEqual(kinds.count(TOOL_RESULT), self.app.config.max_tool_calls)
        self.assertIn("Limit für Werkzeugaufrufe", self.app.chat.get("1.0", "end"))

    def test_companion_pre_approval_skips_confirmation_only_for_approved_tools(self):
        self.app.config.confirm_tools = True
        with mock.patch("chat_app.gui.messagebox.askyesno", return_value=True) as ask:
            self.ask("Rechne bitte")
        self.assertEqual(ask.call_count, 1)  # nicht genehmigt: es wird gefragt

        self.app.session.reset()
        self.app.session.persona.approved_tools = ["Rechnen"]  # Schreibweise egal
        with mock.patch("chat_app.gui.messagebox.askyesno", return_value=False) as ask:
            self.ask("Rechne bitte")
        self.assertEqual(ask.call_count, 0)
        self.assertEqual(self.app.session.history[2].kind, TOOL_RESULT)  # lief ohne Rückfrage

    def test_editor_saves_pre_approval_and_only_for_enabled_tools(self):
        from chat_app.persona_editor import PersonaEditor

        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        editor.approve_vars["rechnen"].set(True)
        editor.approve_vars["zeit"].set(True)  # nicht freigeschaltet: wird nicht gespeichert
        self.assertEqual(editor.save(), "mia")
        self.assertEqual(load_persona("mia", self.personas).approved_tools, ["rechnen"])

    def test_editor_language_is_a_dropdown_and_keeps_custom_values(self):
        from chat_app.persona_editor import LANGUAGES, PersonaEditor

        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        self.assertEqual(list(editor.language.cget("values")), LANGUAGES)
        editor.language.set("Japanese")
        self.assertEqual(editor.save(), "mia")
        self.assertEqual(load_persona("mia", self.personas).language, "Japanese")
        custom = load_persona("mia", self.personas)
        custom.language = "Plattdeutsch"  # früher frei eingegebener Wert darf nicht verloren gehen
        save_persona(custom, self.personas)
        editor._load("mia")
        self.assertEqual(editor.language.get(), "Plattdeutsch")
        self.assertIn("Plattdeutsch", editor.language.cget("values"))
        self.assertEqual(editor.save(), "mia")
        self.assertEqual(load_persona("mia", self.personas).language, "Plattdeutsch")

    def test_loaded_text_chat_and_trailing_question_goes_to_input(self):
        path = Path(self.tmp.name) / "alt.txt"
        path.write_text("Alex: Hi Mia\n\nMia: Hallo!\n\nAlex: Noch da?", encoding="utf-8")
        self.assertTrue(self.app.load_chat_from(path, confirm=False))
        self.assertEqual(len(self.app.session.history), 2)
        self.assertEqual(self.app.input.get("1.0", "end").strip(), "Noch da?")
        bad = Path(self.tmp.name) / "bad.json"
        bad.write_text("{", encoding="utf-8")
        with mock.patch("chat_app.gui.messagebox.showerror") as error:
            self.assertFalse(self.app.load_chat_from(bad, confirm=False))
        self.assertEqual(error.call_count, 1)
        self.assertEqual(len(self.app.session.history), 2)  # fehlgeschlagenes Laden lässt den Chat unverändert

    def test_companion_editor_creates_avatar_and_switches(self):
        from chat_app.persona_editor import PersonaEditor

        png = Path(self.tmp.name) / "tom.png"
        make_png(png)
        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        self.assertIn("rechnen", editor.tool_vars)
        self.assertTrue(editor.tool_vars["rechnen"].get())
        editor.new()
        editor.name.insert(0, "Tom")
        editor.greeting.delete("1.0", "end")
        editor.greeting.insert("1.0", "Moin!")
        editor.rules.insert("1.0", "Sei knapp.\n\nSei nett.")
        editor.tool_vars["zeit"].set(True)
        self.assertTrue(editor.set_avatar(png))
        self.assertEqual(editor.save(), "tom")
        saved = load_persona("tom", self.personas)
        self.assertEqual((saved.rules, saved.tools, saved.greeting), (["Sei knapp.", "Sei nett."], ["zeit"], "Moin!"))
        self.assertEqual(saved.avatar, "")  # das Bild steckt jetzt in der Companion-Datei, nicht mehr als Datei daneben
        self.assertTrue(saved.avatar_data.startswith("/9j/"))  # Base64 eines JPEG
        self.assertFalse((self.personas / "avatars" / "tom.png").exists())
        self.assertIsNotNone(saved.avatar_path(self.personas))
        first_data = saved.avatar_data
        self.assertIn("tom", self.app.persona_combo.cget("values"))

        self.app.persona_combo.set("tom")
        self.app._persona_changed()
        self.assertEqual(self.app.session.persona.name, "Tom")
        self.assertIsNotNone(self.app.avatar._photo)  # Avatar in der Ecke angezeigt
        self.assertTrue(self.app.avatar.show_full())  # Klick auf das Bild: größere Ansicht in eigenem Fenster
        self.assertTrue(self.app.avatar._full.winfo_exists())
        self.app.avatar._full.destroy()
        self.assertEqual(self.app.config.persona, "tom")
        self.assertIn("Tom: Moin!", self.app.chat.get("1.0", "end"))

        other = Path(self.tmp.name) / "other.png"
        make_png(other, color=(40, 40, 200))
        self.assertTrue(editor.set_avatar(other))  # einem Companion lässt sich später ein anderes Bild geben
        self.assertEqual(editor.save(), "tom")
        self.assertNotEqual(first_data, load_persona("tom", self.personas).avatar_data)

        editor.clear_avatar()
        self.assertEqual(editor.save(), "tom")
        self.assertEqual(load_persona("tom", self.personas).avatar_data, "")  # Bild entfernt
        self.assertNotIn("avatar_data", (self.personas / "tom.char").read_text(encoding="utf-8"))
        self.assertIsNone(self.app.avatar._photo)  # Platzhalter
        self.assertFalse(self.app.avatar.show_full())  # ohne Bild gibt es nichts zu vergrößern

        with mock.patch("chat_app.persona_editor.messagebox.askyesno", return_value=True):
            editor.delete()
        self.assertEqual(list_personas(self.personas), ["mia"])
        self.assertEqual(self.app.session.persona.id, "mia")  # aktiver Companion gelöscht -> Wechsel
        self.assertEqual(str(editor.delete_btn.cget("state")), "disabled")  # letzter Companion nicht löschbar

    def test_editor_imports_exports_and_optimizes_character_cards(self):
        import base64 as b64
        import io
        from types import SimpleNamespace

        from PIL import Image

        from chat_app.character_card import read_card, write_png
        from chat_app.persona_editor import PersonaEditor

        buffer = io.BytesIO()
        Image.new("RGB", (80, 80), (200, 30, 30)).save(buffer, "PNG")
        card = {"spec": "chara_card_v2", "data": {"name": "Seraphina", "description": "{{char}} guards {{user}}. " * 400,
                                                  "personality": "kind", "first_mes": "Hi {{user}}", "tags": ["fantasy"]}}
        path = Path(self.tmp.name) / "seraphina.png"
        path.write_bytes(write_png(buffer.getvalue(), card))
        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        with mock.patch("chat_app.persona_editor.messagebox.askyesno", return_value=False) as ask:
            self.assertEqual(editor.import_card_file(path), "seraphina")
        self.assertEqual(ask.call_count, 1)  # zu lang: Kürzen wurde angeboten
        saved = load_persona("seraphina", self.personas)
        self.assertEqual((saved.personality, saved.tools, saved.card), ("kind", [], {"tags": ["fantasy"]}))  # Werkzeuge aus
        self.assertTrue(saved.avatar_data)
        self.assertIn("kürzen empfohlen", editor.length_label.cget("text"))

        other = Path(self.tmp.name) / "blue.png"
        make_png(other, color=(40, 40, 200))
        self.assertTrue(editor.set_avatar(other))  # Bild tauschen, Prompts bleiben
        self.assertEqual(editor.save(), "seraphina")
        swapped = load_persona("seraphina", self.personas)
        self.assertNotEqual(saved.avatar_data, swapped.avatar_data)
        self.assertEqual((saved.description, saved.card), (swapped.description, swapped.card))

        data, image = read_card(editor.card_png(editor._collect()))
        self.assertEqual(("Seraphina", "kind", ["fantasy"]), (data["name"], data["personality"], data["tags"]))
        with Image.open(io.BytesIO(image)) as img:
            self.assertEqual(img.getpixel((5, 5))[2] > 150, True)  # das neue (blaue) Bild steckt in der Karte

        answer = "DESCRIPTION: {{char}} hütet den Wald.\nGREETING: Hallo {{user}}!"

        class FakeClient:
            def __init__(self, *_args):
                pass

            def stream_chat(self, *_args, **_kwargs):
                yield SimpleNamespace(kind="content", text=answer)

        with mock.patch("chat_app.persona_editor.ChatClient", FakeClient), \
                mock.patch("chat_app.persona_editor.messagebox.showinfo") as info:
            editor.optimize("shorten")
            deadline = time.time() + 5
            while editor.optimizing and time.time() < deadline:
                editor.update()
                time.sleep(0.01)
        self.assertEqual(info.call_count, 1)
        self.assertEqual("{{char}} hütet den Wald.", editor.description.get("1.0", "end").strip())
        self.assertEqual(("", "Hallo {{user}}!"), (editor.personality.get("1.0", "end").strip(), editor.greeting.get("1.0", "end").strip()))
        self.assertNotIn("empfohlen", editor.length_label.cget("text"))
        self.assertEqual(load_persona("seraphina", self.personas).personality, "kind")  # erst Speichern übernimmt
        self.assertEqual(editor.save(), "seraphina")
        self.assertEqual(load_persona("seraphina", self.personas).description, "{{char}} hütet den Wald.")

    def test_editor_imports_card_from_address(self):
        import io

        from PIL import Image

        from chat_app.character_card import write_png
        from chat_app.persona_editor import PersonaEditor

        buffer = io.BytesIO()
        Image.new("RGB", (40, 40), (10, 160, 10)).save(buffer, "PNG")
        body = write_png(buffer.getvalue(), {"spec": "chara_card_v2", "data": {"name": "Linus", "description": "Ein Leuchtturmwärter."}})

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):  # noqa: N802
                if self.path != "/linus.png":
                    self.send_error(404)
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        base = f"http://127.0.0.1:{server.server_address[1]}"
        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)

        def run(url: str) -> list:
            done: list = []
            editor.import_card_from(url, ask=False, on_done=done.append)
            deadline = time.time() + 10
            while not done and time.time() < deadline:
                editor.update()
                time.sleep(0.01)
            return done

        self.assertEqual(["linus"], run(f"{base}/linus.png"))
        linus = load_persona("linus", self.personas)
        self.assertEqual(("Linus", "Ein Leuchtturmwärter.", []), (linus.name, linus.description, linus.tools))
        self.assertTrue(linus.avatar_data)
        with mock.patch("chat_app.persona_editor.messagebox.showerror") as error:
            self.assertEqual([None], run(f"{base}/fehlt.png"))
        self.assertIn("404", error.call_args[0][1])
        self.assertEqual(str(editor.url_btn.cget("state")), "normal")

        # Sammel-Import (mehrere Treffer der Chub-Liste): keine Fehlerfenster je Figur, eine Zusammenfassung am Ende
        result: list = []
        with mock.patch("chat_app.persona_editor.messagebox.showinfo") as info, \
                mock.patch("chat_app.persona_editor.messagebox.showerror") as error:
            editor.import_cards_from([f"{base}/linus.png", f"{base}/fehlt.png"], on_done=result.append)
            deadline = time.time() + 10
            while not result and time.time() < deadline:
                editor.update()
                time.sleep(0.01)
        self.assertEqual([["linus_2"]], result)
        self.assertEqual(0, error.call_count)
        summary = info.call_args[0][1]
        self.assertIn("1 von 2 importiert", summary)
        self.assertIn("fehlt.png", summary)

    def test_editor_has_scrollable_tabs(self):
        from chat_app.persona_editor import PersonaEditor, ScrollFrame

        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        tabs = [editor.notebook.tab(t, "text") for t in editor.notebook.tabs()]
        self.assertEqual(["Companion", "Werkzeuge (MCP)"], tabs)
        pages = [editor.nametowidget(t) for t in editor.notebook.tabs()]
        self.assertTrue(all(isinstance(p, ScrollFrame) for p in pages))
        self.assertTrue(str(editor.name).startswith(str(pages[0])))  # Felder im ersten Reiter
        self.assertTrue(str(editor.tools_frame).startswith(str(pages[1])))  # Werkzeuge im zweiten

    def test_chub_search_window_and_credentials_dialog(self):
        from chat_app import credentials
        from chat_app.chub_search import ChubSearchWindow, CredentialsDialog
        from chat_app.persona_editor import PersonaEditor

        nodes = [{"name": "Knight", "fullPath": "p/knight", "tagline": "Tank.", "starCount": 3, "nChats": 4, "nTokens": 5, "topics": []},
                 {"name": "Spicy", "fullPath": "p/spicy", "topics": ["NSFW"]}]
        urls = []

        def fetch(url: str) -> bytes:
            urls.append(url)
            return json.dumps({"data": {"count": 30, "nodes": nodes}}).encode()

        editor = PersonaEditor(self.app, select="mia")
        self.addCleanup(editor.destroy)
        window = ChubSearchWindow(editor)
        self.assertTrue(window.filter.get())  # Inhaltsfilter standardmäßig an
        window.query.insert(0, "knight")

        def run() -> None:
            done: list = []
            window.search(1, fetch=fetch, on_done=lambda: done.append(1))
            deadline = time.time() + 5
            while not done and time.time() < deadline:
                window.update()
                time.sleep(0.01)

        run()
        self.assertIn("nsfw=false", urls[-1])
        self.assertEqual([("Knight", "Tank.")], [tuple(window.tree.item(i, "values")[:2]) for i in window.tree.get_children()])
        self.assertEqual(str(window.next_btn.cget("state")), "normal")  # 30 Treffer, 24 je Seite
        window.filter.set(False)
        run()
        self.assertIn("nsfw=true", urls[-1])
        self.assertEqual(2, len(window.tree.get_children()))
        window.tree.selection_set("0")
        with mock.patch.object(editor, "import_card_from") as imported:
            window.import_selected()
        imported.assert_called_once_with("https://chub.ai/characters/p/knight")
        window.tree.selection_set(("0", "1"))  # Mehrfachauswahl
        window.update()
        self.assertEqual("2 importieren", window.import_btn.cget("text"))
        with mock.patch.object(editor, "import_cards_from") as many:
            window.import_selected()
        many.assert_called_once_with(["https://chub.ai/characters/p/knight", "https://chub.ai/characters/p/spicy"])
        self.assertTrue(str(window.tree.cget("yscrollcommand")))  # Scrollleiste angebunden

        # Bildvorschau: Avatar wird geladen (hier vorab im Speicher) und als kleines Fenster gezeigt
        import io as _io

        from PIL import Image
        buffer = _io.BytesIO()
        Image.new("RGB", (300, 400), (1, 2, 3)).save(buffer, "PNG")
        photo = window._photo(buffer.getvalue())
        self.assertEqual((150, 200), (photo.width(), photo.height()))
        self.assertIsNone(window._photo(b"kein Bild"))
        window.hits[0].avatar_url = "https://avatars.example/k.webp"
        window.images["https://avatars.example/k.webp"] = photo
        window.hover_row = "0"
        window._show_preview("0", 10, 10)
        self.assertTrue(window.preview.winfo_exists())
        window._hide_preview()
        self.assertIsNone(window.preview)

        if credentials.available():
            path = Path(self.tmp.name) / "credentials.bin"
            with mock.patch.object(credentials, "CREDENTIALS_PATH", path):
                dialog = CredentialsDialog(editor)
                dialog.chub.insert(0, "abc")
                self.assertTrue(dialog.save())
                self.assertEqual("abc", credentials.get(credentials.CHUB_API_KEY))
                CredentialsDialog(editor).remove()
                self.assertFalse(path.exists())


def setUpModule():
    # Die zyklische GC darf nicht in einem Streaming-Thread laufen: gibt sie dort Tk-Variablen frei, bricht Tcl ab (Tcl_AsyncDelete)
    import gc
    gc.disable()


def tearDownModule():
    import gc
    gc.collect()  # im Hauptthread aufräumen
    gc.enable()


if __name__ == "__main__":
    unittest.main()
