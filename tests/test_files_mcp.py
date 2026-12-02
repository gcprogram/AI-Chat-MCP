"""Eingebauter MCP-Server "files" (Lesen und Suchen in freigegebenen Ordnern). Gespiegelt in android/core/src/test/.../FilesServerTest.kt."""
import json
import os
import sys
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

from chat_app.default_tools import DEFAULT_ALIASES, DEFAULT_SERVERS, NEW_DEFAULTS, merge_new_defaults
from chat_app.files_mcp import (FilesServer, Root, ToolError, decode_text, human_size, parse_roots, redact, tool_specs,
                                wildcard_regex)
from chat_app.mcp_client import McpServer
from chat_app.tools import ToolRegistry, find_call

ROOT = Path(__file__).resolve().parent.parent
STAMP = datetime(2026, 11, 2, 14, 5).timestamp()  # Ortszeit, wie die Ausgabe


def make_tree(base: Path) -> None:
    files = {
        "Documents/a.txt": b"Hallo Welt\r\nZweite Zeile\n",
        "Documents/Rechnung_2026-01.docx": b"PK" + b"x" * 1500,
        "Documents/Rechnung_2026-12.docx": b"PK" + b"y" * 10,
        "Documents/Rechnung_2025-01.docx": b"PK",
        "Documents/sub/deep/report.pdf": b"%PDF-1.4",
        "Documents/.env": b"TOKEN=abcdef123456",
        "Documents/config.json": b'{"api_key": "sk-1234567890", "name": "x"}',
        "Documents/bin.dat": b"\x00\x01\x02",
        "Documents/long.txt": ("0123456789" * 500).encode(),
        ".hidden/x.pdf": b"%PDF",
        "node_modules/y.pdf": b"%PDF",
        ".ssh/id_rsa": b"-----BEGIN OPENSSH PRIVATE KEY-----",
        "Musik/lied.mp3": b"ID3",
    }
    for rel, data in files.items():
        path = base / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        os.utime(path, (STAMP, STAMP))


class WildcardTest(unittest.TestCase):
    def test_patterns(self):
        cases = [
            ("*.pdf", "Home/Documents/sub/deep/report.pdf", True),
            ("*.pdf", "Home/Documents/report.pdfx", False),
            ("*.PDF", "Home/a.pdf", True),
            ("Rechnung_2026-??.docx", "Home/Documents/Rechnung_2026-01.docx", True),
            ("Rechnung_2026-??.docx", "Home/Documents/Rechnung_2026-1.docx", False),
            ("Documents/*.txt", "Home/Documents/a.txt", True),
            ("Documents/*.txt", "Home/Documents/sub/a.txt", False),
            ("Documents/**/*.pdf", "Home/Documents/sub/deep/report.pdf", True),
            ("Documents/**/*.pdf", "Home/Documents/report.pdf", True),
            ("rechnung", "Home/Documents/Rechnung_2026-01.docx", True),
            ("[2026].txt", "Home/[2026].txt", True),
            ("a+b.txt", "Home/aab.txt", False),
            ("Documents\\*.txt", "Home/Documents/a.txt", True),
            ("über*.txt", "Home/Übersicht.txt", True),
        ]
        for pattern, path, expected in cases:
            with self.subTest(pattern=pattern, path=path):
                self.assertEqual(bool(wildcard_regex(pattern).match(path)), expected)

    def test_helpers(self):
        self.assertEqual([human_size(n) for n in (0, 1023, 1024, 1536, 5 * 1024 * 1024)], ["0 B", "1023 B", "1.0 KB", "1.5 KB", "5.0 MB"])
        self.assertEqual(redact('{"api_key": "sk-1234567890", "token": "abc"}'), '{"api_key": "[hidden]", "token": "abc"}')
        self.assertEqual(redact("Authorization: Bearer abcdefghijklmnop"), "Authorization: Bearer [hidden]")
        self.assertEqual(redact("PASSWORD=geheim123\nname=x"), "PASSWORD=[hidden]\nname=x")
        self.assertEqual(redact("a\n-----BEGIN RSA PRIVATE KEY-----\nMIIE\n-----END RSA PRIVATE KEY-----\nb"), "a\n[private key hidden]\nb")
        self.assertEqual(decode_text(b"\xef\xbb\xbf" + "Grüße\r\n".encode()), "Grüße\n")
        self.assertEqual(decode_text("Grüße".encode("latin-1")), "Grüße")
        self.assertEqual(decode_text("Grü".encode()[:3]), "Gr")  # halbes Zeichen am Ende

    def test_parse_roots(self):
        roots = parse_roots(["~", "Docs=D:/Dokumente", "C:/x/Docs", "/tmp/Docs"])
        self.assertEqual([r.name for r in roots], ["Home", "Docs", "Docs 2", "Docs 3"])
        self.assertEqual(roots[0].path, Path.home())


class FilesServerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name) / "home"
        make_tree(self.base)
        self.server = FilesServer([Root("Home", self.base)])

    def test_find_with_wildcards_is_recursive_and_skips_hidden(self):
        self.assertEqual(self.server.find_tool({"pattern": "*.pdf"}),
                         '1 file matches "*.pdf" in Home:\nHome/Documents/sub/deep/report.pdf | 8 B | 2026-11-02 14:05')
        self.assertEqual(self.server.find_tool({"pattern": "Rechnung_2026-??.docx"}),
                         '2 files match "Rechnung_2026-??.docx" in Home:\n'
                         "Home/Documents/Rechnung_2026-01.docx | 1.5 KB | 2026-11-02 14:05\n"
                         "Home/Documents/Rechnung_2026-12.docx | 12 B | 2026-11-02 14:05")
        self.assertEqual(self.server.find_tool({"pattern": "*.xyz"}), 'No files match "*.xyz" in Home.')

    def test_find_limit_and_folder(self):
        text = self.server.find_tool({"pattern": "*.docx", "limit": "2"})
        self.assertEqual(text.splitlines()[0], 'More than 2 files match "*.docx" in Home; the first 2:')
        self.assertEqual(len(text.splitlines()), 4)
        self.assertIn("Narrow the pattern", text)
        self.assertIn("1 file matches", self.server.find_tool({"pattern": "*", "folder": "Home/Documents/sub"}))
        self.assertIn("in Home/Documents/sub:", self.server.find_tool({"pattern": "*", "folder": "Documents/sub"}))
        with self.assertRaises(ToolError):
            self.server.find_tool({"pattern": ""})

    def test_scan_limit_is_reported(self):
        small = FilesServer([Root("Home", self.base)], scan_limit=3)
        self.assertIn("The search stopped after 3 entries", small.find_tool({"pattern": "*.mp3"}))

    def test_access_stays_inside_the_roots(self):
        for bad in ("Home/../..", "../x", str(Path(self.tmp.name)), "Fremd/x.txt"):
            with self.subTest(path=bad), self.assertRaises(ToolError):
                self.server.read_tool({"path": bad})
        # absoluter Pfad innerhalb der Wurzel geht, Ausgabe als Pfad mit Wurzelname
        self.assertTrue(self.server.read_tool({"path": str(self.base / "Documents" / "a.txt")}).startswith("File Home/Documents/a.txt"))

    def test_read_text_in_parts(self):
        self.assertEqual(self.server.read_tool({"path": "Home/Documents/a.txt"}),
                         "File Home/Documents/a.txt (characters 0-24 of 24):\nHallo Welt\nZweite Zeile\n")
        first = self.server.read_tool({"path": "Documents/long.txt", "max_chars": 1000})
        self.assertTrue(first.startswith("File Home/Documents/long.txt (characters 0-1000 of 5000):"))
        self.assertTrue(first.endswith("[More text follows; continue with offset 1000.]"))
        last = self.server.read_tool({"path": "Documents/long.txt", "offset": 4500})
        self.assertTrue(last.startswith("File Home/Documents/long.txt (characters 4500-5000 of 5000):"))
        with self.assertRaises(ToolError):
            self.server.read_tool({"path": "Documents/long.txt", "offset": 6000})

    def test_secrets_and_binaries_are_not_shown(self):
        for path in ("Home/Documents/.env", "Home/.ssh/id_rsa"):
            with self.subTest(path=path), self.assertRaisesRegex(ToolError, "may contain secrets"):
                self.server.read_tool({"path": path})
        self.assertIn('"api_key": "[hidden]"', self.server.read_tool({"path": "Documents/config.json"}))
        with self.assertRaisesRegex(ToolError, "not a text file"):
            self.server.read_tool({"path": "Documents/bin.dat"})
        with self.assertRaisesRegex(ToolError, "may contain secrets"):
            self.server.list_tool({"folder": ".ssh"})
        protected = FilesServer([Root("Home", self.base)], protected=(self.base / "Documents" / "a.txt",))
        with self.assertRaisesRegex(ToolError, "may contain secrets"):
            protected.read_tool({"path": "Documents/a.txt"})

    def test_list_and_info(self):
        self.assertEqual(self.server.list_tool({"folder": "Home/Documents/sub"}),
                         "Folder Home/Documents/sub (1 folders, 0 files):\nHome/Documents/sub/deep/")
        listing = self.server.list_tool({"folder": "Documents"}).splitlines()
        self.assertEqual(listing[0], "Folder Home/Documents (1 folders, 8 files):")
        self.assertEqual(listing[1], "Home/Documents/sub/")
        self.assertIn("Home/Documents/a.txt | 25 B | 2026-11-02 14:05", listing)
        self.assertEqual(self.server.list_tool({}), f"Shared folders:\n- Home ({self.base})")
        self.assertEqual(self.server.info_tool({"path": "Documents/Rechnung_2026-01.docx"}),
                         "Path: Home/Documents/Rechnung_2026-01.docx\nType: file (docx)\nSize: 1.5 KB (1502 bytes)\nModified: 2026-11-02 14:05")
        self.assertTrue(self.server.info_tool({"path": "Documents/sub"}).startswith(
            "Path: Home/Documents/sub\nType: folder\nContains: 1 folders, 0 files"))
        with self.assertRaisesRegex(ToolError, "does not exist"):
            self.server.info_tool({"path": "Documents/fehlt.txt"})

    def test_no_roots(self):
        with self.assertRaisesRegex(ToolError, "No folders are shared"):
            FilesServer([]).find_tool({"pattern": "*"})

    def test_two_roots_need_the_root_name(self):
        other = Path(self.tmp.name) / "other"
        other.mkdir()
        (other / "b.pdf").write_bytes(b"%PDF")
        server = FilesServer([Root("Home", self.base), Root("Other", other)])
        self.assertIn("Other/b.pdf", server.find_tool({"pattern": "*.pdf"}))
        self.assertIn('in Home, Other:', server.find_tool({"pattern": "*.pdf"}))
        with self.assertRaisesRegex(ToolError, "Unknown folder 'Documents'"):
            server.list_tool({"folder": "Documents"})


class RegistryAndDefaultsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        make_tree(self.dir / "home")

    def test_builtin_server_with_default_aliases(self):
        path = self.dir / "mcp.json"
        servers = {"files": {**DEFAULT_SERVERS["files"], "roots": [f"Home={self.dir / 'home'}"]}}
        path.write_text(json.dumps({"servers": servers, "aliases": DEFAULT_ALIASES}), encoding="utf-8")
        registry = ToolRegistry()
        self.addCleanup(registry.shutdown)
        registry.start_from_config(path)
        self.assertEqual(registry.errors, [])
        self.assertEqual(registry.available(), ["file-find", "file-info", "file-list", "file-read"])
        outcome = registry.run(find_call("[[mcp:file-find|*.pdf]]"), ["file-find"])
        self.assertTrue(outcome.ok)
        self.assertIn("Home/Documents/sub/deep/report.pdf", outcome.text)
        outcome = registry.run(find_call("[[mcp:file-read|Home/Documents/.env]]"), ["file-read"])
        self.assertFalse(outcome.ok)
        self.assertTrue(registry.tools["file-read"].confirm)
        self.assertIn("file-find", registry.prompt_section(["file-find"]))

    def test_merge_new_defaults_once(self):
        config = self.dir / "mcp_servers.json"
        self.assertTrue(merge_new_defaults(config))  # fehlt: entsteht mit den Standard-Einträgen
        data = json.loads(config.read_text(encoding="utf-8"))
        self.assertEqual(data["servers"], DEFAULT_SERVERS)
        self.assertEqual(set(data["aliases"]), set(DEFAULT_ALIASES))
        del data["aliases"]["file-read"]  # vom Nutzer gelöscht: kommt nicht wieder
        config.write_text(json.dumps(data), encoding="utf-8")
        self.assertFalse(merge_new_defaults(config))
        self.assertNotIn("file-read", json.loads(config.read_text(encoding="utf-8"))["aliases"])
        self.assertEqual(set((self.dir / "defaults_offered.txt").read_text(encoding="utf-8").split()), set(NEW_DEFAULTS))

    def test_merge_keeps_existing_entries_and_skips_broken_files(self):
        config = self.dir / "mcp_servers.json"
        config.write_text(json.dumps({"mcpServers": {"files": {"builtin": "files", "roots": ["D:/x"]}}, "aliases": {"file-find": {"x": 1}}}),
                          encoding="utf-8")
        self.assertTrue(merge_new_defaults(config))
        data = json.loads(config.read_text(encoding="utf-8"))
        self.assertEqual(data["mcpServers"]["files"]["roots"], ["D:/x"])
        self.assertEqual(data["aliases"]["file-find"], {"x": 1})
        self.assertIn("file-list", data["aliases"])
        broken = self.dir / "kaputt.json"
        broken.write_text("{", encoding="utf-8")
        self.assertFalse(merge_new_defaults(broken, self.dir / "offered2.txt"))
        self.assertEqual(broken.read_text(encoding="utf-8"), "{")

    def test_android_defaults_match(self):
        asset = json.loads((ROOT / "android" / "app" / "src" / "main" / "assets" / "default_mcp_servers.json").read_text(encoding="utf-8"))
        self.assertEqual(asset["servers"]["files"], DEFAULT_SERVERS["files"])
        for name, entry in DEFAULT_ALIASES.items():
            self.assertEqual(asset["aliases"][name], entry, name)
        example = json.loads((ROOT / "examples" / "mcp_servers.example.json").read_text(encoding="utf-8"))
        self.assertEqual(example["servers"]["files"]["builtin"], "files")

    def test_stdio_server_script(self):
        server = McpServer(sys.executable, [str(ROOT / "servers" / "files_server.py"), "--root", f"Home={self.dir / 'home'}"])
        server.start()
        self.addCleanup(server.close)
        self.assertEqual([t["name"] for t in server.list_tools()], [t["name"] for t in tool_specs()])
        text, error = server.call_tool("find", {"pattern": "Rechnung_2025*"})
        self.assertFalse(error)
        self.assertIn("Home/Documents/Rechnung_2025-01.docx", text)
        text, error = server.call_tool("read", {"path": "Documents/.env"})
        self.assertTrue(error)


if __name__ == "__main__":
    unittest.main()
