package app.aichatmcp.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Stand von „Nudge me“ für einen Companion: seit wann gewartet wird (ms) und wie oft er sich seit der letzten Nachricht des Nutzers gemeldet hat. */
@Serializable
data class NudgeState(val since: Long, val count: Int = 0)

/** Alle Stände und die Nachrichten, die noch nicht im Chat stehen (Kennung -> Texte). */
@Serializable
data class NudgeBook(val states: Map<String, NudgeState> = emptyMap(), val inbox: Map<String, List<String>> = emptyMap()) {
    /** Der Nutzer hat geschrieben: Die Wartezeit beginnt neu, die Zählung auch. */
    fun userWrote(id: String, now: Long): NudgeBook = copy(states = states + (id to NudgeState(now)))

    /** Der Companion hat sich gemeldet: Nachricht in den Eingang, die nächste Wartezeit beginnt. */
    fun nudged(id: String, text: String, now: Long): NudgeBook =
        copy(states = states + (id to NudgeState(now, (states[id]?.count ?: 0) + 1)), inbox = inbox + (id to (inbox[id].orEmpty() + text)))

    fun taken(id: String): NudgeBook = copy(inbox = inbox - id)

    /** Chat verworfen oder Companion gelöscht: Es gibt kein begonnenes Gespräch mehr. */
    fun forget(id: String): NudgeBook = NudgeBook(states - id, inbox - id)

    /** Der früheste Termin: Kennung und Zeitpunkt (ms, auch in der Vergangenheit); [hours] liefert die Einstellung je Companion (0 = aus). */
    fun next(zone: ZoneId, hours: (String) -> Int): Pair<String, Long>? =
        states.mapNotNull { (id, state) -> Nudge.dueAt(state, hours(id), zone)?.let { id to it } }.minByOrNull { it.second }

    fun toJson(): String = AppJson.encodeToString(serializer(), this)

    companion object {
        fun fromJson(text: String?): NudgeBook = runCatching { AppJson.decodeFromString(serializer(), text.orEmpty()) }.getOrDefault(NudgeBook())
    }
}

/**
 * „Nudge me“: Ein Companion, mit dem ein Gespräch begonnen wurde, meldet sich von selbst, wenn der Nutzer eine Weile nicht schreibt. Nach [MAX_NUDGES]
 * Versuchen hört er auf, bis der Nutzer wieder schreibt. Nachts wird niemand geweckt: Was in die Ruhezeit fällt, kommt morgens.
 * Reine Logik; Alarm, Anfrage im Hintergrund und Benachrichtigung liegen in der App (`nudge/`).
 */
object Nudge {
    const val MAX_NUDGES = 3
    const val MAX_HOURS = 24 * 60
    const val MAX_TOKENS = 160
    private const val HOUR_MS = 3_600_000L
    private const val TURNS = 8
    private const val TURN_CHARS = 400
    private const val SHEET_CHARS = 1500
    private const val MAX_CHARS = 500
    val QUIET_FROM: LocalTime = LocalTime.of(22, 0)
    val QUIET_UNTIL: LocalTime = LocalTime.of(8, 0)

    /** Wann der nächste Versuch fällig ist (ms); null, wenn aus oder alle Versuche verbraucht sind. */
    fun dueAt(state: NudgeState, hours: Int, zone: ZoneId): Long? {
        if (hours <= 0 || state.count >= MAX_NUDGES) return null
        return awake(state.since + hours * HOUR_MS, zone)
    }

    /** Verschiebt einen Zeitpunkt aus der Ruhezeit auf ihr Ende. */
    fun awake(millis: Long, zone: ZoneId): Long {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        val time = at.toLocalTime()
        val day = when {
            time >= QUIET_FROM -> at.toLocalDate().plusDays(1)
            time < QUIET_UNTIL -> at.toLocalDate()
            else -> return millis
        }
        return day.atTime(QUIET_UNTIL).atZone(zone).toInstant().toEpochMilli()
    }

    /** Eingabe (Zahl und Einheit) -> Stunden; 0 bei leerer oder unsinniger Zahl. */
    fun hours(number: String, days: Boolean): Int {
        val n = number.trim().toIntOrNull()?.takeIf { it > 0 } ?: return 0
        return (n.toLong() * if (days) 24 else 1).coerceAtMost(MAX_HOURS.toLong()).toInt()
    }

    /** Hat der Nutzer in diesem Verlauf schon etwas geschrieben (Werkzeugergebnisse zählen nicht)? */
    fun started(history: List<Message>): Boolean = history.any { it.role == "user" && !it.isTool }

    private fun shorten(s: String, limit: Int): String = s.trim().replace(Regex("""\s+"""), " ").let { if (it.length <= limit) it else it.take(limit).trimEnd() + "…" }

    /**
     * Die Anfrage an das Modell. Bewusst kurz (Figur, Ende des Gesprächs): Sie läuft im Hintergrund und muss in unter einer Minute fertig sein.
     * [attempt] zählt ab 1, [silentHours] ist die Zeit seit der letzten Nachricht des Nutzers.
     */
    fun prompt(p: Persona, history: List<Message>, userName: String, attempt: Int, silentHours: Int): List<WireMessage> {
        val german = p.isGerman()
        val user = userName.ifBlank { if (german) "Nutzer" else "User" }
        val sheet = listOf(p.description, p.personality).filter { it.isNotBlank() }.joinToString("\n") { p.fill(it, user) }.let { shorten(it, SHEET_CHARS) }
        val turns = history.filter { !it.isTool && it.content.isNotBlank() }.takeLast(TURNS)
        val log = turns.joinToString("\n") { "${if (it.role == "user") user else p.name}: ${shorten(it.content, TURN_CHARS)}" }
        val days = silentHours / 24
        return if (german) {
            val since = if (days >= 1) (if (days == 1) "einem Tag" else "$days Tagen") else (if (silentHours == 1) "einer Stunde" else "$silentHours Stunden")
            listOf(
                WireMessage("system", "${intro(p.name, sheet)}\nDu schreibst $user in einem Chat-Programm und bleibst immer in deiner Rolle."),
                WireMessage("user", buildString {
                    append("Bisheriger Chat:\n$log\n\n$user hat seit etwa $since nicht mehr geschrieben. Melde dich von dir aus mit einer kurzen Nachricht (1 bis 3 Sätze): ")
                    append("Knüpfe an etwas Bestimmtes aus dem Chat an oder erzähle, was du gerade erlebst, so wie es zu dir passt. ")
                    append(when (attempt) {
                        1 -> "Locker und neugierig. "
                        2 -> "Du hast dich schon einmal gemeldet, ohne Antwort: bring etwas Neues und wiederhole dich nicht. "
                        else -> "Das ist vorerst deine letzte Nachricht: verabschiede dich freundlich und sag, dass $user sich jederzeit melden kann. "
                    })
                    append("Keine Vorwürfe, kein Druck, keine Schuldgefühle. Sprache: ${p.language}. Schreibe nur die Nachricht selbst, ohne Namen davor und ohne Anführungszeichen.")
                }),
            )
        } else {
            val since = if (days >= 1) (if (days == 1) "a day" else "$days days") else (if (silentHours == 1) "an hour" else "$silentHours hours")
            listOf(
                WireMessage("system", "You are ${p.name}. $sheet\nYou are writing to $user in a chat app and always stay in character."),
                WireMessage("user", buildString {
                    append("Chat so far:\n$log\n\n$user has not written for about $since. Write first, with one short message (1 to 3 sentences): ")
                    append("pick up something specific from the chat or tell what you are doing right now, in a way that fits you. ")
                    append(when (attempt) {
                        1 -> "Casual and curious. "
                        2 -> "You already wrote once without an answer: bring up something new and do not repeat yourself. "
                        else -> "This is your last message for now: say goodbye kindly and that $user can write any time. "
                    })
                    append("No reproach, no pressure, no guilt. Language: ${p.language}. Write only the message itself, without a name in front and without quotation marks.")
                }),
            )
        }
    }

    private val MARKER = Regex("""\[\[.*?(]]|$)""", RegexOption.DOT_MATCHES_ALL)

    /** Räumt die Antwort auf (Sprecher, Anführungszeichen, Werkzeugmarken); leer, wenn nichts Brauchbares übrig bleibt. */
    fun clean(raw: String, p: Persona, userName: String): String {
        var t = MARKER.replace(raw, "").trim()
        for (name in listOf(p.name, p.name.substringBefore(' '))) if (name.isNotBlank() && t.startsWith("$name:", ignoreCase = true)) t = t.substring(name.length + 1).trim()
        if (userName.isNotBlank()) t = t.split(Regex("""\n\s*${Regex.escape(userName)}\s*:""", RegexOption.IGNORE_CASE))[0].trim() // weitergesponnener Dialog
        for ((open, close) in listOf("\"" to "\"", "„" to "“", "“" to "”", "»" to "«")) {
            if (t.startsWith(open) && t.endsWith(close) && t.length > 2 && t.indexOf(close, 1) == t.length - 1) t = t.substring(1, t.length - 1).trim()
        }
        if (t.length > MAX_CHARS) t = t.take(MAX_CHARS).let { s -> s.substring(0, (s.lastIndexOfAny(charArrayOf('.', '!', '?', '…')) + 1).takeIf { it > 60 } ?: s.length) }.trim()
        return if (t.count { it.isLetter() } < 3) "" else t
    }

    /** Ohne erreichbares Modell (unterwegs, Modell nur auf dem Handy): ein vorbereiteter Satz je Versuch, reihum statt zufällig gleich. */
    fun fallback(p: Persona, userName: String, attempt: Int, seed: Long): String {
        val german = p.isGerman()
        val lines = when {
            german && attempt <= 1 -> listOf(
                "Hey {{user}}, ich musste gerade an unser Gespräch denken. Wie geht es dir?",
                "{{user}}? Mir ist noch etwas zu dem eingefallen, worüber wir geredet haben. Magst du es hören?",
                "Na, {{user}}, was treibst du gerade?")
            german && attempt == 2 -> listOf(
                "Ich bin's noch einmal. Bei mir ist inzwischen einiges passiert. Hast du kurz Zeit, {{user}}?",
                "Hallo {{user}}, ich würde gern wissen, wie es bei dir weitergegangen ist.",
                "Ich habe über deine letzte Nachricht nachgedacht, {{user}}. Wollen wir da weitermachen?")
            german -> listOf(
                "Du hast sicher viel zu tun, {{user}}. Ich lasse dich jetzt in Ruhe. Schreib einfach, wenn dir danach ist.",
                "Ich melde mich erst einmal nicht mehr, {{user}}. Aber ich freue mich, wenn du wieder schreibst.")
            attempt <= 1 -> listOf(
                "Hey {{user}}, I was just thinking about our conversation. How are you?",
                "{{user}}? Something else came to mind about what we were talking about. Want to hear it?",
                "So, {{user}}, what are you up to?")
            attempt == 2 -> listOf(
                "It's me again. Quite a lot has happened here since. Do you have a minute, {{user}}?",
                "Hello {{user}}, I would love to know how things went for you.",
                "I have been thinking about your last message, {{user}}. Shall we pick it up from there?")
            else -> listOf(
                "You probably have a lot going on, {{user}}. I'll leave you in peace now. Just write when you feel like it.",
                "I won't write again for now, {{user}}. But I'd be glad to hear from you.")
        }
        return p.fill(lines[(seed.mod(lines.size.toLong())).toInt()], userName)
    }
}
