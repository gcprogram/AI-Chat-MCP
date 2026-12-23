@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import app.aichatmcp.FigureDepth
import app.aichatmcp.FigureViewModel
import app.aichatmcp.core.FigureProfile
import app.aichatmcp.core.Persona
import kotlinx.coroutines.launch

/** Companion aus einer Figur: Buch laden und Figur antippen, oder im Netz suchen; danach das Blatt prüfen und anlegen. */
@Composable
fun FigureScreen(vm: FigureViewModel, onBack: () -> Unit, onCreate: (Persona) -> Unit) {
    val web = vm.webTab
    val profile = vm.profile
    BackHandler(enabled = profile != null && !vm.running) { vm.closeProfile() }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    ScreenFrame(t("Companion from a character", "Companion aus einer Figur"), { if (profile != null && !vm.running) vm.closeProfile() else onBack() }) {
        if (vm.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.onPhone) FallbackNote(vm.localLabel())
            RawText(vm.status, style = MaterialTheme.typography.bodySmall)
            if (vm.live.isNotEmpty()) Card(Modifier.fillMaxWidth()) { RawText(vm.live, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
            Button(onClick = vm::stop) { Text(t("Stop", "Anhalten")) }
            return@ScreenFrame
        }
        if (vm.error.isNotEmpty()) RawText(vm.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (vm.status.isNotEmpty()) RawText(vm.status, style = MaterialTheme.typography.bodySmall)
        if (profile != null) {
            ProfileForm(vm, profile, onCreate)
            return@ScreenFrame
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !web, onClick = { vm.webTab = false }, label = { Text(t("From a book (file)", "Aus einem Buch (Datei)")) })
            FilterChip(selected = web, onClick = { vm.webTab = true }, label = { Text(t("From the web", "Aus dem Netz")) })
        }
        if (web) WebPart(vm) else BookPart(vm)
        FigureOptions(vm)
    }
}

@Composable
private fun BookPart(vm: FigureViewModel) {
    val other = vm.otherName
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::openBook) }
    Text(
        t("Load a book (EPUB, PDF, DOCX, TXT, MD, HTML). The app finds the characters; tap one and the model reads the passages about them: description, traits with quotes as evidence, way of speaking and typical sayings. The book is sent only to the model you chose.",
            "Lade ein Buch (EPUB, PDF, DOCX, TXT, MD, HTML). Die App findet die Figuren; tippst du eine an, liest das Modell die Stellen über sie: Beschreibung, Eigenschaften mit Zitat als Beleg, Sprechweise und typische Sprüche. Das Buch geht nur an das gewählte Modell."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    Button(onClick = { pick.launch(arrayOf("*/*")) }) { Text(if (vm.bookName.isEmpty()) t("Load book…", "Buch laden…") else t("Other book…", "Anderes Buch…")) }
    if (vm.bookName.isEmpty()) return
    RawText(vm.bookName, style = MaterialTheme.typography.titleSmall)
    if (vm.hits.isNotEmpty()) {
        SectionTitle(t("Characters (mentions)", "Figuren (Nennungen)"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.hits.forEach { hit -> OutlinedButton(onClick = { vm.analyzeHit(hit) }) { RawText("${hit.name} (${hit.count})") } }
        }
    }
    TextSetting(t("Other name (several names of the same character with commas)", "Anderer Name (mehrere Namen derselben Figur mit Komma)"), other, { vm.otherName = it })
    OutlinedButton(onClick = { vm.analyzeName(other) }, enabled = other.isNotBlank()) { Text(t("Analyze this name", "Diesen Namen auswerten")) }
}

@Composable
private fun WebPart(vm: FigureViewModel) {
    val name = vm.webNameInput
    val work = vm.webWorkInput
    val engine = vm.webEngine
    Text(
        t("Searches AniList (manga, anime) and Wikipedia. Only the name and the work are sent. Faster than a book, but less detailed; typical sayings are rarely found.",
            "Sucht bei AniList (Manga, Anime) und Wikipedia. Gesendet werden nur Name und Werk. Schneller als ein Buch, aber weniger genau; typische Sprüche stehen dort selten."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    TextSetting(t("Character", "Figur"), name, { vm.webNameInput = it })
    TextSetting(t("Book, film or manga (optional)", "Buch, Film oder Manga (optional)"), work, { vm.webWorkInput = it })
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(engine, { vm.webEngine = it })
        Text(t("Also use the web search (sometimes blocked)", "Auch die Websuche nutzen (manchmal blockiert)"), style = MaterialTheme.typography.bodyMedium)
    }
    Button(onClick = { vm.searchWeb(name, work, engine) }, enabled = name.isNotBlank()) { Text(t("Search", "Suchen")) }
    vm.webNotes.forEach { RawText(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    vm.webHits.forEachIndexed { i, hit ->
        Card(Modifier.fillMaxWidth().clickable { vm.toggleWeb(i) }) {
            Row(Modifier.padding(end = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(i in vm.webChosen, { vm.toggleWeb(i) })
                Column {
                    RawText(hit.title, style = MaterialTheme.typography.titleSmall)
                    RawText(hit.source + if (hit.image.isNotEmpty()) tNow(" · with picture", " · mit Bild") else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    RawText(hit.intro, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                }
            }
        }
    }
    if (vm.webHits.isNotEmpty()) Button(onClick = vm::analyzeWeb, enabled = vm.webChosen.isNotEmpty()) { Text(t("Analyze the chosen sources", "Gewählte Quellen auswerten")) }
}

@Composable
private fun FigureOptions(vm: FigureViewModel) {
    val same = t("As in the settings", "Wie in den Einstellungen")
    val local = tNow("On this phone", "Auf diesem Handy") + vm.localLabel().let { if (it.isNotBlank()) ": $it" else "" }
    val server = tNow("External model", "Externes Modell") + vm.externalLabel().let { if (it.isNotBlank()) ": $it" else "" }
    val options = listOf("" to same, "local" to local, "server" to server)
    DropdownField(
        t("Model for the analysis", "Modell für die Auswertung"), options.map { it.second }, options.firstOrNull { it.first == vm.modelChoice }?.second ?: same,
        { chosen -> vm.setModel(options.first { it.second == chosen }.first) }, raw = true,
    )
    Text(t("How much text the model reads", "Wie viel Text das Modell liest"), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(vm.depth == FigureDepth.QUICK, { vm.depth = FigureDepth.QUICK }, { Text(t("Quick", "Schnell")) })
        FilterChip(vm.depth == FigureDepth.NORMAL, { vm.depth = FigureDepth.NORMAL }, { Text("Normal") })
        FilterChip(vm.depth == FigureDepth.THOROUGH, { vm.depth = FigureDepth.THOROUGH }, { Text(t("Thorough (slow)", "Gründlich (langsam)")) })
    }
}

/** Das Figurenblatt zum Prüfen: alles änderbar, Eigenschaften mit Beleg einzeln entfernbar, Bild wählbar. */
@Composable
private fun ProfileForm(vm: FigureViewModel, p: FigureProfile, onCreate: (Persona) -> Unit) {
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pickImage) }
    SectionTitle(t("Picture", "Bild"))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AvatarView(vm.image, p.name.ifBlank { "?" }, 84.dp)
        Column {
            OutlinedButton(onClick = { pick.launch(arrayOf("image/*")) }) { Text(t("Own picture…", "Eigenes Bild…")) }
            if (vm.image != null) TextButton(onClick = { vm.image = null }) { Text(t("No picture", "Kein Bild")) }
        }
    }
    if (vm.images.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.images, key = { it.path }) { file ->
                Box(if (file == vm.image) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier) { AvatarView(file, "?", 72.dp, onClick = { vm.image = file }) }
            }
        }
    }
    TextSetting("Name", p.name, { vm.profile = p.copy(name = it) })
    TextSetting(t("Description", "Beschreibung"), p.description, { vm.profile = p.copy(description = it) }, minLines = 3, maxLines = 12)
    TextSetting(t("Personality", "Charakter"), p.character, { vm.profile = p.copy(character = it) }, minLines = 2, maxLines = 10)
    if (p.traits.isNotEmpty()) {
        SectionTitle(t("Traits and evidence", "Eigenschaften und Belege"))
        p.traits.forEachIndexed { i, trait ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    RawText(trait.name, style = MaterialTheme.typography.bodyMedium)
                    RawText(
                        if (trait.evidence.isEmpty()) tNow("no quote found: please check", "kein Zitat gefunden: bitte prüfen") else "„${trait.evidence}“",
                        style = MaterialTheme.typography.bodySmall, color = if (trait.evidence.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
                    )
                }
                TextButton(onClick = { vm.profile = p.copy(traits = p.traits.filterIndexed { k, _ -> k != i }) }) { RawText("✕") }
            }
        }
    }
    TextSetting(t("Way of speaking", "Sprechweise"), p.speech, { vm.profile = p.copy(speech = it) }, minLines = 1, maxLines = 5)
    TextSetting(
        t("Typical sayings (literal quotes, one per line)", "Typische Sprüche (wörtliche Zitate, je Zeile einer)"), p.sayings.joinToString("\n"),
        { v -> vm.profile = p.copy(sayings = if (v.isEmpty()) emptyList() else v.split("\n")) }, minLines = 2, maxLines = 8,
    )
    TextSetting(t("Greeting", "Begrüßung"), p.greeting, { vm.profile = p.copy(greeting = it) }, minLines = 1, maxLines = 5)
    Text(
        t("Models make mistakes: read it before you create the companion. You can change everything later as well.",
            "Modelle machen Fehler: Lies das Blatt, bevor du den Companion anlegst. Ändern kannst du alles auch später noch."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { scope.launch { vm.buildPersona()?.let { onCreate(it); vm.closeProfile() } } }, enabled = p.name.isNotBlank() && p.description.isNotBlank()) { Text(t("Create companion", "Companion anlegen")) }
        TextButton(onClick = vm::closeProfile) { Text(t("Discard", "Verwerfen")) }
    }
}
