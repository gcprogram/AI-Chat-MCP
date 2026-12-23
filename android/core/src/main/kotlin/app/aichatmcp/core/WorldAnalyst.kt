package app.aichatmcp.core

/** Die Antwort auf eine Frage an das Buch: Text und Zitate, die wirklich im Buch stehen. */
data class BookAnswer(val question: String, val text: String, val quotes: List<String> = emptyList(), val words: String = "")

/** Anfragen an das Modell zu einer Welt (Suchwörter, Fragen, Weltregeln, Plot-Muster) und das Lesen der Antworten. */
object WorldPrompts {
    const val WORDS_TOKENS = 200
    const val ANSWER_TOKENS = 600
    const val NOTES_TOKENS = 800
    const val RESULT_TOKENS = 900
    const val MAX_RULES = 20
    const val MAX_STEPS = 12

    private fun g(language: String) = Persona(language = language).isGerman()

    private fun system(language: String) = WireMessage(
        "system",
        if (g(language)) "Du wertest Bücher für einen Autor aus. Du benutzt nur den vorgelegten Text, nichts aus dem Gedächtnis. Du antwortest auf Deutsch; Zitate bleiben in der Sprache des Textes."
        else "You analyse books for an author. You use only the given text, nothing from memory. You answer in $language; quotes stay in the language of the text.",
    )

    /**
     * Wörter, die im Buch stehen dürften: Die Suche findet nur Wörter, keine Bedeutungen, und eine Begegnung mit einem Geist nennt das Wort "Geist" oft gar nicht.
     * Bewusst ohne Textprobe und ohne "nur aus dem Text": damit verweigerte Gemma 26B die Antwort ("der Text enthält keine Informationen darüber").
     */
    fun searchWords(topic: String, bookLanguage: String, language: String): List<WireMessage> = if (g(language)) listOf(
        WireMessage("system", "Du hilfst bei der Volltextsuche in Romanen."),
        WireMessage(
            "user",
            "In einem Roman (Sprache: $bookLanguage) sollen alle Szenen gefunden werden, die zu diesem Thema gehören: $topic\n\nNenne 20 einzelne Wörter, die in solchen Szenen typischerweise stehen, auch wenn das Thema selbst nicht beim Namen genannt wird: " +
                "Dinge, Wesen, Geräusche, Bewegungen, Empfindungen. Keine allgemeinen Wörter, die überall vorkommen. Die Wörter in der Sprache des Romans, mit Komma getrennt, sonst nichts.",
        ),
    ) else listOf(
        WireMessage("system", "You help with full-text search in novels."),
        WireMessage(
            "user",
            "In a novel (language: $bookLanguage) all scenes that belong to this topic are to be found: $topic\n\nName 20 single words that typically appear in such scenes, even if the topic itself is not named: " +
                "things, beings, sounds, movements, sensations. No general words that occur everywhere. The words in the language of the novel, separated by commas, nothing else.",
        ),
    )

    fun parseWords(answer: String): List<String> = answer.split(Regex("[,;\n]")).map { it.replace(Regex("^[\\s\\-•*\\d.)]+|[*\"„“”.]"), "").trim() }
        .filter { it.length in 3..30 && it.split(' ').size <= 2 }.distinctBy { it.lowercase() }.take(20)

    fun answer(question: String, material: String, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) "TEXTSTELLEN:\n$material\n\nFRAGE: $question\n\nBeantworte die Frage nur aus diesen Textstellen, in dieser Form:\nANTWORT: 2 bis 6 Sätze\n" + "BELEG: wörtliches Zitat aus dem Text\n".repeat(3) +
                "Schreibe Zitate genau ab, höchstens 25 Wörter, und übersetze sie nicht. Steht nichts dazu in den Textstellen, antworte nur mit: KEINE. Kein Markdown."
            else "PASSAGES:\n$material\n\nQUESTION: $question\n\nAnswer the question only from these passages, in this form:\nANSWER: 2 to 6 sentences\n" + "EVIDENCE: literal quote from the text\n".repeat(3) +
                "Copy quotes exactly, at most 25 words, and do not translate them. If the passages say nothing about it, answer only with: NONE. No markdown.",
        ),
    )

    /** Mehrere Teilantworten (je Durchgang eine) zu einer zusammenfassen. */
    fun mergeAnswers(question: String, parts: List<String>, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) "FRAGE: $question\n\nTEILANTWORTEN aus verschiedenen Stellen des Buches, in der Reihenfolge des Buches:\n" + parts.joinToString("\n") { "- $it" } +
                "\n\nFasse sie zu einer Antwort zusammen (3 bis 8 Sätze). Widersprechen sie sich, sage das. Erfinde nichts dazu. Kein Markdown.\nANTWORT:"
            else "QUESTION: $question\n\nPARTIAL ANSWERS from different places in the book, in the order of the book:\n" + parts.joinToString("\n") { "- $it" } +
                "\n\nCombine them into one answer (3 to 8 sentences). If they contradict each other, say so. Invent nothing. No markdown.\nANSWER:",
        ),
    )

    private const val QUOTES = "„“”\"»«‚‘’'"
    private fun unquote(text: String) = text.trim().trim('*', ' ').trim { it in QUOTES }.trim()

    private val NONE = Regex("(?i)^[\\s*]*(?:antwort|answer)?[\\s*:]*(?:keine|none|nichts|nothing)[\\s.*!]*$")

    private val quoteLine = Regex("(?i)^[-•\\s]*(?:beleg|evidence)\\s*\\d*\\s*:\\s*(.+)$")

    /** Die zusammengefasste Antwort; Belegzeilen, die ein Modell aus Gewohnheit anhängt, sind ungeprüft und fallen weg. */
    fun parseMerged(raw: String): String = raw.replace("**", "").lines().filterNot { quoteLine.matches(it.trim()) }.joinToString("\n")
        .replace(Regex("(?i)^\\s*(?:antwort|answer)\\s*:\\s*"), "").trim()

    /** Antworttext und geprüfte Zitate; null, wenn die Stellen nichts hergeben. */
    fun parseAnswer(raw: String, material: String): Pair<String, List<String>>? {
        val lines = raw.replace("\r", "").replace("**", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || NONE.matches(lines.first())) return null
        val normal = FigureText.normalized(material)
        val quotes = lines.mapNotNull { quoteLine.find(it)?.groupValues?.get(1) }.map { unquote(it).take(260) }.filter { FigureText.quotedIn(it, normal) }.distinct()
        val text = lines.filterNot { quoteLine.matches(it) }.joinToString(" ").replace(Regex("(?i)^\\s*(?:antwort|answer)\\s*:\\s*"), "").trim()
        return if (text.length < 5) null else text to quotes
    }

    private fun topicLine(topic: String, de: Boolean) = if (topic.isBlank()) "" else (if (de) "THEMA: " else "TOPIC: ") + topic.trim() + "\n\n"

    fun ruleNotes(topic: String, material: String, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) topicLine(topic, true) + "TEXT:\n$material\n\nWelche Regeln der erzählten Welt verrät dieser Text" + (if (topic.isBlank()) "" else " zum Thema") + "? Eine Regel gilt in dieser Welt immer: was Wesen können und nicht können, " +
                "was sie verletzt, schützt oder anzieht, wann und wo sie erscheinen, wer wessen Feind ist, was Magie oder Technik kann und kostet. Keine einmaligen Ereignisse, keine Eigenheiten einzelner Personen, nichts, was auch in unserer Welt selbstverständlich ist. Nenne das Wesen oder die Sache beim Namen (nicht \"sie\" oder \"die Wesen\") und behalte \"nur\", \"nie\" und \"immer\" bei.\n" +
                "Antworte in dieser Form, jede Zeile beginnt mit REGEL:\n" + "REGEL: kurzer allgemeiner Satz | wörtliches Zitat aus dem Text als Beleg\n".repeat(4) +
                "Höchstens 8 Regeln. Schreibe Zitate genau ab und übersetze sie nicht. Verrät der Text keine Regel, antworte nur mit: KEINE. Kein Markdown, keine Einleitung."
            else topicLine(topic, false) + "TEXT:\n$material\n\nWhich rules of the fictional world does this text reveal" + (if (topic.isBlank()) "" else " about the topic") + "? A rule always holds in this world: what beings can and cannot do, " +
                "what hurts, protects or attracts them, when and where they appear, who is whose enemy, what magic or technology can do and costs. No one-time events, no quirks of single persons, nothing that is obvious in our world too. Name the being or thing (not \"they\" or \"the beings\") and keep \"only\", \"never\" and \"always\".\n" +
                "Answer in this form, every line starts with RULE:\n" + "RULE: short general sentence | literal quote from the text as evidence\n".repeat(4) +
                "At most 8 rules. Copy quotes exactly and do not translate them. If the text reveals no rule, answer only with: NONE. No markdown, no introduction.",
        ),
    )

    private val RULE = Regex("(?i)^[\\s*#>\\-–•\\d.)]*(?:regel|rule)\\s*\\d*[\\s*]*:[\\s*]*(.+)$")
    private val STEP = Regex("(?i)^[\\s*#>\\-–•\\d.)]*(?:schritt|step)\\s*\\d*[\\s*]*:[\\s*]*(.+)$")

    private fun split(value: String): Pair<String, String> =
        value.substringBefore('|').replace("**", "").trim().trim('[', ']').trim() to unquote(value.substringAfter('|', "").trim().trim('[', ']').replace(Regex("^(?i)(?:beleg|evidence)\\s*:\\s*"), "")).take(260)

    /**
     * Die Einträge einer Antwort als (Text, was hinter dem Strich steht). Modelle lassen das Wort am Zeilenanfang gern weg (Gemma 26B schrieb "Es wird kalt | 4"):
     * Dann zählt die Zeile, wenn hinter dem Strich etwas Gültiges steht ([valid]).
     */
    private fun entries(raw: String, head: Regex, valid: (String) -> Boolean): List<Pair<String, String>> = raw.lines().mapNotNull { line ->
        val value = head.find(line)?.groupValues?.get(1) ?: line.takeIf { '|' in it && !OTHER_HEAD.containsMatchIn(it) && valid(it.substringAfter('|').trim()) }?.replace(Regex("^[\\s*#>\\-–•\\d.)]+"), "")
        value?.let(::split)
    }

    private val OTHER_HEAD = Regex("(?i)^[\\s*#]*(?:muster|pattern|ausl[öÖ]ser|trigger|gesucht|wanted)[\\s*]*:")

    private fun checked(quote: String, normal: String) = if (quote.isNotEmpty() && FigureText.quotedIn(quote, normal)) quote else ""

    fun parseRules(raw: String, material: String): List<WorldRule> {
        val normal = FigureText.normalized(material)
        return entries(raw, RULE) { checked(unquote(it), normal).isNotEmpty() }.filter { it.first.length in 10..300 }.map { (text, quote) -> WorldRule(text, checked(quote, normal)) }
    }

    /** Fast gleiche Regeln (gleiche Wortstämme) nur einmal; die mit Beleg gewinnt. */
    fun distinct(rules: List<WorldRule>): List<WorldRule> {
        val out = mutableListOf<WorldRule>()
        for (r in rules) {
            val words = TextIndex.stems(r.text).toSet()
            val same = out.indexOfFirst { o -> TextIndex.stems(o.text).toSet().let { w -> words.isNotEmpty() && w.isNotEmpty() && (w intersect words).size * 10 >= maxOf(w.size, words.size) * 8 } }
            if (same < 0) out += r else if (out[same].evidence.isEmpty() && r.evidence.isNotEmpty()) out[same] = r
        }
        return out
    }

    fun mergeRules(rules: List<WorldRule>, language: String): List<WireMessage> {
        val list = rules.mapIndexed { i, r -> "${i + 1}. ${r.text}" }.joinToString("\n")
        return listOf(
            system(language),
            WireMessage(
                "user",
                if (g(language)) "NOTIZEN zu den Regeln einer erzählten Welt:\n$list\n\nFasse sie zu einer Liste von höchstens $MAX_RULES Regeln zusammen: gleiche Aussagen zu einer, das Wichtigste zuerst, einmalige Ereignisse weglassen, nichts dazuerfinden. " +
                    "Jede Regel ist ein kurzer, für sich verständlicher Satz, der das Wesen nennt und \"nur\", \"nie\" und \"immer\" beibehält. Hinter dem Strich stehen die Nummern der Notizen, aus denen sie stammt:\n" + "REGEL: Satz | 2, 5\n".repeat(3) + "Kein Markdown, keine Einleitung."
                else "NOTES on the rules of a fictional world:\n$list\n\nCombine them into a list of at most $MAX_RULES rules: merge equal statements, most important first, leave out one-time events, invent nothing. " +
                    "Each rule is a short sentence that is understandable on its own, names the being and keeps \"only\", \"never\" and \"always\". After the bar stand the numbers of the notes it comes from:\n" + "RULE: sentence | 2, 5\n".repeat(3) + "No markdown, no introduction.",
            ),
        )
    }

    private fun isNumbers(text: String) = Regex("[\\d,;\\s.und&-]*\\d[\\d,;\\s.und&-]*").matches(text)

    private fun numbers(text: String) = Regex("\\d+").findAll(text).mapNotNull { it.value.toIntOrNull() }.toList()

    /** Liest die zusammengefassten Regeln; die Belege kommen aus den Notizen, deren Nummern dahinter stehen. Ohne gültige Nummer ist die Regel erfunden und fällt weg. */
    fun parseMergedRules(raw: String, notes: List<WorldRule>): List<WorldRule> = entries(raw, RULE, ::isNumbers).mapNotNull { (text, source) ->
        val from = numbers(source).mapNotNull { notes.getOrNull(it - 1) }
        if (from.isEmpty() || text.length !in 10..300) null else WorldRule(text, from.firstOrNull { it.evidence.isNotEmpty() }?.evidence.orEmpty())
    }.take(MAX_RULES)

    fun sceneNotes(topic: String, material: String, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) "GESUCHT: $topic\n\nTEXT:\n$material\n\nKommt in diesem Text eine Szene dieser Art vor? Dann zerlege sie in ihre Schritte, in zeitlicher Reihenfolge. Beginne bei den leisesten Anzeichen davor (Stimmung, Unbehagen, kleine Unstimmigkeiten) und ende mit dem Ausgang. " +
                "Beschreibe je Schritt, was geschieht oder zu spüren ist, so allgemein, dass es in eine andere Geschichte passt: ohne Namen, mit dem Mittel, das wirkt (Kälte, Geräusch, Bewegung).\n" +
                "Antworte in dieser Form, jede Zeile beginnt mit SCHRITT:\n" + "SCHRITT: was geschieht | wörtliches Zitat aus dem Text als Beleg\n".repeat(4) +
                "3 bis 10 Schritte. Schreibe Zitate genau ab und übersetze sie nicht. Kommt keine solche Szene vor, antworte nur mit: KEINE. Kein Markdown, keine Einleitung."
            else "WANTED: $topic\n\nTEXT:\n$material\n\nDoes a scene of this kind occur in this text? Then break it down into its steps, in chronological order. Begin with the faintest signs before it (mood, unease, small oddities) and end with the outcome. " +
                "For each step describe what happens or is felt, general enough to fit into another story: without names, with the means that works (cold, sound, movement).\n" +
                "Answer in this form, every line starts with STEP:\n" + "STEP: what happens | literal quote from the text as evidence\n".repeat(4) +
                "3 to 10 steps. Copy quotes exactly and do not translate them. If no such scene occurs, answer only with: NONE. No markdown, no introduction.",
        ),
    )

    fun parseSteps(raw: String, material: String): List<PlotStep> {
        val normal = FigureText.normalized(material)
        return entries(raw, STEP) { checked(unquote(it), normal).isNotEmpty() }.filter { it.first.length in 5..300 }.map { (text, quote) -> PlotStep(text, checked(quote, normal)) }
    }

    /** Aus den Schritten einer ([single]) oder mehrerer Szenen das Muster ableiten. */
    fun pattern(topic: String, scenes: List<List<PlotStep>>, single: Boolean, language: String): List<WireMessage> {
        val de = g(language)
        var n = 0
        val list = scenes.mapIndexed { i, steps -> (if (de) "SZENE " else "SCENE ") + (i + 1) + ":\n" + steps.joinToString("\n") { "${++n}. ${it.text}" } }.joinToString("\n")
        return listOf(
            system(language),
            WireMessage(
                "user",
                if (de) "GESUCHT: $topic\n\nSCHRITTE aus dem Buch:\n$list\n\n" +
                    (if (single) "Mache daraus einen Sub-Plot, den ein Autor in einer anderen Geschichte nachbauen kann: der Ablauf dieser Szene in 4 bis 9 Schritten, in ihrer Reihenfolge."
                    else "Leite daraus das typische Muster einer einzelnen solchen Begegnung oder Szene ab: 6 bis 9 Schritte, nach der Steigerung geordnet. Lass keine Stufe aus: die leisen Anzeichen am Anfang, die schwachen und die starken Vorzeichen, der Höhepunkt, der Ausgang. " +
                        "Was in mehreren Szenen vorkommt, ist wichtiger als Einmaliges.") +
                    " Ohne Namen, je Schritt ein kurzer Satz mit einem anschaulichen Beispiel aus den Schritten oben. Erfinde nichts dazu. Der Auslöser ist die Lage davor (wer ist wo, wann), nicht der erste Schritt. Hinter dem Strich stehen die Nummern der Schritte, aus denen er stammt:\n" +
                    "MUSTER: eigener Name, 1 bis 3 Wörter\nAUSLÖSER: die Lage, in der es beginnt, ein kurzer Satz\n" + "SCHRITT: Satz | 3, 9\n".repeat(4) + "Kein Markdown, keine Einleitung."
                else "WANTED: $topic\n\nSTEPS from the book:\n$list\n\n" +
                    (if (single) "Turn this into a sub-plot that an author can rebuild in another story: the course of this scene in 4 to 9 steps, in its order."
                    else "Derive the typical pattern of a single encounter or scene of this kind: 6 to 9 steps, ordered by escalation. Leave out no stage: the faint signs at the start, the weak and the strong omens, the climax, the outcome. " +
                        "What occurs in several scenes matters more than what happens once.") +
                    " Without names, each step one short sentence with a vivid example from the steps above. Invent nothing. The trigger is the situation before it (who is where, when), not the first step. After the bar stand the numbers of the steps it comes from:\n" +
                    "PATTERN: a name of its own, 1 to 3 words\nTRIGGER: the situation in which it starts, one short sentence\n" + "STEP: sentence | 3, 9\n".repeat(4) + "No markdown, no introduction.",
            ),
        )
    }

    private val NAME = Regex("(?im)^[\\s*#]*(?:muster|pattern)[\\s*]*:[\\s*]*(.+)$")
    private val TRIGGER = Regex("(?im)^[\\s*#]*(?:ausl[öÖ]ser|trigger)[\\s*]*:[\\s*]*(.+)$")

    /** Die Antwort mit nummerierten Zitaten: Vorlage für "Als Regeln/Muster übernehmen". Das Buch wird dafür nicht noch einmal gelesen. */
    private fun answerText(a: BookAnswer, de: Boolean) = (if (de) "FRAGE: " else "QUESTION: ") + a.question + (if (de) "\n\nANTWORT:\n" else "\n\nANSWER:\n") + a.text +
        (if (a.quotes.isEmpty()) "" else (if (de) "\n\nZITATE aus dem Buch:\n" else "\n\nQUOTES from the book:\n") + a.quotes.mapIndexed { i, q -> "${i + 1}. $q" }.joinToString("\n"))

    fun answerToRules(a: BookAnswer, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) answerText(a, true) + "\n\nMache aus der ANTWORT Regeln der erzählten Welt: je Aussage ein kurzer, für sich verständlicher Satz, der in dieser Welt immer gilt. Nenne das Wesen oder die Sache beim Namen und behalte \"nur\", \"nie\" und \"immer\" bei. " +
                "Nichts weglassen, was die Antwort als Regel nennt, nichts dazuerfinden, keine einmaligen Ereignisse. Hinter dem Strich steht die Nummer des Zitats, das die Regel belegt, oder 0, wenn keines passt:\n" + "REGEL: Satz | 1\n".repeat(3) +
                "Höchstens $MAX_RULES Regeln. Enthält die Antwort keine Regel, antworte nur mit: KEINE. Kein Markdown, keine Einleitung."
            else answerText(a, false) + "\n\nTurn the ANSWER into rules of the fictional world: one short sentence per statement, understandable on its own, that always holds in this world. Name the being or thing and keep \"only\", \"never\" and \"always\". " +
                "Leave out nothing the answer states as a rule, invent nothing, no one-time events. After the bar stands the number of the quote that proves the rule, or 0 if none fits:\n" + "RULE: sentence | 1\n".repeat(3) +
                "At most $MAX_RULES rules. If the answer contains no rule, answer only with: NONE. No markdown, no introduction.",
        ),
    )

    /** Die Regeln aus einer Antwort. Anders als bei [parseMergedRules] zählt auch eine ohne Zitat: Ihre Quelle ist die Antwort, die der Benutzer gelesen hat. */
    fun parseAnswerRules(raw: String, quotes: List<String>): List<WorldRule> = distinct(
        entries(raw, RULE, ::isNumbers).filter { it.first.length in 10..300 }.map { (text, source) -> WorldRule(text, numbers(source).firstNotNullOfOrNull { quotes.getOrNull(it - 1) }.orEmpty()) },
    ).take(MAX_RULES)

    fun answerToPattern(a: BookAnswer, language: String): List<WireMessage> = listOf(
        system(language),
        WireMessage(
            "user",
            if (g(language)) answerText(a, true) + "\n\nMache aus der ANTWORT ein Plot-Muster, das ein Autor in einer anderen Geschichte nachbauen kann: die Schritte in ihrer zeitlichen Reihenfolge, je Schritt ein kurzer Satz, ohne Namen von Personen. " +
                "Nichts weglassen, was die Antwort zum Ablauf nennt, nichts dazuerfinden. Der Auslöser ist die Lage davor (wer ist wo, wann), nicht der erste Schritt; nennt die Antwort keine, lass die Zeile weg. Hinter dem Strich steht die Nummer des Zitats, das den Schritt belegt, oder 0, wenn keines passt:\n" +
                "MUSTER: eigener Name, 1 bis 3 Wörter\nAUSLÖSER: die Lage, in der es beginnt, ein kurzer Satz\n" + "SCHRITT: Satz | 1\n".repeat(4) +
                "2 bis $MAX_STEPS Schritte. Beschreibt die Antwort keinen Ablauf, antworte nur mit: KEINE. Kein Markdown, keine Einleitung."
            else answerText(a, false) + "\n\nTurn the ANSWER into a plot pattern that an author can rebuild in another story: the steps in chronological order, one short sentence each, without names of persons. " +
                "Leave out nothing the answer says about the course, invent nothing. The trigger is the situation before it (who is where, when), not the first step; if the answer names none, leave the line out. After the bar stands the number of the quote that proves the step, or 0 if none fits:\n" +
                "PATTERN: a name of its own, 1 to 3 words\nTRIGGER: the situation in which it starts, one short sentence\n" + "STEP: sentence | 1\n".repeat(4) +
                "2 to $MAX_STEPS steps. If the answer describes no course of events, answer only with: NONE. No markdown, no introduction.",
        ),
    )

    fun saysNone(raw: String) = raw.lines().firstOrNull { it.isNotBlank() }?.let { NONE.matches(it) } ?: false

    /** Das Muster; null, wenn weniger als [min] Schritte lesbar sind. */
    fun parsePattern(raw: String, notes: List<PlotStep>, topic: String, min: Int = 3): PlotPattern? {
        val steps = entries(raw, STEP, ::isNumbers).map { (text, source) ->
            val from = numbers(source).mapNotNull { notes.getOrNull(it - 1) }
            PlotStep(text, from.firstOrNull { it.evidence.isNotEmpty() }?.evidence.orEmpty())
        }.filter { it.text.length in 5..300 }.take(MAX_STEPS)
        if (steps.size < min) return null
        val name = NAME.find(raw)?.groupValues?.get(1)?.let(::unquote)?.trimEnd('.').orEmpty().ifEmpty { topic }.take(60)
        return PlotPattern(name, TRIGGER.find(raw)?.groupValues?.get(1)?.replace("**", "")?.trim()?.take(200).orEmpty(), steps)
    }
}

/** Wertet die Bücher einer Welt mit dem Modell aus: Fragen, Weltregeln, Plot-Muster. Jede Methode: null = abgebrochen, [LlmException] = nichts Brauchbares. */
class WorldAnalyst(
    private val index: TextIndex, private val language: String, private val batchChars: Int, model: () -> StepModel,
    private val onStep: (Int, Int) -> Unit = { _, _ -> }, private val onText: (String) -> Unit = {},
) {
    private val llm = FigureAnalyst(model)

    fun cancel() = llm.cancel()

    private fun t(de: String, en: String) = if (Persona(language = language).isGerman()) de else en

    /** Sprache der Bücher, an ein paar Stellen aus der Mitte erkannt; sonst die Sprache der Antworten. */
    private val bookLanguage: String by lazy {
        val sample = index.passages.drop(index.passages.size / 3).take(5).joinToString(" ") { it.text }
        when (LanguageDetect.detect(sample)?.tag) {
            "de-DE" -> t("Deutsch", "German")
            "en-US" -> t("Englisch", "English")
            "fr-FR" -> t("Französisch", "French")
            "es-ES" -> t("Spanisch", "Spanish")
            "it-IT" -> t("Italienisch", "Italian")
            else -> t("die des Themas", "that of the topic")
        }
    }

    /** Suchwörter zu [topic]; das Thema selbst gehört immer dazu. */
    private suspend fun query(topic: String): String? {
        val raw = llm.ask(WorldPrompts.searchWords(topic, bookLanguage, language), WorldPrompts.WORDS_TOKENS, 0.3, onText) ?: return null
        return (listOf(topic) + WorldPrompts.parseWords(raw)).joinToString(" ")
    }

    private fun notFound(topic: String) = LlmException(t("Zu „$topic“ steht in den Büchern nichts Passendes.", "The books say nothing fitting about “$topic”."))

    private fun batches(passages: List<Passage>): List<String> = FigureText.batches(passages.map { it.text }, batchChars)

    suspend fun ask(question: String, chars: Int): BookAnswer? {
        onStep(1, 2)
        val query = query(question) ?: return null
        val batches = batches(index.material(query, chars))
        if (batches.isEmpty()) throw notFound(question)
        val total = 1 + batches.size + if (batches.size > 1) 1 else 0
        val parts = mutableListOf<Pair<String, List<String>>>()
        batches.forEachIndexed { i, material ->
            onStep(i + 2, total)
            val raw = llm.ask(WorldPrompts.answer(question, material, language), WorldPrompts.ANSWER_TOKENS, 0.3, onText) ?: return null
            WorldPrompts.parseAnswer(raw, material)?.let { parts += it }
        }
        if (parts.isEmpty()) throw notFound(question)
        val quotes = parts.flatMap { it.second }.distinct().take(8)
        if (parts.size == 1) return BookAnswer(question, parts.single().first, quotes, query)
        onStep(total, total)
        val raw = llm.ask(WorldPrompts.mergeAnswers(question, parts.map { StoryPrompts.shorten(it.first, batchChars / parts.size) }, language), WorldPrompts.ANSWER_TOKENS, 0.3, onText) ?: return null
        val text = WorldPrompts.parseMerged(raw)
        return BookAnswer(question, text.ifEmpty { parts.joinToString("\n") { it.first } }, quotes, query)
    }

    /** Regeln aus genau dieser Antwort, zum Prüfen. */
    suspend fun rulesFrom(answer: BookAnswer): List<WorldRule>? {
        onStep(1, 1)
        repeat(2) { attempt ->
            val raw = llm.ask(WorldPrompts.answerToRules(answer, language), WorldPrompts.RESULT_TOKENS, 0.2 + 0.3 * attempt, onText) ?: return null
            WorldPrompts.parseAnswerRules(raw, answer.quotes).takeIf { it.isNotEmpty() }?.let { return it }
            if (WorldPrompts.saysNone(raw)) throw LlmException(t("Das Modell sieht in dieser Antwort keine allgemeine Regel. Vielleicht passt sie besser als Muster.",
                "The model sees no general rule in this answer. It may fit better as a pattern."))
        }
        throw LlmException(t("Die Regeln waren nicht lesbar. Bitte noch einmal versuchen.", "The rules were not readable. Please try again."))
    }

    /** Ein Plot-Muster aus genau dieser Antwort, zum Prüfen. */
    suspend fun patternFrom(answer: BookAnswer): PlotPattern? {
        onStep(1, 1)
        val quotes = answer.quotes.map { PlotStep(it, it) }
        repeat(2) { attempt ->
            val raw = llm.ask(WorldPrompts.answerToPattern(answer, language), WorldPrompts.RESULT_TOKENS, 0.2 + 0.3 * attempt, onText) ?: return null
            WorldPrompts.parsePattern(raw, quotes, answer.question, 2)?.let { return it }
            if (WorldPrompts.saysNone(raw)) throw LlmException(t("Das Modell sieht in dieser Antwort keinen Ablauf. Vielleicht passt sie besser als Regel.",
                "The model sees no course of events in this answer. It may fit better as a rule."))
        }
        throw LlmException(t("Das Plot-Muster war nicht lesbar. Bitte noch einmal versuchen.", "The plot pattern was not readable. Please try again."))
    }

    /** Weltregeln zu [topic]; ohne Thema aus Stellen, die nach Regeln klingen ("nur", "niemals", "können nicht"), über alle Bücher verteilt. */
    suspend fun rules(topic: String, chars: Int): List<WorldRule>? {
        onStep(1, 2)
        val passages = if (topic.isBlank()) ruleLike(chars) else index.material(query(topic) ?: return null, chars)
        val batches = batches(passages)
        if (batches.isEmpty()) throw notFound(topic)
        val total = 1 + batches.size + 1
        val found = mutableListOf<WorldRule>()
        batches.forEachIndexed { i, material ->
            onStep(i + 2, total)
            val raw = llm.ask(WorldPrompts.ruleNotes(topic, material, language), WorldPrompts.NOTES_TOKENS, 0.3, onText) ?: return null
            found += WorldPrompts.parseRules(raw, material)
        }
        val notes = WorldPrompts.distinct(found)
        if (notes.isEmpty()) throw LlmException(t("Das Modell fand in den Textstellen keine Weltregeln. Vielleicht hilft ein Thema, mehr Text oder ein stärkeres Modell.",
            "The model found no world rules in the passages. A topic, more text or a stronger model may help."))
        if (batches.size == 1 || notes.size < 4) return notes.take(WorldPrompts.MAX_RULES)
        onStep(total, total)
        // nur so viele Notizen, wie in eine Anfrage passen
        var used = 0
        val shown = notes.takeWhile { used += it.text.length + 5; used <= batchChars }
        val raw = llm.ask(WorldPrompts.mergeRules(shown, language), WorldPrompts.RESULT_TOKENS, 0.2, onText) ?: return null
        return WorldPrompts.parseMergedRules(raw, shown).ifEmpty { notes.take(WorldPrompts.MAX_RULES) }
    }

    /** Stellen mit allgemeinen Aussagen, gleichmäßig über das Buch verteilt. */
    private fun ruleLike(chars: Int): List<Passage> {
        val all = index.passages
        if (all.isEmpty()) return emptyList()
        val wanted = (chars / (all.sumOf { it.text.length } / all.size).coerceAtLeast(1)).coerceIn(1, all.size)
        return (0 until wanted).map { k -> all.subList(k * all.size / wanted, (k + 1) * all.size / wanted).maxBy { RULE_WORDS.findAll(it.text).count() } }
    }

    /**
     * Das Plot-Muster zu [topic]: aus bis zu [scenes] Szenen das Gemeinsame, bei 1 der Ablauf genau der Szene, auf die das Thema am besten passt (Sub-Plot).
     */
    suspend fun pattern(topic: String, scenes: Int): PlotPattern? {
        onStep(1, 2)
        val query = query(topic) ?: return null
        // mehrere Szenen: engere Fenster, sonst verdeckt der Alltag dazwischen die eigentliche Begegnung
        val found = index.scenes(query, scenes.coerceAtLeast(1), if (scenes <= 1) batchChars else minOf(batchChars, SCENE_CHARS))
        if (found.isEmpty()) throw notFound(topic)
        val total = 1 + found.size + 1
        val steps = mutableListOf<List<PlotStep>>()
        found.forEachIndexed { i, scene ->
            onStep(i + 2, total)
            val material = scene.joinToString("\n") { it.text }.take(batchChars)
            val raw = llm.ask(WorldPrompts.sceneNotes(topic, material, language), WorldPrompts.NOTES_TOKENS, 0.3, onText) ?: return null
            WorldPrompts.parseSteps(raw, material).takeIf { it.isNotEmpty() }?.let { steps += it }
        }
        if (steps.isEmpty()) throw notFound(topic)
        onStep(total, total)
        var used = 0
        val shown = steps.takeWhile { s -> used += s.sumOf { it.text.length + 5 }; used <= batchChars || used == s.sumOf { it.text.length + 5 } }
        repeat(2) { attempt ->
            val raw = llm.ask(WorldPrompts.pattern(topic, shown, scenes <= 1, language), WorldPrompts.RESULT_TOKENS, 0.3 + 0.3 * attempt, onText) ?: return null
            WorldPrompts.parsePattern(raw, shown.flatten(), topic)?.let { return it }
        }
        throw LlmException(t("Das Plot-Muster war nicht lesbar. Bitte noch einmal versuchen.", "The plot pattern was not readable. Please try again."))
    }

    private companion object {
        const val SCENE_CHARS = 6000
        val RULE_WORDS = Regex(
            "(?i)(?<!\\p{L})(nur|niemals|nie|immer|jede[rsnm]?|alle|kein\\p{L}*|können|kann|muss|müssen|darf|dürfen|wenn|sobald|solange|schützt|tötet|verletzt|only|never|always|every|all|cannot|can't|must|if|unless|whenever|kills?|protects?|hurts?)(?!\\p{L})",
        )
    }
}
