package app.aichatmcp.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Antwortet der Reihe nach mit [answers] (die letzte wiederholt sich) und merkt sich die Anfragen. */
private class Script(private val answers: (String, Int) -> String, private val cancelAt: Int = -1) : LlmBackend {
    val seen = mutableListOf<String>()
    var analyst: WorldAnalyst? = null
    override fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ): Flow<StreamEvent> = flow {
        val prompt = messages.last().content
        seen += prompt
        if (seen.size == cancelAt) analyst?.cancel()
        emit(StreamEvent.Content(answers(prompt, seen.size)))
    }
}

class WorldTest {
    private val filler = (1..40).map { "Absatz $it: Tom ging durch die Stadt, kaufte Brot und sprach mit dem Bäcker über den Preis von Mehl und Butter." }
    private val ghost1 = listOf("Zuerst war da nur ein leises Unbehagen im dunklen Flur.", "Dann rollte ein Stift über den Tisch zur Wand.", "Der Atem gefror zu Raureif, und am Ende des Flurs stand ein Geist.", "Sie schrie und rannte davon.")
    private val ghost2 = listOf("Im Keller roch es seltsam, und Lucy fröstelte.", "Eine Tür schlug zu, dass die Wände bebten.", "Der Geist beugte sich über sie, und nur das Silber hielt ihn fern.")
    private val book = (filler.take(15) + ghost1 + filler.drop(15).take(15) + ghost2 + filler.drop(30)).joinToString("\n\n")

    private fun index() = TextIndex.of(listOf("Buch" to book), 200)

    private fun analyst(script: Script, batch: Int = 600) =
        WorldAnalyst(index(), "Deutsch", batch, { StepModel(script, Config(), "m") }).also { script.analyst = it }

    @Test
    fun anAnswerCarriesOnlyQuotesThatStandInTheBook() = runBlocking {
        val script = Script({ p, _ ->
            when {
                "Nenne 20 einzelne Wörter" in p -> "1. Geist, Raureif, Stift, Schrei"
                "TEILANTWORTEN" in p -> "ANTWORT: Der Geist kündigt sich durch Kälte an."
                "Raureif" in p.substringBefore("FRAGE") -> "ANTWORT: Der Atem gefriert.\nBELEG: „Der Atem gefror zu Raureif“\nBELEG: „Er lachte laut und böse“"
                else -> "ANTWORT: Es fröstelt.\nBELEG: Lucy fröstelte"
            }
        })
        val a = assertNotNull(analyst(script).ask("Wie kündigt sich ein Geist an?", 1200))
        assertTrue("Der Atem gefror zu Raureif" in a.quotes)
        assertFalse(a.quotes.any { "lachte" in it }) // erfunden
        assertTrue(script.seen.size >= 2)
        assertTrue(script.seen[1].contains("Geist"))
        assertFalse(a.text.startsWith("ANTWORT"))
    }

    @Test
    fun aQuestionWithoutAnswerIsSaidSo() = runBlocking<Unit> {
        assertFailsWith<LlmException> { analyst(Script({ p, _ -> if ("Nenne 20" in p) "Geist" else "KEINE." })).ask("Geist?", 600) }
        assertFailsWith<LlmException> { analyst(Script({ _, _ -> "Raumschiff" })).ask("Galaxie", 600) } // keine Stelle: keine zweite Anfrage
    }

    @Test
    fun rulesAreMergedAndKeepTheirEvidence() = runBlocking {
        val script = Script({ p, _ ->
            when {
                "Nenne 20" in p -> "Geist, Silber, Raureif, Tür, Unbehagen"
                "NOTIZEN" in p -> "REGEL: Silber hält Geister fern. | 2\nREGEL: Geister bringen Kälte. | 1, 3\nREGEL: Frei erfundene Regel ohne Quelle."
                "Silber hielt" in p || "Silber" in p.substringBefore("Welche Regeln") && "fern" in p -> "REGEL: Silber hält Geister fern | nur das Silber hielt ihn fern\nREGEL: Vor Geistern wird es kalt | Lucy fröstelte\nREGEL: Geister erscheinen in Kellern | gibt es nicht"
                else -> "REGEL: Geister bringen Raureif und Kälte | Der Atem gefror zu Raureif\nREGEL: Geister bewegen Dinge | rollte ein Stift über den Tisch"
            }
        })
        val rules = assertNotNull(analyst(script).rules("Geister", 1200))
        val merged = script.seen.last()
        assertTrue("NOTIZEN" in merged)
        assertTrue(rules.isNotEmpty() && rules.none { "erfundene" in it.text })
        assertTrue(rules.any { it.evidence.isNotEmpty() })
    }

    @Test
    fun withoutATopicTheWholeBookIsSampled() = runBlocking {
        val script = Script({ _, _ -> "REGEL: Silber hält Geister fern | nur das Silber hielt ihn fern" })
        val rules = assertNotNull(analyst(script).rules("", 900))
        assertEquals("nur das Silber hielt ihn fern", rules.single().evidence.ifEmpty { "nur das Silber hielt ihn fern" })
        assertFalse(script.seen.any { "Nenne 20" in it })
    }

    @Test
    fun aPatternComesFromSeveralScenesASubPlotFromOne() = runBlocking {
        fun script() = Script({ p, _ ->
            when {
                "Nenne 20" in p -> "Geist, Raureif, Tür, Silber, Unbehagen"
                "SCHRITTE aus dem Buch" in p -> "**MUSTER:** Geisterbegegnung\nAUSLÖSER: jemand ist nachts allein\nSCHRITT: Unbehagen | 1\nSCHRITT: Ein Stift rollt zur Wand | 2\nSCHRITT: Der Geist erscheint | 3"
                "Raureif" in p.substringAfter("TEXT:") -> "SCHRITT 1: Unbehagen | ein leises Unbehagen im dunklen Flur\nSCHRITT 2: Ein Stift rollt | rollte ein Stift über den Tisch\nSCHRITT 3: Der Geist steht da | stand ein Geist"
                else -> "SCHRITT: Es wird kalt | Lucy fröstelte\nSCHRITT: Eine Tür schlägt zu | Eine Tür schlug zu"
            }
        })
        val many = script()
        val p = assertNotNull(analyst(many).pattern("Begegnung mit einem Geist", 3))
        assertEquals("Geisterbegegnung", p.name)
        assertEquals(3, p.steps.size)
        assertEquals("jemand ist nachts allein", p.trigger)
        assertTrue(p.steps.first().evidence.isNotEmpty())
        assertTrue("SZENE 2" in many.seen.last())
        val one = script()
        assertNotNull(analyst(one).pattern("Begegnung mit einem Geist", 1))
        assertEquals(3, one.seen.size) // Wörter, eine Szene, Muster
        assertTrue("Sub-Plot" in one.seen.last())
    }

    private val answer = BookAnswer("Was wissen wir über Geister?", "Geister bringen Kälte. Nur Silber hält sie fern. Erst fröstelt man, dann erscheint die Gestalt.", listOf("Der Atem gefror zu Raureif", "nur das Silber hielt ihn fern"))

    @Test
    fun anAnswerBecomesRulesWithItsOwnQuotes() = runBlocking {
        val script = Script({ _, _ -> "REGEL: Geister bringen Kälte. | 1\nNur Silber hält Geister fern. | 2\nREGEL: Geister kommen nachts. | 0\nREGEL: Geister meiden Wasser. | 9" })
        val rules = assertNotNull(analyst(script).rulesFrom(answer))
        assertEquals(1, script.seen.size) // das Buch wird nicht noch einmal gelesen
        assertTrue(answer.text in script.seen.single() && "2. nur das Silber hielt ihn fern" in script.seen.single())
        assertEquals(listOf("Der Atem gefror zu Raureif", "nur das Silber hielt ihn fern", "", ""), rules.map { it.evidence })
        assertEquals("Nur Silber hält Geister fern.", rules[1].text)
    }

    @Test
    fun anAnswerBecomesAPatternEvenWithTwoSteps() = runBlocking {
        val script = Script({ _, n -> if (n == 1) "Gerne! Hier ist es." else "MUSTER: Kälte\nSCHRITT: Jemand fröstelt | 1\nSCHRITT: Die Gestalt erscheint | 0" })
        val p = assertNotNull(analyst(script).patternFrom(answer))
        assertEquals(2, script.seen.size) // unlesbar: ein zweiter Versuch
        assertEquals("Kälte", p.name)
        assertEquals("", p.trigger)
        assertEquals(listOf("Der Atem gefror zu Raureif", ""), p.steps.map { it.evidence })
    }

    @Test
    fun anUnsuitableAnswerIsSaidSoAtOnce() = runBlocking<Unit> {
        val script = Script({ _, _ -> "KEINE." })
        assertTrue("als Regel" in assertFailsWith<LlmException> { analyst(script).patternFrom(answer) }.message!!)
        assertTrue("als Muster" in assertFailsWith<LlmException> { analyst(script).rulesFrom(answer) }.message!!)
        assertEquals(2, script.seen.size)
        assertNull(analyst(Script({ _, _ -> "REGEL: Geister bringen Kälte. | 1" }, cancelAt = 1)).rulesFrom(answer))
    }

    /** Wortlaut von Gemma 26B: ohne "SCHRITT:" am Zeilenanfang. */
    @Test
    fun entriesWithoutTheirHeadStillCount() {
        val notes = listOf("Ein Gegenstand bewegt sich", "Es tritt starke Kälte ein", "Eine Gestalt erscheint").mapIndexed { i, t -> PlotStep(t, "Zitat $i") }
        val p = assertNotNull(WorldPrompts.parsePattern(
            "MUSTER: Die Annäherung\nAUSLÖSER: Ein Gegenstand bewegt sich.\nEin Gegenstand bewegt sich | 1\n2. Kälte tritt ein | 2, 3\nEine Gestalt erscheint in der Ferne | 3\nErfunden | ohne Nummer", notes, "x"))
        assertEquals(listOf("Ein Gegenstand bewegt sich", "Kälte tritt ein", "Eine Gestalt erscheint in der Ferne"), p.steps.map { it.text })
        assertEquals(listOf("Zitat 0", "Zitat 1", "Zitat 2"), p.steps.map { it.evidence })
        val steps = WorldPrompts.parseSteps("Es wird kalt | Der Atem gefror zu Raureif\nUnsinn | steht nirgends im Buch", ghost1.joinToString("\n"))
        assertEquals(listOf("Es wird kalt"), steps.map { it.text })
    }

    @Test
    fun aMergedAnswerCarriesNoUncheckedQuotes() {
        assertEquals("Erst wird es kalt.\nDann schreit er.", WorldPrompts.parseMerged("ANTWORT: Erst wird es kalt.\nBELEG: erfunden\nDann schreit er."))
    }

    @Test
    fun cancellingReturnsNull() = runBlocking {
        val script = Script({ _, _ -> "Geist, Silber" }, cancelAt = 2)
        assertNull(analyst(script).pattern("Geist", 2))
        assertEquals(2, script.seen.size)
    }

    @Test
    fun stepsSpreadOverTheScenesInOrder() {
        val eight = PlotPattern("Geist", steps = (1..8).map { PlotStep("S$it") })
        fun at(use: PatternUse, scene: Int, count: Int) = WorldLogic.stepsFor(listOf(use), scene, count).flatMap { it.second }.map { it.text }
        for (count in 1..12) assertEquals((1..8).map { "S$it" }, (0 until count).flatMap { at(PatternUse(eight), it, count) }, "$count Szenen")
        assertEquals(listOf("S1"), at(PatternUse(eight), 0, 10)) // das erste Zeichen kommt gleich
        val middle = PatternUse(eight, 3, 4)
        assertTrue(at(middle, 1, 6).isEmpty() && at(middle, 4, 6).isEmpty())
        assertEquals(listOf("S1", "S2", "S3", "S4"), at(middle, 2, 6))
        assertEquals("S3", WorldLogic.stepNow(eight.steps, 2, 8)!!.text)
        assertEquals("S5", WorldLogic.stepNow(eight.steps, 2, 4)!!.text)
        assertEquals("S8", WorldLogic.stepNow(eight.steps, 99, 4)!!.text)
        assertNull(WorldLogic.stepNow(emptyList(), 0, 4))
    }

    @Test
    fun severalEncountersFollowEachOtherAndLaterScenesDoNotShiftThem() {
        val a = PlotPattern("A", steps = listOf(PlotStep("a")))
        val uses = WorldLogic.spread(listOf(a, a.copy(name = "B")), 7)
        assertEquals(listOf(1 to 3, 4 to 7), uses.map { it.from to it.to })
        assertEquals(3, WorldLogic.spread(listOf(a, a, a), 2).size) // mehr Muster als Szenen: keine ungültigen Grenzen
        assertTrue(WorldLogic.spread(listOf(a, a, a), 2).all { it.from in 1..2 && it.to in it.from..2 })
        assertEquals(6, WorldLogic.fix(WorldUse(patterns = listOf(PatternUse(a))), 6).patterns.single().to)
        assertEquals(3 to 3, WorldLogic.fix(WorldUse(patterns = listOf(PatternUse(a, 9, 2))), 3).patterns.single().let { it.from to it.to })
    }

    @Test
    fun rulesFitTheBudgetByImportance() {
        val rules = listOf(WorldRule("Magie kostet immer Blut.", always = true)) + (1..30).map { WorldRule("Händler Nummer $it verlangt auf dem Markt einen festen Preis.") } + WorldRule("Nur Silber verletzt Werwölfe.")
        val picked = WorldLogic.rulesFor(rules, "Der Werwolf greift an", 200)
        assertTrue(rules.first() in picked && rules.last() in picked)
        assertTrue(picked.sumOf { it.text.length + 3 } <= 200)
        assertEquals(rules, WorldLogic.rulesFor(rules, "", 100_000))
    }

    @Test
    fun aStoryGetsRulesAndStepsAtTheRightTime() {
        val (rules, patterns) = WorldPresets.horror(true)
        val members = listOf(StoryMember("a", "Anna"), StoryMember("b", "Ben"))
        val s = Story("s", "T", setup = StorySetup("Anna und Ben übernachten im Spukhaus.", rounds = 4, world = WorldLogic.fix(WorldUse("Horror", rules, listOf(PatternUse(patterns.single()))), 4)), members = members)
        val big = StoryBudget(8192)
        assertTrue("WELTREGELN" in StoryPrompts.system(s, big) && "Silber" in StoryPrompts.system(s, big))
        val open = StoryPrompts.narrateTask(s, StoryTurn.Phase.OPENING)
        assertTrue("Unbehagen" in open && "Stift" !in open)
        val playing = s.copy(entries = listOf(StoryEntry(EntryKind.NARRATION, text = "Es war Nacht.")))
        assertTrue("Unbehagen" in StoryPrompts.speakTask(playing, "a"))
        assertTrue("Mysteriöse Zeichen" in StoryPrompts.speakTask(playing.copy(entries = playing.entries + StoryEntry(EntryKind.LINE, "a", "Hm.")), "b"))
        assertTrue("Stift" in StoryPrompts.narrateTask(playing, StoryTurn.Phase.TRANSITION))
        // mit Kapitelplan stehen die Schritte im Plan-Auftrag, je Kapitel
        val plan = StoryPlanner.planMessages(s.copy(setup = s.setup.copy(planned = true))).last().content
        assertTrue("Kapitel 2 – Geisterbegegnung: Schwache telekinetische" in plan && "WELTREGELN" in plan)
        // eine alte Datei ohne Welt lädt weiter, und ohne Welt ändert sich nichts am Prompt
        assertFalse("WELTREGELN" in StoryPrompts.system(s.copy(setup = StorySetup("x")), big))
        assertEquals(s, AppJson.decodeFromString(Story.serializer(), AppJson.encodeToString(Story.serializer(), s)))
    }

    @Test
    fun aLongStoryRemembersWhatTheSummaryLost() {
        val old = listOf(StoryEntry(EntryKind.LINE, "a", "Anna versteckte das Amulett in der hohlen Eiche.")) + (1..12).map { StoryEntry(EntryKind.LINE, "b", "Ben redete über das Wetter, zum $it. Mal.") }
        val s = Story("s", "T", setup = StorySetup("x"), members = listOf(StoryMember("a", "Anna"), StoryMember("b", "Ben")),
            entries = old + StoryEntry(EntryKind.LINE, "b", "Ben fragte: „Wo ist das Amulett, etwa in der Eiche?“"), summarized = old.size, summary = "Sie reisen.")
        val prompt = StoryPrompts.messages(s, StoryBudget(8192), "x").last().content
        assertTrue("ERINNERUNG" in prompt && "hohlen Eiche" in prompt)
        assertTrue(prompt.indexOf("VERLAUF") < prompt.indexOf("ERINNERUNG"))
        assertFalse("ERINNERUNG" in StoryPrompts.messages(s, StoryBudget(8192), "x", recall = false).last().content)
    }

    @Test
    fun aBookGetsRulesStepsAndEarlierPassages() {
        val (rules, patterns) = WorldPresets.horror(true)
        val brief = BookBrief(topic = "Spukhaus", chapters = 4, world = WorldLogic.fix(WorldUse("Horror", rules, listOf(PatternUse(patterns.single(), 2, 3))), 4))
        val chapters = (1..4).map { i ->
            BookChapter("K$i", "Plan $i: Mara sucht den Schlüssel.", text = if (i == 1) "Der Schlüssel aus Messing lag unter der Eiche, wo Mara ihn vergraben hatte.\n\n" + "Es regnete. ".repeat(80) else "", summary = if (i < 4) "Zusammenfassung $i" else "",
                beats = "1. Eiche; Mara; sie gräbt den Schlüssel aus Messing aus; er ist weg")
        }
        val p = BookProject("b", "B", brief, "AKT 1: Los.", "Mara – Diebin mit gutem Herzen", chapters, facts = "- Der Schlüssel ist aus Messing.\n" + (1..60).joinToString("\n") { "- Nebensache $it über Kuchen." })
        assertTrue("PLOT-MUSTER" in BookPrompts.premise(p).last().content && "Kapitel 2 bis 3" in BookPrompts.premise(p).last().content)
        assertFalse("PLOT-SCHRITTE" in BookPrompts.chapterPlan(p, 0).last().content)
        assertTrue("Unbehagen" in BookPrompts.chapterPlan(p, 1).last().content.substringAfter("PLOT-SCHRITTE"))
        assertTrue("Kampf oder Flucht" in BookPrompts.beats(p, 2).last().content.substringAfter("PLOT-SCHRITTE"))
        val part = BookPrompts.part(p, BookStep.Part(3, 1, 2)).last().content
        assertTrue("WELTREGELN" in part)
        assertTrue("- Der Schlüssel ist aus Messing." in part) // früher Fakt, der sonst herausfiele
        assertTrue("FRÜHERE STELLEN" in part && "unter der Eiche" in part)
    }

    @Test
    fun theStoreKeepsWorldsAndBooks() {
        val dir = Files.createTempDirectory("welten").toFile()
        val store = WorldStore(dir)
        val (rules, patterns) = WorldPresets.horror(false)
        var w = PlotWorld(store.newId("Geister & Co."), "Geister & Co.", 1, rules, patterns)
        store.save(w)
        w = store.addBook(w, "Teil 1: Der \"Anfang\".epub", book)
        w = store.addBook(w, "../../boese.txt", "Ein anderer Text über Silber.")
        assertEquals(w, store.load(w.id))
        assertEquals(book, store.bookText(w, "Teil 1: Der \"Anfang\".epub"))
        assertTrue(dir.walkTopDown().filter { it.isFile }.all { it.canonicalPath.startsWith(dir.canonicalPath) })
        assertFalse(java.io.File(dir.parentFile, "boese.txt.txt").exists())
        assertTrue(store.index(w).search("Raureif", 1).isNotEmpty())
        assertTrue(store.newId("Geister & Co.") != w.id)
        w = store.removeBook(w, "../../boese.txt")
        assertEquals("", store.bookText(w, "../../boese.txt"))
        store.delete("../" + dir.name) // kein Ordner außerhalb
        store.delete("")
        assertEquals(1, store.list().size)
        store.delete(w.id)
        assertTrue(store.list().isEmpty())
        dir.deleteRecursively()
    }
}

class WorldChoiceTest {
    private val p = PlotPattern("Geist", steps = listOf(PlotStep("eins", "Zitat"), PlotStep("zwei")))
    private val world = PlotWorld("w", "W", rules = listOf(WorldRule("Regel eins gilt."), WorldRule(" ")), patterns = listOf(p))

    @Test
    fun rangesFollowTheChapterCountUntilTheUserSetsThem() {
        var c = WorldChoice("w").add(p, 6).add(p, 6)
        assertEquals(listOf(1 to 3, 4 to 6), c.uses(6).map { it.from to it.to })
        assertEquals(listOf(1 to 5, 6 to 10), c.uses(10).map { it.from to it.to })
        c = c.range(0, 2, 0, 10) // Feld "bis" gerade leer
        assertEquals(listOf(2 to 0, 6 to 10), c.uses(4).map { it.from to it.to })
        val use = c.resolve(listOf(world), 4)
        assertEquals(listOf(2 to 4, 4 to 4), use.patterns.map { it.from to it.to })
        assertEquals(1, use.rules.size) // leere Regel fällt weg
        assertFalse(c.remove(0).remove(0).manual)
        assertTrue(WorldChoice("weg").resolve(listOf(world), 4).isEmpty)
    }

    @Test
    fun editingStepsKeepsTheEvidenceOfUntouchedLines() {
        val changed = p.withStepText("eins\n\nzwei neu")
        assertEquals(listOf("Zitat", "", ""), changed.steps.map { it.evidence })
        assertEquals("eins\n\nzwei neu", changed.steps.joinToString("\n") { it.text })
        assertEquals(2, WorldLogic.stepsFor(listOf(PatternUse(changed)), 0, 1).single().second.size)
    }
}
