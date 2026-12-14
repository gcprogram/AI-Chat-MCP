# Eigene Stimme: Werkzeuge

> **Am Handy statt am PC aufnehmen:** Die App **Stimmen-Studio** (`android/voicestudio`, Bauen: `cd android && gradlew :voicestudio:assembleDebug`) macht Schritt 1 und 2 bequem auf dem Telefon (Sätze, Buch/Text importieren, Pegelanzeige, Anhören, Prüfung) und exportiert eine ZIP mit `wavs/` und `metadata.csv`. Die entpackst du auf dem PC und machst ab „3. Trainieren“ weiter. Die Skripte hier bleiben für den PC-Teil und als Alternative.

Vom Einsprechen bis zum Stimmenordner für die Android-App. Das Training selbst läuft mit Piper am PC (NVIDIA-Grafikkarte);
diese Skripte erledigen die Handarbeit davor und danach.

```
Aufnehmen  ──►  Prüfen  ──►  Trainieren (Piper)  ──►  Exportieren  ──►  Verpacken  ──►  Handy
record.py       check_dataset.py   piper_tts.train fit    export_onnx       package_voice.py
```

## Einrichten (Windows, einmalig)

```bash
python -m venv .venv-voice
.venv-voice\Scripts\activate
pip install -r tools/voice/requirements.txt
```

## 1. Aufnehmen: `record.py`

```bash
python tools/voice/record.py --list-devices                       # Mikrofone anzeigen
python tools/voice/record.py --sentences tools/voice/sentences_de.txt --out meine-stimme [--device 5]
```

- Ein Satz nach dem anderen: **Enter** startet, **Enter** beendet die Aufnahme. Danach **Enter** = behalten, **w** = wiederholen,
  **h** = anhören, **q** = beenden. Du kannst jederzeit aufhören und später weitermachen (es geht beim nächsten offenen Satz weiter).
- Gespeichert wird als `meine-stimme/wavs/0001.wav, …` (22.050 Hz, mono, 16 Bit, Stille vorn/hinten gekürzt) und `metadata.csv`
  (`0001.wav|Text`). Das Programm warnt bei zu leisen oder übersteuerten Aufnahmen.
- Sätze: `sentences_standard_de.txt` (drei Stufen, siehe unten), `sentences_de.txt` und `sentences_en.txt` (je 126). Eigene Listen gehen auch (eine Zeile je Satz, Zahlen und Abkürzungen ausschreiben).
- **So wird es gut:** ruhiger Raum ohne Hall (Kleiderschrank oder Decke hilft), immer gleicher Abstand (eine Handbreit), gleicher Eingangspegel,
  normales Sprechtempo und natürliche Betonung, nicht vorlesen im „Nachrichtenton“. Lieber an mehreren Tagen je 20 Minuten als alles auf einmal.
- Menge: **mindestens 30 Minuten**, besser 1 bis 2 Stunden (das sind etwa 500 bis 2.000 Sätze). 126 Sätze sind nur der Anfang (etwa 7 Minuten), nicht das Ziel:
  mit weiteren Listen oder eigenen Texten (Buchseiten, Nachrichten, Dialoge in der Art, wie der Companion sprechen soll) auffüllen.

### Standardliste: alles in einer Datei, drei Stufen

`sentences_standard_de.txt` ist der empfohlene Weg zu einer guten deutschen Stimme (rund 900 Sätze, etwa 55 Minuten Aufnahme):

| Stufe | Inhalt | Sätze | Aufnahme |
|---|---|---|---|
| 1 Grundlaute | `sentences_de.txt`: Alltagssätze mit allen Lauten des Deutschen | 126 | ca. 7 min |
| 2 Seltene Laute | `sentences_artikulation.txt`: dr, schr, str, ach/ich, vokalisiertes R, Vokallänge, Umlaute, Satzmelodie (Gruppen gemischt) | 172 | ca. 10 min |
| 3 Vertiefung | Sätze aus Mozilla Common Voice (CC0), mit `pick_sentences.py` gegen Stufe 1 und 2 gewählt: viele weitere Beispiele seltener Lautpaare | 600 | ca. 35 min |

- **Stimmen-Studio:** Knöpfe „Stufe 1 …“, „Stufe 2 …“, „Stufe 3 …“ unter „Sätze hinzufügen“. Schon aufgenommene Sätze werden nicht noch einmal angeboten.
- **PC:** `python tools/voice/record.py --sentences tools/voice/sentences_standard_de.txt --stage 2 --out meine-stimme` (ohne `--stage` alle Stufen).
- Zeilen mit `#` sind Erklärungen und werden nie aufgenommen, auch nicht beim Import einer Datei im Studio.
- Eigene Bücher (z. B. ein Kinderbuch für den Vorleseton) kommen zusätzlich über „Buch/Datei…“ dazu. Sie gehören nicht in die Standardliste,
  weil sie meist urheberrechtlich geschützt sind.
- Neu erzeugen nach Änderungen an Stufe 1 oder 2: `pick_sentences.py --recorded sentences_de.txt sentences_artikulation.txt --candidates corpus/… --count 600
  --out stufe3.txt`, dann `python make_standard.py --stage3 stufe3.txt`. Die Auswahl lässt englische Wörter und Marken („Firefox“, „Software“), unangenehme
  Inhalte und schlecht gesetzte Sätze weg.

**Training in drei Runden** (wenn du nicht alles auf einmal aufnehmen willst):

1. **Stufe 1 + 2 + eigene Texte bis mindestens 30 Minuten** → erstes Training von der Ausgangsstimme (Thorsten). Ergebnis anhören, Fehler notieren.
2. **Stufe 3 (ganz oder teilweise)** → zweites Training mit `START_CKPT` = `.ckpt` aus Runde 1 (weniger Epochen nötig).
3. **Gezielt nacharbeiten:** Für Laute, die noch falsch klingen, mit `pick_sentences.py --focus …` und `--recorded <deine ZIP>` weitere Sätze wählen,
   aufnehmen, drittes Training wieder mit `START_CKPT`.

Wichtig: **Jedes Training bekommt alle Aufnahmen**, nicht nur die neuen (im Studio „Als ZIP exportieren“ enthält immer alles). Trainiert man nur
auf neuen Sätzen, verlernt das Modell, was es vorher konnte. `START_CKPT` spart nur Zeit, weil es nicht wieder bei Thorsten anfängt.

### Gezielte Sätze: Lautkombinationen, die noch fehlen

Ein Modell lernt Laute im Zusammenhang. Seltene Kombinationen ("dr" in *drei*, der ach-Laut in *noch*, "schr", "str" …) kommen in Alltagssätzen kaum
vor und werden schwach gesprochen. Zwei Hilfen:

- `sentences_artikulation.txt`: selbst geschriebene Übungssätze, nach Lautgruppen geordnet (R-Cluster, ach/ich-Laut, vokalisiertes R, Vokallänge,
  Umlaute, Auslautverhärtung, Fragen/Ausrufe …). Frei verwendbar; die Gruppen beim Aufnehmen mischen.
- `pick_sentences.py`: wählt aus vielen Kandidatensätzen die, die gegenüber deinen bisherigen Aufnahmen die meisten **neuen oder seltenen Lautpaare
  und -dreier** bringen (gleiche Lautbestimmung wie die App, `sherpa_phonemes.py`). Kandidaten können eigene Listen oder gemeinfreie Sammlungen sein,
  z. B. die deutschen Sätze des Projekts Mozilla Common Voice (CC0: `github.com/common-voice/common-voice`, `server/data/de/sentence-collector.txt`
  und `jf99.txt`, zusammen etwa 2,2 MB; nach `tools/voice/corpus/` legen, der Ordner ist nicht im Git).

```bash
pip install sherpa-onnx onnx
python tools/voice/pick_sentences.py --espeak <espeak-ng-data> --recorded meine-stimme-bereinigt.zip     --candidates tools/voice/corpus/sentence-collector.txt tools/voice/corpus/jf99.txt tools/voice/sentences_artikulation.txt     --count 300 --focus dɾ,ɔx --out sentences_auswahl.txt
python tools/voice/record.py --sentences sentences_auswahl.txt --out meine-stimme
```

- `--recorded` nimmt `metadata.csv`, die ZIP des Stimmen-Studios oder Satzlisten. Ohne Angabe zählt es bei Null (erste Aufnahme einer neuen Stimme).
- `--focus` hebt bestimmte Laute (ohne Leerzeichen und Betonungszeichen) hervor. Die App schreibt `ɾ` (Zungenschlag-R) nach b/d/g/k/p/t und `r` sonst.
- Aussortiert werden Sätze mit Ziffern, Abkürzungen, Fremdwörtern, seltenen Eigennamen und Wortungetümen (`--min-word-freq`), zu lange und fremdsprachige.
- Das Werkzeug meldet am Ende, wie viele Lautpaare und -dreier die Aufnahmen vorher und nachher abdecken. Gilt für jede Sprecherin und jeden Sprecher.
- Diese Sätze ergänzen die Aufnahmen; die Lautbestimmung des **Trainings** muss zur App passen (`PHONEMES = "app"` im Notebook, siehe `docs/EIGENE_STIMME.md`).

### Mehr Aufnahmen: neue Sätze, nicht dieselben noch einmal

Die mitgelieferten 126 Sätze ergeben nur etwa **7 Minuten** (im Schnitt 3,4 s je Satz). Für 30 Minuten brauchst du rund 500 Sätze, für 60 Minuten rund 1000. Für mehr brauchst du **neuen Text**: Dieselben Sätze noch einmal zu sprechen bringt dem Modell
kaum Neues (gleiche Lautfolgen, gleiche Betonung) und verleitet es zum Auswendiglernen. Ein **Buch vorlesen** ist ein guter Weg, wenn du den Text vorher in
Sätze zerlegst:

```bash
python tools/voice/split_text.py buch.txt --out sentences_buch.txt --max 400
python tools/voice/record.py --sentences sentences_buch.txt --out meine-stimme       # gleiche Ausgabe: es geht einfach weiter
```

- `--out meine-stimme` bleibt gleich: neue Aufnahmen werden angehängt (`0127.wav, …`), schon aufgenommene Sätze werden übersprungen.
- `split_text.py` behält Sätze mit 4 bis 28 Wörtern ohne Ziffern, setzt Silbentrennung zusammen und lässt Abkürzungen heil. Mit `--shuffle` bunt gemischt,
  sonst in Textreihenfolge (das ist angenehmer zu lesen, weil man im Zusammenhang bleibt).
- Nimm Texte, die so klingen, wie dein Companion sprechen soll: Dialoge, lockere Erzählung, Briefe, Chat-Sätze; keine Fachtexte oder Gedichte.
  Gemeinfreie Bücher: Projekt Gutenberg (gutenberg.org, „Reiner Text“).
- Spreche **einheitlich**: Das Modell lernt eine Stimme mit einem durchschnittlichen Ausdruck. Wechselnde Stimmungen (flüstern, schreien, sehr traurig) verwischen
  das eher, als dass sie später abrufbar wären. Zum Üben nimm den Ton, den der Companion im Chat meist haben soll.
- Ziel: **45 bis 60 Minuten**. Besser an mehreren Tagen je 20 Minuten, immer mit gleichem Abstand und Pegel.

## 2. Prüfen: `check_dataset.py`

```bash
python tools/voice/check_dataset.py --dataset meine-stimme
python tools/voice/check_dataset.py --dataset fremde-aufnahmen --fix-to meine-stimme-fertig   # Fremdaufnahmen umrechnen
```

Prüft Format, Dauer, Lautstärke und deren Schwankung, Übersteuerung, Stille, fehlende Dateien und den Text, und sagt, ob die Menge reicht.
Lass Fehler vor dem Training beheben: Das Modell lernt auch Rauschen, Klicks und schwankende Lautstärke mit.

## 3. Trainieren mit Piper (Linux oder WSL2 mit NVIDIA-Treiber)

Quelle: `docs/TRAINING.md` im Repository `OHF-Voice/piper1-gpl`. Dort steht der aktuelle Stand; die Befehle hier folgen ihm.
Ein Grafikkarten-Speicher von 8 GB reicht laut Anleitung (Referenz: 24 bis 48 GB).

```bash
sudo apt-get install build-essential cmake ninja-build espeak-ng git python3-dev
git clone https://github.com/OHF-voice/piper1-gpl.git && cd piper1-gpl
python3 -m venv .venv && source .venv/bin/activate
python3 -m pip install -e '.[train]'
./build_monotonic_align.sh
```

Als Ausgangspunkt eine vorhandene Stimme feinabstimmen, am besten **medium** in deiner Sprache (andere Sprachen gehen auch). Die Checkpoints liegen auf
<https://huggingface.co/datasets/rhasspy/piper-checkpoints> (z. B. unter `de/de_DE/…/medium/`). Dann:

```bash
python3 -m piper_tts.train fit \
  --data.voice_name "meine-stimme" \
  --data.csv_path /pfad/zu/meine-stimme/metadata.csv \
  --data.audio_dir /pfad/zu/meine-stimme/wavs/ \
  --model.sample_rate 22050 \
  --data.espeak_voice "de" \
  --data.cache_dir /pfad/zum/cache/ \
  --data.config_path /pfad/zu/meine-stimme.onnx.json \
  --data.batch_size 32 \
  --model.warmstart_ckpt /pfad/zum/checkpoint.ckpt \
  --trainer.max_epochs 2000
```

- `--data.espeak_voice`: `de` für Deutsch, `en-us` oder `en-gb` für Englisch, `fr`, `es`, `it` …
- Bei weniger als etwa 5 Stunden Audio nennt die Anleitung **2000 Epochen**. Mit `--model.warmstart_ckpt` beginnt der Lauf bei Epoche 0 (Gewichte der Ausgangsstimme, frischer Lernplan, der über `--trainer.max_epochs` ausläuft); `--ckpt_path` dient nur zum Fortsetzen eines eigenen Laufs.
  Eine Epoche ist ein Durchlauf durch alle Aufnahmen. Richtwert der Anleitung: auf einer 3090 etwa 25 s je Stunde Audio und Epoche. Auf einer T4 (Kaggle/Colab) ist es deutlich länger, 2000 Epochen sind dort kaum zu schaffen: Zeit je Epoche ablesen und die Epochenzahl passend wählen.
- Vor dem ersten Training das Modul für die Aussprache bauen: `python3 setup.py build_ext --inplace` (sonst `ImportError: cannot import name 'espeakbridge'`).
- Zwischenstände (`.ckpt`) werden regelmäßig gespeichert. Mit einem Zwischenstand exportieren und anhören; oft klingt es schon nach einem Bruchteil der Epochen brauchbar.
- Nur die Stufe **medium** (22.050 Hz) ist ohne weitere Anpassungen unterstützt; sie läuft auch auf älteren Handys flüssig.

Exportieren:

```bash
python3 -m piper_tts.train.export_onnx --checkpoint /pfad/zum/checkpoint.ckpt --output-file /pfad/zu/meine-stimme.onnx
```

Die Konfiguration `meine-stimme.onnx.json` (aus `--data.config_path`) gehört zum Modell, beide Dateien brauchst du im nächsten Schritt.

### Ohne eigene NVIDIA-Grafikkarte: Cloud-Notebook `train_voice.ipynb`

Wer keine NVIDIA-GPU hat, trainiert auf einer gemieteten oder kostenlosen: Das Notebook `train_voice.ipynb` macht Schritt 3 **und** 4 in einem Rutsch
(Piper installieren, deutsche Ausgangsstimme laden, feinabstimmen, nach ONNX exportieren, verpacken, Testsatz anhören, Ergebnis herunterladen).

1. In Kaggle (kaggle.com, kostenloses Konto) oder Google Colab ein neues Notebook anlegen und `train_voice.ipynb` hochladen (*File → Import notebook* bzw. *Datei → Notebook hochladen*).
2. GPU einschalten (Kaggle: *Settings → Accelerator → GPU*; Colab: *Laufzeit → Laufzeittyp ändern → T4*). Bei Kaggle muss für Downloads das Internet im Notebook an sein (dafür ist eine Handynummern-Bestätigung nötig).
3. Die ZIP aus dem **Stimmen-Studio** (Als ZIP exportieren) bereitstellen: Kaggle *Add Input → Upload*, Colab lädt die Zelle selbst hoch. Aus den Aufnahmen vom PC-Skript: `python -c "import shutil; shutil.make_archive('meine-stimme','zip','meine-stimme')"`.
4. Zellen von oben nach unten ausführen; nur Zelle 1 hat Einstellungen (Name, Sprache, Ausgangsstimme, Epochen, Zeitgrenze).
5. Das ZIP mit dem fertigen Stimmenordner herunterladen und wie in Schritt 5 aufs Handy bringen.

Wichtig: **Deine Aufnahmen gehen zum Anbieter.** Die Ausgangsstimme (Thorsten medium, ca. 850 MB) wird aus dem Piper-Checkpoint-Archiv geladen; sie steht bei Epoche 666; das Notebook startet mit `--model.warmstart_ckpt` bei Epoche 0 (Einstellung `EPOCHS`). Die Trainings-, Export- und Download-Zellen konnten **nicht auf einer GPU getestet** werden;
geprüft sind JSON, Syntax und die Hilfsfunktionen (Datensatzprüfung, Verpacken gegen das offizielle sherpa-Paket, Testsatz).

## 4. Verpacken: `package_voice.py`

Macht aus Modell und Konfiguration den Ordner im Format der sherpa-onnx-Pakete (tokens.txt, Metadaten im Modell, Ordnername `de_DE-meine-stimme-medium`).

```bash
pip install -r tools/voice/requirements.txt          # onnx, onnxruntime (und sherpa-onnx für den Testsatz)
python tools/voice/package_voice.py \
  --onnx meine-stimme.onnx --config meine-stimme.onnx.json \
  --name meine-stimme --lang de_DE --int8 \
  --espeak-data pfad/zu/espeak-ng-data \
  --test "Hallo, das ist meine eigene Stimme." --out stimmen
```

- `--int8`: halb so groß und auf älteren Handys schneller, mit kaum hörbarem Verlust (die fertigen sherpa-Stimmen sind ebenfalls int8).
- `--espeak-data`: den Ordner `espeak-ng-data` aus einem sherpa-Paket nehmen (`vits-piper-de_DE-…`); er wird nur für den **ersten** Import auf dem Handy gebraucht.
- `--test` erzeugt `test.wav` im Ordner (am PC anhören, bevor du etwas kopierst; braucht `sherpa-onnx==1.13.8`).

## 5. Aufs Handy

Den Ordner (`stimmen/de_DE-meine-stimme-medium`) kopieren (USB, Download-Ordner). In der App: **Einstellungen → Piper-Stimmen → Stimmenordner wählen…**,
danach im **Companion-Editor** unter **Stimme** auswählen und mit **Anhören** prüfen.

## Hinweise

- **Nur deine eigene Stimme** oder die einer Person, die ausdrücklich zugestimmt hat.
- Die Skripte laden nichts hoch; alles bleibt auf deinem Rechner.
- Lizenz: Piper (piper1-gpl) steht unter GPL-3.0, genau wie espeak-ng. Das Modell, das du trainierst, ist deine Aufnahme-Ableitung; die Lizenz des Ausgangs-Checkpoints (Datensatz-Lizenz) gilt mit.
