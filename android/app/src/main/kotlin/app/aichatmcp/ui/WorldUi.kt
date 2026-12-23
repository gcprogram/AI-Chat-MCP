@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.aichatmcp.FigureDepth
import app.aichatmcp.WorldViewModel
import app.aichatmcp.core.PlotPattern
import app.aichatmcp.core.PlotWorld
import app.aichatmcp.core.WorldChoice
import app.aichatmcp.core.WorldRule

/** Dieselben Zeichen am Suchknopf und am Übernehmen-Knopf der Antwort. */
private const val RULES_ICON = "📜"
private const val PATTERN_ICON = "🧩"

/** Welten und Plot-Regeln: Liste der Welten; geöffnet: Bücher befragen, Weltregeln und Plot-Muster suchen, prüfen und ändern. */
@Composable
fun WorldScreen(vm: WorldViewModel, onBack: () -> Unit) {
    val world = vm.world
    BackHandler(enabled = world != null && !vm.running) { vm.close() }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    ScreenFrame(world?.name ?: t("Worlds and plot rules", "Welten und Plot-Regeln"), { if (world != null && !vm.running) vm.close() else onBack() }) {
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
        if (world == null) WorldList(vm) else WorldView(vm, world)
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)

@Composable
private fun WorldList(vm: WorldViewModel) {
    var name by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf<PlotWorld?>(null) }
    Hint(t("A world holds what always applies in it (“only silver hurts werewolves”) and plot patterns: how an encounter typically unfolds, step by step. You write both yourself or let the model read them out of a book. In a new story or a new book you then choose the world.",
        "Eine Welt hält fest, was in ihr immer gilt („nur Silber verletzt Werwölfe“), und Plot-Muster: wie eine Begegnung typischerweise abläuft, Schritt für Schritt. Beides schreibst du selbst oder lässt es vom Modell aus einem Buch herauslesen. In einer neuen Geschichte oder einem neuen Buch wählst du dann die Welt."))
    vm.worlds.forEach { w ->
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    RawText(w.name, style = MaterialTheme.typography.titleSmall)
                    RawText(summary(w), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                OutlinedButton(onClick = { vm.open(w.id) }) { Text(t("Open", "Öffnen")) }
                TextButton(onClick = { delete = w }) { Text(t("Delete", "Löschen")) }
            }
        }
    }
    SectionTitle(t("New world", "Neue Welt"))
    TextSetting(t("Name", "Name"), name, { name = it })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.create(name, example = false); name = "" }, enabled = name.isNotBlank()) { Text(t("Create", "Anlegen")) }
        OutlinedButton(onClick = { vm.create(name, example = true); name = "" }) { Text(t("Example: ghosts and horror", "Beispiel: Geister und Horror")) }
    }
    delete?.let { w ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text(t("Delete this world?", "Diese Welt löschen?")) },
            text = {
                Text(t("“${w.name}” (${summary(w)}) is deleted for good, including the book texts in its archive. Stories and books that already use it keep their copy.",
                    "„${w.name}“ (${summary(w)}) wird endgültig gelöscht, samt den Buchtexten in ihrer Ablage. Geschichten und Bücher, die sie schon benutzen, behalten ihre Kopie."))
            },
            confirmButton = { TextButton(onClick = { vm.delete(w.id); delete = null }) { Text(t("Delete", "Löschen")) } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text(t("Cancel", "Abbrechen")) } },
        )
    }
}

private fun summary(w: PlotWorld): String =
    tNow("${w.rules.size} rules · ${w.patterns.size} patterns · ${w.books.size} books", "${w.rules.size} Regeln · ${w.patterns.size} Muster · ${w.books.size} Bücher")

@Composable
private fun WorldView(vm: WorldViewModel, w: PlotWorld) {
    // Vorschläge des Modells stehen oben: sie warten auf eine Entscheidung
    if (vm.foundRules.isNotEmpty()) FoundRules(vm)
    vm.foundPattern?.let { FoundPattern(vm, it) }
    vm.answer?.let { a ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RawText(a.question, style = MaterialTheme.typography.titleSmall)
                SelectionContainer { RawText(a.text, style = MaterialTheme.typography.bodyMedium) }
                a.quotes.forEach { RawText("„$it“", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                if (a.quotes.isEmpty()) RawText(tNow("No quote found in the book: please check.", "Kein Zitat im Buch gefunden: bitte prüfen."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButtonOutlined(RULES_ICON, t("Take over as rules", "Als Regeln übernehmen"), vm::answerToRules)
                    IconButtonOutlined(PATTERN_ICON, t("Take over as pattern", "Als Muster übernehmen"), vm::answerToPattern)
                }
            }
        }
    }
    BooksPart(vm, w)
    RulesPart(vm, w)
    PatternsPart(vm, w)
    TextSetting(t("Name of the world", "Name der Welt"), w.name, { v -> vm.edit { it.copy(name = v) } })
}

@Composable
private fun BooksPart(vm: WorldViewModel, w: PlotWorld) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::addBook) }
    SectionTitle(t("Read out of books", "Aus Büchern herauslesen"))
    w.books.forEach { name ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RawText(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            TextButton(onClick = { vm.removeBook(name) }) { RawText("✕") }
        }
    }
    OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text(if (w.books.isEmpty()) t("Add a book…", "Buch hinzufügen…") else t("Another book…", "Weiteres Buch…")) }
    if (w.books.isEmpty()) {
        Hint(t("EPUB, PDF, DOCX, TXT, MD or HTML. The text stays on the phone; only the passages that fit a question go to the chosen model.",
            "EPUB, PDF, DOCX, TXT, MD oder HTML. Der Text bleibt auf dem Handy; nur die Stellen, die zu einer Frage passen, gehen an das gewählte Modell."))
        return
    }
    val topic = vm.topic
    TextSetting(t("Question or topic, e.g. “How does an encounter with a ghost unfold?”", "Frage oder Thema, z. B. „Wie läuft eine Begegnung mit einem Geist ab?“"), topic, { vm.topic = it }, minLines = 2, maxLines = 5)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = vm::ask, enabled = topic.isNotBlank()) { IconLabel("💬", t("Ask", "Frage stellen")) }
        IconButtonOutlined(RULES_ICON, if (topic.isBlank()) t("Find world rules (whole book)", "Weltregeln suchen (ganzes Buch)") else t("Find world rules", "Weltregeln suchen"), vm::findRules)
        IconButtonOutlined(PATTERN_ICON, t("Typical pattern (several scenes)", "Typisches Muster (mehrere Szenen)"), { vm.findPattern(single = false) }, enabled = topic.isNotBlank())
        IconButtonOutlined("🎬", t("Sub-plot (one scene)", "Sub-Plot (eine Szene)"), { vm.findPattern(single = true) }, enabled = topic.isNotBlank())
    }
    Hint(t("Typical pattern: what several such scenes have in common. Sub-plot: the course of the one scene that fits best.",
        "Typisches Muster: was mehrere solche Szenen gemeinsam haben. Sub-Plot: der Ablauf der einen Szene, die am besten passt."))
    val same = t("As in the settings", "Wie in den Einstellungen")
    val options = listOf(
        "" to same, "local" to tNow("On this phone", "Auf diesem Handy") + vm.localLabel().let { if (it.isNotBlank()) ": $it" else "" },
        "server" to tNow("External model", "Externes Modell") + vm.externalLabel().let { if (it.isNotBlank()) ": $it" else "" },
    )
    DropdownField(t("Model for reading", "Modell für die Auswertung"), options.map { it.second }, options.firstOrNull { it.first == vm.modelChoice }?.second ?: same,
        { chosen -> vm.setModel(options.first { it.second == chosen }.first) }, raw = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(vm.depth == FigureDepth.QUICK, { vm.depth = FigureDepth.QUICK }, { Text(t("Quick", "Schnell")) })
        FilterChip(vm.depth == FigureDepth.NORMAL, { vm.depth = FigureDepth.NORMAL }, { Text("Normal") })
        FilterChip(vm.depth == FigureDepth.THOROUGH, { vm.depth = FigureDepth.THOROUGH }, { Text(t("Thorough (slow)", "Gründlich (langsam)")) })
    }
}

@Composable
private fun Evidence(quote: String) = RawText(
    if (quote.isEmpty()) tNow("no quote found: please check", "kein Zitat gefunden: bitte prüfen") else "„$quote“",
    style = MaterialTheme.typography.bodySmall, color = if (quote.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
)

@Composable
private fun FoundRules(vm: WorldViewModel) {
    var editing by remember { mutableIntStateOf(-1) }
    SectionTitle(t("Found rules", "Gefundene Regeln"))
    vm.foundRules.forEachIndexed { i, (rule, on) ->
        Row(Modifier.fillMaxWidth().clickable { vm.toggleRule(i) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(on, { vm.toggleRule(i) })
            Column(Modifier.weight(1f)) {
                if (editing == i) TextSetting(t("Rule", "Regel"), rule.text, { vm.changeRule(i, it) }, minLines = 2, maxLines = 6)
                else RawText(rule.text, style = MaterialTheme.typography.bodyMedium)
                Evidence(rule.evidence)
            }
            TextButton(onClick = { editing = if (editing == i) -1 else i }) { RawText(if (editing == i) "✔️" else "✏️") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = vm::takeRules, enabled = vm.foundRules.any { it.second }) { Text(t("Take over", "Übernehmen")) }
        TextButton(onClick = vm::discardRules) { Text(t("Discard", "Verwerfen")) }
    }
}

@Composable
private fun PatternFields(p: PlotPattern, onChange: (PlotPattern) -> Unit) {
    TextSetting(t("Name of the pattern", "Name des Musters"), p.name, { onChange(p.copy(name = it)) })
    TextSetting(t("Starts when (optional)", "Beginnt, wenn (optional)"), p.trigger, { onChange(p.copy(trigger = it)) }, minLines = 1, maxLines = 3)
    TextSetting(t("Steps in order, one per line", "Schritte der Reihe nach, je Zeile einer"), p.steps.joinToString("\n") { it.text }, { onChange(p.withStepText(it)) }, minLines = 4, maxLines = 24)
}

@Composable
private fun FoundPattern(vm: WorldViewModel, p: PlotPattern) {
    SectionTitle(t("Found plot pattern", "Gefundenes Plot-Muster"))
    PatternFields(p) { vm.foundPattern = it }
    StepEvidence(p)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = vm::takePattern, enabled = p.name.isNotBlank() && p.steps.any { it.text.isNotBlank() }) { Text(t("Take over", "Übernehmen")) }
        TextButton(onClick = { vm.foundPattern = null }) { Text(t("Discard", "Verwerfen")) }
    }
}

@Composable
private fun StepEvidence(p: PlotPattern) {
    var open by remember(p.name) { mutableStateOf(false) }
    if (p.steps.none { it.evidence.isNotEmpty() }) return
    TextButton(onClick = { open = !open }) { Text(if (open) t("Hide quotes", "Belege ausblenden") else t("Show quotes from the book", "Belege aus dem Buch zeigen")) }
    if (open) p.steps.filter { it.text.isNotBlank() }.forEachIndexed { i, s ->
        RawText("${i + 1}. ${s.text}", style = MaterialTheme.typography.bodySmall)
        if (s.evidence.isNotEmpty()) Evidence(s.evidence)
    }
}

@Composable
private fun RulesPart(vm: WorldViewModel, w: PlotWorld) {
    var editing by remember(w.id) { mutableIntStateOf(-1) }
    var added by remember(w.id) { mutableStateOf("") }
    SectionTitle(t("World rules", "Weltregeln"))
    Hint(t("Tap a rule to change it. “Always” rules are in every request; the others whenever they fit the chapter or scene (and all of them as long as there is room).",
        "Tippe eine Regel an, um sie zu ändern. Regeln mit „immer“ stehen in jeder Anfrage; die übrigen, wenn sie zum Kapitel oder zur Szene passen (und alle, solange der Platz reicht)."))
    w.rules.forEachIndexed { i, r ->
        fun change(rule: WorldRule) = vm.edit { it.copy(rules = it.rules.mapIndexed { k, old -> if (k == i) rule else old }) }
        if (editing == i) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextSetting(t("Rule", "Regel"), r.text, { change(r.copy(text = it)) }, minLines = 2, maxLines = 6)
                if (r.evidence.isNotEmpty()) Evidence(r.evidence)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(r.always, { change(r.copy(always = it)) })
                    Text(t("Always", "Immer"), Modifier.weight(1f))
                    TextButton(onClick = { editing = -1; vm.edit { it.copy(rules = it.rules.filterIndexed { k, _ -> k != i }) } }) { Text(t("Delete", "Löschen")) }
                    TextButton(onClick = { editing = -1 }) { Text(t("Done", "Fertig")) }
                }
            }
        } else RawText("• " + r.text + if (r.always) tNow(" (always)", " (immer)") else "", Modifier.fillMaxWidth().clickable { editing = i }.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium)
    }
    TextSetting(t("New rule", "Neue Regel"), added, { added = it }, minLines = 1, maxLines = 4)
    OutlinedButton(onClick = { val text = added.trim(); vm.edit { it.copy(rules = it.rules + WorldRule(text)) }; added = "" }, enabled = added.isNotBlank()) { Text(t("Add rule", "Regel hinzufügen")) }
}

@Composable
private fun PatternsPart(vm: WorldViewModel, w: PlotWorld) {
    var editing by remember(w.id) { mutableIntStateOf(-1) }
    SectionTitle(t("Plot patterns", "Plot-Muster"))
    w.patterns.forEachIndexed { i, p ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (editing == i) {
                    PatternFields(p) { changed -> vm.edit { it.copy(patterns = it.patterns.mapIndexed { k, old -> if (k == i) changed else old }) } }
                    StepEvidence(p)
                    Row {
                        TextButton(onClick = { editing = -1; vm.edit { it.copy(patterns = it.patterns.filterIndexed { k, _ -> k != i }) } }) { Text(t("Delete", "Löschen")) }
                        TextButton(onClick = { editing = -1 }) { Text(t("Done", "Fertig")) }
                    }
                } else Column(Modifier.fillMaxWidth().clickable { editing = i }) {
                    RawText(p.name, style = MaterialTheme.typography.titleSmall)
                    RawText(p.steps.filter { it.text.isNotBlank() }.joinToString(" → ") { it.text }, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    OutlinedButton(onClick = { vm.edit { it.copy(patterns = it.patterns + PlotPattern(tNow("New pattern", "Neues Muster"))) }; editing = w.patterns.size }) { Text(t("New pattern", "Neues Muster")) }
}

/**
 * Auswahl im Formular einer Geschichte oder eines Buches: welche Welt gilt, welche Muster vorkommen und in welchen Kapiteln/Szenen. Ohne Eingriff verteilen sich die
 * Muster gleichmäßig nacheinander; dasselbe Muster lässt sich mehrmals einsetzen.
 */
@Composable
fun WorldPicker(worlds: List<PlotWorld>, choice: WorldChoice, count: Int, unit: String, onChange: (WorldChoice) -> Unit, onOpenWorlds: (() -> Unit)? = null) {
    SectionTitle(t("World and plot patterns (optional)", "Welt und Plot-Muster (optional)"))
    val none = tNow("No world", "Keine Welt")
    val labels = worlds.mapIndexed { i, w -> w.name + if (worlds.indexOfFirst { it.name == w.name } != i) " (${w.id})" else "" }
    val world = worlds.firstOrNull { it.id == choice.worldId }
    DropdownField(t("World", "Welt"), listOf(none) + labels, world?.let { labels[worlds.indexOf(it)] } ?: none, { chosen ->
        onChange(labels.indexOf(chosen).let { if (it < 0) WorldChoice() else WorldChoice(worlds[it].id) })
    }, raw = true)
    if (onOpenWorlds != null) TextButton(onClick = onOpenWorlds) { Text(t("Edit worlds, ask books…", "Welten bearbeiten, Bücher befragen…")) }
    if (world == null) return
    val uses = choice.uses(count)
    if (world.patterns.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        world.patterns.forEach { p -> OutlinedButton(onClick = { onChange(choice.add(p, count)) }) { RawText("+ ${p.name}") } }
    }
    uses.forEachIndexed { i, u ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            RawText("${i + 1}. ${u.pattern.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            fun number(v: Int) = if (v <= 0) "" else v.toString()
            TextSetting(t("from", "von"), number(u.from), { onChange(choice.range(i, it.toIntOrNull() ?: 0, u.to, count)) }, Modifier.weight(0.45f), keyboard = KeyboardType.Number)
            TextSetting(t("to", "bis"), number(u.to), { onChange(choice.range(i, u.from, it.toIntOrNull() ?: 0, count)) }, Modifier.weight(0.45f), keyboard = KeyboardType.Number)
            TextButton(onClick = { onChange(choice.remove(i)) }) { RawText("✕") }
        }
    }
    Hint(
        tNow("All ${world.rules.size} rules of this world apply. ", "Alle ${world.rules.size} Regeln dieser Welt gelten. ") +
            (if (world.patterns.isEmpty()) tNow("It has no plot patterns yet.", "Plot-Muster hat sie noch keine.")
            else if (uses.isEmpty()) tNow("Tap a pattern to use it.", "Tippe ein Muster an, um es einzusetzen.")
            else tNow("“From/to” are the numbers of the $unit in which the steps happen.", "„Von/bis“ sind die Nummern der $unit, in denen die Schritte geschehen.")),
    )
}
