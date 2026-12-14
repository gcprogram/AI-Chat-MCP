"""Baut die Standardliste `sentences_standard_de.txt` (drei Stufen) aus den einzelnen Satzlisten.

    python make_standard.py --stage3 sentences_auswahl.txt

Stufe 1 = `sentences_de.txt` (Grundlaute, alle Laute des Deutschen in Alltagssätzen), Stufe 2 = `sentences_artikulation.txt` (seltene
Lautverbindungen; die Gruppen werden reihum gemischt, damit man nicht zwanzig R-Sätze hintereinander spricht), Stufe 3 = eine Auswahl von
`pick_sentences.py` (viele weitere Beispiele, gemessen an Stufe 1 und 2). Das Stimmen-Studio und `record.py --stage` lesen die Stufen.
"""
import argparse
from pathlib import Path

import voicelib as v

HERE = Path(__file__).resolve().parent

HEADER = """\
# Standard-Satzliste für eine eigene deutsche Stimme. Eine Zeile = ein Satz. Zeilen mit # sind Erklärungen und werden nie aufgenommen.
# Erzeugt mit tools/voice/make_standard.py; Änderungen in den Quelllisten machen und neu erzeugen.
# In dieser Reihenfolge aufnehmen. Zusammen etwa {total} Sätze, grob {minutes} Minuten Aufnahme.
# Lies natürlich, in normalem Tempo, mit der Betonung, die die Stimme später haben soll. Lieber an mehreren Tagen je 20 Minuten.
"""

STAGES = [
    ("Stufe 1: Grundlaute", "Alltagssätze, die alle Laute des Deutschen enthalten. Ergibt etwa 7 Minuten, für ein erstes Training zu wenig."),
    ("Stufe 2: Seltene Laute", "Selbst geschriebene Übungssätze für Lautverbindungen, die ein Modell sonst schwach lernt (dr, schr, ach/ich, "
     "vokalisiertes R, Vokallänge, Umlaute, Auslautverhärtung, Satzmelodie). Die Gruppen sind gemischt."),
    ("Stufe 3: Vertiefung", "Viele weitere Beispiele: Sätze aus Mozilla Common Voice (CC0, gemeinfrei), ausgewählt mit pick_sentences.py nach "
     "Lautpaaren und -dreiern, die Stufe 1 und 2 noch fehlen oder selten haben. Die ersten bringen am meisten."),
]


def groups(path: Path) -> list[list[str]]:
    """Sätze einer Liste, nach den Gruppen „# --- … ---“ getrennt."""
    result: list[list[str]] = [[]]
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line.startswith("# ---"):
            result.append([])
        elif line and not line.startswith("#"):
            result[-1].append(line)
    return [g for g in result if g]


def interleave(parts: list[list[str]]) -> list[str]:
    """Reihum aus jeder Gruppe einen Satz: A1 B1 C1 A2 B2 …"""
    out: list[str] = []
    for i in range(max(map(len, parts), default=0)):
        out += [p[i] for p in parts if i < len(p)]
    return out


def build(stage1: list[str], stage2: list[str], stage3: list[str]) -> str:
    seen: set[str] = set()
    stages = []
    for sentences in (stage1, stage2, stage3):
        fresh = [s for s in sentences if s not in seen]
        seen.update(fresh)
        stages.append(fresh)
    total = sum(map(len, stages))
    lines = [HEADER.format(total=total, minutes=round(total * 3.6 / 60 / 5) * 5)]
    for (title, note), sentences in zip(STAGES, stages):
        lines += [f"## {title}", f"# {note}", *sentences, ""]
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--stage3", required=True, help="Ausgabe von pick_sentences.py (Kandidaten gegen Stufe 1 und 2 gewählt)")
    parser.add_argument("--out", default=str(HERE / "sentences_standard_de.txt"))
    args = parser.parse_args()
    text = build(v.load_sentences(HERE / "sentences_de.txt"), interleave(groups(HERE / "sentences_artikulation.txt")),
                 v.load_sentences(args.stage3))
    Path(args.out).write_text(text, encoding="utf-8", newline="\n")
    print(f"{args.out}: " + ", ".join(f"{t} {len(s)}" for t, s in v.load_sections(args.out)))


if __name__ == "__main__":
    main()
