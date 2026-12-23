package app.aichatmcp.core

import kotlinx.serialization.Serializable

/**
 * Kapitelplan einer gemeinsamen Geschichte ("Story-Modus"): Vor dem ersten Beitrag entwirft das Modell eine Grundlage (Ziel, Gegenspieler mit Motiv,
 * Konflikt, Ende) und je Kapitel 1 bis 3 Absätze. Der Nutzer kann alles ändern und einzelne Kapitel neu erzeugen lassen (wahlweise auch alle
 * folgenden). Beim Spielen ist ein Kapitel eine Szene: Der Erzähler sieht nur die Grundlage, das laufende und das nächste Kapitel, nicht den
 * ganzen Verlauf der Planung; so bleibt im Kontext Platz für die Szene selbst, und die Handlung hat eine Richtung.
 */
@Serializable
data class StoryChapter(
    val title: String,
    val text: String,
    /** Modell, das dieses Kapitel geplant hat (leer = vom Nutzer geschrieben oder unbekannt). */
    val model: String = "",
)

/** Antwort beim Planen unbrauchbar (kein Kapitel erkannt). */
class StoryPlanException(message: String) : LlmException(message)

object StoryPlanner {
    private fun g(s: Story, de: String, en: String) = if (s.german) de else en

    /** Index des laufenden Kapitels (0-basiert): ein Kapitel je Szene/Runde, gezählt an den Überleitungen des Erzählers. */
    fun current(s: Story): Int = s.transitions.coerceIn(0, (s.plan.size - 1).coerceAtLeast(0))

    /** Kann Kapitel [index] noch geändert werden? Gespielte Kapitel nicht; das laufende nur, solange darin noch nichts geschrieben ist. */
    fun editable(s: Story, index: Int): Boolean {
        if (s.finished || index !in s.plan.indices) return false
        val cur = current(s)
        if (index > cur) return true
        if (index < cur) return false
        val started = s.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }
        return !started
    }

    fun maxTokens(s: Story): Int = 360 + 230 * s.setup.rounds.coerceIn(1, 20)

    fun maxChapterTokens(): Int = 420

    private fun cast(s: Story): String = s.members.joinToString("\n") { "- ${it.name}: ${StoryPrompts.shorten(it.sheet.trim(), 400)}" }

    private fun author(s: Story): String = g(
        s,
        "Du bist ein erfahrener Autor und planst eine Geschichte auf Deutsch. Du planst stimmig: Jede Figur und jeder Gegner hat ein nachvollziehbares Ziel und Motiv, und jedes Kapitel folgt aus dem vorigen.",
        "You are an experienced author planning a story in ${s.setup.language}. You plan coherently: every character and every opponent has an understandable goal and motive, and every chapter follows from the one before.",
    )

    private const val PLAN_RULE_CHARS = 1500

    private fun rules(s: Story, query: String): String = WorldLogic.rulesFor(s.setup.world.rules, query, PLAN_RULE_CHARS).takeIf { it.isNotEmpty() }
        ?.let { g(s, "\n\nWELTREGELN (die Handlung verstößt nie dagegen und nutzt sie):\n", "\n\nWORLD RULES (the plot never breaks them and makes use of them):\n") + WorldLogic.ruleLines(it) }.orEmpty()

    /** Plot-Muster: welche Schritte in welchem Kapitel vorkommen müssen. [only]: nur dieses Kapitel (ab 0). */
    private fun patterns(s: Story, count: Int, only: Int = -1): String {
        val lines = (0 until count).filter { only < 0 || it == only }.mapNotNull { i ->
            WorldLogic.sceneLine(s.setup.world.patterns, i, count).takeIf { it.isNotEmpty() }?.let { g(s, "Kapitel ${i + 1} – ", "Chapter ${i + 1} – ") + it }
        }
        if (lines.isEmpty()) return ""
        return g(s, "\n\nPLOT-SCHRITTE (müssen im genannten Kapitel geschehen, in dieser Reihenfolge, mit eigenen Einzelheiten dieser Geschichte):\n",
            "\n\nPLOT STEPS (must happen in the chapter named, in this order, with details of this story's own):\n") + lines.joinToString("\n")
    }

    /** Der Auftrag für den ganzen Plan. */
    fun planMessages(s: Story): List<WireMessage> {
        val n = s.setup.rounds.coerceIn(1, 20)
        val outline = if (s.setup.outline.isNotBlank()) g(s, "\nGEWÜNSCHTER VERLAUF (einhalten): ", "\nREQUESTED STORY (keep to it): ") + s.setup.outline.trim() else ""
        val world = rules(s, s.setup.premise + " " + s.setup.outline) + patterns(s, n)
        val user = g(
            s,
            "AUSGANGSLAGE: ${s.setup.premise.trim()}$outline\n\nFIGUREN:\n${cast(s)}$world\n\n" +
                "Plane die Geschichte in genau $n Kapiteln. Lege zuerst die Grundlage fest, dann die Kapitel, die widerspruchsfrei zum Ende führen. " +
                "Gegner greifen nur aus einem Motiv an, das in der Grundlage steht; neue Gegner führst du dort ein. Verwende gewöhnliche Wörter, erfinde keine neuen Begriffe " +
                "(außer Namen), und bleib bei den Figuren oben. Erzähle sachlich im Präsens, was geschieht, wer was tut und warum.\n" +
                "Schreibe genau so, ohne Markdown:\nGRUNDLAGE:\nZiel: (was die Figuren erreichen wollen)\nGegenspieler: (wer oder was im Weg steht, was er will und warum)\n" +
                "Konflikt: (worum gestritten wird)\nEnde: (wie es ausgeht)\n" +
                (1..n).joinToString("\n") { "KAPITEL $it: (Titel)\n(1 bis 3 kurze Absätze: Ort, wer was tut, was am Ende des Kapitels anders ist)" },
            "PREMISE: ${s.setup.premise.trim()}$outline\n\nCHARACTERS:\n${cast(s)}$world\n\n" +
                "Plan the story in exactly $n chapters. First fix the foundation, then the chapters, which lead to the ending without contradiction. " +
                "Opponents only attack for a motive stated in the foundation; introduce any new opponent there. Use ordinary words, do not invent new terms " +
                "(except names), and stay with the characters above. State plainly in the present tense what happens, who does what and why.\n" +
                "Write exactly like this, without markdown:\nFOUNDATION:\nGoal: (what the characters want to achieve)\nOpponent: (who or what stands in the way, what they want and why)\n" +
                "Conflict: (what the struggle is about)\nEnding: (how it ends)\n" +
                (1..n).joinToString("\n") { "CHAPTER $it: (title)\n(1 to 3 short paragraphs: place, who does what, what has changed at the end of the chapter)" },
        )
        return listOf(WireMessage("system", author(s)), WireMessage("user", user))
    }

    private val CHAPTER_HEAD = Regex("""(?im)^\s*[#*_\s]*(?:kapitel|chapter)\s*(\d{1,2})\s*[*_]*\s*[:.\-–—)]?\s*[*_]*\s*(.*)$""")
    private val BASIS_HEAD = Regex("""(?im)^\s*[#*_\s]*(?:grundlage|foundation)\s*[*_]*\s*:?\s*[*_]*\s*$""")

    private fun cleanText(text: String): String = text.lines().map { it.trim().removePrefix("#").trim().replace("**", "") }
        .joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()

    private fun cleanTitle(t: String): String = t.replace(Regex("[*_#\"„“”]"), "").trim().trimEnd(':').trim()

    /** Liest Grundlage und Kapitel aus der Antwort; ohne erkanntes Kapitel ein Fehler. */
    fun parsePlan(raw: String, model: String = ""): Pair<String, List<StoryChapter>> {
        val text = raw.replace("\r", "")
        val heads = CHAPTER_HEAD.findAll(text).toList()
        if (heads.isEmpty()) throw StoryPlanException("Kein Kapitel im Plan erkannt")
        val basisPart = text.substring(0, heads.first().range.first)
        val basis = cleanText(BASIS_HEAD.find(basisPart)?.let { basisPart.substring(it.range.last + 1) } ?: basisPart)
        val chapters = heads.mapIndexed { i, m ->
            val end = if (i + 1 < heads.size) heads[i + 1].range.first else text.length
            var title = cleanTitle(m.groupValues[2])
            var body = cleanText(text.substring(m.range.last + 1, end))
            // Titel in der nächsten Zeile ("KAPITEL 1:\nDie Brücke\nText …")
            if (title.isEmpty()) {
                val first = body.lines().firstOrNull().orEmpty()
                if (first.length in 1..60 && !first.trimEnd().endsWith(".")) {
                    title = cleanTitle(first); body = body.lines().drop(1).joinToString("\n").trim()
                }
            }
            StoryChapter(title.ifEmpty { "${m.groupValues[1]}" }, body, model)
        }.filter { it.text.isNotBlank() }
        if (chapters.isEmpty()) throw StoryPlanException("Kein Kapitel im Plan erkannt")
        return basis to chapters
    }

    private fun planText(s: Story, skip: Int = -1): String = s.plan.mapIndexed { i, c ->
        if (i == skip) null else g(s, "KAPITEL ${i + 1}: ${c.title}\n${c.text.trim()}", "CHAPTER ${i + 1}: ${c.title}\n${c.text.trim()}")
    }.filterNotNull().joinToString("\n\n")

    /** Kapitel [index] neu schreiben: mit Grundlage und allen anderen Kapiteln als Rahmen, [hint] = Wunsch des Nutzers. */
    fun chapterMessages(s: Story, index: Int, hint: String): List<WireMessage> {
        val c = s.plan[index]
        val wish = if (hint.isNotBlank()) g(s, "\nWunsch des Lesers, unbedingt umsetzen: ${hint.trim()}", "\nReader's wish, be sure to carry it out: ${hint.trim()}") else ""
        val world = rules(s, c.title + " " + c.text + " " + hint) + patterns(s, s.plan.size, index)
        val before = s.plan.take(index)
        val after = s.plan.drop(index + 1)
        val user = g(
            s,
            "AUSGANGSLAGE: ${s.setup.premise.trim()}\n\nFIGUREN:\n${cast(s)}$world\n\nGRUNDLAGE:\n${s.basis.trim()}\n\n" +
                (if (before.isNotEmpty()) "BISHERIGE KAPITEL (fest):\n" + before.mapIndexed { i, b -> "KAPITEL ${i + 1}: ${b.title}\n${b.text.trim()}" }.joinToString("\n\n") + "\n\n" else "") +
                (if (after.isNotEmpty()) "SPÄTERE KAPITEL (vorläufig):\n" + after.mapIndexed { i, b -> "KAPITEL ${index + i + 2}: ${b.title}\n${b.text.trim()}" }.joinToString("\n\n") + "\n\n" else "") +
                "BISHERIGE FASSUNG VON KAPITEL ${index + 1}: ${c.title}\n${c.text.trim()}\n\n" +
                "Schreibe Kapitel ${index + 1} neu: 1 bis 3 kurze Absätze, sachlich im Präsens, schließt an das vorige Kapitel an und passt zur Grundlage.$wish " +
                "Keine neuen Begriffe außer Namen. Schreibe genau so:\nKAPITEL ${index + 1}: (Titel)\n(Text)",
            "PREMISE: ${s.setup.premise.trim()}\n\nCHARACTERS:\n${cast(s)}$world\n\nFOUNDATION:\n${s.basis.trim()}\n\n" +
                (if (before.isNotEmpty()) "EARLIER CHAPTERS (fixed):\n" + before.mapIndexed { i, b -> "CHAPTER ${i + 1}: ${b.title}\n${b.text.trim()}" }.joinToString("\n\n") + "\n\n" else "") +
                (if (after.isNotEmpty()) "LATER CHAPTERS (provisional):\n" + after.mapIndexed { i, b -> "CHAPTER ${index + i + 2}: ${b.title}\n${b.text.trim()}" }.joinToString("\n\n") + "\n\n" else "") +
                "PREVIOUS VERSION OF CHAPTER ${index + 1}: ${c.title}\n${c.text.trim()}\n\n" +
                "Rewrite chapter ${index + 1}: 1 to 3 short paragraphs, plainly in the present tense, following on from the previous chapter and fitting the foundation.$wish " +
                "No new terms except names. Write exactly like this:\nCHAPTER ${index + 1}: (title)\n(text)",
        )
        return listOf(WireMessage("system", author(s)), WireMessage("user", user))
    }

    /** Die Antwort auf [chapterMessages]: das erste erkannte Kapitel; ohne Überschrift gilt der ganze Text mit dem alten Titel. */
    fun parseChapter(raw: String, old: StoryChapter, model: String = ""): StoryChapter {
        val parsed = runCatching { parsePlan(raw, model).second.first() }.getOrNull()
        if (parsed != null) return parsed.copy(title = parsed.title.ifBlank { old.title })
        val text = cleanText(raw)
        if (text.length < 20) throw StoryPlanException("Kapitel nicht erkannt")
        return StoryChapter(old.title, text, model)
    }

    /** Übernimmt den neuen Plan: so viele Szenen/Runden wie Kapitel. */
    fun applyPlan(s: Story, basis: String, chapters: List<StoryChapter>): Story =
        s.copy(basis = basis, plan = chapters, setup = s.setup.copy(rounds = maxOf(chapters.size, s.roundsDone + 1)))

    fun replaceChapter(s: Story, index: Int, chapter: StoryChapter): Story =
        if (index !in s.plan.indices) s else s.copy(plan = s.plan.toMutableList().also { it[index] = chapter })

    /** Kapitel für den System-Prompt beim Spielen: das laufende ganz, das nächste gekürzt. */
    fun promptBlock(s: Story): String {
        if (s.plan.isEmpty()) return ""
        val cur = current(s)
        val now = s.plan[cur]
        val next = s.plan.getOrNull(cur + 1)
        return buildString {
            if (s.basis.isNotBlank()) append(g(s, "GRUNDLAGE:\n", "FOUNDATION:\n")).append(s.basis.trim()).append("\n\n")
            append(g(s, "LAUFENDES KAPITEL ${cur + 1} von ${s.plan.size}: ", "CURRENT CHAPTER ${cur + 1} of ${s.plan.size}: ")).append(now.title).append("\n").append(now.text.trim())
            if (next != null) append("\n").append(g(s, "DANACH Kapitel ${cur + 2}: ", "AFTER THAT chapter ${cur + 2}: ")).append(next.title).append(": ").append(StoryPrompts.shorten(next.text.trim().replace(Regex("\\s+"), " "), 300))
            else append("\n").append(g(s, "Das ist das letzte Kapitel.", "This is the last chapter."))
        }
    }

    /** Die Schritte eines Kapitels: seine Sätze (ohne die Schlussformel "Am Ende des Kapitels …" am Anfang). */
    fun beats(c: StoryChapter): List<String> = c.text.replace(Regex("\\s+"), " ").trim()
        .split(Regex("(?<=[.!?…])[“”\"»«]?\\s+(?=[\\p{Lu}„“\"»«])")).map { it.trim() }.filter { it.length >= 12 }
        .map { it.replace(Regex("^(?:Am Ende des Kapitels|At the end of the chapter)\\s*[:,]?\\s*(?:ist klar:?\\s*)?", RegexOption.IGNORE_CASE), "").trim() }.filter { it.isNotEmpty() }

    /** Der Schritt des laufenden Kapitels, der beim nächsten Figurenbeitrag dran ist (gleichmäßig über die Beiträge der Szene verteilt); null ohne Plan. */
    fun nextBeat(s: Story): String? {
        if (s.plan.isEmpty()) return null
        val beats = beats(s.plan[current(s)])
        if (beats.isEmpty()) return null
        val done = StoryDirector.linesThisRound(s).size
        val max = StoryDirector.maxSceneLines(s).coerceAtLeast(1)
        return beats[(done * beats.size / max).coerceIn(0, beats.size - 1)]
    }

    /** Der Plan als Markdown, mit einer Marke beim laufenden Kapitel. */
    fun markdown(s: Story): String = buildString {
        append("# ").append(s.title).append(g(s, " – Plan", " – plan")).append("\n\n")
        if (s.basis.isNotBlank()) append(g(s, "## Grundlage\n\n", "## Foundation\n\n")).append(s.basis.trim()).append("\n\n")
        val cur = if (s.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }) current(s) else -1
        s.plan.forEachIndexed { i, c ->
            append("## ").append(g(s, "Kapitel", "Chapter")).append(" ").append(i + 1).append(": ").append(c.title)
            if (i == cur && !s.finished) append(g(s, " ◀ hier", " ◀ here"))
            append("\n\n").append(c.text.trim()).append("\n\n")
            if (c.model.isNotBlank()) append("*").append(g(s, "Geplant von ", "Planned by ")).append(c.model).append("*\n\n")
        }
    }.trimEnd() + "\n"
}
