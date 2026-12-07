"""Charakterkarten per Adresse laden (Gegenstück: core/CardSources.kt). Abläufe wie in SillyTavern (src/endpoints/content-manager.js).

Unterstützt: Chub (chub.ai, characterhub.org), aicharactercards.com, RisuRealm, Pygmalion und direkte Links auf eine PNG- oder JSON-Karte.
JanitorAI fehlt bewusst: Der Download dort läuft über eine Cloudflare-geschützte POST-Schnittstelle von Dritten (jannyai.com).
Geladen wird nur über http/https, mit Zeit- und Größenbegrenzung; Zugangsdaten braucht keiner dieser Abläufe.
"""
from __future__ import annotations

import json
import re
import urllib.error
import urllib.request
from dataclasses import dataclass
from typing import Callable
from urllib.parse import quote, urlparse

from .character_card import CardError, normalize_card, read_card

TIMEOUT = 20
MAX_BYTES = 25 * 1024 * 1024
USER_AGENT = "AI-Chat-MCP"  # allgemeiner Name, keine Kontaktdaten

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


def http_get(url: str) -> bytes:
    """GET mit Zeit- und Größenbegrenzung, nur http/https. CardError mit verständlichem Text bei Fehlern."""
    if urlparse(url).scheme not in ("http", "https"):
        raise CardError(f"Nur http/https: {url}")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "*/*"})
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
    try:
        first = fetch(download_url(source))
    except CardError as exc:
        if source.kind == "chub" and ("401" in str(exc) or "403" in str(exc)):
            raise CardError(f"{exc}\nChub gibt diese Figur ohne Anmeldung nicht heraus. Ausweg: auf chub.ai die Karte als PNG herunterladen "
                            "und mit „Karte importieren…“ als Datei laden.") from None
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


def _optional_image(url, fetch: Fetch) -> bytes | None:
    """Bild der Figur; fehlt es oder lädt es nicht, gibt es eben keinen Avatar (die Figur selbst ist schon da)."""
    if not isinstance(url, str) or urlparse(url).scheme not in ("http", "https"):
        return None
    try:
        return fetch(url)
    except CardError:
        return None
