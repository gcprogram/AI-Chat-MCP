package app.aichatmcp.core

import kotlinx.serialization.Serializable
import java.io.File

/**
 * "Gemeinsame Geschichte": mehrere Companions schreiben abwechselnd an einer Geschichte, optional mit einem Erzähler, der Szenen eröffnet,
 * überleitet, die Figuren auf der Spur hält und als Regisseur bestimmt, wer als Nächstes handelt.
 *
 * Alles hier ist reine Logik (Sprecherwahl [StoryDirector], Prompts [StoryPrompts], Zusammenfassung, Export); der Ablauf mit dem Modell steht in
 * [StoryEngine]. Wichtig für das Modell auf dem Handy (4096 Token, Prompt ~10 Token/s): **alle Aufrufe teilen denselben Prompt-Anfang** (ein
 * System-Prompt für alle Figuren, danach Zusammenfassung und Verlauf, der nur hinten wächst); nur die Aufgabe am Ende wechselt. So bleibt der
 * KV-Cache über die Sprecherwechsel gültig, und nur nach einer Zusammenfassung muss das Modell den Prompt neu lesen.
 */

@Serializable
enum class NarratorMode { NONE, OMNISCIENT, FIRST_PERSON }

@Serializable
enum class StoryLength { SHORT, MEDIUM }

@Serializable
enum class EntryKind {
    /** Text des Erzählers. */
    NARRATION,

    /** Beitrag einer Figur. */
    LINE,

    /** Eigene Zeile des Nutzers (unter seinem Namen). */
    USER,

    /** Regieanweisung des Erzählers an eine Figur ([StoryEntry.target]); in der fertigen Fassung ausblendbar, nie im Verlauf des Prompts. */
    DIRECTION,

    /** Regieanweisung des Nutzers: geht in die nächste Aufgabe (an den Erzähler oder die nächste Figur), nie in den Verlauf. */
    USER_DIRECTION,
}

/** Eine Figur der Geschichte: ein Companion mit einem kurzen Figurenblatt (vom Nutzer änderbar) und der Wahl, ob er Gedanken zeigt. */
@Serializable
data class StoryMember(
    val personaId: String,
    val name: String,
    val sheet: String = "",
    /** true: innere Gedanken dürfen im Text stehen (allwissend); false: nur Handlung, Mimik und wörtliche Rede verraten, was in der Figur vorgeht. */
    val thoughts: Boolean = false,
)

@Serializable
data class StoryEntry(
    val kind: EntryKind,
    /** Kennung des Companions bei [EntryKind.LINE]; leer beim Erzähler und beim Nutzer. */
    val speaker: String = "",
    val text: String,
    /** Bei [EntryKind.DIRECTION]: an welche Figur (Kennung). */
    val target: String = "",
    /** Erzählung, die eine Szene (Runde) abschließt und die nächste beginnt; zählt beim Neuberechnen der Runden. */
    val boundary: Boolean = false,
    /** Modell, das den Text geschrieben hat (leer beim Nutzer); zum Vergleichen der Ergebnisse verschiedener Modelle. */
    val model: String = "",
    /** Der Text vor der Korrektur ([StoryProof]); leer = nicht geändert. */
    val original: String = "",
    /** Schon Korrektur gelesen (auch ohne Änderung). */
    val proofed: Boolean = false,
)

@Serializable
data class StorySetup(
    /** Thema oder Ausgangslage (Pflicht). */
    val premise: String,
    /** Geplanter Verlauf (optional): daran hält sich der Erzähler und lenkt die Figuren dorthin zurück. */
    val outline: String = "",
    val narrator: NarratorMode = NarratorMode.OMNISCIENT,
    /** Bei [NarratorMode.FIRST_PERSON]: welcher Companion erzählt ("ich"). */
    val narratorMember: String = "",
    /**
     * Der Erzähler führt Regie (eigener kurzer Aufruf vor jedem Beitrag): Er wählt frei, wer als Nächstes handelt, lässt Figuren aus, die gerade
     * nicht in der Szene sind, und beendet die Szene, wenn sie ihr Ziel erreicht hat (dann folgt seine Überleitung). Eine Runde ist dann eine Szene.
     * Ohne Regie: reihum (jede Figur einmal je Runde, Angesprochene zuerst), der Erzähler nach jeder Runde.
     */
    val orchestrate: Boolean = true,
    /** Vor jedem Figurenbeitrag gibt der Erzähler eine Regieanweisung (eigener Aufruf). */
    val directions: Boolean = false,
    /** Runden bis zum Schluss (eine Runde = jede Figur einmal). */
    val rounds: Int = 6,
    val length: StoryLength = StoryLength.SHORT,
    val language: String = "Deutsch",
    val userName: String = "",
    /** Story-Modus: vor dem ersten Beitrag einen Kapitelplan erstellen ([StoryPlanner]); ein Kapitel = eine Szene, [rounds] = Zahl der Kapitel. Nur mit Erzähler. */
    val planned: Boolean = false,
    /** Weltregeln und Plot-Muster (Kopie aus einer [PlotWorld]). */
    val world: WorldUse = WorldUse(),
)

@Serializable
data class Story(
    val id: String,
    val title: String,
    val created: Long = 0,
    val setup: StorySetup,
    val members: List<StoryMember>,
    val entries: List<StoryEntry> = emptyList(),
    /** Zusammenfassung von allem vor [summarized] ("BISHER"). */
    val summary: String = "",
    /** Anzahl der Einträge (Index in [entries]), die in [summary] stecken und nicht mehr im Verlauf des Prompts stehen. */
    val summarized: Int = 0,
    val roundsDone: Int = 0,
    /** Index in [entries], ab dem die Beiträge der laufenden Runde zählen. */
    val roundStart: Int = 0,
    /** Für wie viele abgeschlossene Runden der Erzähler schon übergeleitet hat. */
    val transitions: Int = 0,
    /** Wer als Nächstes dran ist (vom Erzähler gewählt oder vom Nutzer festgelegt); leer = noch offen. */
    val nextSpeaker: String = "",
    val finished: Boolean = false,
    /** Story-Modus: Grundlage des Plans (Ziel, Gegenspieler mit Motiv, Konflikt, Ende). */
    val basis: String = "",
    /** Story-Modus: die Kapitel; das laufende ist [StoryPlanner.current]. */
    val plan: List<StoryChapter> = emptyList(),
) {
    /** Mit Kapitelplan (braucht einen Erzähler, der die Kapitel eröffnet). */
    val planned: Boolean get() = setup.planned && hasNarrator

    /** Die Modelle, die an der Geschichte geschrieben haben (Plan und Text), in der Reihenfolge ihres ersten Auftretens. */
    fun authors(): List<String> = (plan.map { it.model } + entries.map { it.model }).filter { it.isNotBlank() }.distinct()

    val german: Boolean get() = setup.language.trim().lowercase() in setOf("deutsch", "german", "de", "de-de")
    val hasNarrator: Boolean get() = setup.narrator != NarratorMode.NONE

    /** Der Erzähler führt Regie: freie Wahl des nächsten Sprechers, Runde = Szene. */
    val directed: Boolean get() = hasNarrator && setup.orchestrate
    fun member(id: String): StoryMember? = members.firstOrNull { it.personaId == id }

    /** Name eines Sprechers für Anzeige und Prompt. */
    fun label(e: StoryEntry): String = when (e.kind) {
        EntryKind.NARRATION, EntryKind.DIRECTION -> narratorLabel()
        EntryKind.LINE -> member(e.speaker)?.name ?: e.speaker
        EntryKind.USER, EntryKind.USER_DIRECTION -> setup.userName.ifBlank { if (german) "Nutzer" else "User" }
    }

    fun narratorLabel(): String = if (german) "Erzähler" else "Narrator"

    /** Der Companion, der bei [NarratorMode.FIRST_PERSON] erzählt. */
    val firstPersonNarrator: StoryMember? get() = if (setup.narrator == NarratorMode.FIRST_PERSON) member(setup.narratorMember) else null
}

/** Was als Nächstes geschieht. */
sealed interface StoryTurn {
    enum class Phase { OPENING, TRANSITION, DIRECTED, CLOSING }

    data class Narrate(val phase: Phase) : StoryTurn
    data class Choose(val candidates: List<String>) : StoryTurn
    data class Direct(val member: String) : StoryTurn
    data class Speak(val member: String) : StoryTurn
    data class Summarize(val until: Int) : StoryTurn

    /** Story-Modus: den Kapitelplan erstellen (vor dem ersten Beitrag). */
    data object Plan : StoryTurn
    data object Done : StoryTurn
}

/** Grobe Rechnung mit Token: Kontext, Zeichen je Token (kalibriert am Server), Antwortlängen. */
data class StoryBudget(val contextTokens: Int, val charsPerToken: Double = 3.0) {
    fun estimate(text: String): Int = (text.length / charsPerToken).toInt() + 4

    /** Länge eines Figurenblatts im Prompt: kleine Kontexte bekommen nur das Wesentliche, große die ausführliche Beschreibung. */
    fun sheetChars(): Int = when {
        contextTokens <= 4096 -> 260
        contextTokens <= 8192 -> 500
        contextTokens <= 16384 -> 900
        else -> 1500
    }
}

object StoryDirector {
    const val END_MARK_DE = "[ENDE]"
    const val END_MARK_EN = "[END]"

    /** Höchstens so viele Verlaufseinträge ohne Zusammenfassung, auch wenn der Kontext mehr fasst (die Aufgabe am Ende soll das Modell noch sehen). */
    const val MAX_UNSUMMARIZED = 40

    /** Diese neuesten Einträge bleiben beim Zusammenfassen immer im Wortlaut stehen. */
    const val KEEP_RECENT = 4

    /** Kennung für "der Erzähler ist dran" in [Story.nextSpeaker] (Szene beenden und überleiten). */
    const val NARRATOR_ID = "#narrator"

    /** Höchstens so viele Beiträge je Szene, wenn der Erzähler Regie führt; danach leitet er auf jeden Fall über (gegen endlose Szenen). */
    fun maxSceneLines(s: Story): Int = if (s.planned) maxOf(6, s.members.size * 2) // 3 je Figur: Figuren traten auf der Stelle (qwen3-4b)
    else maxOf(4, s.members.size * 2) // Qwen3.5 9B beendete Szenen nie selbst, 3 je Figur war zu lang

    /** Einträge, die das Modell im Verlauf sieht (Regie steht nie darin, sie geht nur in die Aufgabe). */
    fun visible(e: StoryEntry): Boolean = e.kind == EntryKind.NARRATION || e.kind == EntryKind.LINE || e.kind == EntryKind.USER

    fun linesThisRound(s: Story): List<StoryEntry> = s.entries.drop(s.roundStart).filter { it.kind == EntryKind.LINE }

    /** Die Kennung der Figur, die zuletzt einen Beitrag geschrieben hat. */
    fun lastSpeaker(s: Story): String = s.entries.lastOrNull { it.kind == EntryKind.LINE }?.speaker.orEmpty()

    /** Regie des Nutzers seit dem letzten Text (Erzähler, Figur, eigene Zeile): geht in die nächste Aufgabe. */
    fun pendingUserDirections(s: Story): List<String> =
        s.entries.takeLastWhile { it.kind == EntryKind.USER_DIRECTION || it.kind == EntryKind.DIRECTION }.filter { it.kind == EntryKind.USER_DIRECTION }.map { it.text }

    /** Die Regie des Erzählers für [member], wenn sie nach dem letzten Beitrag gegeben wurde. */
    fun pendingDirection(s: Story, member: String): String? =
        s.entries.takeLastWhile { it.kind == EntryKind.DIRECTION || it.kind == EntryKind.USER_DIRECTION }.lastOrNull { it.kind == EntryKind.DIRECTION && it.target == member }?.text

    /**
     * Wer kommt als Nächstes in Frage: niemand zweimal hintereinander; wenn in der laufenden Runde nur noch so viele Beiträge übrig sind, wie Figuren
     * noch nicht dran waren, nur diese (so ist jede Figur in jeder Runde einmal dabei, auch wenn der Erzähler wählt).
     */
    fun candidates(s: Story): List<String> {
        val ids = s.members.map { it.personaId }
        // Regie des Erzählers: alle Figuren (er lässt aus, wer nicht in der Szene ist), nach mindestens einem Beitrag auch er selbst (Szene beenden)
        if (s.directed) return ids + (if (linesThisRound(s).isNotEmpty()) listOf(NARRATOR_ID) else emptyList())
        if (ids.size <= 1) return ids
        val last = lastSpeaker(s)
        val base = ids.filter { it != last }
        val spoken = linesThisRound(s).map { it.speaker }.toSet()
        val silent = ids.filter { it !in spoken }
        val remaining = ids.size - linesThisRound(s).size
        if (silent.isNotEmpty() && silent.size >= remaining) return silent.filter { it != last }.ifEmpty { silent }
        return base
    }

    /**
     * Wahl ohne Modell: wer im letzten Text beim Namen genannt wird, sonst wer am längsten nicht dran war (bei Gleichstand in der Reihenfolge der
     * Figuren).
     */
    fun fallbackPick(s: Story, pool: List<String>): String {
        if (pool.isEmpty()) return ""
        val lastText = s.entries.lastOrNull { visible(it) }
        if (lastText != null) {
            val named = pool.filter { id -> id != lastText.speaker && s.member(id)?.name?.let { mentions(lastText.text, it) } == true }
            if (named.isNotEmpty()) return named.first()
        }
        fun lastIndex(id: String) = s.entries.indexOfLast { it.kind == EntryKind.LINE && it.speaker == id }
        return pool.minWith(compareBy<String> { lastIndex(it) }.thenBy { id -> s.members.indexOfFirst { it.personaId == id } })
    }

    /** Kommt der Vorname als ganzes Wort im Text vor? */
    fun mentions(text: String, name: String): Boolean {
        val first = name.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        if (first.length < 2) return false
        return Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(first) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    /** Die Antwort des Erzählers auf "Wer handelt als Nächstes?": ein Name aus [pool], sonst null. */
    fun parseChoice(answer: String, s: Story, pool: List<String>): String? {
        val clean = answer.replace(Regex("[*_\"„“”»«'`.:!]"), " ").trim()
        if (clean.isEmpty()) return null
        // zuerst der ganze Name, dann der Vorname; bei mehreren Treffern der früheste im Text
        val hits = pool.mapNotNull { id ->
            val name = (if (id == NARRATOR_ID) s.narratorLabel() else s.member(id)?.name) ?: return@mapNotNull null
            val full = Regex("(?<![\\p{L}])" + Regex.escape(name.trim()) + "(?![\\p{L}])", RegexOption.IGNORE_CASE).find(clean)?.range?.first
            val first = name.trim().split(Regex("\\s+")).first()
            val part = if (first.length >= 2) Regex("(?<![\\p{L}])" + Regex.escape(first) + "(?![\\p{L}])", RegexOption.IGNORE_CASE).find(clean)?.range?.first else null
            (full ?: part)?.let { id to it }
        }
        return hits.minByOrNull { it.second }?.first
    }

    /** Ist eine Zusammenfassung fällig, und bis zu welchem Eintrag (Index in [Story.entries], exklusiv)? null = nicht fällig. */
    fun summaryUntil(s: Story, budget: StoryBudget, replyTokens: Int): Int? {
        val open = (s.summarized until s.entries.size).filter { visible(s.entries[it]) }
        if (open.size <= KEEP_RECENT) return null
        val prompt = StoryPrompts.messages(s, budget, StoryPrompts.speakTask(s, s.members.first().personaId))
        val used = prompt.sumOf { budget.estimate(it.content) } + replyTokens
        val tooLong = used > budget.contextTokens * 0.85
        if (!tooLong && open.size <= MAX_UNSUMMARIZED) return null
        // die ältere Hälfte zusammenfassen, mindestens die neuesten KEEP_RECENT bleiben im Wortlaut
        val keep = maxOf(KEEP_RECENT, open.size / 2)
        return open[open.size - keep] // erster Eintrag, der stehen bleibt
    }

    /** Abschluss einer Szene/Runde: Schluss, wenn damit alle Runden erreicht sind, sonst Überleitung. */
    fun sceneEndPhase(s: Story): StoryTurn.Phase {
        val completed = if (s.roundsDone > s.transitions) s.roundsDone else s.roundsDone + 1
        return if (completed >= s.setup.rounds) StoryTurn.Phase.CLOSING else StoryTurn.Phase.TRANSITION
    }

    /** Was als Nächstes geschieht (ohne Modell). */
    fun next(s: Story, budget: StoryBudget): StoryTurn {
        if (s.finished || s.members.isEmpty()) return StoryTurn.Done
        if (s.planned && s.plan.isEmpty()) return StoryTurn.Plan
        summaryUntil(s, budget, StoryPrompts.maxTokens(s, StoryTurn.Narrate(StoryTurn.Phase.TRANSITION)))?.let { return StoryTurn.Summarize(it) }
        val anyText = s.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }
        if (s.hasNarrator) {
            if (!anyText) return StoryTurn.Narrate(StoryTurn.Phase.OPENING)
            if (pendingUserDirections(s).isNotEmpty() && s.nextSpeaker.isEmpty()) return StoryTurn.Narrate(StoryTurn.Phase.DIRECTED)
            if (s.roundsDone > s.transitions) return StoryTurn.Narrate(sceneEndPhase(s))
            if (s.directed && (s.nextSpeaker == NARRATOR_ID || linesThisRound(s).size >= maxSceneLines(s))) return StoryTurn.Narrate(sceneEndPhase(s))
        } else if (s.roundsDone >= s.setup.rounds) {
            return StoryTurn.Done
        }
        val chosen = s.nextSpeaker.takeIf { s.member(it) != null } ?: run {
            val pool = candidates(s)
            when {
                pool.size == 1 -> pool.first()
                s.hasNarrator && s.setup.orchestrate -> return StoryTurn.Choose(pool)
                else -> fallbackPick(s, pool)
            }
        }
        if (s.hasNarrator && s.setup.directions && pendingDirection(s, chosen) == null) return StoryTurn.Direct(chosen)
        return StoryTurn.Speak(chosen)
    }

    /** Übernimmt die Antwort des Modells für [turn] in die Geschichte; [model] steht als Verfasser am neuen Eintrag. */
    fun apply(s: Story, turn: StoryTurn, raw: String, model: String = ""): Story = when (turn) {
        is StoryTurn.Narrate -> {
            val (text, ended) = cleanReply(raw, s, null)
            val entries = if (text.isNotBlank()) s.entries + StoryEntry(EntryKind.NARRATION, text = text, model = model) else s.entries
            val boundary = turn.phase == StoryTurn.Phase.TRANSITION || turn.phase == StoryTurn.Phase.CLOSING
            // unter Regie ist die Szene erst mit der Überleitung abgeschlossen (die Runde wird hier gezählt, sonst schon beim letzten Beitrag)
            val count = boundary && s.roundsDone <= s.transitions
            val rounds = if (count) s.roundsDone + 1 else s.roundsDone
            val marked = if (boundary && text.isNotBlank()) entries.dropLast(1) + entries.last().copy(boundary = true) else entries
            s.copy(
                entries = marked,
                roundsDone = rounds,
                roundStart = if (count) marked.size else s.roundStart,
                transitions = if (boundary) rounds else s.transitions,
                nextSpeaker = if (s.nextSpeaker == NARRATOR_ID) "" else s.nextSpeaker,
                finished = turn.phase == StoryTurn.Phase.CLOSING || (ended && turn.phase != StoryTurn.Phase.OPENING),
            )
        }
        is StoryTurn.Choose -> s.copy(
            nextSpeaker = parseChoice(raw, s, turn.candidates)
                ?: fallbackPick(s, turn.candidates.filter { it != NARRATOR_ID && it != lastSpeaker(s) }.ifEmpty { turn.candidates.filter { it != NARRATOR_ID } }),
        )
        is StoryTurn.Direct -> {
            val text = cleanDirection(raw, s, turn.member)
            s.copy(nextSpeaker = turn.member, entries = s.entries + StoryEntry(EntryKind.DIRECTION, text = text.ifBlank { "…" }, target = turn.member, model = model))
        }
        is StoryTurn.Speak -> {
            val (text, _) = cleanReply(raw, s, turn.member)
            addLine(s, turn.member, text.ifBlank { "…" }, model)
        }
        is StoryTurn.Summarize -> s.copy(summary = cleanSummary(raw).ifBlank { s.summary }, summarized = turn.until)
        StoryTurn.Plan -> StoryPlanner.parsePlan(raw, model).let { (basis, chapters) -> StoryPlanner.applyPlan(s, basis, chapters) }
        StoryTurn.Done -> s.copy(finished = true)
    }

    /** Ein Beitrag einer Figur; schließt die Runde ab, wenn jede Figur dran war (Zähler für den Erzähler und das Ende). */
    fun addLine(s: Story, member: String, text: String, model: String = ""): Story {
        val withLine = s.copy(entries = s.entries + StoryEntry(EntryKind.LINE, speaker = member, text = text, model = model), nextSpeaker = "")
        if (s.directed) return withLine // unter Regie endet die Runde mit der Überleitung des Erzählers
        val spoken = linesThisRound(withLine).map { it.speaker }.toSet()
        return if (spoken.size >= s.members.size) withLine.copy(roundsDone = s.roundsDone + 1, roundStart = withLine.entries.size) else withLine
    }

    /** Die Geschichte fortsetzen, wenn sie fertig ist oder die Runden aufgebraucht sind: [more] Runden dazu, [idea] als Regie für den Erzähler. */
    fun continueWith(s: Story, idea: String, more: Int): Story {
        val base = maxOf(s.setup.rounds, s.roundsDone)
        val entries = if (idea.isNotBlank()) s.entries + StoryEntry(EntryKind.USER_DIRECTION, text = idea.trim()) else s.entries
        return s.copy(setup = s.setup.copy(rounds = base + more.coerceAtLeast(1)), finished = false, entries = entries, transitions = minOf(s.transitions, s.roundsDone))
    }

    /** Einen Eintrag löschen (nur solche, die noch nicht zusammengefasst sind); Rundenzähler werden aus dem Verlauf neu bestimmt. */
    fun removeEntry(s: Story, index: Int): Story {
        if (index < s.summarized || index !in s.entries.indices) return s
        val kept = s.entries.filterIndexed { i, _ -> i != index }
        return recount(s.copy(entries = kept, finished = false, nextSpeaker = ""))
    }

    /** Rundenzähler aus dem Verlauf (nach dem Löschen). Zusammengefasste Runden bleiben gezählt. */
    fun recount(s: Story): Story {
        if (s.directed) {
            val last = s.entries.indexOfLast { it.boundary }
            val rounds = s.entries.count { it.boundary }
            return s.copy(roundsDone = rounds, roundStart = last + 1, transitions = rounds)
        }
        var rounds = 0
        var start = 0
        val spoken = mutableSetOf<String>()
        s.entries.forEachIndexed { i, e ->
            if (e.kind == EntryKind.LINE) {
                spoken += e.speaker
                if (spoken.size >= s.members.size) { rounds++; start = i + 1; spoken.clear() }
            }
        }
        return s.copy(roundsDone = rounds, roundStart = start, transitions = minOf(s.transitions, rounds))
    }

    /** Kurzform des Endezeichens, das der Erzähler setzen soll. */
    fun endMark(s: Story) = if (s.german) END_MARK_DE else END_MARK_EN

    private val END_RE = Regex("""\[\s*(?:ENDE|END|THE END|FIN)\s*]""", RegexOption.IGNORE_CASE)

    /**
     * Bereinigt eine Antwort: Namenspräfix ("Haruka:", "Erzähler:") vorn weg, ab einer Zeile, die mit dem Namen einer anderen Figur beginnt,
     * abgeschnitten (das Modell schreibt sonst für alle weiter), Endezeichen entfernt. [speaker] = Kennung der Figur, null = Erzähler.
     * Liefert (Text, Endezeichen gefunden).
     */
    fun cleanReply(raw: String, s: Story, speaker: String?): Pair<String, Boolean> {
        var text = raw.replace("\r", "").trim()
        val ownLabel = if (speaker == null) s.narratorLabel() else s.member(speaker)?.name.orEmpty()
        val otherLabels = (s.members.filter { it.personaId != speaker }.map { it.name } + s.label(StoryEntry(EntryKind.USER, text = "")) +
            (if (speaker != null) listOf(s.narratorLabel()) else emptyList()) + listOf("Erzähler", "Narrator", "AUFGABE", "TASK", "VERLAUF", "STORY SO FAR")).filter { it.isNotBlank() }
        // eigenes Präfix vorn (auch fett oder in Klammern)
        if (ownLabel.isNotBlank()) text = text.replace(Regex("^[*_\\[(]*" + Regex.escape(ownLabel) + "[*_\\])]*\\s*:[*_]*\\s*", RegexOption.IGNORE_CASE), "")
        // Zeile einer anderen Figur: ab dort abschneiden
        val lines = text.lines()
        val cut = lines.indexOfFirst { line ->
            otherLabels.any { l -> Regex("^\\s*[*_\\[(]*" + Regex.escape(l) + "[*_\\])]*\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(line) }
        }
        if (cut == 0) text = "" else if (cut > 0) text = lines.take(cut).joinToString("\n")
        val ended = END_RE.containsMatchIn(text)
        text = text.replace(END_RE, "").replace(Regex("[ \t]+\n"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()
        if (s.german) text = germanQuotes(text)
        return dropFragment(text) to ended
    }

    /** Endet der Text mitten im Satz (Token-Grenze erreicht), wird bis zum letzten Satzende gekürzt; ohne ein solches bleibt er stehen. */
    fun dropFragment(text: String): String {
        val t = text.trimEnd()
        if (t.isEmpty() || t.last() in ".!?…“”\"»«*)’'") return t
        val end = Regex("[.!?…][“”\"»«*)’']*(?=\\s)").findAll(t).lastOrNull() ?: return t
        val kept = t.substring(0, end.range.last + 1)
        return if (kept.length >= 10) kept else t
    }

    /** „…" → „…“: Modelle öffnen deutsch und schließen mit dem geraden Zeichen (gesehen bei Qwen3.5 9B). */
    fun germanQuotes(text: String): String = text.replace(Regex("„([^„“\"\n]*)\""), "„$1“")

    /** Eine Regieanweisung: eine Zeile, ohne Präfix wie "Regie:". */
    fun cleanDirection(raw: String, s: Story, member: String): String {
        val name = s.member(member)?.name.orEmpty()
        val first = raw.replace("\r", "").lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return first.replace(Regex("^[*_]*(?:Regie(?:anweisung)?|Direction|Anweisung|${Regex.escape(s.narratorLabel())})(?:\\s+(?:an|für|for|to)\\s+${Regex.escape(name)})?[*_]*\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            .trim().take(400)
    }

    fun cleanSummary(raw: String): String = raw.replace("\r", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString(" ") { it.removePrefix("BISHER:").removePrefix("SO FAR:").trim() }.trim()
}

object StoryPrompts {
    private fun g(s: Story, de: String, en: String) = if (s.german) de else en

    fun maxTokens(s: Story, turn: StoryTurn): Int {
        val medium = s.setup.length == StoryLength.MEDIUM
        return when (turn) {
            is StoryTurn.Narrate -> if (medium) 420 else 240
            is StoryTurn.Speak -> if (medium) 360 else 180
            is StoryTurn.Choose -> 24
            is StoryTurn.Direct -> 80
            is StoryTurn.Summarize -> 320
            StoryTurn.Plan -> StoryPlanner.maxTokens(s)
            StoryTurn.Done -> 0
        }
    }

    /** Figurenblatt aus dem Companion: Beschreibung und Wesen, aus der Du-Form ("Du bist …") in die dritte Person, gekürzt. */
    fun sheetOf(p: Persona, userName: String, maxChars: Int = 500): String {
        val name = p.name.trim()
        fun third(text: String): String = p.fill(text, userName).trim()
            .replace(Regex("^(?:Du bist|Du heißt)\\s+" + Regex.escape(name) + "\\s*[,.]?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^You are\\s+" + Regex.escape(name) + "\\s*[,.]?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^Du bist\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^You are\\s+", RegexOption.IGNORE_CASE), "")
        val parts = listOf(third(p.description), third(p.personality)).filter { it.isNotBlank() }
        val text = parts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        return shorten(text, maxChars)
    }

    /** Kürzt an einem Satzende, wenn möglich. */
    fun shorten(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.take(max)
        val end = cut.lastIndexOfAny(charArrayOf('.', '!', '?'))
        return if (end > max / 2) cut.take(end + 1) else cut.trimEnd() + " …"
    }

    private fun perspective(s: Story, m: StoryMember): String =
        if (s.firstPersonNarrator?.personaId == m.personaId) g(s, "Ich-Form, Vergangenheit", "first person, past tense") else g(s, "dritte Person, Vergangenheit", "third person, past tense")

    /** Weltregeln für den System-Prompt: passend zum laufenden Kapitel (ohne Plan zur Ausgangslage), damit sie sich nur beim Kapitelwechsel ändern (KV-Cache). */
    private fun systemRules(s: Story, budget: StoryBudget): List<WorldRule> {
        val query = s.plan.getOrNull(StoryPlanner.current(s))?.let { it.title + " " + it.text } ?: (s.setup.premise + " " + s.setup.outline)
        return WorldLogic.rulesFor(s.setup.world.rules, query, WorldLogic.ruleChars(budget.contextTokens))
    }

    /**
     * Was die Ablage zum nächsten Beitrag beisteuert: frühere Stellen, die nur noch in der Zusammenfassung stecken, und Weltregeln, für die im System-Prompt kein Platz
     * war, soweit sie zu den letzten Einträgen passen. Steht hinter dem Verlauf, damit der gemeinsame Prompt-Anfang gleich bleibt.
     */
    fun recall(s: Story, budget: StoryBudget): String {
        val recent = s.entries.drop(s.summarized).filter { StoryDirector.visible(it) || it.kind == EntryKind.USER_DIRECTION }.takeLast(2).joinToString(" ") { it.text }
        if (recent.isBlank()) return ""
        val small = budget.contextTokens <= 4096
        val shown = if (s.setup.world.rules.isEmpty()) emptyList() else systemRules(s, budget)
        val hidden = s.setup.world.rules.filter { it !in shown }
        val rules = if (hidden.isEmpty()) emptyList() else {
            val index = TextIndex(hidden.mapIndexed { i, r -> Passage(i, "", r.text) })
            index.material(recent, if (small) 250 else 700).map { hidden[it.index] }
        }
        val old = s.entries.take(s.summarized).filter { StoryDirector.visible(it) }.map { s.label(it) to it.text.replace(Regex("\\s+"), " ").trim() }
        val passages = Recall.passages(old, recent, if (small) 350 else 1200)
        return buildString {
            if (passages.isNotEmpty()) append(g(s, "ERINNERUNG (schon geschehen, nicht wiederholen):\n", "MEMORY (already happened, do not repeat):\n")).append(passages.joinToString("") { "- ${it.source}: ${it.text}\n" })
            if (rules.isNotEmpty()) append(g(s, "HIER ZÄHLEN AUCH DIE WELTREGELN:\n", "THESE WORLD RULES ALSO MATTER HERE:\n")).append(WorldLogic.ruleLines(rules)).append("\n")
        }
    }

    /** Die Szene, die der Erzähler jetzt spielt (ab 0). */
    private fun scene(s: Story): Int = if (s.hasNarrator) s.transitions else s.roundsDone

    /** Plot-Schritte für den Erzähler, wenn Szene [scene] beginnt; mit Kapitelplan stehen sie schon im Plan. */
    private fun narratorSteps(s: Story, scene: Int): String {
        if (s.plan.isNotEmpty()) return ""
        val steps = WorldLogic.stepsFor(s.setup.world.patterns, scene, s.setup.rounds)
        if (steps.isEmpty()) return ""
        val first = steps.joinToString(" ") { (_, l) -> l.first().text.trim().trimEnd('.') + "." }
        return g(s, " In dieser Szene laufen diese Plot-Schritte ab, mit eigenen Einzelheiten: ${WorldLogic.sceneLine(s.setup.world.patterns, scene, s.setup.rounds)}. Beginne mit dem ersten ($first) und nimm die späteren nicht vorweg.",
            " In this scene these plot steps happen, with details of your own: ${WorldLogic.sceneLine(s.setup.world.patterns, scene, s.setup.rounds)}. Begin with the first ($first) and do not anticipate the later ones.")
    }

    /** Der Plot-Schritt für den nächsten Figurenbeitrag. */
    private fun speakerStep(s: Story): String {
        if (s.plan.isNotEmpty()) return ""
        val max = if (s.directed) StoryDirector.maxSceneLines(s) else s.members.size
        val steps = WorldLogic.stepsFor(s.setup.world.patterns, scene(s), s.setup.rounds).mapNotNull { (_, l) -> WorldLogic.stepNow(l, StoryDirector.linesThisRound(s).size, max) }
        if (steps.isEmpty()) return ""
        val text = steps.joinToString(" ") { it.text.trim().trimEnd('.') + "." }
        return g(s, " Plot-Schritt: „$text“ Ist er im Verlauf noch nicht geschehen, lass ihn in diesem Beitrag geschehen; sonst zeig die Reaktion darauf. Nimm nichts Späteres vorweg.",
            " Plot step: \"$text\" If it has not happened in the story yet, let it happen in this contribution; otherwise show the reaction to it. Do not anticipate anything later.")
    }

    /** Der gemeinsame System-Prompt aller Aufrufe (für alle Figuren gleich, damit der KV-Cache über Sprecherwechsel hält). */
    fun system(s: Story, budget: StoryBudget): String {
        val max = budget.sheetChars()
        val cast = s.members.joinToString("\n") { m ->
            val mind = if (m.thoughts) g(s, "Gedanken dürfen sichtbar sein", "thoughts may be shown") else g(s, "Gedanken bleiben verborgen", "thoughts stay hidden")
            "- ${m.name}: ${shorten(m.sheet.trim(), max)} (${mind})"
        }
        val narrator = when (s.setup.narrator) {
            NarratorMode.NONE -> g(s, "Es gibt keinen Erzähler; die Figuren treiben die Handlung selbst voran.", "There is no narrator; the characters drive the story themselves.")
            NarratorMode.OMNISCIENT -> g(s, "Ein allwissender Erzähler (dritte Person, Vergangenheit) beschreibt Orte, leitet Szenen über und lenkt die Handlung.",
                "An omniscient narrator (third person, past tense) describes places, links the scenes and steers the plot.")
            NarratorMode.FIRST_PERSON -> {
                val who = s.firstPersonNarrator?.name ?: s.members.first().name
                g(s, "$who erzählt die Geschichte in der Ich-Form (Vergangenheit); \"ich\" ist immer $who.", "$who tells the story in the first person (past tense); \"I\" is always $who.")
            }
        }
        return buildString {
            append(g(s, "Mehrere Figuren schreiben gemeinsam eine Geschichte auf Deutsch. Jede Anfrage sagt am Ende, wer jetzt schreibt.",
                "Several characters write a story together in ${s.setup.language}. Each request says at the end who writes now."))
            append("\n\n").append(g(s, "AUSGANGSLAGE: ", "PREMISE: ")).append(s.setup.premise.trim())
            if (s.setup.outline.isNotBlank() && s.plan.isEmpty()) append("\n").append(g(s, "GEPLANTER VERLAUF: ", "PLANNED STORY: ")).append(s.setup.outline.trim())
            systemRules(s, budget).takeIf { it.isNotEmpty() }?.let {
                append("\n\n").append(g(s, "WELTREGELN (gelten immer; niemand verstößt dagegen):\n", "WORLD RULES (always hold; nobody breaks them):\n")).append(WorldLogic.ruleLines(it))
            }
            if (s.plan.isNotEmpty()) append("\n\n").append(StoryPlanner.promptBlock(s))
            append("\n\n").append(g(s, "FIGUREN:", "CHARACTERS:")).append("\n").append(cast)
            append("\n\n").append(g(s, "ERZÄHLER: ", "NARRATOR: ")).append(narrator)
            append("\n\n").append(g(s, "REGELN:", "RULES:")).append("\n")
            append(
                g(
                    s,
                    "- Schreibe nur den Beitrag, den die Aufgabe verlangt, nie Zeilen für andere Figuren und keinen Namen mit Doppelpunkt davor.\n" +
                        "- Eine Figur bleibt in ihrem Charakter: Sprechweise, Ziele und Eigenheiten aus ihrem Figurenblatt.\n" +
                        "- Ein Figurenbeitrag: kurze Handlung oder Mimik in der Vergangenheit und wörtliche Rede in „…“. Reagiere auf das, was zuletzt geschah.\n" +
                        "- Ist eine Figur mit verborgenen Gedanken dran, verrate nicht, was sie denkt: zeige es durch Handlung, Mimik, Tonfall und Worte.\n" +
                        "- Kein Markdown, keine Listen, keine Überschriften; wiederhole keine Sätze aus dem Verlauf." +
                        (if (s.plan.isNotEmpty()) "\n- Halte dich an das laufende Kapitel: was dort steht, geschieht jetzt; greife nicht auf spätere Kapitel vor. Gegner handeln nur aus ihrem Motiv in der Grundlage." else ""),
                    "- Write only the contribution the task asks for, never lines for other characters and no name with a colon in front.\n" +
                        "- A character stays in character: way of speaking, goals and quirks from the character sheet.\n" +
                        "- A character's contribution: a short action or expression in the past tense and spoken words in quotation marks. React to what happened last.\n" +
                        "- When a character with hidden thoughts acts, do not reveal what they think: show it through action, expression, tone and words.\n" +
                        "- No markdown, no lists, no headings; do not repeat sentences from the story so far." +
                        (if (s.plan.isNotEmpty()) "\n- Keep to the current chapter: what it says happens now; do not jump ahead to later chapters. Opponents act only from their motive in the foundation." else ""),
                ),
            )
        }
    }

    /** Der Verlauf als Text: "BISHER" und die Einträge seit der letzten Zusammenfassung (ohne Regie). Wächst nur hinten. */
    fun history(s: Story): String = buildString {
        if (s.summary.isNotBlank()) append(g(s, "BISHER: ", "SO FAR: ")).append(s.summary.trim()).append("\n\n")
        val open = s.entries.drop(s.summarized).filter { StoryDirector.visible(it) }
        append(g(s, "VERLAUF:", "STORY SO FAR:")).append("\n")
        if (open.isEmpty()) append(g(s, "(noch nichts)", "(nothing yet)")).append("\n")
        for (e in open) append(s.label(e)).append(": ").append(e.text.trim().replace(Regex("\n+"), " ")).append("\n")
    }

    /** Die Anfrage: gemeinsamer System-Prompt, dann Verlauf und Aufgabe in einer Nachricht (gleicher Anfang für alle Aufgaben). */
    fun messages(s: Story, budget: StoryBudget, task: String, recall: Boolean = true): List<WireMessage> = listOf(
        WireMessage("system", system(s, budget)),
        WireMessage("user", history(s) + "\n" + (if (recall) recall(s, budget) else "") + g(s, "AUFGABE: ", "TASK: ") + task),
    )

    private fun lengthHint(s: Story, narrator: Boolean): String = when {
        narrator && s.setup.length == StoryLength.MEDIUM -> g(s, "4 bis 8 Sätze", "4 to 8 sentences")
        narrator -> g(s, "2 bis 4 kurze Sätze", "2 to 4 short sentences")
        s.setup.length == StoryLength.MEDIUM -> g(s, "bis zu 6 Sätze", "up to 6 sentences")
        else -> g(s, "1 bis 3 kurze Sätze", "1 to 3 short sentences")
    }

    private fun userNotes(s: Story): String {
        val notes = StoryDirector.pendingUserDirections(s)
        if (notes.isEmpty()) return ""
        return " " + g(s, "Wunsch des Lesers, unbedingt einbauen: ", "Reader's wish, be sure to work it in: ") + notes.joinToString(" ") { it.trim() }
    }

    fun narrateTask(s: Story, phase: StoryTurn.Phase): String {
        val who = s.firstPersonNarrator?.let { g(s, "Du bist der Erzähler (${it.name}, Ich-Form).", "You are the narrator (${it.name}, first person).") }
            ?: g(s, "Du bist der Erzähler.", "You are the narrator.")
        val round = if (s.directed) g(s, " Szene ${minOf(s.roundsDone + 2, s.setup.rounds)} von ${s.setup.rounds} beginnt.", " Scene ${minOf(s.roundsDone + 2, s.setup.rounds)} of ${s.setup.rounds} begins.")
        else g(s, " Runde ${minOf(s.roundsDone + 1, s.setup.rounds)} von ${s.setup.rounds}.", " Round ${minOf(s.roundsDone + 1, s.setup.rounds)} of ${s.setup.rounds}.")
        val noSpeech = g(s, " Lass die Figuren nicht selbst sprechen; das tun sie gleich.", " Do not let the characters speak; they will do so next.")
        val outline = if (s.setup.outline.isNotBlank()) g(s, " Halte dich an den geplanten Verlauf und lenke die Figuren behutsam dorthin zurück, wenn sie abschweifen.",
            " Follow the planned story and gently steer the characters back to it if they stray.") else
            g(s, " Bleib bei der Ausgangslage; schweifen die Figuren ab, lenke sie behutsam zurück.", " Stay with the premise; if the characters stray, gently steer them back.")
        val end = g(s, " Ist die Geschichte wirklich zu Ende erzählt und würde nicht mehr sinnvoll weitergehen, schreibe zum Schluss ${StoryDirector.endMark(s)}.",
            " If the story is truly finished and would not move on meaningfully, write ${StoryDirector.endMark(s)} at the end.")
        // nach dem letzten Kapitel (weitergemacht über den Plan hinaus) frei wie ohne Plan
        val beyond = phase == StoryTurn.Phase.TRANSITION && StoryPlanner.current(s) + 1 >= s.plan.size
        if (s.plan.isNotEmpty() && !beyond) return who + " " + plannedNarrateTask(s, phase, noSpeech)
        return who + " " + when (phase) {
            StoryTurn.Phase.OPENING -> g(s, "Eröffne die Geschichte (${lengthHint(s, true)}): Ort, Zeit, Stimmung, und bring die Figuren ins Spiel.",
                "Open the story (${lengthHint(s, true)}): place, time, mood, and bring the characters in.") + narratorSteps(s, 0) + noSpeech + userNotes(s)
            StoryTurn.Phase.TRANSITION -> g(s, "Führe die Handlung weiter (${lengthHint(s, true)}): ein Szenenwechsel, eine Wendung oder ein neues Hindernis, das die Geschichte voranbringt.",
                "Move the plot on (${lengthHint(s, true)}): a change of scene, a twist or a new obstacle that moves the story forward.") + round + narratorSteps(s, s.transitions + 1) + outline + noSpeech + end + userNotes(s)
            StoryTurn.Phase.DIRECTED -> g(s, "Baue den Wunsch des Lesers in die Handlung ein (${lengthHint(s, true)}).", "Work the reader's wish into the plot (${lengthHint(s, true)}).") +
                outline + noSpeech + userNotes(s)
            StoryTurn.Phase.CLOSING -> g(s, "Führe die Geschichte jetzt zu einem runden Abschluss (${lengthHint(s, true)}) und schreibe am Ende ${StoryDirector.endMark(s)}.",
                "Bring the story to a satisfying end now (${lengthHint(s, true)}) and write ${StoryDirector.endMark(s)} at the end.") + userNotes(s)
        }
    }

    /** Erzähler im Story-Modus: Kapitel eröffnen, zum nächsten überleiten, abschließen. */
    private fun plannedNarrateTask(s: Story, phase: StoryTurn.Phase, noSpeech: String): String {
        val cur = StoryPlanner.current(s)
        val now = s.plan[cur]
        val next = s.plan.getOrNull(cur + 1)
        // der Plan steht im Präsens; ohne diesen Satz übernahm der Erzähler das (qwen3-4b: „Es ist nachts.“)
        val past = g(s, " Erzähle in der Vergangenheit.", " Narrate in the past tense.")
        return past.trim() + " " + when (phase) {
            StoryTurn.Phase.OPENING -> g(s, "Eröffne die Geschichte mit Kapitel ${cur + 1} „${now.title}“ (${lengthHint(s, true)}): Ort, Zeit, Stimmung, und bring die Figuren ins Spiel, wie es das Kapitel verlangt.",
                "Open the story with chapter ${cur + 1} \"${now.title}\" (${lengthHint(s, true)}): place, time, mood, and bring the characters in as the chapter requires.") + noSpeech + userNotes(s)
            StoryTurn.Phase.TRANSITION -> g(s, "Schließe Kapitel ${cur + 1} ab und leite zu Kapitel ${cur + 2} „${next!!.title}“ über (${lengthHint(s, true)}): was sich geändert hat, neuer Ort oder neue Lage, wie es das nächste Kapitel verlangt.",
                "Close chapter ${cur + 1} and lead into chapter ${cur + 2} \"${next!!.title}\" (${lengthHint(s, true)}): what has changed, a new place or situation, as the next chapter requires.") + noSpeech + userNotes(s)
            StoryTurn.Phase.DIRECTED -> g(s, "Baue den Wunsch des Lesers in das laufende Kapitel ein (${lengthHint(s, true)}).", "Work the reader's wish into the current chapter (${lengthHint(s, true)}).") + noSpeech + userNotes(s)
            StoryTurn.Phase.CLOSING -> g(s, "Führe die Geschichte jetzt zu ihrem Ende, wie es die Grundlage und das letzte Kapitel vorsehen (${lengthHint(s, true)}), und schreibe am Ende ${StoryDirector.endMark(s)}.",
                "Bring the story to its end now, as the foundation and the last chapter intend (${lengthHint(s, true)}), and write ${StoryDirector.endMark(s)} at the end.") + userNotes(s)
        }
    }

    fun chooseTask(s: Story, pool: List<String>): String {
        val names = pool.mapNotNull { if (it == StoryDirector.NARRATOR_ID) s.narratorLabel() else s.member(it)?.name }.joinToString(", ")
        val n = StoryDirector.linesThisRound(s).size
        val last = s.member(StoryDirector.lastSpeaker(s))?.name
        val narrator = if (StoryDirector.NARRATOR_ID in pool) g(s, " Wähle „${s.narratorLabel()}“, wenn die Szene ihr Ziel erreicht hat oder ein Szenenwechsel nötig ist; eine Szene hat meist 3 bis 6 Beiträge.",
            " Choose \"${s.narratorLabel()}\" when the scene has reached its goal or a change of scene is needed; a scene usually has 3 to 6 contributions.") else ""
        val long = if (StoryDirector.NARRATOR_ID in pool && n >= StoryDirector.maxSceneLines(s) - 2)
            g(s, " Die Szene ist schon lang: wähle jetzt „${s.narratorLabel()}“, wenn nichts Wichtiges mehr fehlt.", " The scene is already long: choose \"${s.narratorLabel()}\" now unless something important is missing.") else ""
        val repeat = if (last != null) g(s, " Wähle $last nicht noch einmal, außer $last ist allein in der Szene.", " Do not choose $last again unless $last is alone in the scene.") else ""
        if (s.plan.isNotEmpty()) return g(s, "Du bist der Erzähler und führst Regie. Wer soll als Nächstes handeln, damit das laufende Kapitel sein Ziel erreicht? Figuren, die in diesem Kapitel gerade nicht da sind, lässt du aus. " +
            "In diesem Kapitel bisher $n Beiträge.$repeat" + (if (StoryDirector.NARRATOR_ID in pool) g(s, " Wähle „${s.narratorLabel()}“, wenn das Kapitel sein Ziel erreicht hat.", "") else "") + "$long Zur Wahl: $names. Antworte nur mit dem Namen.",
            "You are the narrator and director. Who should act next so the current chapter reaches its goal? Leave out characters who are not present in this chapter right now. " +
                "Contributions in this chapter so far: $n.$repeat" + (if (StoryDirector.NARRATOR_ID in pool) " Choose \"${s.narratorLabel()}\" when the chapter has reached its goal." else "") + "$long Choose from: $names. Answer with the name only.")
        return g(s, "Du bist der Erzähler und führst Regie. Wer soll als Nächstes handeln, damit die Geschichte vorankommt? Figuren, die gerade nicht in der Szene sind, lässt du aus. " +
            "In dieser Szene bisher $n Beiträge.$repeat$narrator$long Zur Wahl: $names. Antworte nur mit dem Namen.",
            "You are the narrator and director. Who should act next to move the story forward? Leave out characters who are not in the scene right now. " +
                "Contributions in this scene so far: $n.$repeat$narrator$long Choose from: $names. Answer with the name only.")
    }

    fun directTask(s: Story, member: String): String {
        val name = s.member(member)?.name ?: member
        return g(s, "Du bist der Erzähler und führst Regie. Gib $name eine kurze Regieanweisung (ein Satz, höchstens 20 Wörter, Befehlsform, $name mit du angesprochen): " +
            "was $name in der Geschichte jetzt tut oder sagt, damit " + (if (s.plan.isNotEmpty()) "das laufende Kapitel sein Ziel erreicht" else "sie zur Ausgangslage passt und vorankommt") + ". Keine Frage, nichts übers Schreiben. Schreibe nur die Anweisung.",
            "You are the narrator and director. Give $name a short stage direction (one sentence, at most 20 words, imperative, addressing $name as you): " +
                "what $name does or says in the story now so " + (if (s.plan.isNotEmpty()) "the current chapter reaches its goal" else "it fits the premise and moves forward") + ". No question, nothing about writing. Write only the direction.") + userNotes(s)
    }

    fun speakTask(s: Story, member: String): String {
        val m = s.member(member) ?: return ""
        val mind = if (m.thoughts) g(s, " Du darfst in einem Satz zeigen, was ${m.name} denkt.", " You may show in one sentence what ${m.name} thinks.")
        else g(s, " Verrate nicht, was ${m.name} denkt; zeige es durch Handlung, Mimik und Worte.", " Do not reveal what ${m.name} thinks; show it through action, expression and words.")
        val direction = StoryDirector.pendingDirection(s, member)?.let { g(s, " Regie für ${m.name}: $it", " Direction for ${m.name}: $it") }.orEmpty()
        // Story-Modus: der nächste Schritt des Kapitels, damit die Figuren die Handlung voranbringen statt auf der Stelle zu treten
        val beat = StoryPlanner.nextBeat(s)?.let {
            g(s, " Im Kapitel steht jetzt an: „$it“ Bring das mit ${m.name}s Beitrag voran, soweit es zu ${m.name} passt; wiederhole keine Gesten aus dem Verlauf.",
                " Next in the chapter: \"$it\" Move this on with ${m.name}'s contribution as far as it fits ${m.name}; do not repeat gestures from the story so far.")
        }.orEmpty()
        return g(s, "Schreibe jetzt den nächsten Beitrag von ${m.name} (${lengthHint(s, false)}, ${perspective(s, m)}). Bleib in ${m.name}s Charakter und reagiere auf das zuletzt Geschehene.",
            "Write the next contribution of ${m.name} now (${lengthHint(s, false)}, ${perspective(s, m)}). Stay in ${m.name}'s character and react to what happened last.") +
            mind + direction + beat + speakerStep(s) + userNotes(s)
    }

    fun summarizeTask(s: Story, until: Int): String {
        val n = (s.summarized until until).count { StoryDirector.visible(s.entries[it]) }
        val last = s.entries.getOrNull(until - 1)?.text?.trim()?.take(40).orEmpty()
        return g(s, "Fasse BISHER und die ersten $n Einträge des VERLAUFS (bis „$last…“) in höchstens 6 Sätzen zusammen: wer was getan hat, Orte, offene Fragen. Nur die Zusammenfassung, ohne Überschrift.",
            "Summarize SO FAR and the first $n entries of the STORY SO FAR (up to \"$last…\") in at most 6 sentences: who did what, places, open questions. Only the summary, no heading.")
    }

    fun task(s: Story, turn: StoryTurn): String = when (turn) {
        is StoryTurn.Narrate -> narrateTask(s, turn.phase)
        is StoryTurn.Choose -> chooseTask(s, turn.candidates)
        is StoryTurn.Direct -> directTask(s, turn.member)
        is StoryTurn.Speak -> speakTask(s, turn.member)
        is StoryTurn.Summarize -> summarizeTask(s, turn.until)
        StoryTurn.Plan, StoryTurn.Done -> ""
    }

    /** Stop-Sequenzen gegen das Weiterschreiben für andere Figuren. */
    fun stops(s: Story, turn: StoryTurn): List<String> {
        if (turn is StoryTurn.Summarize || turn is StoryTurn.Choose || turn is StoryTurn.Plan) return emptyList()
        val own = (turn as? StoryTurn.Speak)?.member
        val names = s.members.filter { it.personaId != own }.map { it.name } + s.narratorLabel() + s.label(StoryEntry(EntryKind.USER, text = ""))
        return names.filter { it.isNotBlank() }.distinct().map { "\n$it:" }.take(4) // manche Server erlauben höchstens 4
    }
}

/** Export als Markdown, Text, HTML oder DOCX (EPUB baut die App aus dem Markdown); Regie und Sprechernamen wahlweise. */
object StoryExport {
    private fun line(s: Story, e: StoryEntry, withNames: Boolean, withDirections: Boolean, md: Boolean): String? = when (e.kind) {
        EntryKind.NARRATION -> e.text.trim()
        EntryKind.LINE, EntryKind.USER -> if (withNames) (if (md) "**${s.label(e)}:** " else "${s.label(e)}: ") + e.text.trim() else e.text.trim()
        EntryKind.DIRECTION -> if (withDirections) {
            val text = (if (s.german) "Regie an " else "Direction to ") + (s.member(e.target)?.name ?: e.target) + ": " + e.text.trim()
            if (md) "*[${text}]*" else "[$text]"
        } else null
        EntryKind.USER_DIRECTION -> if (withDirections) {
            val text = (if (s.german) "Regie: " else "Direction: ") + e.text.trim()
            if (md) "*[${text}]*" else "[$text]"
        } else null
    }

    private fun castLine(s: Story): String = (if (s.german) "Mit " else "With ") + s.members.joinToString(", ") { it.name } +
        s.authors().takeIf { it.isNotEmpty() }?.let { (if (s.german) " · Autor: " else " · Author: ") + it.joinToString(", ") }.orEmpty()

    fun markdown(s: Story, withNames: Boolean = false, withDirections: Boolean = false): String = buildString {
        append("# ").append(s.title).append("\n\n*").append(castLine(s)).append("*\n\n")
        for (e in s.entries) line(s, e, withNames, withDirections, true)?.let { append(it).append("\n\n") }
    }.trimEnd() + "\n"

    fun plainText(s: Story, withNames: Boolean = false, withDirections: Boolean = false): String = buildString {
        append(s.title).append("\n\n").append(castLine(s)).append("\n\n")
        for (e in s.entries) line(s, e, withNames, withDirections, false)?.let { append(it).append("\n\n") }
    }.trimEnd() + "\n"

    private fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /**
     * Eine eigenständige HTML-Seite. Mit [withNames] stehen Name und Bild ([avatars]: Kennung → `data:`-Adresse) vor jedem Beitrag, sonst liest
     * sie sich wie ein Buch. Regie grau und kursiv, wenn [withDirections].
     */
    fun html(s: Story, withNames: Boolean = false, withDirections: Boolean = false, avatars: Map<String, String> = emptyMap(), languageCode: String = if (s.german) "de" else "en"): String = buildString {
        append("<!DOCTYPE html>\n<html lang=\"").append(esc(languageCode)).append("\"><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>").append(esc(s.title)).append("</title><style>")
        append("body{font-family:Georgia,serif;max-width:42em;margin:2em auto;padding:0 1em;line-height:1.55;color:#222}h1{margin-bottom:.2em}")
        append(".cast{color:#777;font-style:italic;margin-bottom:2em}.n{font-style:italic}.line{display:flex;gap:.7em;align-items:flex-start}")
        append(".av{width:2.6em;height:2.6em;border-radius:50%;object-fit:cover;flex:none;margin-top:.9em}.who{font-weight:bold}.dir{color:#888;font-size:.9em;font-style:italic}")
        append("</style></head><body>\n")
        append("<h1>").append(esc(s.title)).append("</h1>\n<p class=\"cast\">").append(esc(castLine(s))).append("</p>\n")
        fun paras(text: String, cls: String? = null) = text.split(Regex("\n+")).filter { it.isNotBlank() }.joinToString("") {
            "<p" + (if (cls != null) " class=\"$cls\"" else "") + ">" + esc(it.trim()) + "</p>"
        }
        for (e in s.entries) {
            when (e.kind) {
                EntryKind.NARRATION -> append(paras(e.text, "n")).append("\n")
                EntryKind.LINE, EntryKind.USER -> if (withNames) {
                    append("<div class=\"line\">")
                    avatars[e.speaker]?.takeIf { e.kind == EntryKind.LINE }?.let { append("<img class=\"av\" alt=\"\" src=\"").append(esc(it)).append("\">") }
                    append("<div><p><span class=\"who\">").append(esc(s.label(e))).append(":</span> ").append(esc(e.text.trim()).replace("\n", "<br>")).append("</p></div></div>\n")
                } else append(paras(e.text)).append("\n")
                EntryKind.DIRECTION, EntryKind.USER_DIRECTION -> line(s, e, false, withDirections, false)?.let { append("<p class=\"dir\">").append(esc(it)).append("</p>\n") }
            }
        }
        append("</body></html>\n")
    }

    fun docx(s: Story, withNames: Boolean = false, withDirections: Boolean = false): ByteArray {
        val body = buildString {
            append(BookExport.para("Title", s.title))
            append(BookExport.para(null, castLine(s)))
            for (e in s.entries) {
                val text = line(s, e, withNames, withDirections, false) ?: continue
                text.split(Regex("\n+")).filter { it.isNotBlank() }.forEach { append(BookExport.para(null, it.trim())) }
            }
        }
        return BookExport.docxDocument(body)
    }
}

/** Geschichten als JSON-Dateien (`stories/<id>.json`, atomar geschrieben). */
class StoryStore(private val dir: File) {
    fun list(): List<Story> = dir.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty().mapNotNull { load(it.nameWithoutExtension) }.sortedByDescending { it.created }

    fun load(id: String): Story? = runCatching { AppJson.decodeFromString(Story.serializer(), File(dir, File(id).name + ".json").readText(Charsets.UTF_8)) }.getOrNull()

    fun save(s: Story) {
        dir.mkdirs()
        val target = File(dir, File(s.id).name + ".json")
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(AppJson.encodeToString(Story.serializer(), s), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    /** Nimmt eine geladene Geschichte als eigenen Eintrag auf (neue Kennung, vorhandene bleiben, wie sie sind). */
    fun import(s: Story, now: Long): Story = s.copy(id = newId(s.id), created = now).also(::save)

    fun delete(id: String) {
        File(dir, File(id).name + ".json").delete()
    }

    fun newId(title: String): String {
        val base = Persona.slugify(title.take(30)).ifEmpty { "geschichte" }
        var id = base
        var n = 2
        while (File(dir, "$id.json").exists()) id = "$base-${n++}"
        return id
    }
}
