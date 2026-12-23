package app.aichatmcp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import app.aichatmcp.audiobook.AudiobookService
import app.aichatmcp.core.AudiobookNames
import app.aichatmcp.core.BookMeta
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.HERO_READ
import app.aichatmcp.PendingDoc
import app.aichatmcp.core.PIPER_PREFIX
import app.aichatmcp.core.ReadMark
import app.aichatmcp.core.ReaderState
import app.aichatmcp.core.SummaryLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.aichatmcp.speech.SpeechOutput

/**
 * "Buch vorlesen": Der Vorleser (Companion mit Mondlicht-Bild) liest ein Buch ab, Abschnitt für Abschnitt, mit Play, Pause, Stopp und Sprüngen direkt
 * unter dem Bild. Darunter die Stimmen: Erzähler, Männer und Frauen in wörtlicher Rede. Die Stimmen gehören zum Companion Vorleser.
 */
@Composable
fun ReadScreen(vm: ChatViewModel, onBack: () -> Unit, onLoad: () -> Unit, onSaveText: (fileName: String, text: String) -> Unit) {
    // Während das Modell zusammenfasst, soll der Bildschirm nicht ausgehen (bei dunklem Bildschirm drosselt Samsung die Rechenleistung stark)
    val view = LocalView.current
    DisposableEffect(vm.summary.busy) {
        view.keepScreenOn = vm.summary.busy
        onDispose { view.keepScreenOn = false }
    }
    val doc = vm.pendingDoc?.takeIf { !it.image }
    val mark = doc?.let { vm.markFor(it) }
    val image = remember { vm.heroImage(HERO_READ) }
    var explain by remember { mutableStateOf(false) }
    ScreenFrame(t("Read a book", "Buch vorlesen"), onBack) {
        HeroImage(image, "Vorleser")
        ReadTransport(vm, doc, mark)
        BookSection(vm, doc, mark, onLoad)
        if (doc != null || vm.audiobook.running || vm.audiobook.message.isNotEmpty()) AudiobookSection(vm, doc)
        if (doc != null) SummarySection(vm, doc, onSaveText)
        TypewriterText(t("Load a book and I will read it to you, with a voice for every role.", "Lade ein Buch, und ich lese es dir vor, mit einer Stimme für jede Rolle."))
        VoiceSection(vm)
        TextButton(onClick = { explain = !explain }) { Text(if (explain) t("Hide how it works", "Ablauf ausblenden") else t("How does it work?", "Wie funktioniert das?")) }
        if (explain) {
            Text(
                t("Load a book (TXT, MD, DOCX, PDF, EPUB or HTML). Play reads it section by section; pause and stop remember the place, so next time you can continue where you stopped. " +
                    "The language is recognised from the text. With a Piper voice as narrator you can give men and women their own voices: the app recognises who speaks from the accompanying sentence (“said she”), first names and the change of paragraph. Where it cannot tell, the narrator speaks. " +
                    "Piper voices are installed in Settings → Voices.",
                    "Lade ein Buch (TXT, MD, DOCX, PDF, EPUB oder HTML). Play liest es Abschnitt für Abschnitt vor; Pause und Stopp merken sich die Stelle, so kannst du später dort weiterlesen. " +
                        "Die Sprache wird am Text erkannt. Mit einer Piper-Stimme als Erzähler können Männer und Frauen eigene Stimmen bekommen: Die App erkennt, wer spricht, am Begleitsatz („sagte sie“), an Vornamen und am Absatzwechsel. Wo das nicht klappt, spricht der Erzähler. " +
                        "Die Stimmen (Erzähler, Frau, Mann) und das Tempo stellst du unter Setup → Einstellungen → Stimmen ein; Piper-Stimmen installierst du dort auch."),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    VoicePromptDialog(vm)
}

/** Die Tasten direkt unter dem Bild: << < ■ ▶/|| > >> (Sprünge, Stopp, Play und Pause in einer Taste) mit der Anzeige der Stelle darüber. */
@Composable
private fun ReadTransport(vm: ChatViewModel, doc: PendingDoc?, mark: ReadMark?) {
    val reading = vm.docReading
    val playing = vm.readerState == ReaderState.PLAYING
    Text(
        when {
            reading -> buildString {
                append(t("Section ${(vm.readerIndex + 1).coerceAtMost(vm.readerTotal)} of ${vm.readerTotal}", "Abschnitt ${(vm.readerIndex + 1).coerceAtMost(vm.readerTotal)} von ${vm.readerTotal}"))
                if (vm.readerPages > 1) append(t(" · page ${vm.readerPage} of ${vm.readerPages}", " · Seite ${vm.readerPage} von ${vm.readerPages}"))
                if (vm.readerState == ReaderState.PAUSED) append(t(" · paused", " · pausiert"))
                if (vm.readerNote.isNotEmpty()) append(" · ${vm.readerNote}")
            }
            doc != null -> t("Ready: ${doc.name}", "Bereit: ${doc.name}")
            else -> t("No book loaded yet.", "Noch kein Buch geladen.")
        },
        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TransportKey("<<", Modifier.weight(1f), reading, vm::readerJumpBack)
        TransportKey("<", Modifier.weight(1f), reading, vm::readerPrevious)
        TransportKey("■", Modifier.weight(1f), reading, vm::readerStop)
        TransportKey(if (playing) "||" else "▶", Modifier.weight(1.4f), reading || doc != null) {
            if (playing) vm.readerPause() else if (reading) vm.readerPlay() else vm.docRead(fromMark = mark != null)
        }
        TransportKey(">", Modifier.weight(1f), reading, vm::readerNext)
        TransportKey(">>", Modifier.weight(1f), reading, vm::readerJumpForward)
    }
}

@Composable
private fun TransportKey(label: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier.height(56.dp), contentPadding = PaddingValues(horizontal = 0.dp)) {
        Text(label, fontSize = 20.sp, maxLines = 1)
    }
}

/** Das Buch: laden, zuletzt gelesene Bücher fortsetzen, von vorn beginnen oder verwerfen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookSection(vm: ChatViewModel, doc: PendingDoc?, mark: ReadMark?, onLoad: () -> Unit) {
    if (vm.status.isNotBlank() && (doc != null || vm.docReading)) Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    if (doc == null) {
        if (vm.docBusy) {
            Text(t("Reading the file…", "Lese die Datei…"), style = MaterialTheme.typography.bodyMedium)
            return
        }
        if (!vm.docReading) Button(onClick = onLoad, modifier = Modifier.fillMaxWidth()) { Text(t("Load a book…", "Buch laden…")) }
        var forget by remember { mutableStateOf<ReadMark?>(null) }
        vm.markList.take(5).forEach { m ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { vm.resumeMark(m) }, modifier = Modifier.weight(1f), enabled = !vm.docReading) {
                    Text(t("Continue: ${m.name} (${m.chunk + 1}/${m.total})", "Weiterlesen: ${m.name} (${m.chunk + 1}/${m.total})"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { forget = m }, enabled = !vm.docReading) { Text("✕") }
            }
        }
        forget?.let { m -> ForgetMarkDialog(vm, m) { forget = null } }
        return
    }
    Text(
        t("“${doc.name}” – ${doc.text.length} characters.", "„${doc.name}“ – ${doc.text.length} Zeichen.") +
            (if (mark != null) t(" Last read up to section ${mark.chunk + 1} of ${mark.total}: ▶ continues there.", " Zuletzt gelesen bis Abschnitt ${mark.chunk + 1} von ${mark.total}: ▶ setzt dort fort.") else ""),
        style = MaterialTheme.typography.bodyMedium,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (mark != null && !vm.docReading) OutlinedButton(onClick = { vm.docRead() }) { Text(t("From the beginning", "Von vorn")) }
        OutlinedButton(onClick = onLoad, enabled = !vm.docReading) { Text(t("Another book…", "Anderes Buch…")) }
        TextButton(onClick = vm::dismissDoc) { Text(t("Discard", "Verwerfen")) }
    }
}

/** Rückfrage vor dem Entfernen aus der Liste "Weiterlesen": Die gemerkte Stelle ist danach weg, das Buch nicht. */
@Composable
fun ForgetMarkDialog(vm: ChatViewModel, mark: ReadMark, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("Remove from the list?", "Aus der Liste entfernen?")) },
        text = {
            Text(t("“${mark.name}” disappears from the list and the remembered place (section ${mark.chunk + 1} of ${mark.total}) is lost. The file itself is not deleted.",
                "„${mark.name}“ verschwindet aus der Liste, und die gemerkte Stelle (Abschnitt ${mark.chunk + 1} von ${mark.total}) geht verloren. Die Datei selbst wird nicht gelöscht."))
        },
        confirmButton = { TextButton(onClick = { vm.forgetMark(mark); onClose() }) { Text(t("Remove", "Entfernen")) } },
        dismissButton = { TextButton(onClick = onClose) { Text(t("Cancel", "Abbrechen")) } },
    )
}

/**
 * Zusammenfassung des geladenen Buches in drei Stufen: 6 Sätze, ausführlich (ein bis zwei Seiten) und Kapitel für Kapitel mit den wesentlichen Elementen.
 * Lange Bücher brauchen viele Anfragen (Teil für Teil); der Stand wird gespeichert, ein Abbruch kostet nichts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummarySection(vm: ChatViewModel, doc: PendingDoc, onSaveText: (String, String) -> Unit) {
    val runner = vm.summary
    LaunchedEffect(doc.name, doc.text.length) { runner.show(doc.name, doc.text) }
    val short = t("6 sentences", "6 Sätze")
    val detailed = t("Detailed (1–2 pages)", "Ausführlich (1–2 Seiten)")
    val chapters = t("Chapter by chapter", "Kapitel für Kapitel")
    SectionTitle(t("Summary", "Zusammenfassung"))
    val estimate by produceState<Int?>(null, doc.name, doc.text.length, runner.data, runner.busy) {
        value = withContext(Dispatchers.Default) { runner.requests(doc.name, doc.text, SummaryLevel.DETAILED) }
    }
    estimate?.let { n ->
        Text(
            if (n == 0) t("Everything needed is already summarised; the levels appear at once.", "Alles Nötige ist schon zusammengefasst; die Stufen erscheinen sofort.")
            else t("About $n requests to the model for the whole book (part by part). The model for planning from “Write a book” is used; a long book takes long on a phone, a strong model on the PC is much faster. What is done is kept.",
                "Etwa $n Anfragen an das Modell für das ganze Buch (Teil für Teil). Es wird das Modell für die Planung aus „Buch schreiben“ benutzt; ein langes Buch dauert auf dem Handy lange, ein starkes Modell am PC geht viel schneller. Was fertig ist, bleibt erhalten."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { vm.summarize(SummaryLevel.SHORT) }, enabled = !runner.busy) { Text(short) }
        Button(onClick = { vm.summarize(SummaryLevel.DETAILED) }, enabled = !runner.busy) { Text(detailed) }
        Button(onClick = { vm.summarize(SummaryLevel.CHAPTERS) }, enabled = !runner.busy) { Text(chapters) }
    }
    if (runner.busy) {
        LinearProgressIndicator(progress = { if (runner.total == 0) 0f else runner.done.toFloat() / runner.total }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t("Request ${runner.done.coerceAtMost(runner.total) + 1} of ${runner.total.coerceAtLeast(1)}", "Anfrage ${runner.done.coerceAtMost(runner.total) + 1} von ${runner.total.coerceAtLeast(1)}") +
                    (if (runner.what.isNotBlank()) ": ${runner.what}" else ""),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = runner::cancel) { Text(t("Stop", "Anhalten")) }
        }
    }
    if (runner.error.isNotEmpty()) Text(runner.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    val d = runner.data
    val title = doc.name.substringBeforeLast('.')
    if (d != null) {
        SummaryResult(short, d.short, vm, "$title – ${short}.md", onSaveText)
        SummaryResult(detailed, d.detailed, vm, "$title – ${detailed}.md", onSaveText)
        SummaryResult(chapters, d.perChapter, vm, "$title – ${chapters}.md", onSaveText)
    }
}

@Composable
private fun SummaryResult(title: String, text: String, vm: ChatViewModel, fileName: String, onSaveText: (String, String) -> Unit) {
    if (text.isBlank()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onSaveText(fileName.replace(Regex("""[\\/:*?"<>|]"""), "_"), "# ${fileName.removeSuffix(".md")}\n\n$text\n") }) { Text(t("Save…", "Speichern…")) }
                OutlinedButton(onClick = { vm.speakText(text) }, enabled = !vm.docReading) { Text(t("Read aloud", "Vorlesen")) }
            }
        }
    }
}

/**
 * MP3-Hörbuch: jedes Kapitel als eigene MP3-Datei mit Tags, im Unterordner „Autor - Titel“ neben dem Buch. Entweder nur MP3 (schneller) oder
 * zugleich vorlesen. Fehlt die Schreibfreigabe für den Ordner des Buches, öffnet sich einmal die Ordnerauswahl.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudiobookSection(vm: ChatViewModel, doc: PendingDoc?) {
    val export = vm.audiobook
    var dialog by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> vm.audiobookFolderPicked(uri) }
    val request = vm.audiobookFolderRequest
    LaunchedEffect(request) {
        if (request != null) runCatching { pickFolder.launch(request.initial) }.onFailure { vm.audiobookFolderPicked(null) }
    }
    SectionTitle(t("MP3 audiobook", "MP3-Hörbuch"))
    if (export.running) {
        val p = export.progress
        LinearProgressIndicator(progress = { p?.fraction ?: 0f }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (p == null) t("Preparing the voices…", "Bereite die Stimmen vor…") else buildString {
                    append(t("Chapter ${p.chapter} of ${p.chapters}: ${p.chapterTitle}", "Kapitel ${p.chapter} von ${p.chapters}: ${p.chapterTitle}"))
                    append(" · ${(p.fraction * 100).toInt()} %")
                    if (export.remainingSeconds >= 0) append(t(" · about ${AudiobookService.duration(export.remainingSeconds)} left", " · noch etwa ${AudiobookService.duration(export.remainingSeconds)}"))
                    if (export.factor > 0) append(t(" · %.2f s computing per second of audio".format(export.factor), " · %.2f s Rechenzeit je Sekunde Hörzeit".format(export.factor)))
                },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = vm::stopAudiobook) { Text(t("Stop", "Anhalten")) }
        }
        Text(t("Folder: ${export.folder}", "Ordner: ${export.folder}"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    } else if (doc != null) {
        Button(onClick = { dialog = true }, modifier = Modifier.fillMaxWidth()) { Text(t("Save as MP3…", "Als MP3 speichern…")) }
    }
    if (export.message.isNotEmpty() && !export.running) Text(export.message, style = MaterialTheme.typography.bodySmall)
    if (dialog && doc != null) AudiobookDialog(vm, doc) { dialog = false }
}

@Composable
private fun AudiobookDialog(vm: ChatViewModel, doc: PendingDoc, onClose: () -> Unit) {
    val preview by produceState<ChatViewModel.AudiobookPreview?>(null, doc.name, doc.text.length) { value = vm.audiobookPreview() }
    var title by remember { mutableStateOf<String?>(null) }
    var author by remember { mutableStateOf<String?>(null) }
    var alsoRead by remember { mutableStateOf(false) }
    val p = preview
    if (p != null && title == null) {
        title = p.meta.title
        author = p.meta.author
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("Save as MP3", "Als MP3 speichern")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p == null) {
                    Text(t("Finding the chapters…", "Suche die Kapitel…"))
                    return@Column
                }
                OutlinedTextField(author.orEmpty(), { author = it }, label = { Text(t("Author (artist)", "Autor (Interpret)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(title.orEmpty(), { title = it }, label = { Text(t("Book (album)", "Buch (Album)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val folder = AudiobookNames.folder(BookMeta(title.orEmpty().ifBlank { doc.name.substringBeforeLast('.') }, author.orEmpty()))
                Text(
                    t("${p.chapters.size} chapters, one MP3 file each, about %.1f hours. Folder “$folder” next to the book.".format(p.hours),
                        "${p.chapters.size} Kapitel, je eine MP3-Datei, etwa %.1f Stunden. Ordner „$folder“ neben dem Buch.".format(p.hours)),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    p.chapters.take(6).joinToString("\n") { "${it.number}. ${it.title}" } + if (p.chapters.size > 6) "\n…" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
                if (p.problem.isNotEmpty()) Text(p.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                else Text(t("Voices: ${p.voices}", "Stimmen: ${p.voices}"), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().selectable(!alsoRead) { alsoRead = false }) {
                    RadioButton(selected = !alsoRead, onClick = { alsoRead = false })
                    Text(t("Only MP3 (fastest)", "Nur MP3 (am schnellsten)"))
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().selectable(alsoRead) { alsoRead = true }) {
                    RadioButton(selected = alsoRead, onClick = { alsoRead = true })
                    Text(t("MP3 and read aloud at the same time", "MP3 und gleichzeitig vorlesen"))
                }
                if (alsoRead) Text(
                    t("Both use the processor. If reading stutters, stop one of them; the MP3 files continue later where they stopped.",
                        "Beides braucht den Prozessor. Stockt das Vorlesen, eines davon anhalten; die MP3-Dateien machen später dort weiter."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    vm.startAudiobook(BookMeta(title.orEmpty(), author.orEmpty()), alsoRead)
                    onClose()
                },
                enabled = p != null && p.problem.isEmpty() && p.chapters.isNotEmpty(),
            ) { Text(t("Start", "Starten")) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(t("Cancel", "Abbrechen")) } },
    )
}

/** Tempo und Hinweis auf die Stimmen: Die Stimmen selbst (Erzähler, Frau, Mann) stehen unter Einstellungen > Stimmen und gelten überall. */
@Composable
private fun VoiceSection(vm: ChatViewModel) {
    SectionTitle(t("Voices and speed", "Stimmen und Tempo"))
    SpeedSlider(vm.config.speechRate) { vm.setSpeechRate(it) }
    Text(
        t("The narrator, women and men use the default voices from Setup → Settings → Voices. A first-person narrator is read with the voice of their gender. Direct speech changes the voice when the narrator is a Piper voice.",
            "Erzähler, Frauen und Männer sprechen mit den Standardstimmen aus Setup → Einstellungen → Stimmen. Ein Ich-Erzähler wird mit der Stimme seines Geschlechts gelesen. Bei wörtlicher Rede wechselt die Stimme, wenn der Erzähler eine Piper-Stimme ist."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
}
