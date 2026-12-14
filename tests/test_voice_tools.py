"""Tests der Sprach-Werkzeuge (tools/voice): Aufnahme-Ablauf mit Schein-Mikrofon, Datensatzprüfung, Umrechnen, Piper-Metadaten."""
import io
import re
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools" / "voice"))

import check_dataset  # noqa: E402
import record  # noqa: E402
import voicelib as v  # noqa: E402


def tone(seconds: float, rate: int = v.TARGET_RATE, amp: float = 0.4, lead: float = 0.0, tail: float = 0.0) -> np.ndarray:
    t = np.arange(int(seconds * rate)) / rate
    body = amp * np.sin(2 * np.pi * 220 * t) * (0.6 + 0.4 * np.sin(2 * np.pi * 3 * t))
    return np.concatenate([np.zeros(int(lead * rate)), body, np.zeros(int(tail * rate))]).astype(np.float32)


def make_dataset(folder: Path, count: int, seconds: float = 3.0, rate: int = v.TARGET_RATE, text: str = "Das ist ein Satz.") -> None:
    lines = []
    for i in range(1, count + 1):
        v.write_wav(folder / "wavs" / f"{i:04d}.wav", tone(seconds, rate, lead=0.2, tail=0.2), rate)
        lines.append(f"{i:04d}.wav|{text} {i}x")
    (folder / "metadata.csv").write_text("\n".join(lines) + "\n", encoding="utf-8")


class AudioHelpersTest(unittest.TestCase):
    def test_wav_roundtrip_and_stereo_mixdown(self):
        with tempfile.TemporaryDirectory() as d:
            x = tone(1.0)
            v.write_wav(Path(d) / "a.wav", x)
            y, rate, channels = v.read_wav(Path(d) / "a.wav")
            self.assertEqual((rate, channels, len(y)), (v.TARGET_RATE, 1, len(x)))
            self.assertLess(float(np.max(np.abs(x - y))), 1e-3)

    def test_trim_keeps_margin_and_speech(self):
        x = tone(2.0, lead=3.0, tail=3.0)
        trimmed = v.trim_silence(x, v.TARGET_RATE, margin_s=0.25)
        self.assertAlmostEqual(len(trimmed) / v.TARGET_RATE, 2.5, delta=0.1)
        self.assertEqual(len(v.trim_silence(np.zeros(1000, dtype=np.float32), v.TARGET_RATE)), 1000)  # Stille bleibt

    def test_resample_changes_length_not_pitch_range(self):
        x = tone(1.0, 48000)
        y = v.resample(x, 48000, v.TARGET_RATE)
        self.assertAlmostEqual(len(y) / v.TARGET_RATE, 1.0, delta=0.01)
        self.assertAlmostEqual(float(np.max(np.abs(y))), float(np.max(np.abs(x))), delta=0.05)

    def test_stats_detect_clipping_and_silence(self):
        s = v.stats(tone(2.0, lead=1.0, tail=0.5), v.TARGET_RATE)
        self.assertAlmostEqual(s["lead"], 1.0, delta=0.05)
        self.assertAlmostEqual(s["tail"], 0.5, delta=0.05)
        loud = np.clip(tone(1.0, amp=3.0), -1, 1)
        self.assertGreater(v.stats(loud, v.TARGET_RATE)["clip"], 0.001)


class SentencesTest(unittest.TestCase):
    def test_shipped_sentence_lists_are_clean(self):
        for name in ("sentences_de.txt", "sentences_en.txt", "sentences_artikulation.txt", "sentences_standard_de.txt"):
            lines = v.load_sentences(ROOT / "tools" / "voice" / name)
            self.assertGreater(len(lines), 100, name)
            self.assertEqual(len(lines), len(set(lines)), f"{name}: doppelte Sätze")
            for line in lines:
                self.assertNotRegex(line, r"\d", f"{name}: Ziffer in '{line}'")
                self.assertGreaterEqual(len(line.split()), 3, f"{name}: zu kurz: {line}")
                self.assertLess(len(line), 140, f"{name}: zu lang: {line}")

    def test_comments_and_blank_lines_are_ignored(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "s.txt"
            p.write_text("# Kommentar\n\nEins zwei drei.\n  \n  # noch einer\nVier fünf sechs.\n", encoding="utf-8")
            self.assertEqual(v.load_sentences(p), ["Eins zwei drei.", "Vier fünf sechs."])

    def test_sections_like_the_app(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "s.txt"
            p.write_text("# Erklärung\n## Stufe 1: Grundlaute\nEins zwei drei.\n# --- Gruppe ---\nVier fünf sechs.\n\n## Stufe 2: Selten\nDrei Brote liegen hier.\n",
                         encoding="utf-8")
            self.assertEqual(v.load_sections(p), [("Stufe 1: Grundlaute", ["Eins zwei drei.", "Vier fünf sechs."]), ("Stufe 2: Selten", ["Drei Brote liegen hier."])])

    def test_standard_list_has_three_stages(self):
        path = ROOT / "tools" / "voice" / "sentences_standard_de.txt"
        sections = v.load_sections(path)
        self.assertEqual([t.split(":")[0] for t, _ in sections], ["Stufe 1", "Stufe 2", "Stufe 3"])
        # Stufe 1 und 2 sind die bisherigen Listen, nichts geht verloren
        self.assertEqual(sections[0][1], v.load_sentences(ROOT / "tools" / "voice" / "sentences_de.txt"))
        self.assertEqual(sorted(sections[1][1]), sorted(v.load_sentences(ROOT / "tools" / "voice" / "sentences_artikulation.txt")))
        self.assertGreaterEqual(len(sections[2][1]), 400)
        everything = [s for _, part in sections for s in part]
        self.assertEqual(len(everything), len(set(everything)), "doppelte Sätze über die Stufen hinweg")

    def test_make_standard_mixes_groups_and_drops_repeats(self):
        import make_standard as ms
        self.assertEqual(ms.interleave([["a1", "a2", "a3"], ["b1"], ["c1", "c2"]]), ["a1", "b1", "c1", "a2", "c2", "a3"])
        text = ms.build(["Eins zwei drei vier."], ["Eins zwei drei vier.", "Drei Brote liegen hier."], ["Noch ein Satz zum Lesen."])
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "s.txt"
            p.write_text(text, encoding="utf-8")
            self.assertEqual([len(s) for _, s in v.load_sections(p)], [1, 1, 1])


class SplitSentencesTest(unittest.TestCase):
    def test_book_text_becomes_recordable_sentences(self):
        text = ("Das war Dr. Meier, wie er leibt und lebt. „Kommst du heute Abend?“, fragte sie leise. Er antwortete nicht! "
                "Warum auch,\ndachte er; es war ohnehin alles gesagt. Am 12. Mai war es so weit. Ein Hund, z. B. ein Dackel, "
                "bellte laut im Hof.\n\nNach der Rück-\nkehr aß man zu Abend. Ja. Nach der Rückkehr aß man zu Abend.")
        self.assertEqual(
            v.split_sentences(text),
            ["Das war Dr. Meier, wie er leibt und lebt.", "Kommst du heute Abend? fragte sie leise.",
             "Warum auch, dachte er; es war ohnehin alles gesagt.", "Ein Hund, z. B. ein Dackel, bellte laut im Hof.",
             "Nach der Rückkehr aß man zu Abend."],  # ohne: Ziffern, Zu-Kurzes, Dubletten
        )

    def test_long_sentences_are_split_at_semicolons_or_dropped(self):
        long = "Eins zwei drei vier; fünf sechs sieben acht " + " ".join(["wort"] * 40) + "."
        self.assertEqual(v.split_sentences(long), ["Eins zwei drei vier."])  # der zweite Teil ist zu lang und fällt weg
        self.assertEqual(v.split_sentences("Wort " * 40 + "Ende."), [])


class CheckDatasetTest(unittest.TestCase):
    def test_good_dataset_passes(self):
        with tempfile.TemporaryDirectory() as d:
            make_dataset(Path(d), 400, seconds=4.0)  # ~27 Minuten
            summary, errors, notes = check_dataset.check(Path(d))
            self.assertEqual(errors, [])
            self.assertEqual(summary["count"], 400)
            self.assertTrue(any("knapp" in n for n in notes))  # 27 Minuten: nur Feinabstimmung

    def test_problems_are_reported(self):
        with tempfile.TemporaryDirectory() as d:
            folder = Path(d)
            make_dataset(folder, 3, rate=44100)
            v.write_wav(folder / "wavs" / "0004.wav", np.clip(tone(2.0, amp=3.0), -1, 1))
            with (folder / "metadata.csv").open("a", encoding="utf-8") as f:
                f.write("0004.wav|Zwölf Äpfel kosten 12 Euro.\n0005.wav|Fehlt.\n")
            _, errors, notes = check_dataset.check(folder)
            joined = "\n".join(errors + notes)
            self.assertIn("44100 Hz statt 22050 Hz", joined)
            self.assertIn("übersteuert", joined)
            self.assertIn("0005.wav: Datei fehlt", joined)
            self.assertIn("Ziffern im Text", joined)
            self.assertIn("zu wenig", joined)  # nur wenige Sekunden

    def test_fix_to_converts_rate_channels_and_trims(self):
        with tempfile.TemporaryDirectory() as d:
            src, dst = Path(d) / "src", Path(d) / "dst"
            make_dataset(src, 4, rate=48000)
            n = check_dataset.fix_to(src, dst)
            self.assertEqual(n, 4)
            _, errors, _ = check_dataset.check(dst)
            self.assertFalse([e for e in errors if "Hz" in e or "Kanäle" in e], errors)
            y, rate, channels = v.read_wav(dst / "wavs" / "0001.wav")
            self.assertEqual((rate, channels), (v.TARGET_RATE, 1))


class FakeStream:
    """Schein-Mikrofon: liefert beim Öffnen sofort einen Ton an den Rückruf."""

    def __init__(self, samplerate, channels, dtype, device, callback):
        self.callback = callback
        self.rate = samplerate

    def __enter__(self):
        block = tone(1.5, self.rate)[:, None]
        self.callback(block, len(block), None, None)
        return self

    def __exit__(self, *exc):
        return False


class FakeSoundDevice:
    InputStream = FakeStream

    def __init__(self):
        self.played = 0

    def check_input_settings(self, device=None, channels=1, samplerate=0):
        if samplerate != v.TARGET_RATE:
            raise ValueError("nur Zielrate")

    def play(self, data, rate):
        self.played += 1

    def wait(self):
        pass


class RecordFlowTest(unittest.TestCase):
    def test_recording_flow_keep_repeat_skip_and_resume(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "stimme"
            sents = Path(d) / "s.txt"
            sents.write_text("Erster Satz hier.\nZweiter Satz hier.\nDritter Satz hier.\n", encoding="utf-8")
            fake = FakeSoundDevice()
            # Satz 1: start, [Enter] Ende, hören (h), behalten; Satz 2: start, Ende, wiederholen (w), start, Ende, behalten;
            # Satz 3: überspringen
            answers = iter(["", "", "h", "", "", "", "w", "", "", "", "s"])
            argv = ["record.py", "--sentences", str(sents), "--out", str(out)]
            with mock.patch.object(record, "import_sounddevice", return_value=fake), mock.patch("builtins.input", lambda *_: next(answers)), \
                    mock.patch.object(sys, "argv", argv), redirect_stdout(io.StringIO()):
                record.main()
            rows = v.read_metadata(out / "metadata.csv")
            self.assertEqual([t for _, t in rows], ["Erster Satz hier.", "Zweiter Satz hier."])
            self.assertEqual(rows[0][0], "0001.wav")
            self.assertEqual(fake.played, 1)
            self.assertEqual(len(list((out / "wavs").glob("*.wav"))), 2)
            y, rate, channels = v.read_wav(out / "wavs" / "0001.wav")
            self.assertEqual((rate, channels), (v.TARGET_RATE, 1))
            # zweiter Lauf: nur der übersprungene Satz ist offen
            answers2 = iter(["", "", ""])
            with mock.patch.object(record, "import_sounddevice", return_value=fake), mock.patch("builtins.input", lambda *_: next(answers2)), \
                    mock.patch.object(sys, "argv", argv), redirect_stdout(io.StringIO()) as buf:
                record.main()
            self.assertIn("1 von 3 Sätzen offen", buf.getvalue())
            self.assertEqual(len(v.read_metadata(out / "metadata.csv")), 3)


class PiperConfigTest(unittest.TestCase):
    CONFIG = {
        "audio": {"sample_rate": 22050, "quality": "medium"},
        "espeak": {"voice": "de"},
        "num_speakers": 1,
        "phoneme_id_map": {"_": [0], "^": [1], "$": [2], " ": [3], "a": [14], "\n": [99]},
    }

    def test_tokens_like_official_script(self):
        self.assertEqual(v.tokens_from_config(self.CONFIG), "_ 0\n^ 1\n$ 2\n  3\na 14\n")
        doppel = {"phoneme_id_map": {"_": [0], "a": [14], "aɪ": [161], "oʊ": [165]}}  # sherpa-onnx verträgt nur Einzelzeichen
        self.assertEqual(v.tokens_from_config(doppel), "_ 0\na 14\n")

    def test_metadata_like_official_script(self):
        meta = v.model_metadata(self.CONFIG, "de_DE")
        self.assertEqual(
            meta,
            {"model_type": "vits", "comment": "piper", "language": "German", "voice": "de", "version": 1, "has_espeak": 1,
             "has_g2pw": 0, "n_speakers": 1, "sample_rate": 22050},
        )
        odd = dict(self.CONFIG, audio={"sample_rate": 22500})
        self.assertEqual(v.model_metadata(odd, "en_GB")["sample_rate"], 22050)  # krumme Rate wie im offiziellen Skript
        self.assertEqual(v.model_metadata(self.CONFIG, "xx_YY")["language"], "xx")


class CloudNotebookTest(unittest.TestCase):
    """Das Cloud-Notebook lässt sich ohne GPU nur eingeschränkt prüfen: gültiges JSON, parsbare Zellen, Hilfsfunktionen."""

    @classmethod
    def setUpClass(cls):
        import json
        nb = json.loads((ROOT / "tools" / "voice" / "train_voice.ipynb").read_text(encoding="utf-8"))
        cls.codes = ["".join(c["source"]) for c in nb["cells"] if c["cell_type"] == "code"]

    def test_all_cells_parse(self):
        import ast
        for i, src in enumerate(self.codes, 1):
            ast.parse(src, filename=f"zelle{i}")

    def test_helpers_check_dataset_and_build_piper_files(self):
        ns: dict = {}
        exec(next(c for c in self.codes if "TEST_SENTENCE" in c), ns)  # Einstellungen
        exec(next(c for c in self.codes if "def locate_dataset" in c), ns)  # Hilfsfunktionen
        with tempfile.TemporaryDirectory() as d:
            make_dataset(Path(d) / "oben" / "stimme", 4, seconds=2.0)  # ZIP mit Oberordner
            root = ns["locate_dataset"](str(Path(d) / "oben"))
            self.assertTrue(root.endswith("stimme"))
            count, minutes, errors = ns["dataset_info"](root)
            self.assertEqual((count, errors), (4, []))
            self.assertAlmostEqual(minutes, 4 * 2.4 / 60, delta=0.02)  # 2 s Ton + 0,4 s Rand je Datei
            make_dataset(Path(d) / "falsch", 2, rate=44100)
            self.assertTrue(any("44100" in e for e in ns["dataset_info"](str(Path(d) / "falsch"))[2]))
        config = PiperConfigTest.CONFIG
        self.assertEqual(ns["tokens_from_config"](config), v.tokens_from_config(config))
        self.assertEqual(ns["model_metadata"](config, "de_DE"), v.model_metadata(config, "de_DE"))  # Notebook und Werkzeug sagen dasselbe


class ForeignReasonTest(unittest.TestCase):
    def test_icelandic_and_english_flagged_german_not(self):
        import voicelib
        self.assertIsNotNone(voicelib.foreign_reason("Sú kona var þar í byggð, er þorbjörg hét."))
        self.assertIsNotNone(voicelib.foreign_reason("Hon var Spákona …"))
        self.assertIsNotNone(voicelib.foreign_reason("This is what you have been told by the old man."))
        self.assertIsNone(voicelib.foreign_reason("Denn weiter unten war von einer Spákona die Rede."))
        self.assertIsNone(voicelib.foreign_reason("Im Wicca-Café traf man sich jeden Donnerstag."))


class SherpaPhonemesTest(unittest.TestCase):
    """Aussprachebestimmung wie in der App (tools/voice/sherpa_phonemes.py)."""

    def test_parse_output_collects_codepoints_per_sentence(self):
        import sherpa_phonemes as sp
        msg = "x.cc:PiperPhonemesToIdsVits:172 Skip unknown phonemes. Unicode codepoint: \\U+%04x.\n"
        out = ("@@TEXT@@\n" + msg % 0x62 + msg % 0x27e + "@@TEXT@@\n" + "@@TEXT@@\n" + msg % 0x63 + msg % 0x327 + "@@TEXT@@\n")
        # Satz 1: b ɾ, Satz 2: leer, Satz 3: c + Cedille (bleibt zerlegt, NFD)
        self.assertEqual(sp.parse_output(out, 3), ["b\u027e", "", "c\u0327"])
        with self.assertRaises(RuntimeError):
            sp.parse_output(out, 4)  # falsche Zahl: Format geändert

    def test_real_sherpa_matches_the_app_not_piper(self):
        """Nur mit sherpa-onnx, onnx und einem espeak-ng-data-Ordner (Umgebungsvariable AICHAT_ESPEAK_DIR)."""
        import os
        try:
            import onnx  # noqa: F401
            import sherpa_onnx  # noqa: F401
        except ImportError:
            self.skipTest("sherpa-onnx/onnx nicht installiert")
        espeak = os.environ.get("AICHAT_ESPEAK_DIR", "")
        if not espeak or not Path(espeak, "phontab").is_file():
            self.skipTest("AICHAT_ESPEAK_DIR zeigt nicht auf einen espeak-ng-data-Ordner")
        import sherpa_phonemes as sp
        brucke, nach_wort, leer = sp.phonemize(["Brücke", "Rose", ""], espeak, "de")
        self.assertTrue(brucke.startswith("b\u027e"), brucke)  # die App sagt b ɾ, Piper beim Training b r
        self.assertTrue(nach_wort.startswith("r"), nach_wort)
        self.assertEqual(leer, "")

    def test_notebook_embeds_the_same_phonemizer_and_trains_with_text_phonemes(self):
        src = (ROOT / "tools" / "voice" / "sherpa_phonemes.py").read_bytes().decode("utf-8").replace(chr(13) + chr(10), chr(10))
        cell = next(c for c in CloudNotebookTest.codes if "SHERPA_PHONEMES_SRC" in c)
        self.assertIn(src, cell)  # Notebook und Werkzeug dürfen nicht auseinanderlaufen
        training = next(c for c in CloudNotebookTest.codes if "--trainer.max_time" in c)
        self.assertIn("CSV_PATH", training)
        self.assertIn("TRAIN_EXTRA", training)
        self.assertIn('"--data.phoneme_type", "text"', cell)


class PickSentencesTest(unittest.TestCase):
    """Satzauswahl nach neuen Lautkombinationen (tools/voice/pick_sentences.py); ohne sherpa-onnx mit vorgegebenen Lauten."""

    def test_tokens_keep_stress_length_and_boundaries(self):
        import pick_sentences as ps
        self.assertEqual(ps.tokens("dɾˈaɪ, nɔx."), ["d", "ɾ", "ˈa", "ɪ", "|", "n", "ɔ", "x"])
        self.assertEqual(ps.tokens("bˈuːx fˈoːɐ"), ["b", "ˈuː", "x", "_", "f", "ˈoː", "ɐ"])

    def test_clean_candidates_drops_unreadable_and_known_sentences(self):
        import pick_sentences as ps
        lines = [
            "Das ist ein ganz normaler Satz zum Vorlesen.",
            "Das ist ein ganz normaler Satz zum Vorlesen.",       # doppelt
            "Im Jahr 1999 war das noch ganz anders gewesen.",      # Ziffer
            "Der Dr. kam z.B. um acht Uhr zum Frühstück heute.",    # Abkürzungen
            "Zu kurz.",
            "ohne Großbuchstaben am Anfang und mit Punkt am Ende.",
            "Wir hatten auch gestern schon einen sehr schönen Tag.",  # schon aufgenommen
            "The weather was nice and the people were happy with that.",
            "Hey Firefox, ruf bitte sofort die Seite auf.",            # englische Wörter und Marken
            "Schick mir das Original noch heute per E-Mail.",
            "Zwei, Vier,Sechs, Acht, Zehn, alle Kinder sind da.",       # Leerzeichen fehlt
        ]
        got = ps.clean_candidates(lines, recorded=["Wir hatten auch gestern schon einen sehr schönen Tag."], min_word_freq=1)
        self.assertEqual(got, ["Das ist ein ganz normaler Satz zum Vorlesen."])

    def test_rare_words_are_dropped_by_frequency(self):
        import pick_sentences as ps
        common = "Wir gehen heute noch einmal in den Garten und trinken Tee."
        odd = "Wir gehen heute noch einmal in den Peptidyltransferase und trinken Tee."
        got = ps.clean_candidates([common] * 3 + [odd], min_word_freq=3)
        self.assertEqual(got, [common])

    def test_pick_prefers_missing_combinations_and_does_not_repeat(self):
        from collections import Counter
        import pick_sentences as ps
        recorded = Counter(ps.units("bɾˈoːt"))  # "b ɾ" schon oft aufgenommen
        recorded.update({k: 50 for k in ps.units("bɾˈoːt")})
        cands = [("Brot", "bɾˈoːt"), ("Drei", "dɾˈaɪ"), ("Drei zwei", "dɾˈaɪ tsvˈaɪ")]
        order = [s for s, _ in ps.pick(cands, recorded, 3)]
        self.assertNotEqual(order[0], "Brot")  # Neues zuerst
        self.assertEqual(order[-1], "Brot")  # schon Bekanntes zuletzt
        self.assertEqual(len(set(order)), 3)
        # nach "Drei" bringt "Drei zwei" nur noch wenig: das Wiederholte zählt weniger
        first_two = [s for s, _ in ps.pick(cands, recorded, 2)]
        self.assertEqual(first_two[0], "Drei zwei")

    def test_focus_raises_matching_combinations(self):
        from collections import Counter
        import pick_sentences as ps
        counts = Counter()
        plain = ps.weight("d ɾ", counts, ())
        boosted = ps.weight("d ɾ", counts, ("dɾ",))
        self.assertGreater(boosted, plain * 3)


if __name__ == "__main__":
    unittest.main()
