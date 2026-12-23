package app.aichatmcp.core

import kotlinx.serialization.Serializable
import java.io.File

/**
 * Welten: wiederverwendbare Plot-Regeln für Geschichten und Bücher.
 *  - Weltregeln: was in dieser Welt immer gilt ("Nur Silber verletzt Werwölfe").
 *  - Plot-Muster: wie ein Handlungsabschnitt typischerweise abläuft, als geordnete Schritte (Geisterbegegnung: Unbehagen, Zeichen, Kälte, …). Ein Muster lässt sich in
 *    einer Geschichte mehrmals einsetzen, jeweils für bestimmte Szenen oder Kapitel ([PatternUse]).
 * Beides schreibt der Nutzer selbst, oder das Modell liest es aus einem Buch heraus ([WorldAnalyst]); jede Aussage trägt dann ein geprüftes Zitat als Beleg.
 */
@Serializable
data class WorldRule(
    val text: String,
    /** Wörtliches Zitat, das wirklich im Buch steht; leer = keins gefunden oder selbst geschrieben. */
    val evidence: String = "",
    /** Steht immer im Prompt; die übrigen nur, wenn sie zum Kapitel oder zur Szene passen (und alle, solange der Platz reicht). */
    val always: Boolean = false,
)

@Serializable
data class PlotStep(val text: String, val evidence: String = "")

@Serializable
data class PlotPattern(
    val name: String,
    /** Wann das Muster beginnt ("jemand betritt nachts ein Spukhaus"). */
    val trigger: String = "",
    val steps: List<PlotStep> = emptyList(),
) {
    /** Schritte aus einem Textfeld (je Zeile einer); unveränderte Zeilen behalten ihren Beleg. Leere Zeilen bleiben, solange man tippt. */
    fun withStepText(text: String): PlotPattern = copy(steps = text.split("\n").map { line -> steps.firstOrNull { it.text == line && line.isNotBlank() } ?: PlotStep(line) })
}

@Serializable
data class PlotWorld(
    val id: String,
    val name: String,
    val created: Long = 0,
    val rules: List<WorldRule> = emptyList(),
    val patterns: List<PlotPattern> = emptyList(),
    /** Bücher, die zu dieser Welt in der Ablage liegen (Dateinamen); ihr Text steht in [WorldStore.bookText]. */
    val books: List<String> = emptyList(),
)

/** Ein Muster im Einsatz: von Szene/Kapitel [from] bis [to] (beide ab 1 gezählt; [to] 0 = bis zum Ende). */
@Serializable
data class PatternUse(val pattern: PlotPattern, val from: Int = 1, val to: Int = 0)

/** Was eine Geschichte oder ein Buch aus einer Welt übernimmt (eine Kopie: spätere Änderungen an der Welt ändern den angefangenen Text nicht). */
@Serializable
data class WorldUse(val name: String = "", val rules: List<WorldRule> = emptyList(), val patterns: List<PatternUse> = emptyList()) {
    val isEmpty: Boolean get() = rules.isEmpty() && patterns.isEmpty()
}

/**
 * Die Auswahl im Formular: eine Welt und die eingesetzten Muster. Solange der Nutzer keine Grenzen einträgt ([manual]), verteilen sie sich passend zur Zahl der
 * Szenen/Kapitel, auch wenn er diese noch ändert.
 */
data class WorldChoice(val worldId: String = "", val picked: List<PatternUse> = emptyList(), val manual: Boolean = false) {
    fun uses(count: Int): List<PatternUse> = if (manual) picked else WorldLogic.spread(picked.map { it.pattern }, count)
    fun add(p: PlotPattern, count: Int): WorldChoice = if (manual) copy(picked = picked + PatternUse(p, 1, count)) else copy(picked = picked + PatternUse(p))
    fun remove(i: Int): WorldChoice = copy(picked = picked.filterIndexed { k, _ -> k != i }).let { if (it.picked.isEmpty()) it.copy(manual = false) else it }
    fun range(i: Int, from: Int, to: Int, count: Int): WorldChoice = copy(picked = uses(count).mapIndexed { k, u -> if (k == i) u.copy(from = from, to = to) else u }, manual = true)

    /** Was in die Geschichte oder das Buch kommt; ohne Welt leer. */
    fun resolve(worlds: List<PlotWorld>, count: Int): WorldUse {
        val w = worlds.firstOrNull { it.id == worldId } ?: return WorldUse()
        return WorldLogic.fix(WorldUse(w.name, w.rules.filter { it.text.isNotBlank() }, uses(count)), count)
    }
}

/** Auswahl und Verteilung ohne Modell: welche Regeln und welche Schritte an einer Stelle zählen. */
object WorldLogic {
    /** Platz für Weltregeln je nach Kontext des Modells (Zeichen). */
    fun ruleChars(contextTokens: Int): Int = when {
        contextTokens <= 4096 -> 500
        contextTokens <= 8192 -> 1200
        else -> 3000
    }

    /** Die Regeln für eine Stelle: alle, wenn sie in [maxChars] passen; sonst zuerst die festen, dann die zu [query] passenden. Reihenfolge wie in der Welt. */
    fun rulesFor(rules: List<WorldRule>, query: String, maxChars: Int): List<WorldRule> {
        val all = rules.filter { it.text.isNotBlank() }
        if (all.sumOf { it.text.length + 3 } <= maxChars) return all
        val s = TextIndex(all.mapIndexed { i, r -> Passage(i, "", r.text) }).scores(query)
        val order = all.indices.sortedWith(compareByDescending<Int> { all[it].always }.thenByDescending { s[it] })
        var used = 0
        return order.filter { i -> (used + all[i].text.length + 3 <= maxChars).also { if (it) used += all[i].text.length + 3 } }.sorted().map { all[it] }
    }

    fun ruleLines(rules: List<WorldRule>): String = rules.joinToString("\n") { "- " + it.text.trim() }

    /**
     * Die Schritte, die in Szene/Kapitel [scene] (ab 0) von [count] dran sind, je Muster. Die Schritte eines Musters verteilen sich gleichmäßig auf seine Szenen;
     * hat es weniger Schritte als Szenen, bleiben einzelne Szenen frei.
     */
    fun stepsFor(uses: List<PatternUse>, scene: Int, count: Int): List<Pair<PlotPattern, List<PlotStep>>> = uses.mapNotNull { u ->
        val steps = u.pattern.steps.filter { it.text.isNotBlank() }
        val last = (if (u.to <= 0) count else u.to).coerceAtLeast(1) - 1
        val first = (u.from.coerceAtLeast(1) - 1).coerceAtMost(last)
        if (steps.isEmpty() || scene !in first..last) return@mapNotNull null
        val scenes = last - first + 1
        val i = scene - first
        val mine = steps.filterIndexed { j, _ -> j * scenes / steps.size == i }
        if (mine.isEmpty()) null else u.pattern to mine
    }

    /** Der Schritt für Beitrag [done] (ab 0) einer Szene mit höchstens [max] Beiträgen: einer nach dem anderen, der letzte bleibt stehen. */
    fun stepNow(steps: List<PlotStep>, done: Int, max: Int): PlotStep? = when {
        steps.isEmpty() -> null
        steps.size > max -> steps[(done * steps.size / max.coerceAtLeast(1)).coerceAtMost(steps.size - 1)]
        else -> steps[done.coerceIn(0, steps.size - 1)]
    }

    private fun sentence(text: String) = text.trim().trimEnd('.', ';')

    /** "Geisterbegegnung: Unbehagen; seltsame Zeichen" für eine Szene; leer, wenn nichts dran ist. */
    fun sceneLine(uses: List<PatternUse>, scene: Int, count: Int): String =
        stepsFor(uses, scene, count).joinToString(" / ") { (p, steps) -> p.name + ": " + steps.joinToString("; ") { sentence(it.text) } }

    /** Überblick für die Planung: je Muster Name, Auslöser, Szenenbereich und alle Schritte. */
    fun overview(uses: List<PatternUse>, count: Int, german: Boolean): String = uses.filter { u -> u.pattern.steps.any { it.text.isNotBlank() } }.joinToString("\n") { u ->
        val to = if (u.to <= 0) count else u.to
        val range = if (german) "Kapitel ${u.from}" + (if (to > u.from) " bis $to" else "") else "chapter ${u.from}" + (if (to > u.from) " to $to" else "")
        "- ${u.pattern.name} ($range" + (if (u.pattern.trigger.isNotBlank()) (if (german) "; beginnt, wenn: " else "; starts when: ") + sentence(u.pattern.trigger) else "") + "): " +
            u.pattern.steps.filter { it.text.isNotBlank() }.joinToString(" → ") { sentence(it.text) }
    }

    /** Verteilt die gewählten Muster nacheinander gleichmäßig auf [count] Szenen (Vorschlag, den der Nutzer ändern kann). */
    fun spread(patterns: List<PlotPattern>, count: Int): List<PatternUse> {
        val n = patterns.size
        if (n == 0) return emptyList()
        return patterns.mapIndexed { i, p ->
            val from = i * count / n + 1
            PatternUse(p, from.coerceAtMost(count.coerceAtLeast(1)), ((i + 1) * count / n).coerceIn(from.coerceAtMost(count.coerceAtLeast(1)), count.coerceAtLeast(1)))
        }
    }

    /** Feste Grenzen, damit später angehängte Szenen die Verteilung nicht verschieben. */
    fun fix(use: WorldUse, count: Int): WorldUse = use.copy(
        patterns = use.patterns.map { u ->
            val from = u.from.coerceIn(1, count.coerceAtLeast(1))
            u.copy(from = from, to = (if (u.to <= 0) count else u.to).coerceIn(from, count.coerceAtLeast(1)))
        },
    )
}

/** Fertige Beispiele zum Ändern, damit man ohne Buch anfangen kann. */
object WorldPresets {
    fun horror(german: Boolean): Pair<List<WorldRule>, List<PlotPattern>> = if (german) Pair(
        listOf(
            WorldRule("Werwölfe heilen von jeder Verletzung in kürzester Zeit; nur Waffen aus Silber verletzen sie ernsthaft."),
            WorldRule("Vampire und Werwölfe sind Todfeinde und hassen einander."),
            WorldRule("Geister sind bei Tag nicht zu sehen; sie erscheinen zur Geisterstunde."),
            WorldRule("Je tiefer die Nacht, desto stärker werden die Geister."),
        ),
        listOf(
            PlotPattern(
                "Geisterbegegnung", "jemand hält sich nachts an einem Ort auf, an dem etwas verborgen ist",
                listOf(
                    "Ein schwaches Unbehagen, für das es keinen Grund gibt", "Mysteriöse Zeichen, die sich noch erklären lassen",
                    "Schwache telekinetische Phänomene: Ein Stift rollt wie magnetisch angezogen auf eine Wand zu, die etwas verbirgt", "Stärkere Phänomene: Eine Tür schlägt zu, Gegenstände fallen",
                    "Plötzliches Frösteln, der Atem gefriert zu Raureif", "Der Geist ist aus der Entfernung zu sehen", "Schockbegegnung: Der Geist steht unmittelbar da, ein Schrei", "Kampf oder Flucht",
                ).map { PlotStep(it) },
            ),
        ),
    ) else Pair(
        listOf(
            WorldRule("Werewolves heal from any wound within moments; only silver weapons seriously hurt them."),
            WorldRule("Vampires and werewolves are mortal enemies and hate each other."),
            WorldRule("Ghosts cannot be seen by day; they appear at the witching hour."),
            WorldRule("The deeper the night, the stronger the ghosts become."),
        ),
        listOf(
            PlotPattern(
                "Ghost encounter", "someone spends the night in a place where something is hidden",
                listOf(
                    "A faint unease without any reason", "Mysterious signs that can still be explained", "Weak telekinetic phenomena: a pen rolls, as if drawn by a magnet, towards a wall that hides something",
                    "Stronger phenomena: a door slams, objects fall", "A sudden chill, breath turns to frost", "The ghost is seen from a distance", "Shock encounter: the ghost stands right there, a scream", "Fight or flight",
                ).map { PlotStep(it) },
            ),
        ),
    )
}

/** Welten im Ordner `worlds/<id>/`: `world.json` und die Texte der Bücher unter `books/`. */
class WorldStore(private val dir: File) {
    private fun folder(id: String) = File(dir, File(id).name)
    private fun books(id: String) = File(folder(id), "books")
    private fun bookFile(id: String, name: String) = File(books(id), name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trimStart('.').take(120).ifEmpty { "buch" } + ".txt")

    fun list(): List<PlotWorld> = dir.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { load(it.name) }.sortedByDescending { it.created }

    fun load(id: String): PlotWorld? = runCatching { AppJson.decodeFromString(PlotWorld.serializer(), File(folder(id), "world.json").readText(Charsets.UTF_8)) }.getOrNull()

    fun save(w: PlotWorld) {
        folder(w.id).mkdirs()
        val target = File(folder(w.id), "world.json")
        val text = AppJson.encodeToString(PlotWorld.serializer(), w)
        val tmp = File(folder(w.id), "world.json.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) { target.writeText(text, Charsets.UTF_8); tmp.delete() }
    }

    fun delete(id: String) {
        if (id.isNotBlank() && File(folder(id), "world.json").exists()) folder(id).deleteRecursively()
    }

    /** Legt ein Buch in die Ablage (gleicher Name: ersetzt) und gibt die Welt mit dem Eintrag zurück. */
    fun addBook(w: PlotWorld, name: String, text: String): PlotWorld {
        books(w.id).mkdirs()
        bookFile(w.id, name).writeText(text, Charsets.UTF_8)
        return w.copy(books = (w.books - name) + name).also(::save)
    }

    fun removeBook(w: PlotWorld, name: String): PlotWorld {
        bookFile(w.id, name).delete()
        return w.copy(books = w.books - name).also(::save)
    }

    fun bookText(w: PlotWorld, name: String): String = runCatching { bookFile(w.id, name).readText(Charsets.UTF_8) }.getOrDefault("")

    /** Alle Bücher der Welt als durchsuchbare Ablage. */
    fun index(w: PlotWorld): TextIndex = TextIndex.of(w.books.map { it.substringBeforeLast('.') to bookText(w, it) })

    fun newId(name: String): String {
        val base = Persona.slugify(name.take(30)).ifEmpty { "welt" }
        var id = base
        var n = 2
        while (folder(id).exists()) id = "$base-${n++}"
        return id
    }
}
