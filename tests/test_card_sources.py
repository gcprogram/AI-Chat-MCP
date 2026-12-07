"""Charakterkarten per Adresse (Chub, aicharactercards.com, RisuRealm, Pygmalion, Link). Gespiegelt in CardSourcesTest.kt."""
import base64
import io
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from PIL import Image
from PIL.PngImagePlugin import PngInfo

from chat_app.card_sources import Source, download_url, fetch_card, http_get, resolve
from chat_app.character_card import CardError


def card_png(name: str) -> bytes:
    info = PngInfo()
    info.add_text("chara", base64.b64encode(json.dumps({"spec": "chara_card_v2", "data": {"name": name, "description": "D"}}).encode()).decode())
    buffer = io.BytesIO()
    Image.new("RGB", (8, 8)).save(buffer, "PNG", pnginfo=info)
    return buffer.getvalue()


def jpeg() -> bytes:
    buffer = io.BytesIO()
    Image.new("RGB", (8, 8), (200, 0, 0)).save(buffer, "JPEG")
    return buffer.getvalue()


CHUB = {"node": {"name": "Ignored", "topics": ["fantasy"], "max_res_url": "https://avatars.charhub.io/a/b/chara_card_v2.png",
                 "definition": {"name": "Seraphina", "personality": "{{char}} guards the forest.", "tavern_personality": "kind",
                                "scenario": "Glade", "first_message": "Hi {{user}}", "example_dialogs": "<START>", "description": "notes",
                                "system_prompt": "", "embedded_lorebook": {"entries": []}}}}


class ResolveTest(unittest.TestCase):
    def test_portals(self):
        cases = {
            "https://chub.ai/characters/someone/seraphina-1234": Source("chub", "someone/seraphina-1234"),
            "https://www.characterhub.org/characters/someone/seraphina?x=1": Source("chub", "someone/seraphina"),
            "https://chub.ai/someone/seraphina": Source("chub", "someone/seraphina"),
            "https://aicharactercards.com/charactercards/fantasy/author/seraphina/": Source("aicc", "author/seraphina"),
            "https://realm.risuai.net/character/7adb0ed8-d818-55c8-20b3-506980fb40f0": Source("risu", "7adb0ed8-d818-55c8-20b3-506980fb40f0"),
            "https://pygmalion.chat/character/0f5c8a2e-1111-2222-3333-444455556666": Source("pygmalion", "0f5c8a2e-1111-2222-3333-444455556666"),
            "  https://example.org/cards/bob.png  ": Source("direct", "https://example.org/cards/bob.png"),
        }
        for url, expected in cases.items():
            with self.subTest(url=url):
                self.assertEqual(expected, resolve(url))
        self.assertEqual("https://api.chub.ai/api/characters/someone/seraphina%201?full=true", download_url(Source("chub", "someone/seraphina 1")))
        self.assertEqual("https://aicharactercards.com/wp-json/pngapi/v1/image/author/seraphina", download_url(Source("aicc", "author/seraphina")))
        self.assertTrue(download_url(Source("risu", "abc")).startswith("https://realm.risuai.net/api/v1/download/png-v3/abc"))
        self.assertEqual("https://server.pygmalion.chat/api/export/character/u/v2", download_url(Source("pygmalion", "u")))

    def test_bad_addresses(self):
        for url in ("chub.ai/characters/a/b", "ftp://example.org/x.png", "file:///C:/x.png", "https://chub.ai/lorebooks/a/b",
                    "https://chub.ai/characters/a", "https://realm.risuai.net/character/", "https://janitorai.com/characters/x"):
            with self.subTest(url=url), self.assertRaises(CardError):
                resolve(url)


class FetchTest(unittest.TestCase):
    def fake(self, pages: dict[str, bytes]):
        calls = []

        def fetch(url: str) -> bytes:
            calls.append(url)
            if url not in pages:
                raise CardError(f"404 {url}")
            return pages[url]
        return fetch, calls

    def test_chub_builds_card_and_loads_image(self):
        fetch, calls = self.fake({"https://api.chub.ai/api/characters/someone/seraphina?full=true": json.dumps(CHUB).encode(),
                                  CHUB["node"]["max_res_url"]: jpeg()})
        data, image = fetch_card("https://chub.ai/characters/someone/seraphina", fetch)
        self.assertEqual(("Seraphina", "{{char}} guards the forest.", "kind", "Hi {{user}}", "notes", ["fantasy"], "someone"),
                         tuple(data[k] for k in ("name", "description", "personality", "first_mes", "creator_notes", "tags", "creator")))
        self.assertEqual(jpeg(), image)
        self.assertEqual(["https://avatars.charhub.io/avatars/someone/seraphina/chara_card_v2.png",
                          "https://api.chub.ai/api/characters/someone/seraphina?full=true", CHUB["node"]["max_res_url"]], calls)
        # Bild fehlt: die Figur kommt trotzdem
        fetch, _ = self.fake({"https://api.chub.ai/api/characters/someone/seraphina?full=true": json.dumps(CHUB).encode()})
        self.assertIsNone(fetch_card("https://chub.ai/characters/someone/seraphina", fetch)[1])

        def forbidden(url: str) -> bytes:
            raise CardError(f"Der Server meldet 403 (Forbidden) für {url}")
        with self.assertRaises(CardError) as ctx:
            fetch_card("https://chub.ai/characters/someone/seraphina", forbidden)
        self.assertIn("als PNG herunterladen", str(ctx.exception))

    def test_chub_png_from_image_server_needs_no_api(self):
        fetch, calls = self.fake({"https://avatars.charhub.io/avatars/someone/bob/chara_card_v2.png": card_png("Bob")})
        data, image = fetch_card("https://chub.ai/characters/someone/bob", fetch)
        self.assertEqual("Bob", data["name"])
        self.assertTrue(image.startswith(b"\x89PNG"))
        self.assertEqual(1, len(calls))  # die API (403 ohne Anmeldung) wird gar nicht gefragt

    def test_key_goes_only_to_chub_api(self):
        from unittest import mock

        from chat_app import card_sources
        with mock.patch.object(card_sources, "http_get", return_value=b"x") as get:
            fetch = card_sources.make_fetch("geheim")
            fetch("https://api.chub.ai/search?x=1")
            fetch("https://avatars.charhub.io/a.png")
            fetch("https://api.chub.ai.evil.example/x")
            card_sources.make_fetch("")("https://api.chub.ai/search")
        headers = [c.args[1] for c in get.call_args_list]
        self.assertEqual([{"CH-API-KEY": "geheim"}, None, None, None], headers)

    def test_png_portals_pygmalion_and_direct(self):
        fetch, _ = self.fake({"https://aicharactercards.com/wp-json/pngapi/v1/image/author/bob": card_png("Bob")})
        data, image = fetch_card("https://aicharactercards.com/charactercards/x/author/bob", fetch)
        self.assertEqual("Bob", data["name"])
        self.assertTrue(image.startswith(b"\x89PNG"))
        pyg = {"character": {"spec": "chara_card_v2", "data": {"name": "Ann", "description": "x", "avatar": "https://img.example/ann.jpg"}}}
        fetch, _ = self.fake({"https://server.pygmalion.chat/api/export/character/0f5c8a2e-1111-2222-3333-444455556666/v2": json.dumps(pyg).encode(),
                              "https://img.example/ann.jpg": jpeg()})
        data, image = fetch_card("https://pygmalion.chat/character/0f5c8a2e-1111-2222-3333-444455556666", fetch)
        self.assertEqual(("Ann", jpeg()), (data["name"], image))
        fetch, _ = self.fake({"https://example.org/bob.json": json.dumps({"name": "Bob", "description": "Pirat"}).encode()})
        data, image = fetch_card("https://example.org/bob.json", fetch)
        self.assertEqual(("Bob", None), (data["name"], image))
        fetch, _ = self.fake({"https://example.org/page": b"<!DOCTYPE html><html></html>"})
        with self.assertRaises(CardError) as ctx:
            fetch_card("https://example.org/page", fetch)
        self.assertIn("Webseite", str(ctx.exception))

    def test_http_get_against_local_server(self):
        body = card_png("Local")

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):  # noqa: N802
                if self.path == "/card.png":
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                else:
                    self.send_error(404)

            def log_message(self, *_args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        base = f"http://127.0.0.1:{server.server_address[1]}"
        self.assertEqual("Local", fetch_card(f"{base}/card.png")[0]["name"])
        with self.assertRaises(CardError) as ctx:
            http_get(f"{base}/missing")
        self.assertIn("404", str(ctx.exception))


SEARCH = {"data": {"count": 1134, "nodes": [
    {"name": "Knight", "fullPath": "planewalker/knight-2460a675", "tagline": "Tank.", "starCount": 261, "nChats": 645, "nTokens": 877,
     "topics": ["Fantasy", "Male"], "nsfw_image": False, "avatar_url": "https://avatars.charhub.io/avatars/planewalker/knight-2460a675/avatar.webp"},
    {"name": "Spicy", "fullPath": "a/spicy", "topics": ["NSFW"], "nsfw_image": False},
    {"name": "Pic", "fullPath": "a/pic", "topics": [], "nsfw_image": True},
    {"name": "Kaputt"},
]}}


class SearchTest(unittest.TestCase):
    def test_url_and_parse_with_content_filter(self):
        from urllib.parse import parse_qs, urlparse

        from chat_app.card_sources import chub_search, chub_search_url
        url = chub_search_url(" Ritter & Co ", page=2)
        query = parse_qs(urlparse(url).query)
        self.assertTrue(url.startswith("https://api.chub.ai/search?"))
        self.assertEqual((["Ritter & Co"], ["2"], ["false"], ["false"], ["download_count"]),
                         (query["search"], query["page"], query["nsfw"], query["nsfl"], query["sort"]))
        self.assertEqual(["true"], parse_qs(urlparse(chub_search_url("x", nsfw=True)).query)["nsfw"])
        self.assertEqual(["download_count"], parse_qs(urlparse(chub_search_url("x", sort="kaputt")).query)["sort"])
        calls = []

        def fetch(u: str) -> bytes:
            calls.append(u)
            return json.dumps(SEARCH).encode()
        hits, count = chub_search("knight", fetch=fetch)
        self.assertEqual((["Knight"], 1134), ([h.name for h in hits], count))  # Filter an: NSFW-Schlagwort und -Bild fallen weg
        self.assertEqual(("https://chub.ai/characters/planewalker/knight-2460a675", 261, 645, 877, "Tank."),
                         (hits[0].url, hits[0].stars, hits[0].chats, hits[0].tokens, hits[0].tagline))
        self.assertIn("nsfw=false", calls[0])
        hits, _ = chub_search("knight", allow_nsfw=True, fetch=fetch)
        self.assertEqual(["Knight", "Spicy", "Pic"], [h.name for h in hits])
        self.assertEqual([False, True, True], [h.nsfw for h in hits])


@unittest.skipUnless(__import__("sys").platform == "win32", "DPAPI gibt es nur unter Windows")
class CredentialsTest(unittest.TestCase):
    def test_encrypted_round_trip(self):
        import tempfile
        from pathlib import Path

        from chat_app import credentials
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "credentials.bin"
            self.assertEqual("", credentials.get(credentials.CHUB_API_KEY, path))
            credentials.put(credentials.CHUB_API_KEY, " abc-123 ", path)
            self.assertNotIn(b"abc-123", path.read_bytes())  # nicht im Klartext
            self.assertEqual("abc-123", credentials.get(credentials.CHUB_API_KEY, path))
            credentials.put(credentials.CHUB_API_KEY, "", path)  # leer = löschen
            self.assertFalse(path.exists())
            path.write_bytes(b"kaputt")
            self.assertEqual({}, credentials.load(path))


if __name__ == "__main__":
    unittest.main()
