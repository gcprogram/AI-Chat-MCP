"""Aussprachebestimmung genau wie in der App (sherpa-onnx), ohne echte Stimme.

Warum: Die App (Android, sherpa-onnx) bestimmt die Laute eines Satzes mit ihrer eigenen espeak-ng-Fassung. Piper (piper1-gpl) benutzt für das
Training eine andere. Beispiel: "Brücke" wird beim Training zu `b r ˈ ʏ k ə`, in der App zu `b ɾ ˈ y k ə`; das Modell kennt "b ɾ" nicht und spricht
"Blücke". Lösung: Das Training bekommt die Laute von hier (Piper-Einstellung `--data.phoneme_type text`), dann sind Training und App gleich.

Wie: sherpa-onnx meldet jeden Laut, den die Stimme nicht kennt, als "Skip unknown phonemes. Unicode codepoint: \\U+xxxx". Ein winziges
Ersatzmodell (nur eine Konstante, keine Sprache) mit einer tokens.txt, die nur `_`, `^`, `$` kennt, lässt darum alle Laute melden, in der
Reihenfolge der Bestimmung. Das Ersatzmodell trägt die Metadaten einer Piper-Stimme (`voice` = espeak-Stimme, z. B. `de`).

Aufruf als Programm:  python sherpa_phonemes.py <espeak-ng-data> <Stimme> <Eingabe.txt> <Ausgabe.txt>
(je Zeile ein Satz; die Ausgabe hat je Zeile die Laute des Satzes, zerlegt in Einzelzeichen NFD, ohne Trennzeichen)
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import unicodedata

_MESSAGE = re.compile(r"Skip unknown phonemes\. Unicode codepoint: \\U\+([0-9a-fA-F]+)")
_MARKER = "@@TEXT@@"


def make_probe_model(path: str, voice: str = "de", language: str = "") -> None:
    """Schreibt das Ersatzmodell: Eingaben wie ein Piper-Modell, Ausgabe konstant still; Metadaten wie eine Piper-Stimme."""
    import onnx
    from onnx import TensorProto, helper

    zeros = helper.make_tensor("zeros", TensorProto.FLOAT, [1, 1, 256], [0.0] * 256)
    node = helper.make_node("Constant", [], ["output"], value=zeros)
    inputs = [
        helper.make_tensor_value_info("input", TensorProto.INT64, [1, "n"]),
        helper.make_tensor_value_info("input_lengths", TensorProto.INT64, [1]),
        helper.make_tensor_value_info("scales", TensorProto.FLOAT, [3]),
    ]
    output = helper.make_tensor_value_info("output", TensorProto.FLOAT, [1, 1, 256])
    model = helper.make_model(helper.make_graph([node], "probe", inputs, [output]), opset_imports=[helper.make_opsetid("", 13)])
    model.ir_version = 8
    meta = {"model_type": "vits", "comment": "piper", "language": language or voice, "voice": voice, "version": 1,
            "has_espeak": 1, "has_g2pw": 0, "n_speakers": 1, "sample_rate": 22050}
    for key, value in meta.items():
        prop = model.metadata_props.add()
        prop.key, prop.value = key, str(value)
    onnx.save(model, path)


def _worker(espeak_dir: str, voice: str, texts_path: str) -> None:
    """Unterprozess: erzeugt für jeden Satz einen Marker und lässt sherpa-onnx die Laute melden (C-Ausgabe geht an stderr)."""
    import sherpa_onnx

    with tempfile.TemporaryDirectory() as tmp:
        model = os.path.join(tmp, "probe.onnx")
        make_probe_model(model, voice)
        tokens = os.path.join(tmp, "tokens.txt")
        with open(tokens, "w", encoding="utf-8", newline="\n") as f:
            f.write("_ 0\n^ 1\n$ 2\n")
        tts = sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
            vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=model, tokens=tokens, data_dir=espeak_dir), num_threads=1)))
        with open(texts_path, encoding="utf-8") as f:
            texts = f.read().split("\n")
        for text in texts:
            print(_MARKER, flush=True)
            if text.strip():
                tts.generate(text, sid=0, speed=1.0)
        print(_MARKER, flush=True)


def phonemize(texts, espeak_dir: str, voice: str = "de") -> list:
    """Laute je Satz (Liste von Zeichenketten, NFD, mit Leerzeichen zwischen Wörtern) so, wie die App sie bestimmt.

    Ein Satz mit Zeilenumbruch wird zu einem Satz zusammengefasst. Läuft in einem Unterprozess (die Meldungen kommen aus C++).
    """
    texts = [" ".join(str(t).split()) for t in texts]
    with tempfile.TemporaryDirectory() as tmp:
        path = os.path.join(tmp, "texts.txt")
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(texts))
        proc = subprocess.run([sys.executable, "-X", "utf8", os.path.abspath(__file__), "--worker", espeak_dir, voice, path],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    if proc.returncode != 0:
        raise RuntimeError(f"sherpa-onnx-Hilfsprozess fehlgeschlagen ({proc.returncode}):\n{proc.stdout[-2000:]}")
    return parse_output(proc.stdout, len(texts))


def parse_output(output: str, expected: int) -> list:
    """Wertet die Ausgabe des Hilfsprozesses aus: je Marker ein Satz, dazwischen die Meldungen mit den Lauten."""
    result = []
    current = None
    for line in output.splitlines():
        if _MARKER in line:
            if current is not None:
                result.append(unicodedata.normalize("NFD", "".join(current)))
            current = []
            continue
        match = _MESSAGE.search(line)
        if match and current is not None:
            current.append(chr(int(match.group(1), 16)))
    if len(result) != expected:
        raise RuntimeError(f"Erwartet {expected} Sätze, bekommen {len(result)}: Format der sherpa-onnx-Meldung geändert?")
    return result


if __name__ == "__main__":
    if len(sys.argv) >= 5 and sys.argv[1] == "--worker":
        _worker(sys.argv[2], sys.argv[3], sys.argv[4])
    elif len(sys.argv) == 5:
        lines = [l.rstrip("\n") for l in open(sys.argv[3], encoding="utf-8")]
        out = phonemize(lines, sys.argv[1], sys.argv[2])
        with open(sys.argv[4], "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(out) + "\n")
        print(f"{len(out)} Sätze nach {sys.argv[4]}")
    else:
        print(__doc__)
