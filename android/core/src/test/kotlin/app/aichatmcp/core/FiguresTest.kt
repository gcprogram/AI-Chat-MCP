package app.aichatmcp.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Antwortet der Reihe nach mit [answers]; die letzte Antwort wiederholt sich. */
private class ListBackend(private val answers: List<String>, private val cancelAt: Int = -1) : LlmBackend {
    val seen = mutableListOf<List<WireMessage>>()
    override fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ): Flow<StreamEvent> = flow {
        val n = seen.size
        seen += messages
        for (piece in answers[minOf(n, answers.lastIndex)].chunked(20)) emit(StreamEvent.Content(piece))
        if (n == cancelAt) cancel.cancel()
    }
}

class FiguresTest {
    private val book = buildString {
        append("Lucy Carlyle stand auf dem Dach und zitterte. Sie hatte Angst vor der Höhe.\n\n")
        append("„Ich gehe da nicht rüber“, sagte Lucy. „Nicht für alles Geld der Welt.“\n\n")
        append("Anthony Lockwood lachte. Er lachte immer, wenn es gefährlich wurde.\n\n")
        repeat(6) { append("Später kam Lockwood zurück und Lucys Blick folgte ihm. Neben Lockwood wirkte Lucy klein.\n\n") }
        append("Lucy Carlyle und Anthony Lockwood gingen schweigend nach Hause.\n\n")
        append("Am Ende stand Lucy allein am Fluss und dachte an das Dach.")
    }

    @Test
    fun mergeJoinsFirstAndLastName() {
        val hits = FigureText.merge(book, listOf("Lucy", "Lucys", "Carlyle", "Lockwood", "Anthony"))
        assertEquals(setOf("Lucy Carlyle", "Anthony Lockwood"), hits.map { it.name }.toSet())
        assertEquals(setOf("Lucy", "Carlyle"), hits.first { it.name == "Lucy Carlyle" }.aliases.toSet())
        assertTrue(hits.zipWithNext().all { (a, b) -> a.count >= b.count })
    }

    @Test
    fun mergeKeepsSiblingsApart() {
        val text = "Fred Weasley kam. George Weasley kam auch. Fred Weasley ging, George Weasley blieb. Die Weasley waren laut."
        val hits = FigureText.merge(text, listOf("Fred", "George", "Weasley"))
        assertEquals(setOf("Fred Weasley", "George Weasley"), hits.map { it.name }.toSet())
        assertTrue(hits.all { "Weasley" !in it.aliases }) // der gemeinsame Nachname zählt für keinen
    }

    @Test
    fun passagesCoverTheWholeBookAndStayInBudget() {
        val filler = (1..200).joinToString("\n\n") { "Absatz $it ohne die Figur, der nur vom Wetter und vom Meer erzählt." + if (it % 20 == 0) " Mara$ wartete.".replace("$", "") else "" }
        val passages = FigureText.passages("Mara war neu hier.\n\n$filler\n\nMara weinte zum Schluss.", listOf("Mara"), 3000, 500)
        assertTrue("neu hier" in passages.first())
        assertTrue(passages.any { "Absatz 160" in it || "Absatz 180" in it || "Schluss" in it })
        assertTrue(passages.sumOf { it.length } <= 3500)
        assertTrue(FigureText.passages("Nur Text.", listOf("Mara"), 3000).isEmpty())
        assertTrue(FigureText.passages("Marathon und Tamara.", listOf("Mara"), 3000).isEmpty())
    }

    @Test
    fun candidatesCountSentenceStartsAndSpeakers() {
        val text = "Elira ran. Elira stopped. \"Go,\" said Elira. Rose laughed. The rose was red. He saw Rose. Rose nodded. Rose said nothing. " +
            "The Tower fell. The Tower burned. The Tower stood. She ran. She fell. He saw She. I’d go. I’d stay. I’d run."
        val c = FigureText.candidates(text)
        assertEquals(setOf("Elira", "Rose"), c.toSet())
        assertEquals("Mara", FigureText.candidates("Haus Haus Haus und Haus und Haus. „Komm“, sagte Mara. Mara lachte. Dann ging Mara.").first())
    }

    @Test
    fun imagesNearTheFigureComeFirst() {
        val far = "Nur Landschaft. ".repeat(150)
        assertEquals(listOf(3, 1, 2), FigureText.imagesFor("[[Bild 1]]\n\n$far\n\n[[Bild 2]]\n\n$far\n\nMara lacht.\n\n[[Bild 3]]\n\nMara geht.", listOf("Mara")))
    }

    @Test
    fun misspelledSectionNamesAreRead() {
        val p = FigurePrompts.parseProfile(sheet.replace("WESEN:", "Weisen:"), "Lucy", "", FigureNotes())
        assertEquals("Sie ist mutig, aber sie fürchtet die Höhe.", p?.character)
    }

    @Test
    fun batchesFitTheContext() {
        val b = FigureText.batches(List(10) { "x".repeat(900) }, 2500)
        assertEquals(5, b.size)
        assertTrue(b.all { it.length <= 2500 })
        assertTrue(FigureText.batchChars(4096) in 5000..8000)
        assertEquals(12_000, FigureText.batchChars(40960))
        assertEquals(2400, FigureText.batchChars(1024))
    }

    @Test
    fun quotesMustBeInTheText() {
        assertTrue(FigureText.quoted("ich gehe da nicht rüber!", book))
        assertTrue(FigureText.quoted("stand auf dem Dach … Angst vor der Höhe", book))
        assertFalse(FigureText.quoted("Ich liebe die Höhe", book))
        assertFalse(FigureText.quoted("", book))
    }

    @Test
    fun parseNotesDropsInventedEvidence() {
        val n = FigurePrompts.parseNotes(
            """
            - **EIGENSCHAFT:** Höhenangst | „Sie hatte Angst vor der Höhe.“
            EIGENSCHAFT: stolz, mutig | Lucy Carlyle stand auf dem Dach
            EIGENSCHAFT: dominant | „Sie befahl allen zu schweigen.“
            FAKT: Sie arbeitet mit Lockwood zusammen.
            SPRUCH: „Nicht für alles Geld der Welt.“
            SPRUCH: „Das habe ich nie gesagt.“
            SPRECHWEISE: knapp und direkt
            Noch etwas Gerede.
            """.trimIndent(), book,
        )
        assertEquals(listOf("Höhenangst", "stolz", "mutig", "dominant"), n.traits.map { it.name })
        assertEquals("Sie hatte Angst vor der Höhe.", n.traits[0].evidence)
        assertEquals("Lucy Carlyle stand auf dem Dach", n.traits[2].evidence)
        assertEquals("", n.traits[3].evidence)
        assertEquals(listOf("Nicht für alles Geld der Welt."), n.sayings)
        assertEquals(1, n.facts.size)
        assertEquals(listOf("knapp und direkt"), n.speech)
    }

    @Test
    fun narrationIsNotASaying() {
        val text = "She was always uncomfortable there. “Go home,” she said. He nodded.\n„Komm her“, rief er. Dann ging er weg.\nPlain \"Stay here\" and more text."
        assertTrue(FigurePrompts.spoken("Go home", text) && FigurePrompts.spoken("Komm her", text) && FigurePrompts.spoken("Stay here", text))
        assertTrue(FigurePrompts.spoken("I never sleep", text))
        assertFalse(FigurePrompts.spoken("She was always uncomfortable", text) || FigurePrompts.spoken("He nodded", text) || FigurePrompts.spoken("Dann ging er weg", text) || FigurePrompts.spoken("and more text", text))
    }

    @Test
    fun articleQuotesAreNotSayings() {
        val article = "Lisbeth tattoos the man who hurt her with \"I am a pig\". In the second film Lisbeth says: \"Everyone has secrets.\""
        val answer = "SAYING: I am a pig\nSAYING: Everyone has secrets.\nSPEECH: I am a pig, nothing more\nSPEECH: short and cold"
        val n = FigurePrompts.parseNotes(answer, article, "Lisbeth Salander")
        assertEquals(listOf("Everyone has secrets."), n.sayings)
        assertEquals(listOf("short and cold"), n.speech)
        assertEquals(2, FigurePrompts.parseNotes(answer, article).sayings.size) // im Buch selbst zählt jeder wörtliche Satz
    }

    @Test
    fun combinePutsFrequentTraitsFirst() {
        val c = FigurePrompts.combine(
            listOf(
                FigureNotes(listOf(FigureTrait("mutig"), FigureTrait("stolz")), listOf("a1", "a2")),
                FigureNotes(listOf(FigureTrait("Stolz", "Beleg")), listOf("b1")),
            ),
        )
        assertEquals("Beleg", c.traits.first().evidence)
        assertEquals(2, c.traits.size)
        assertEquals(listOf("a1", "b1", "a2"), c.facts)
    }

    private val sheet = "BESCHREIBUNG: Lucy ist eine junge Agentin, die mit Lockwood zusammenarbeitet und auf Dächern zittert.\n" +
        "WESEN: Sie ist mutig, aber sie fürchtet die Höhe.\nSPRECHWEISE: Knapp.\nBEGRÜSSUNG: „Was willst du?“"

    @Test
    fun analyzeBuildsAPersona() = runBlocking {
        val backend = ListBackend(listOf("EIGENSCHAFT: Höhenangst | Sie hatte Angst vor der Höhe\nSPRUCH: Nicht für alles Geld der Welt.", "Unsinn", sheet))
        val steps = mutableListOf<Pair<Int, Int>>()
        val p = FigureAnalyst { StepModel(backend, Config(), "m") }.analyze("Lucy", listOf("Lucy", "Carlyle"), "Das Buch", listOf(book), "Deutsch", onStep = { a, b -> steps += a to b })
        assertNotNull(p)
        assertEquals(listOf(1 to 2, 2 to 2), steps)
        assertEquals(3, backend.seen.size) // das unlesbare Blatt wurde noch einmal erfragt
        val persona = p.toPersona("Deutsch", "Aus: Das Buch")
        assertTrue("Höhenangst" in persona.personality && "Sprechweise: Knapp." in persona.personality)
        assertTrue("{{char}}: Nicht für alles Geld der Welt." in persona.examples)
        assertEquals("Was willst du?", persona.greeting)
        assertTrue(persona.tools.isEmpty())
        assertEquals(persona.examples, Persona.fromJson(persona.toJson()).examples)
    }

    @Test
    fun analyzeStopsAndReportsEmptyResults() = runBlocking {
        assertNull(FigureAnalyst { StepModel(ListBackend(listOf(sheet), cancelAt = 0), Config(), "m") }.analyze("Lucy", listOf("Lucy"), "", listOf(book), "Deutsch"))
        assertFailsWith<LlmException> { FigureAnalyst { StepModel(ListBackend(listOf("nichts")), Config(), "m") }.analyze("Lucy", listOf("Lucy"), "", listOf(book), "Deutsch") }
        assertFailsWith<LlmException> { FigureAnalyst { StepModel(ListBackend(listOf("x")), Config(), "m") }.analyze("Lucy", listOf("Lucy"), "", emptyList(), "Deutsch") }
        Unit
    }

    // --- Netz ---------------------------------------------------------------------------------------------------

    private val aniList = """{"data":{"Page":{"characters":[
        {"name":{"full":"Edward Falsch"},"description":"x","image":{"large":"https://s/default.jpg"},"siteUrl":"u1","media":{"nodes":[{"title":{"romaji":"Anderes","english":null}}]}},
        {"name":{"full":"Edward Elric"},"gender":"Male","age":"15","description":"__Family:__ [Alphonse](https://x/12) ~!Spoiler!~\n\nEin Alchemist.","image":{"large":"https://s/ed.png"},"siteUrl":"u2",
         "media":{"nodes":[{"title":{"romaji":"Hagane","english":"Fullmetal Alchemist"}}]}}]}}}"""
    private val wikiHits = """{"query":{"pages":[
        {"title":"Millennium","index":2,"extract":"Eine Reihe mit Lisbeth Salander.","fullurl":"https://w/m","thumbnail":{"source":"https://w/Logo.svg.png"}},
        {"title":"Lisbeth Salander","index":1,"extract":"Eine Hackerin.","fullurl":"https://w/l","thumbnail":{"source":"https://w/l.jpg"}}]}}"""

    @Test
    fun aniListPrefersTheGivenWork() {
        val hits = FigureWeb.parseAniList(aniList, "Fullmetal Alchemist")
        assertEquals("Edward Elric", hits.first().title)
        assertEquals("https://s/ed.png", hits.first().image)
        assertEquals("", hits.last().image)
        assertTrue("Family: Alphonse Spoiler" in hits.first().text && "Age: 15" in hits.first().text)
    }

    @Test
    fun searchKeepsGoingWhenASourceFails() {
        val web = FigureWeb({ url -> if ("//de." in url) wikiHits else throw ToolError("HTTP 503") }, { _, _ -> aniList }, { throw ToolError("Die Suchmaschine verlangt eine Bestätigung") })
        val r = web.search("Lisbeth Salander", "", true)
        assertEquals("Lisbeth Salander", r.hits.first().title)
        assertEquals("", r.hits.first { it.title == "Millennium" }.image) // Logo
        assertEquals(2, r.notes.size)
        assertTrue(r.notes.any { "503" in it } && r.notes.any { "Bestätigung" in it })
    }

    @Test
    fun articleKeepsTheCharacterSections() {
        val page = "Lisbeth Salander ist eine Figur.\n\n== Creation ==\n${"Der Autor dachte nach. ".repeat(5)}\n\n== Character profile ==\n${"Sie ist klein und blass. ".repeat(4)}\n\n" +
            "=== Personality ===\n${"Sie misstraut allen Menschen. ".repeat(4)}\n\n== Reception ==\n${"Kritiker lobten sie. ".repeat(5)}"
        val text = FigureWeb.articleText(page, 5000)
        assertTrue("misstraut" in text && "blass" in text && text.startsWith("Lisbeth"))
        assertFalse("Kritiker" in text || "Der Autor" in text)
        assertTrue(FigureWeb.articleText(page, 300).length <= 340)
    }

    @Test
    fun loadTakesPassagesFromAnArticleAboutTheWork() {
        val page = "Der Roman handelt von vielem.\\n\\nLisbeth Salander ist Hackerin und misstrauisch.\\n\\nDas Wetter in Stockholm ist kalt und grau."
        val web = FigureWeb({ """{"query":{"pages":[{"title":"M","extract":"$page"}]}}""" }, { _, _ -> "" })
        val text = web.load(WebFigure("Millennium", "Wikipedia (de)", "", "", wiki = "de"), "Lisbeth Salander", 2000)
        assertTrue("misstrauisch" in text)
        assertEquals("abc", web.load(WebFigure("X", "Websuche", "", "", text = "abcdef"), "X", 3))
    }

    // --- Companions als Buchfiguren -----------------------------------------------------------------------------

    private val cast = listOf(BookFigure("haruka", "Haruka", "Eine stille Schwertkämpferin. ".repeat(60)), BookFigure("ren", "Ren Sato", "Ein redseliger Dieb."))

    @Test
    fun bookPromptsNameTheGivenFigures() {
        val p = BookProject("b", brief = BookBrief(topic = "Brücke", figures = cast), premise = "Handlung")
        for (prompt in listOf(BookPrompts.premise(p), BookPrompts.characters(p))) {
            val text = prompt.last().content
            assertTrue("- Haruka: Eine stille" in text && "- Ren Sato: Ein redseliger Dieb." in text && "Vorgegebenen Hauptfiguren (Haruka, Ren Sato)".lowercase() in text.lowercase())
            assertTrue(text.length < 6500, "${text.length}")
        }
        assertFalse("Vorgegebene" in BookPrompts.premise(p.copy(brief = p.brief.copy(figures = emptyList()))).last().content)
    }

    @Test
    fun missingFiguresAreNoticed() {
        assertEquals(listOf("Ren Sato"), BookParse.missingFigures("HARUKA wartet. Rennen hilft nicht.".replace("Rennen", "Laufen"), cast))
        assertTrue(BookParse.missingFigures("Harukas Schwert und Sato", cast).isEmpty())
    }

    @Test
    fun oldBooksWithoutFiguresStillLoad() {
        assertTrue(AppJson.decodeFromString(BookBrief.serializer(), """{"topic":"x"}""").figures.isEmpty())
    }
}
