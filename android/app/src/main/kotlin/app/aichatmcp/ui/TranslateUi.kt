package app.aichatmcp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import app.aichatmcp.core.translate.OcrLanguages
import app.aichatmcp.core.translate.imageIds
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.TranslateViewModel
import app.aichatmcp.core.ReaderState
import app.aichatmcp.core.StoredFile
import app.aichatmcp.core.translate.Languages
import app.aichatmcp.core.translate.ADDRESS_AUTO
import app.aichatmcp.core.translate.ADDRESS_DU
import app.aichatmcp.core.translate.ADDRESS_SIE
import androidx.compose.material3.RadioButton
import app.aichatmcp.translate.ExportFormat

/**
 * "Translate": ein Dokument (TXT, MD, DOCX, PDF, EPUB) Abschnitt für Abschnitt übersetzen, offline mit TranslateGemma auf dem Handy oder
 * über den Server. Absätze, Überschriften und Bilder bleiben erhalten; das Ergebnis lässt sich in alle Formate speichern oder vorlesen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranslateScreen(
    vm: TranslateViewModel, chat: ChatViewModel, onBack: () -> Unit, onPick: () -> Unit, onExport: (ExportFormat) -> Unit, onRead: () -> Unit, onOpenModels: () -> Unit,
) {
    val localFiles by produceState<List<StoredFile>>(emptyList(), vm.onDevice) { value = vm.localFiles() }
    // Während übersetzt wird, soll der Bildschirm nicht ausgehen (bei dunklem Bildschirm drosseln Handys die App auf die langsamen Kerne)
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    // Ist noch nichts gewählt und TranslateGemma da, wird es genommen
    LaunchedEffect(localFiles) {
        if (vm.localRef.isEmpty()) localFiles.firstOrNull { "translategemma" in it.name.lowercase() }?.let(vm::setLocalModel)
    }
    var showGlossary by remember { mutableStateOf(vm.glossary.isNotBlank()) }
    var showNotes by remember { mutableStateOf(false) }
    val saveSession = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(vm::saveSessionFile) }
    val loadSession = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::loadSessionFile) }
    val hasResult = vm.sections.isNotEmpty()
    ScreenFrame(t("Translate", "Übersetzen"), onBack) {
        // 1. Dokument
        SectionTitle(t("Document", "Dokument"))
        val input = vm.input
        Text(
            input?.name ?: t("No file chosen. Pick a TXT, MD, DOCX, PDF, EPUB or JPG/PNG file, or use “Translate” on a document in the chat. Scans are read with text recognition.", "Keine Datei gewählt. Wähle eine TXT-, MD-, DOCX-, PDF-, EPUB- oder JPG/PNG-Datei oder nimm „Übersetzen“ an einem Dokument im Chat. Scans werden mit Texterkennung gelesen."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPick, enabled = !vm.running) { Text(t("Choose file…", "Datei wählen…")) }
            if (input != null) TextButton(onClick = vm::clearInput, enabled = !vm.running) { Text(t("Remove", "Entfernen")) }
        }

        OcrSection(vm)

        // 2. Sprachen
        SectionTitle(t("Languages", "Sprachen"))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            DropdownField(
                t("From", "Von"), Languages.displayList, Languages.name(vm.langSource),
                { vm.setLanguages(Languages.codeFromDisplay(it), vm.langTarget) }, Modifier.weight(1f), raw = true,
            )
            TextButton(onClick = vm::swapLanguages, enabled = !vm.running) { Text("⇄") }
            DropdownField(
                t("To", "Nach"), Languages.displayList, Languages.name(vm.langTarget),
                { vm.setLanguages(vm.langSource, Languages.codeFromDisplay(it)) }, Modifier.weight(1f), raw = true,
            )
        }

        // 3. Modell
        SectionTitle(t("Model", "Modell"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = vm.onDevice, onClick = { vm.chooseOnDevice(true) }, enabled = !vm.running, label = { Text(t("On this phone (offline)", "Auf diesem Handy (offline)")) })
            FilterChip(selected = !vm.onDevice, onClick = { vm.chooseOnDevice(false) }, enabled = !vm.running, label = { Text(t("Server", "Server")) })
        }
        if (vm.onDevice) {
            if (localFiles.isEmpty()) {
                Text(
                    t("No model on this phone yet. TranslateGemma 4B (2.4 GB) translates best; download it in Setup → Models.", "Noch kein Modell auf dem Handy. TranslateGemma 4B (2,4 GB) übersetzt am besten; lade es unter Setup → Modelle."),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onOpenModels) { Text(t("Open models…", "Modelle öffnen…")) }
            } else {
                DropdownField(
                    t("Model file", "Modelldatei"), localFiles.map { it.name }, vm.localName,
                    { name -> localFiles.firstOrNull { it.name == name }?.let(vm::setLocalModel) }, raw = true,
                )
                if ("translategemma" !in vm.localName.lowercase()) {
                    Text(
                        t("Only TranslateGemma models translate on the phone. Download it in Setup → Models.", "Auf dem Handy übersetzen nur TranslateGemma-Modelle. Lade es unter Setup → Modelle."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else {
            val models = remember(vm.serverModel) { vm.serverModels() }
            if (models.isEmpty()) {
                Text(t("No server models known. Load the list in Setup first.", "Keine Server-Modelle bekannt. Lade zuerst die Liste im Setup."), style = MaterialTheme.typography.bodySmall)
            } else {
                DropdownField(t("Server model", "Server-Modell"), models, vm.serverModel, vm::chooseServerModel, raw = true)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = vm.useContext, onCheckedChange = vm::changeUseContext, enabled = !vm.running)
            Text(t("Use the previous section as context (consistent names and tone)", "Vorgängerabschnitt als Kontext (einheitliche Namen und Ton)"), style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = vm.checkPronouns, onCheckedChange = vm::changeCheckPronouns, enabled = !vm.running)
            Text(t("English → German: never translate “she” as “er” (hint in the prompt, otherwise replacement)", "Englisch → Deutsch: „she“ nie als „er“ (Hinweis im Prompt, sonst Ersetzung)"), style = MaterialTheme.typography.bodySmall)
        }
        Text(t("Form of address in German (“you”)", "Anrede im Deutschen („you“)"), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            for ((value, label) in listOf(ADDRESS_AUTO to t("automatic", "automatisch"), ADDRESS_DU to "du", ADDRESS_SIE to "Sie")) {
                RadioButton(selected = vm.address == value, onClick = { vm.changeAddress(value) }, enabled = !vm.running)
                Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 12.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = vm.detectLanguage, onCheckedChange = vm::changeDetectLanguage, enabled = !vm.running)
            Text(t("Detect the source language from the document (overrides the selection)", "Originalsprache aus dem Dokument erkennen (überstimmt die Auswahl)"), style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = vm.readLive, onCheckedChange = vm::changeReadLive)
            Text(
                t("Read aloud while translating (each finished section is read; the voices for narrator, women and men are used if set in Setup)", "Beim Übersetzen mitlesen (jeder fertige Abschnitt wird vorgelesen; Erzähler-, Frauen- und Männerstimme laut Setup)"),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (chat.docReading) {
            ReaderControls(chat) // Tasten des Vorlesers (Stopp, Pause, Sprünge) auch hier
            if (vm.running) {
                Text(
                    if (chat.readerState == ReaderState.PAUSED) t("Reading is paused. The translation keeps running; ▶ continues where you stopped.", "Vorlesen pausiert. Die Übersetzung läuft weiter; ▶ liest dort weiter, wo du aufgehört hast.")
                    else t("|| pauses only the reading, the translation keeps running. Switch off “Read aloud while translating” to finish reading what is there.", "|| pausiert nur das Vorlesen, die Übersetzung läuft weiter. Mit dem Schalter oben lässt sich das Mitlesen ganz ausschalten."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        TextButton(onClick = { showGlossary = !showGlossary }) { Text(if (showGlossary) t("Hide glossary", "Glossar ausblenden") else t("Glossary…", "Glossar…")) }
        if (showGlossary) {
            TextSetting(
                t("Glossary (one “term: translation” per line)", "Glossar (je Zeile „Begriff: Übersetzung“)"), vm.glossary, vm::changeGlossary,
                minLines = 3, maxLines = 8,
            )
        }

        // 4. Start
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(t("Tips for long translations", "Tipps für lange Übersetzungen"), style = MaterialTheme.typography.labelLarge)
                Text(
                    t(
                        "• Close all other apps first (recent apps → “Close all”). The model needs about 3 GB of memory; when memory runs short, Android ends this app.\n" +
                            "• Plug the phone in. Translating keeps the processor busy: the battery drains fast and the phone gets warm.\n" +
                            "• Phone settings → Apps → this app → Battery → “Unrestricted” (no battery optimization). On OnePlus also: Settings → Battery → Battery optimization → ⋮ → switch off “Advanced optimization”.\n" +
                            "• If your phone offers it, lock the app in the recent apps list (lock symbol or menu on the app’s card).\n" +
                            "• The screen stays on while translating.\n" +
                            "• If it stops anyway, “Continue” goes on at the first open section. “Save session…” stores the state in a file so you can go on with another device or on the PC.",
                        "• Beende vorher alle anderen Apps (Übersicht der zuletzt benutzten Apps → „Alle schließen“). Das Modell braucht etwa 3 GB Arbeitsspeicher; wird er knapp, beendet Android diese App.\n" +
                            "• Häng das Handy ans Ladegerät. Übersetzen lastet den Prozessor stark aus: der Akku wird schnell leer und das Handy warm.\n" +
                            "• Handy-Einstellungen → Apps → diese App → Akku → „Nicht eingeschränkt“ (keine Akku-Optimierung). Beim OnePlus zusätzlich: Einstellungen → Akku → Akku-Optimierung → ⋮ → „Erweiterte Optimierung“ ausschalten.\n" +
                            "• Falls dein Handy es anbietet, die App in der Übersicht der zuletzt benutzten Apps sperren (Schloss-Symbol oder Menü an der Karte der App).\n" +
                            "• Der Bildschirm bleibt an, solange übersetzt wird.\n" +
                            "• Bricht es trotzdem ab, macht „Fortsetzen“ beim ersten offenen Abschnitt weiter. Mit „Sitzung speichern…“ sicherst du den Stand in einer Datei und kannst auf einem anderen Gerät oder am PC weitermachen.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (vm.running) {
                Button(onClick = vm::cancel) { Text(t("Cancel", "Abbrechen")) }
            } else {
                Button(onClick = vm::start, enabled = input != null) { Text(t("Translate", "Übersetzen")) }
                if (vm.pending.isNotEmpty()) {
                    OutlinedButton(onClick = vm::resume) { Text(t("Continue (${vm.pending.size} sections left)", "Fortsetzen (noch ${vm.pending.size} Abschnitte)")) }
                }
                if (hasResult || vm.pending.isNotEmpty()) TextButton(onClick = vm::discard) { Text(t("Discard", "Verwerfen")) }
            }
            OutlinedButton(onClick = { loadSession.launch(arrayOf("*/*")) }, enabled = !vm.running) { Text(t("Load session…", "Sitzung laden…")) }
            if (hasResult || vm.pending.isNotEmpty()) {
                OutlinedButton(onClick = { saveSession.launch(vm.suggestedSessionName()) }) { Text(t("Save session…", "Sitzung speichern…")) }
            }
        }
        if (vm.total > 0) LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
        if (vm.status.isNotBlank()) Text(vm.status, style = MaterialTheme.typography.bodySmall)
        if (vm.error.isNotBlank() && !vm.running) {
            Text(vm.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        // 5. Ergebnis
        if (hasResult) {
            SectionTitle(if (vm.documentName.isNotBlank()) t("Result: ${vm.documentName}", "Ergebnis: ${vm.documentName}") else t("Result", "Ergebnis"))
            val shown = vm.sections.takeLast(2)
            val hidden = vm.sections.size - shown.size
            if (hidden > 0) Text(t("… $hidden earlier sections not shown here; they are in the export.", "… $hidden frühere Abschnitte sind hier nicht eingeblendet; sie stehen im Export."), style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    shown.forEach { s ->
                        Text(s.translation.take(PREVIEW_CHARS) + if (s.translation.length > PREVIEW_CHARS) " …" else "", style = MaterialTheme.typography.bodyMedium)
                        s.warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            val notes = remember(vm.sections, vm.running) { if (vm.running) emptyList() else vm.noteList() }
            if (notes.isNotEmpty()) {
                Text(
                    t("${notes.size} sections need a look (missing or shifted paragraphs, glossary, …).", "${notes.size} Abschnitte brauchen einen Blick (fehlende oder verschobene Absätze, Glossar, …)."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { showNotes = !showNotes }) { Text(if (showNotes) t("Hide the list", "Liste ausblenden") else t("Show the list", "Liste anzeigen")) }
                if (showNotes) {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            notes.forEach { (index, list) ->
                                Text(t("Section $index: ", "Abschnitt $index: ") + list.joinToString("; "), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (!vm.running) {
                OutlinedButton(onClick = vm::repair) { Text(t("Check and repair", "Prüfen und reparieren")) }
                Text(
                    t("Translates suspicious sections again in small groups of paragraphs. Takes a while, like the translation itself.", "Übersetzt auffällige Abschnitte in kleinen Absatzgruppen neu. Das dauert, wie die Übersetzung selbst."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = vm.markSuspect, onCheckedChange = vm::changeMarkSuspect)
                Text(t("Mark open notes in the export as “[CHECK …]”", "Offene Hinweise im Export als „[PRÜFEN …]“ markieren"), style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = onRead, enabled = !vm.running) { Text(t("🔊 Read aloud", "🔊 Vorlesen")) }
            Text(t("Save as", "Speichern als"), style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ExportFormat.entries.forEach { format ->
                    OutlinedButton(onClick = { onExport(format) }, enabled = !vm.running) { Text(format.label) }
                }
            }
        }
    }
}

private const val PREVIEW_CHARS = 1500

/**
 * Texterkennung (OCR) für gescannte Dokumente: Sprachdateien laden, Datei oder Bildordner erkennen, Ergebnis korrigieren, speichern
 * (auch ohne Bilder) oder übersetzen. Dazu die Rückfrage, wenn „Übersetzen“ ein Dokument ohne Text findet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OcrSection(vm: TranslateViewModel) {
    var open by remember { mutableStateOf(vm.ocrText.isNotEmpty()) }
    val installed = remember(vm.ocrVersion) { vm.installedOcrLanguages() }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::recognizeFile) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::recognizeFolder) }
    val exports = ExportFormat.entries.associateWith { format ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mimeType)) { uri -> uri?.let { vm.exportOcr(format, it) } }
    }

    vm.ocrQuestion?.let { question ->
        AlertDialog(
            onDismissRequest = { vm.answerOcr(false) },
            title = { Text(t("Text recognition", "Texterkennung")) },
            text = { Text(question) },
            confirmButton = { TextButton(onClick = { vm.answerOcr(true) }) { Text(t("Recognize", "Erkennen")) } },
            dismissButton = { TextButton(onClick = { vm.answerOcr(false) }) { Text(t("No", "Nein")) } },
        )
    }

    TextButton(onClick = { open = !open }) {
        Text(if (open) t("Hide text recognition", "Texterkennung ausblenden") else t("Text recognition (OCR) for scans…", "Texterkennung (OCR) für Scans…"))
    }
    if (!open) return
    SectionTitle(t("Text recognition (OCR)", "Texterkennung (OCR)"))
    Text(
        t(
            "Turns scanned PDFs, EPUB/DOCX with page images, JPG/PNG files or a folder of images into text. Choose the languages of the originals; the right one is detected on the first page. Each language is a file of 4–15 MB.",
            "Macht aus gescannten PDFs, EPUB/DOCX mit Seitenbildern, JPG/PNG-Dateien oder einem Ordner voller Bilder Text. Wähle die Sprachen der Vorlagen; die passende wird an der ersten Seite erkannt. Jede Sprache ist eine Datei von 4–15 MB.",
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OcrLanguages.ALL.forEach { lang ->
            val have = lang.code in installed
            FilterChip(
                selected = lang.code in vm.ocrLanguages, onClick = { vm.toggleOcrLanguage(lang.code, lang.code !in vm.ocrLanguages) },
                label = { Text(Languages.name(lang.code) + if (have) " ✓" else " (${lang.sizeText})") },
            )
        }
    }
    val downloading = vm.ocrDownload
    if (downloading != null) {
        Text(downloading, style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(progress = { vm.ocrDownloadProgress }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = vm::cancelOcrDownload) { Text(t("Cancel download", "Download abbrechen")) }
    } else {
        OutlinedButton(onClick = vm::downloadOcrLanguages, enabled = !vm.running && vm.ocrLanguages.any { it !in installed }) {
            Text(t("Load missing languages", "Fehlende Sprachen laden"))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(checked = vm.ocrMixed, onCheckedChange = vm::changeOcrMixed, enabled = !vm.running)
        Text(t("Check mixed PDFs page by page (otherwise: whole document text or image)", "Gemischte PDFs Seite für Seite prüfen (sonst: ganzes Dokument Text oder Bild)"), style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(checked = vm.ocrKeepImages, onCheckedChange = vm::changeOcrKeepImages, enabled = !vm.running)
        Text(t("Keep pictures from the scans (at most 100 dpi)", "Abbildungen aus den Scans übernehmen (höchstens 100 dpi)"), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val ready = !vm.running && installed.isNotEmpty() && downloading == null
        OutlinedButton(onClick = {
            pickFile.launch(arrayOf("application/pdf", "application/epub+zip", "image/jpeg", "image/png",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        }, enabled = ready) { Text(t("Recognize file…", "Datei erkennen…")) }
        OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = ready) { Text(t("Image folder…", "Bildordner…")) }
    }
    if (installed.isEmpty()) {
        Text(t("Load at least one language first.", "Zuerst mindestens eine Sprache laden."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (vm.ocrInfo.isNotEmpty()) Text(vm.ocrInfo, style = MaterialTheme.typography.bodySmall)
    if (vm.ocrText.isNotEmpty()) {
        OutlinedTextField(
            value = vm.ocrText, onValueChange = vm::editOcrText, enabled = !vm.running, minLines = 6, maxLines = 14,
            label = { Text(t("Recognized text (editable)", "Erkannter Text (korrigierbar)")) }, modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::stripOcrImages, enabled = !vm.running && imageIds(vm.ocrText).isNotEmpty()) { Text(t("Remove images", "Bilder entfernen")) }
            Button(onClick = vm::translateOcr, enabled = !vm.running) { Text(t("Translate this text", "Diesen Text übersetzen")) }
        }
        Text(t("Save recognized text as", "Erkannten Text speichern als"), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ExportFormat.entries.forEach { format ->
                OutlinedButton(onClick = { exports.getValue(format).launch(vm.suggestedOcrFileName(format)) }, enabled = !vm.running) { Text(format.label) }
            }
        }
    }
}
