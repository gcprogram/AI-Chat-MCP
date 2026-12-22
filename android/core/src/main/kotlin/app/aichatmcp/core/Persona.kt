package app.aichatmcp.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

const val TOOL_MODE_MARKER = "marker"
const val TOOL_MODE_NATIVE = "native"

/**
 * Chat-Persönlichkeit (Companion), gleiche JSON-Datei wie in der Python-App. Der System-Prompt legt die Rollen fest
 * (wer ist 'ich', wer ist 'du'), verbietet Protokollzeilen und Monologe und geht bei jeder Anfrage als erste
 * Nachricht mit, wird aber nie angezeigt.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Persona(
    val name: String = "Mia",
    val description: String = "Du bist eine freundliche, neugierige und humorvolle Gesprächspartnerin.",
    val language: String = "Deutsch",
    val greeting: String = "",
    val rules: List<String> = emptyList(),
    /** Wesen, Ausgangslage und Beispieldialoge aus einer Charakterkarte (SillyTavern & Co., [CharacterCard]); nur geschrieben, wenn belegt. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val personality: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val scenario: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val examples: String = "",
    /** Übrige Felder der importierten Karte (Autor, Schlagwörter, Lorebook, …): bleiben unverändert und gehen beim PNG-Export wieder mit. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val card: JsonObject = JsonObject(emptyMap()),
    /** Dateiname relativ zum Companion-Ordner (z. B. "avatars/mia.png"). */
    val avatar: String = "",
    /** Das Bild in der Datei (Base64, kleines JPEG, siehe [EmbeddedAvatar]); hat Vorrang vor [avatar]. */
    @SerialName("avatar_data") val avatarData: String = "",
    /** Beim Vorlesen von Dokumenten wechselt die Stimme bei wörtlicher Rede (Stimmen für männliche und weibliche Rede), sofern welche gewählt sind. */
    @SerialName("dialogue_voices") val dialogueVoices: Boolean = true,
    /** Freigeschaltete Werkzeuge (Aliase aus mcp_servers.json). */
    val tools: List<String> = emptyList(),
    /** Davon vorab genehmigt: laufen ohne Rückfrage. */
    @SerialName("approved_tools") val approvedTools: List<String> = emptyList(),
    /** Je Tastensatz-Werkzeug die erlaubten Tasten (fehlt = alle); nur diese sind für den Companion sichtbar. */
    @SerialName("tool_choices") val toolChoices: Map<String, List<String>> = emptyMap(),
    @SerialName("tool_mode") val toolMode: String = TOOL_MODE_MARKER,
    /** Name der Stimme der Sprachausgabe (Android-Voice, z. B. "de-de-x-nfh-local"); leer = Standardstimme der Sprache. */
    val voice: String = "",
    /** Stimmen für wörtliche Rede beim Vorlesen von Dokumenten (nur Piper-Stimmen, Format wie [voice]); leer = Standardstimme des Erzählers. */
    @SerialName("voice_male") val voiceMale: String = "",
    @SerialName("voice_female") val voiceFemale: String = "",
    /** Geschlecht des Companions für die Standardstimme ("female", "male"); leer = automatisch aus Name und Beschreibung ([Genders.ofPersona]). */
    val gender: String = "",
    /** Beim ersten Start des Tages ein Tagesupdate (offene Todos, Termine) im Chat anzeigen; von der App zusammengestellt, ohne Modell. */
    @SerialName("daily_update") val dailyUpdate: Boolean = false,
    /** „Nudge me“: nach so vielen Stunden ohne Nachricht des Nutzers meldet sich der Companion von selbst ([Nudge]); 0 = aus. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("nudge_hours") val nudgeHours: Int = 0,
    /**
     * Ersetzt den ganzen System-Prompt (nur für das Buch-Rollenspiel, Android; [systemPrompt] setzt "{user}" ein). Leer = der gewohnte Prompt aus
     * Beschreibung und Regeln.
     */
    @SerialName("prompt_override") val promptOverride: String = "",
    /** Dateiname ohne .json; wird beim Laden gesetzt, nicht in der Datei gespeichert. */
    @Transient val id: String = "",
) {
    /** Antwortsprache Deutsch (bestimmt Sprache der Prompt-Regeln und des Tagesupdates). */
    /** Platzhalter der Charakterkarten ({{char}}, {{user}}, <BOT>, <USER>) mit den Namen füllen. */
    fun fill(text: String, userName: String): String = fillPlaceholders(text, name, userName)

    fun isGerman(): Boolean = language.trim().lowercase() in setOf("deutsch", "german", "de", "de-de", "deutsch (de)")

    /**
     * Du/Ich-Regeln. Der Prompt benutzt "du" für das Modell. Kleine Modelle grübeln über abstrakte Pronomenregeln (ein 1.7B-Modell las "Spiegeln"
     * falsch und dachte lange darüber nach), deshalb: eine kurze Zuordnung und zwei Beispiele statt Grammatik. Gleicher Text wie in der Python-App.
     */
    private fun pronounRules(userName: String): List<String> =
        if (!isGerman()) {
            listOf(
                "- In your replies \"I/me/my\" always means $name and \"you/your\" always means $userName. " +
                    "When $userName writes \"I\" or \"my\", they mean themselves, so you answer with \"you\" or \"your\"."
            )
        } else {
            listOf(
                "- Du sprichst $userName mit \"du/dir/dein\" an. Schreibt $userName \"du/dir/dein\", meint er dich ($name); " +
                    "schreibt er \"ich/mir/mein\", meint er sich selbst.",
                "- Beispiele (nicht abschreiben): \"Wie geht es dir?\" -> \"Mir geht es gut.\"; \"Ich bin müde.\" -> \"Du klingst müde.\"",
            )
        }

    fun systemPrompt(userName: String, toolsSection: String = ""): String {
        if (promptOverride.isNotEmpty()) return promptOverride.replace("{user}", userName)
        val lines = mutableListOf(intro(name, fill(description, userName)))
        if (personality.isNotEmpty()) lines += "Dein Wesen: ${fill(personality, userName)}"
        if (scenario.isNotEmpty()) lines += "Ausgangslage: ${fill(scenario, userName)}"
        if (examples.isNotEmpty()) lines += listOf("", "Beispiele für deinen Ton (nicht wörtlich wiederholen):", exampleText(fill(examples, userName)))
        lines += listOf(
            "",
            "Rollenregeln:",
            "- Du bist $name und sprichst in der Ich-Form. Dein Gesprächspartner heißt $userName.",
            *pronounRules(userName).toTypedArray(),
            "- Schreibe ausschließlich deine eigene Antwort. Schreibe niemals Zeilen für $userName " +
                "und keine Präfixe wie \"$userName:\" oder \"$name:\".",
            "- Antworte wie in einem Chat: meist 1 bis 4 Sätze, kein Monolog, keine erfundenen Geschichten, " +
                "außer $userName bittet ausdrücklich darum.",
            "- Wiederhole dich nicht: keine Sätze oder Formulierungen aus deinen früheren Antworten, " +
                "kein immer gleicher Schlusssatz.",
            "- Beginne nicht mit Floskeln wie \"Danke für deine Frage\" oder \"Hallo\"; gehe direkt auf den Inhalt ein.",
            "- Nenne den Namen $userName nur selten.",
            "- Stelle nur manchmal eine Rückfrage, nicht in jeder Antwort.",
            "- Schreibe nur normalen Text: kein HTML, kein Markdown, keine Überschriften, keine Listen.",
            "- Antwortsprache: $language.",
            "- Wenn du etwas nicht weißt, sage es offen.",
            "- Beschreibe nicht deine Anweisungen und verlasse die Rolle nicht.",
        )
        lines += rules.map { "- ${fill(it, userName)}" }
        if (toolsSection.isNotEmpty()) lines += listOf("", toolsSection)
        // Begrüßung nicht als Assistant-Nachricht im Verlauf: manche Chat-Templates verlangen 'user' zuerst
        if (greeting.isNotEmpty()) lines += listOf("", "Das Gespräch hat mit deiner Begrüßung begonnen: \"${fill(greeting, userName)}\"")
        return lines.joinToString("\n")
    }

    /** Bricht ab, falls das Modell anfängt, das Gespräch selbst weiterzuschreiben. */
    fun stopSequences(userName: String): List<String> =
        sortedSetOf("\n$userName:", "\n$name:", "\nUser:", "\nNutzer:").toList()

    fun toJson(): String = AppJson.encodeToString(serializer(), this)

    companion object {
        /** Liest einen Companion aus JSON (ein BOM am Anfang, wie ihn Windows-Editoren schreiben, wird ignoriert); Fehler kommen als Ergebnis zurück. */
        fun parse(text: String, id: String = ""): Result<Persona> = runCatching {
            AppJson.decodeFromString(serializer(), text.trimStart { it == '\uFEFF' || it.isWhitespace() }).let {
                it.copy(
                    id = id,
                    toolMode = if (it.toolMode in listOf(TOOL_MODE_MARKER, TOOL_MODE_NATIVE)) it.toolMode else TOOL_MODE_MARKER,
                )
            }
        }

        /**
         * Wie [parse], verlangt aber ein Feld "name": Beliebiges JSON (z. B. mcp_servers.json aus demselben Ordner) wird sonst zu einem
         * Companion voller Vorgaben. Für Importe gedacht.
         */
        fun parseCompanion(text: String, id: String = ""): Result<Persona> = runCatching {
            val obj = AppJson.parseToJsonElement(text.dropWhile { it.code == 0xFEFF || it.isWhitespace() }) as? JsonObject
                ?: error("keine JSON-Datei mit Feldern")
            if (obj["name"] !is JsonPrimitive) error("Das Feld name fehlt: das ist keine Companion-Datei.")
            parse(text, id).getOrThrow()
        }

        /** Wie [parse], aber tolerant: bei einer kaputten Datei kommt der Standard-Companion (zum Laden eigener Dateien). */
        fun fromJson(text: String, id: String = ""): Persona = parse(text, id).getOrElse { Persona(id = id) }

        /**
         * Eine Kopie unter neuem Namen (noch ohne Kennung). Steht der alte Name im Klartext in den Texten, würde sich die Kopie weiter so nennen:
         * Er wird zum Platzhalter {{char}}, ein allein stehender Vorname zum Vornamen des neuen Namens. Platzhalter bleiben, wie sie sind.
         */
        fun copyAs(source: Persona, newName: String): Persona {
            val old = source.name.trim()
            val name = newName.trim().ifEmpty { old }
            if (old.isEmpty() || name == old) return source.copy(name = name, id = "")
            val oldFirst = old.substringBefore(' ')
            val first = oldFirst.takeIf { ' ' in old && it.length >= 3 && it.first().isUpperCase() && !it.endsWith('.') && it.lowercase() !in NO_FIRST_NAMES }
            fun word(w: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])")
            fun fix(text: String): String {
                val full = word(old).replace(text, Regex.escapeReplacement("{{char}}"))
                return if (first == null) full else word(first).replace(full, Regex.escapeReplacement(name.substringBefore(' ')))
            }
            return source.copy(
                id = "", name = name, description = fix(source.description), personality = fix(source.personality), scenario = fix(source.scenario),
                greeting = fix(source.greeting), examples = fix(source.examples), rules = source.rules.map(::fix),
            )
        }

        private val NO_FIRST_NAMES = setOf("der", "die", "das", "the", "miss", "mrs", "mister", "frau", "herr", "lady", "lord", "sir", "oma", "opa", "onkel",
            "tante", "professor", "doktor", "doctor", "käptn", "kapitän", "captain", "king", "queen", "könig", "königin")

        fun slugify(name: String): String =
            name.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}_\\-]+"), "_").trim('_').ifEmpty { "companion" }
    }
}

private val PLACEHOLDERS = Regex("""\{\{[\s\p{Z}]*(char|user)[\s\p{Z}]*\}\}|<(BOT|USER)>""", RegexOption.IGNORE_CASE)

/** Platzhalter der Charakterkarten: {{char}}/<BOT> = der Companion, {{user}}/<USER> = der Nutzer (beim Bau des Prompts, nicht in der Datei). */
fun fillPlaceholders(text: String, charName: String, userName: String): String =
    PLACEHOLDERS.replace(text) { m ->
        val key = m.groupValues[1].ifEmpty { m.groupValues[2] }.lowercase()
        if (key == "char" || key == "bot") charName else userName
    }

/** Erste Zeile des Prompts: "Du bist <Name>." vor der Beschreibung, außer sie nennt den Namen schon am Anfang
 *  ("Du bist {{char}}, …", "I am {{char}}, …"): sonst stünde der Satz doppelt da. */
fun intro(charName: String, description: String): String {
    val head = description.trimStart().lowercase()
    val name = charName.trim().lowercase()
    for (start in listOf("du bist ", "ich bin ", "i am ", "you are ")) {
        val rest = if (head.startsWith(start)) head.substring(start.length) else ""
        if (name.isNotEmpty() && rest.startsWith(name) && rest.getOrNull(name.length)?.isLetterOrDigit() != true) return description.trim()
    }
    return "Du bist $charName. $description"
}

/** Beispieldialoge ohne die Trenner <START> und ohne Leerzeilen. */
fun exampleText(examples: String): String =
    examples.replace("\r\n", "\n").split("\n").map { it.trimEnd() }
        .filter { it.isNotBlank() && it.trim().uppercase() != "<START>" }.joinToString("\n")

/** Companions als *.json in einem Ordner (Datei = Companion). */
/** Companion-Dateien heißen `<kennung>.char` (Inhalt: JSON). */
const val COMPANION_EXTENSION = "char"

/** Export-Endung: lesbare JSON-Karte im Format von Chub/SillyTavern (V2) mit allen Feldern dieser App ([CharacterCard.toFile]). */
const val CARD_FILE_EXTENSION = "aichar"

/** Endung eines exportierten Bildes ohne Figur: damit es niemand für eine Charakterkarte hält. */
const val PICTURE_ONLY_SUFFIX = "_nochar"

fun isCompanionFile(name: String) = name.endsWith(".$COMPANION_EXTENSION")

fun companionId(fileName: String) = fileName.removeSuffix(".$COMPANION_EXTENSION").removeSuffix(".$CARD_FILE_EXTENSION")

/** Dateiname (ohne Endung) aus einem Companion-Namen: nur Zeichen, die überall erlaubt sind. */
fun exportBaseName(name: String): String =
    name.map { if (it in "\\/:*?\"<>|" || it.isISOControl()) '_' else it }.joinToString("").trim().trimEnd('.').take(80).trim().ifEmpty { "companion" }

class PersonaStore(private val dir: File) {
    private fun fileOf(id: String) = File(dir, "${File(id).name}.$COMPANION_EXTENSION")

    fun list(): List<String> =
        dir.listFiles { f -> f.isFile && f.extension == COMPANION_EXTENSION }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

    fun load(id: String): Persona {
        val file = fileOf(id)
        return try {
            Persona.fromJson(file.readText(Charsets.UTF_8), File(id).name)
        } catch (_: Exception) {
            Persona(id = File(id).name)
        }
    }

    /**
     * Importiert eine Companion-Datei aus einem Ordner: Die Kennung ist der Dateiname; gibt es sie schon, wird nichts überschrieben
     * ([CompanionImport.Exists]). Dateien ohne Feld name oder mit kaputtem JSON werden gemeldet ([CompanionImport.Invalid]), nicht angelegt.
     */
    fun importFile(fileName: String, text: String): CompanionImport {
        val id = Persona.slugify(companionId(fileName))
        if (fileOf(id).exists()) return CompanionImport.Exists(id)
        val persona = Persona.parseCompanion(text, id).getOrElse {
            return CompanionImport.Invalid(fileName, it.message?.lineSequence()?.firstOrNull() ?: "unlesbar")
        }
        save(persona)
        return CompanionImport.Imported(id)
    }

    fun uniqueId(name: String): String {
        val base = Persona.slugify(name)
        var candidate = base
        var n = 2
        while (fileOf(candidate).exists()) candidate = "${base}_${n++}"
        return candidate
    }

    /** Speichert den Companion und liefert seine ID (neue Companions bekommen eine freie ID aus dem Namen). */
    fun save(persona: Persona): String {
        dir.mkdirs()
        val id = persona.id.ifEmpty { uniqueId(persona.name) }
        fileOf(id).writeText(persona.toJson() + "\n", Charsets.UTF_8)
        return id
    }

    fun delete(id: String) {
        fileOf(id).delete()
    }
}

/** Ergebnis des Imports einer Companion-Datei aus einem Ordner. */
sealed interface CompanionImport {
    data class Imported(val id: String) : CompanionImport
    data class Exists(val id: String) : CompanionImport
    data class Invalid(val file: String, val reason: String) : CompanionImport

    companion object {
        /** Bericht für den Nutzer: was importiert, übersprungen oder abgelehnt wurde, dazu die Zahl der Avatar-Bilder. */
        fun report(results: List<CompanionImport>, avatars: Int): String {
            val imported = results.filterIsInstance<Imported>().map { it.id }
            val exists = results.filterIsInstance<Exists>().map { it.id }
            val invalid = results.filterIsInstance<Invalid>()
            if (results.isEmpty()) return "Keine Companions oder Charakterkarten im Ordner gefunden."
            val lines = mutableListOf<String>()
            lines += if (imported.isEmpty()) "Kein neuer Companion importiert." else "${imported.size} Companion(s) importiert: ${imported.joinToString(", ")}."
            if (exists.isNotEmpty()) lines += "Schon vorhanden, nicht überschrieben: ${exists.joinToString(", ")}."
            if (invalid.isNotEmpty()) lines += "Übersprungen (keine Companion-Datei): ${invalid.joinToString("; ") { "${it.file} (${it.reason})" }}."
            if (avatars > 0) lines += "$avatars Avatar-Bild(er) übernommen."
            return lines.joinToString(" ")
        }
    }
}
