package app.aichatmcp.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** „Nudge me“: Termine, Ruhezeit, Zählung, Anfrage und Aufräumen der Antwort. */
class NudgeTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val mia = Persona(name = "Mia Berg", description = "Du bist {{char}}, Fährfrau. Du magst {{user}}.", id = "mia")

    @Test
    fun dueAfterTheChosenTimeAndNeverMoreThanThreeTimes() {
        val start = at("2026-12-23T10:00")
        assertEquals(at("2026-12-23T14:00"), Nudge.dueAt(NudgeState(start), 4, zone))
        assertNull(Nudge.dueAt(NudgeState(start), 0, zone))
        var book = NudgeBook().userWrote("mia", start)
        repeat(3) {
            assertTrue(book.next(zone) { 4 } != null)
            book = book.nudged("mia", "Nachricht ${it + 1}", start + it)
        }
        assertNull(book.next(zone) { 4 })
        assertEquals(listOf("Nachricht 1", "Nachricht 2", "Nachricht 3"), book.inbox["mia"])
        // schreibt der Nutzer wieder, geht es von vorn los; der Eingang bleibt, bis er im Chat steht
        val again = book.userWrote("mia", at("2026-12-24T09:00"))
        assertEquals("mia" to at("2026-12-24T13:00"), again.next(zone) { 4 })
        assertTrue(again.taken("mia").inbox.isEmpty())
        assertEquals(NudgeBook(), again.forget("mia"))
    }

    @Test
    fun unreadCountsUntilTheChatWasSeen() {
        var book = NudgeBook().userWrote("a", 1).userWrote("b", 1).nudged("a", "1", 2).nudged("a", "2", 3).nudged("b", "x", 4)
        assertEquals(mapOf("a" to 2, "b" to 1), book.unread)
        book = book.taken("a") // im Hintergrund in den Chat geholt: noch nicht gelesen
        assertEquals(2, book.unread["a"])
        assertEquals(book, NudgeBook.fromJson(book.toJson()))
        assertEquals(mapOf("b" to 1), book.read("a").unread)
        assertEquals(mapOf("b" to 1), book.userWrote("a", 5).unread)
        assertEquals(mapOf("a" to 2), book.forget("b").unread)
        assertTrue(NudgeBook().nudged("a", "1", 2, seen = true).unread.isEmpty())
        assertTrue(NudgeBook.fromJson("""{"states":{},"inbox":{"a":["alt"]}}""").unread.isEmpty()) // Datei einer älteren Version
    }

    @Test
    fun nightIsQuiet() {
        assertEquals(at("2026-12-24T08:00"), Nudge.dueAt(NudgeState(at("2026-12-23T20:00")), 3, zone))
        assertEquals(at("2026-12-24T08:00"), Nudge.awake(at("2026-12-24T03:30"), zone))
        assertEquals(at("2026-12-24T08:00"), Nudge.awake(at("2026-12-23T22:00"), zone))
        assertEquals(at("2026-12-23T21:59"), Nudge.awake(at("2026-12-23T21:59"), zone))
        assertEquals(at("2026-12-24T08:00"), Nudge.awake(at("2026-12-24T08:00"), zone))
    }

    @Test
    fun earliestCompanionComesFirstAndSwitchedOffOnesNever() {
        val book = NudgeBook().userWrote("a", at("2026-12-23T10:00")).userWrote("b", at("2026-12-23T11:00")).userWrote("c", at("2026-12-23T09:00"))
        val hours = mapOf("a" to 48, "b" to 2, "c" to 0)
        assertEquals("b", book.next(zone) { hours[it] ?: 0 }?.first)
        assertNull(book.next(zone) { 0 })
        assertEquals(book, NudgeBook.fromJson(book.toJson()))
        assertEquals(NudgeBook(), NudgeBook.fromJson("kaputt"))
        assertEquals(NudgeBook(), NudgeBook.fromJson(null))
    }

    @Test
    fun numberAndUnit() {
        assertEquals(6, Nudge.hours("6", false))
        assertEquals(72, Nudge.hours(" 3 ", true))
        assertEquals(Nudge.MAX_HOURS, Nudge.hours("999999", true))
        for (bad in listOf("", "0", "-2", "x", "1.5")) assertEquals(0, Nudge.hours(bad, true))
    }

    @Test
    fun promptKnowsTheChatTheSilenceAndTheAttempt() {
        val history = listOf(Message("user", "Ich habe morgen Prüfung."), Message("assistant", "Du schaffst das!"), Message("user", "geheim", TOOL_RESULT, "x"))
        assertTrue(Nudge.started(history))
        assertFalse(Nudge.started(listOf(Message("user", "x", TOOL_SHOWN, "daily-update"), Message("assistant", "Hallo"))))
        val first = Nudge.prompt(mia, history, "Tom", 1, 48)
        assertTrue("Mia Berg" in first[0].content && "Tom" in first[0].content && "{{" !in first[0].content)
        assertTrue("Tom: Ich habe morgen Prüfung." in first[1].content && "2 Tagen" in first[1].content)
        assertFalse("geheim" in first[1].content)
        // Die Gefühle steigen an, das Wesen bestimmt die Art, und eine Grenze gilt immer
        val stages = (1..3).map { Nudge.prompt(mia, history, "Tom", it, 5)[1].content }
        assertTrue("schwach" in stages[0] && "deutlich" in stages[1] && "am stärksten" in stages[2] && "Beziehung beenden" in stages[2])
        assertTrue("wiederhole nichts" !in stages[0] && "wiederhole nichts" in stages[1])
        assertTrue(stages.all { "Drohe nie" in it && "Sprich nie von Chat" in it })
        val long = mia.copy(description = "Du bist {{char}}. " + "Fluss ".repeat(600), personality = "Alleingelassen wirst du still.")
        assertTrue("Alleingelassen wirst du still." in Nudge.prompt(long, history, "Tom", 1, 5)[0].content)
        val english = Nudge.prompt(mia.copy(language = "English"), history, "Tom", 2, 1)
        assertTrue("an hour" in english[1].content && "first message was left unanswered" in english[1].content)
        assertEquals(listOf("system", "user"), english.map { it.role })
    }

    @Test
    fun answerIsCleaned() {
        assertEquals("Na, wie lief die Prüfung?", Nudge.clean("Mia Berg: „Na, wie lief die Prüfung?“", mia, "Tom"))
        assertEquals("Hallo Tom!", Nudge.clean("Hallo Tom!\nTom: Hi\nMia: …", mia, "Tom"))
        assertEquals("Bis bald.", Nudge.clean("Bis bald. [[mcp:todo-add|x", mia, "Tom"))
        assertEquals("", Nudge.clean(" … ", mia, "Tom"))
        assertTrue(Nudge.clean("Das ist ein Satz mit etwas Inhalt darin. ".repeat(60), mia, "Tom").let { it.length <= 1200 && it.endsWith(".") })
    }

    @Test
    fun fallbackHasNoPlaceholdersInAnyVariant() {
        for (p in listOf(mia, mia.copy(language = "English"))) for (attempt in 1..3) for (seed in -3L..5L) {
            val text = Nudge.fallback(p, "Tom", attempt, seed)
            assertTrue("Tom" in text && "{{" !in text, text)
            assertFalse(Regex("\\b(du|dir|dich|Sie|Ihnen|Ihr)\\b").containsMatchIn(text), text)
        }
        assertTrue((0L..2L).all { s -> (1..3).map { Nudge.fallback(mia, "Tom", it, s).length }.let { it == it.sorted() } })
    }

    @Test
    fun nudgesStaySeparateInTheFileButAreMergedForTheModel() {
        val session = ChatSession(Config(userName = "Tom"), mia)
        session.addUser("Hallo"); session.addAssistant("Hi!"); session.addNudge("Noch da?"); session.addNudge("Bis bald.")
        assertEquals(listOf("user", "assistant"), session.wireHistory().map { it.role })
        assertEquals("Hi!\n\nNoch da?\n\nBis bald.", session.wireHistory().last().content)
        val loaded = ChatLog.fromJson(ChatLog.toJson(session.history, "mia", "Tom")).messages
        assertEquals(session.history.toList(), loaded)
        session.addUser("Ja!")
        assertEquals(listOf("user", "assistant", "user"), session.wireHistory().map { it.role })
        // Das Modell erfährt, dass es vergeblich geschrieben hat; im Verlauf steht nur die Nachricht selbst
        assertTrue(session.wireHistory().last().content.let { "2-mal vergeblich" in it && it.endsWith("\n\nJa!") })
        assertEquals("Ja!", session.history.last().content)
        session.addAssistant("Endlich."); session.addUser("Tut mir leid.")
        assertEquals("Tut mir leid.", session.wireHistory().last().content)
        assertTrue("zurückgewinnen" in Nudge.returnNote(3, "Tom", true) && "zurückgewinnen" !in Nudge.returnNote(1, "Tom", true))
    }
}
