# Translate (Karte „Translate“, Android) – Stand und Übergabe

Stand: 03.12.2026, letzter Commit zur Karte `506fb2b` auf `main` (Prüfschritt der OCR). Dieses Dokument ist für die nächste Sitzung gedacht, die hier weitermacht.
Seit 28.11. dazugekommen (jeweils aus AI-Translator portiert): Bildquellen, Pronomen, Anrede du/Sie, Spracherkennung, EPUB-Manifest, Texterkennung mit Fotos
aufrichten und Prüfschritt. Die Apps sind auf dem OnePlus 15 installiert (03.12. 01:57), die OCR dort aber noch nicht ausprobiert.

## Was es ist

Fünfte Karte der unteren Leiste (🌐). Übersetzt Dokumente (TXT, MD, DOCX, PDF, EPUB, HTML) Abschnitt für Abschnitt, **offline auf dem Handy** mit
TranslateGemma 4B (llama.cpp, nur CPU) oder über den Server aus den Einstellungen (LM Studio usw.). Der Algorithmus ist ein Port aus dem Projekt
`gcprogram/AI-Translator` (Ordner `C:\TEMP\Programmieren\AI-Translator`): Abschnitte an Absätzen, **Vorgänger als Kontext statt Überlappung**, Glossar,
Überschriften bleiben, Bilder als `[[Bild n]]`, Restzeit, Wiederholung bei Verbindungsfehlern (3/10/30 s), Fortsetzen nach Abbruch.
**Änderungen an der Übersetzungslogik gehören in beide Projekte** (Kotlin-Tests wurden mitkopiert).

## Wo was liegt

| Was | Datei |
|---|---|
| Kern (reines Kotlin, JVM-testbar) | `android/core/src/main/kotlin/app/aichatmcp/core/translate/` (`Pipeline`, `Chunking`, `Prompts`, `Glossary`, `Images`, `Headings`, `Blocks`, `Eta`, `Languages`, `TranslateBackend`, `LmStudioBackend`, `TranslateConfig`) |
| Tests dazu | `android/core/src/test/kotlin/app/aichatmcp/core/translate/` und `ReaderTest` (Mitlesen) |
| Dateileser und -schreiber (Android: PDFBox, jsoup) | `android/app/src/main/kotlin/app/aichatmcp/translate/` (`DocumentReader`, `Exporters`, `PdfExporter`, `PdfBookmarks`, `PdfTextExtractor`, `TranslateStore`) |
| Ablauf, Zustand, Sitzung | `TranslateViewModel.kt` (Einstellungen in SharedPreferences `translate`, Sitzung `files/translate_session.json`, Bilder `files/translate_images/`) |
| Oberfläche | `ui/TranslateUi.kt`; Karte in `ui/StartBar.kt`; Knopf „Übersetzen…“ an der Dokumentkarte in `ui/ChatScreen.kt` (`DocCard`) |
| Modell auf dem Handy | `local/LocalLlm.kt` → `translateBackend(modelRef, threads)` (Roh-Prompt, ersetzt das Chat-Modell im Speicher, wird nach dem Lauf freigegeben) |
| Modellkatalog | `core/Catalog.kt`, Eintrag `translategemma-4b` (mradermacher, Q4_K_S, 2,4 GB; gleiche Datei wie am PC getestet) |
| Vorlesen / Mitlesen | `core/Reader.kt`, `core/Readable.kt` (`ReadPlan.growing()`), `ChatViewModel` (`liveRead*`, `readTranslation`), Verdrahtung in `MainActivity` (`LiveReadHook`) |

## Verhalten, das man kennen muss

- **Vorlesen nach der Übersetzung:** Knopf „Vorlesen“ → `ChatViewModel.readTranslation` (Klartext, Sprache wird am Text erkannt).
- **Mitlesen** (Schalter „Beim Übersetzen mitlesen“): jeder fertige Abschnitt wird an einen **offenen** `ReadPlan` angehängt. Der `Reader` wartet am Ende
  (`onWaiting`), hängt neuen Text noch während des Sprechens an und endet erst nach `closePlan()` (Übersetzung fertig, abgebrochen, Fehler).
  Holt er die Übersetzung ein: Meldung „warte auf die Übersetzung (ca. N Min.)“ (Schätzung `TranslateViewModel.waitHint`), danach sinkt das Tempo auf
  88 % (`liveFactor`, nicht unter 60 %); bei mehr als 12 Elementen Vorrat steigt es um 5 %.
- **Pause (||)** pausiert nur das Vorlesen, die Übersetzung läuft im Vordergrunddienst (`GenerationService`) weiter. **Stopp (■)** beendet das Mitlesen für den
  Rest der Übersetzung (`liveSuppressed`). Der **Schalter** lässt sich mitten im Lauf aus- und einschalten (`liveSent` merkt, was schon übergeben wurde;
  Rest eines schon übergebenen, aber nicht gesprochenen Abschnitts geht beim Wiedereinschalten verloren).
- **Stimmen:** Erzähler, Frauen, Männer wie beim normalen Vorlesen (`dialogueVoices`), aber nur mit Piper-Erzählerstimme **in der Zielsprache**; Zuordnung der
  Reden je Abschnitt (`ReadPlan.of(..., dialogue = true)`), ohne früheren Kontext, ohne KI-Rückfall.
- Die Karte hält den Bildschirm an, solange übersetzt wird (`keepScreenOn`); im Chat gilt das beim Vorlesen nicht (der Bildschirm sperrt, Vorlesen läuft weiter).
- Standard: Englisch → Deutsch, Modell TranslateGemma wird vorgewählt, wenn vorhanden.

## Stapelübersetzung (Stand 13.12.2026)

Abschnitt „Mehrere Dateien oder einen Ordner übersetzen…“ auf der Karte (`ui/TranslateUi.kt` `BatchSection`, `TranslateViewModel.startBatch`). Übersetzt alle Dokumente
(TXT, MD, DOCX, PDF, EPUB, HTML) nacheinander ohne Eingriff je Datei und speichert jedes; am Ende steht ein Bericht (übersetzt, übersprungen, Fehler, offene Hinweise je Datei).
Kern `core/translate/Batch.kt` (reines Kotlin, Dateien als Pfade „unter/b.txt“; Lesen/Schreiben übergibt der Aufrufer), **1:1 wie `translator/batch.py` im AI-Translator**,
Tests `BatchTest` ↔ `tests/test_batch.py` (gleiche Fälle, gleiche Berichtstexte). Ordnerzugriff über das Storage Access Framework: `translate/TreeFiles.kt` (auflisten mit
Unterordnern, lesen, Unterordner anlegen, schreiben/überschreiben mit `"wt"`).

Festlegungen (gleich am Desktop):
- **Quelle:** ein Ordner (`OpenDocumentTree`, Unterordner per Schalter, Aufbau wird gespiegelt) oder mehrere Dateien (`OpenMultipleDocuments`).
- **Ziel:** frei wählbarer Zielordner; ohne Wahl beim Ordner der Unterordner „Ordner (de)“ **im** gewählten Ordner (am Handy darf die App nur darin schreiben;
  er wird beim Suchen ausgelassen). Bei einzelnen Dateien muss ein Zielordner gewählt werden.
- **Dateiname:** „Name (de).docx“ (Zielsprache in Klammern, wie `suggestedFileName`); zwei Quellen „a.md“/„a.html“ → die spätere „a (html) (de).docx“.
  Format wählbar (TXT/MD/DOCX/PDF/EPUB, Standard DOCX, gemerkt). Vorhandene Ziele bleiben stehen (Schalter „überschreiben“).
- **Übersprungen mit Grund:** Dokumente ohne Text (Scan → einzeln mit Texterkennung), schon in der Zielsprache, Dateien „… (de)“ (frühere Übersetzungen).
  Keine OCR-Rückfrage im Stapel.
- **Glossar:** das gespeicherte (keine KI-Vorschläge). Sprachen, Modell, Kontext, Pronomen, Anrede, Spracherkennung wie eingestellt.
- **Fehler** in einer Datei halten den Lauf nicht an; ist der Server nach allen Wiederholungen nicht erreichbar (`TranslationException.transient`), endet der Lauf
  („Lauf angehalten“). **Abbrechen** wirkt auch mitten in einer Datei; die halbe Datei wird nicht gespeichert, der Bericht nennt sie.
- Die Einzelübersetzung (Abschnitte, Sitzung) bleibt unberührt; der Stapel zeigt nur Status, Fortschritt und Bericht.

**Nur kompiliert und Kern-Tests**, nicht auf dem Gerät geprüft (SAF mit echten Ordnern, Unterordner anlegen, Überschreiben, langer Lauf im Vordergrunddienst).

## Prüfung und Reparatur (Stand 28.11.2026)

Am echten Buch (465 Abschnitte, EN→DE) fielen Abschnitte auf, in denen das Modell Absätze verschluckt, verschoben oder erfunden hatte (ca. 5 %), ohne
dass ein Hinweis kam; die 52 Hinweise „endet ohne Satzzeichen“ waren Fehlalarme (deutsches Schluss-`“`) und kosteten je einen zweiten Durchlauf.
- `Pipeline.kt`: `translationProblems(source, translation)` (Absatzzahl, auffällige Absatzlänge, Satzende, leer), `structureProblem`, `passageReference`
  (Anfang/Ende des Originals als Anhaltspunkt), `repairChunk` (Absatzgruppen ≤ 5 Absätze/900 Zeichen mit rollendem Kontext, sonst Absatz für Absatz).
  Im Lauf ersetzt die Gruppenübersetzung die frühere Zufallswiederholung bei Absatzfehlern. `REPAIRED_PREFIX`/`isOpenNote`: „Repariert: …“ ist kein offener Mangel.
- App: Knopf „Prüfen und reparieren“ (`TranslateViewModel.repair`, geht alle fertigen Abschnitte durch, auch alte), Hinweisliste (`noteList`), Schalter für
  „[PRÜFEN – Abschnitt n: …]“ vor betroffenen Abschnitten im Export (`exportContent`; nicht beim Vorlesen). Alte Fehlalarme werden beim Prüfen entfernt.
- Tests: `RepairTest`. **Auf dem Gerät noch nicht geprüft** (nur Kern-Tests und Kompilierung).
- Gespiegelt in `AI-Translator` (`translator/pipeline.py`, `tests/test_repair.py`); dort fehlen Knopf und Export-Marken noch.

## Sicherungsdatei (Stand 28.11.2026)

Knöpfe „Sitzung speichern…“ / „Sitzung laden…“ auf der Karte (`TranslateViewModel.saveSessionFile/loadSessionFile`, `core/translate/SessionFile.kt`): ZIP `*.aitrans.zip`
mit `session.json` (fertige und offene Abschnitte, Sprachen, Glossar, Version 1) und `images/`. Zum Fortsetzen auf einem anderen Gerät oder am PC (Desktop-Translator
`translator/session.py`, **gleiches Format**; `core/src/test/resources/session_from_desktop.aitrans.zip` stammt von Python). Laden ersetzt die Sitzung und das Glossar, dann „Fortsetzen“.
Die Karte hat außerdem eine Infobox mit Tipps (andere Apps schließen, Ladegerät, Akku-Optimierung aus). Nicht gebaut: automatische Zwischensicherung nach Dokumente.
Auf dem Gerät noch nicht geprüft (Kern-Tests, Kompilierung, Desktop per Tk-Skript).

## Bildquellen (Stand 01.12.2026)

Der Leser (`DocumentReader`) liest eingebettete `data:`-Bilder und lädt verlinkte `http(s)://`-Bilder aus EPUB und DOCX herunter (`ImageCollector.addSource`, `downloadImage`): nur http/https, 20 s und 25 MB je Bild, höchstens 300 Downloads je Dokument; Nicht-Bilder und Fehler werden übersprungen (`failed`, Hinweis am Ende des Laufs). Dieselbe Logik und Tests wie im AI-Translator (dort `ImageSourceTest`, `EpubRemoteImagesTest`). Aus Markdown-Quellen kommen `data:`- und Link-Bilder mit (`![](…)`, `<img>`); Dateiverweise lassen sich über den Dateiwähler nicht auflösen. Der MD-Export schreibt keine Bilder.

## HTML lesen (Stand 13.12.2026)

`DocumentReader.readHtml` (`.html`/`.htm`, 1:1 wie AI-Translator `documents._read_html` und dessen `DocumentReader.kt`): nutzt den EPUB-Kapitelleser
(`epubTags`, Tag-Schleife jetzt `htmlBlocks`, auch für EPUB). Vorher fallen `script/style/nav/aside/form/…`, verborgene Teile (`hidden`, `aria-hidden`,
`display:none`), `role=navigation/banner/…` und reine Linklisten (Menüs, Sprachauswahl, Kategorien) weg; gibt es `<main>` (sonst genau ein `<article>`), zählt nur das.
Listenpunkte ohne verschachtelte Listen (vorher doppelt, auch bei EPUB). Bilder: nur eingebettete `data:`; **Bilder aus dem Netz werden bewusst nicht geladen** (still,
nicht in `failed`), Dateiverweise neben der Seite sind über den Dateiwähler nicht erreichbar und stehen in `failed`. Der Dateiwähler der Karte nimmt `*/*`.
Kein Reader-Test in diesem Projekt (App-Modul ohne Unit-Tests); die Tests stehen im AI-Translator (`HtmlReaderTest.kt`, dort grün). Hier nur kompiliert, nicht auf dem Gerät geprüft.
Das Vorlesen („Read a book“, `core/Documents.kt`) hat einen eigenen HTML-Leser und ist nicht betroffen.

## Pronomen Englisch → Deutsch (Stand 01.12.2026)

Kleine Modelle übersetzen „she“ gelegentlich mit „er“. `Pronouns.kt` (wie `translator/pronouns.py` im AI-Translator): ein Prompt-Satz, wenn der Text nur weibliche Pronomen hat, danach eine deterministische Ersetzung, wenn ein Absatz im Original nur weibliche und in der Übersetzung nur männliche Pronomen hat (Meldung „Repariert: n Pronomen angepasst“). Schalter auf der Translate-Karte (`checkPronouns`, Standard an). Tests: `PronounsTest`.

## Anrede du/Sie (Stand 03.12.2026)

`Address.kt` (wie `translator/address.py` im AI-Translator): Auswahl „Anrede im Deutschen“ in der Karte Translate (automatisch/du/Sie, Einstellung `address`,
Standard automatisch). Bei du/Sie steht ein Satz im Anweisungstext (TranslateGemma je Gesprächszug, sonst im System-Prompt); bei englischem Original nur, wenn
der Abschnitt „you/your/yours/yourself/yourselves“ enthält. Keine Korrektur danach (Verbformen ändern sich mit). Test `AddressTest`. Am echten Modell NICHT geprüft.

## Originalsprache erkennen, Dokumente ohne Text (Stand 01.12.2026)

`LanguageDetector.kt` (wie `translator/langdetect.py` im AI-Translator): vor dem Lauf wird die Sprache aus dem Text bestimmt (Schrift, bei lateinischer Schrift Funktionswörter aus 18 Sprachen,
Stichprobe aus Anfang/Mitte/Ende). Sie überstimmt die Auswahl und wird übernommen; unklar (zu kurz, gemischt, Norwegisch/Dänisch) bleibt die gewählte Sprache; schon in der Zielsprache → Hinweis statt Lauf.
Schalter „Originalsprache aus dem Dokument erkennen“ (Standard an). Ein Dokument aus lauter Bildern (gescannte Seiten, Bilderbuch) meldete früher sofort „Übersetzung abgeschlossen“; jetzt
`NoTextException` mit Hinweis (eine Texterkennung gibt es nicht). Nur an Beispielsätzen geprüft, nicht an echten Büchern.

## EPUB-Aufbau (Stand 02.12.2026)

`DocumentReader.readEpub` liest zuerst den Spine, danach alle weiteren Textdateien aus dem Manifest (ohne `toc`/`nav`/`sommaire`); Textdatei = xhtml/html-Medientyp oder Endung .html/.xhtml/.htm.
Kapitel ohne `<p>`/`<h*>` werden aus Blatt-`<div>`s oder dem `<body>` gelesen, `<br>` im Absatz ist ein Leerzeichen. Gleicher Code wie im AI-Translator (dort `EpubStructureTest`); hier kein eigener Test
(das App-Modul hat keine JVM-Testabhängigkeiten), die Übersetzung kompiliert. Grund: ein Buch mit nur dem Titelblatt im Spine und den Kapiteln nur im Manifest ergab kaum Text.

## Texterkennung / OCR (Stand 02.12.2026)

Gescannte Dokumente (PDF aus Bildseiten, EPUB/DOCX mit Seitenbildern, JPG/PNG, Ordner voller Bilder) werden mit **Tesseract** erkannt
(Tesseract4Android 4.9.0 openmp von JitPack; Repository in `settings.gradle.kts` nur für diese Gruppe). Port aus AI-Translator (dort Desktop
`translator/ocr.py`/`ocr_layout.py` und Translator-App, auf dem Emulator mit echtem Tesseract geprüft):
- Kern `core/translate/OcrLayout.kt` (Zeilen → Fließtext: Absätze, Trennungen, Spalten, Fußnoten, Kopfzeilen, Überschriften), `OcrImage.kt`
  (Hintergrund ausgleichen, Abbildungen suchen, Lage über Funktionswörter `LanguageDetector.functionWords`), `OcrLanguages.kt` (de, en, fr, es, ja, zh, ko;
  tessdata_best). Test `OcrLayoutTest` (gleich wie im Translator).
- App `translate/OcrEngine.kt` (300 dpi, Lage, Sprache an der ersten Seite bestimmen und danach allein benutzen, Abbildungen mit 100 dpi), `OcrDocuments.kt`
  (PDF über `PdfRenderer`, gemischte PDFs: Textseiten über `DocumentReader.readPdfPages`, EPUB/DOCX-Seitenbilder ≥ 700 px, Bildordner in natürlicher Reihenfolge).
- Eigene Karte „OCR“ (seit 17.12.2026; vorher aufklappbarer Abschnitt der Karte Translate; `ui/TranslateUi.kt` `OcrScreen`/`OcrSection`): Sprachen als Chips, „Fehlende Sprachen laden“
  (Dateien in `files/tesseract/tessdata`, Download über `core/Downloader`), Schalter „Gemischte PDFs Seite für Seite prüfen“ (Standard aus) und „Abbildungen
  übernehmen“, „Datei erkennen…“, „Bildordner…“, Ergebnis korrigierbar, „Bilder entfernen“, „Diesen Text übersetzen“ (`TranslateInput.ocr`, die Bilder
  kommen aus `ocrImages`), Speichern in allen Formaten. „Übersetzen“ einer Datei ohne Text fragt (Dialog) und erkennt dann; JPG/PNG werden direkt erkannt.
- **Fotos (Stand 02.12.2026 abends):** Lage und Schräglage werden vor der OCR gemessen (`OcrImage.estimateSkew`: Mittelpunkte buchstabengroßer
  Flecken, Projektionsprofil; die Kamera dreht Aufnahmen senkrecht nach unten oft falsch, EXIF hilft nicht) und die Seite wird um jeden Winkel aufgerichtet;
  Zeilen, die am Rand des Originalfotos enden, gelten als abgeschnitten (`OcrLine.cut`), Spalten daraus fallen weg (`OcrLayout.removeCutColumns`: Streifen
  der Nachbarseite). Im Translator an 9 echten Buchfotos geprüft (PC und Emulator).
- **Nach dem Handytest 03.12. abends (im Translator geprüft, hier nur kompiliert):** „Fehlende Sprachen laden“ ist auch aktiv, wenn nur Wörterlisten fehlen
  (vorher grau → keine Liste, keine Qualität); Knopf „Wörterliste laden“ im Prüfschritt, danach läuft die Prüfung neu. Allein stehende „|“ (Fotorand) fallen in
  `OcrLayout.cleanText` weg. Seitenbild: zwei Finger zoomen, ein Finger verschiebt nur vergrößert (sonst scrollt die Karte), Doppeltipp zoomt auf die Zeile;
  das Bild wechselt jetzt auch bei einer zweiten Erkennung. Mit offener Tastatur und Korrekturkarte nur Bild und Karte.
- **Prüfschritt (Stand 03.12.2026):** nach jeder OCR Qualität (Anteil bekannter Wörter, gesamt und je Seite), Seitenbild mit rot umrahmter Zeile, markierte
  unbekannte Wörter im Textfeld, „◀/▶ Unbekannt“ öffnet eine Korrekturkarte (Wort mit Kontext, „Übernehmen“, „Ist richtig: ins Wörterbuch“, „Überspringen“),
  „Ersetzen…“. Kern `core/translate/OcrCheck.kt` (Test `OcrCheckTest`, wie im Translator), Wörterlisten FrequencyWords (CC-BY-SA 4.0, Häufigkeit ≥ 3) als
  `files/tesseract/words_<code>.txt` (mit „Fehlende Sprachen laden“), eigene Wörter `files/tesseract/eigene_woerter.txt`. Übersetzen einer gescannten Datei endet
  nach der OCR im Prüfschritt (`OcrReviewRequested`, Abschnitt klappt auf); weiter mit „Diesen Text übersetzen“. Im Translator auf dem Emulator geprüft.
- **Nicht geprüft:** alles auf dem Gerät (die App baut nur arm64, kein Emulator). Geprüft: Kompilierung, `assembleDebug` (libtesseract/libleptonica neben
  libaichat_llama ohne Konflikt), Kern-Tests. Speicher: eine 300-dpi-Seite braucht ca. 35 MB als Bitmap.

## Gemessen (OnePlus 15, TranslateGemma 4B Q4_K_S, CPU, 4 Threads)

- „Per Anhalter durch die Galaxis“ (EPUB, DE→EN, 107 Abschnitte à ca. 3.300 Zeichen): 2 bis 3,5 Minuten je Abschnitt, **17 bis 25 Zeichen/s**,
  das ganze Buch gut **4 Stunden**. Ein kleines Dokument (2 Kapitel, 600 Zeichen) in unter 30 s.
- Mit parallel laufendem Vorlesen 6 bis 20 % langsamer (Stichproben). Die englische Stimme liest bei `speech_rate` 1,2 etwa 21 bis 26 Zeichen/s: schneller
  als die Übersetzung (daher die Selbstbremse). Das Mitlesen funktionierte auf dem Gerät (Abschnitt für Abschnitt angehängt, Warten beim Einholen gesehen).
- Qualität: für ein 4B-Modell brauchbar, kleine Schwächen (ein englisches Wort blieb stehen, ein Anführungszeichen in eigener Zeile).

## Noch nicht geprüft (nächste Schritte, in dieser Reihenfolge)

0. **Texterkennung auf dem Handy** (lief noch nie auf einem Gerät): einmal „Fehlende Sprachen laden“ (Sprachdateien und Wörterlisten), dann Datei und Bildordner
   erkennen, Prüfschritt (Seitenbild, Korrekturkarte, Tastatur, Wörterbuch), Rückfrage beim Übersetzen einer Datei ohne Text, Speicher bei langen PDFs.
   Vergleich: Die Translator-App liefert an den 9 Buchfotos aus AI-Translator (`2026-12-02 Scantest/`) 97 % bekannte Wörter.
1. **Auf dem Handy:** Wartemeldung mit Schätzung und Selbstbremse (`liveFactor`) tatsächlich beobachten; Pause lässt die Übersetzung weiterlaufen; Schalter aus/an mitten im
   Lauf; Stimmenwechsel beim Mitlesen (Piper-Stimmen für die Zielsprache in den Einstellungen setzen); Anruf während des Wartens.
2. **Export aus der App:** DOCX, PDF (Lesezeichen), EPUB, MD, TXT; mit Bildern (EPUB/DOCX/PDF); Datei im Dateimanager öffnen.
3. Längere Dokumente, PDF mit Bildern, Server-Modus, Fortsetzen nach Abbruch/Neustart, Knopf „Übersetzen…“ an der Dokumentkarte, Glossar-Feld.
4. Nicht mitgenommen aus dem Translator: `IoTest` (Dateileser/-schreiber), Glossar-Bildschirm mit mehreren Glossaren, Abschnitt einzeln neu übersetzen,
   Übersetzung bearbeiten, Suchen/Ersetzen, Bildvorschau, KI-Glossarvorschlag für Chat-Modelle (hier nur das Textfeld und TranslateGemma).

## Ideen

- **Merkliste des Besitzers:** durchsuchbares PDF (Scan mit unsichtbarer Textebene) als Export der Texterkennung; zuerst in AI-Translator, dann hier.
- OCR: Bildordner werden seit 18.12. nach gedruckter Seitenzahl sortiert (`OcrLayout.pageOrder`, `OcrImage.pageNumberBoxes`, `OcrDocuments.recognizeImages`; Seiten ohne Zahl in die nächste freie Nummer).
- OCR: Tesseract4Android liest Ziffern im Seitenzusammenhang manchmal falsch („3. Kapitel“ → „5. Kapitel“, Seitenzahl 63 → 65). Seitenzahl-Ausschnitte
  laufen mit `PSM_SINGLE_WORD`; Zeilen mit Ziffern werden mit `PSM_SINGLE_LINE` einzeln nachgelesen (`OcrEngine.rereadDigits`), übernommen nur Ziffern an
  gleicher Stelle (`OcrLayout.fixDigits`, Test in `OcrLayoutTest`). Geprüft in der Translator-App im Emulator; hier nur kompiliert und Kern-Tests.
- OCR: gewölbte Seiten werden seit 17.12. entzerrt (`OcrDewarp.kt`, Gegenstück `translator/dewarp.py`; Engine misst je Seite und rückt auch Vorschau/Abbildungsbild gerade). Perspektive bleibt offen. Initialen werden neu erkannt (`OcrLayout.findInitials/applyInitial`, `setRectangle`).
- **Schnellerer Start des Mitlesens:** der erste Abschnitt ist 3.300 Zeichen groß, das Vorlesen beginnt erst nach 2 bis 3 Minuten. Ein kleiner erster Abschnitt (z. B. 800 Zeichen)
  würde das auf unter eine Minute drücken.
- **Tempo:** llama.cpp mit weiteren ARM-Befehlssätzen (i8mm/SME auf dem Snapdragon 8 Elite Gen 5) oder GPU (OpenCL/Adreno, braucht Q4_0-Quantisierung); eine NPU-Fassung von
  TranslateGemma habe ich nicht gefunden. Gemma 4 E4B als Vergleich (allgemeines Modell, kein Übersetzer).
- Tempo der Stimme: Standard 1,2 passt für Deutsch; für Englisch ist es zu schnell (Einstellungen → Stimmen → Geschwindigkeit).

## Tests und Arbeitsweise

- Kern: `cd android && ./gradlew :core:test` (650 Tests, alle grün, 13.12.2026). App: `./gradlew :app:assembleDebug`, installieren mit `adb -s <Seriennummer> install -r app/build/outputs/apk/debug/app-debug.apk`
  (Daten bleiben). Das Handy des Besitzers ist ein OnePlus 15 (`adb devices`: `3B15CW00TA200000`); es ist sein echtes Gerät mit persönlichen Daten: nur mit seiner Zustimmung installieren, im
  Dateiwähler nicht in seinen Ordnern stöbern (Suche nach dem Dateinamen reicht), Testdateien danach löschen.
- Handy-Bedienung per adb: Bildschirm entsperrt halten (sonst nichts bedienbar), `uiautomator dump` zeigt keine Schubladen/Menüs des Systemdialogs (dort Screenshot), Koordinaten des
  Screenshots mal 1,08 = echte Pixel. Fortschritt der Übersetzung ohne Oberfläche: `adb exec-out run-as app.aichatmcp cat files/translate_session.json` (fertige und offene Abschnitte).
  Modelle liegen unter `/sdcard/Android/data/app.aichatmcp/files/models/`.
- Windows/Git Bash: `adb push` braucht `MSYS_NO_PATHCONV=1` und den Windows-Pfad (`C:/...`) für die lokale Datei; sonst wird `/sdcard` zu `C:/Program Files/Git/sdcard`.
- Stolpersteine im Code: Compose-`Text` im Paket `app.aichatmcp.ui` ist der übersetzende (nicht `material3.Text` importieren); Property-Setter und gleichnamige Funktionen kollidieren in Kotlin
  (`setX` gegen `private set`); `ReaderTest.kt` enthält zwei Klassen (`ReaderTest`, `ReaderInterruptionTest`) mit verschiedenen Fakes; im Arbeitsbaum haben ältere Dateien teils CRLF (der Index ist LF):
  Dateien mit Skript bearbeiten und die Zeilenenden erhalten.
- Regeln des Besitzers: kein Name/keine E-Mail in Code, Commits, Doku; Commit-Nachrichten englisch mit Co-Authored-By-Zeile, Kommentare/Oberfläche deutsch; LF; bei grünen Tests committen und pushen;
  `meine-stimme.zip` im Wurzelordner gehört dem Besitzer (nicht hinzufügen).
