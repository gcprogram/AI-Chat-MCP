"""Charakterkarten (SillyTavern & Co.): lesen, auf Companions abbilden, als PNG exportieren. Gespiegelt in CharacterCardTest.kt."""
import base64
import io
import json
import re
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

from PIL import Image
from PIL.PngImagePlugin import PngInfo

from chat_app.character_card import (CardError, IMPROVE, SHORTEN, apply_optimized, card_extras, card_file_text, card_to_persona, card_tokens,
                                     normalize_card, optimize_messages, parse_optimized, persona_to_card, png_texts, read_card,
                                     too_long, write_png)
from chat_app.persona import Persona, fill_placeholders, load_persona, save_persona

V2 = {
    "spec": "chara_card_v2", "spec_version": "2.0",
    "data": {
        "name": "Seraphina", "description": "{{char}} is a forest guardian who protects {{user}}.\r\n",
        "personality": "kind, protective", "scenario": "{{user}} wakes up in her glade.",
        "first_mes": "*Seraphina smiles.* You're awake, {{user}}!",
        "mes_example": "<START>\n{{user}}: Who are you?\n{{char}}: I am Seraphina.\n<START>\n<USER>: Thanks.\n<BOT>: Always.",
        "creator_notes": "Best with long replies.", "system_prompt": "You are {{char}}.", "tags": ["fantasy", "sfw"],
        "creator": "someone", "character_version": "1.2", "alternate_greetings": ["Hello again."],
        "extensions": {"talkativeness": "0.5", "depth_prompt": {"prompt": "x", "depth": 4}},
        "character_book": {"entries": [{"keys": ["glade"], "content": "A quiet place."}]},
    },
}


def png_with(texts: dict[str, dict]) -> bytes:
    """PNG wie von SillyTavern: Textblöcke mit Base64-JSON (geschrieben von Pillow, nicht vom eigenen Code)."""
    info = PngInfo()
    for key, card in texts.items():
        info.add_text(key, base64.b64encode(json.dumps(card).encode()).decode())
    buffer = io.BytesIO()
    Image.new("RGB", (40, 60), (20, 120, 60)).save(buffer, "PNG", pnginfo=info)
    return buffer.getvalue()


class ReadCardTest(unittest.TestCase):
    def test_png_v2_and_v3_takes_precedence(self):
        data, image = read_card(png_with({"chara": V2}))
        self.assertEqual("Seraphina", data["name"])
        self.assertEqual("{{char}} is a forest guardian who protects {{user}}.", data["description"])  # CRLF/Leerraum weg
        self.assertIsNotNone(image)
        v3 = {**V2, "spec": "chara_card_v3", "spec_version": "3.0", "data": {**V2["data"], "name": "Seraphina V3"}}
        self.assertEqual("Seraphina V3", read_card(png_with({"chara": V2, "ccv3": v3}))[0]["name"])

    def test_json_variants(self):
        self.assertEqual("Seraphina", read_card(json.dumps(V2).encode())[0]["name"])
        v1 = read_card(json.dumps({"name": "Bob", "description": "A pirate.", "first_mes": "Ahoy!", "creatorcomment": "old"}).encode())[0]
        self.assertEqual(("Bob", "A pirate.", "Ahoy!", "old"), (v1["name"], v1["description"], v1["first_mes"], v1["creator_notes"]))
        pyg = read_card(json.dumps({"char_name": "Ann", "char_persona": "Nice.", "char_greeting": "Hi", "world_scenario": "Cafe",
                                    "example_dialogue": "You: hi"}).encode())[0]
        self.assertEqual(("Ann", "Nice.", "Hi", "Cafe", "You: hi"), tuple(pyg[k] for k in ("name", "description", "first_mes", "scenario", "mes_example")))
        self.assertEqual("Top", normalize_card({"spec": "chara_card_v2", "name": "x", "description": "Top", "data": {"name": "x"}})["description"])

    def test_bad_files(self):
        for bad in (b"not a card", png_with({}), json.dumps({"foo": 1}).encode(), json.dumps({"name": ""}).encode()):
            with self.subTest(bad=bad[:20]), self.assertRaises(CardError):
                read_card(bad)


class MappingTest(unittest.TestCase):
    def test_card_to_persona_keeps_placeholders_and_extras(self):
        persona = card_to_persona(normalize_card(V2), avatar_data="AAAA", language="Deutsch")
        self.assertEqual(("Seraphina", "kind, protective", "Deutsch", "AAAA", []), (persona.name, persona.personality, persona.language,
                                                                                   persona.avatar_data, persona.tools))
        self.assertIn("{{user}}", persona.greeting)
        self.assertEqual({"creator_notes", "system_prompt", "tags", "creator", "character_version", "alternate_greetings", "extensions",
                          "character_book"}, set(persona.card))

    def test_prompt_fills_placeholders_and_lists_examples(self):
        persona = card_to_persona(normalize_card(V2))
        prompt = persona.system_prompt("Tom")
        self.assertTrue(prompt.startswith("Du bist Seraphina. Seraphina is a forest guardian who protects Tom.\n"
                                          "Dein Wesen: kind, protective\nAusgangslage: Tom wakes up in her glade.\n\n"
                                          "Beispiele für deinen Ton (nicht wörtlich wiederholen):\n"
                                          "Tom: Who are you?\nSeraphina: I am Seraphina.\nTom: Thanks.\nSeraphina: Always.\n\nRollenregeln:"))
        self.assertIn("\"*Seraphina smiles.* You're awake, Tom!\"", prompt)
        self.assertNotIn("{{", prompt)
        self.assertNotIn("You are {{char}}", prompt)  # eigener System-Prompt der Karte wird nicht benutzt
        self.assertEqual("Mia mag Tom.", fill_placeholders("{{Char}} mag {{ user }}.", "Mia", "Tom"))
        plain = Persona(name="Mia", description="Du bist nett.").system_prompt("Tom")
        self.assertTrue(plain.startswith("Du bist Mia. Du bist nett.\n\nRollenregeln:"))  # eigene Companions unverändert

    def test_intro_not_doubled_when_description_names_the_character(self):
        nyx = Persona(name="Nyx", description="Du bist {{char}}, eine Eule.", greeting="Hallo {{user}}!").system_prompt("Tom")
        self.assertTrue(nyx.startswith("Du bist Nyx, eine Eule.\n"))
        self.assertIn("deiner Begrüßung begonnen: \"Hallo Tom!\"", nyx)
        self.assertTrue(Persona(name="Mia", description="I am {{char}}, a cat.").system_prompt("Tom").startswith("I am Mia, a cat.\n"))
        self.assertTrue(Persona(name="Mia", description="Ich bin Miami-Fan.").system_prompt("Tom").startswith("Du bist Mia. Ich bin Miami-Fan.\n"))
        self.assertTrue(Persona(name="Mia", description="I am a cat.").system_prompt("Tom").startswith("Du bist Mia. I am a cat.\n"))

    def test_shipped_companions_use_placeholders(self):
        for path in sorted((Path(__file__).resolve().parent.parent / "companions").glob("*.char")):
            persona = load_persona(path.stem, path.parent)
            with self.subTest(path.name):
                self.assertIn("{{char}}", persona.description)
                self.assertNotRegex(persona.description + persona.greeting, rf"\b{re.escape(persona.name)}\b")  # Name nur als Platzhalter
                prompt = persona.system_prompt("Tom")
                self.assertNotIn("{{", prompt)
                self.assertEqual(1, len(re.findall(rf"\b{re.escape(persona.name)}\b", prompt.split("\n")[0])))

    def test_png_export_round_trip(self):
        persona = card_to_persona(normalize_card(V2), language="English")
        persona.rules = ["Never break character."]
        source = png_with({"chara": {"spec": "chara_card_v2", "data": {"name": "Old"}}})
        exported = write_png(source, persona_to_card(persona))
        texts = png_texts(exported)
        self.assertEqual({"chara", "ccv3"}, set(texts))  # alte Karte ersetzt, beide Fassungen geschrieben
        v2 = json.loads(base64.b64decode(texts["chara"]))
        self.assertEqual(("chara_card_v2", "Seraphina", "Seraphina"), (v2["spec"], v2["data"]["name"], v2["name"]))
        self.assertEqual("chara_card_v3", json.loads(base64.b64decode(texts["ccv3"]))["spec"])
        self.assertEqual({"rules": ["Never break character."], "language": "English"}, v2["data"]["extensions"]["ai_chat_mcp"])
        with Image.open(io.BytesIO(exported)) as img:
            img.load()  # noch ein gültiges PNG
            self.assertEqual((40, 60), img.size)
        back = card_to_persona(read_card(exported)[0])
        for field in ("name", "description", "personality", "scenario", "greeting", "examples", "rules", "language"):
            self.assertEqual(getattr(persona, field), getattr(back, field), field)
        self.assertEqual(persona.card, back.card)  # eigener Erweiterungsblock wird beim Import wieder entfernt

    def test_own_block_keeps_everything_but_tools_only_on_request(self):
        full = Persona(name="Mia", description="d", greeting="g", rules=["r"], voice="v1", voice_male="m", voice_female="f", gender="female", tools=["clock", "mail"],
                       approved_tools=["clock"], tool_choices={"keys": ["OK"]}, tool_mode="native", daily_update=True, nudge_hours=48,
                       avatar_data="QUJD")
        text = card_file_text(full)
        self.assertGreater(text.index('"avatar_data"'), text.index('"nudge_hours"'))  # das Bild steht am Ende, der Rest bleibt lesbar
        data, image = read_card(text.encode("utf-8"))
        self.assertIsNone(image)
        read = card_to_persona(data)
        self.assertEqual(("v1", "female", "QUJD", ["r"]), (read.voice, read.gender, read.avatar_data, read.rules))
        self.assertEqual(([], [], False, 0), (read.tools, read.approved_tools, read.daily_update, read.nudge_hours))
        extras = card_extras(data)
        self.assertEqual(full, replace(read, **extras, card={}))
        self.assertNotIn("avatar_data", persona_to_card(full)["data"]["extensions"]["ai_chat_mcp"])  # in der PNG ist das Bild das Bild

    def test_extras_of_foreign_cards(self):
        self.assertEqual({}, card_extras({"extensions": {"ai_chat_mcp": {"rules": []}}}))
        self.assertEqual({}, card_extras({"extensions": "x"}))
        odd = card_extras({"extensions": {"ai_chat_mcp": {"tools": ["a"], "approved_tools": ["a", "b"], "nudge_hours": True, "tool_mode": "?"}}})
        self.assertEqual((["a"], 0, "marker"), (odd["approved_tools"], odd["nudge_hours"], odd["tool_mode"]))

    def test_persona_file_round_trip_and_compact_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            persona = card_to_persona(normalize_card(V2))
            persona.id = "seraphina"
            save_persona(persona, Path(tmp))
            loaded = load_persona("seraphina", Path(tmp))
            self.assertEqual((persona.examples, persona.card), (loaded.examples, loaded.card))
            save_persona(Persona(name="Mia", id="mia"), Path(tmp))
            text = (Path(tmp) / "mia.char").read_text(encoding="utf-8")
            for key in ("personality", "scenario", "examples", "card"):
                self.assertNotIn(f'"{key}"', text)


class LengthAndOptimizeTest(unittest.TestCase):
    def test_tokens_and_too_long(self):
        persona = Persona(name="X", description="a" * 3000, greeting="b" * 300)
        self.assertEqual(1100, card_tokens(persona))
        self.assertFalse(too_long(persona, 8192))
        self.assertTrue(too_long(Persona(name="X", description="a" * 6000), 8192))

    def test_prompt_and_parse(self):
        persona = card_to_persona(normalize_card(V2))
        messages = optimize_messages(persona, SHORTEN)
        self.assertEqual(["system", "user"], [m["role"] for m in messages])
        self.assertIn("at most 150 words", messages[1]["content"])
        self.assertIn("Language of the result: Deutsch", messages[1]["content"])
        self.assertIn("Personality: kind, protective", messages[1]["content"])
        self.assertIn("about {{char}} in third person", messages[1]["content"])
        self.assertIn("at most 120 words", optimize_messages(persona, IMPROVE)[1]["content"])
        answer = "<think>hm</think>**DESCRIPTION:** {{char}} hütet den Wald.\nGREETING:\nDu bist wach, {{user}}!\nEXAMPLES:\n"
        self.assertEqual({"description": "{{char}} hütet den Wald.", "greeting": "Du bist wach, {{user}}!", "examples": ""}, parse_optimized(answer))
        self.assertEqual({"description": "Nur Text."}, parse_optimized("Nur Text."))
        self.assertEqual({}, parse_optimized("  "))
        changed = apply_optimized(persona, parse_optimized(answer))
        self.assertEqual(("{{char}} hütet den Wald.", "", "", "Du bist wach, {{user}}!", ""),
                         (changed.description, changed.personality, changed.scenario, changed.greeting, changed.examples))
        kept = apply_optimized(persona, {"description": "Neu."})
        self.assertEqual((persona.greeting, persona.examples), (kept.greeting, kept.examples))
        self.assertIs(persona, apply_optimized(persona, {}))


if __name__ == "__main__":
    unittest.main()
