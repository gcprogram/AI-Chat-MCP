package app.aichatmcp.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RandomCharacterTest {
    private val body = "Eine Frau mit rotem Regenmantel, die nachts Busse fährt und in jeder Pause einen Brief schreibt, den sie nie abschickt. Tova Lind kennt jede Haltestelle."
    private val answer = """
        <think>NAME: falsch</think>**NAME:** Tova Lind
        GENDER: female
        ## DESCRIPTION:
        $body
        PERSONALITY: trocken, neugierig
        SCENARIO: {{user}} steigt nachts ein.
        GREETING: „Endstation, {{user}}. Oder willst du noch eine Runde?“
        EXAMPLES:
        {{user}}: Wohin fährst du?
        {{char}}: Im Kreis.
    """.trimIndent()

    @Test
    fun wishesRuleTheDice() {
        repeat(50) { seed ->
            val real = RandomCharacter.roll(RandomWishes(gender = "male", world = "real"), Random(seed))
            assertEquals(false, real.female); assertFalse(real.fantasy); assertTrue(real.age in 19..78)
            assertTrue(RandomCharacter.roll(RandomWishes(world = "fantasy"), Random(seed)).fantasy)
            assertNull(RandomCharacter.roll(RandomWishes(gender = "diverse"), Random(seed)).female)
        }
        // ohne Vorgaben kommt immer etwas anderes heraus
        val dice = (1..30).map { RandomCharacter.roll(RandomWishes(), Random(it)) }
        assertEquals(30, dice.toSet().size)
        assertTrue(dice.any { it.fantasy } && dice.any { !it.fantasy } && dice.any { it.female == true } && dice.any { it.female == false })
    }

    @Test
    fun promptNamesWishesLanguageAndForbiddenNames() {
        val w = RandomWishes("mutig, Höhenangst", "female", "real", "English")
        val text = RandomCharacter.messages(w, RandomCharacter.roll(w, Random(1)), listOf("Mia")).last().content
        assertTrue("mutig, Höhenangst" in text && "Mia" in text && "Elara" in text && "in English, whatever" in text && "18 or older" in text)
        assertFalse("Wishes of the user" in RandomCharacter.messages(RandomWishes(), RandomCharacter.roll(RandomWishes(), Random(1))).last().content)
    }

    @Test
    fun answerBecomesACompanion() {
        val dice = RandomCharacter.roll(RandomWishes(gender = "male"), Random(3))
        val p = RandomCharacter.parse(answer, RandomWishes(), dice)!!
        assertEquals("Tova Lind", p.name)
        assertEquals("female", p.gender) // das Modell nennt es, der Würfel gilt nur ohne Angabe
        assertTrue(p.description.endsWith("{{char}} kennt jede Haltestelle."))
        assertEquals("Endstation, {{user}}. Oder willst du noch eine Runde?", p.greeting)
        assertEquals("trocken, neugierig", p.personality)
        assertTrue(p.examples.startsWith("{{user}}: Wohin") && p.examples.endsWith("Im Kreis."))
        assertTrue(p.tools.isEmpty() && p.nudgeHours == 0)
        assertEquals("male", RandomCharacter.parse(answer.replace("GENDER: female\n", ""), RandomWishes(), dice)!!.gender)
    }

    @Test
    fun quotesAroundTheWholeGreetingAreRemoved() {
        fun greeting(text: String) =
            RandomCharacter.parse("NAME:\nJuna Wind\nDESCRIPTION:\n${"Sie klettert. ".repeat(10)}\nGREETING:\n$text", RandomWishes(), RandomCharacter.roll(RandomWishes(), Random(1)))!!.greeting
        assertEquals("Hallo du!", greeting("\"Hallo du!\""))
        assertEquals("Hallo du!", greeting("„Hallo du!“"))
        assertEquals("\"Oh, hallo!\" lacht sie. \"Setz dich!\"", greeting("\"Oh, hallo!\" lacht sie. \"Setz dich!\""))
    }

    @Test
    fun wishesReplaceOccupationAndGenderOfTheDice() {
        val w = RandomWishes("mutige Diebin, Höhenangst")
        val dice = RandomCharacter.roll(w, Random(3))
        val text = RandomCharacter.messages(w, dice).last().content
        assertFalse(dice.job in text)
        assertTrue("what the wishes say" in text)
        assertTrue(text.trimEnd().lines().takeLast(2).first().endsWith("mutige Diebin, Höhenangst"))
        assertTrue("- Gender: male\n" in RandomCharacter.messages(w.copy(gender = "male"), RandomCharacter.roll(w.copy(gender = "male"))).last().content)
        assertTrue(dice.job in RandomCharacter.messages(RandomWishes(), dice).last().content)
    }

    @Test
    fun wrongLanguageIsNoticed() {
        val dice = RandomCharacter.roll(RandomWishes(), Random(1))
        val german = RandomCharacter.parse(answer, RandomWishes(), dice)!!
        assertTrue("German (Deutsch)" in RandomCharacter.messages(RandomWishes(), dice).last().content)
        assertFalse(RandomCharacter.wrongLanguage(german, RandomWishes(language = "Deutsch")))
        assertTrue(RandomCharacter.wrongLanguage(german, RandomWishes(language = "English (UK)")))
        val english = german.copy(description = "He is a man who drives the night bus and writes a letter in every break that he never sends to the one he loves.", greeting = "This is the last stop.")
        assertTrue(RandomCharacter.wrongLanguage(english, RandomWishes(language = "Deutsch")))
        assertFalse(RandomCharacter.wrongLanguage(english, RandomWishes(language = "Klingonisch")))
    }

    @Test
    fun uselessAnswersAreRejected() {
        val dice = RandomCharacter.roll(RandomWishes(), Random(1))
        for (bad in listOf("", "Ich kann das nicht.", "NAME: X\nDESCRIPTION: zu kurz", "DESCRIPTION: $body", "<think>NAME: A\nDESCRIPTION: $body")) assertNull(RandomCharacter.parse(bad, RandomWishes(), dice), bad)
    }

    @Test
    fun copyGetsTheNewNameInTheTextsToo() {
        val p = Persona(name = "Lucy Carlyle", description = "Lucy Carlyle ist Agentin. Lucys Degen, Lucy selbst, {{char}}.", greeting = "Ich bin Lucy.", rules = listOf("Lucy lügt nie."), tools = listOf("time"), id = "lucy")
        val copy = Persona.copyAs(p, " Anna Weiss ")
        assertEquals("Anna Weiss", copy.name)
        assertEquals("", copy.id)
        assertEquals("{{char}} ist Agentin. Lucys Degen, Anna selbst, {{char}}.", copy.description)
        assertEquals("Ich bin Anna.", copy.greeting)
        assertEquals(listOf("Anna lügt nie."), copy.rules)
        assertEquals(p.tools, copy.tools)
        // gleicher Name: nur eine neue Kennung; "Oma" ist kein Vorname
        assertEquals(p.description, Persona.copyAs(p, "Lucy Carlyle").description)
        assertEquals("Oma backt.", Persona.copyAs(Persona(name = "Oma Gerda", description = "Oma backt."), "Ute").description)
        assertNotEquals("", exportBaseName("???"))
        assertEquals("A_B_ C", exportBaseName("A/B: C."))
        assertEquals("companion", exportBaseName("  "))
    }
}
