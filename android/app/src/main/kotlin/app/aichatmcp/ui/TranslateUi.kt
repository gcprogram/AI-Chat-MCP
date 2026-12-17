package app.aichatmcp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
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
import app.aichatmcp.core.translate.OcrProblem
import app.aichatmcp.core.translate.PageLine
import app.aichatmcp.core.translate.PageView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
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

        OcrQuestion(vm)
        Text(
            t("Scans without text are recognized on the “OCR” card; check the result there and continue with “Translate this text”.",
                "Scans ohne Text werden auf der Karte „OCR“ erkannt; dort prüfst du das Ergebnis und machst mit „Diesen Text übersetzen“ weiter."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
        BatchSection(vm)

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

/**
 * Stapelübersetzung: Dateien oder einen ganzen Ordner nacheinander übersetzen und speichern, ohne Eingriff je Datei.
 * Sprachen, Modell und Schalter gelten wie unten eingestellt; das Ergebnis steht als Bericht hier.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchSection(vm: TranslateViewModel) {
    var open by remember { mutableStateOf(vm.batchFolder != null || vm.batchFiles.isNotEmpty() || vm.batchReport.isNotEmpty()) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::chooseBatchFolder) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.chooseBatchFiles(uris) }
    val pickTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::chooseBatchTarget) }
    TextButton(onClick = { open = !open }) {
        Text(if (open) t("Hide batch translation", "Stapelübersetzung ausblenden") else t("Translate several files or a folder…", "Mehrere Dateien oder einen Ordner übersetzen…"))
    }
    if (!open) return
    SectionTitle(t("Batch translation", "Stapelübersetzung"))
    Text(
        t(
            "Translates every document (TXT, MD, DOCX, PDF, EPUB, HTML) one after the other and saves each as “Name (language)”. Documents without text (scans) or already in the target language are skipped. Languages, model and options: as set below; glossary: the saved one.",
            "Übersetzt alle Dokumente (TXT, MD, DOCX, PDF, EPUB, HTML) nacheinander und speichert jedes als „Name (Sprache)“. Dokumente ohne Text (Scans) oder schon in der Zielsprache werden übersprungen. Sprachen, Modell und Schalter: wie unten eingestellt; Glossar: das gespeicherte.",
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    val chosen = when {
        vm.batchFolder != null -> t("Folder “${vm.batchFolderName}”", "Ordner „${vm.batchFolderName}“")
        vm.batchFiles.isNotEmpty() -> t("${vm.batchFiles.size} file(s)", "${vm.batchFiles.size} Datei(en)")
        else -> t("Nothing chosen yet.", "Noch nichts gewählt.")
    }
    Text(chosen, style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = !vm.running) { Text(t("Folder…", "Ordner…")) }
        OutlinedButton(onClick = { pickFiles.launch(arrayOf("*/*")) }, enabled = !vm.running) { Text(t("Files…", "Dateien…")) }
        OutlinedButton(onClick = { pickTarget.launch(null) }, enabled = !vm.running) { Text(t("Target folder…", "Zielordner…")) }
        if (vm.batchTarget != null) TextButton(onClick = { vm.chooseBatchTarget(null) }, enabled = !vm.running) { Text(t("Default target", "Standardziel")) }
    }
    vm.batchTargetText().takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Text(t("Format", "Format"), style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ExportFormat.entries.forEach { format ->
            FilterChip(selected = vm.batchFormat == format, onClick = { vm.changeBatchFormat(format) }, label = { Text(format.label) }, enabled = !vm.running)
        }
    }
    if (vm.batchFolder != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = vm.batchRecursive, onCheckedChange = vm::changeBatchRecursive, enabled = !vm.running)
            Text(t("Include subfolders (structure is mirrored)", "Unterordner einbeziehen (Aufbau wird gespiegelt)"), style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(checked = vm.batchOverwrite, onCheckedChange = vm::changeBatchOverwrite, enabled = !vm.running)
        Text(t("Overwrite existing translations", "Vorhandene Übersetzungen überschreiben"), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vm.running) {
            Button(onClick = vm::cancel) { Text(t("Cancel", "Abbrechen")) }
        } else {
            Button(onClick = vm::startBatch, enabled = vm.batchFolder != null || vm.batchFiles.isNotEmpty()) { Text(t("Translate all", "Alle übersetzen")) }
        }
    }
    if (vm.running && vm.status.isNotEmpty()) Text(vm.status, style = MaterialTheme.typography.bodySmall)
    if (vm.batchReport.isNotEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(vm.batchReport, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp)) }
        }
    }
}

private const val PREVIEW_CHARS = 1500

/**
 * Seitenbild der Texterkennung mit rot umrahmter Zeile. Zoomen mit zwei Fingern, verschieben mit einem (nur vergrößert, sonst scrollt die
 * Karte), Doppeltipp: auf die umrahmte Zeile zoomen bzw. zurück. Die Ansicht wird übergeben: sonst bliebe nach einer neuen Erkennung das alte
 * Bild stehen (gleiche Seitennummer, Compose überspringt das Neuzeichnen).
 */
@Composable
private fun OcrPageImage(vm: TranslateViewModel, page: Int, view: PageView, mark: PageLine?) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, page, view) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            vm.ocrPreview(page)?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }
    }
    var scale by remember(view) { mutableStateOf(1f) }
    var offset by remember(view) { mutableStateOf(Offset.Zero) }
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(o: Offset, s: Float) = Offset(
        o.x.coerceIn(-(s - 1) * pageSize.width / 2, (s - 1) * pageSize.width / 2),
        o.y.coerceIn(-(s - 1) * pageSize.height / 2, (s - 1) * pageSize.height / 2),
    )
    fun centerOn(line: PageLine, s: Float): Offset {
        val f = pageSize.width / view.width
        val cx = ((line.x0 + line.x1) / 2 * f - pageSize.width / 2).toFloat()
        val cy = ((line.y0 + line.y1) / 2 * f - pageSize.height / 2).toFloat()
        return clamp(Offset(-cx * s, -cy * s), s)
    }
    LaunchedEffect(mark, pageSize) { if (mark != null && scale > 1.01f && pageSize != IntSize.Zero) offset = centerOn(mark, scale) }
    Box(
        Modifier.fillMaxWidth().height(260.dp).background(Color(0xFF808080)).clipToBounds()
            .pointerInput(view) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1 || scale > 1.01f) {
                            val s = (scale * event.calculateZoom()).coerceIn(1f, 8f)
                            offset = clamp(offset * (s / scale) + event.calculatePan(), s)
                            scale = s
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(view, mark) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1.01f) { scale = 1f; offset = Offset.Zero }
                    else { scale = 3f; offset = mark?.let { centerOn(it, 3f) } ?: Offset.Zero }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap ?: return@Box
        Box(
            Modifier.aspectRatio((view.width / view.height).toFloat()).onSizeChanged { pageSize = it }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        ) {
            Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            if (mark != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val f = (size.width / view.width).toFloat()
                    drawRect(Color.Red, topLeft = Offset((mark.x0 * f).toFloat() - 4, (mark.y0 * f).toFloat() - 4),
                        size = Size(((mark.x1 - mark.x0) * f).toFloat() + 8, ((mark.y1 - mark.y0) * f).toFloat() + 8), style = Stroke(width = 4f))
                }
            }
        }
    }
}

/** Das geprüfte Wort mit etwas Text davor und danach, das Wort fett hinterlegt. */
private fun ocrContext(text: String, p: OcrProblem): AnnotatedString {
    val from = maxOf(0, p.start - 50)
    val to = minOf(text.length, p.end + 50)
    return buildAnnotatedString {
        if (from > 0) append("…")
        append(text.substring(from, minOf(p.start, text.length)).replace('\n', ' '))
        pushStyle(SpanStyle(fontWeight = FontWeight.Bold, background = Color(0xFFFFB000)))
        append(text.substring(minOf(p.start, text.length), minOf(p.end, text.length)))
        pop()
        append(text.substring(minOf(p.end, text.length), to).replace('\n', ' '))
        if (to < text.length) append("…")
    }
}

/** Unbekannte Wörter im Textfeld hinterlegen, das gerade geprüfte kräftiger (gleiche Länge: Identitäts-Abbildung). */
private class OcrHighlight(private val problems: List<OcrProblem>, private val color: Color, private val current: OcrProblem?) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)
        for (p in problems) {
            if (p.end <= text.length && text.text.regionMatches(p.start, p.word, 0, p.word.length)) {
                builder.addStyle(SpanStyle(background = if (p == current) Color(0xFFFFB000) else color), p.start, p.end)
            }
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is OcrHighlight && other.problems == problems && other.current == current
    override fun hashCode() = problems.hashCode() * 31 + (current?.hashCode() ?: 0)
}

@Composable
private fun OcrReplaceDialog(initial: String, onDismiss: () -> Unit, onReplace: (String, String) -> Unit) {
    var old by remember { mutableStateOf(initial) }
    var new by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Replace everywhere", "Überall ersetzen")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(old, { old = it }, label = { Text(t("Word", "Wort")) }, singleLine = true)
                OutlinedTextField(new, { new = it }, label = { Text(t("replace with", "ersetzen durch")) }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onReplace(old, new) }, enabled = old.isNotBlank()) { Text(t("Replace", "Ersetzen")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("Cancel", "Abbrechen")) } },
    )
}

/** Die Rückfrage, wenn „Übersetzen“ ein Dokument ohne Text findet (erscheint auf der Karte Übersetzen und auf der Karte OCR). */
@Composable
private fun OcrQuestion(vm: TranslateViewModel) {
    vm.ocrQuestion?.let { question ->
        AlertDialog(
            onDismissRequest = { vm.answerOcr(false) },
            title = { Text(t("Text recognition", "Texterkennung")) },
            text = { Text(question) },
            confirmButton = { TextButton(onClick = { vm.answerOcr(true) }) { Text(t("Recognize", "Erkennen")) } },
            dismissButton = { TextButton(onClick = { vm.answerOcr(false) }) { Text(t("No", "Nein")) } },
        )
    }
}

/**
 * Eigene Karte Texterkennung (OCR): gescannte Dokumente oder Bilder in Text verwandeln, prüfen, speichern. Teilt den Zustand mit der Karte Übersetzen
 * ([TranslateViewModel]): Findet ein Übersetzungslauf ein Dokument ohne Text, landet das Ergebnis hier; „Diesen Text übersetzen“ führt zurück ([onTranslate]).
 */
@Composable
fun OcrScreen(vm: TranslateViewModel, onBack: () -> Unit, onTranslate: () -> Unit) {
    ScreenFrame(t("Text recognition (OCR)", "Texterkennung (OCR)"), onBack) {
        OcrQuestion(vm)
        OcrSection(vm, onTranslate)
    }
}

/**
 * Texterkennung (OCR) für gescannte Dokumente: Sprachdateien laden, Datei oder Bildordner erkennen, Ergebnis korrigieren, speichern
 * (auch ohne Bilder) oder übersetzen ([onTranslate] wechselt danach zur Karte Übersetzen).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OcrSection(vm: TranslateViewModel, onTranslate: () -> Unit) {
    var current by remember { mutableStateOf<OcrProblem?>(null) }
    var correction by remember { mutableStateOf("") }
    var showReplace by remember { mutableStateOf(false) }
    val installed = remember(vm.ocrVersion) { vm.installedOcrLanguages() }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::recognizeFile) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::recognizeFolder) }
    val exports = ExportFormat.entries.associateWith { format ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mimeType)) { uri -> uri?.let { vm.exportOcr(format, it) } }
    }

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
        // auch nur fehlende Wörterlisten (Prüfschritt): früher blieb der Knopf dann grau
        val listsMissing = remember(vm.ocrVersion, vm.ocrLanguages) { vm.ocrWordListsMissing() }
        OutlinedButton(onClick = vm::downloadOcrLanguages, enabled = !vm.running && (vm.ocrLanguages.any { it !in installed } || listsMissing)) {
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
    // Fortschritt der Erkennung (stand früher nur auf der Karte Übersetzen); Status und Fehler bleiben danach stehen
    if (vm.ocrRunning) {
        LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(vm.status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::cancel) { Text(t("Cancel", "Abbrechen")) }
        }
    } else if (vm.status.startsWith(t("Error", "Fehler")) || vm.status.startsWith(t("Cancelled", "Abgebrochen"))) {
        Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (vm.ocrInfo.isNotEmpty()) Text(vm.ocrInfo, style = MaterialTheme.typography.bodySmall)
    if (vm.ocrText.isNotEmpty()) {
        // Prüfschritt: Qualität, Seitenbild mit der Zeile des geprüften Worts, Korrekturkarte, Markierungen im Text.
        // Tastatur offen und Korrekturkarte da: nur Bild und Karte, damit die Tastatur nicht alles verdeckt
        val compact = WindowInsets.isImeVisible && current != null
        if (vm.ocrQuality.isNotEmpty() && !compact) Text(vm.ocrQuality, style = MaterialTheme.typography.bodySmall)
        if (vm.ocrWordsMissing && downloading == null && !compact) {
            OutlinedButton(onClick = vm::downloadOcrLanguages, enabled = !vm.running) { Text(t("Load word list", "Wörterliste laden")) }
        }
        if (vm.ocrPageCount > 0) {
            if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.ocrShowPage(vm.ocrPage - 1) }, enabled = vm.ocrPage > 0) { Text("◀") }
                Text(t("Page ${vm.ocrPage + 1}/${vm.ocrPageCount}", "Seite ${vm.ocrPage + 1}/${vm.ocrPageCount}"), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { vm.ocrShowPage(vm.ocrPage + 1) }, enabled = vm.ocrPage < vm.ocrPageCount - 1) { Text("▶") }
            }
            vm.ocrView(vm.ocrPage)?.let { view -> OcrPageImage(vm, vm.ocrPage, view, vm.ocrMark) }
        }
        fun jump(direction: Int) {
            val target = vm.ocrJump(direction, current?.start ?: -1) ?: return
            current = target
            correction = target.word
        }
        if (!compact) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { jump(-1) }, enabled = vm.ocrProblems.isNotEmpty()) { Text(t("◀ Unknown", "◀ Unbekannt")) }
            TextButton(onClick = { jump(1) }, enabled = vm.ocrProblems.isNotEmpty()) { Text(t("Unknown ▶", "Unbekannt ▶")) }
            TextButton(onClick = { showReplace = true }, enabled = !vm.running) { Text(t("Replace…", "Ersetzen…")) }
        }
        current?.let { problem ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(ocrContext(vm.ocrText, problem), style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(correction, { correction = it }, singleLine = true, label = { Text(t("Correction", "Korrektur")) },
                            modifier = Modifier.weight(1f))
                        Button(onClick = {
                            vm.replaceOcrRange(problem.start, problem.end, problem.word, correction)
                            current = null
                            jump(1)
                        }, enabled = correction.isNotBlank() && !vm.running) { Text(t("Apply", "Übernehmen")) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { vm.addOcrWord(problem.word); current = null; jump(1) }) { Text(t("Correct: add to dictionary", "Ist richtig: ins Wörterbuch")) }
                        TextButton(onClick = { jump(1) }) { Text(t("Skip", "Überspringen")) }
                    }
                }
            }
        }
        if (!compact) OutlinedTextField(
            value = vm.ocrText, onValueChange = vm::editOcrText, enabled = !vm.running, minLines = 6, maxLines = 14,
            label = { Text(t("Recognized text (editable)", "Erkannter Text (korrigierbar)")) }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = OcrHighlight(vm.ocrProblems, MaterialTheme.colorScheme.errorContainer, current),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::stripOcrImages, enabled = !vm.running && imageIds(vm.ocrText).isNotEmpty()) { Text(t("Remove images", "Bilder entfernen")) }
            Button(onClick = { vm.translateOcr(); onTranslate() }, enabled = !vm.running) { Text(t("Translate this text", "Diesen Text übersetzen")) }
        }
        if (showReplace) {
            OcrReplaceDialog(current?.word.orEmpty(), onDismiss = { showReplace = false }) { old, new ->
                showReplace = false
                current = null
                vm.replaceOcrWord(old, new)
            }
        }
        Text(t("Save recognized text as", "Erkannten Text speichern als"), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ExportFormat.entries.forEach { format ->
                OutlinedButton(onClick = { exports.getValue(format).launch(vm.suggestedOcrFileName(format)) }, enabled = !vm.running) { Text(format.label) }
            }
        }
    }
}
