package app.aichatmcp.core

import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Eine Figur eines Buches: Anzeigename, alle Namen, unter denen sie vorkommt, und wie oft. */
data class FigureHit(val name: String, val aliases: List<String>, val count: Int)

/** Eine Eigenschaft mit Beleg. [evidence] ist ein wörtliches Zitat, das wirklich im Text steht; leer = kein Beleg gefunden. */
data class FigureTrait(val name: String, val evidence: String = "")

/** Was das Modell aus den Textstellen notiert hat (über alle Durchgänge gesammelt). */
data class FigureNotes(
    val traits: List<FigureTrait> = emptyList(),
    val facts: List<String> = emptyList(),
    /** Wörtliche Sätze der Figur; nur solche, die im Text stehen. */
    val sayings: List<String> = emptyList(),
    val speech: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = traits.isEmpty() && facts.isEmpty() && sayings.isEmpty() && speech.isEmpty()
}

/** Das fertige Figurenblatt, wie es der Nutzer vor dem Anlegen des Companions prüft. */
data class FigureProfile(
    val name: String,
    val work: String = "",
    val description: String = "",
    val character: String = "",
    val speech: String = "",
    val greeting: String = "",
    val traits: List<FigureTrait> = emptyList(),
    val sayings: List<String> = emptyList(),
) {
    /** Der Companion: Beschreibung, Wesen (samt Eigenschaften und Sprechweise), Sprüche als Beispieldialoge. Werkzeuge bleiben aus. */
    fun toPersona(language: String, source: String = "", avatarData: String = ""): Persona {
        val german = Persona(language = language).isGerman()
        fun sentence(text: String) = text.trim().let { if (it.isEmpty() || it.last() in ".!?…“\"") it else "$it." }
        val personality = listOfNotNull(
            sentence(character).ifEmpty { null },
            traits.takeIf { it.isNotEmpty() }?.let { (if (german) "Eigenschaften: " else "Traits: ") + it.joinToString(", ") { t -> t.name } + "." },
            speech.takeIf { it.isNotBlank() }?.let { (if (german) "Sprechweise: " else "Way of speaking: ") + sentence(it) },
        ).joinToString("\n")
        return Persona(
            name = name.trim(), description = description.trim(), language = language, greeting = greeting.trim(), personality = personality,
            examples = if (sayings.isEmpty()) "" else "<START>\n" + sayings.joinToString("\n") { "{{char}}: $it" },
            card = if (source.isBlank()) JsonObject(emptyMap()) else JsonObject(mapOf("creator_notes" to JsonPrimitive(source))),
            avatarData = avatarData,
        )
    }
}

/** Figuren eines Buches zusammenfassen und ihre Textstellen heraussuchen. Alles hier läuft ohne Modell. */
object FigureText {
    private fun wordRegex(name: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name) + "(?:s|['’]s?)?(?![\\p{L}\\p{N}])")

    private val SENTENCE_END = ".!?…:\n\"„“”»«*#_-–—‘("
    private val SAYS = Regex("(?i)^(?:sagt|fragt|rief|ruft|antwort|flüster|murmel|mein|erwider|said|says|ask|whisper|repl|shout|mutter|nod|smil|laugh|lach|nick|lächel|seufz|sigh)")
    private val NO_NAME = setOf(
        "ich", "sie", "er", "es", "wir", "ihr", "du", "the", "and", "but", "you", "she", "his", "her", "they", "god", "gott", "mr", "mrs", "miss", "herr", "frau", "kapitel", "chapter",
        "yes", "no", "ja", "nein", "okay", "oh", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    )

    /**
     * Mögliche Namen im ganzen Buch, wahrscheinlichste zuerst. Anders als [BookCast.candidates] zählen auch Nennungen am Satzanfang (im Englischen stehen Namen
     * meist dort), solange das Wort wenigstens einmal mitten im Satz großgeschrieben ist und kaum je klein vorkommt. Wer spricht ("sagte Mara"), rückt nach vorn.
     */
    fun candidates(text: String, max: Int = 50): List<String> {
        val lower = HashMap<String, Int>()
        val upper = HashMap<String, Int>()
        val inside = HashMap<String, Int>()
        val article = HashMap<String, Int>()
        val speaks = HashMap<String, Int>()
        var before = ""
        var end = 0
        for (m in Regex("\\p{L}[\\p{L}-]*(?:['’]\\p{L}+)?").findAll(text)) {
            val gap = text.substring(end, m.range.first)
            end = m.range.last + 1
            val w = m.value.substringBefore('\'').substringBefore('’').trimEnd('-')
            val previous = before
            before = w
            if (w.length < 2) continue
            if (w[0].isLowerCase()) {
                lower.merge(w, 1, Int::plus)
                // "Mara sagte", "said Mara" (unten): wer redet oder nickt, ist eine Figur
                if (gap.isBlank() && previous.isNotEmpty() && previous[0].isUpperCase() && SAYS.containsMatchIn(w)) speaks.merge(previous, 1, Int::plus)
                continue
            }
            if (w.length > 2 && w.all { it.isUpperCase() }) continue // Überschriften, Abkürzungen
            upper.merge(w, 1, Int::plus)
            if (previous.isNotEmpty() && gap.none { it in SENTENCE_END }) {
                inside.merge(w, 1, Int::plus)
                if (gap.isBlank() && BookCast.isArticle(previous)) article.merge(w, 1, Int::plus)
                if (gap.isBlank() && previous[0].isLowerCase() && SAYS.containsMatchIn(previous)) speaks.merge(w, 1, Int::plus)
            }
        }
        return upper.filter { (w, n) ->
            n >= 3 && w.lowercase() !in NO_NAME && (inside[w] ?: 0) > 0 && (lower[w.lowercase()] ?: 0) * 4 <= n && (article[w] ?: 0) * 10 < n * 3
        }.entries.sortedByDescending { it.value + 6 * (speaks[it.key] ?: 0) }.take(max).map { it.key }
    }

    /**
     * Fasst Vor- und Nachnamen zusammen: Steht "Lucy Carlyle" mehrmals im Text, ist das eine Figur mit zwei Namen. Tragen mehrere Figuren denselben
     * Nachnamen, zählt er für keine von ihnen. Häufigste Figur zuerst.
     */
    fun merge(text: String, names: List<String>): List<FigureHit> {
        val all = names.map { it.trim() }.filter { it.length >= 2 }.distinct()
        // Genitiv ("Lucys") ist kein eigener Name
        val single = all.filterNot { n -> n.endsWith("s") && n.dropLast(1) in all }
        val pairs = HashMap<Pair<String, String>, Int>()
        for (a in single) for (m in Regex("(?<!\\p{L})" + Regex.escape(a) + "[ \\u00A0]+(\\p{Lu}[\\p{L}'’-]+)").findAll(text)) {
            val b = m.groupValues[1].let { w -> if (w !in single && w.endsWith("s") && w.dropLast(1) in single) w.dropLast(1) else w }
            if (b in single && b != a) pairs.merge(a to b, 1, Int::plus)
        }
        val firstNames = pairs.filter { it.value >= 2 }.entries.groupBy({ it.key.second }, { it.key.first to it.value })
        val surnameOf = HashMap<String, String>() // Vorname -> Nachname
        val swallowed = HashSet<String>()
        for ((surname, givens) in firstNames) {
            val top = givens.maxByOrNull { it.second } ?: continue
            givens.forEach { (given, _) -> surnameOf.putIfAbsent(given, surname) }
            if (top.second * 10 >= givens.sumOf { it.second } * 8) swallowed += surname
        }
        val counts = single.associateWith { wordRegex(it).findAll(text).count() }
        return single.filter { it !in swallowed || it in surnameOf }.map { n ->
            val surname = surnameOf[n]?.takeIf { it != n }
            val own = surname != null && surname in swallowed && firstNames[surname]?.maxByOrNull { it.second }?.first == n
            val both = if (surname == null) 0 else pairs[n to surname] ?: 0
            FigureHit(
                if (surname == null) n else "$n $surname",
                if (own) listOf(n, surname!!) else listOf(n),
                when {
                    own -> (counts[n] ?: 0) + (counts[surname] ?: 0) - both
                    // ein gemeinsamer Nachname (Geschwister) zählt nur, wo er allein steht ("die Weasleys", "Mr Weasley")
                    n in firstNames -> (counts[n] ?: 0) - firstNames.getValue(n).sumOf { it.second }
                    else -> counts[n] ?: 0
                },
            )
        }.filter { it.count > (if (it.name in firstNames) 2 else 0) }.sortedByDescending { it.count }
    }

    private val TELLING = Regex(
        "(?i)(angst|fürcht|zitter|wut|wüten|lach|lächel|wein|tränen|stolz|scham|schäm|mut|feig|schüchtern|zöger|liebe|hass|hasst|träum|niemals|immer|" +
            "augen|haar|narbe|jahre alt|groß|klein|fear|afraid|trembl|angry|rage|laugh|smil|cry|tears|proud|shame|asham|brave|coward|shy|hesitat|love|hate|dream|never|always|eyes|hair|scar|years old|tall)",
    )
    private val SPEECH = Regex("[„“”»«\"]")

    /**
     * Die aussagekräftigsten Stellen zu einer Figur, gleichmäßig über das Buch verteilt (sonst käme nur der Anfang vor), in der Reihenfolge des Buches.
     * Die erste Erwähnung ist immer dabei, dort wird eine Figur meist vorgestellt. Zusammen höchstens etwa [budget] Zeichen, je Stelle etwa [size].
     */
    fun passages(text: String, aliases: List<String>, budget: Int, size: Int = 900): List<String> {
        val paragraphs = text.replace("\r\n", "\n").split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
            .flatMap { p -> if (p.length <= size * 2) listOf(p) else p.chunked(size) }
        val words = aliases.map(::wordRegex)
        val mentions = paragraphs.map { p -> words.sumOf { it.findAll(p).count() } }
        val hits = mentions.indices.filter { mentions[it] > 0 }
        if (hits.isEmpty()) return emptyList()
        val wanted = (budget / size).coerceAtLeast(1)
        fun score(i: Int) = mentions[i] * 2 + TELLING.findAll(paragraphs[i]).count() * 2 + (if (SPEECH.containsMatchIn(paragraphs[i])) 2 else 0) + if (paragraphs[i].length >= 80) 2 else 0
        val chosen = sortedSetOf(hits.first())
        for (k in 0 until wanted) {
            val group = hits.subList(k * hits.size / wanted, (k + 1) * hits.size / wanted)
            group.filter { it !in chosen }.maxByOrNull(::score)?.let { chosen += it }
        }
        val used = HashSet<Int>()
        val out = mutableListOf<String>()
        var total = 0
        for (i in chosen) {
            if (i in used || total >= budget) continue
            // der Absatz davor zeigt oft, wer spricht; danach auffüllen, bis die Stelle lang genug ist
            val from = if (i > 0 && i - 1 !in used && paragraphs[i - 1].length + paragraphs[i].length <= size) i - 1 else i
            val block = StringBuilder()
            var j = from
            while (j < paragraphs.size && j !in used && (j <= i || block.length + paragraphs[j].length <= size)) {
                if (block.isNotEmpty()) block.append('\n')
                block.append(paragraphs[j]); used += j; j++
            }
            out += block.toString()
            total += block.length
        }
        return out
    }

    /** Bilder eines Buches für eine Figur: zuerst die, in deren Nähe sie genannt wird (je mehr, desto weiter vorn), dann der Rest in der Reihenfolge des Buches. */
    fun imagesFor(textWithImages: String, aliases: List<String>, around: Int = 1500): List<Int> {
        val words = aliases.map(::wordRegex)
        return Regex("\\[\\[Bild (\\d+)\\]\\]").findAll(textWithImages).map { m ->
            val near = textWithImages.substring((m.range.first - around).coerceAtLeast(0), (m.range.last + around).coerceAtMost(textWithImages.length))
            m.groupValues[1].toInt() to words.sumOf { it.findAll(near).count() }
        }.toList().distinctBy { it.first }.sortedByDescending { it.second }.map { it.first }
    }

    /** Verteilt die Stellen auf Durchgänge von höchstens [maxChars] Zeichen. */
    fun batches(passages: List<String>, maxChars: Int): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (p in passages) {
            val piece = p.take(maxChars)
            if (cur.isNotEmpty() && cur.length + piece.length + 5 > maxChars) { out += cur.toString(); cur.setLength(0) }
            if (cur.isNotEmpty()) cur.append("\n…\n")
            cur.append(piece)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    /** Wie viel Text ein Durchgang fasst: Der Kontext muss auch Anweisung und Antwort tragen; mehr als 12000 Zeichen lesen auch große Modelle nur langsam. */
    fun batchChars(contextTokens: Int): Int = ((contextTokens - 1100) * 2.4).toInt().coerceIn(2400, 12_000)

    private fun normal(text: String) = text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Steht das Zitat wirklich im Text? Satzzeichen, Groß-/Kleinschreibung und Umbrüche zählen nicht; bei Auslassungen ("…") muss jeder Teil vorkommen. */
    fun quoted(quote: String, material: String): Boolean = quotedIn(quote, " " + normal(material) + " ")

    internal fun quotedIn(quote: String, normalMaterial: String): Boolean {
        val parts = quote.split(Regex("…|\\.{3}|\\[|\\]")).map(::normal).filter { it.isNotEmpty() }
        return parts.isNotEmpty() && parts.sumOf { it.length } >= 8 && parts.all { " $it " in normalMaterial }
    }

    internal fun normalized(material: String) = " " + normal(material) + " "
}

/** Anfragen an das Modell und das Lesen der Antworten. Erst Notizen je Durchgang, dann aus den gesammelten Notizen das Figurenblatt. */
object FigurePrompts {
    const val NOTES_TOKENS = 600
    const val PROFILE_TOKENS = 700
    private const val MAX_TRAITS = 12
    private const val MAX_FACTS = 14
    private const val MAX_SAYINGS = 6
    private const val SAYING_CHARS = 160

    private fun g(language: String) = Persona(language = language).isGerman()

    fun notes(name: String, aliases: List<String>, work: String, material: String, language: String): List<WireMessage> {
        val also = aliases.filter { it != name }.joinToString(", ")
        return if (g(language)) listOf(
            WireMessage("system", "Du analysierst eine Figur aus einem Werk. Du benutzt nur den vorgelegten Text, nichts aus dem Gedächtnis. Du antwortest auf Deutsch; Zitate bleiben in der Sprache des Textes."),
            WireMessage(
                "user",
                "FIGUR: $name" + (if (also.isNotEmpty()) " (auch: $also)" else "") + (if (work.isNotBlank()) "\nWERK: $work" else "") + "\n\nTEXT:\n$material\n\n" +
                    // Modelle ahmen die Vorlage zeilengenau nach (eine Zeile je Sorte ergab eine Eigenschaft): deshalb stehen die Zeilen mehrfach da
                    "Was erfährt man hier über $name? Antworte in dieser Form, jede Zeile beginnt mit dem Wort in Großbuchstaben:\n" +
                    "EIGENSCHAFT: Charakterzug | wörtliches Zitat aus dem Text als Beleg\n".repeat(4) +
                    "FAKT: kurzer Satz über Aussehen, Alter, Beruf, Herkunft, Fähigkeiten oder Beziehungen\n" + "FAKT: noch ein kurzer Satz\n".repeat(2) +
                    "SPRUCH: ein Satz, den $name selbst sagt, wörtlich aus dem Text\n" +
                    "SPRECHWEISE: wie $name redet, in wenigen Worten auf Deutsch\n\n" +
                    "Charakterzüge sind z. B. schüchtern, dominant, Höhenangst: je Zeile nur einer, 4 bis 8 verschiedene. Achte auf die Psyche: Ängste, Schwächen, Antrieb, Umgang mit anderen. " +
                    "Schreibe Zitate genau ab und übersetze sie nicht. Nur $name, keine anderen Figuren. Steht zu einer Form nichts im Text, lass die Zeile weg. Kein Markdown, keine Einleitung.",
            ),
        ) else listOf(
            WireMessage("system", "You analyse a character from a work. You use only the given text, nothing from memory. You answer in $language; quotes stay in the language of the text."),
            WireMessage(
                "user",
                "CHARACTER: $name" + (if (also.isNotEmpty()) " (also: $also)" else "") + (if (work.isNotBlank()) "\nWORK: $work" else "") + "\n\nTEXT:\n$material\n\n" +
                    "What do we learn here about $name? Answer in this form, every line starts with the word in capitals:\n" +
                    "TRAIT: character trait | literal quote from the text as evidence\n".repeat(4) +
                    "FACT: short sentence about looks, age, profession, origin, skills or relationships\n" + "FACT: another short sentence\n".repeat(2) +
                    "SAYING: a sentence that $name says, literally from the text\n" +
                    "SPEECH: how $name talks, in a few words\n\n" +
                    "Traits are e.g. timid, dominant, fear of heights: only one per line, 4 to 8 different ones. Pay attention to the psyche: fears, weaknesses, motivation, how they treat others. " +
                    "Copy quotes exactly and do not translate them. Only $name, no other characters. If the text says nothing for a form, leave the line out. No markdown, no introduction.",
            ),
        )
    }

    private val LINE = Regex("(?i)^[\\s*#>\\-–•\\d.)]*(eigenschaft|angst|trait|fear|fakt|fact|spruch|saying|sprechweise|speech)[\\s*]*:[\\s*]*(.+)$")
    private const val QUOTES = "„“”\"»«‚‘’'"

    private fun unquote(text: String) = text.trim().trim('*', ' ').trim { it in QUOTES }.trim()

    private val INTRODUCES = Regex("(?i)(\\bsagt|\\bsprich|spruch|motto|ausruf|\\bsays|\\bsaid|saying|catchphrase|famous line|quot(?:e|ing)|exclaim|declar|remark|repl(?:y|ies|ied))")

    /**
     * Ist [quote] in einem Artikel als Aussage der Figur eingeleitet ("Holmes says: …", "ihr Motto")? Artikel zitieren auch Kritiker, Autoren und Inschriften;
     * ein 4B-Modell hielt eine Tätowierung, die eine Figur ihrem Peiniger stach, für ihren Spruch.
     */
    internal fun introduced(quote: String, name: String, material: String): Boolean {
        val at = material.indexOf(quote.trim().trimEnd('.', '!', '?', ','), ignoreCase = true)
        if (at < 0) return false
        val before = material.substring((at - 90).coerceAtLeast(0), at)
        return INTRODUCES.containsMatchIn(before) && name.split(' ').any { it.length > 2 && it in material.substring((at - 250).coerceAtLeast(0), at) }
    }

    private val FIRST_PERSON = Regex("(?i)(?<!\\p{L})(ich|mir|mich|mein\\p{L}*|wir|uns\\p{L}*|i|me|my|we|us|our)(?!\\p{L})")

    /** Kann die Figur das gesagt haben? In Anführungszeichen oder in der Ich-Form; Erzähltext über sie ("She was always uncomfortable …") ist kein Spruch. */
    internal fun spoken(quote: String, material: String): Boolean {
        if (FIRST_PERSON.containsMatchIn(quote)) return true
        val at = material.indexOf(quote.take(25), ignoreCase = true)
        if (at < 0) return false
        val start = material.lastIndexOf('\n', at) + 1
        var open = false // je nach Sprache öffnet oder schließt dasselbe Zeichen („…“ und “…”, »…« und «…»): das erste öffnet, das nächste schließt
        for (c in material.substring(start, at)) when (c) {
            '"', '“', '»', '«' -> open = !open
            '„' -> open = true
            '”' -> open = false
        }
        return open
    }

    /** Eine Beschreibung, wie jemand redet, beginnt nicht mit "Ich" oder einem Anführungszeichen: dann hat das Modell einen Satz abgeschrieben. */
    private fun isDescription(speech: String): Boolean = !Regex("^\\s*(?:[„“\"»«]|(?:Ich|I|I['’]m|My|Mein)\\b)").containsMatchIn(speech)

    /**
     * Liest die Notizen eines Durchgangs. Belege und Sprüche, die nicht in [material] stehen, fallen weg (die Eigenschaft bleibt, ohne Beleg).
     * [articleAbout]: Name der Figur, wenn [material] aus Artikeln stammt statt aus dem Werk; dann zählen nur eingeleitete Aussagen ([introduced]).
     */
    fun parseNotes(answer: String, material: String, articleAbout: String = ""): FigureNotes {
        val normal = FigureText.normalized(material)
        val traits = mutableListOf<FigureTrait>()
        val facts = mutableListOf<String>()
        val sayings = mutableListOf<String>()
        val speech = mutableListOf<String>()
        for (line in answer.lines()) {
            val m = LINE.find(line) ?: continue
            val value = m.groupValues[2].trim()
            when (m.groupValues[1].lowercase()) {
                "eigenschaft", "angst", "trait", "fear" -> {
                    val quote = unquote(value.substringAfter('|', "").trim().trim('[', ']').replace(Regex("^(?i)(?:beleg|evidence)\\s*:\\s*"), "")).take(220)
                    val evidence = if (quote.isNotEmpty() && FigureText.quotedIn(quote, normal)) quote else ""
                    // kleine Modelle schreiben mehrere Eigenschaften in eine Zeile ("scharfsinnig, unnachgiebig")
                    for (part in value.substringBefore('|').split(',', ';', '/')) {
                        val name = unquote(part.trim().trim('[', ']')).trimEnd('.', ',').take(50)
                        if (name.length >= 3 && name.split(' ').size <= 6) traits += FigureTrait(name, evidence)
                    }
                }
                "fakt", "fact" -> value.substringBefore('|').trim().trim('[', ']').let { if (it.length >= 5) facts += it.take(220) }
                "spruch", "saying" -> unquote(value.substringBefore('|')).let { 
                    val real = it.length in 6..SAYING_CHARS && FigureText.quotedIn(it, normal) && it.any { c -> c.isLowerCase() } && spoken(it, material)
                    if (real && (articleAbout.isEmpty() || introduced(it, articleAbout, material))) sayings += it
                }
                "sprechweise", "speech" -> value.substringBefore('|').trim().let { if (it.length >= 4 && isDescription(it)) speech += it.take(160) }
            }
        }
        return FigureNotes(traits, facts, sayings, speech)
    }

    /** Sammelt die Notizen aller Durchgänge: Eigenschaften, die öfter vorkommen, zuerst; ein Beleg schlägt keinen. */
    fun combine(all: List<FigureNotes>): FigureNotes {
        val traits = all.flatMap { it.traits }.groupBy { it.name.lowercase() }.values
            .sortedWith(compareByDescending<List<FigureTrait>> { it.size }.thenByDescending { g -> g.any { it.evidence.isNotEmpty() } })
            .map { g -> g.firstOrNull { it.evidence.isNotEmpty() } ?: g.first() }.take(MAX_TRAITS)
        // reihum aus den Durchgängen, damit auch das Ende des Buches vorkommt
        fun <T> spread(lists: List<List<T>>, key: (T) -> String, max: Int): List<T> {
            val out = LinkedHashMap<String, T>()
            for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) for (l in lists) l.getOrNull(i)?.let { out.putIfAbsent(key(it).lowercase(), it) }
            return out.values.take(max)
        }
        return FigureNotes(traits, spread(all.map { it.facts }, { it }, MAX_FACTS), spread(all.map { it.sayings }, { it }, MAX_SAYINGS), spread(all.map { it.speech }, { it }, 4))
    }

    fun profile(name: String, work: String, notes: FigureNotes, language: String): List<WireMessage> {
        val de = g(language)
        val block = buildString {
            append(if (de) "FIGUR: $name" else "CHARACTER: $name")
            if (work.isNotBlank()) append(if (de) "\nWERK: $work" else "\nWORK: $work")
            if (notes.facts.isNotEmpty()) append(if (de) "\n\nFAKTEN:\n" else "\n\nFACTS:\n").append(notes.facts.joinToString("\n") { "- $it" })
            if (notes.traits.isNotEmpty()) append(if (de) "\n\nEIGENSCHAFTEN:\n" else "\n\nTRAITS:\n").append(notes.traits.joinToString("\n") { "- ${it.name}" + if (it.evidence.isNotEmpty()) " („${it.evidence}“)" else "" })
            if (notes.speech.isNotEmpty()) append(if (de) "\n\nSPRECHWEISE:\n" else "\n\nSPEECH:\n").append(notes.speech.joinToString("\n") { "- $it" })
            if (notes.sayings.isNotEmpty()) append(if (de) "\n\nSPRÜCHE:\n" else "\n\nSAYINGS:\n").append(notes.sayings.joinToString("\n") { "- $it" })
        }
        return if (de) listOf(
            WireMessage("system", "Du schreibst Figurenblätter für ein Rollenspiel, auf Deutsch. Du benutzt nur die Notizen und erfindest nichts dazu."),
            WireMessage(
                "user",
                "$block\n\nSchreibe daraus das Figurenblatt für $name, genau mit diesen Abschnitten:\n" +
                    "BESCHREIBUNG: (4 bis 6 Sätze in der dritten Person: wer $name ist, Aussehen, Herkunft, Fähigkeiten, wichtige Beziehungen)\n" +
                    "CHARAKTER: (3 bis 4 Sätze: Charakter, Antrieb, Ängste und Schwächen, Umgang mit anderen)\n" +
                    "SPRECHWEISE: (1 bis 2 Sätze)\n" +
                    "BEGRÜSSUNG: (1 bis 2 Sätze, mit denen $name in der Ich-Form einen Fremden anspricht, passend zu Charakter und Sprechweise)\n" +
                    "Widersprechen sich Notizen, nimm die häufigere oder lass beide weg. Kein Markdown, keine Erklärungen.",
            ),
        ) else listOf(
            WireMessage("system", "You write character sheets for role play in $language. You use only the notes and invent nothing."),
            WireMessage(
                "user",
                "$block\n\nWrite the character sheet for $name with exactly these sections (keep the English section names, write the text in $language):\n" +
                    "DESCRIPTION: (4 to 6 sentences in the third person: who $name is, looks, origin, skills, important relationships)\n" +
                    "CHARACTER: (3 to 4 sentences: personality, motivation, fears and weaknesses, how they treat others)\n" +
                    "SPEECH: (1 to 2 sentences)\n" +
                    "GREETING: (1 to 2 sentences in which $name addresses a stranger in the first person, fitting character and way of speaking)\n" +
                    "If notes contradict each other, take the more frequent one or leave both out. No markdown, no explanations.",
            ),
        )
    }

    private val SECTION = Regex("(?im)^[\\s*#]*(beschreibung|description|wesen|weisen|charakter|character|sprechweise|speech|begr[üÜ](?:ß|ss)ung|greeting)[\\s*]*:[\\s*]*")

    /** Liest das Figurenblatt; null, wenn die Beschreibung fehlt oder zu kurz ist (dann noch einmal fragen). */
    fun parseProfile(answer: String, name: String, work: String, notes: FigureNotes): FigureProfile? {
        val marks = SECTION.findAll(answer).toList()
        val parts = HashMap<String, String>()
        marks.forEachIndexed { i, m ->
            val end = if (i + 1 < marks.size) marks[i + 1].range.first else answer.length
            val text = answer.substring(m.range.last + 1, end).replace("**", "").replace(Regex("\\s*\\n\\s*"), " ").trim()
            parts.putIfAbsent(m.groupValues[1].lowercase().replace("ß", "ss"), text)
        }
        fun of(vararg keys: String) = keys.firstNotNullOfOrNull { parts[it] }.orEmpty()
        val description = Documents.completeSentences(of("beschreibung", "description"))
        if (description.length < 40) return null
        return FigureProfile(
            name, work, description, Documents.completeSentences(of("charakter", "wesen", "weisen", "character")), of("sprechweise", "speech").takeIf(::isDescription).orEmpty(),
            unquote(of("begrüssung", "greeting")), notes.traits, notes.sayings,
        )
    }
}

/** Führt die Analyse einer Figur mit dem Modell aus: je Durchgang Notizen, am Ende das Figurenblatt. */
class FigureAnalyst(private val model: () -> StepModel) {
    @Volatile
    private var token = CancelToken()

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
        token.cancel()
    }

    /** Eine einzelne kurze Anfrage (z. B. welche Wörter Namen sind); null = abgebrochen. */
    suspend fun ask(messages: List<WireMessage>, maxTokens: Int, temperature: Double, onText: (String) -> Unit = {}): String? {
        if (cancelled) return null
        val m = model()
        val t = CancelToken().also { token = it }
        val splitter = ThinkSplitter()
        val out = StringBuilder()
        fun take(parts: List<ThinkSplitter.Part>) {
            for (part in parts) if (!part.reasoning) out.append(part.text)
            onText(out.toString())
        }
        m.backend.streamChat(m.model, messages, temperature, maxTokens, emptyList(), t, m.config.samplingParams()).collect { event ->
            if (!t.stopped && event is StreamEvent.Content) take(splitter.feed(event.text))
        }
        if (t.cancelled || cancelled) return null
        take(splitter.flush())
        return out.toString().trim()
    }

    /**
     * Analysiert [name] anhand der Durchgänge [batches]. [onStep] meldet (Schritt, Anzahl), [onText] den wachsenden Text. null = abgebrochen.
     * [LlmException], wenn das Modell nichts Brauchbares liefert.
     */
    suspend fun analyze(
        name: String, aliases: List<String>, work: String, batches: List<String>, language: String, fromArticles: Boolean = false,
        onStep: (Int, Int) -> Unit = { _, _ -> }, onText: (String) -> Unit = {},
    ): FigureProfile? {
        cancelled = false
        if (batches.isEmpty()) throw LlmException("Zu „$name“ gibt es keine Textstellen.")
        val total = batches.size + 1
        val all = mutableListOf<FigureNotes>()
        batches.forEachIndexed { i, batch ->
            onStep(i + 1, total)
            val raw = ask(FigurePrompts.notes(name, aliases, work, batch, language), FigurePrompts.NOTES_TOKENS, 0.3, onText) ?: return null
            all += FigurePrompts.parseNotes(raw, batch, if (fromArticles) name else "")
        }
        val notes = FigurePrompts.combine(all)
        if (notes.isEmpty) throw LlmException("Das Modell fand in den Textstellen nichts über „$name“. Vielleicht hilft ein stärkeres Modell.")
        onStep(total, total)
        repeat(2) { attempt ->
            val raw = ask(FigurePrompts.profile(name, work, notes, language), FigurePrompts.PROFILE_TOKENS, 0.5 + 0.2 * attempt, onText) ?: return null
            FigurePrompts.parseProfile(raw, name, work, notes)?.let { return it }
        }
        throw LlmException("Das Figurenblatt für „$name“ war nicht lesbar. Bitte noch einmal versuchen.")
    }
}
