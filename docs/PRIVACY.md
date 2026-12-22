# Datenschutzerklärung (Entwurf)

*Entwurf zur Veröffentlichung unter einer öffentlichen Adresse (Voraussetzung für Google Play). Die Angabe des Verantwortlichen und des Kontakts trägt der Betreiber selbst ein; sie steht bewusst nicht im Repository.*

**Verantwortlicher und Kontakt:** [vom Betreiber einzutragen]

## Kurz gesagt
Die App sammelt keine Daten über dich und hat keinen eigenen Server. Chats, Companions, Todos und Einstellungen bleiben auf deinem Gerät.

## Was auf dem Gerät gespeichert wird
- Einstellungen, Companions (Persönlichkeit, Bild), Chat-Verläufe, Todos, gemerkte Marken in Dokumenten, gemessene Zeiten der Modelle.
- API-Schlüssel (für Online-Anbieter und Hugging Face), die du selbst einträgst, im privaten Speicher der App.
- Modelldateien (Chat-Modell, Spracheingabe, Stimmen, Bildmodell) im Ordner der App oder in einem Ordner, den du im Systemdialog wählst. Sicherungen von Companions und Chats legst du nur auf Wunsch in einem von dir gewählten Ordner ab.

## Was gesendet wird – und wann
- **Nur wenn du es einrichtest:** Nutzt du einen **eigenen Server** (LM Studio, Ollama) oder einen **Online-Anbieter** (OpenAI, Anthropic, Google Gemini oder eine andere Adresse), gehen deine Nachrichten und der Verlauf des Gesprächs an diesen Dienst. Für die Verarbeitung dort gelten die Datenschutzbestimmungen des jeweiligen Anbieters. Ohne diese Einrichtung läuft das Modell auf dem Gerät und nichts verlässt es.
- **„Nudge me“** (je Companion, standardmäßig aus): Meldet sich ein Companion von selbst, schickt die App die letzten Zeilen des Gesprächs im Hintergrund an genau diesen von dir eingerichteten Server oder Anbieter.
- **Modell-Downloads** kommen von Hugging Face und den im Katalog genannten Adressen. Dabei erfährt der Server deine IP-Adresse; ein von dir eingetragener Hugging-Face-Zugangsschlüssel geht nur an huggingface.co.
- **Companion aus einer Figur → „Aus dem Netz“** sendet Name und Werk der Figur an AniList und Wikipedia (mit Häkchen auch an die Websuche) und lädt das Bild
  des gewählten Treffers. Ein geladenes Buch geht nur an das Modell, das du für die Auswertung gewählt hast.
- **Werkzeuge** (Wetter, Websuche) senden die Suchanfrage (Ort bzw. Suchbegriff) an die jeweiligen Dienste, wenn du sie benutzt.
- Die App enthält **keine** Werbung, **keine** Analyse-Werkzeuge und **keine** Absturzberichte an den Entwickler.

## Nachrichten vorlesen (optional)
Schaltest du in den Einstellungen „Nachrichten mitlesen“ ein und erlaubst der App in den Systemeinstellungen den Benachrichtigungszugriff, liest sie die Benachrichtigungen von WhatsApp und Telegram (Absender und Text), damit der Companion sie vorlesen kann. Sie werden nur im Arbeitsspeicher gehalten (nicht gespeichert, nicht gesendet) und vergessen, sobald du den Chat liest oder die App beendet wird. Die Chats werden nie geöffnet. Alle anderen Benachrichtigungen werden sofort verworfen.

## Berechtigungen
Mikrofon (Spracheingabe), Kalender (Termine lesen und auf Wunsch anlegen), Wecker/Timer, Benachrichtigungen (Downloads, Erinnerung) werden erst gefragt, wenn du die Funktion nutzt. Die Spracheingabe mit Google nutzt den Spracherkenner deines Geräts; mit Whisper bleibt die Aufnahme auf dem Gerät.

## Deine Rechte
Alle Daten liegen bei dir: Du kannst Chats, Companions und Modelle in der App löschen oder die App deinstallieren, dann ist alles im privaten Speicher entfernt. Ordner, die du selbst gewählt hast, bleiben bestehen, bis du sie löschst.

## Änderungen
Wird die Erklärung geändert, steht hier das Datum der neuen Fassung.

Stand: [Datum eintragen]
