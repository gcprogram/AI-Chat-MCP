# AI-Chat-MCP

Offline-Chat-Client mit „Persönlichkeit“ (Companion) für lokale Modelle über LM Studio – oder jeden
OpenAI-kompatiblen Endpunkt (die Server-URL ist frei einstellbar, daher auch Online-Dienste).
Der Android Client läuft komplett lokal auf dem Phone. Nur lokale Modelle nehmen, die klein genug sind.

![Android-App: Chat mit Tagesupdate (Nyx), Vollbild-Ansicht der Companion-Bilder (Oma Gerda, Rhett Noir) und der Companion-Editor](docs/img/android-app.jpg)

*Die Android-App: Chat mit Tagesupdate, ein Tipp auf das Profilbild öffnet es im Vollbild, rechts der Companion-Editor.*

## Start

```bash
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
python main.py
```

In den Einstellungen die Server-URL (z. B. `http://127.0.0.1:1234/v1`) und den API-Token eintragen (LM Studio verlangt ihn: Developer-Einstellungen),
„Modelle laden“, Modell wählen. Enter sendet, Shift+Enter ist ein Zeilenumbruch.

## Companions (Persönlichkeiten)

Jede Datei in `companions/*.char` ist ein Companion (`name`, `description`, `language`, `greeting`, `rules`, `avatar`,
`tools`). Über **Companions…** werden sie im Programm angelegt, bearbeitet, gespeichert und gelöscht; das
Auswahlfeld in der Werkzeugleiste wechselt den aktiven Companion. Das **Avatar-Bild** (mit Pillow
alle gängigen Formate) wird quadratisch zugeschnitten und als JPEG in Base64 **in der Companion-Datei** gespeichert
(Feld `avatar_data`, höchstens 100 KB: je nach Bild 512 bis 768 Pixel, kleine Bilder werden nicht hochgerechnet; ein Klick auf das Bild öffnet es größer): Companion und Bild bleiben beisammen, auch beim Weitergeben und beim Export aus der App. Im Editor lässt
sich jederzeit ein anderes Bild wählen (es ersetzt das alte) oder das Bild entfernen. Ältere Companions mit `avatar` (Datei in `companions/avatars/`)
laden weiter; `python tools/embed_avatars.py --auto` bettet sie ein und ordnet lose Bilder im Ordner (`Zero.png` → `zero.json`) per Namen zu.
Oben rechts wird das Bild angezeigt (Klick: größere Ansicht, Esc oder Klick schließt); ohne Bild gibt es einen Platzhalter.
Aus den Feldern entsteht der System-Prompt (`chat_app/persona.py`): Er legt fest, wer „ich“ und wer „du“ ist,
verbietet Protokollzeilen, Monologe und Floskeln und wird bei jeder Anfrage mitgesendet, aber nie angezeigt.

### Buchprojekte und gemeinsame Geschichten sichern (Android)

Jede Änderung an einem Buch speichert die App selbst. Unter **Schreiben** lässt sich ein Projekt außerdem als Datei **sichern** (`*.aibook.json`, mit Handlung, Figuren, Plan, Welt und allen Kapiteln) und
später oder auf einem anderen Gerät wieder **laden**, um weiterzuschreiben. Laden legt immer einen neuen Eintrag an. Löschen fragt vorher nach.

Für **gemeinsame Geschichten** gilt dasselbe (`*.aistory.json`, mit Figurenblättern, Kapitelplan, Welt und allen Beiträgen; fehlt ein Companion auf dem anderen Gerät, geht es trotzdem weiter, nur ohne sein Bild und seine Stimme).
In der geöffneten Geschichte steht oben 💾: dort lässt sie sich sichern oder zum Lesen als Markdown, DOCX, Text, EPUB oder HTML speichern.

### Welten und Plot-Regeln (Android)

**Schreiben → Welten und Plot-Regeln**: Eine Welt hält fest, was in ihr immer gilt („Nur Silber verletzt Werwölfe“, „Geister erscheinen zur Geisterstunde“), und
**Plot-Muster**: wie eine Begegnung abläuft, Schritt für Schritt (Unbehagen → Zeichen → der Stift rollt zur Wand → die Tür schlägt zu → Raureif → Gestalt in der Ferne → Schrei → Kampf oder Flucht).

- **Selbst schreiben** oder mit dem Beispiel *Geister und Horror* anfangen.
- **Aus einem Buch lesen:** Buch hinzufügen, Frage oder Thema eintragen, dann *Frage stellen*, *Weltregeln suchen*, *Typisches Muster* (was mehrere Szenen gemeinsam haben) oder
  *Sub-Plot* (der Ablauf einer einzelnen Szene). Zitate aus dem Buch belegen die Funde; übernommen wird nur, was du bestätigst.
  Eine Antwort lässt sich auch direkt weiterverwenden: *Als Regeln übernehmen* oder *Als Muster übernehmen* darunter antippen, prüfen, ändern, bestätigen.
- **Anwenden:** In einer neuen Geschichte oder einem neuen Buch die Welt wählen und Muster antippen. Sie verteilen sich auf die Szenen oder Kapitel; „von“ und „bis“ lassen sich ändern.

Das Buch bleibt auf dem Handy. An das gewählte Modell gehen nur die Stellen, die zur Frage passen, und beim Schreiben nur Regeln und Schritte, nie der Originaltext.

### Companion aus einer Figur (Android)

Companions → **„+ Figur aus Buch, Film oder Manga…“**:

- **Aus einem Buch:** Datei laden (EPUB, PDF, DOCX, TXT, MD, HTML), die App listet die Figuren mit der Zahl ihrer Nennungen. Ein Tipp auf eine Figur, und das
  Modell liest die Stellen über sie: Beschreibung, Eigenschaften (z. B. schüchtern, dominant, Höhenangst) mit wörtlichem Zitat als Beleg, Sprechweise, typische
  Sprüche. Als Bild lassen sich die Abbildungen des Buches oder ein eigenes Bild wählen.
- **Aus dem Netz:** Name und Werk eingeben; gesucht wird bei AniList (Manga, Anime) und Wikipedia, auf Wunsch auch über die Websuche. Schneller, aber ungenauer.

Vor dem Anlegen steht das ganze Blatt zum Prüfen und Ändern da; Eigenschaften ohne Beleg sind rot markiert. Je stärker das Modell, desto besser: Ein 4B-Modell
macht dabei deutlich mehr Fehler als ein 14B.

Unter **Schreiben → Neues Buch** lassen sich bis zu vier Companions als **Hauptfiguren** wählen; Handlung und Figurenliste übernehmen Name, Wesen und Sprechweise.

### Charakterkarten (SillyTavern, Chub, aicharactercards.com, RisuRealm …)

**Karte importieren…** (PC) bzw. **Laden → Datei importieren** (App) liest die üblichen Charakterkarten: ein PNG mit eingebetteten
Daten (Textblock `chara` = Version 2, `ccv3` = Version 3) oder dieselben Daten als JSON (auch V1 und Pygmalion). Das Bild
wird zum Avatar, Beschreibung, Wesen, Ausgangslage, Begrüßung und Beispieldialoge bekommen eigene Felder; alles andere
(Autor, Schlagwörter, Lorebook, eigener System-Prompt der Karte …) bleibt in `card` erhalten und geht beim Export wieder mit.
Platzhalter wie `{{char}}` und `{{user}}` bleiben in der Datei und werden erst im Prompt durch die Namen ersetzt; die
mitgelieferten Companions nutzen sie auch (z. B. „Guten Tag, {{user}}.“ in der Begrüßung). Werkzeuge
sind bei importierten Figuren aus (sie kosten Kontext); man schaltet sie im Editor gezielt ein. Bringt eine Karte aus einer Datei
eigene Werkzeuge mit (von dieser App exportiert), fragt der Import, ob sie übernommen werden sollen; bei Karten aus dem Netz nie.
Das Bild lässt sich danach wie bei jedem Companion austauschen, die Texte bleiben dabei unverändert.
**Von Adresse…** (App: **Erstellen → Web-Companion**) lädt eine Figur direkt: die Seite einer Figur bei Chub, aicharactercards.com, RisuRealm oder Pygmalion,
oder ein Link auf eine PNG-/JSON-Karte (JanitorAI nicht: dort die PNG herunterladen). Bei Chub wird zuerst die fertige PNG-Karte vom
Bildserver geladen, das geht ohne Anmeldung.
**Chub durchsuchen…** sucht Figuren bei Chub (ohne Anmeldung) und importiert den gewählten Treffer. Der **Inhaltsfilter** ist
standardmäßig an: Er blendet NSFW-Figuren aus (Kennzeichen des Servers plus NSFW-Bild/-Schlagwort); abschalten geht per Häkchen.
**Zugangsdaten…** speichert den eigenen Chub-API-Schlüssel **verschlüsselt** (PC: Windows-DPAPI, Datei `credentials.bin`, an das
Windows-Konto gebunden; App: Android Keystore). Er wird nur an `api.chub.ai` geschickt und nie angezeigt.
**Als PNG-Karte exportieren** (App: **Exportieren**, Ordner `Documents/AIChatMCP/companions`) schreibt immer zwei Dateien: die **PNG-Karte** im Format
von SillyTavern/Chub (V2 und V3) und dieselbe Karte als lesbaren Text (**`.aichar`**, JSON; für SillyTavern in `.json` umbenennen). Was nur diese App
kennt (Regeln, Sprache, Stimme, Geschlecht, Werkzeuge samt Freigaben, Tagesupdate, „Nudge me“), steht unter `extensions.ai_chat_mcp`: andere Programme
beachten es nicht, beim erneuten Import kommt es zurück. Die Namen der Werkzeuge sind dort lesbar; vor dem Hochladen einer Karte daran denken.
Die ausgearbeiteten Companions liegen als solche Karten in `companions/karten/`; `python tools/export_cards.py` schreibt sie neu.
**Nur das Bild** (App) speichert `<Name>_nochar.png` ohne Figur.
Der Editor zeigt die geschätzte Länge der Figur. Braucht sie mehr als ein Fünftel des Kontexts, bietet der Import an, sie zu kürzen;
**Kürzen (KI)** und **Verbessern (KI)** lassen das eingestellte Chat-Modell die Figur für kleine Modelle umschreiben
(Ergebnis steht im Formular und gilt erst nach „Speichern“).

### Zufalls-Charakter und „Nudge me“ (App)

**Companions → Erstellen → Zufalls-Charakter**: Das Modell erfindet eine Figur mit Name, Vorgeschichte, Wesen und Begrüßung. Eigenschaften, Geschlecht und
Welt (real/Fantasie) lassen sich vorgeben oder leer lassen; angelegt wird sie erst nach der Vorschau.
**Nudge me** (im Formular eines Companions): Schreibst du nach begonnenem Gespräch eine gewählte Zahl von Stunden oder Tagen nicht, meldet sich der Companion
mit einer Benachrichtigung. Er fühlt sich alleingelassen, und das steigert sich: erst zaghaft, dann deutlich getroffen, beim dritten Mal bricht es heraus.
Ob er fleht, wütend wird, sich kalt abwendet oder die Beziehung beendet, folgt aus seinem Wesen; im Feld **Wesen** lässt es sich beschreiben. Danach schweigt er,
bis du wieder schreibst, und dann erinnert er sich daran. Am App-Symbol und in der Companion-Übersicht steht die Zahl der ungelesenen Nachrichten (ob Zahl
oder Punkt, entscheidet der Startbildschirm des Handys). Zwischen 22 und 8 Uhr kommt nichts. Den Text schreibt das
Server-Modell; ohne Verbindung oder mit einem Modell auf dem Handy kommt ein vorbereiteter Satz.

## Wiederholungen bei kleinen Modellen

Kleine Modelle (4B) übernehmen ihre eigenen Formulierungen aus dem Verlauf und hängen jeder Antwort dieselbe
Schlussfrage an. Dagegen wirken mehrere Ebenen zusammen:

1. **Sampling** (Einstellungen): `top_p`, `frequency_penalty`, `presence_penalty`, `repeat_penalty`.
   `repeat_penalty` ist eine LM-Studio-Erweiterung – bei Online-Diensten auf 0 setzen (wird dann nicht gesendet).
2. **Prompt**: Regeln gegen Floskeln, immer gleiche Schlusssätze und Markup.
3. **Bereinigung** (`chat_app/reply.py`): Bevor eine Antwort im Verlauf landet, werden Sätze gestrichen, die schon in
   dieser oder den letzten Antworten standen (Wortfolgen-Ähnlichkeit), Markup-/Rollenfragmente (`<h1>User:`) samt
   Rest abgeschnitten, Textschleifen gekürzt und abgebrochene Sätze entfernt. So sieht das Modell seine
   Wiederholungen nicht mehr und macht sie nicht nach. Erkennbare Schleifen brechen schon beim Streamen ab.

## Chats speichern und laden

**Chat speichern…** schreibt JSON (vollständig, inkl. Companion und Werkzeugaufrufen) oder Text („Name: Text“) nach
`chats/`. **Chat laden…** liest beides (auch ältere Text-Exporte); der passende Companion wird gewählt. Geladene
Werkzeugaufrufe sind reiner Verlauf und werden **nie** erneut ausgeführt. Eine unbeantwortete letzte Frage landet
im Eingabefeld.

## Werkzeuge (MCP)

Kleine Modelle beherrschen kein Function-Calling. Stattdessen steht im System-Prompt, dass das Modell für einen
Aufruf **eine Zeile in diesem Format** schreiben soll:

```
[[mcp:NAME|ARGUMENT]]            Ich suche kurz. [[mcp:web-search|KI Nachrichten heute]]
[[mcp:NAME|ARG1|ARG2]]           mehrere Argumente mit | trennen (Reihenfolge wie in der Werkzeugliste)
[[mcp:NAME]]                     ohne Argumente
```

Das Programm beobachtet die Ausgabe: Beim ersten vollständigen Marker wird die Antwort abgebrochen (alles danach
wäre ein vom Modell erfundenes Ergebnis), das MCP-Werkzeug ausgeführt und das Ergebnis als nächste Nachricht
zurückgegeben; das Modell antwortet dann darauf (höchstens „Max. Werkzeugaufrufe“ pro Nachricht). Fehler (unbekanntes
Werkzeug, fehlendes Argument) gehen ebenfalls als Ergebnis zurück, damit das Modell es neu versuchen kann.
Der Parser ist tolerant: Groß-/Kleinschreibung, `_` = `-`, Anführungszeichen, `key=value`, JSON-Objekt,
`[mcp/name:{...}]`. Ergebnisse werden gekürzt (`tool_result_chars`), Marker darin entschärft (kein Aufruf per
Webseiten-Inhalt), und standardmäßig fragt das Programm vor jedem Aufruf nach.

**Einrichtung**: `examples/mcp_servers.example.json` nach `mcp_servers.json` kopieren (Format wie bei Claude
Desktop, `mcpServers` oder `servers`; stdio-Server mit `command`, HTTP-Server mit `url`, siehe unten). Pro Werkzeug kann ein kurzer deutscher `alias`, `hint`,
`example` und die sichtbaren `args` angegeben werden – je einfacher, desto zuverlässiger das kleine Modell.
Dann in **Companions…** die Werkzeuge pro Companion ankreuzen; sie erscheinen im Prompt mit Beispielzeile. Die zweite
Checkbox **ohne Rückfrage** genehmigt ein Werkzeug für diesen Companion vorab (`approved_tools` in der Persona-Datei):
Es läuft dann ohne Dialog, auch bei vielen Aufrufen hintereinander (z. B. TV-Programme durchschalten). Nicht genehmigte
Werkzeuge fragen weiter nach (globale Einstellung bzw. `confirm` des Alias); die Vorab-Genehmigung gewinnt gegen beides.
`examples/demo_mcp_server.py` (Uhrzeit, Rechnen) dient zum Ausprobieren.

**Namen und Beschreibungen sind englisch** (Alias, `hint`, `example`, Parameter, Prompt-Abschnitt "Tools:"): kleine Modelle folgen englischen Anweisungen zuverlässiger, und der Aufruf bleibt unabhängig von der Chat-Sprache.

### HTTP-Server (Streamable HTTP)

Statt eines Unterprozesses (`command`) kann ein Eintrag einen MCP-Server über HTTP ansprechen (`url`) – z. B. im Heimnetz
oder die Fernbedienungs-App auf dem Handy direkt, ohne stdio-Bridge:

```json
"remote": {"url": "https://192.168.1.20:8443/mcp", "headers": {"Authorization": "Bearer ${BROADCAST_REMOTE_TOKEN}"},
           "cert": "~/.broadcast-remote/cert.pem", "raw": false}
```

| Feld | Bedeutung |
|---|---|
| `url` | Endpunkt des Servers (`https://…`; `http://` nur für localhost, Heimnetz-Adressen und `.local`) |
| `headers` | zusätzliche Header; `${NAME}` wird aus der Umgebungsvariable eingesetzt, der Token steht also nie in der Datei. Fehlt die Variable, steht ihr Name in der Fehlermeldung |
| `cert` | Zertifikat (PEM) eines selbst signierten Servers. Geprüft wird sein **öffentlicher Schlüssel** (Pinning), nicht das Zertifikat: ein neu ausgestelltes Zertifikat desselben Schlüssels (die App tut das bei neuen IP-Adressen) gilt weiter, Name und Laufzeit zählen nicht. Ohne Angabe gelten die System-Zertifikate |

**Handy per USB** (z. B. im Hotel-WLAN, wo Geräte sich nicht sehen): `adb -s <Seriennummer> forward tcp:8443 tcp:8443`, dann
`"url": "https://127.0.0.1:8443/mcp"`. Das Zertifikat der Fernbedienungs-App enthält `127.0.0.1`. Die App stellt es beim Wechsel
der WLAN-Adresse neu aus (gleicher Schlüssel, das stört nicht). Bei „gehört zu einem anderen Schlüssel“ (App neu
installiert oder Daten gelöscht, auch ein altes Zertifikat von einem anderen Handy) das aktuelle holen (über den Forward
`ssl.get_server_certificate(("127.0.0.1", 8443))`, per Kabel also vertrauenswürdig) und als `cert` eintragen. Die
Forward-Regel gilt nur, solange adb läuft und das Handy angesteckt ist.

`raw`, `tools`, `disabled` und die Aliase funktionieren wie bei stdio. Antworten als JSON oder als SSE-Strom werden
verstanden; läuft die Sitzung auf dem Server ab (Neustart), meldet sich der Client einmal selbst neu an. Weiterleitungen
werden nicht verfolgt, damit der Token nicht an einen fremden Host geht. Verbindungsfehler (Handy aus, falsches WLAN)
erscheinen wie bei stdio in der Statuszeile; die übrigen Server laufen weiter.

### Aliase (Kurznamen)

Je kürzer und einfacher das, was das Modell schreiben muss, desto zuverlässiger. Im Block `aliases` von
`mcp_servers.json` wird ein Kurzname auf einen echten MCP-Aufruf abgebildet; das Modell sieht nur den Kurznamen:

```json
"aliases": {
  "tv-p1": {"server": "remote", "tool": "send", "args": {"code": "0x11"},
            "hint": "TV key P1", "result": "discard", "status": "TV: P1"},
  "weather": {"server": "weather", "tool": "forecast", "params": ["place", "day"], "defaults": {"place": "Berlin"},
              "hint": "Weather forecast for today or tomorrow", "result": "show", "confirm": false}
}
```

Fernbedienung als **ein** Werkzeug (die Taste ist das Argument, wie der Ort beim Wetter), ohne Codes und ohne je einen Alias pro Taste:

```json
"aliases": {
  "use": {"server": "remote", "buttons": true, "hint": "Remote control of the TV, video player and Blu-ray player"},
  "tv-demo": {"macro": ["use|P1", 3, "use|off"], "hint": "Short TV demo"}
}
```

Das Modell schreibt `[[mcp:use|P3]]` oder `[[mcp:use|off]]`. Die Beschriftungen holt sich die App beim Start vom Server (Werkzeug `buttons`), sie
stehen automatisch im Prompt (`Buttons: P1, P2, …, off`) und werden beim Aufruf geprüft (Fehlermeldung mit der Liste der erlaubten Tasten).

**Pro Companion nur ein Teil der Tasten:** In der Companion-Datei steht `"tool_choices": {"use": ["P1", "P2", "off"]}` (im Editor: „Erlaubte Tasten“,
leer = alle). Nur diese sind im Prompt sichtbar und nur diese werden ausgeführt. Im Editor lässt sich ein Companion für jedes Werkzeug der
Konfiguration einrichten, auch wenn der Server gerade nicht läuft (es gilt, sobald er wieder da ist).

**Mehrere Fernbedienungen, Beispiele, Makros der Fernbedienung (26.11.2026):** Die Broadcast-Remote-App kann mehrere Fernbedienungen (Profile) nachbilden. Mit den Werten `profiles` und `switch` neben den Tasten liest das Modell sie und wechselt: `[[mcp:use|profiles]]`, `[[mcp:use|switch|video]]`; danach liest die App die Tasten neu, und das Ergebnis (neue Tastenliste) geht ans Modell. Beispieltexte je Taste (`example`) und Makro-Tasten (`"macro": true`, in der Fernbedienungs-App ohne JSON anlegbar) kommen vom Server und stehen im Prompt als `Buttons: P1 (ZDF), HDMI1 (TV auf HDMI1)`; das Beispiel `[[mcp:use|P1|3.5]]` baut der AIChat selbst. Der Alias heißt `use` (kurz, passt für TV, Video und Blu-ray). Im Companion-Editor: **Cleanup** wählt alle Werkzeuge des Companions ab, **Reload MCPs** startet die Server neu und liest alle Werkzeuge und Tasten neu; was der Companion freigeschaltet hat, bleibt, Neues kommt deaktiviert dazu.

**Aliase vom Server lesen** (statt von Hand abzuschreiben): PC `set PYTHONPATH=. && python -m chat_app.server_import remote --prefix tv- [--dry-run]`,
Android: Werkzeuge → „Werkzeuge von einem Server lesen“. Bei einer Fernbedienung entsteht ein Alias mit `"buttons": true`, sonst je Werkzeug ein Alias; Vorhandenes wird nicht verändert, beim Server wird `"raw": false` gesetzt. Die Hinweise (`hint`) danach anpassen.

| Feld | Bedeutung |
|---|---|
| `server`, `tool` | echtes MCP-Werkzeug (Pflicht, außer bei `button` und `macro`) |
| `buttons` | `true`: **alle** Tasten einer Fernbedienung (Server mit den Werkzeugen `buttons` und `send`, z. B. Broadcast-Remote) in einem Alias; die Taste ist das Argument (`[[mcp:use\|P1]]`, `off` ruft das Werkzeug `off` auf) |
| `button` | genau eine Taste **mit ihrer Beschriftung**: `{"server": "remote", "button": "P1"}`. Der Code kommt vom Server (`buttons`), er steht nicht noch einmal in `mcp_servers.json`; Standard `result: discard`, `status` = Beschriftung. Auch Hex-Code (`"0x11"`) geht |
| `macro` | mehrere Aufrufe nacheinander: `{"macro": ["tv-p1", 3, "tv-off"], "hint": "…"}`. Ein Schritt ist ein Alias (mit Argumenten: `"alias\|Argument"`) oder eine Zahl = Pause in Sekunden (1–60, auch `{"wait": 3}`); höchstens 20 Schritte, keine Makros in Makros, der erste Fehler beendet das Makro; Standard `result: discard` |
| `args` | feste Argumente, die das Modell nicht sieht und nicht ändern kann |
| `params` | Argumente, die das Modell schreibt (Reihenfolge = Reihenfolge im Marker); ohne Angabe alle, die nicht in `args` stehen |
| `defaults` | Ersatz für fehlende Argumente (das Argument wird dadurch optional) |
| `hint`, `example` | Zeile im Prompt (je kürzer, desto weniger Kontext) |
| `result` | `model` (Standard): Ergebnis geht ans Modell, das darauf antwortet · `show`: Klartext im Chat, keine zweite Modellrunde (spart Kontext, nichts wird verfälscht) · `discard`: Ergebnis verwerfen, nur Statuszeile `status` · `both`: Klartext im Chat **und** das Modell bekommt das Ergebnis und antwortet darauf (Folgefragen wie „Brauche ich eine Jacke?“ klappen; bei `show` sieht ein kleines Modell nur eigene Aufrufe im Verlauf und ruft das Werkzeug erneut auf) |
| `remember` | Ergebnis (bei `discard` der Status) dem Modell mit der nächsten Nutzernachricht zeigen; Standard: `true` bei `show`, sonst `false` |
| `confirm` | `true`/`false` überstimmt die globale Rückfrage-Einstellung für diesen Alias |

Fehler eines Werkzeugs gehen immer ans Modell, egal welcher `result`. Pro Server blendet `"raw": false` die rohen
MCP-Werkzeuge aus (nur die Aliase sind dann sichtbar); Aliase auf Server mit `"disabled": true` werden übergangen.
Die Aliase erscheinen im Companion-Editor wie alle anderen Werkzeuge.

### Werkzeug-Modus pro Companion: Textmarker oder nativ

Im Companion-Editor (**Werkzeug-Modus**) wählst du, wie das Modell Werkzeuge aufruft:

- **Textmarker** (Standard, für kleine Modelle): der Prompt erklärt `[[mcp:NAME|ARG]]` (siehe oben).
- **Nativ**: die Werkzeuge gehen als Parameter `tools` der Chat-API (`/v1/chat/completions`) mit; das Chat-Template des
  Modells setzt sie in das Format ein, auf das das Modell trainiert ist. Das funktioniert nur mit Modellen, die
  Tool-Calling können (LM Studio kennzeichnet sie). Die Aliase halten die Beschreibung klein: feste Argumente
  (`args`) sehen Modell und Schema nicht, oft bleibt höchstens ein Parameter.

Alles andere bleibt gleich: Aliase, `result` (`model`/`show`/`discard`), `confirm`, Aufrufgrenze, nie erneut
ausführen beim Laden. Intern werden native Aufrufe im Verlauf und in gespeicherten Chats als lesbarer Marker
abgelegt (`Ich schaue nach. [[mcp:weather|Berlin]]`); für die Anfrage werden sie wieder zu `tool_calls` und
`tool`-Nachrichten, ausgeführt wird mit den echten JSON-Argumenten. Pro Antwort wird nur der erste Aufruf bearbeitet.
Ein Aufruf ohne Ergebnis (abgebrochen) wird beim nächsten Senden zu normalem Text. Lehnt der Server den Parameter
`tools` ab, erscheint seine Fehlermeldung – dann den Companion auf Textmarker stellen.

### Mitgelieferte Server (`servers/`, nur Standardbibliothek, ohne API-Schlüssel)

- `weather_server.py` (Alias `weather`, `weather-past`): `forecast` (today/tomorrow/day after tomorrow, stündlich, wttr.in) und
  `historical` (Open-Meteo-Archiv). Das Datum darf `yesterday`, `day before yesterday`, `2020-11-25`, `25.11.2020` oder
  `25.11.` heißen (deutsche Wörter wie `gestern` gehen auch) – das rechnet der Server, nicht das kleine Modell. Ein Ort
  wie `Langen` kann mehrdeutig sein: `Langen, Hesse` wählt beim Archiv den passenden Treffer. Ausgabe englisch.
- `websearch_server.py` (Alias `websearch`): `search` liefert Titel, Adresse und Auszug. Zuerst über **SearXNG** (eigene Metasuche,
  fragt Google, Bing, DuckDuckGo, Brave, Wikipedia …), sonst über die HTML-Ausgabe von DuckDuckGo. DuckDuckGo schickt Programmen
  inzwischen oft eine Bot-Abfrage statt Treffern; die Websuche meldet das dann, statt eine leere Seite zu liefern.
  **SearXNG einrichten** (einmalig, braucht Docker Desktop): `powershell -File tools\searxng\start_searxng.ps1`. Danach läuft es unter
  `http://127.0.0.1:8888`; der PC findet es von selbst. Andere Adresse: `"searxng": "http://…"` im Eintrag `websearch` der
  `mcp_servers.json` (oder Umgebungsvariable `SEARXNG_URL`, `off` schaltet es ab). **App:** im Eintrag `websearch` der App
  `"searxng": "http://<IP des PCs>:8888"` eintragen (Handy im selben WLAN, Windows-Firewall muss Port 8888 erlauben).
- **Dateizugriff** (Standard, Server `files`, Aliase `file-find`, `file-list`, `file-read`, `file-info`): Dateien in freigegebenen Ordnern
  suchen und lesen, **nur lesen**. `file-find` sucht mit Wildcards in allen Unterordnern (`*.pdf`, `Rechnung_2026-??.docx`, `Belege/**/*.pdf`;
  ohne `*`/`?` = Teil des Namens) und listet Pfad, Größe und Datum (Standard 50, höchstens 200 Treffer). `file-read` liest Textdateien
  abschnittsweise (`offset`), fragt vorher nach und zeigt keine Dateien mit typischen Geheimnissen (`.env`, Schlüssel, `.ssh`); Werte wie
  `api_key = …` werden unkenntlich gemacht. Am PC läuft der Server im Prozess (`"builtin": "files"`, Ordner in `"roots"`, Standard der
  Benutzerordner `~`, auch `"Name=D:/Pfad"`); für andere MCP-Clients gibt es `servers/files_server.py --root ORDNER`. Auf dem Handy gibt man
  Ordner unter Einstellungen > Werkzeuge > Dateizugriff frei (Systemdialog, keine Berechtigung für alle Dateien). Bestehende
  `mcp_servers.json` bekommen die Einträge einmal automatisch; abschalten mit `"disabled": true` beim Server.
- Fernbedienung: entweder direkt per HTTP (siehe oben) oder über die Bridge aus dem Projekt Broadcast-Remote, die selbst ein stdio-MCP-Server (`status`, `buttons`,
  `send(code)`, `off`). Der Token gehört in die Umgebungsvariable `BROADCAST_REMOTE_TOKEN` (wird an den Server
  durchgereicht), nicht in die Datei. Der Beispieleintrag ist deaktiviert und nicht gegen echte Hardware geprüft.

## Kontext

Der Client ist zustandslos: jede Anfrage enthält System-Prompt und Verlauf vollständig. Passt der Verlauf nicht
mehr ins Kontextfenster (Einstellung, Standard 8192), werden die ältesten Runden weggelassen
(`chat_app/context.py`). Die Token-Schätzung kalibriert sich an den Werten, die der Server meldet.

## Aufbau

`chat_app/config.py` · `persona.py` · `context.py` · `session.py` (Verlauf) · `llm_client.py` (SSE-Streaming) ·
`reply.py` (Bereinigung) · `tools.py` + `mcp_client.py` (Werkzeuge) · `chatlog.py` (Speichern/Laden) · `avatar.py` ·
`persona_editor.py` · `gui.py` (Tkinter, Streaming-Thread über Queue). Tests: `python -m unittest discover -s tests` (mit `PYTHONPATH=.`).

## Android-App (`android/`)

Kotlin mit Jetpack Compose, gleiche Logik wie die Python-App: Companions (dieselben JSON-Dateien), Textmarker mit
Aliasen, Antwort-Bereinigung, Kontextverwaltung, Chat speichern/laden (gleiches JSON-Format), HTTP-MCP.
Das Modell läuft entweder in LM Studio (Server-URL und Token in den Einstellungen) oder **direkt auf dem Handy**
(Einstellungen → Ausführung → *Auf dem Gerät*, `llama.cpp` nur CPU, GGUF-Datei über den Dateiauswahldialog).
**Ersatz bei Serverausfall** (Setup → Chat-Modell → *Wenn der Server ausfällt*, Standard aus): Antwortet der Server nicht, übernimmt das dort gewählte
Modell auf dem Handy; über der Eingabe steht dann „Server nicht verfügbar“ (Antippen zeigt den Grund). Ist der Server zurück, antwortet er wieder.

**Erster Start**: Eine Einführung (sieben Schritte, jeder überspringbar, später unter *Einstellungen → App* wiederholbar) zeigt, was die App kann,
und richtet gleich Modelle ein: Chat-Modell auf dem Handy (Qwen3 4B und 1.7B, Gemmasutra, Gemma 3n) oder online (LM Studio/Ollama, OpenAI, Anthropic,
Gemini mit vorgegebener Adresse, API-Schlüssel je Anbieter und Modellliste zum Auswählen), Whisper small, SmolVLM-500M, Piper-Stimmen und die
Systemstimmen. Downloads (auch später: *Einstellungen → App → Modelle und Downloads*, dort zusätzlich Suche und Link-Eingabe für beliebige GGUF-Modelle
auf Hugging Face) fragen vorher nach Größe, freiem Platz und WLAN, zeigen den Fortschritt und machen nach einem Abbruch dort weiter, wo sie waren.
**Ordner**: `AIChatMCP/models`, `AIChatMCP/companions` und `AIChatMCP/chats`. Mit der (selbst zu erlaubenden) Berechtigung *Zugriff auf alle Dateien* liegen
sie im gemeinsamen Speicher (`/sdcard/AIChatMCP`, sichtbar für Dateimanager und PC), sonst liegen die Modelle im app-eigenen Ordner und Companions und
Chats privat; beim Erlauben zieht alles um. **Oberfläche**: Englisch (Standard) oder Deutsch (*Einstellungen → App*); die Einstellungen sind in
Reiter geteilt (Chat-Modell, Chat, Spracheingabe, Stimmen, Bildmodell, Organizer, Werkzeuge, App).

```bash
cd android
set JAVA_HOME=<JDK 17>            # JDK 25 (z. B. das von Android Studio) kann Kotlin 2.0 nicht lesen
gradlew :core:test :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- `android/core`: reine Kotlin-Logik ohne Android (49 JVM-Tests und 7 Geräte-Tests; Erwartungswerte aus der Python-Version).
- `android/app`: Oberfläche (Chat, Einstellungen, Companions, Werkzeuge) und Speicher im privaten App-Ordner.
- **Server erreichen**: im Heimnetz `http://<PC-IP>:1234/v1`; per USB `adb reverse tcp:1234 tcp:1234` und
  `http://127.0.0.1:1234/v1` (auch im Hotel-WLAN).
- **Werkzeuge**: Gleiches `mcp_servers.json` wie am PC (Menü *Werkzeuge*, auch Import aus Datei). Unterprozesse gibt es auf
  Android nicht: `weather_server.py`/`websearch_server.py` werden automatisch durch die eingebauten Server ersetzt
  (oder `"builtin": "weather"`/`"websearch"`), andere Server müssen per `url` (HTTP) erreichbar sein. `${NAME}` in Headern
  kommt aus den *Geheimnissen* der App, ein selbst signiertes Zertifikat wird dort per *Vom Server holen* (mit
  Fingerabdruck zum Vergleichen) oder aus einer PEM-Datei importiert und über `cert` (Dateiname) angegeben. Die
  Fernbedienungs-App auf demselben Handy ist unter `https://127.0.0.1:8443/mcp` erreichbar.
- **Modell auf dem Handy** (`android/app/src/main/cpp`, JNI zu `llama.cpp`, Version in `android/llama.cpp.version`, beim ersten
  Build per `git` nach `android/third_party/` geholt; NDK 28.2, CMake 3.22.1, nur `arm64-v8a`). Die GGUF-Datei wird nicht
  kopiert, sondern über ihren Dateideskriptor gelesen (gespeicherter Dateizugriff, überlebt Neustarts). Der Kontext ist auf
  4096 Tokens begrenzt. Der Anfang des Verlaufs bleibt im KV-Cache, nur Neues wird berechnet. Gemessen auf einem Galaxy S21
  (Exynos 2100, 4 Threads) mit einem 4B-Modell Q4_K_S: erste Antwort ca. 70 s (Modell wird eingelesen), danach ca. 1 s für
  neue Nachrichten im Cache, 4 bis 5 Tokens/s beim Schreiben, ca. 3 GB Arbeitsspeicher.
- **Sprache** mit den Google-Diensten des Geräts (keine eigene Modelldatei): Mikrofon-Knopf neben „Senden“ (beim ersten Mal wird die
  Mikrofon-Berechtigung abgefragt) und „Antworten vorlesen“ (Sprachsynthese). Die Erkennung nutzt gezielt den Google-Dienst
  (nicht den Hersteller-Erkenner) und versucht zuerst offline. Fehlt das Offline-Sprachpaket (Fehler 13), wird mit der
  Online-Erkennung von Google wiederholt, sofern der Schalter *Online-Erkennung erlauben* an ist (Standard); die Statuszeile zeigt beim Zuhören und nach dem Ergebnis, womit erkannt wurde (`offline` oder `online, Google`). Beides ist in den Einstellungen unter *Sprache* einstellbar; die Sprache folgt der Antwortsprache des
  Companions (`Deutsch` → `de-DE`). Werkzeugaufrufe werden nicht vorgelesen.
- **Offline-Sprachpakete** (Android 13+): Die Einstellungen zeigen unter *Offline-Sprachpakete* je Sprache, ob das Google-Paket
  installiert ist, und laden es per *Laden* herunter (Google fragt mit einem Dialog nach der Größe, ca. 50 bis 60 MB). Den Fortschritt
  meldet der Dienst nicht zuverlässig, die App prüft deshalb regelmäßig, bis das Paket da ist.
- **Stimmen (Sprachausgabe)**: Die Einstellungen zeigen je Sprache, ob eine Google-Stimme installiert ist, und sprechen mit *Anhören* einen
  Beispielsatz. *Stimmen laden…* öffnet die Stimmenverwaltung von Google. Automatisches Vorlesen der Antworten schaltet *Antworten vorlesen* ein (Standard: aus).
  **Stimme pro Companion**: Im Companion-Editor wählt *Stimme* eine der installierten Stimmen der Companion-Sprache (*Anhören* spielt sie vorab),
  gespeichert als `voice` in der Companion-Datei (leer = Standardstimme). Android nennt weder Geschlecht noch Vornamen, die Stimmen heißen
  daher *Stimme 1, 2, …* mit Sprache und offline/online; ausprobieren per *Anhören*. Die Stimme gilt für Antworten und Vorlesen, aber nur,
  wenn die Sprache passt (ein französischer Text wird nicht mit der deutschen Stimme gelesen).
  **Piper-Stimmen (offline, auch eigene)**: *Einstellungen → Piper-Stimmen → Stimmenordner wählen…* übernimmt einen Ordner im Format der
  sherpa-onnx-Pakete (`vits-piper-…`: `*.onnx`, `tokens.txt`, `*.onnx.json`, einmalig `espeak-ng-data`). Sie laufen mit sherpa-onnx komplett auf dem
  Gerät, ohne Google-Sprachausgabe, und stehen im Companion-Editor in der Liste *Stimme*. Wie man eine eigene Stimme trainiert: `docs/EIGENE_STIMME.md`; die Werkzeuge dafür (Aufnehmen, Prüfen, Verpacken) liegen in `tools/voice/`.
  **Wörtliche Rede mit eigenen Stimmen (Vorlesen)**: Im Companion-Editor lassen sich neben der Erzählerstimme eine *Stimme für männliche* und eine *für weibliche Rede* wählen (nur Piper-Stimmen, Erzähler ebenfalls Piper). Beim Vorlesen eines Dokuments erkennt die App Reden in Anführungszeichen („…“, »…«, “…”, "…") und ordnet sie nach festen Regeln einem Geschlecht zu: Begleitsatz („sagte sie“, „fragte Anna“), Vornamenliste, Absatzwechsel zwischen zwei Reden = Sprecherwechsel, im selben Absatz dicht dahinter = derselbe Sprecher. Wo das nicht klappt, spricht der Erzähler. Optional ordnet ein Chat-Modell am Server (z. B. LM Studio) die offenen Reden im Hintergrund zu (*Einstellungen → Unklare wörtliche Rede vom Server zuordnen lassen*; Textausschnitte gehen dann an den Server). Der Text, die Abschnittsnummern und die Leseposition bleiben dabei unverändert. Die Trefferquote der Regeln an echten Büchern ist nicht gemessen.
  **Stimmen-Studio** (eigene App `android/voicestudio`, Paket `app.aichatmcp.voicestudio`): nimmt die Sätze direkt am Handy auf (Satzlisten Deutsch/Englisch, Buch oder Text wird in Sätze zerlegt, Pegelanzeige, Anhören/Wiederholen, Minuten-Fortschritt, Prüfung wie `check_dataset.py`) und exportiert eine ZIP (`wavs/` + `metadata.csv`) für das Training am PC. Bauen: `cd android && gradlew :voicestudio:assembleDebug`.
  Gemessen auf dem Galaxy S9 (Exynos 9810, 4 Fäden): Stimmen der Klassen low/medium/high-int8 brauchen etwa 0,5 bis 0,9 der Sprechzeit (inkl. Laden),
  `thorsten-high` mit 3,8 ist dort zu langsam, besser medium oder low. Die Bibliothek (sherpa-onnx 1.13.8, arm64) holt der erste Gradle-Build von GitHub
  und prüft die Prüfsumme (`android/sherpa-onnx.version`); espeak-ng (GPL-3.0) steckt darin.
- **Vorwärmen**: Mit dem lokalen Modell werden Modell und bisheriger Verlauf nach dem Start im Hintergrund vorberechnet (Status *Modell wird vorbereitet…*);
  sonst braucht die erste Antwort nach jedem App-Start mehrere Minuten (ca. 10 Prompt-Tokens/s).
- **Dokumente hochladen** (📎 neben dem Nachrichtenfeld): TXT, MD, DOCX, EPUB, HTML und PDF (PDF mit PdfBox für Android; ein Scan ohne Textebene
  liefert keinen Text und wird so gemeldet). Danach fragt die App (nicht das Modell) „Was soll ich damit machen?“: **1 · Als Eingabe
  einlesen** (Text und Dateiname landen im Eingabefeld, die Frage schreibt man dahinter), **2 · Vorlesen** (Abschnitt für Abschnitt mit
  Fortschritt und Stopp, ohne Modell und daher ohne Kontextgrenze) oder **3 · Zusammenfassen** (das Modell fasst zusammen). Das
  Kontextfenster ist klein: Einlesen und Zusammenfassen nehmen nur den Anfang, der hineinpasst (Fenster minus Antwort minus System-Prompt,
  bei 4096 Tokens ca. 2300), und die Karte sagt das. Lange Nutzernachrichten erscheinen im Chat gekürzt, das Modell bekommt den vollen Text.
- **MP3-Hörbuch** (Bildschirm *Buch vorlesen* → *Als MP3 speichern…*): schreibt das geladene Buch als MP3-Dateien, **ein Kapitel je Datei**, in den
  Unterordner **„Autor - Buchtitel“ neben dem Buch**. Stimmen wie beim Vorlesen (Erzähler, Männer und Frauen in wörtlicher Rede, Piper- und Systemstimmen, auch gemischt; anders als beim Vorlesen wechselt auch eine Systemstimme bei wörtlicher Rede).
  Zwei Arten: *Nur MP3* (am schnellsten) oder *MP3 und gleichzeitig vorlesen* (der Export läuft dann mit niedrigerer Priorität daneben). Im Dialog lassen sich
  Autor und Titel ändern (vorbelegt aus der Datei bzw. dem Dateinamen „Autor - Titel.epub“). Tags (ID3v2.3): Titel = Kapiteltitel, Titelnummer = Kapitel/Anzahl,
  Album = Buch, Interpret = Autor, Genre „Audiobook“, Kommentar und Feld `VOICES` = die Stimmen. Beim ersten Mal fragt Android einmal nach dem Ordner (die
  Ordnerauswahl öffnet beim Buch; diesen oder einen Ordner darüber wählen); die Freigabe bleibt, Bücher in diesem Ordner brauchen keine Rückfrage mehr.
  Der Export läuft im Hintergrund mit Fortschritt in der Benachrichtigung (Anhalten möglich); fertige Kapitel bleiben, ein neuer Start macht beim nächsten
  weiter. 64 kbit/s Mono, etwa 29 MB je Stunde. MP3-Kodierer: [jump3r](https://github.com/Sciss/jump3r) (Java-Port von LAME, LGPL 2.1+).
- **Vorlese-Modus** (Karte → *Vorlesen*): Tasten `<<` `<` `■` `▶` `||` `>` `>>`. `<`/`>` springen einen Abschnitt (ca. 25 s Sprechzeit, das
  ist als Schritt klein genug und kostet keine Wartezeit), `<<`/`>>` eine **Seite** (PDF-Seiten, EPUB-Kapitel), ohne echte Seiten (TXT, MD, DOCX,
  HTML) 10 Abschnitte. Pause hält an der Stelle an, Play beginnt den Abschnitt von vorn (Android kann nicht mitten im Abschnitt anhalten).
  - **Vorlese-Marke**: Die Stelle wird je Text gespeichert (`reading_marks.json`, der Text über dauerhaften Dateizugriff wiedergefunden) und überlebt
    einen Neustart. Fortsetzen über die Karte (*Weiterlesen*, wenn dieselbe Datei wieder gewählt wird) oder im Menü ⋮ → *Weiterlesen: …*. Ist die
    Datei weg, gibt es eine Fehlermeldung und die Marke wird gelöscht. Marken anderer Texte bleiben. Ganz am Anfang oder am Ende gibt es keine Marke.
  - **Geschwindigkeit**: Einstellungen → *Sprechgeschwindigkeit* (Standard 1.0). Gemessen auf dem Galaxy S21 spricht die deutsche Google-Stimme etwa 18 % langsamer
    pro Zeichen als die englische (15,3 gegenüber 18,6 Zeichen/s; pro Wort ca. 35 %, deutsche Wörter sind länger). Für Deutsch passt oft 1.2.
  - **Anruf oder anderes Audio**: Das Vorlesen pausiert (Tonfokus) und geht danach von selbst weiter. Übernimmt eine andere App den Ton dauerhaft
    (Musik), bleibt es pausiert, bis du Play drückst. Läuft der Bildschirm aus, hängt es vom System ab, ob das Vorlesen weitergeht (kein Hintergrunddienst).
  - **Sprache des Textes**: wird über die Buchstabenhäufigkeit erkannt (Deutsch, Englisch, Französisch, Spanisch, Italienisch; Japanisch an der Schrift),
    nicht nach dem Companion; zu kurze oder unklare Texte nehmen die Sprache des Companions. Fehlt die Stimme, fragt ein Dialog (*Stimmen laden…* oder
    *Trotzdem vorlesen*).
  - **Bilder im Text** (EPUB, HTML mit eingebetteten Bildern): nach dem Absatz beschreibt das Bildmodell das Bild (schon beim Abschnitt davor
    bestellt, damit keine lange Pause entsteht), die Beschreibung (englisch) wird vorgelesen, dann geht der Text weiter. Ohne Bildmodell wird der
    Ersatztext (`alt`) gelesen. Relative Bilder einer einzelnen HTML-Datei sind nicht ladbar.
- **Bilder beschreiben** (📎, Bilddatei wählen): Das Chat-Modell kann keine Bilder sehen, deshalb beschreibt ein kleines **Bildmodell** (getestet mit
  SmolVLM-256M-Instruct Q8_0, ca. 175 MB, plus `mmproj-SmolVLM-256M-Instruct-Q8_0.gguf`, ca. 104 MB, beide von `ggml-org/SmolVLM-256M-Instruct-GGUF`)
  das Bild als Text. Beide Dateien in den Einstellungen unter *Bildmodell* wählen (werden in den App-Speicher kopiert; geladen wird nur
  während einer Beschreibung). Danach gilt dieselbe Rückfrage wie bei Dokumenten: *Als Eingabe einlesen* (die Frage dazu an den Companion
  schreibt man dahinter) oder *Vorlesen*. Die Beschreibung ist englisch und kurz; das Bild wird vorher auf 768 Pixel verkleinert.
  Gemessen auf dem Galaxy S21: ca. 12 bis 35 s je Bild (das erste Mal nach dem Installieren langsamer). Das Bildmodell ersetzt keine Texterkennung
  (Schrift im Bild liest es nur grob) und halluziniert Details. Der Prompt ist neutral (nur Sichtbares, nichts erfinden, keine Listen). Eine feste Gliederung
  (Gesicht, Kleidung, ...) hat bei Bildern ohne Person Dinge erfunden und wurde entfernt. 7 Sätze lassen sich mit den kleinen Modellen nicht erzwingen: Gemessen
  an 6 Bildern liefert SmolVLM-**500M** (`ggml-org/SmolVLM-500M-Instruct-GGUF`, Q8_0 437 MB + mmproj 109 MB) meist 1 bis 3 treffende Sätze in 11 bis 28 s
  (kaum langsamer als 256M) und liest einfachen Text im Bild korrekt ab; das 256M erfand dort Orte und Zahlen. Beide Modelle können Diagramme falsch deuten.
  **Zierbilder** beim Vorlesen (Rahmenteile, Trennlinien, Symbole) werden übersprungen, nicht beschrieben und ihr Ersatztext nicht vorgelesen: als Dekoration
  markiert (`role="presentation"`, `aria-hidden`), dasselbe Bild mindestens dreimal im Dokument, Datei unter 2 KB, kürzere Kante unter 100 Pixel oder
  Streifen über 6:1. Es werden höchstens zwei Bilder im Voraus berechnet. Nicht erkannt: Rahmen als CSS-Hintergrund (steht nicht als Bild im Text, wird also auch nie
  beschrieben) und große reine Zierbilder.
  Vergleich auf dem Gerät: `VisionOnDeviceTest` (Bilder und Modelle per `adb`/`run-as` nach `cache/vlm/`, siehe Kopf der Datei).
- **Schlüsselwörter** (Einstellungen → *Schlüsselwörter lösen Werkzeuge aus*, Standard aus): Ein Alias in `mcp_servers.json` kann
  `"keywords": ["\bprogramm\s*1\b", "channel one"]` haben (reguläre Ausdrücke, Groß-/Kleinschreibung egal; Gruppen werden zu Argumenten). Kommt ein
  Ausdruck in der Eingabe, in der Antwort des Modells, im vorgelesenen Text oder in einer Bildbeschreibung vor, läuft das Werkzeug ohne das Modell.
  Eine Eingabe mit Treffer geht nicht an das Modell. Es gelten Freigabe des Companions und Rückfrage; dasselbe Werkzeug löst höchstens alle 30 s
  aus. **Vorsicht:** Auch fremde Texte (Dateien, Bilder) können so Werkzeuge auslösen. Nur in der Android-App, die Python-App ignoriert `keywords`.
  Ein Eintrag kann auch feste Argumente tragen: `{"pattern": "wetter", "args": ["Paderborn", "morgen"]}` (ohne `args` werden die Gruppen des Ausdrucks zu Argumenten).
  **Liste importieren** (Werkzeuge → *Schlüsselwörter aus Liste*, CSV oder Excel `.xlsx`, erstes Blatt; Beispiel `examples/keywords.csv`): Eine Zeile je Wort,
  `Wort;Werkzeug;Parameter1;Parameter2;…` (Trennzeichen `;`, auch `,` oder Tabulator werden erkannt; eine Kopfzeile `Wort;Werkzeug` wird übersprungen).
  Das Wort wird klein geschrieben, ein doppeltes Wort fällt weg (bei verschiedenen Werkzeugen oder Parametern gilt die erste Zeile, die App meldet es),
  Zeilen ohne Werkzeug und Werkzeuge ohne Alias in `mcp_servers.json` werden ignoriert. Wörter mit demselben Werkzeug und denselben Parametern ergeben einen
  Ausdruck `(?<![\p{L}\p{N}])(?:wort1|wort2)(?![\p{L}\p{N}])` (nur ganze Wörter, Sonderzeichen entschärft, Leerraum beliebig lang); die Parameter sind feste Argumente,
  eine leere Zelle dazwischen bleibt ein leerer Parameter. Vor dem Übernehmen zeigt die App eine Vorschau; die bisherigen Schlüsselwörter **der Werkzeuge in der Liste**
  werden ersetzt (andere bleiben). Ein Werkzeug löst je Text höchstens einmal aus, bei mehreren passenden Zeilen gewinnt die erste.
- **Avatare**: Der Avatar des Companions erscheint oben im Chat und im Companion-Editor. Die App kann `AIChat/avatars` nicht direkt
  lesen; unter *Companions* holt *Laden → Ordner importieren* alle Companions und Karten eines Ordners samt den Bildern im Unterordner `avatars` (Dateinamen wie am
  PC, damit die Companion-Dateien ihr Bild finden; Android fragt dabei einmal nach dem Ordnerzugriff). *Bild wählen…* setzt ein
  Einzelbild für einen gespeicherten Companion.
- Noch nicht in der App: nativer Werkzeug-Modus, Chat-Export als Text, eigene Sprachmodelle (Whisper/Piper).

## Roadmap

- Kontext-Strategie ausbauen: alte Runden zusammenfassen statt nur abschneiden, feste „Erinnerungen“.
- MCP: keine Rückfrage für schreibgeschützte Tools (`readOnlyHint`).
- Umschalten zwischen lokalem und Online-Modell (Profile).
- Stimme (Sprachausgabe) pro Companion; evtl. Bild oder Video.
