package app.aichatmcp.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val PLAN = "GRUNDLAGE:\nZiel: Die Karte zum Geistertor finden.\nGegenspieler: Die Diebesgilde will die Karte, weil sie das Tor ausrauben will.\n" +
    "Konflikt: Ren schuldet der Gilde Geld.\nEnde: Das Tor schließt sich, die Gilde geht leer aus.\n" +
    "KAPITEL 1: Die Brücke\nHaruka und Ren treffen sich nachts an der Brücke und finden eine Karte.\n\n" +
    "**KAPITEL 2** – Die Gilde\nDie Gilde fordert die Karte.\n\n## Kapitel 3:\nDas Tor\nAm Tor stellen sich alle der Gilde."

/** Ein Modell, das anhand der Aufgabe am Ende des Prompts antwortet; merkt sich alle Anfragen. */
private class StoryBackend(
    val choose: (String) -> String = { "Ren" },
    val narration: (String) -> String = { "Der Regen fiel auf die alte Brücke." },
    val line: (String) -> String = { name -> "$name sah auf. „Wir müssen weiter.“" },
    val cancelOnCall: Int = -1,
) : LlmBackend {
    val seen = mutableListOf<List<WireMessage>>()
    val stops = mutableListOf<List<String>>()

    override fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ): Flow<StreamEvent> = flow {
        seen += messages
        stops += stop
        val task = messages.last().content.substringAfterLast("AUFGABE: ")
        val answer = when {
            "Plane die Geschichte in genau" in task -> PLAN
            "Schreibe Kapitel" in task -> "KAPITEL 2: Der Verrat\nRen verkauft die Karte an die Gilde, weil er seine Schulden loswerden will."
            "Wer soll als Nächstes handeln" in task -> choose(task)
            "Regieanweisung" in task -> "Regie: Sprich über die Karte."
            "Fasse BISHER" in task -> "Haruka und Ren trafen sich an der Brücke und fanden eine Karte."
            "Du bist der Erzähler" in task -> narration(task)
            "nächsten Beitrag von" in task -> line(task.substringAfter("nächsten Beitrag von ").substringBefore(" ("))
            else -> "?"
        }
        emit(StreamEvent.Usage(messages.sumOf { it.content.length } / 3))
        for (piece in answer.chunked(12)) emit(StreamEvent.Content(piece))
        if (seen.size == cancelOnCall) cancel.cancel()
    }
}

class StoryTest {
    private val haruka = StoryMember("haruka", "Haruka", "Eine stille Schwertkämpferin aus Kyoto, misstrauisch, spricht knapp.")
    private val ren = StoryMember("ren", "Ren", "Ein redseliger Dieb mit gutem Herzen.", thoughts = true)
    private val mia = StoryMember("mia", "Mia", "Eine neugierige Studentin.")

    private fun story(
        narrator: NarratorMode = NarratorMode.OMNISCIENT, orchestrate: Boolean = true, directions: Boolean = false, rounds: Int = 2,
        members: List<StoryMember> = listOf(haruka, ren), planned: Boolean = false,
    ) = Story(
        "s", "Die Brücke", setup = StorySetup("Zwei Fremde treffen sich nachts an einer Brücke.", narrator = narrator, orchestrate = orchestrate,
            directions = directions, rounds = rounds, userName = "Tom", narratorMember = "haruka", planned = planned),
        members = members,
    )

    private val big = StoryBudget(8192)

    private fun run(s0: Story, backend: StoryBackend, maxSteps: Int = 60): Story = runBlocking {
        val engine = StoryEngine({ backend }, { Config() }, { "m" })
        var s = s0
        repeat(maxSteps) {
            if (s.finished) return@runBlocking s
            s = engine.step(s, 8192) ?: return@runBlocking s
        }
        s
    }

    // --- Sprecherwahl -----------------------------------------------------------------------------------

    @Test
    fun narratorOpensThenCharactersInEachRoundThenTransition() {
        var s = story(orchestrate = false)
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.OPENING), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht an der Brücke.")
        val first = StoryDirector.next(s, big)
        assertEquals(StoryTurn.Speak("haruka"), first) // ohne Regisseur: wer am längsten nicht dran war, in Reihenfolge
        s = StoryDirector.apply(s, first, "Haruka zog das Schwert.")
        assertEquals(StoryTurn.Speak("ren"), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Speak("ren"), "Ren hob die Hände.")
        assertEquals(1, s.roundsDone)
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), StoryDirector.next(s, big))
    }

    @Test
    fun addressedCharacterGoesFirst() {
        var s = story(orchestrate = false, members = listOf(haruka, ren, mia))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        s = StoryDirector.apply(s, StoryTurn.Speak("haruka"), "„Mia, komm her“, sagte Haruka.")
        assertEquals(StoryTurn.Speak("mia"), StoryDirector.next(s, big))
    }

    @Test
    fun directorChoosesFreelyCanSkipCharactersAndEndsTheScene() {
        var s = story(members = listOf(haruka, ren, mia), rounds = 3)
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        // vor dem ersten Beitrag: alle Figuren, der Erzähler noch nicht
        assertEquals(StoryTurn.Choose(listOf("haruka", "ren", "mia")), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Choose(listOf("haruka", "ren", "mia")), "Ren")
        s = StoryDirector.apply(s, StoryTurn.Speak("ren"), "Ren lachte.")
        val pool = listOf("haruka", "ren", "mia", StoryDirector.NARRATOR_ID)
        assertEquals(StoryTurn.Choose(pool), StoryDirector.next(s, big))
        val task = StoryPrompts.chooseTask(s, pool)
        assertTrue("Zur Wahl: Haruka, Ren, Mia, Erzähler." in task)
        assertTrue("lässt du aus" in task && "Wähle Ren nicht noch einmal" in task)
        // Mia wird ausgelassen: Haruka, dann beendet der Erzähler die Szene
        s = StoryDirector.apply(s, StoryTurn.Choose(pool), "Haruka")
        s = StoryDirector.apply(s, StoryTurn.Speak("haruka"), "Haruka schwieg.")
        assertEquals(0, s.roundsDone) // unter Regie zählt die Runde erst mit der Überleitung
        s = StoryDirector.apply(s, StoryTurn.Choose(pool), "**Erzähler**")
        assertEquals(StoryDirector.NARRATOR_ID, s.nextSpeaker)
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), "Am Morgen erreichten sie das Dorf.")
        assertEquals(1, s.roundsDone)
        assertEquals("", s.nextSpeaker)
        assertTrue(s.entries.last().boundary)
        assertTrue(StoryDirector.linesThisRound(s).isEmpty())
        // derselbe Sprecher darf wieder gewählt werden (z. B. allein in der Szene); ungültige Antwort: nicht der letzte Sprecher
        s = StoryDirector.apply(s, StoryTurn.Choose(listOf("haruka", "ren", "mia")), "Haruka")
        assertEquals("haruka", s.nextSpeaker)
        val fallback = StoryDirector.apply(s.copy(nextSpeaker = ""), StoryTurn.Choose(listOf("haruka", "ren", "mia")), "???")
        assertTrue(fallback.nextSpeaker != "haruka" && fallback.nextSpeaker != StoryDirector.NARRATOR_ID)
        // Neuberechnen nach dem Löschen kennt die Szenengrenzen
        assertEquals(1, StoryDirector.recount(s.copy(roundsDone = 0, transitions = 0)).roundsDone)
    }

    @Test
    fun directorMustEndALongScene() {
        var s = story(rounds = 2)
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        repeat(StoryDirector.maxSceneLines(s)) { i -> s = StoryDirector.apply(s, StoryTurn.Speak(if (i % 2 == 0) "haruka" else "ren"), "Beitrag $i") }
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), "Weiter.")
        repeat(2) { i -> s = StoryDirector.apply(s, StoryTurn.Speak(if (i % 2 == 0) "haruka" else "ren"), "B$i") }
        s = s.copy(nextSpeaker = StoryDirector.NARRATOR_ID)
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.CLOSING), StoryDirector.next(s, big)) // die zweite Szene ist die letzte
        assertTrue(StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.CLOSING), "Ende.").finished)
    }

    @Test
    fun parseChoiceAcceptsOnlyNamesFromThePool() {
        val s = story(members = listOf(haruka, ren, mia))
        assertEquals("ren", StoryDirector.parseChoice("**Ren**", s, listOf("ren", "mia")))
        assertEquals("mia", StoryDirector.parseChoice("Als Nächstes sollte Mia handeln.", s, listOf("ren", "mia")))
        assertNull(StoryDirector.parseChoice("Haruka", s, listOf("ren", "mia")))
        assertNull(StoryDirector.parseChoice("", s, listOf("ren", "mia")))
        // ungültige Wahl: Rückfall auf die Regel
        val applied = StoryDirector.apply(s, StoryTurn.Choose(listOf("ren", "mia")), "Niemand")
        assertEquals("ren", applied.nextSpeaker)
    }

    @Test
    fun userChoiceAndDirectionsGoIntoTheNextTask() {
        var s = story(orchestrate = true)
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        s = s.copy(nextSpeaker = "ren", entries = s.entries + StoryEntry(EntryKind.USER_DIRECTION, text = "Ren soll lügen."))
        assertEquals(StoryTurn.Speak("ren"), StoryDirector.next(s, big))
        assertTrue("Ren soll lügen." in StoryPrompts.speakTask(s, "ren"))
        // ohne festgelegten Sprecher baut der Erzähler den Wunsch ein
        val t = s.copy(nextSpeaker = "")
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.DIRECTED), StoryDirector.next(t, big))
        assertTrue("Ren soll lügen." in StoryPrompts.narrateTask(t, StoryTurn.Phase.DIRECTED))
        val after = StoryDirector.apply(t, StoryTurn.Narrate(StoryTurn.Phase.DIRECTED), "Ren wirkte plötzlich nervös.")
        assertTrue(StoryDirector.pendingUserDirections(after).isEmpty())
    }

    @Test
    fun directionsComeBeforeTheLineAndStayOutOfTheHistory() {
        var s = story(orchestrate = false, directions = true)
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        assertEquals(StoryTurn.Direct("haruka"), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Direct("haruka"), "Regie an Haruka: Frag nach seinem Namen.\nNoch eine Zeile.")
        assertEquals("Frag nach seinem Namen.", s.entries.last().text)
        assertEquals(StoryTurn.Speak("haruka"), StoryDirector.next(s, big))
        assertTrue("Regie für Haruka: Frag nach seinem Namen." in StoryPrompts.speakTask(s, "haruka"))
        assertFalse("Frag nach seinem Namen" in StoryPrompts.history(s))
    }

    @Test
    fun withoutNarratorTheStoryStopsAfterTheRounds() {
        var s = story(narrator = NarratorMode.NONE, rounds = 1)
        assertEquals(StoryTurn.Speak("haruka"), StoryDirector.next(s, big))
        s = StoryDirector.apply(s, StoryTurn.Speak("haruka"), "A")
        s = StoryDirector.apply(s, StoryTurn.Speak("ren"), "B")
        assertEquals(StoryTurn.Done, StoryDirector.next(s, big))
        val more = StoryDirector.continueWith(StoryDirector.apply(s, StoryTurn.Done, ""), "", 2)
        assertEquals(3, more.setup.rounds)
        assertFalse(more.finished)
        assertEquals(StoryTurn.Speak("haruka"), StoryDirector.next(more, big))
    }

    @Test
    fun closingAfterTheLastRoundAndEndMarkFinishesEarly() {
        var s = story(orchestrate = false, rounds = 1)
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht. [ENDE]")
        assertFalse(s.finished) // die Eröffnung beendet nichts
        s = StoryDirector.apply(s, StoryTurn.Speak("haruka"), "A")
        s = StoryDirector.apply(s, StoryTurn.Speak("ren"), "B")
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.CLOSING), StoryDirector.next(s, big))
        val closed = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.CLOSING), "Am Morgen trennten sie sich. [ENDE]")
        assertTrue(closed.finished)
        assertEquals("Am Morgen trennten sie sich.", closed.entries.last().text)

        val early = StoryDirector.apply(story(rounds = 5).copy(roundsDone = 1), StoryTurn.Narrate(StoryTurn.Phase.TRANSITION), "Alles war gesagt. [ENDE]")
        assertTrue(early.finished)
        // weitermachen mit einer Idee: der Erzähler baut sie ein
        val cont = StoryDirector.continueWith(early, "Ein Brief taucht auf.", 3)
        assertEquals(StoryTurn.Narrate(StoryTurn.Phase.DIRECTED), StoryDirector.next(cont, big))
        assertEquals(8, cont.setup.rounds)
    }

    // --- Bereinigen -------------------------------------------------------------------------------------

    @Test
    fun cleanReplyRemovesPrefixesAndOtherCharactersLines() {
        val s = story()
        assertEquals("Sie nickte. „Gut.“", StoryDirector.cleanReply("Haruka: Sie nickte. „Gut.“\nRen: „Und jetzt?“\nHaruka: …", s, "haruka").first)
        assertEquals("", StoryDirector.cleanReply("Ren: „Ich bin dran.“", s, "haruka").first)
        assertEquals("Der Morgen kam." to true, StoryDirector.cleanReply("**Erzähler:** Der Morgen kam. [ENDE]", s, null))
        assertEquals("Sie ging.", StoryDirector.cleanReply("Sie ging.\nTom: Hallo", s, "haruka").first)
    }

    // --- Kapitelplan (Story-Modus) -------------------------------------------------------------------------

    @Test
    fun parsePlanReadsFoundationAndChaptersInSeveralForms() {
        val (basis, chapters) = StoryPlanner.parsePlan(PLAN, "m")
        assertTrue(basis.startsWith("Ziel: Die Karte"), basis)
        assertTrue("Gegenspieler: Die Diebesgilde" in basis)
        assertEquals(listOf("Die Brücke", "Die Gilde", "Das Tor"), chapters.map { it.title })
        assertEquals("Am Tor stellen sich alle der Gilde.", chapters[2].text)
        assertEquals("m", chapters[0].model)
        assertFailsWith<StoryPlanException> { StoryPlanner.parsePlan("Es war einmal.") }
    }

    @Test
    fun plannedStoryPlansFirstThenPlaysOneChapterPerScene() {
        val backend = StoryBackend(choose = { t -> if ("bisher 2 Beiträge" in t) "Erzähler" else "Haruka" })
        val s = run(story(planned = true, rounds = 3), backend)
        assertTrue(s.finished)
        assertEquals(3, s.plan.size)
        assertEquals(3, s.setup.rounds)
        assertTrue("Plane die Geschichte in genau 3 Kapiteln" in backend.seen.first().last().content)
        // jede Szene spielt ihr Kapitel: der System-Prompt nennt das laufende und das nächste
        val systems = backend.seen.drop(1).map { it.first().content }
        assertTrue(systems.any { "LAUFENDES KAPITEL 1 von 3: Die Brücke" in it && "DANACH Kapitel 2: Die Gilde" in it })
        assertTrue(systems.any { "LAUFENDES KAPITEL 3 von 3: Das Tor" in it && "Das ist das letzte Kapitel." in it })
        assertTrue(systems.all { "Gegenspieler: Die Diebesgilde" in it })
        val tasks = backend.seen.drop(1).map { it.last().content.substringAfterLast("AUFGABE: ") }
        assertTrue(tasks.first().startsWith("Du bist der Erzähler. Erzähle in der Vergangenheit. Eröffne die Geschichte mit Kapitel 1 „Die Brücke“"), tasks.first())
        assertTrue(tasks.any { "leite zu Kapitel 2 „Die Gilde“ über" in it })
        assertTrue(tasks.any { "damit das laufende Kapitel sein Ziel erreicht" in it })
        assertEquals(3, s.entries.count { it.boundary }) // zwei Überleitungen und der Schluss
        assertTrue(s.entries.filter { it.kind == EntryKind.LINE || it.kind == EntryKind.NARRATION }.all { it.model == "m" })
        assertEquals(listOf("m"), s.authors())
        assertTrue("Autor: m" in StoryExport.markdown(s))
    }

    @Test
    fun rewriteChapterKeepsTheOthersAndOnlyFutureChaptersAreEditable() = runBlocking {
        val backend = StoryBackend()
        val engine = StoryEngine({ backend }, { Config() }, { "m2" })
        var s = engine.step(story(planned = true, rounds = 3), 8192)!!
        assertTrue(StoryPlanner.editable(s, 0)) // noch nichts geschrieben
        s = engine.rewriteChapter(s, 1, "Ren soll die Karte verkaufen.")!!
        assertEquals("Der Verrat", s.plan[1].title)
        assertEquals("m2", s.plan[1].model)
        assertEquals(listOf("Die Brücke", "Der Verrat", "Das Tor"), s.plan.map { it.title })
        val prompt = backend.seen.last().last().content
        assertTrue("Wunsch des Lesers, unbedingt umsetzen: Ren soll die Karte verkaufen." in prompt)
        assertTrue("BISHERIGE KAPITEL (fest):\nKAPITEL 1: Die Brücke" in prompt)
        assertTrue("SPÄTERE KAPITEL (vorläufig):\nKAPITEL 3: Das Tor" in prompt)
        s = engine.step(s, 8192)!! // Eröffnung
        assertFalse(StoryPlanner.editable(s, 0)) // läuft schon
        assertTrue(StoryPlanner.editable(s, 1))
        val md = StoryPlanner.markdown(s)
        assertTrue("## Kapitel 1: Die Brücke ◀ hier" in md, md)
        assertTrue("*Geplant von m2*" in md)
    }

    @Test
    fun charactersGetTheNextStepOfTheChapter() {
        val chapter = StoryChapter("Die Gilde", "Zwei Männer der Gilde tauchen auf. Ren versteckt sich hinter einem Felsen. Mia schreibt „Neumond“ in ihr Buch.\n\nAm Ende des Kapitels ist klar: Die Gilde weiß, wo Ren ist.")
        assertEquals(listOf("Zwei Männer der Gilde tauchen auf.", "Ren versteckt sich hinter einem Felsen.", "Mia schreibt „Neumond“ in ihr Buch.", "Die Gilde weiß, wo Ren ist."),
            StoryPlanner.beats(chapter))
        var s = story(planned = true, rounds = 1).copy(plan = listOf(chapter))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        assertEquals("Zwei Männer der Gilde tauchen auf.", StoryPlanner.nextBeat(s))
        assertTrue("Im Kapitel steht jetzt an: „Zwei Männer der Gilde tauchen auf.“" in StoryPrompts.speakTask(s, "ren"))
        assertTrue("dritte Person, Vergangenheit" in StoryPrompts.speakTask(s, "ren"))
        repeat(StoryDirector.maxSceneLines(s) - 1) { s = StoryDirector.apply(s, StoryTurn.Speak("ren"), "Ren nickte.") }
        assertEquals("Die Gilde weiß, wo Ren ist.", StoryPlanner.nextBeat(s)) // der letzte Beitrag bekommt den Schluss
        assertNull(StoryPlanner.nextBeat(story()))
    }

    @Test
    fun plannedNeedsANarrator() {
        val s = story(narrator = NarratorMode.NONE, planned = true)
        assertFalse(s.planned)
        assertTrue(StoryDirector.next(s, big) !is StoryTurn.Plan)
    }

    @Test
    fun germanQuotesAreClosedProperly() {
        val s = story()
        assertEquals("Ren sagte: „Komm mit.“ Dann „Jetzt!“", StoryDirector.cleanReply("Ren sagte: „Komm mit.\" Dann „Jetzt!“", s, "ren").first)
        assertEquals("He said \"go\".", StoryDirector.cleanReply("He said \"go\".", s, "ren").first)
    }

    @Test
    fun unfinishedSentenceAtTheTokenLimitIsDropped() {
        val s = story()
        assertEquals("Mia nickte. „Komm.“", StoryDirector.cleanReply("Mia nickte. „Komm.“ Dann zeigte sie dem Dieb, dass er sofort in den", s, "mia").first)
        assertEquals("Mia nickte und", StoryDirector.cleanReply("Mia nickte und", s, "mia").first) // kein Satzende davor: bleibt
        assertEquals("Er lief. *Schnell weg.*", StoryDirector.cleanReply("Er lief. *Schnell weg.*", s, "ren").first)
    }

    @Test
    fun sheetFromPersonaIsThirdPersonAndShort() {
        val p = Persona(name = "Haruka", description = "Du bist Haruka, eine stille Schwertkämpferin. Sie wuchs in Kyoto auf.", personality = "Misstrauisch, loyal.")
        assertEquals("eine stille Schwertkämpferin. Sie wuchs in Kyoto auf. Misstrauisch, loyal.", StoryPrompts.sheetOf(p, "Tom"))
        assertEquals("eine stille Schwertkämpferin.", StoryPrompts.sheetOf(p, "Tom", 40))
    }

    // --- Prompt -----------------------------------------------------------------------------------------

    @Test
    fun allTasksShareTheSamePromptPrefix() {
        var s = story(directions = true, members = listOf(haruka, ren, mia))
        s = StoryDirector.apply(s, StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        s = StoryDirector.apply(s, StoryTurn.Speak("haruka"), "Haruka wartete.")
        val tasks = listOf(StoryTurn.Speak("ren"), StoryTurn.Speak("mia"), StoryTurn.Choose(listOf("ren", "mia")), StoryTurn.Direct("ren"), StoryTurn.Narrate(StoryTurn.Phase.TRANSITION))
        val prompts = tasks.map { StoryPrompts.messages(s, big, StoryPrompts.task(s, it)) }
        val system = prompts.map { it[0].content }.toSet()
        assertEquals(1, system.size) // ein System-Prompt für alle Sprecher
        val user = prompts.map { it[1].content.substringBefore("AUFGABE: ") }.toSet()
        assertEquals(1, user.size) // gleicher Verlauf, nur die Aufgabe wechselt
        // der Verlauf wächst nur hinten: der alte ist Anfang des neuen
        val before = StoryPrompts.history(s)
        val later = StoryPrompts.history(StoryDirector.apply(s, StoryTurn.Speak("ren"), "Ren kam."))
        assertTrue(later.startsWith(before))
        assertTrue("Haruka: Eine stille Schwertkämpferin" in system.first())
        assertTrue("Gedanken dürfen sichtbar sein" in system.first()) // Ren
        assertTrue("Gedanken bleiben verborgen" in system.first()) // Haruka
    }

    @Test
    fun smallContextGetsShortSheets() {
        val long = haruka.copy(sheet = "Sehr lange Beschreibung. ".repeat(80))
        val s = story(members = listOf(long, ren))
        assertTrue(StoryPrompts.system(s, StoryBudget(4096)).length < StoryPrompts.system(s, StoryBudget(32768)).length)
        assertTrue(StoryPrompts.system(s, StoryBudget(4096)).length < 2200)
    }

    @Test
    fun firstPersonNarratorWritesAsTheCompanion() {
        val s = story(narrator = NarratorMode.FIRST_PERSON)
        assertTrue("Haruka erzählt die Geschichte in der Ich-Form" in StoryPrompts.system(s, big))
        assertTrue("Ich-Form" in StoryPrompts.speakTask(s, "haruka"))
        assertTrue("dritte Person" in StoryPrompts.speakTask(s, "ren"))
        assertTrue("(Haruka, Ich-Form)" in StoryPrompts.narrateTask(s, StoryTurn.Phase.TRANSITION))
    }

    @Test
    fun stopsCoverOtherSpeakersButNotTheOwnName() {
        val stops = StoryPrompts.stops(story(), StoryTurn.Speak("haruka"))
        assertTrue("\nRen:" in stops)
        assertTrue("\nErzähler:" in stops)
        assertFalse("\nHaruka:" in stops)
        assertTrue(stops.size <= 4)
    }

    // --- Zusammenfassung --------------------------------------------------------------------------------

    @Test
    fun summaryFoldsTheOlderHalfWhenTheContextFillsUp() {
        var s = story(narrator = NarratorMode.NONE, rounds = 100)
        repeat(30) { i -> s = StoryDirector.apply(s, StoryTurn.Speak(if (i % 2 == 0) "haruka" else "ren"), "Beitrag $i: " + "Worte und noch mehr Worte. ".repeat(12)) }
        val small = StoryBudget(4096)
        val turn = StoryDirector.next(s, small)
        assertTrue(turn is StoryTurn.Summarize, "fällig: $turn")
        val until = turn.until
        assertTrue(until in 1..(s.entries.size - StoryDirector.KEEP_RECENT))
        val done = StoryDirector.apply(s, turn, "BISHER: Sie stritten lange.")
        assertEquals("Sie stritten lange.", done.summary)
        assertEquals(until, done.summarized)
        assertTrue("BISHER: Sie stritten lange." in StoryPrompts.history(done))
        assertFalse("Beitrag 0:" in StoryPrompts.history(done))
        // mit großem Kontext ist bei 30 Einträgen nichts fällig
        assertNull(StoryDirector.summaryUntil(s, StoryBudget(131072), 200))
        // gelöscht werden können nur nicht zusammengefasste Einträge
        assertEquals(done, StoryDirector.removeEntry(done, 0))
        assertEquals(done.entries.size - 1, StoryDirector.removeEntry(done, done.entries.size - 1).entries.size)
    }

    // --- Ablauf mit dem Modell --------------------------------------------------------------------------

    @Test
    fun fullRunWithNarratorDirectorAndDirections() {
        // Regie: zwei Beiträge je Szene (abwechselnd), dann beendet der Erzähler die Szene
        val backend = StoryBackend(choose = { task -> if ("bisher 2 Beiträge" in task) "Erzähler" else if ("Wähle Haruka nicht" in task) "Ren" else "Haruka" })
        val s = run(story(directions = true, rounds = 2), backend)
        assertTrue(s.finished)
        val kinds = s.entries.map { it.kind }
        assertEquals(EntryKind.NARRATION, kinds.first())
        assertEquals(EntryKind.NARRATION, kinds.last()) // Schluss durch den Erzähler
        assertEquals(3, kinds.count { it == EntryKind.NARRATION }) // Eröffnung, Überleitung, Schluss
        assertEquals(4, kinds.count { it == EntryKind.LINE }) // 2 Szenen × 2 Beiträge
        assertEquals(4, kinds.count { it == EntryKind.DIRECTION })
        assertEquals("Sprich über die Karte.", s.entries.first { it.kind == EntryKind.DIRECTION }.text)
        // keine Figur zweimal hintereinander
        val speakers = s.entries.filter { it.kind == EntryKind.LINE }.map { it.speaker }
        assertTrue(speakers.zipWithNext().none { (a, b) -> a == b })
        // Stop-Sequenzen gingen mit
        assertTrue(backend.stops.any { "\nRen:" in it })
        val md = StoryExport.markdown(s)
        assertTrue(md.startsWith("# Die Brücke"))
        assertFalse("Regie" in md)
        assertTrue("Regie an" in StoryExport.markdown(s, withDirections = true))
        assertTrue("**Ren:**" in StoryExport.markdown(s, withNames = true))
        val html = StoryExport.html(s, withNames = true, avatars = mapOf("ren" to "data:image/png;base64,AAAA"))
        assertTrue(html.startsWith("<!DOCTYPE html>") && "<span class=\"who\">Ren:</span>" in html && "data:image/png;base64,AAAA" in html)
        assertFalse("Regie an" in StoryExport.html(s))
        assertTrue("class=\"dir\"" in StoryExport.html(s, withDirections = true))
        assertTrue("„Wir müssen weiter.“" in StoryExport.html(s)) // Anführungszeichen bleiben, < > & werden maskiert
    }

    @Test
    fun cancelReturnsNull() = runBlocking {
        val backend = StoryBackend(cancelOnCall = 1)
        val engine = StoryEngine({ backend }, { Config() }, { "m" })
        assertNull(engine.step(story(), 8192))
    }

    @Test
    fun emptyLineIsRetriedOnce() = runBlocking {
        var calls = 0
        val backend = StoryBackend(line = { _ -> if (calls++ == 0) "Ren: „Ich zuerst.“" else "Haruka nickte." })
        val engine = StoryEngine({ backend }, { Config() }, { "m" })
        val s0 = StoryDirector.apply(story(orchestrate = false), StoryTurn.Narrate(StoryTurn.Phase.OPENING), "Nacht.")
        val s = engine.step(s0, 8192)
        assertNotNull(s)
        assertEquals("Haruka nickte.", s.entries.last().text)
        assertTrue(engine.charsPerToken in 2.0..4.0) // aus den gemeldeten Prompt-Token kalibriert
    }

    // --- Speichern, Export, Kontext ---------------------------------------------------------------------

    @Test
    fun storeRoundTripAndDocx() {
        val dir = Files.createTempDirectory("stories").toFile()
        val store = StoryStore(dir)
        val s = run(story(rounds = 1), StoryBackend()).copy(id = store.newId("Die Brücke"))
        store.save(s)
        assertEquals(s, store.load(s.id))
        assertTrue(store.newId("Die Brücke") != s.id) // belegte Kennung: neue mit Zähler
        val names = ZipInputStream(StoryExport.docx(s).inputStream()).use { zip -> generateSequence { zip.nextEntry?.name }.toList() }
        assertTrue("word/document.xml" in names)
        store.delete(s.id)
        assertNull(store.load(s.id))
    }

    @Test
    fun aStoryFileBringsEverythingBackAsAnEntryOfItsOwn() {
        val store = StoryStore(Files.createTempDirectory("stories").toFile())
        val world = WorldUse("Horror", WorldPresets.horror(true).first, listOf(PatternUse(WorldPresets.horror(true).second.single(), 1, 2)))
        val half = run(story(rounds = 3), StoryBackend(), maxSteps = 5).let { it.copy(id = "bruecke", setup = it.setup.copy(world = world), summary = "Bisher.", summarized = 1) }
        assertFalse(half.finished)
        store.save(half)
        val read = StoryFile.decode("\uFEFF" + StoryFile.encode(half))
        assertEquals(half, read)
        val again = store.import(read, 99)
        assertEquals("bruecke-2", again.id)
        assertEquals(half, store.load("bruecke")) // die vorhandene bleibt, wie sie war
        assertEquals(half.copy(id = "bruecke-2", created = 99), store.load("bruecke-2"))
        assertEquals(StoryDirector.next(half, StoryBudget(8192)), StoryDirector.next(again, StoryBudget(8192))) // es geht an derselben Stelle weiter
        assertEquals("evil", store.import(read.copy(id = "../../evil"), 1).id)
    }

    @Test
    fun aWrongOrNewerStoryFileIsRefused() {
        val good = StoryFile.encode(story(rounds = 1))
        for (bad in listOf("", "Hallo", "{}", "[]", good.take(good.length / 2), """{"format": "aichatmcp-story", "version": 1}"""))
            assertFalse(assertFailsWith<ProjectFileException> { StoryFile.decode(bad) }.newer, bad.take(40))
        assertTrue(assertFailsWith<ProjectFileException> { StoryFile.decode("""{"format": "aichatmcp-story", "version": 2, "project": "anders"}""") }.newer)
        // Buch und Geschichte verwechselt: Die Meldung kann sagen, was es ist
        val book = BookFile.encode(BookProject("b", brief = BookBrief(topic = "Turm")))
        assertEquals(BookFile.format, assertFailsWith<ProjectFileException> { StoryFile.decode(book) }.format)
        assertEquals(StoryFile.format, assertFailsWith<ProjectFileException> { BookFile.decode(good) }.format)
    }

    @Test
    fun contextProbeReadsTheModelListOfTheLlmServer() {
        val list = """{"object":"list","data":[{"id":"OV/Qwen3-14B","alias":"qwen14b","active":true,"context_length":40960,"max_context_length":40960},
            {"id":"OV/Qwen3.5-9B","alias":"qwen9b","active":false,"context_length":262144},{"id":"OV/Qwen3.5-9B","alias":"qwen9b","active":true,"context_length":32768},
            {"id":"gpt-oss:20b","alias":"gpt-oss20b","active":false,"context_length":null}]}"""
        assertEquals(40960, ContextProbe.parseModels(list, "OV/Qwen3-14B"))
        assertEquals(40960, ContextProbe.parseModels(list, "qwen14b"))
        assertEquals(32768, ContextProbe.parseModels(list, "OV/Qwen3.5-9B")) // das laufende Backend zählt
        for (m in listOf("gpt-oss:20b", "anderes", "")) assertNull(ContextProbe.parseModels(list, m), m)
        assertNull(ContextProbe.parseModels("kein json", "qwen14b"))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { ex -> val b = list.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        server.start()
        try {
            assertEquals(40960, ContextProbe.probe("http://127.0.0.1:${server.address.port}/v1", "", "OV/Qwen3-14B"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun contextProbeReadsLmStudioAndLlamaServer() {
        assertEquals(8192, ContextProbe.parse("""{"id":"gemma","state":"loaded","max_context_length":131072,"loaded_context_length":8192}"""))
        assertNull(ContextProbe.parse("""{"id":"gemma","state":"not-loaded","max_context_length":131072}"""))
        assertEquals(4096, ContextProbe.parse("""{"default_generation_settings":{"n_ctx":4096}}"""))
        assertNull(ContextProbe.parse("kein json"))
        assertEquals("http://pc:1234", ContextProbe.root("http://pc:1234/v1/"))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/props") { ex ->
            val body = """{"default_generation_settings":{"n_ctx":16384}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            assertEquals(16384, ContextProbe.probe("http://127.0.0.1:${server.address.port}/v1", "", "gemma"))
        } finally {
            server.stop(0)
        }
        assertNull(ContextProbe.probe("https://api.openai.com/v1", "", "gpt")) // fremde Anbieter werden nicht gefragt
    }
}
