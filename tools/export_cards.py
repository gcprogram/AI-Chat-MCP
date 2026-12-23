"""Schreibt Companions als Charakterkarten (Format wie Chub/SillyTavern): je Figur `<Name>.png` (Bild und Figur) und `<Name>.aichar`
(dieselbe Karte als lesbares JSON). Was nur diese App kennt (Werkzeuge, Regeln, Stimme …), steht mit in der Karte.

Aufruf:
    set PYTHONPATH=. && python tools/export_cards.py                    # alle Companions mit eingebettetem Bild nach companions/karten
    set PYTHONPATH=. && python tools/export_cards.py Mia Nyx            # nur diese (Kennung = Dateiname ohne .char)
    ... --out <Ordner>
"""
from __future__ import annotations

import argparse
import base64
import io
import re
import sys
from pathlib import Path

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from chat_app.character_card import card_file_text, persona_to_card, write_png  # noqa: E402
from chat_app.persona import PERSONAS_DIR, list_personas, load_persona  # noqa: E402


def export(ids: list[str], out: Path, directory: Path = PERSONAS_DIR) -> list[Path]:
    """Ohne Bild gibt es keine Karte: ein leeres Rechteck würde beim Import zum Avatar."""
    out.mkdir(parents=True, exist_ok=True)
    written = []
    for persona_id in ids:
        persona = load_persona(persona_id, directory)
        if not persona.avatar_data:
            continue
        with Image.open(io.BytesIO(base64.b64decode(persona.avatar_data))) as image:
            buffer = io.BytesIO()
            image.convert("RGB").save(buffer, "PNG", optimize=True)
        base = re.sub(r'[\\/:*?"<>|]+', " ", persona.name).strip()
        png, text = out / f"{base}.png", out / f"{base}.aichar"
        png.write_bytes(write_png(buffer.getvalue(), persona_to_card(persona)))
        text.write_text(card_file_text(persona), encoding="utf-8", newline="\n")
        written += [png, text]
    return written


def main() -> None:
    parser = argparse.ArgumentParser(description="Companions als Charakterkarten exportieren")
    parser.add_argument("ids", nargs="*", help="Kennungen (Standard: alle)")
    parser.add_argument("--out", type=Path, default=PERSONAS_DIR / "karten")
    args = parser.parse_args()
    unknown = [i for i in args.ids if i not in list_personas()]
    if unknown:
        parser.error("Unbekannt: " + ", ".join(unknown))
    for path in export(args.ids or list_personas(), args.out):
        print(f"{path.name} ({path.stat().st_size // 1024} KB)")


if __name__ == "__main__":
    main()
