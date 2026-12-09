package app.freeraven.capabilities

import java.util.Calendar

/** Pure parsers for tool arguments, kept apart so they can be unit-tested. */
object Parsing {
    private val TIME = Regex("""^\s*(\d{1,2})(?:[:.h](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?\s*$""", RegexOption.IGNORE_CASE)

    /** "07:30", "7.30", "7:30 pm", "7pm", "19h30" → (hour 0–23, minute). */
    fun clockTime(text: String): Pair<Int, Int>? {
        val m = TIME.matchEntire(text) ?: return null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
        val suffix = m.groupValues[3].lowercase().replace(".", "")
        if (minute > 59) return null
        when (suffix) {
            "am" -> { if (hour !in 1..12) return null; if (hour == 12) hour = 0 }
            "pm" -> { if (hour !in 1..12) return null; if (hour != 12) hour += 12 }
            else -> if (hour > 23) return null
        }
        return hour to minute
    }

    private val PART = Regex("""(\d+(?:\.\d+)?)\s*(h|hr|hrs|hours?|m|min|mins|minutes?|s|sec|secs|seconds?)(?![a-z])""", RegexOption.IGNORE_CASE)

    /** "10m", "1h30m", "90s", "5 minutes", "1.5 hours", "00:05:00", or plain seconds → seconds. */
    fun durationSeconds(text: String): Int? {
        val t = text.trim()
        t.toIntOrNull()?.let { return it.takeIf { s -> s > 0 } }
        if (Regex("""^\d{1,2}(:\d{2}){1,2}$""").matches(t)) {
            val p = t.split(':').map { it.toInt() }
            val s = if (p.size == 3) p[0] * 3600 + p[1] * 60 + p[2] else p[0] * 60 + p[1]
            return s.takeIf { it > 0 }
        }
        val parts = PART.findAll(t).toList()
        if (parts.isEmpty()) return null
        // Everything except the matched parts must be filler ("and", spaces, commas).
        val rest = PART.replace(t, "").replace(Regex("""(?i)\band\b|[,\s]"""), "")
        if (rest.isNotEmpty()) return null
        val total = parts.sumOf { m ->
            val n = m.groupValues[1].toDouble()
            when (m.groupValues[2].lowercase().first()) { 'h' -> n * 3600; 'm' -> n * 60; else -> n }
        }
        return total.toInt().takeIf { it > 0 }
    }

    /** 5400 → "1 hour 30 minutes". */
    fun describeSeconds(total: Int): String {
        val parts = listOf(total / 3600 to "hour", total % 3600 / 60 to "minute", total % 60 to "second")
            .filter { it.first > 0 }.map { (n, unit) -> "$n $unit" + if (n == 1) "" else "s" }
        return parts.joinToString(" ").ifEmpty { "0 seconds" }
    }

    private val DAYS = mapOf(
        "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY,
        "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
    )

    /** Monday first, for day ranges. */
    private val WEEK = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    /**
     * "mon,wed,fri", "mon-fri", "monday to friday", "weekdays", "weekends", "every day" →
     * Calendar day constants; null if unreadable (never a silently shorter list).
     */
    fun weekDays(text: String): List<Int>? {
        val t = text.lowercase().trim()
        return when (t) {
            "weekdays", "weekday" -> listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)
            "weekends", "weekend" -> listOf(Calendar.SATURDAY, Calendar.SUNDAY)
            "daily", "every day", "everyday" -> DAYS.values.toList()
            else -> {
                // Ranges: "mon-fri", "mon – fri", "monday to friday", "mon through fri".
                val norm = t.replace(Regex("""\s*(?:-|–|—|\bto\b|\bthrough\b|\bthru\b|\buntil\b)\s*"""), "-")
                val out = mutableListOf<Int>()
                for (token in norm.split(Regex("""[,\s/&]+|\band\b""")).filter { it.isNotEmpty() && it != "-" }) {
                    val ends = token.split('-').filter { it.isNotEmpty() }
                    when (ends.size) {
                        1 -> out += DAYS[dayKey(ends[0]) ?: return null]!!
                        2 -> {
                            val a = WEEK.indexOf(dayKey(ends[0]) ?: return null)
                            val b = WEEK.indexOf(dayKey(ends[1]) ?: return null)
                            var i = a
                            while (true) { out += DAYS.getValue(WEEK[i]); if (i == b) break; i = (i + 1) % 7 }
                        }
                        else -> return null
                    }
                }
                out.distinct().ifEmpty { null }
            }
        }
    }

    /** "monday", "mon", "mondays" → "mon"; null for anything that is not a day name. */
    private fun dayKey(word: String): String? {
        val w = word.trim().removeSuffix("s")
        val key = w.take(3)
        if (key !in DAYS) return null
        val full = WEEKDAY_NAMES.keys.first { it.startsWith(key) }
        // Only the short form or (a prefix of) the full name, so "month" or "sunny" never count as days.
        return key.takeIf { full.startsWith(w) || w == key }
    }

    /**
     * A dialable phone number: optional leading +, then 3–17 digits with spaces, dots,
     * dashes or brackets between them. Returns it without the separators; null for names,
     * USSD/MMI codes (* and #) or anything else, so a call or text only goes to a number
     * the user saw on the approval card.
     */
    fun phoneNumber(text: String): String? {
        val t = text.trim()
        if (!Regex("""^\+?[\d\s.()\-]+$""").matches(t)) return null
        val digits = t.filter { it.isDigit() }
        if (digits.length !in 3..17) return null
        return (if (t.startsWith("+")) "+" else "") + digits
    }

    private val WEEKDAY_NAMES = mapOf(
        "monday" to java.time.DayOfWeek.MONDAY, "tuesday" to java.time.DayOfWeek.TUESDAY, "wednesday" to java.time.DayOfWeek.WEDNESDAY,
        "thursday" to java.time.DayOfWeek.THURSDAY, "friday" to java.time.DayOfWeek.FRIDAY, "saturday" to java.time.DayOfWeek.SATURDAY,
        "sunday" to java.time.DayOfWeek.SUNDAY,
    )

    /**
     * "today", "tomorrow", "yesterday", "2026-11-28", or a weekday. A bare weekday ("friday")
     * is the coming one (today counts), or with [past] the latest one (today counts), for
     * looking back at photos. "next friday" is always ahead, "last friday" always behind.
     */
    fun day(text: String, today: java.time.LocalDate, past: Boolean = false): java.time.LocalDate? {
        var t = text.trim().lowercase().replace(Regex("""\s+"""), " ").removePrefix("on ")
        val dir = when {
            t.startsWith("next ") -> 1
            t.startsWith("last ") || t.startsWith("past ") || t.startsWith("previous ") -> -1
            else -> 0
        }
        t = t.substringAfter(' ').takeIf { dir != 0 } ?: t.removePrefix("this ")
        return when (t) {
            "today", "tonight" -> today
            "tomorrow" -> today.plusDays(1)
            "yesterday" -> today.minusDays(1)
            else -> dayKey(t)?.let { key -> WEEKDAY_NAMES.entries.first { it.key.startsWith(key) }.value }
                ?.let { d ->
                    today.with(when {
                        dir > 0 -> java.time.temporal.TemporalAdjusters.next(d)
                        dir < 0 -> java.time.temporal.TemporalAdjusters.previous(d)
                        past -> java.time.temporal.TemporalAdjusters.previousOrSame(d)
                        else -> java.time.temporal.TemporalAdjusters.nextOrSame(d)
                    })
                }
                ?: runCatching { java.time.LocalDate.parse(t) }.getOrNull()
        }
    }

    /**
     * "2026-11-28 14:30", "2026-11-28T14:30", "tomorrow 9am", "friday at 6:30 pm",
     * "next friday 6pm" → date and time. The day part may be several words.
     */
    fun dateTime(text: String, today: java.time.LocalDate): java.time.LocalDateTime? {
        val t = text.trim().replace(Regex("""(\d)T(\d)"""), "$1 $2").replace(Regex("""(?i)\s+at\s+"""), " ")
            .replace(Regex("""\s+"""), " ")
        runCatching { return java.time.LocalDateTime.parse(t.replace(' ', 'T')) }
        // Try every split point, so "next friday 6:30 pm" reads as "next friday" + "6:30 pm".
        var space = t.indexOf(' ')
        while (space > 0) {
            val date = day(t.substring(0, space), today)
            val time = clockTime(t.substring(space + 1))
            if (date != null && time != null) return date.atTime(time.first, time.second)
            space = t.indexOf(' ', space + 1)
        }
        return null
    }

    /** An alarm time: when it rings, and whether the user asked for tomorrow but the clock app would ring today. */
    data class AlarmTime(val hour: Int, val minute: Int, val tomorrowButToday: Boolean = false)

    /**
     * "07:30", "6:45 pm", "in 20 minutes", "tomorrow 7am", "tonight at 11", "today 18:00" → alarm time.
     * Android's clock app always sets the *next* time of day, so "tomorrow 7am" said at 6am would ring
     * today: [AlarmTime.tomorrowButToday] flags that so the caller can say so instead of guessing.
     */
    fun alarmTime(text: String, now: java.time.LocalDateTime): AlarmTime? {
        var t = text.trim().lowercase().replace(Regex("""\s+"""), " ").removePrefix("at ")
        if (t.startsWith("in ")) {
            val s = durationSeconds(t.removePrefix("in ").removeSuffix(" from now")) ?: return null
            if (s > 86_400) return null
            val at = now.plusSeconds(s.toLong())
            return AlarmTime(at.hour, at.minute)
        }
        var tomorrow = false
        var tonight = false
        for ((word, set) in listOf("tomorrow" to { tomorrow = true }, "tonight" to { tonight = true }, "today" to {})) {
            if (t.startsWith("$word ")) { set(); t = t.removePrefix("$word ").removePrefix("at ").trim() }
        }
        t = t.removeSuffix(" tomorrow").also { if (it != t) tomorrow = true }.removeSuffix(" tonight").removeSuffix(" today").trim()
        var (h, m) = clockTime(t) ?: return null
        // "tonight at 11" means 23:00 unless am/pm was given.
        if (tonight && h in 1..11 && !Regex("""(?i)(am|pm|a\.m\.|p\.m\.)""").containsMatchIn(t)) h += 12
        val ringsToday = java.time.LocalTime.of(h, m).isAfter(now.toLocalTime())
        return AlarmTime(h, m, tomorrowButToday = tomorrow && ringsToday)
    }

    /** The last 9 digits of a phone number, to match it however it was stored (+34 600…, 0600…, 600…). */
    fun numberKey(text: String): String = text.filter { it.isDigit() }.takeLast(9)

    /** True if [address] is one of the numbers in [keys] (compared by their last digits; short codes need 6+). */
    fun sameNumber(address: String, keys: Set<String>): Boolean {
        val k = numberKey(address)
        return k.length >= 6 && keys.any { key -> key.length >= 6 && (k.endsWith(key) || key.endsWith(k)) }
    }

    /** True if [text] names the day in words ("today", "friday"), not as a date. */
    fun isRelativeDay(text: String): Boolean = text.trim().firstOrNull()?.isDigit() != true

    /**
     * Picks the installed app the user meant. Returns all equally good matches, so the
     * model can ask which one when there are several.
     */
    fun <T> bestApps(query: String, apps: List<Pair<String, T>>): List<Pair<String, T>> {
        val q = normalise(query)
        if (q.isEmpty()) return emptyList()
        val labelled = apps.map { normalise(it.first) to it }
        // Exact name, then a word in the name starting with the query ("maps" → Google Maps, Maps.me), then anywhere.
        for (test in listOf<(String) -> Boolean>({ it == q }, { " $it".contains(" $q") }, { q in it })) {
            val hits = labelled.filter { test(it.first) }.map { it.second }
            if (hits.isNotEmpty()) return hits
        }
        return emptyList()
    }

    private fun normalise(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
}
