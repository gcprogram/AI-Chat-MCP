package app.aichatmcp.core.studio

/**
 * Zerlegt einen Fließtext (z. B. ein Buch) in Sätze, die sich gut einsprechen lassen. Gleiche Regeln wie `split_sentences` im
 * Python-Werkzeug (`tools/voice/voicelib.py`), die Erwartungswerte der Tests stammen von dort.
 *
 * Behalten werden Sätze mit [minWords] bis [maxWords] Wörtern ohne Ziffern. Anführungszeichen am Rand fallen weg, Silbentrennung am
 * Zeilenende wird zusammengesetzt, Abkürzungen (z. B., Dr., usw.) und Ordnungszahlen ("am 12. Mai") beenden keinen Satz, Dubletten
 * fallen weg. Zu lange Sätze werden an Semikolon oder Doppelpunkt geteilt, sonst verworfen.
 *
 * Android-Regex ist ICU: Unicode-Buchstaben darum als `\p{L}`, nicht `\w`.
 */
object SentenceSplitter {
    private val ABBREVIATIONS = listOf(
        "z. B.", "z.B.", "d. h.", "d.h.", "u. a.", "u.a.", "usw.", "bzw.", "ca.", "Dr.", "Prof.", "Nr.", "Hr.", "Fr.", "Mr.", "Mrs.", "Ms.",
        "St.", "etc.", "vgl.", "evtl.", "ggf.", "inkl.", "zzgl.", "Str.", "Abb.", "Kap.", "s. o.", "s. u.", "i. d. R.", "e. g.", "i. e.",
    )

    private val HYPHEN_BREAK = Regex("(\\p{L})-\\n(\\p{L})")
    private val PARAGRAPH = Regex("\\n\\s*\\n")
    private val SPACES = Regex("\\s+")
    private val ORDINAL = Regex("(\\p{N})\\.(\\s)")
    private val SENTENCE_END = Regex("(?<=[.!?…])[\"'“”„»«)\\]]*\\s+(?=[\"'“”„»«(\\[]*[A-ZÄÖÜ0-9])")
    private val QUOTES = Regex("[„“”\"»«]")
    private val COMMA_AFTER_QUESTION = Regex("([?!])\\s*,")
    private val CLAUSE_SPLIT = Regex("(?<=[;:])\\s+")
    private val DIGIT = Regex("\\p{N}")
    private val TRAILING_PUNCT = Regex("[;:,]$")
    private val ENDS_SENTENCE = Regex("[.!?…]$")
    private val EDGE = charArrayOf(' ', '\t', '\'', '‚', '‘', '’', '–', '—', '-', '_', '*', '#')

    fun split(text: String, minWords: Int = 4, maxWords: Int = 28): List<String> {
        var t = text.replace("\r\n", "\n").replace("\r", "\n")
        t = HYPHEN_BREAK.replace(t, "$1$2") // Silbentrennung am Zeilenende
        val paragraphs = PARAGRAPH.split(t).map { SPACES.replace(it, " ").trim() }
        val keys = ABBREVIATIONS.mapIndexed { i, abbr -> "\u0001$i\u0001" to abbr }
        val sentences = mutableListOf<String>()
        for (paragraphText in paragraphs) {
            if (paragraphText.isEmpty()) continue
            var paragraph = paragraphText
            for ((key, abbr) in keys) paragraph = paragraph.replace(abbr, key)
            paragraph = ORDINAL.replace(paragraph) { "${it.groupValues[1]}\u0002${it.groupValues[2]}" } // "am 12. Mai": kein Satzende
            for (partText in SENTENCE_END.split(paragraph)) {
                var part = partText
                for ((key, abbr) in keys) part = part.replace(key, abbr)
                sentences += part.replace("\u0002", ".").trim()
            }
        }
        val out = mutableListOf<String>()
        val seen = HashSet<String>()
        for (raw in sentences) {
            var sentence = QUOTES.replace(raw, "")
            sentence = COMMA_AFTER_QUESTION.replace(sentence, "$1") // aus „…?“, sagte sie wird: …? sagte sie
            sentence = SPACES.replace(sentence, " ").trim(*EDGE)
            val pieces = if (wordCount(sentence) > maxWords) CLAUSE_SPLIT.split(sentence).map { it.trim() } else listOf(sentence)
            for (pieceText in pieces) {
                var piece = pieceText
                val words = wordCount(piece)
                if (words < minWords || words > maxWords || DIGIT.containsMatchIn(piece) || piece in seen) continue
                piece = TRAILING_PUNCT.replace(piece, "")
                if (!ENDS_SENTENCE.containsMatchIn(piece)) piece += "."
                seen += piece
                out += piece
            }
        }
        return out
    }

    private fun wordCount(s: String): Int = s.split(' ', '\t', '\n').count { it.isNotEmpty() }
}

/**
 * Erkennt Sätze, die nicht (nur) Deutsch sind, damit sie nicht ins Training für eine deutsche Stimme gelangen: Sprecht man isländische
 * oder englische Sätze ein, lernt das Modell falsche Zuordnungen von Schrift und Laut. Nur ein Hinweis, kein Beweis.
 * Dasselbe in `foreign_reason` in `tools/voice/voicelib.py`.
 */
object ForeignText {
    private val strong = Regex("[þðæœøåǫő]", RegexOption.IGNORE_CASE)
    private val accents = Regex("[áàíìóòúùýâêîôûñ]", RegexOption.IGNORE_CASE) // é bleibt erlaubt (Café)
    private val words = Regex("\\p{L}+")
    private val german = setOf(
        "der", "die", "das", "den", "dem", "des", "ein", "eine", "einer", "einen", "einem", "und", "oder", "aber", "ist", "war", "sind", "waren",
        "ich", "du", "er", "sie", "es", "wir", "ihr", "nicht", "mit", "von", "zu", "auf", "in", "im", "an", "aus", "für", "als", "wie", "wenn",
        "dass", "so", "auch", "noch", "nur", "schon", "sich", "mir", "mich", "dir", "dich", "ihm", "ihn", "bei", "nach", "zum", "zur", "hat", "hatte",
    )
    private val english = setOf(
        "the", "and", "of", "you", "was", "with", "that", "this", "have", "not", "but", "for", "are", "what", "your", "they", "there", "would",
        "could", "from", "his", "her", "she", "he", "were", "been", "will", "into",
    )

    /** Grund, warum der Satz fremdsprachig wirkt, oder null. */
    fun reason(text: String): String? {
        val list = words.findAll(text.lowercase()).map { it.value }.toList()
        val de = list.count { it in german }
        val en = list.count { it in english }
        if (strong.containsMatchIn(text)) return "enthält Buchstaben, die es im Deutschen nicht gibt (${strong.find(text)!!.value})"
        if (list.size >= 3 && accents.containsMatchIn(text) && de == 0) return "wirkt fremdsprachig (Akzentbuchstaben, keine deutschen Wörter)"
        if (en >= 3 && en > de) return "wirkt englisch"
        return null
    }
}
