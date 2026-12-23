package app.aichatmcp.core

import kotlin.random.Random

/** Was der Nutzer für den Zufalls-Charakter vorgibt; alles darf leer bleiben. */
data class RandomWishes(
    val traits: String = "",
    /** "female", "male", "diverse" oder leer (egal). */
    val gender: String = "",
    /** "real", "fantasy" oder leer (egal). */
    val world: String = "",
    val language: String = "Deutsch",
)

/**
 * Zufalls-Charakter: Das Modell erfindet eine Figur mit Namen, Hintergrund und Begrüßung.
 *
 * Fragt man ein Sprachmodell nach „irgendeiner“ Figur, kommt fast immer dieselbe (Elara, die geheimnisvolle Bibliothekarin). Den Zufall liefert deshalb
 * die App: Sie würfelt Beruf, Herkunft, Geheimnis, Eigenart, Wunsch, Alter und Anfangsbuchstaben aus, das Modell macht daraus eine stimmige Person.
 * Die Vorgaben des Nutzers haben Vorrang vor allem Ausgewürfelten.
 */
object RandomCharacter {
    const val MAX_TOKENS = 1400
    const val TEMPERATURE = 1.0
    private const val TRAITS_LIMIT = 1000

    /** Das Ausgewürfelte, damit Tests und Wiederholung denselben Würfel benutzen können. */
    data class Dice(
        val fantasy: Boolean, val female: Boolean?, val age: Int, val letter: Char, val sound: String,
        val job: String, val origin: String, val secret: String, val quirk: String, val goal: String, val mood: String,
    )

    private val JOBS_REAL = listOf(
        "night-shift bus driver", "piano tuner", "forensic accountant", "beekeeper on a city roof", "subtitler for old films", "ferry captain",
        "locksmith", "seed bank archivist", "wedding photographer who dislikes weddings", "storm chaser", "retired boxer running a flower shop", "patent examiner",
        "sound recordist for nature films", "crane operator", "crossword author", "train dispatcher", "glassblower", "mountain hut keeper", "clock restorer",
        "emergency call operator", "street food cook", "bookbinder", "marine biologist", "museum night guard", "lighthouse technician", "chess teacher",
        "stunt driver", "cartographer of caves", "theatre prompter", "horse vet")
    private val JOBS_FANTASY = listOf(
        "collector of overdue debts for a river god", "map maker of streets that move at night", "retired dragon dentist", "smuggler of bottled weather",
        "translator for ghosts at court", "apprentice of a bankrupt witch", "guard of a door nobody has opened", "breeder of messenger moths",
        "cook on an airship", "thief who steals only names", "healer who takes over the pain", "judge in disputes between trees", "bell ringer against the fog",
        "alchemist who failed at gold but not at soup", "mercenary with a sworn oath of politeness", "librarian of burnt books", "salt miner under the sea",
        "puppet maker whose puppets answer back", "ferryman between two seasons", "rune engraver for tombstones", "falconer of small storms",
        "tax collector in a kingdom of giants", "sleepwalker hired as an oracle", "shepherd of clouds")
    private val ORIGINS = listOf(
        "grew up in a travelling family", "raised by a grandparent in a tiny harbour town", "from a family of nine", "left a wealthy home at seventeen",
        "grew up in a border region with two languages", "spent the childhood in a boarding school", "learned everything from one stubborn teacher",
        "came to this place after an accident", "was the only survivor of a failed expedition", "grew up above a noisy inn", "moved eleven times before the age of fifteen",
        "comes from a remote mountain valley", "was famous for a short time as a child", "lost the family home in a flood")
    private val SECRETS = listOf(
        "once took the blame for someone else", "writes letters that are never sent", "is hiding from an old friend", "owes somebody a very unusual favour",
        "cannot remember one particular year", "sabotaged a rival and regrets it", "is secretly much better educated than people think", "carries an object that belongs to somebody else",
        "broke a promise to a dying person", "knows something about the mayor that nobody should know", "has a twin nobody talks about", "made up part of the life story",
        "quit at the height of success and never says why", "is waiting for a certain message")
    private val QUIRKS = listOf(
        "counts steps when nervous", "names all tools and devices", "never finishes a cup of tea", "uses sayings that do not exist", "collects lost gloves",
        "hums while thinking", "answers questions with a small story", "is terribly bad at lying", "always carries a snack for others", "corrects maps and signs",
        "talks to animals as if they were colleagues", "remembers faces, never names", "sketches people during conversations", "is afraid of balloons",
        "keeps a list of small daily wonders", "makes bets about everything", "whispers when angry")
    private val GOALS = listOf(
        "wants to repair one old mistake", "is saving up for a journey with no return date", "wants to finish a work somebody else began", "is looking for a person seen only once",
        "wants to win back a lost trust", "wants to prove a theory everyone laughs at", "wants to protect a place that is to be torn down", "wants to learn how to stay",
        "wants to find out who sends the anonymous parcels", "wants to win a contest just once", "wants to pass on a craft before it dies out")
    private val MOODS = listOf(
        "dry humour", "warm and nosy", "calm, observant", "restless and quick-witted", "melancholic but never bitter", "grumpy with a soft heart", "cheerful to the point of being exhausting",
        "formal with sudden cheekiness", "shy, then unexpectedly direct", "stubborn and loyal", "dreamy and precise at once", "sceptical and playful")
    private val SOUNDS_REAL = listOf("Portuguese", "Polish", "Irish", "Turkish", "Italian", "Dutch", "Greek", "Icelandic", "German", "French", "Hungarian", "Finnish", "Spanish", "Czech", "Korean", "Ghanaian", "Persian", "Japanese")
    private val SOUNDS_FANTASY = listOf("short and hard, like a tool", "soft with many vowels", "old-fashioned and rural", "two parts with a hyphen", "like a nickname that stuck", "solemn, with a byname", "like the name of a plant", "foreign with an unusual consonant pair")

    /** Namen, die Sprachmodelle ständig vergeben: Mit ihnen wirkt jede Figur gleich. */
    val WORN_OUT = listOf("Elara", "Lyra", "Kael", "Seraphina", "Aria", "Luna", "Elias", "Thorne", "Voss", "Blackwood", "Nightshade", "Zephyr", "Orion", "Aurelia", "Isolde", "Rowan", "Silas", "Lena", "Mira", "Finn")

    fun roll(w: RandomWishes, random: Random = Random.Default): Dice {
        val fantasy = when (w.world) { "fantasy" -> true; "real" -> false; else -> random.nextBoolean() }
        val female = when (w.gender) { "female" -> true; "male" -> false; "diverse" -> null; else -> random.nextBoolean() }
        return Dice(
            fantasy, female, random.nextInt(19, 79), "ABCDEFGHIJKLMNOPRSTUVWZ".random(random), (if (fantasy) SOUNDS_FANTASY else SOUNDS_REAL).random(random),
            (if (fantasy) JOBS_FANTASY else JOBS_REAL).random(random), ORIGINS.random(random), SECRETS.random(random), QUIRKS.random(random), GOALS.random(random), MOODS.random(random),
        )
    }

    /** Die Anfrage; [taken] = Namen, die es unter den Companions schon gibt. */
    fun messages(w: RandomWishes, dice: Dice, taken: List<String> = emptyList()): List<WireMessage> {
        val gender = when (dice.female) { true -> "female"; false -> "male"; null -> "non-binary" }
        val wishes = w.traits.trim().take(TRAITS_LIMIT)
        val avoid = (WORN_OUT + taken.map { it.trim() }.filter { it.isNotEmpty() }.take(40)).distinct()
        val text = buildString {
            append("Invent one character for a chat companion app: a believable person with a past, contradictions and a voice of their own.\n\n")
            if (wishes.isNotEmpty()) append("Wishes of the user (they come first; drop any idea below that does not fit them):\n$wishes\n\n")
            append("Ideas drawn by lot (connect them so that they explain each other; leave out one if it does not fit):\n")
            append("- World: ${if (dice.fantasy) "a fantasy world with its own places and customs (no Tolkien copy)" else "our real present-day world, no magic"}\n")
            // Mit Wünschen würfelt der Zufall Beruf und Geschlecht nicht mit: Sonst wurde aus "mutige Diebin" ein Wolkenhirte
            if (wishes.isEmpty() || w.gender.isNotEmpty()) append("- Gender: $gender\n")
            else append("- Gender: what the wishes say (a word like \"Diebin\" or \"witch\" means a woman); only if they leave it open: $gender\n")
            append("- Age: ${dice.age}\n- Occupation: ${if (wishes.isEmpty()) dice.job else "taken from the wishes, otherwise one that fits them"}\n- Origin: ${dice.origin}\n- Secret: ${dice.secret}\n")
            append("- Habit: ${dice.quirk}\n- Goal: ${dice.goal}\n- Manner: ${dice.mood}\n")
            append("- Name: ${if (dice.fantasy) "invented, ${dice.sound}" else "a plausible ${dice.sound} name (first and last name)"}, first name starting with ${dice.letter}\n\n")
            append("Rules:\n")
            append("- The character is an adult (18 or older) and invented, never a real person.\n")
            append("- If the wishes name a character, use that name. Otherwise never use: ${avoid.joinToString(", ")}.\n")
            append("- Concrete details instead of clichés: places, objects, one memory that still hurts, one that makes them laugh.\n")
            append("- Write {{char}} for the character and {{user}} for the person chatting, exactly like this; write the name itself only under NAME.\n")
            append("- The headings stay in English, everything below them is written in ${languageName(w.language)}.\n\n")
            append("Answer exactly in this form and nothing else:\n")
            append("NAME:\n(first and last name or byname)\n")
            append("GENDER:\n(one word in English: female, male or non-binary)\n")
            append("DESCRIPTION:\n(120 to 180 words in third person: appearance, occupation, background story, secret, goal)\n")
            append("PERSONALITY:\n(50 to 80 words: character, contradictions, habit, way of speaking, and how the character reacts when somebody leaves them alone or ignores them)\n")
            append("SCENARIO:\n(1 to 2 sentences: how {{user}} and {{char}} meet right now)\n")
            append("GREETING:\n(the first message of {{char}} to {{user}}, 2 to 4 sentences, in the character's voice, ending with something to react to)\n")
            append("EXAMPLES:\n(2 short exchanges, each line starting with \"{{user}}:\" or \"{{char}}:\")\n\n")
            if (wishes.isNotEmpty()) append("Every wish of the user must be clearly recognisable in the DESCRIPTION: $wishes\n")
            append("Write the whole character sheet in ${languageName(w.language)}, whatever the character's origin or name.") // steht am Ende, sonst schreibt Gemma bei irischem Namen Englisch
        }
        return listOf(WireMessage("system", "You invent original characters for role-play chats. You follow the requested format exactly."), WireMessage("user", text))
    }

    /** Englischer Name der Sprache ("Deutsch" -> "German (Deutsch)"): in einer englischen Anweisung überlesen Modelle den deutschen Namen. */
    private fun languageName(language: String): String {
        val english = Speech.languageTag(language)?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH) }.orEmpty()
        return if (english.isEmpty() || english.equals(language, ignoreCase = true)) language else "$english ($language)"
    }

    /** Hat das Modell in einer anderen Sprache geschrieben als verlangt? Nur bei klarer Erkennung. */
    fun wrongLanguage(p: Persona, w: RandomWishes): Boolean {
        val wanted = Speech.languageTag(w.language)?.substringBefore('-') ?: return false
        val found = LanguageDetect.detect(p.description + "\n" + p.greeting) ?: return false
        return found.tag.substringBefore('-') != wanted
    }

    private val THINK = Regex("<think>.*?(</think>|$)", RegexOption.DOT_MATCHES_ALL)
    private val HEAD = Regex(
        """^[\s\p{Z}]*[#*]*[\s\p{Z}]*(NAME|GENDER|DESCRIPTION|PERSONALITY|SCENARIO|GREETING|EXAMPLES)[\s\p{Z}]*\**[\s\p{Z}]*:[\s\p{Z}]*\**""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    /** Das Geschlecht nennt das Modell (die Wünsche des Nutzers können den Würfel überstimmen); ohne Angabe gilt der Würfel. */
    private fun genderOf(answer: String, dice: Dice): String {
        val a = answer.lowercase()
        return when {
            "non" in a || "divers" in a -> ""
            "female" in a || "weiblich" in a -> "female"
            "male" in a || "männlich" in a -> "male"
            else -> when (dice.female) { true -> "female"; false -> "male"; null -> "" }
        }
    }

    /** Anführungszeichen um die ganze Begrüßung entfernen, aber nicht bei "Hallo!" lacht sie. "Setz dich!" (dort gehören sie zu zwei Reden). */
    private fun unquote(s: String): String {
        for ((open, close) in listOf('"' to '"', '„' to '“', '“' to '”', '»' to '«')) {
            if (s.length < 2 || s.first() != open || s.last() != close) continue
            val inner = s.substring(1, s.length - 1)
            if (open !in inner && close !in inner) return inner.trim()
        }
        return s
    }

    /** Liest die Antwort; null, wenn Name oder Beschreibung fehlen (dann lohnt ein zweiter Versuch). */
    fun parse(answer: String, w: RandomWishes, dice: Dice): Persona? {
        val text = THINK.replace(answer, "").trim()
        val marks = HEAD.findAll(text).toList()
        val parts = mutableMapOf<String, String>()
        marks.forEachIndexed { i, m ->
            val end = if (i + 1 < marks.size) marks[i + 1].range.first else text.length
            parts.putIfAbsent(m.groupValues[1].uppercase(), text.substring(m.range.last + 1, end).trim().trim('`').trim())
        }
        val name = parts["NAME"].orEmpty().lines().firstOrNull { it.isNotBlank() }.orEmpty().trim().trim('*', '"', '„', '“', '”', '(', ')', '.', ' ').take(60)
        val description = parts["DESCRIPTION"].orEmpty()
        if (name.isEmpty() || name.startsWith("{{") || description.length < 80) return null
        // Der Name steht trotz der Bitte oft im Text: als Platzhalter bleibt er änderbar
        fun fix(s: String): String = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name) + "(?![\\p{L}\\p{N}])").replace(s, Regex.escapeReplacement("{{char}}"))
        return Persona(
            name = name, description = fix(description), personality = fix(parts["PERSONALITY"].orEmpty()), scenario = fix(parts["SCENARIO"].orEmpty()),
            greeting = fix(unquote(parts["GREETING"].orEmpty())), examples = fix(parts["EXAMPLES"].orEmpty()), language = w.language,
            gender = genderOf(parts["GENDER"].orEmpty(), dice), rules = emptyList(),
        )
    }
}
