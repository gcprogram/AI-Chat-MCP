@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text as RawText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.core.LANGUAGE_DE
import app.aichatmcp.core.Persona
import app.aichatmcp.core.RandomWishes
import app.aichatmcp.core.Speech

/** Die Seiten des Companion-Editors: das Formular und dahinter die Unterseiten der vier Kacheln oben. */
enum class CompanionPage { EDIT, LOAD, CREATE, WEB, RANDOM, EXPORT }

/** Symbol und Beschriftung in einem Knopf. */
@Composable
fun IconLabel(icon: String, label: String) {
    RawText(icon)
    Spacer(Modifier.width(6.dp))
    Text(label)
}

@Composable
fun IconButtonOutlined(icon: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) { IconLabel(icon, label) }

/** Kachel der Werkzeugleiste: Symbol über der Beschriftung. */
@Composable
fun ToolTile(icon: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedCard(modifier = modifier.alpha(if (enabled) 1f else 0.4f).clickable(enabled = enabled, onClick = onClick)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            RawText(icon, fontSize = 22.sp)
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center)
        }
    }
}

/** Ein Eintrag einer Unterseite: Symbol, Titel und eine Zeile, die sagt, was geschieht. */
@Composable
private fun PageCard(icon: String, title: String, text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.4f).clickable(enabled = enabled, onClick = onClick)) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            RawText(icon, fontSize = 26.sp)
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

@Composable
fun LoadPage(onImport: () -> Unit, onImportFolder: () -> Unit) {
    PageCard("📄", t("Import a file", "Datei importieren"), t("A character card (PNG or JSON from Chub, SillyTavern …), .aichar or .char", "Eine Charakterkarte (PNG oder JSON von Chub, SillyTavern …), .aichar oder .char"), onClick = onImport)
    PageCard("📁", t("Import a folder", "Ordner importieren"), t("All companions and cards of a folder. Existing ones are not overwritten.", "Alle Companions und Karten eines Ordners. Vorhandene werden nicht überschrieben."), onClick = onImportFolder)
}

@Composable
fun CreatePage(onEmpty: () -> Unit, onBook: () -> Unit, onWebFigure: () -> Unit, onWebCompanion: () -> Unit, onRandom: () -> Unit) {
    PageCard("📝", t("Empty sheet", "Leeres Blatt"), t("Write everything yourself", "Alles selbst schreiben"), onClick = onEmpty)
    PageCard("📖", t("From a book", "Aus einem Buch"), t("Load a book, tap a character; the model reads the passages about them", "Buch laden, Figur antippen; das Modell liest die Stellen über sie"), onClick = onBook)
    PageCard("🎬", t("From the web", "Aus dem Netz"), t("Book, film or manga character from Wikipedia and AniList", "Buch-, Film- oder Manga-Figur aus Wikipedia und AniList"), onClick = onWebFigure)
    PageCard("🌐", t("Web companion", "Web-Companion"), t("Finished characters: search Chub or enter an address", "Fertige Figuren: Chub durchsuchen oder Adresse eingeben"), onClick = onWebCompanion)
    PageCard("🎲", t("Random character", "Zufalls-Charakter"), t("The model invents someone, with or without your wishes", "Das Modell erfindet jemanden, mit oder ohne deine Wünsche"), onClick = onRandom)
}

@Composable
fun ExportPage(vm: ChatViewModel, id: String, onOtherFolder: (pictureOnly: Boolean) -> Unit) {
    var busy by remember { mutableStateOf(false) }
    fun save(pictureOnly: Boolean) { busy = true; vm.exportCompanion(id, pictureOnly, null) { busy = false } }
    val name = vm.exportName(id)
    val picture = vm.avatarFile(vm.loadPersona(id)) != null
    RawText(vm.personaLabel(id), style = MaterialTheme.typography.titleMedium)
    PageCard(
        "🪪", t("Character card", "Charakterkarte"),
        t("$name.png (picture and character) and $name.aichar (the same as readable text). Both work in this app; SillyTavern and Chub read the PNG.",
            "$name.png (Bild und Figur) und $name.aichar (dasselbe als lesbarer Text). Beide lassen sich hier wieder laden; SillyTavern und Chub lesen die PNG."),
        enabled = !busy,
    ) { save(false) }
    PageCard(
        "🖼️", t("Picture only", "Nur das Bild"), if (picture) t("${name}_nochar.png, without the character", "${name}_nochar.png, ohne die Figur") else t("This companion has no picture.", "Dieser Companion hat kein Bild."),
        enabled = !busy && picture,
    ) { save(true) }
    Text(t("Folder: ${vm.exportFolder}. An older export of the same name is replaced.", "Ordner: ${vm.exportFolder}. Ein älterer Export mit demselben Namen wird ersetzt."), style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButtonOutlined("📁", t("Card to another folder…", "Karte in anderen Ordner…"), { onOtherFolder(false) }, enabled = !busy)
        IconButtonOutlined("📁", t("Picture to another folder…", "Bild in anderen Ordner…"), { onOtherFolder(true) }, enabled = !busy && picture)
    }
    if (vm.companionNote.isNotEmpty()) Text(vm.companionNote, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    Text(
        t("Tools, voice, rules and “Nudge me” are stored in a block that other programs ignore; the names of the tools can be read there. Think of it before you upload a card.",
            "Werkzeuge, Stimme, Regeln und „Nudge me“ stehen in einem Block, den andere Programme nicht beachten; die Namen der Werkzeuge sind dort lesbar. Denk daran, bevor du eine Karte hochlädst."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
}

/** Fertige Figuren aus dem Netz: oben der Zugang, dann eine Adresse oder die Suche mit Vorschaubildern. */
@Composable
fun ColumnScope.WebCompanionPage(vm: ChatViewModel, onImported: () -> Unit) {
    var key by remember { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun load(address: String) = vm.importPersonaUrl(address) { problem -> if (problem == null) onImported() else error = problem }

    SectionTitle(t("Chub API token", "Chub-API-Token"))
    TextSetting(if (vm.hasChubKey) t("API token (saved, enter to replace)", "API-Token (gespeichert, Eingabe ersetzt ihn)") else t("API token (optional)", "API-Token (optional)"), key, { key = it }, secret = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButtonOutlined("🔑", t("Save token", "Token speichern"), { vm.setChubKey(key.trim()); key = "" }, enabled = key.isNotBlank())
        if (vm.hasChubKey) IconButtonOutlined("🗑️", t("Remove token", "Token entfernen"), { vm.setChubKey("") })
    }
    Text(
        t("Searching and importing work without it so far. It is stored encrypted and sent only to api.chub.ai.", "Suche und Import gehen bisher auch ohne. Er wird verschlüsselt gespeichert und nur an api.chub.ai geschickt."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )

    SectionTitle(t("From an address", "Von einer Adresse"))
    TextSetting(t("Address (https://…)", "Adresse (https://…)"), url, { url = it; error = "" })
    IconButtonOutlined("📥", if (vm.cardLoading) t("Loading…", "Lädt …") else t("Import", "Importieren"), { load(url.trim()) }, enabled = url.isNotBlank() && !vm.cardLoading)
    Text(
        t("The page of a character at Chub, aicharactercards.com, RisuRealm or Pygmalion, or a link to a PNG/JSON card. Tools of a card from the web are never taken over.",
            "Die Seite einer Figur bei Chub, aicharactercards.com, RisuRealm oder Pygmalion, oder ein Link auf eine PNG-/JSON-Karte. Werkzeuge aus einer Karte aus dem Netz werden nie übernommen."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    ChubSearchPanel(vm) { hit -> error = ""; load(hit.url) }
}

@Composable
fun RandomPage(vm: ChatViewModel, onCreated: () -> Unit) {
    var traits by rememberSaveable { mutableStateOf("") }
    var gender by rememberSaveable { mutableStateOf("") }
    var world by rememberSaveable { mutableStateOf("") }
    var language by rememberSaveable { mutableStateOf(if (vm.config.uiLanguage == LANGUAGE_DE) "Deutsch" else "English") }
    fun roll() = vm.inventCharacter(RandomWishes(traits, gender, world, language))
    if (vm.randomBusy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(t("The model is inventing a character…", "Das Modell erfindet eine Figur…"), style = MaterialTheme.typography.bodyMedium)
        IconButtonOutlined("⏹️", t("Stop", "Anhalten"), vm::stopInventing)
        return
    }
    val draft = vm.randomDraft
    if (draft != null) {
        RawText(draft.name, style = MaterialTheme.typography.titleLarge)
        DraftPart(t("Background", "Hintergrund"), draft, vm.config.userName, draft.description)
        DraftPart(t("Personality", "Wesen"), draft, vm.config.userName, draft.personality)
        DraftPart(t("Starting point", "Ausgangslage"), draft, vm.config.userName, draft.scenario)
        DraftPart(t("Greeting", "Begrüßung"), draft, vm.config.userName, draft.greeting)
        Button(onClick = { vm.addFigure(draft); vm.randomDraft = null; onCreated() }, modifier = Modifier.fillMaxWidth()) { IconLabel("✅", t("Create companion", "Companion anlegen")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButtonOutlined("🎲", t("Roll again", "Neu würfeln"), ::roll)
            IconButtonOutlined("✏️", t("Change wishes", "Wünsche ändern"), { vm.randomDraft = null })
        }
        if (vm.randomError.isNotEmpty()) Text(vm.randomError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        return
    }
    Text(t("Everything is optional. Leave it all empty and be surprised.", "Alles ist freiwillig. Lass alles leer und dich überraschen."), style = MaterialTheme.typography.bodyMedium)
    TextSetting(t("Traits, occupation, ideas…", "Eigenschaften, Beruf, Ideen…"), traits, { traits = it }, minLines = 2, maxLines = 6)
    ChipRow(t("Gender", "Geschlecht"), listOf("" to t("Any", "Egal"), "female" to t("Female", "Weiblich"), "male" to t("Male", "Männlich"), "diverse" to t("Diverse", "Divers")), gender) { gender = it }
    ChipRow(t("World", "Welt"), listOf("" to t("Any", "Egal"), "real" to t("Real", "Real"), "fantasy" to t("Fantasy", "Fantasie")), world) { world = it }
    DropdownField(t("Language", "Sprache"), Speech.RESPONSE_LANGUAGES, language, { language = it })
    Button(onClick = ::roll, modifier = Modifier.fillMaxWidth()) { IconLabel("🎲", t("Invent a character", "Charakter erfinden")) }
    if (vm.randomError.isNotEmpty()) Text(vm.randomError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun DraftPart(title: String, p: Persona, userName: String, text: String) {
    if (text.isBlank()) return
    SectionTitle(title)
    RawText(p.fill(text, userName), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ChipRow(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) FilterChip(selected == value, { onSelect(value) }, { Text(label) })
    }
}

@Composable
fun CopyDialog(oldName: String, onCopy: (String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(tNow("$oldName (copy)", "$oldName (Kopie)")) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("Copy companion", "Companion kopieren")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TextSetting(t("Name of the copy", "Name der Kopie"), name, { name = it })
                Text(
                    t("Everything is copied except the chat. If the old name appears in the texts, the copy uses its new name there.", "Kopiert wird alles außer dem Chat. Steht der alte Name in den Texten, nennt sich die Kopie dort mit ihrem neuen Namen."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onCopy(name.trim()) }, enabled = name.isNotBlank()) { Text(t("Copy", "Kopieren")) } },
        dismissButton = { TextButton(onClick = onClose) { Text(t("Cancel", "Abbrechen")) } },
    )
}

/** Eine importierte Karte bringt Werkzeuge oder selbsttätiges Verhalten mit: erst nach Zustimmung übernehmen. */
@Composable
fun ExtrasDialog(vm: ChatViewModel) {
    val offer = vm.extrasOffer
    if (offer.isEmpty()) return
    AlertDialog(
        onDismissRequest = { vm.answerExtras(false) },
        title = { Text(t("Take over tools?", "Werkzeuge übernehmen?")) },
        text = {
            Column(Modifier.padding(0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("The imported card brings its own permissions. Take them over only if the card is yours.", "Die importierte Karte bringt eigene Freigaben mit. Übernimm sie nur, wenn die Karte von dir stammt."))
                for ((id, extras) in offer.take(8)) {
                    val lines = buildList {
                        if (extras.tools.isNotEmpty()) add(tNow("Tools: ", "Werkzeuge: ") + extras.tools.joinToString(", "))
                        if (extras.approvedTools.isNotEmpty()) add(tNow("Without asking: ", "Ohne Rückfrage: ") + extras.approvedTools.joinToString(", "))
                        if (extras.dailyUpdate) add(tNow("Daily update at the start", "Tagesupdate beim Start"))
                        if (extras.nudgeHours > 0) add("Nudge me: " + nudgeLabel(extras.nudgeHours))
                    }
                    RawText(vm.personaLabel(id) + "\n" + lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                }
                if (offer.size > 8) RawText(tNow("… and ${offer.size - 8} more", "… und ${offer.size - 8} weitere"), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { vm.answerExtras(true) }) { Text(t("Take over", "Übernehmen")) } },
        dismissButton = { TextButton(onClick = { vm.answerExtras(false) }) { Text(t("Without tools", "Ohne Werkzeuge")) } },
    )
}

/** "nach 6 Stunden", "nach 2 Tagen". */
internal fun nudgeLabel(hours: Int): String = when {
    hours % 24 == 0 -> (hours / 24).let { if (it == 1) tNow("after 1 day", "nach 1 Tag") else tNow("after $it days", "nach $it Tagen") }
    hours == 1 -> tNow("after 1 hour", "nach 1 Stunde")
    else -> tNow("after $hours hours", "nach $hours Stunden")
}

/** Schalter und Wartezeit für „Nudge me“; [hours] 0 = aus. */
@Composable
fun NudgeSetting(hours: Int, onChange: (Int) -> Unit, onRequestNotifications: () -> Unit) {
    var number by remember { mutableStateOf(if (hours == 0) "1" else if (hours % 24 == 0) "${hours / 24}" else "$hours") }
    var days by remember { mutableStateOf(hours == 0 || hours % 24 == 0) }
    var on by remember { mutableStateOf(hours > 0) }
    fun push() = onChange(if (on) app.aichatmcp.core.Nudge.hours(number, days) else 0)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Row { IconLabel("🔔", t("Nudge me", "Nudge me: meldet sich von selbst")) }
            Text(
                t("If you leave the companion alone, it writes first: hesitant at first, then clearly hurt, the third time with everything it feels, up to a break-up. Then it is silent until you write again. Nothing arrives between 22:00 and 8:00.",
                    "Lässt du den Companion allein, meldet er sich: erst zaghaft, dann spürbar getroffen, beim dritten Mal mit allem, was er fühlt, bis hin zum Bruch. Danach schweigt er, bis du wieder schreibst. Zwischen 22 und 8 Uhr kommt nichts."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
        }
        androidx.compose.material3.Switch(checked = on, onCheckedChange = { on = it; push(); if (it) onRequestNotifications() })
    }
    if (!on) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextSetting(t("After", "Nach"), number, { v -> number = v.filter { it.isDigit() }.take(4); push() }, Modifier.width(96.dp), keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
        FilterChip(!days, { days = false; push() }, { Text(t("Hours", "Stunden")) })
        FilterChip(days, { days = true; push() }, { Text(t("Days", "Tagen")) })
    }
    Text(
        if (app.aichatmcp.core.Nudge.hours(number, days) == 0) t("Enter a number of at least 1, otherwise it stays off.", "Bitte mindestens 1 eintragen, sonst bleibt es aus.")
        else t("How it reacts follows from “Personality”; you can describe it there. The text comes from your server model. Without a connection, or with a model on the phone, a prepared sentence is used.",
            "Wie er reagiert, folgt aus „Wesen“; dort kannst du es beschreiben. Den Text schreibt dein Server-Modell. Ohne Verbindung oder mit einem Modell auf dem Handy kommt ein vorbereiteter Satz."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
}
