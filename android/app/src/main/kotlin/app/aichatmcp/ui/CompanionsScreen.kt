@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.core.CharacterCard
import app.aichatmcp.core.PIPER_PREFIX
import app.aichatmcp.core.Persona
import app.aichatmcp.core.Speech
import app.aichatmcp.core.normalizeName
import app.aichatmcp.speech.SpeechOutput

private const val NEW_ENTRY = "(Neu)"

@Composable
fun CompanionsScreen(
    vm: ChatViewModel, onBack: () -> Unit, onImport: () -> Unit, onImportFolder: () -> Unit, onExport: (String) -> Unit, onImportAvatars: () -> Unit,
    onPickAvatar: (String) -> Unit, onExportCard: (String) -> Unit, onFigure: () -> Unit,
    /** Mit einem leeren Formular für einen neuen Companion beginnen (z. B. aus der gemeinsamen Geschichte). */
    startNew: Boolean = false,
) {
    var selected by remember { mutableStateOf(if (startNew) "" else vm.persona.id) }
    var skipFirst by remember { mutableStateOf(startNew) }
    var shortenNow by remember { mutableStateOf("") } // Kennung, deren Formular gleich Kürzen startet
    var askUrl by remember { mutableStateOf(false) }
    var cardUrl by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var askKey by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshCredentials() }
    // Ein Import macht den neuen Companion aktiv (vm.persona): das Formular muss ihn zeigen, sonst bleibt der alte darin stehen
    // (mit seinen Werkzeugen) und ein Speichern würde den alten überschreiben.
    LaunchedEffect(vm.persona.id) {
        if (skipFirst) { skipFirst = false; return@LaunchedEffect } // das leere Formular für einen neuen Companion stehen lassen
        if (vm.persona.id.isNotEmpty()) selected = vm.persona.id
    }
    ScreenFrame("Companions", onBack) {
        // Namen statt Kennungen (gleiche Namen bekommen die Kennung dazu, damit die Zeilen unterscheidbar bleiben)
        val labels = vm.personaIds.associateWith { id -> vm.personaLabel(id).let { l -> if (vm.personaIds.count { vm.personaLabel(it) == l } > 1) "$l ($id)" else l } }
        DropdownField(
            "Companion", labels.values.toList() + NEW_ENTRY, if (selected.isEmpty()) NEW_ENTRY else labels[selected] ?: selected,
            { picked -> selected = labels.entries.firstOrNull { it.value == picked }?.key ?: "" },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onFigure) { Text(t("From a book or the web…", "Figur aus Buch oder Netz…")) }
            OutlinedButton(onClick = onImport) { Text("Datei importieren") }
            OutlinedButton(onClick = { urlError = ""; askUrl = true }, enabled = !vm.cardLoading) { Text(if (vm.cardLoading) "Lädt …" else "Von Adresse…") }
            OutlinedButton(onClick = { showSearch = !showSearch }) { Text(if (showSearch) "Suche schließen" else "Chub durchsuchen…") }
            OutlinedButton(onClick = { askKey = true }) { Text("Zugangsdaten…") }
            OutlinedButton(onClick = onImportFolder) { Text("Ordner importieren…") }
            OutlinedButton(onClick = { onExport(selected) }, enabled = selected.isNotEmpty()) { Text("Exportieren") }
            OutlinedButton(onClick = { onExportCard(selected) }, enabled = selected.isNotEmpty()) { Text("Als PNG-Karte") }
            OutlinedButton(onClick = onImportAvatars) { Text("Nur Avatare…") }
        }
        Text(
            "Datei importieren: ein Companion (.char) oder eine Charakterkarte (PNG/JSON von SillyTavern, Chub, aicharactercards.com, RisuRealm …; " +
                "Werkzeuge sind danach aus). Von Adresse: die Seite einer Figur bei Chub, aicharactercards.com, RisuRealm oder Pygmalion, " +
                "oder ein Link auf eine PNG-/JSON-Karte. Als PNG-Karte: Bild plus Figur im Format von SillyTavern. Ordner importieren: alle Companions eines Ordners samt Unterordner avatars (z. B. personas der PC-App). " +
                "Nur Avatare: kopiert Bilder, legt keine Companions an.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
        if (vm.companionNote.isNotEmpty()) Text(vm.companionNote, style = MaterialTheme.typography.bodySmall)
        if (askKey) CredentialsDialog(vm.hasChubKey, onSave = vm::setChubKey, onClose = { askKey = false })
        if (askUrl) {
            AlertDialog(
                onDismissRequest = { askUrl = false },
                title = { Text("Karte von Adresse importieren") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextSetting("Adresse (https://…)", cardUrl, { cardUrl = it; urlError = "" })
                        if (urlError.isNotEmpty()) Text(urlError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        vm.importPersonaUrl(cardUrl.trim()) { error ->
                            if (error == null) { askUrl = false; cardUrl = "" } else urlError = error
                        }
                    }, enabled = cardUrl.isNotBlank() && !vm.cardLoading) { Text(if (vm.cardLoading) "Lädt …" else "Importieren") }
                },
                dismissButton = { TextButton(onClick = { askUrl = false }) { Text("Abbrechen") } },
            )
        }
        if (vm.shortenOffer.isNotEmpty() && vm.shortenOffer == selected) {
            val offered = vm.loadPersona(vm.shortenOffer)
            AlertDialog(
                onDismissRequest = { vm.shortenOffer = "" },
                title = { Text("Figur sehr lang") },
                text = {
                    Text(
                        "„${offered.name}“ braucht etwa ${CharacterCard.tokens(offered)} Token, mehr als ein Fünftel des Kontexts (${vm.contextTokens}). " +
                            "Für Regeln, Werkzeuge und den Verlauf bleibt dann wenig Platz. Jetzt mit der KI kürzen? Das Ergebnis steht danach im Formular " +
                            "und gilt erst nach „Speichern“.",
                    )
                },
                confirmButton = { TextButton(onClick = { shortenNow = vm.shortenOffer; vm.shortenOffer = "" }) { Text("Kürzen") } },
                dismissButton = { TextButton(onClick = { vm.shortenOffer = "" }) { Text("Nicht jetzt") } },
            )
        }
        if (showSearch) {
            ChubSearchPanel(vm) { hit ->
                vm.importPersonaUrl(hit.url) { error -> if (error == null) showSearch = false else urlError = error }
            }
            if (urlError.isNotEmpty() && !askUrl) Text(urlError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else key(selected) {
            PersonaForm(
                initial = if (selected.isEmpty()) Persona(name = "", description = "Du bist {{char}}, eine freundliche, neugierige Gesprächspartnerin.", greeting = "Hallo {{user}}! Schön, dass du da bist.")
                else vm.loadPersona(selected),
                available = vm.tools.selectable.ifEmpty { vm.tools.available },
                running = vm.tools.available.toSet(),
                buttons = vm.tools.buttons,
                onReloadTools = vm::reloadTools,
                avatarFile = vm.avatarFile(if (selected.isEmpty()) Persona() else vm.loadPersona(selected)).also { vm.avatarVersion },
                personaId = selected,
                onPickAvatar = { onPickAvatar(selected) },
                onRemoveAvatar = { vm.removeAvatar(selected) },
                canDelete = selected.isNotEmpty() && vm.personaIds.size > 1,
                onSave = { selected = vm.savePersona(it) },
                onDelete = { vm.deletePersona(selected); selected = vm.persona.id },
                loadVoices = vm::loadVoiceOptions,
                detect = vm::detectedGender,
                piperVoices = vm.piperVoices,
                onTestVoice = vm::testCompanionVoice,
                contextTokens = vm.contextTokens,
                onOptimize = vm::optimizePersona,
                autoShorten = shortenNow == selected && selected.isNotEmpty(),
                onAutoShortenStarted = { shortenNow = "" },
            )
        }
    }
}

@Composable
private fun PersonaForm(
    initial: Persona, available: List<String>, running: Set<String>, buttons: Map<String, List<String>>, onReloadTools: () -> Unit, avatarFile: java.io.File?, personaId: String, onPickAvatar: () -> Unit,
    onRemoveAvatar: () -> Unit, canDelete: Boolean, onSave: (Persona) -> Unit, onDelete: () -> Unit,
    loadVoices: (String, (List<SpeechOutput.VoiceOption>) -> Unit) -> Unit, onTestVoice: (String, String) -> Unit,
    piperVoices: List<app.aichatmcp.core.PiperVoice>, detect: (Persona) -> String,
    contextTokens: Int, onOptimize: (Persona, String, (Persona?) -> Unit) -> Unit, autoShorten: Boolean, onAutoShortenStarted: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var description by remember { mutableStateOf(initial.description) }
    var personality by remember { mutableStateOf(initial.personality) }
    var scenario by remember { mutableStateOf(initial.scenario) }
    var examples by remember { mutableStateOf(initial.examples) }
    var optimizing by remember { mutableStateOf(false) }
    var optimizeNote by remember { mutableStateOf("") }
    var language by remember { mutableStateOf(initial.language) }
    var greeting by remember { mutableStateOf(initial.greeting) }
    var rules by remember { mutableStateOf(initial.rules.joinToString("\n")) }
    var tools by remember { mutableStateOf(initial.tools.map { normalizeName(it) }.toSet()) }
    var approved by remember { mutableStateOf(initial.approvedTools.map { normalizeName(it) }.toSet()) }
    // Erlaubte Tasten je Tastensatz-Werkzeug (kommagetrennt, leer = alle)
    var choices by remember { mutableStateOf(initial.toolChoices.mapValues { it.value.joinToString(", ") }) }
    var confirmDelete by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf(initial.voice) }
    var gender by remember { mutableStateOf(initial.gender) }
    var dailyUpdate by remember { mutableStateOf(initial.dailyUpdate) }
    var voiceOptions by remember { mutableStateOf<List<SpeechOutput.VoiceOption>?>(null) } // null = wird noch geladen
    LaunchedEffect(language) {
        voiceOptions = null
        loadVoices(language) { voiceOptions = it }
    }
    // Freigeschaltete, aber gerade nicht verfügbare Werkzeuge nicht verlieren (z. B. Server vorübergehend aus)
    var dropHidden by remember { mutableStateOf(false) } // "Nicht vorhandene entfernen" gedrückt
    val hidden = if (dropHidden) emptyList() else initial.tools.filter { normalizeName(it) !in available }
    val hiddenApproved = if (dropHidden) emptyList() else initial.approvedTools.filter { normalizeName(it) !in available }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        var avatarFull by remember { mutableStateOf(false) }
        AvatarView(avatarFile, name.ifBlank { "?" }, 72.dp, onClick = { avatarFull = true })
        if (avatarFull && avatarFile != null) AvatarFullscreen(avatarFile, name.ifBlank { "?" }) { avatarFull = false }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = onPickAvatar, enabled = personaId.isNotEmpty()) { Text("Bild wählen…") }
            if (initial.avatar.isNotEmpty() || initial.avatarData.isNotEmpty()) TextButton(onClick = onRemoveAvatar) { Text("Bild entfernen") }
        }
    }
    when {
        personaId.isEmpty() -> Text("Zum Wählen eines Bildes den Companion zuerst speichern.", style = MaterialTheme.typography.bodySmall)
        initial.avatar.isNotEmpty() && initial.avatarData.isEmpty() && avatarFile == null -> Text(
            "Das Bild '${initial.avatar}' fehlt: \"Avatare aus Ordner holen…\" oder ein Bild wählen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
    TextSetting("Name", name, { name = it })
    TextSetting("Beschreibung", description, { description = it }, minLines = 3, maxLines = 8)
    Text(
        t("{{char}} becomes the companion's name, {{user}} your name (also in the greeting).",
            "{{char}} wird durch den Namen des Companions ersetzt, {{user}} durch deinen Namen (auch in der Begrüßung)."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // Länge der Figur und Umschreiben mit dem Chat-Modell (Ergebnis kommt ungespeichert ins Formular)
    val figure = initial.copy(name = name.trim(), description = description.trim(), personality = personality.trim(), scenario = scenario.trim(),
        examples = examples.trim(), greeting = greeting.trim(), language = language.trim().ifEmpty { "Deutsch" })
    val figureTokens = CharacterCard.tokens(figure)
    val tooLong = CharacterCard.tooLong(figure, contextTokens)
    fun optimize(mode: String) {
        if (optimizing || figure.description.isEmpty()) return
        optimizing = true
        optimizeNote = "Das Modell schreibt die Figur um …"
        val before = figureTokens
        onOptimize(figure, mode) { result ->
            optimizing = false
            if (result == null) {
                optimizeNote = "Das Modell hat keine brauchbare Beschreibung geliefert (Modell erreichbar?)."
            } else {
                description = result.description; personality = result.personality; scenario = result.scenario
                greeting = result.greeting; examples = result.examples
                optimizeNote = "Vorher etwa $before Token, jetzt ${CharacterCard.tokens(result)}. Noch nicht gespeichert: „Speichern“ übernimmt das Ergebnis."
            }
        }
    }
    LaunchedEffect(autoShorten) { if (autoShorten) { onAutoShortenStarted(); optimize(CharacterCard.SHORTEN) } }
    Text(
        "Figur ≈ $figureTokens Token" + if (tooLong) " – mehr als ${contextTokens / 5} (ein Fünftel des Kontexts): kürzen empfohlen" else "",
        style = MaterialTheme.typography.bodySmall, color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { optimize(CharacterCard.SHORTEN) }, enabled = !optimizing && description.isNotBlank()) { Text("Kürzen (KI)") }
        OutlinedButton(onClick = { optimize(CharacterCard.IMPROVE) }, enabled = !optimizing && description.isNotBlank()) { Text("Verbessern (KI)") }
    }
    if (optimizeNote.isNotEmpty()) Text(optimizeNote, style = MaterialTheme.typography.bodySmall)
    TextSetting("Wesen", personality, { personality = it }, minLines = 1, maxLines = 4)
    TextSetting("Ausgangslage", scenario, { scenario = it }, minLines = 1, maxLines = 4)
    // Bereits gespeicherte freie Werte (z. B. "Plattdeutsch") bleiben als Eintrag erhalten
    val languages = Speech.RESPONSE_LANGUAGES + listOfNotNull(language.takeIf { it.isNotBlank() && it !in Speech.RESPONSE_LANGUAGES })
    DropdownField("Sprache (Antworten, Erkennung, Vorlesen)", languages, language, { language = it })
    val options = voiceOptions.orEmpty()
    val defaultLabel = "(Standardstimme nach Geschlecht)"
    val voiceLabel = options.firstOrNull { it.name == voice }?.label
        ?: if (voice.isEmpty() || voiceOptions == null) defaultLabel else "(nicht verfügbar: Standardstimme)"
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DropdownField(
            "Stimme", listOf(defaultLabel) + options.map { it.label }, voiceLabel,
            { picked -> voice = options.firstOrNull { it.label == picked }?.name.orEmpty() }, Modifier.weight(1f),
        )
        OutlinedButton(onClick = { onTestVoice(language, voice) }) { Text("Anhören") }
    }
    if (voiceOptions?.isEmpty() == true) {
        // Piper-Stimmen anderer Sprachen auflisten, damit klar ist, warum die Liste leer ist
        val others = piperVoices.groupBy { it.language }.entries.sortedBy { languageLabel(it.key) }.joinToString(", ") { "${languageLabel(it.key)} (${it.value.size})" }
        Text(
            "Für die Sprache „$language“ ist weder eine Systemstimme noch eine Piper-Stimme installiert." +
                (if (others.isNotEmpty()) " Piper-Stimmen gibt es nur für: $others." else "") +
                " Stimmen installierst du unter Einstellungen → Stimmen bzw. Piper-Stimmen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        )
    }
    // Die Stimmen für Männer und Frauen in wörtlicher Rede und der Erzähler sind Standardstimmen (Setup > Einstellungen > Stimmen)
    SectionTitle(t("Gender (for the default voice)", "Geschlecht (für die Standardstimme)"))
    val detected = detect(initial.copy(name = name.trim(), description = description.trim(), gender = "", rules = rules.lines().map { it.trim() }.filter { it.isNotEmpty() }))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = gender.isEmpty(), onClick = { gender = "" }, label = { Text(t("Automatic", "Automatisch")) })
        FilterChip(selected = gender == "female", onClick = { gender = "female" }, label = { Text(t("Female", "Weiblich")) })
        FilterChip(selected = gender == "male", onClick = { gender = "male" }, label = { Text(t("Male", "Männlich")) })
    }
    Text(
        t("Without an own voice above, the companion speaks with the default voice for its gender (Setup → Settings → Voices). Detected from name and description: ",
            "Ohne eigene Stimme oben spricht der Companion mit der Standardstimme für sein Geschlecht (Setup → Einstellungen → Stimmen). Erkannt aus Name und Beschreibung: ") +
            when (detected) { "female" -> t("female", "weiblich"); "male" -> t("male", "männlich"); else -> t("unclear (narrator voice; the model may be asked once)", "unklar (Erzählerstimme; das Modell wird ggf. einmal gefragt)") },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    TextSetting("Begrüßung", greeting, { greeting = it }, minLines = 2, maxLines = 5)
    TextSetting("Beispieldialoge", examples, { examples = it }, minLines = 1, maxLines = 6)
    TextSetting("Regeln (eine pro Zeile)", rules, { rules = it }, minLines = 2, maxLines = 8)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Tagesupdate beim Start")
            Text(
                "Einmal am Tag zeigt der Companion beim Öffnen seine offenen Todos (von der App zusammengestellt, ohne Modell).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
        }
        Switch(checked = dailyUpdate, onCheckedChange = { dailyUpdate = it })
    }

    SectionTitle("Werkzeuge")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Cleanup: alle Werkzeuge dieses Companions abwählen (auch nicht mehr vorhandene); gespeichert wird mit "Speichern"
        OutlinedButton(onClick = { tools = emptySet(); approved = emptySet(); choices = emptyMap(); dropHidden = true }) { Text("Cleanup") }
        // Reload MCPs: Server neu lesen. Was freigeschaltet ist, bleibt; Neues kommt deaktiviert dazu (bisher "alle Tasten" wird dafür
        // zur ausdrücklichen Liste der jetzt bekannten Tasten)
        OutlinedButton(onClick = {
            choices = choices + buttons.filter { (alias, _) -> alias in tools && choices[alias].isNullOrBlank() }.mapValues { it.value.joinToString(", ") }
            onReloadTools()
        }) { Text("Reload MCPs") }
    }
    Text(
        t("Cleanup deselects all tools. Reload MCPs reads the servers again; new tools and buttons stay off. Saved with Save.",
            "Cleanup wählt alle Werkzeuge ab. Reload MCPs liest die Server neu; neue Werkzeuge und Tasten bleiben abgewählt. Gespeichert wird mit „Speichern“."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    if (available.isEmpty()) {
        Text("Keine Werkzeuge verfügbar (siehe Werkzeuge im Menü).", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("Freischalten  ·  ohne Rückfrage (vorab genehmigt)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    }
    available.forEach { alias ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = alias in tools, onCheckedChange = { on -> tools = if (on) tools + alias else tools - alias })
            Text(if (alias in running) alias else "$alias (Server nicht erreichbar)", modifier = Modifier.weight(1f))
            Text("ohne Rückfrage", style = MaterialTheme.typography.bodySmall)
            Checkbox(checked = alias in approved, onCheckedChange = { on -> approved = if (on) approved + alias else approved - alias })
        }
        // Tastensatz: nur die ausgewählten Tasten sind für den Companion sichtbar
        val all = buttons[alias]
        if (all != null && alias in tools) {
            TextSetting("Erlaubte Tasten (leer = alle): ${all.joinToString(", ")}", choices[alias].orEmpty(), { choices = choices + (alias to it) })
        }
    }

    if (hidden.isNotEmpty() && available.isNotEmpty()) {
        Text(
            "Freigeschaltet, aber in der Werkzeug-Konfiguration nicht (mehr) vorhanden: ${hidden.joinToString(", ")}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
        OutlinedButton(onClick = { dropHidden = true }) { Text("Nicht vorhandene entfernen") }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = {
            onSave(
                initial.copy(
                    name = name.trim(), description = description.trim(), language = language.trim().ifEmpty { "Deutsch" },
                    personality = personality.trim(), scenario = scenario.trim(), examples = examples.trim(),
                    voice = voice, gender = gender, dailyUpdate = dailyUpdate, greeting = greeting.trim(), rules = rules.lines().map { it.trim() }.filter { it.isNotEmpty() },
                    toolChoices = initial.toolChoices.filterKeys { it !in buttons && !dropHidden } + buttons.mapNotNull { (alias, all) ->
                        val wanted = choices[alias].orEmpty().split(',', ';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                        val valid = all.filter { it.lowercase() in wanted }
                        if (alias in tools && valid.isNotEmpty() && valid.size < all.size) alias to valid else null
                    }.toMap(),
                    tools = available.filter { it in tools } + hidden,
                    approvedTools = available.filter { it in approved && it in tools } + hiddenApproved,
                ),
            )
        }, enabled = name.isNotBlank(), modifier = Modifier.weight(1f)) { Text("Speichern") }
        if (canDelete) OutlinedButton(onClick = { confirmDelete = true }) { Text("Löschen") }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Companion löschen") },
            text = { Text("'$name' samt laufendem Chat endgültig löschen?") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}
