"""Charakterkarten per Adresse laden (Gegenstück: core/CardSources.kt). Abläufe wie in SillyTavern (src/endpoints/content-manager.js).

Unterstützt: Chub (chub.ai, characterhub.org), aicharactercards.com, RisuRealm, Pygmalion und direkte Links auf eine PNG- oder JSON-Karte.
JanitorAI fehlt bewusst: Der Download dort läuft über eine Cloudflare-geschützte POST-Schnittstelle von Dritten (jannyai.com).
Geladen wird nur über http/https, mit Zeit- und Größenbegrenzung.

Chub: Zuerst wird die fertige PNG-Karte vom Bildserver geladen (avatars.charhub.io/avatars/<Autor>/<Figur>/chara_card_v2.png, ohne Anmeldung);
nur wenn das scheitert, die API (api.chub.ai, verweigert einzelne Figuren ohne Anmeldung mit 403). Ein API-Schlüssel des Nutzers geht als Header
CH-API-KEY ausschließlich an api.chub.ai (siehe make_fetch), nie an andere Server. Die Suche (chub_search) braucht keine Anmeldung.
"""
from __future__ import annotations

import json
import re
import urllib.error
import urllib.request
from dataclasses import dataclass
from typing import Callable
from urllib.parse import quote, urlencode, urlparse

from .character_card import CardError, normalize_card, read_card

TIMEOUT = 20
MAX_BYTES = 25 * 1024 * 1024
USER_AGENT = "AI-Chat-MCP"  # allgemeiner Name, keine Kontaktdaten

CHUB_API_HOST = "api.chub.ai"
CHUB_KEY_HEADER = "CH-API-KEY"  # Name laut Chub-Frontend; am echten Konto zu prüfen
CHUB_HOSTS = ("chub.ai", "www.chub.ai", "characterhub.org", "www.characterhub.org", "venus.chub.ai")
_UUID = re.compile(r"[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}", re.I)
_RISU = re.compile(r"^/character/([a-f0-9-]+)/?$", re.I)

Fetch = Callable[[str], bytes]


@dataclass
class Source:
    """Wohin eine Adresse führt: kind = chub | aicc | risu | pygmalion | direct; id = Kennung beim Portal (bei direct die Adresse)."""
    kind: str
    id: str


def resolve(url: str) -> Source:
    """Erkennt das Portal an der Adresse. CardError, wenn die Adresse nicht passt (Text für den Nutzer)."""
    url = url.strip()
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise CardError("Bitte eine vollständige Adresse mit http:// oder https:// angeben.")
    host = parsed.hostname.lower()
    parts = [p for p in parsed.path.split("/") if p]
    if host in CHUB_HOSTS or host.endswith(".chub.ai"):
        if parts and parts[0].lower() == "characters":
            parts = parts[1:]
        if len(parts) >= 2 and parts[0].lower() not in ("lorebooks", "search", "users"):
            return Source("chub", f"{parts[0]}/{parts[1]}")
        raise CardError("Chub-Adresse nicht erkannt: erwartet wird chub.ai/characters/<Autor>/<Figur>.")
    if host.endswith("aicharactercards.com"):
        if len(parts) >= 2:
            return Source("aicc", f"{parts[-2]}/{parts[-1]}")
        raise CardError("aicharactercards-Adresse nicht erkannt: erwartet wird die Seite einer Figur.")
    if host == "realm.risuai.net":
        match = _RISU.match(parsed.path)
        if match:
            return Source("risu", match.group(1))
        raise CardError("RisuRealm-Adresse nicht erkannt: erwartet wird realm.risuai.net/character/<Kennung>.")
    if host.endswith("pygmalion.chat"):
        match = _UUID.search(url)
        if match:
            return Source("pygmalion", match.group(0))
        raise CardError("Pygmalion-Adresse nicht erkannt (keine Kennung gefunden).")
    if "janitorai" in host or "jannyai" in host:
        raise CardError("JanitorAI wird nicht unterstützt: dort die Karte als PNG herunterladen und als Datei importieren.")
    return Source("direct", url)


def download_url(source: Source) -> str:
    """Adresse, von der zuerst geladen wird (für Tests und Fehlermeldungen)."""
    if source.kind == "chub":
        creator, project = source.id.split("/", 1)
        return f"https://api.chub.ai/api/characters/{quote(creator)}/{quote(project)}?full=true"
    if source.kind == "aicc":
        return f"https://aicharactercards.com/wp-json/pngapi/v1/image/{source.id}"
    if source.kind == "risu":
        return f"https://realm.risuai.net/api/v1/download/png-v3/{source.id}?non_commercial=true"
    if source.kind == "pygmalion":
        return f"https://server.pygmalion.chat/api/export/character/{source.id}/v2"
    return source.id


def chub_png_url(chub_id: str) -> str:
    """Fertige PNG-Karte einer Chub-Figur auf dem Bildserver (ohne Anmeldung)."""
    creator, project = chub_id.split("/", 1)
    return f"https://avatars.charhub.io/avatars/{quote(creator)}/{quote(project)}/chara_card_v2.png"


def http_get(url: str, headers: dict[str, str] | None = None) -> bytes:
    """GET mit Zeit- und Größenbegrenzung, nur http/https. CardError mit verständlichem Text bei Fehlern."""
    if urlparse(url).scheme not in ("http", "https"):
        raise CardError(f"Nur http/https: {url}")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "*/*", **(headers or {})})
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT) as response:  # noqa: S310 - Schema oben geprüft
            data = response.read(MAX_BYTES + 1)
    except urllib.error.HTTPError as exc:
        exc.close()
        raise CardError(f"Der Server meldet {exc.code} ({exc.reason}) für {url}") from None
    except (urllib.error.URLError, OSError) as exc:
        raise CardError(f"Laden fehlgeschlagen: {getattr(exc, 'reason', exc)}") from None
    if len(data) > MAX_BYTES:
        raise CardError("Die Datei ist größer als 25 MB.")
    return data


def make_fetch(chub_key: str = "") -> Fetch:
    """Abruf, der den Chub-Schlüssel (falls vorhanden) nur bei api.chub.ai mitschickt."""
    def fetch(url: str) -> bytes:
        host = (urlparse(url).hostname or "").lower()
        return http_get(url, {CHUB_KEY_HEADER: chub_key} if chub_key and host == CHUB_API_HOST else None)
    return fetch


def _json(data: bytes, what: str) -> dict:
    try:
        obj = json.loads(data.decode("utf-8-sig"))
    except (ValueError, UnicodeDecodeError):
        raise CardError(f"{what}: Antwort ist kein JSON.") from None
    if not isinstance(obj, dict):
        raise CardError(f"{what}: unerwartete Antwort.")
    return obj


def chub_card(metadata: dict, creator: str) -> dict:
    """Kartenfelder aus der Chub-Antwort (node.definition), Abbildung wie in SillyTavern."""
    node = metadata.get("node") if isinstance(metadata.get("node"), dict) else {}
    definition = node.get("definition") if isinstance(node.get("definition"), dict) else None
    if not definition:
        raise CardError("Chub: Die Antwort enthält keine Figur.")
    data = {
        "name": definition.get("name") or node.get("name"), "description": definition.get("personality"),
        "personality": definition.get("tavern_personality"), "scenario": definition.get("scenario"),
        "first_mes": definition.get("first_message"), "mes_example": definition.get("example_dialogs"),
        "creator_notes": definition.get("description"), "system_prompt": definition.get("system_prompt"),
        "post_history_instructions": definition.get("post_history_instructions"),
        "alternate_greetings": definition.get("alternate_greetings"), "tags": node.get("topics"), "creator": creator,
        "character_book": definition.get("embedded_lorebook"), "extensions": definition.get("extensions"),
    }
    return normalize_card({"spec": "chara_card_v2", "spec_version": "2.0", "data": {k: v for k, v in data.items() if v is not None}})


def fetch_card(url: str, fetch: Fetch = http_get) -> tuple[dict, bytes | None]:
    """Lädt die Karte hinter einer Adresse: (Kartenfelder, Bild oder None). Das Bild kann PNG, JPEG oder WebP sein."""
    source = resolve(url)
    if source.kind == "chub":
        try:
            return read_card(fetch(chub_png_url(source.id)))  # fertige Karte vom Bildserver
        except CardError:
            pass  # fehlt oder ohne Kartendaten: über die API
    try:
        first = fetch(download_url(source))
    except CardError as exc:
        if source.kind == "chub" and ("401" in str(exc) or "403" in str(exc)):
            raise CardError(f"{exc}\nChub gibt diese Figur ohne Anmeldung nicht heraus. Abhilfe: den eigenen Chub-API-Schlüssel unter „Zugangsdaten…“ "
                            "eintragen, oder auf chub.ai die Karte als PNG herunterladen und mit „Karte importieren…“ als Datei laden.") from None
        raise
    if source.kind == "chub":
        metadata = _json(first, "Chub")
        node = metadata.get("node") if isinstance(metadata.get("node"), dict) else {}
        return chub_card(metadata, source.id.split("/")[0]), _optional_image(node.get("max_res_url") or node.get("avatar_url"), fetch)
    if source.kind == "pygmalion":
        character = _json(first, "Pygmalion").get("character")
        if not isinstance(character, dict):
            raise CardError("Pygmalion: Die Antwort enthält keine Figur.")
        avatar = character.get("data", {}).get("avatar") if isinstance(character.get("data"), dict) else None
        return normalize_card(character), _optional_image(avatar, fetch)
    try:
        return read_card(first)
    except CardError:
        if source.kind == "direct" and first.lstrip()[:1] == b"<":
            raise CardError("Unter der Adresse liegt eine Webseite, keine Karte. Bitte den Link auf die PNG- oder JSON-Datei nehmen "
                            "(oder die Seite einer Figur bei Chub, aicharactercards.com, RisuRealm oder Pygmalion).") from None
        raise


@dataclass
class ChubHit:
    """Ein Suchtreffer bei Chub (Felder aus api.chub.ai/search, data.nodes)."""
    name: str
    full_path: str
    tagline: str
    avatar_url: str
    stars: int
    chats: int
    tokens: int
    nsfw: bool
    topics: list[str]

    @property
    def url(self) -> str:
        return f"https://chub.ai/characters/{self.full_path}"


NSFW_TOPICS = {"nsfw", "nsfl"}
CHUB_SORTS = {"download_count": "Beliebt", "star_count": "Sterne", "last_activity_at": "Neu"}


def chub_search_url(query: str, page: int = 1, nsfw: bool = False, sort: str = "download_count", first: int = 24) -> str:
    params = {"search": query.strip(), "first": first, "page": max(1, page), "sort": sort if sort in CHUB_SORTS else "download_count",
              "asc": "false", "nsfw": "true" if nsfw else "false", "nsfl": "false", "include_forks": "false"}
    return f"https://{CHUB_API_HOST}/search?" + urlencode(params)


def parse_chub_search(data: bytes, allow_nsfw: bool = False) -> tuple[list[ChubHit], int]:
    """Treffer und Gesamtzahl. Mit Inhaltsfilter (allow_nsfw=False) fallen zusätzlich Treffer mit NSFW-Bild oder -Schlagwort weg,
    denn nicht jeder Autor setzt das Kennzeichen, nach dem der Server filtert."""
    obj = _json(data, "Chub-Suche")
    block = obj.get("data") if isinstance(obj.get("data"), dict) else obj
    hits = []
    for node in block.get("nodes") or []:
        if not isinstance(node, dict) or not isinstance(node.get("fullPath"), str):
            continue
        topics = [str(t) for t in node.get("topics") or [] if isinstance(t, str)]
        nsfw = bool(node.get("nsfw_image")) or any(t.lower() in NSFW_TOPICS for t in topics)
        if nsfw and not allow_nsfw:
            continue
        hits.append(ChubHit(name=str(node.get("name") or node["fullPath"]), full_path=node["fullPath"], tagline=str(node.get("tagline") or ""),
                            avatar_url=str(node.get("avatar_url") or ""), stars=int(node.get("starCount") or 0), chats=int(node.get("nChats") or 0),
                            tokens=int(node.get("nTokens") or 0), nsfw=nsfw, topics=topics))
    count = block.get("count")
    return hits, int(count) if isinstance(count, int) else len(hits)


def chub_search(query: str, page: int = 1, allow_nsfw: bool = False, sort: str = "download_count", fetch: Fetch = http_get) -> tuple[list[ChubHit], int]:
    """Sucht Figuren bei Chub. Standard: Inhaltsfilter an (keine NSFW-Figuren)."""
    return parse_chub_search(fetch(chub_search_url(query, page, allow_nsfw, sort)), allow_nsfw)


def _optional_image(url, fetch: Fetch) -> bytes | None:
    """Bild der Figur; fehlt es oder lädt es nicht, gibt es eben keinen Avatar (die Figur selbst ist schon da)."""
    if not isinstance(url, str) or urlparse(url).scheme not in ("http", "https"):
        return None
    try:
        return fetch(url)
    except CardError:
        return None
