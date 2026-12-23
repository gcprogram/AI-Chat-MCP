package app.aichatmcp.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.StoryViewModel
import app.aichatmcp.core.EntryKind
import app.aichatmcp.core.NarratorMode
import app.aichatmcp.core.Story
import app.aichatmcp.core.StoryDirector
import app.aichatmcp.core.StoryEntry
import app.aichatmcp.core.StoryLength
import app.aichatmcp.core.StoryPlanner
import app.aichatmcp.core.StoryProof

/**
 * Gemeinsame Geschichte (Karte Schreiben): Liste und Formular, darunter die Ansicht einer Geschichte mit Mitlesen, Anhalten, Eingreifen und Export.
 * [onNewCompanion] öffnet den Companion-Editor mit einem leeren Formular; [onSave] = Format ("md", "docx", "txt"), mit Namen, mit Regie.
 */
@Composable
fun StoryScreen(vm: StoryViewModel, chat: ChatViewModel, onBack: () -> Unit, onNewCompanion: () -> Unit, onOpenWorlds: () -> Unit, onSave: (String, Boolean, Boolean) -> Unit) {
    val story = vm.story
    BackHandler(enabled = story != null && !vm.running) { vm.close() }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running // bei dunklem Bildschirm drosseln manche Handys die Rechenleistung stark
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(Unit) { vm.refreshContext() }
    if (story == null) StoryList(vm, chat, onBack, onNewCompanion, onOpenWorlds) else StoryView(vm, chat, story, onBack = { vm.close() }, onSave = onSave)
}

@Composable
private fun StoryModelChoice(vm: StoryViewModel) {
    val same = t("As in the settings", "Wie in den Einstellungen")
    val local = tNow("On this phone", "Auf diesem Handy") + vm.localLabel().let { if (it.isNotBlank()) ": $it" else "" }
    val server = tNow("External model", "Externes Modell") + vm.externalLabel().let { if (it.isNotBlank()) ": $it" else "" }
    val options = listOf("" to same, "local" to local, "server" to server)
    DropdownField(
        t("Model for the story", "Modell für die Geschichte"), options.map { it.second }, options.firstOrNull { it.first == vm.modelChoice }?.second ?: same,
        { chosen -> vm.setModel(options.first { it.second == chosen }.first) }, raw = true,
    )
    if (vm.contextInfo.isNotEmpty()) Text(vm.contextInfo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
}

/** Fragt nach dem Speicherort und sichert dann die Geschichte mit der übergebenen Kennung. Sie übersteht auch einen Neustart der App hinter dem Dateidialog. */
@Composable
private fun storySaver(vm: StoryViewModel): (String) -> Unit {
    var id by rememberSaveable { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let { vm.saveStory(id, it) } }
    return { chosen -> id = chosen; launcher.launch(vm.storyFileName(chosen)) }
}

@Composable
private fun StoryNote(vm: StoryViewModel) {
    if (vm.note.isNotEmpty()) Text(vm.note, style = MaterialTheme.typography.bodySmall, color = if (vm.noteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

/** Stand einer Geschichte in der Liste und in der Rückfrage; gleichnamige (z. B. nach dem Laden einer Sicherung) zeigen dazu ihre Kennung. */
private fun progressLabel(vm: StoryViewModel, s: Story): String {
    val n = "${s.roundsDone}/${s.setup.rounds}"
    val state = when {
        s.finished -> tNow("finished", "fertig")
        s.plan.isNotEmpty() -> tNow("chapter ${StoryPlanner.current(s) + 1}/${s.plan.size}", "Kapitel ${StoryPlanner.current(s) + 1}/${s.plan.size}")
        s.directed -> tNow("scene $n", "Szene $n")
        else -> tNow("round $n", "Runde $n")
    }
    return state + if (vm.stories.count { it.title == s.title } > 1) " · ${s.id}" else ""
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryList(vm: StoryViewModel, chat: ChatViewModel, onBack: () -> Unit, onNewCompanion: () -> Unit, onOpenWorlds: () -> Unit) {
    var explain by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(vm.stories.isEmpty() || vm.draft != app.aichatmcp.StoryDraft()) }
    ScreenFrame(t("Shared story", "Gemeinsame Geschichte"), onBack) {
        TypewriterText(tNow("Pick two to four companions and a situation: they take turns and develop a story together.",
            "Wähle zwei bis vier Companions und eine Ausgangslage: Sie sind abwechselnd am Zug und entwickeln gemeinsam eine Geschichte."))
        TextButton(onClick = { explain = !explain }) { Text(if (explain) t("Hide how it works", "Ablauf ausblenden") else t("How does it work?", "Wie funktioniert das?")) }
        if (explain) Text(
            t("Every companion writes in their own character. An optional narrator opens the story, moves it on after each round, keeps the characters on track and decides who acts next; he can also give each character a stage direction first (hidden in the final version if you like). You read along, pause, add your own line or a direction, choose who is next and let it continue. Long stories are summarized as they go, so the prompt stays within the model's context. Small models on the phone are slow and get short character sheets; an external model handles rich characters much better.",
                "Jeder Companion schreibt in seinem eigenen Charakter. Ein optionaler Erzähler eröffnet die Geschichte, führt sie nach jeder Runde weiter, hält die Figuren auf der Spur und bestimmt, wer als Nächstes handelt; auf Wunsch gibt er jeder Figur vorher eine Regieanweisung (in der fertigen Fassung ausblendbar). Du liest mit, hältst an, wirfst eine eigene Zeile oder eine Regieanweisung ein, bestimmst den nächsten Sprecher und lässt weiterlaufen. Lange Geschichten werden unterwegs zusammengefasst, damit der Prompt in den Kontext des Modells passt. Kleine Modelle auf dem Handy sind langsam und bekommen kurze Figurenblätter; ein externes Modell kann reiche Figuren deutlich besser."),
            style = MaterialTheme.typography.bodySmall,
        )
        StoryNote(vm)
        val saveStory = storySaver(vm)
        val pickStory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::loadStory) }
        var delete by remember { mutableStateOf<Story?>(null) }
        vm.stories.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(s.title, style = MaterialTheme.typography.titleSmall)
                    Text(s.members.joinToString(", ") { it.name } + " · " + progressLabel(vm, s), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButtonOutlined("📖", t("Open", "Öffnen"), { vm.open(s.id) })
                        IconButtonOutlined("💾", t("Save…", "Sichern…"), { saveStory(s.id) })
                        IconButtonOutlined("🗑️", t("Delete", "Löschen"), { delete = s })
                    }
                }
            }
        }
        IconButtonOutlined("📂", t("Load story…", "Geschichte laden…"), { pickStory.launch(arrayOf("*/*")) })
        delete?.let { s ->
            AlertDialog(
                onDismissRequest = { delete = null },
                title = { Text(t("Delete this story?", "Diese Geschichte löschen?")) },
                text = {
                    Text(tNow("“${s.title}” (${progressLabel(vm, s)}) is deleted for good, with all contributions and the chapter plan. Files you have saved and the companions stay.",
                        "„${s.title}“ (${progressLabel(vm, s)}) wird endgültig gelöscht, mit allen Beiträgen und dem Kapitelplan. Schon gesicherte Dateien und die Companions bleiben."))
                },
                confirmButton = { TextButton(onClick = { vm.delete(s.id); delete = null }) { Text(t("Delete", "Löschen")) } },
                dismissButton = { TextButton(onClick = { delete = null }) { Text(t("Cancel", "Abbrechen")) } },
            )
        }
        StoryModelChoice(vm)
        if (!creating) OutlinedButton(onClick = { creating = true }) { Text(t("New story…", "Neue Geschichte…")) }
        else NewStoryForm(vm, chat, onNewCompanion, onOpenWorlds)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewStoryForm(vm: StoryViewModel, chat: ChatViewModel, onNewCompanion: () -> Unit, onOpenWorlds: () -> Unit) {
    val d = vm.draft
    val personas = remember(chat.personaIds, chat.avatarVersion) { vm.personas() }
    SectionTitle(t("New story", "Neue Geschichte"))
    Text(t("Companions (2 to 4)", "Companions (2 bis 4)"), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        personas.forEach { p ->
            val on = p.id in d.selected
            FilterChip(
                selected = on, onClick = { vm.toggleMember(p) }, enabled = on || d.selected.size < StoryViewModel.MAX_MEMBERS,
                label = { Text(p.name) }, leadingIcon = { AvatarView(chat.avatarFile(p), p.name, 24.dp) },
            )
        }
        OutlinedButton(onClick = onNewCompanion) { Text(t("+ New companion…", "+ Neuer Companion…")) }
    }
    d.selected.forEach { id ->
        val p = personas.firstOrNull { it.id == id } ?: return@forEach
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AvatarView(chat.avatarFile(p), p.name, 32.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(p.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(t("Thoughts visible", "Gedanken zeigen"), style = MaterialTheme.typography.labelSmall)
                    Switch(checked = d.thoughts[id] ?: false, onCheckedChange = { vm.draft = vm.draft.copy(thoughts = vm.draft.thoughts + (id to it)) })
                }
                TextSetting(
                    t("Character sheet (only for this story; shortened for small models)", "Figurenblatt (nur für diese Geschichte; für kleine Modelle gekürzt)"),
                    d.sheets[id].orEmpty(), { v -> vm.draft = vm.draft.copy(sheets = vm.draft.sheets + (id to v)) }, minLines = 2, maxLines = 6,
                )
            }
        }
    }
    Text(
        t("Thoughts visible: the companion may share inner thoughts (omniscient). Otherwise thoughts stay hidden and show only through action, expression and speech.",
            "Gedanken zeigen: Der Companion darf innere Gedanken teilen (allwissend). Sonst bleiben sie verborgen und zeigen sich nur in Handlung, Mimik und wörtlicher Rede."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    TextSetting(t("Topic or starting situation", "Thema oder Ausgangslage"), d.premise, { vm.draft = vm.draft.copy(premise = it) }, minLines = 3, maxLines = 8)
    TextSetting(t("Planned story (optional; the narrator keeps to it)", "Geplanter Verlauf (optional; der Erzähler hält sich daran)"), d.outline, { vm.draft = vm.draft.copy(outline = it) }, minLines = 2, maxLines = 6)
    TextSetting(t("Title (optional)", "Titel (optional)"), d.title, { vm.draft = vm.draft.copy(title = it) })

    val names = d.selected.mapNotNull { id -> personas.firstOrNull { it.id == id }?.let { id to it.name } }
    val none = tNow("No narrator", "Kein Erzähler")
    val omni = tNow("Omniscient narrator", "Allwissender Erzähler")
    val firstPerson = names.map { (id, n) -> id to tNow("First-person narrator: $n", "Ich-Erzähler: $n") }
    val narratorLabel = when (d.narrator) {
        NarratorMode.NONE -> none
        NarratorMode.OMNISCIENT -> omni
        NarratorMode.FIRST_PERSON -> firstPerson.firstOrNull { it.first == d.narratorMember }?.second ?: firstPerson.firstOrNull()?.second ?: omni
    }
    DropdownField(t("Narrator", "Erzähler"), listOf(none, omni) + firstPerson.map { it.second }, narratorLabel, { chosen ->
        vm.draft = when (chosen) {
            none -> vm.draft.copy(narrator = NarratorMode.NONE)
            omni -> vm.draft.copy(narrator = NarratorMode.OMNISCIENT)
            else -> vm.draft.copy(narrator = NarratorMode.FIRST_PERSON, narratorMember = firstPerson.firstOrNull { it.second == chosen }?.first.orEmpty())
        }
    }, raw = true)
    if (d.narrator != NarratorMode.NONE) {
        SwitchRow(t("Narrator directs: picks who acts next, may leave out characters who are not in the scene, and ends each scene (one short extra call per contribution)",
            "Erzähler führt Regie: bestimmt, wer als Nächstes handelt, lässt Figuren aus, die gerade nicht in der Szene sind, und beendet jede Szene (ein kurzer Zusatzaufruf je Beitrag)"),
            d.orchestrate, { vm.draft = vm.draft.copy(orchestrate = it) })
        if (!d.orchestrate) Text(t("Without directing: the characters take turns, each once per round, and the narrator links the rounds.",
            "Ohne Regie: Die Figuren sind reihum dran, jede einmal je Runde, und der Erzähler leitet nach jeder Runde über."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        SwitchRow(t("Stage direction before every contribution (extra call; can be hidden later)", "Regieanweisung vor jedem Beitrag (Zusatzaufruf; später ausblendbar)"), d.directions, { vm.draft = vm.draft.copy(directions = it) })
        SwitchRow(t("Plan the chapters first (story mode)", "Kapitel vorab planen (Story-Modus)"), d.planned, { vm.draft = vm.draft.copy(planned = it) })
        Text(
            if (d.planned) t("First the model plans a foundation (goal, opponent with motive, ending) and every chapter in a few paragraphs. You check and change the plan, let single chapters be planned again, then the story is played chapter by chapter: the narrator only follows the current and the next chapter.",
                "Zuerst plant das Modell eine Grundlage (Ziel, Gegenspieler mit Motiv, Ende) und jedes Kapitel in wenigen Absätzen. Du prüfst und änderst den Plan, lässt einzelne Kapitel neu planen, dann wird die Geschichte Kapitel für Kapitel gespielt: Der Erzähler folgt nur dem laufenden und dem nächsten Kapitel.")
            else t("Without a plan the story develops freely from the starting situation.", "Ohne Plan entwickelt sich die Geschichte frei aus der Ausgangslage."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextSetting(if (d.narrator != NarratorMode.NONE && d.planned) t("Chapters", "Kapitel") else if (d.narrator != NarratorMode.NONE && d.orchestrate) t("Scenes", "Szenen") else t("Rounds", "Runden"), d.rounds, { vm.draft = vm.draft.copy(rounds = it) }, modifier = Modifier.weight(1f), keyboard = KeyboardType.Number)
        val short = tNow("Short (1–3 sentences)", "Kurz (1–3 Sätze)")
        val medium = tNow("Medium (up to 6)", "Mittel (bis 6 Sätze)")
        DropdownField(t("Length", "Länge"), listOf(short, medium), if (d.length == StoryLength.MEDIUM) medium else short,
            { vm.draft = vm.draft.copy(length = if (it == medium) StoryLength.MEDIUM else StoryLength.SHORT) }, modifier = Modifier.weight(1.4f), raw = true)
    }
    WorldPicker(remember { vm.worlds() }, d.world, (d.rounds.toIntOrNull() ?: 6).coerceIn(1, 100),
        if (d.narrator != NarratorMode.NONE && d.planned) tNow("chapters", "Kapitel") else if (d.narrator != NarratorMode.NONE && d.orchestrate) tNow("scenes", "Szenen") else tNow("rounds", "Runden"),
        { vm.draft = vm.draft.copy(world = it) }, onOpenWorlds)
    if (vm.contextTokens in 1..4096) Text(
        t("With ${vm.contextTokens} tokens of context the character sheets are cut to a few sentences, and every narrator call (direction, choice) takes extra time on the phone. For rich characters choose an external model.",
            "Mit ${vm.contextTokens} Token Kontext werden die Figurenblätter auf wenige Sätze gekürzt, und jeder Erzähler-Aufruf (Regie, Wahl) kostet auf dem Handy zusätzlich Zeit. Für reiche Figuren ein externes Modell wählen."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    Button(onClick = { vm.create() }, enabled = d.selected.size >= 2 && d.premise.isNotBlank()) { Text(t("Create story", "Geschichte anlegen")) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryView(vm: StoryViewModel, chat: ChatViewModel, story: Story, onBack: () -> Unit, onSave: (String, Boolean, Boolean) -> Unit) {
    var showDirections by remember { mutableStateOf(true) }
    var options by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val saveStory = storySaver(vm)
    var autoRead by remember { mutableStateOf(false) }
    var withNames by remember { mutableStateOf(false) }
    var exportDirections by remember { mutableStateOf(false) }
    var selected by remember { mutableIntStateOf(-1) }
    var input by remember { mutableStateOf("") }
    var asDirection by remember { mutableStateOf(true) }
    var idea by remember { mutableStateOf("") }
    var more by remember { mutableStateOf("3") }
    val started = story.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }
    var showPlan by remember(story.id) { mutableStateOf(story.planned && !started) }
    val listState = rememberLazyListState()
    val shown = story.entries.withIndex().filter { (_, e) -> showDirections || (e.kind != EntryKind.DIRECTION && e.kind != EntryKind.USER_DIRECTION) }

    fun speak(e: StoryEntry) {
        val speaker = when (e.kind) {
            EntryKind.LINE -> vm.persona(e.speaker)
            EntryKind.NARRATION -> story.firstPersonNarrator?.let { vm.persona(it.personaId) }
            else -> null
        }
        chat.speakStory(e.text, speaker, story.setup.language)
    }

    // neue Beiträge: nach unten rollen und (wenn gewünscht) vorlesen
    var spokenCount by remember(story.id) { mutableIntStateOf(story.entries.size) }
    LaunchedEffect(story.entries.size, vm.live.length > 0) {
        if (shown.isNotEmpty()) listState.animateScrollToItem(shown.size + (if (vm.running) 1 else 0) - 1)
        if (story.entries.size > spokenCount) {
            val e = story.entries.last()
            if (autoRead && (e.kind == EntryKind.LINE || e.kind == EntryKind.NARRATION)) speak(e)
        }
        spokenCount = story.entries.size
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, enabled = !vm.running) { Text(t("‹ Back", "‹ Zurück")) }
            Text(story.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1)
            if (story.planned) TextButton(onClick = { showPlan = !showPlan }) { Text(if (showPlan) t("Story", "Geschichte") else t("Plan", "Plan")) }
            val saveLabel = tNow("Save", "Speichern")
            val optionsLabel = tNow("Options", "Optionen")
            TextButton(onClick = { saving = !saving; options = false }, modifier = Modifier.semantics { contentDescription = saveLabel }) { RawText(if (saving) "✕" else "💾") }
            TextButton(onClick = { options = !options; saving = false }, modifier = Modifier.semantics { contentDescription = optionsLabel }) { RawText(if (options) "✕" else "⚙️") }
        }
        val authors = story.authors()
        if (authors.isNotEmpty()) Text(t("Author: ", "Autor: ") + authors.joinToString(", "), Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 2)
        HorizontalDivider()
        if (options) Card(Modifier.fillMaxWidth().padding(8.dp)) {
            // höchstens die halbe Höhe, damit die Geschichte darunter sichtbar bleibt
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SwitchRow(t("Show stage directions", "Regieanweisungen anzeigen"), showDirections, { showDirections = it })
                SwitchRow(t("Read new contributions aloud", "Neue Beiträge vorlesen"), autoRead, { autoRead = it; if (!it) chat.stopSpeaking() })
                if (!vm.running) StoryModelChoice(vm)
                if (vm.promptInfo.isNotEmpty()) Text(vm.promptInfo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                if (started && !vm.running) {
                    SectionTitle(t("Proofread", "Korrektur lesen"))
                    Text(t("The model reads every contribution again and corrects only spelling, grammar and wrong words. The original is kept. Takes about as long as writing.",
                        "Das Modell liest jeden Beitrag noch einmal und verbessert nur Rechtschreibung, Grammatik und falsche Wörter. Das Original bleibt erhalten. Dauert etwa so lange wie das Schreiben."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProofreadButton(vm, story) { options = false; showPlan = false }
                        if (StoryProof.correctedCount(story) > 0) TextButton(onClick = vm::undoAllCorrections) { Text(t("Undo all corrections", "Alle Korrekturen zurücknehmen")) }
                    }
                }
            }
        }
        if (saving) Card(Modifier.fillMaxWidth().padding(8.dp)) {
            // höher als die Optionen: sonst verschwinden EPUB und HTML unter dem Rand
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StoryNote(vm)
                SectionTitle(t("To continue writing", "Zum Weiterschreiben"))
                Text(t("The whole story as a file, to continue later or on another device. In the app itself every contribution is saved automatically.",
                    "Die ganze Geschichte als Datei, zum Fortsetzen, später oder auf einem anderen Gerät. In der App selbst wird jeder Beitrag automatisch gespeichert."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                IconButtonOutlined("💾", t("Save story…", "Geschichte sichern…"), { saveStory(story.id) })
                SectionTitle(t("To read", "Zum Lesen"))
                SwitchRow(t("Names before the contributions", "Namen vor den Beiträgen"), withNames, { withNames = it })
                SwitchRow(t("Include stage directions", "Mit Regieanweisungen"), exportDirections, { exportDirections = it })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onSave("md", withNames, exportDirections) }) { Text("Markdown…") }
                    OutlinedButton(onClick = { onSave("docx", withNames, exportDirections) }) { Text("DOCX…") }
                    OutlinedButton(onClick = { onSave("txt", withNames, exportDirections) }) { Text(t("Text…", "Text…")) }
                    OutlinedButton(onClick = { onSave("epub", withNames, exportDirections) }) { Text("EPUB…") }
                    OutlinedButton(onClick = { onSave("html", withNames, exportDirections) }) { Text("HTML…") }
                    if (story.plan.isNotEmpty()) OutlinedButton(onClick = { onSave("plan", false, false) }) { Text(t("Plan (Markdown)…", "Plan (Markdown)…")) }
                }
            }
        }
        if (vm.running && vm.onPhone) FallbackNote(vm.localLabel(), Modifier.padding(horizontal = 12.dp))
        if (vm.status.isNotEmpty() || vm.error.isNotEmpty()) Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (vm.status.isNotEmpty()) Text(vm.status, style = MaterialTheme.typography.bodySmall)
            if (vm.error.isNotEmpty()) Text(vm.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (showPlan) PlanView(vm, story, Modifier.weight(1f).fillMaxWidth())
        else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (story.entries.isEmpty() && !vm.running) item {
                Text(
                    if (story.planned && story.plan.isEmpty()) t("Tap \"Plan chapters\": first the chapter plan is made, you check it, then the story starts.",
                        "Tippe auf „Kapitel planen“: Zuerst entsteht der Kapitelplan, du prüfst ihn, dann beginnt die Geschichte.")
                    else if (story.hasNarrator) t("Tap Start: the narrator opens the story, then the companions take turns. You can step in at any time below.",
                        "Tippe auf Starten: Der Erzähler eröffnet die Geschichte, danach sind die Companions am Zug. Unten kannst du jederzeit eingreifen.")
                    else t("Tap Start: the companions take turns. You can step in at any time below.", "Tippe auf Starten: Die Companions sind abwechselnd am Zug. Unten kannst du jederzeit eingreifen."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline,
                )
            }
            if (story.summarized > 0 && story.summary.isNotBlank()) item {
                Text(t("So far (summary for the model): ", "Bisher (Zusammenfassung für das Modell): ") + story.summary,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
            itemsIndexed(shown, key = { _, it -> it.index }) { _, (index, e) ->
                Column(Modifier.fillMaxWidth().clickable { selected = if (selected == index) -1 else index }) {
                    EntryView(vm, chat, story, e)
                    if (e.original.isNotEmpty()) {
                        val changes = remember(e.original, e.text) { StoryProof.changes(e.original, e.text) }
                        Text(
                            if (selected == index) t("Corrected: ", "Korrigiert: ") + changes.joinToString("; ") { "${it.before.ifEmpty { "–" }} → ${it.after.ifEmpty { "–" }}" }
                            else t("✎ corrected", "✎ korrigiert"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    if (selected == index) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (e.kind == EntryKind.LINE || e.kind == EntryKind.NARRATION || e.kind == EntryKind.USER) TextButton(onClick = { speak(e) }) { Text(t("Read aloud", "Vorlesen")) }
                        if (!vm.running && e.original.isNotEmpty()) TextButton(onClick = { vm.undoCorrection(index) }) { Text(t("Restore original", "Original zurückholen")) }
                        if (!vm.running && index >= story.summarized) TextButton(onClick = { vm.removeEntry(index); selected = -1 }) { Text(t("Delete", "Löschen")) }
                    }
                }
            }
            if (vm.running) item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(vm.liveWho, style = MaterialTheme.typography.labelMedium)
                        if (vm.live.isEmpty()) WaitText(t("thinking", "denkt nach"), style = MaterialTheme.typography.bodySmall)
                        else Text(vm.live, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                vm.running -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::stop) { Text(t("Stop", "Anhalten")) }
                    OutlinedButton(onClick = vm::pauseAfterTurn) { Text(t("After this one", "Nach diesem Beitrag")) }
                }
                story.finished || (!story.hasNarrator && story.roundsDone >= story.setup.rounds) -> {
                    Text(t("The story has reached its end. Continue with an idea (or without: just more rounds)?", "Die Geschichte ist am Ende. Mit einer Idee weitermachen (oder ohne: einfach weitere Runden)?"), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(idea, { idea = it }, label = { Text(t("Idea (optional)", "Idee (optional)")) }, modifier = Modifier.weight(1f), maxLines = 3)
                        OutlinedTextField(more, { more = it }, label = { Text(if (story.directed) t("Scenes", "Szenen") else t("Rounds", "Runden")) }, modifier = Modifier.width(96.dp), singleLine = true)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.continueStory(idea, more.toIntOrNull() ?: 3); idea = "" }) { Text(t("Continue", "Weitermachen")) }
                        ProofreadButton(vm, story) { showPlan = false }
                        IconButtonOutlined("💾", t("Save…", "Speichern…"), { saving = true; options = false })
                    }
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (story.planned && story.plan.isEmpty()) Button(onClick = { vm.start(); showPlan = true }) { Text(t("Plan chapters", "Kapitel planen")) }
                    else {
                        Button(onClick = { vm.start(); showPlan = false }) { Text(if (story.entries.isEmpty()) t("Start", "Starten") else t("Continue", "Weiter")) }
                        OutlinedButton(onClick = { vm.start(single = true); showPlan = false }) { Text(t("One step", "Ein Beitrag")) }
                    }
                    val auto = tNow("auto", "auto")
                    val choices = listOf("" to auto) + story.members.map { it.personaId to it.name }
                    DropdownField(t("Next", "Nächster"), choices.map { it.second }, choices.firstOrNull { it.first == story.nextSpeaker }?.second ?: auto,
                        { c -> vm.setNext(choices.first { it.second == c }.first) }, modifier = Modifier.weight(1f), raw = true)
                }
            }
            val ended = story.finished || (!story.hasNarrator && story.roundsDone >= story.setup.rounds)
            if (!vm.running && !ended) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = asDirection, onClick = { asDirection = true }, label = { Text(t("Direction", "Regie")) })
                    FilterChip(selected = !asDirection, onClick = { asDirection = false }, label = { Text(t("Own line", "Eigene Zeile")) })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        input, { input = it }, modifier = Modifier.weight(1f), maxLines = 4,
                        placeholder = {
                            Text(if (asDirection) t("e.g. A storm breaks out; Ren hides something", "z. B. Ein Sturm bricht los; Ren verheimlicht etwas")
                            else t("What you say or do in the story", "Was du in der Geschichte sagst oder tust"))
                        },
                    )
                    Button(onClick = {
                        if (asDirection) vm.addDirection(input) else vm.addUserLine(input)
                        input = ""
                    }, enabled = input.isNotBlank()) { Text(t("Add", "Einwerfen")) }
                }
            }
        }
    }
}

/** Startet "Korrektur lesen"; die Beschriftung sagt, ob noch etwas offen ist. */
@Composable
private fun ProofreadButton(vm: StoryViewModel, story: Story, onStart: () -> Unit) {
    val open = StoryProof.pending(story).size
    val total = StoryProof.total(story)
    if (total == 0) return
    OutlinedButton(onClick = { onStart(); vm.proofread() }) {
        Text(when (open) {
            0 -> t("Proofread again", "Noch einmal Korrektur lesen")
            total -> t("Proofread", "Korrektur lesen")
            else -> t("Proofread the rest ($open)", "Rest Korrektur lesen ($open)")
        })
    }
}

/** Der Kapitelplan: Grundlage und Kapitel, änderbar solange nicht gespielt; einzelne Kapitel neu planen (auch alle folgenden). */
@Composable
private fun PlanView(vm: StoryViewModel, story: Story, modifier: Modifier) {
    val started = story.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }
    val cur = StoryPlanner.current(story)
    var rewrite by remember(story.id) { mutableIntStateOf(-1) }
    var hint by remember { mutableStateOf("") }
    var cascade by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (story.plan.isEmpty()) {
            if (vm.running && vm.live.isNotEmpty()) Text(vm.live, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            else if (vm.running) WaitText(t("planning", "plant"), style = MaterialTheme.typography.bodySmall)
            else Text(t("No plan yet. Tap \"Plan chapters\" below.", "Noch kein Plan. Tippe unten auf „Kapitel planen“."), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        Text(
            t("Read the plan and change what does not fit. Chapters already played are fixed. Each chapter becomes one scene of the story.",
                "Lies den Plan und ändere, was nicht passt. Schon gespielte Kapitel stehen fest. Jedes Kapitel wird eine Szene der Geschichte."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
        Text(t("Foundation", "Grundlage"), style = MaterialTheme.typography.titleSmall)
        if (!vm.running && !story.finished) TextSetting(t("Goal, opponent with motive, conflict, ending", "Ziel, Gegenspieler mit Motiv, Konflikt, Ende"), story.basis, { vm.editBasis(it) }, minLines = 3, maxLines = 10)
        else SelectionContainer { Text(story.basis, style = MaterialTheme.typography.bodyMedium) }
        story.plan.forEachIndexed { i, c ->
            val here = started && i == cur && !story.finished
            Card(
                Modifier.fillMaxWidth(),
                colors = if (here) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(t("Chapter ", "Kapitel ") + (i + 1) + ": " + c.title + (if (here) t("  ◀ here", "  ◀ hier") else ""), style = MaterialTheme.typography.titleSmall)
                    if (c.model.isNotBlank()) Text(t("Planned by ", "Geplant von ") + c.model, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    if (StoryPlanner.editable(story, i) && !vm.running) {
                        TextSetting(t("Title", "Titel"), c.title, { vm.editChapter(i, it, c.text) })
                        TextSetting(t("What happens", "Was geschieht"), c.text, { vm.editChapter(i, c.title, it) }, minLines = 3, maxLines = 12)
                        if (rewrite == i) {
                            TextSetting(t("What should change? (optional)", "Was soll sich ändern? (optional)"), hint, { hint = it }, minLines = 2, maxLines = 4)
                            if (i < story.plan.size - 1) SwitchRow(t("Also plan all later chapters again (so they fit)", "Auch alle folgenden Kapitel neu planen (damit sie passen)"), cascade, { cascade = it })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.rewriteChapter(i, hint, cascade); rewrite = -1; hint = "" }) { Text(t("Plan again", "Neu planen")) }
                                TextButton(onClick = { rewrite = -1 }) { Text(t("Cancel", "Abbrechen")) }
                            }
                        } else TextButton(onClick = { rewrite = i; cascade = false }) { Text(t("Plan this chapter again…", "Dieses Kapitel neu planen…")) }
                    } else {
                        SelectionContainer {
                            Text(c.text, style = MaterialTheme.typography.bodyMedium, color = if (started && i < cur) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
        if (vm.running && vm.live.isNotEmpty()) Text(vm.live, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        if (!started && !vm.running) OutlinedButton(onClick = vm::replan) { Text(t("Create the whole plan again", "Ganzen Plan neu erstellen")) }
    }
}

@Composable
private fun EntryView(vm: StoryViewModel, chat: ChatViewModel, story: Story, e: StoryEntry) {
    when (e.kind) {
        EntryKind.NARRATION -> Column {
            Text(story.firstPersonNarrator?.let { "${story.narratorLabel()} (${it.name})" } ?: story.narratorLabel(),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            SelectionContainer { Text(e.text, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic) }
        }
        EntryKind.LINE -> Row {
            val name = story.member(e.speaker)?.name ?: e.speaker
            AvatarView(vm.avatarFile(e.speaker), name, 36.dp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    // bei mehreren Modellen in einer Geschichte steht der Verfasser an jedem Beitrag
                    if (e.model.isNotBlank() && story.authors().size > 1) Text("  · " + e.model, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1)
                }
                SelectionContainer { Text(e.text, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        EntryKind.USER -> Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(8.dp)) {
                Text(story.label(e), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text(e.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        EntryKind.DIRECTION -> Text(
            "🎬 " + t("Direction to ", "Regie an ") + (story.member(e.target)?.name ?: e.target) + ": " + e.text,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
        EntryKind.USER_DIRECTION -> Text(
            "🎬 " + t("Your direction: ", "Deine Regie: ") + e.text + (if (StoryDirector.pendingUserDirections(story).contains(e.text)) t(" (next)", " (kommt als Nächstes)") else ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
        )
    }
}
