"""Karten der mitgelieferten Companions: Werkzeug `tools/export_cards.py` und Gleichstand mit den `.char`-Dateien."""
import json
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

from chat_app.character_card import card_extras, card_to_persona, read_card
from chat_app.persona import PERSONAS_DIR, list_personas, load_persona
from tools.export_cards import export

CARDS = PERSONAS_DIR / "karten"


class ExportCardsTest(unittest.TestCase):
    def test_pair_can_be_read_back(self):
        with tempfile.TemporaryDirectory() as folder:
            png, text = export(["Thorsten"], Path(folder))
            self.assertEqual(("Thorsten.png", "Thorsten.aichar"), (png.name, text.name))
            original = load_persona("Thorsten")
            for path in (png, text):
                data, _ = read_card(path.read_bytes())
                back = replace(card_to_persona(data), **card_extras(data))
                for field in ("name", "description", "personality", "scenario", "greeting", "examples", "tools", "approved_tools", "voice", "voice_male"):
                    self.assertEqual(getattr(original, field), getattr(back, field), field)

    def test_no_card_without_picture(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual([], export(["companion"], Path(folder)))

    def test_shipped_cards_match_the_companions(self):
        """Wer eine .char ändert, muss die Karte neu schreiben (python tools/export_cards.py)."""
        by_name = {p.name: p for p in map(load_persona, list_personas())}
        files = sorted(CARDS.glob("*.aichar"))
        self.assertTrue(files)
        for path in files:
            with tempfile.TemporaryDirectory() as folder:
                persona = by_name[json.loads(path.read_text(encoding="utf-8"))["data"]["name"]]
                _, fresh = export([persona.id], Path(folder))
                self.assertEqual(fresh.read_text(encoding="utf-8"), path.read_text(encoding="utf-8"), path.name)
            self.assertTrue(path.with_suffix(".png").exists())
