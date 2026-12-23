"""Charakterkarten von SillyTavern, Chub, aicharactercards.com, RisuRealm usw. lesen und schreiben (Gegenstück: core/CharacterCard.kt).

Eine Karte ist meist ein PNG: das Bild der Figur plus ein Textblock "chara" (Version 2) und/oder "ccv3" (Version 3), darin JSON in Base64.
Ohne Bild gibt es dieselben Daten als JSON-Datei (V1 flach, V2/V3 mit "data", Pygmalion mit "char_name").

Abbildung auf den Companion: description, personality, scenario, first_mes (Begrüßung) und mes_example (Beispiele) bekommen eigene Felder;
alles andere (Autor, Schlagwörter, eigener System-Prompt, Lorebook, …) bleibt unverändert in Persona.card und geht beim Export wieder mit.
Den System-Prompt der Karte benutzt die App nicht: Ihr eigener Prompt hält Rollen, Du/Ich und Werkzeuge zusammen. Was nur diese App kennt
(Regeln, Sprache, Stimme, Geschlecht, Werkzeuge, …), steht beim Export unter data.extensions.ai_chat_mcp: SillyTavern und die Portale lassen
fremde Einträge dort stehen und beachten sie nicht. Ein Re-Import stellt damit den ganzen Companion wieder her; Werkzeuge gelten erst nach
Rückfrage (card_extras), denn eine Karte kann von irgendwem stammen.
"""
from __future__ import annotations

import base64
import json
import re
import struct
import zlib

from .persona import Persona, example_text

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
EXTENSION_KEY = "ai_chat_mcp"
MAX_NUDGE_HOURS = 24 * 60
# Felder, die der Companion selbst hält (alles andere landet in Persona.card)
MAPPED = ("name", "description", "personality", "scenario", "first_mes", "mes_example")
V2_DEFAULTS = {"creator_notes": "", "system_prompt": "", "post_history_instructions": "", "alternate_greetings": [], "tags": [],
               "creator": "", "character_version": "", "extensions": {}}
CHARS_PER_TOKEN = 3.0  # wie ContextManager (konservativ für Deutsch/Englisch)


class CardError(Exception):
    """Datei ist keine lesbare Charakterkarte (Text für den Nutzer)."""


# --- PNG ---------------------------------------------------------------------------------------------

def _chunks(png: bytes):
    if not png.startswith(PNG_SIGNATURE):
        raise CardError("Keine PNG-Datei.")
    pos = len(PNG_SIGNATURE)
    while pos + 8 <= len(png):
        length, kind = struct.unpack(">I4s", png[pos:pos + 8])
        data = png[pos + 8:pos + 8 + length]
        yield kind.decode("latin-1"), data, pos, pos + 12 + length
        pos += 12 + length
        if kind == b"IEND":
            break


def png_texts(png: bytes) -> dict[str, str]:
    """Textblöcke eines PNG (tEXt, zTXt, iTXt) als {Schlüssel klein: Text}."""
    texts: dict[str, str] = {}
    for kind, data, _start, _end in _chunks(png):
        try:
            if kind == "tEXt":
                key, _, value = data.partition(b"\x00")
                texts[key.decode("latin-1").lower()] = value.decode("latin-1")
            elif kind == "zTXt":
                key, _, rest = data.partition(b"\x00")
                texts[key.decode("latin-1").lower()] = zlib.decompress(rest[1:]).decode("latin-1")
            elif kind == "iTXt":
                key, _, rest = data.partition(b"\x00")
                compressed, rest = rest[0], rest[2:]
                _lang, _, rest = rest.partition(b"\x00")
                _translated, _, value = rest.partition(b"\x00")
                texts[key.decode("latin-1").lower()] = (zlib.decompress(value) if compressed else value).decode("utf-8")
        except (zlib.error, UnicodeDecodeError, IndexError):
            continue
    return texts


def _chunk(kind: bytes, data: bytes) -> bytes:
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)


def write_png(png: bytes, card: dict) -> bytes:
    """Schreibt die Karte in ein PNG wie SillyTavern: "chara" (V2) und "ccv3" (V3), alte Kartenblöcke werden ersetzt."""
    out = bytearray(PNG_SIGNATURE)
    for kind, data, start, end in _chunks(png):
        if kind == "tEXt" and data.partition(b"\x00")[0].decode("latin-1").lower() in ("chara", "ccv3"):
            continue
        if kind == "IEND":
            v2 = json.dumps(card, ensure_ascii=False)
            v3 = json.dumps({**card, "spec": "chara_card_v3", "spec_version": "3.0"}, ensure_ascii=False)
            out += _chunk(b"tEXt", b"chara\x00" + base64.b64encode(v2.encode("utf-8")))
            out += _chunk(b"tEXt", b"ccv3\x00" + base64.b64encode(v3.encode("utf-8")))
        out += png[start:end]
    return bytes(out)


# --- Karte lesen ---------------------------------------------------------------------------------------

def _decode_base64_json(text: str) -> dict:
    try:
        return json.loads(base64.b64decode(text).decode("utf-8"))
    except (ValueError, UnicodeDecodeError) as exc:
        raise CardError(f"Die Kartendaten im Bild sind beschädigt ({exc}).") from None


def read_card(data: bytes) -> tuple[dict, bytes | None]:
    """Karte aus PNG- oder JSON-Bytes: (Felder wie in V2 "data", PNG-Bild oder None)."""
    if data.startswith(PNG_SIGNATURE):
        texts = png_texts(data)
        raw = texts.get("ccv3") or texts.get("chara")
        if raw is None:
            raise CardError("Das Bild enthält keine Charakterdaten (kein Textblock chara/ccv3).")
        return normalize_card(_decode_base64_json(raw)), data
    try:
        obj = json.loads(data.decode("utf-8-sig"))
    except (ValueError, UnicodeDecodeError):
        raise CardError("Weder PNG-Karte noch JSON.") from None
    return normalize_card(obj), None


def _text(value) -> str:
    return value.replace("\r\n", "\n").strip() if isinstance(value, str) else ""


def normalize_card(obj) -> dict:
    """V3, V2 (Felder unter "data"), V1 (flach) und Pygmalion (char_name …) auf die Felder von V2 bringen."""
    if not isinstance(obj, dict):
        raise CardError("Keine Charakterkarte.")
    if isinstance(obj.get("data"), dict) and (str(obj.get("spec", "")).startswith("chara_card") or "name" in obj["data"]):
        data = dict(obj["data"])
        for key in MAPPED:  # manche Werkzeuge füllen nur die alten Felder oben
            if not _text(data.get(key)) and _text(obj.get(key)):
                data[key] = obj[key]
    elif "char_name" in obj:
        data = {"name": obj.get("char_name"), "description": obj.get("char_persona"), "scenario": obj.get("world_scenario"),
                "first_mes": obj.get("char_greeting"), "mes_example": obj.get("example_dialogue")}
    elif "name" in obj:
        data = {k: v for k, v in obj.items() if k not in ("spec", "spec_version", "create_date", "avatar", "chat")}
        if obj.get("creatorcomment") and not obj.get("creator_notes"):
            data["creator_notes"] = data.pop("creatorcomment")
    else:
        raise CardError("Keine Charakterkarte (kein Name).")
    for key in MAPPED:
        data[key] = _text(data.get(key))
    if not data["name"]:
        raise CardError("Die Karte hat keinen Namen.")
    return data


def card_to_persona(data: dict, avatar_data: str = "", language: str = "Deutsch") -> Persona:
    """Companion aus den Kartenfeldern. Platzhalter ({{char}}, {{user}}) bleiben stehen und werden erst im Prompt ersetzt."""
    extras = {k: v for k, v in data.items() if k not in MAPPED and v not in ("", [], {}, None)}
    own = extras.get("extensions", {}).get(EXTENSION_KEY, {}) if isinstance(extras.get("extensions"), dict) else {}
    if own:  # von dieser App exportiert: Regeln und Sprache zurückholen, der Block selbst gehört nicht in die Karte
        extensions = {k: v for k, v in extras["extensions"].items() if k != EXTENSION_KEY}
        extras = {k: v for k, v in extras.items() if k != "extensions"} | ({"extensions": extensions} if extensions else {})
    rules = [str(r) for r in own.get("rules", []) if str(r).strip()] if isinstance(own.get("rules"), list) else []
    return Persona(
        name=data["name"], description=data["description"], personality=data["personality"], scenario=data["scenario"],
        greeting=data["first_mes"], examples=data["mes_example"], rules=rules,
        language=str(own.get("language") or language), avatar_data=avatar_data or _text(own.get("avatar_data")), card=extras,
        voice=_text(own.get("voice")), voice_male=_text(own.get("voice_male")), voice_female=_text(own.get("voice_female")),
        gender=_text(own.get("gender")) if own.get("gender") in ("female", "male") else "")


def _strings(value) -> list[str]:
    return [str(v) for v in value if str(v).strip()] if isinstance(value, list) else []


def card_extras(data: dict) -> dict:
    """Werkzeuge und selbsttätiges Verhalten aus einer Karte dieser App (Felder von Persona); leer, wenn sie nichts davon mitbringt."""
    extensions = data.get("extensions")
    own = extensions.get(EXTENSION_KEY) if isinstance(extensions, dict) else None
    if not isinstance(own, dict):
        return {}
    tools = _strings(own.get("tools"))
    choices = own.get("tool_choices") if isinstance(own.get("tool_choices"), dict) else {}
    nudge = own.get("nudge_hours")
    extras = {
        "tools": tools, "approved_tools": [t for t in _strings(own.get("approved_tools")) if t in tools],
        "tool_choices": {str(k): _strings(v) for k, v in choices.items() if _strings(v)},
        "tool_mode": "native" if own.get("tool_mode") == "native" else "marker", "daily_update": own.get("daily_update") is True,
        "nudge_hours": min(max(nudge, 0), MAX_NUDGE_HOURS) if isinstance(nudge, int) and not isinstance(nudge, bool) else 0}
    return extras if tools or extras["daily_update"] or extras["nudge_hours"] else {}


def _own_fields(persona: Persona, with_avatar: bool) -> dict:
    """Die Felder, die nur diese App kennt; leere fehlen, damit die Karte lesbar bleibt."""
    fields = {"rules": list(persona.rules), "language": persona.language}
    for key in ("voice", "voice_male", "voice_female", "gender", "tools", "approved_tools", "tool_choices"):
        if getattr(persona, key):
            fields[key] = getattr(persona, key)
    if persona.tool_mode != "marker":
        fields["tool_mode"] = persona.tool_mode
    if persona.daily_update:
        fields["daily_update"] = True
    if persona.nudge_hours > 0:
        fields["nudge_hours"] = persona.nudge_hours
    if with_avatar and persona.avatar_data:
        fields["avatar_data"] = persona.avatar_data
    return fields


def card_file_text(persona: Persona) -> str:
    """Die lesbare Export-Datei (.aichar): dieselbe Karte als eingerücktes JSON, das Bild ganz am Ende."""
    return json.dumps(persona_to_card(persona, with_avatar=True), ensure_ascii=False, indent=4) + "\n"


def persona_to_card(persona: Persona, with_avatar: bool = False) -> dict:
    """Karte im Format V2 (wie SillyTavern sie schreibt, mit den alten Feldern zusätzlich oben)."""
    data = {**V2_DEFAULTS, **persona.card}
    data.update(name=persona.name, description=persona.description, personality=persona.personality, scenario=persona.scenario,
                first_mes=persona.greeting, mes_example=persona.examples)
    extensions = dict(data.get("extensions") or {}) if isinstance(data.get("extensions"), dict) else {}
    extensions.pop(EXTENSION_KEY, None)
    extensions[EXTENSION_KEY] = _own_fields(persona, with_avatar)
    data.pop("extensions", None)  # ans Ende: dort steht in der .aichar-Datei das Bild
    data["extensions"] = extensions
    return {"spec": "chara_card_v2", "spec_version": "2.0", **{k: data[k] for k in MAPPED}, "data": data}


# --- Länge und Optimierung -------------------------------------------------------------------------------

def card_chars(persona: Persona) -> int:
    return sum(len(t) for t in (persona.description, persona.personality, persona.scenario, persona.examples, persona.greeting))


def card_tokens(persona: Persona) -> int:
    """Geschätzte Token, die Beschreibung, Wesen, Ausgangslage, Beispiele und Begrüßung im System-Prompt kosten."""
    return int(card_chars(persona) / CHARS_PER_TOKEN)


def too_long(persona: Persona, context_tokens: int) -> bool:
    """Mehr als ein Fünftel des Kontexts nur für die Figur: dann bleibt für Regeln, Werkzeuge und Verlauf zu wenig."""
    return card_tokens(persona) > context_tokens // 5


SHORTEN, IMPROVE = "shorten", "improve"


def optimize_messages(persona: Persona, mode: str = SHORTEN) -> list[dict]:
    """Anfrage an das Chat-Modell: die Figur für ein kleines Modell umschreiben (kürzen bzw. verbessern). Antwort in drei Abschnitten."""
    words = 150 if mode == SHORTEN else max(120, min(300, len(" ".join(
        (persona.description, persona.personality, persona.scenario)).split())))
    goal = ("Make it much shorter." if mode == SHORTEN else
            "Make it clearer and easier to play for a small model; do not make it longer than needed and do not invent new facts.")
    source = [f"Name: {persona.name}", f"Description: {persona.description}"]
    if persona.personality:
        source.append(f"Personality: {persona.personality}")
    if persona.scenario:
        source.append(f"Scenario: {persona.scenario}")
    source.append(f"Greeting: {persona.greeting}")
    if persona.examples:
        source.append(f"Examples:\n{example_text(persona.examples)}")
    instructions = (
        f"Rewrite this character for a chat companion that runs on a small local model (about 4B parameters, 8k context). {goal}\n"
        "- Keep: name, appearance, personality, way of speaking, background, relationship to {{user}}, important facts.\n"
        "- Remove: notes to the reader, out-of-character text, formatting or token instructions, warnings, links, repetitions.\n"
        f"- DESCRIPTION: plain sentences about {{{{char}}}} in third person, personality and scenario merged in, at most {words} words.\n"
        "- GREETING: the first message of {{char}} to {{user}}, at most 60 words, in the character's own voice.\n"
        "- EXAMPLES: at most 2 short exchanges, each line starting with \"{{user}}:\" or \"{{char}}:\" (empty if there were none).\n"
        "- Write {{char}} and {{user}} exactly like this, never other names for them.\n"
        f"- Language of the result: {persona.language}.\n"
        "Answer exactly in this form and nothing else:\nDESCRIPTION:\n...\nGREETING:\n...\nEXAMPLES:\n...\n\n"
        "Character:\n" + "\n".join(source))
    return [{"role": "system", "content": "You edit character cards for role-play chat apps. You follow the requested format exactly."},
            {"role": "user", "content": instructions}]


_SECTION = re.compile(r"^\s*\**\s*(DESCRIPTION|GREETING|EXAMPLES)\s*\**\s*:\s*\**", re.I | re.M)


def parse_optimized(text: str) -> dict[str, str]:
    """Antwort des Modells -> {"description", "greeting", "examples"}; ohne Abschnittsmarken ist alles die Beschreibung.
    Fehlt ein Abschnitt, fehlt der Schlüssel (das Feld bleibt dann, wie es war)."""
    text = re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()
    marks = list(_SECTION.finditer(text))
    if not marks:
        return {"description": text} if text else {}
    result = {}
    for i, mark in enumerate(marks):
        end = marks[i + 1].start() if i + 1 < len(marks) else len(text)
        value = text[mark.end():end].strip().strip("`").strip()
        result[mark.group(1).lower()] = value
    return {k: v for k, v in result.items() if v or k == "examples"}


def apply_optimized(persona: Persona, result: dict[str, str]) -> Persona:
    """Übernimmt das Ergebnis: neue Beschreibung (Wesen und Ausgangslage sind darin aufgegangen), Begrüßung und Beispiele, falls geliefert."""
    from dataclasses import replace
    if not result.get("description"):
        return persona
    return replace(persona, description=result["description"], personality="", scenario="",
                   greeting=result.get("greeting", persona.greeting),
                   examples=result["examples"] if "examples" in result else persona.examples)
