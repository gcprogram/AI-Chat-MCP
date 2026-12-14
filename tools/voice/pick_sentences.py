#!/usr/bin/env python3
"""Wählt Sätze zum Aufnehmen, die dem Modell am meisten Neues beibringen (Lautkombinationen, die noch fehlen oder selten sind).

    python pick_sentences.py --espeak <espeak-ng-data> --recorded meine-stimme/metadata.csv \\
        --candidates corpus/sentence-collector.txt corpus/jf99.txt --count 300 --out sentences_auswahl.txt

Warum: Ein Sprachmodell lernt Laute im Zusammenhang ("dr" in "drei", "ach" in "noch"). Wer nur die Standardsätze aufnimmt, hat von seltenen
Kombinationen ein- oder zweimal Beispiele und spricht sie schwach (z. B. "Dei" statt "Drei"). Das Werkzeug zählt, welche Lautpaare und
Lautdreier die schon aufgenommenen Sätze enthalten, und wählt aus vielen Kandidatensätzen nacheinander den, der die meisten noch seltenen
Kombinationen mitbringt (je Aufnahmesekunde, kurze Sätze sind also nicht benachteiligt). Die Laute bestimmt `sherpa_phonemes` wie die App.

Die Kandidaten sind frei wählbar: eigene Listen (z. B. `sentences_artikulation.txt`) oder gemeinfreie Satzsammlungen (z. B. Mozilla Common Voice,
CC0). Ausgewählt wird nur, was sich gut vorlesen lässt (Länge, keine Ziffern/Abkürzungen, nicht fremdsprachig, noch nicht aufgenommen).
Ohne `--recorded` zählt das Werkzeug bei Null: geeignet für die erste Aufnahme einer neuen Stimme. Die Ausgabe ist eine Satzliste, die das
Stimmen-Studio und `record.py` lesen.
"""
from __future__ import annotations

import argparse
import heapq
import re
import sys
import unicodedata
from collections import Counter
from pathlib import Path

import voicelib as v

STRESS = "ˈˌ"
PUNCT = ",.;:?!-–—…"
MODIFIERS = "ːˑʰʲʷ̃"  # gehören zum davor stehenden Laut

_ALLOWED = re.compile(r"^[A-Za-zÄÖÜäöüßéèêàáâçñ ,.;:?!\-–…'\"„“”‚‘’«»()]+$")
# Englische Wörter und Marken: Ihre Laute sind im Deutschen selten, deshalb wählt die Rarität sie bevorzugt ("Firefox", "Software", "Sorry").
# Eine deutsche Stimme soll aber deutsche Wörter üben; espeak spricht sie ohnehin deutsch aus. Die Liste ist nicht vollständig, sie fängt die häufigen.
_ENGLISH = re.compile(
    r"\b(?:hey|okay|ok|sorry|cool|baby|team|teams|meeting|online|offline|internet|computer|laptop|smartphone|handy|app|apps|software|hardware|"
    r"server|update|updates|download|downloads|upload|e-mail|e-mails|email|emails|mail|mails|website|webseite|browser|firefox|chrome|google|"
    r"facebook|twitter|youtube|instagram|whatsapp|wikipedia|windows|android|apple|iphone|microsoft|amazon|netflix|linux|mozilla|"
    r"corona|covid|virus|fake|news|job|jobs|manager|management|marketing|business|service|services|support|shop|shopping|"
    r"show|shows|party|partys|fan|fans|star|stars|hobby|feedback|login|account|blog|blogs|chat|chatten|post|posts|like|likes|"
    r"weekend|sale|cash|story|stories|start-up|startup|startups|design|designer|fitness|wellness|jeans|t-shirt|sneaker|"
    r"club|city|happy|end|game|games|gamer|player|level|bug|bugs|cloud|stream|streaming|podcast|podcasts|tablet|tablets|"
    r"the|and|you|of|is|it|my|your|yes|no|please|thank|thanks|hello|hi|bye|good|nice|best|new|free)\b",
    re.IGNORECASE,
)
# Inhalte, die man ungern ins Mikrofon spricht, und schlecht gesetzte Sätze ("Vier,Sechs").
_UNPLEASANT = re.compile(
    r"\b(?:sex\w*|erektion\w*|penis\w*|vagina\w*|porno\w*|nackt\w*|orgasm\w*|kondom\w*|hitler|nazi\w*|"
    r"scheiß\w*|scheiss\w*|arsch\w*|fick\w*|hure\w*|kotz\w*|pisse\w*|selbstmord\w*|vergewaltig\w*)\b",
    re.IGNORECASE,
)
_BAD_SPACING = re.compile(r"[,;:!?][^\s\"“”»«')]|\s[,.;:!?]")
_ABBR = re.compile(r"\b[A-ZÄÖÜ]{2,}\b|\w\.\w|\b\w{1,2}\.\s")  # Großbuchstabenwörter, "z.B.", "Dr. "


def clean_candidates(lines, recorded=(), min_chars: int = 28, max_chars: int = 110, min_words: int = 5, max_words: int = 18, min_word_freq: int = 8) -> list[str]:
    """Kandidaten, die sich gut vorlesen lassen: Länge, keine Ziffern/Abkürzungen/fremden Zeichen, nicht fremdsprachig, nicht schon aufgenommen.

    `min_word_freq`: jedes Wort muss in den Kandidaten mindestens so oft vorkommen. Das sortiert seltene Eigennamen, Fachwörter, Wortungetüme und
    Fremdwörter aus: Ohne diese Grenze wählt die Rarität genau solche Sätze, und sie sind schwer und unnatürlich zu sprechen.
    """
    lines = list(lines)
    freq: Counter = Counter()
    for line in lines:
        freq.update(w for w in re.findall(r"[^\W\d_]+", line.lower()))
    seen = {_norm(t) for t in recorded}
    result: list[str] = []
    for line in lines:
        text = " ".join(line.split())
        if not text or text.startswith("#") or not (min_chars <= len(text) <= max_chars):
            continue
        words = text.split()
        if not (min_words <= len(words) <= max_words) or not _ALLOWED.match(text) or _ABBR.search(text):
            continue
        if text[-1] not in ".?!\"“”'«»…" or not text.lstrip("\"„“«»'‚‘").startswith(tuple("ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÜ")):
            continue  # ganzer Satz: Großbuchstabe am Anfang, Satzzeichen am Ende
        if text.count("(") != text.count(")") or v.foreign_reason(text) or _ENGLISH.search(text)\
                or _UNPLEASANT.search(text) or _BAD_SPACING.search(text):
            continue
        if any(freq[w] < min_word_freq or len(w) > 18 for w in re.findall(r"[^\W\d_]+", text.lower())):
            continue
        key = _norm(text)
        if key in seen:
            continue
        seen.add(key)
        result.append(text)
    return result


def _norm(text: str) -> str:
    return re.sub(r"[^\w]+", " ", text.lower()).strip()


def tokens(ph: str) -> list[str]:
    """Zerlegt Laute (NFD) in Einheiten: Laut mit Betonungszeichen/Längenzeichen als eins, `_` = Wortgrenze, `|` = Pause. Alles in einer Pause gilt als eine."""
    out: list[str] = []
    pending = ""
    for ch in unicodedata.normalize("NFD", ph):
        if ch in STRESS:
            pending += ch
        elif ch.isspace():
            if out and out[-1] not in ("_", "|"):
                out.append("_")
        elif ch in PUNCT:
            if out and out[-1] == "_":
                out.pop()
            if out and out[-1] != "|":
                out.append("|")
        elif ch in MODIFIERS or unicodedata.combining(ch):
            if out and out[-1] not in ("_", "|"):
                out[-1] += ch
        else:
            out.append(pending + ch)
            pending = ""
    while out and out[-1] in ("_", "|"):
        out.pop()
    return out


def units(ph: str) -> set[str]:
    """Lautpaare und Lautdreier eines Satzes (Zeichenkette mit Leerzeichen getrennt je Laut), jedes einmal. Wortgrenzen zählen mit."""
    t = ["|"] + tokens(ph) + ["|"]
    found = set()
    for i in range(len(t) - 1):
        found.add(" ".join(t[i:i + 2]))
        if i + 2 < len(t):
            found.add(" ".join(t[i:i + 3]))
    return found


def weight(unit: str, counts: Counter, focus: tuple[str, ...]) -> float:
    """Wert einer Kombination: je seltener schon aufgenommen, desto mehr; Dreier zählen weniger als Paare; Schwerpunkte zählen mehr."""
    n = counts[unit]
    w = 1.0 / (1.0 + n) ** 1.5
    if unit.count(" ") == 2:
        w *= 0.35
    compact = unit.replace(" ", "")
    if focus and any(f in compact for f in focus):
        w *= 4.0
    return w


def pick(candidates: list[tuple[str, str]], counts: Counter, count: int, focus: tuple[str, ...] = (), per_second_exponent: float = 0.8) -> list[tuple[str, float]]:
    """Gieriges Auswählen mit träger Neubewertung. `candidates` = (Satz, Laute). Gibt (Satz, Gewinn) in Auswahlreihenfolge zurück."""
    counts = Counter(counts)
    data = []
    heap: list[tuple[float, int]] = []
    for i, (sentence, ph) in enumerate(candidates):
        u = units(ph)
        length = max(1, len(tokens(ph))) ** per_second_exponent
        data.append((sentence, u, length))
        heap.append((-sum(weight(x, counts, focus) for x in u) / length, i))
    heapq.heapify(heap)
    chosen: list[tuple[str, float]] = []
    while heap and len(chosen) < count:
        _, i = heapq.heappop(heap)
        sentence, u, length = data[i]
        gain = sum(weight(x, counts, focus) for x in u) / length
        if heap and gain < -heap[0][0] - 1e-12:
            heapq.heappush(heap, (-gain, i))  # veraltet: neu einsortieren
            continue
        chosen.append((sentence, gain))
        for x in u:
            counts[x] += 1
    return chosen


def _read_lines(path: str) -> list[str]:
    return Path(path).read_text(encoding="utf-8").splitlines()


def _recorded_texts(paths) -> list[str]:
    texts: list[str] = []
    for p in paths:
        if str(p).lower().endswith(".zip"):  # ZIP des Stimmen-Studios: metadata.csv darin (auch unter einem Oberordner)
            import zipfile

            with zipfile.ZipFile(p) as z:
                name = next(n for n in z.namelist() if n.endswith("metadata.csv"))
                for line in z.read(name).decode("utf-8").splitlines():
                    if line.strip():
                        texts.append(line.partition("|")[2].strip())
        elif str(p).lower().endswith(".csv"):
            texts += [t for _, t in v.read_metadata(p)]
        else:
            texts += v.load_sentences(p)
    return texts


def _phonemize_chunks(texts: list[str], espeak: str, voice: str) -> list[str]:
    import sherpa_phonemes

    out: list[str] = []
    for start in range(0, len(texts), 4000):
        out += sherpa_phonemes.phonemize(texts[start:start + 4000], espeak, voice)
        print(f"  Laute bestimmt: {len(out)} von {len(texts)}", file=sys.stderr)
    return out


def coverage(texts_ph: list[str]) -> Counter:
    counts: Counter = Counter()
    for ph in texts_ph:
        counts.update(units(ph))
    return counts


def main() -> int:
    v.setup_console()
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--espeak", required=True, help="Ordner espeak-ng-data (derselbe wie in der App)")
    ap.add_argument("--voice", default="de", help="espeak-Stimme der Sprache (Standard de)")
    ap.add_argument("--recorded", nargs="*", default=[], help="schon aufgenommene Sätze: metadata.csv, ZIP des Stimmen-Studios oder Satzlisten")
    ap.add_argument("--candidates", nargs="+", required=True, help="Dateien mit Kandidatensätzen, eine Zeile je Satz")
    ap.add_argument("--count", type=int, default=300, help="wie viele Sätze ausgewählt werden")
    ap.add_argument("--focus", default="", help="Laute, die besonders zählen, durch Komma getrennt (z. B. dɾ,ɔx), ohne Leerzeichen und Betonung")
    ap.add_argument("--min-word-freq", type=int, default=8, help="jedes Wort muss in den Kandidaten so oft vorkommen (sortiert Namen und Wortungetüme aus)")
    ap.add_argument("--max-candidates", type=int, default=60000, help="höchstens so viele Kandidaten bestimmen (nach dem Filtern, gleichmäßig verteilt)")
    ap.add_argument("--out", required=True, help="Ausgabe: Satzliste")
    args = ap.parse_args()

    recorded = _recorded_texts(args.recorded)
    raw: list[str] = []
    for p in args.candidates:
        raw += _read_lines(p)
    cands = clean_candidates(raw, recorded, min_word_freq=args.min_word_freq)
    print(f"{len(raw)} Zeilen, {len(cands)} brauchbare Kandidaten, {len(recorded)} schon aufgenommen", file=sys.stderr)
    if len(cands) > args.max_candidates:
        step = len(cands) / args.max_candidates
        cands = [cands[int(i * step)] for i in range(args.max_candidates)]
    focus = tuple(f for f in args.focus.split(",") if f)

    print("Laute der aufgenommenen Sätze…", file=sys.stderr)
    rec_ph = _phonemize_chunks(recorded, args.espeak, args.voice) if recorded else []
    print("Laute der Kandidaten…", file=sys.stderr)
    cand_ph = _phonemize_chunks(cands, args.espeak, args.voice)

    before = coverage(rec_ph)
    chosen = pick(list(zip(cands, cand_ph)), before, args.count, focus)
    lookup = dict(zip(cands, cand_ph))
    after = Counter(before)
    for sentence, _ in chosen:
        after.update(units(lookup[sentence]))

    pairs = lambda c: sum(1 for k in c if k.count(" ") == 1)
    triples = lambda c: sum(1 for k in c if k.count(" ") == 2)
    print(f"Lautpaare:  {pairs(before)} -> {pairs(after)}   Lautdreier: {triples(before)} -> {triples(after)}", file=sys.stderr)
    if focus:
        for f in focus:
            hit = lambda c: sum(n for k, n in c.items() if k.count(" ") == 1 and f in k.replace(" ", ""))
            print(f"Schwerpunkt {f}: {hit(before)} -> {hit(after)} Vorkommen (Paare)", file=sys.stderr)

    header = [
        "# Ausgewählte Sätze (Deutsch): enthalten Lautkombinationen, die in den bisherigen Aufnahmen fehlen oder selten sind.",
        "# Eine Zeile = ein Satz. Zeilen mit # werden ignoriert. Reihenfolge = Nutzen: die ersten bringen am meisten.",
    ]
    Path(args.out).write_text("\n".join(header + [s for s, _ in chosen]) + "\n", encoding="utf-8")
    print(f"{len(chosen)} Sätze nach {args.out}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
