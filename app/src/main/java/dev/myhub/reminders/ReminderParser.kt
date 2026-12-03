package dev.myhub.reminders

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** What the user said, understood. */
data class ParsedReminder(val at: LocalDateTime, val label: String)

/**
 * Turns spoken text into a time + label, in English or Bulgarian. Pure Kotlin, no Android.
 *
 *   "remind me to call mom at 7:30 pm"   → today/tomorrow 19:30, "call mom"
 *   "wake me up tomorrow at 7"            → tomorrow 07:00
 *   "take out the pizza in 20 minutes"    → now + 20 min
 *   "напомни ми да звънна на мама в 8 вечерта" → 20:00, "звънна на мама"
 *   "аларма утре в 6 и половина"          → tomorrow 06:30
 *
 * "at 7" with no am/pm/morning/evening means the next 7 o'clock coming up (07:00 or 19:00).
 */
object ReminderParser {

    private val NUMBER_WORDS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45, "fifty" to 50,
        "един" to 1, "една" to 1, "едно" to 1, "два" to 2, "две" to 2, "три" to 3, "четири" to 4, "пет" to 5,
        "шест" to 6, "седем" to 7, "осем" to 8, "девет" to 9, "десет" to 10, "единадесет" to 11, "единайсет" to 11,
        "дванадесет" to 12, "дванайсет" to 12, "петнадесет" to 15, "петнайсет" to 15, "двадесет" to 20,
        "двайсет" to 20, "тридесет" to 30, "трийсет" to 30, "четиридесет" to 40, "четирийсет" to 40,
        "четиридесет и пет" to 45, "петдесет" to 50,
    )
    private val NUM = "(\\d{1,3}|" + NUMBER_WORDS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")"
    private fun num(s: String): Int? = s.toIntOrNull() ?: NUMBER_WORDS[s]

    private val WEEKDAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY,
        "понеделник" to DayOfWeek.MONDAY, "вторник" to DayOfWeek.TUESDAY, "сряда" to DayOfWeek.WEDNESDAY,
        "четвъртък" to DayOfWeek.THURSDAY, "петък" to DayOfWeek.FRIDAY, "събота" to DayOfWeek.SATURDAY,
        "неделя" to DayOfWeek.SUNDAY,
    )

    // Separators: \b doesn't work with Cyrillic on Android without (?U), so use explicit edges.
    private const val B = "(?<![\\p{L}\\d])"
    private const val E = "(?![\\p{L}\\d])"

    private val PM = Regex("$B(p\\.?\\s?m\\.?|pm|вечерта|вечер|следобед|след обяд|след обед|in the evening|in the afternoon|this evening|tonight|довечера|през нощта|at night)$E")
    private val AM = Regex("$B(a\\.?\\s?m\\.?|am|сутринта|сутрин|рано сутринта|in the morning|this morning|преди обяд|преди обед)$E")

    private val RELATIVE = Regex(
        "$B(?:(?:in|after|within|for|след|за|до)\\s+)?(?:(half an?|половин)\\s+(hour|час)|$NUM\\s*(minutes?|mins?|min|hours?|hrs?|hr|h|минути|минута|мин|часа|час|ч)" +
            "(?:\\s+(?:and|и)\\s+(?:(a half|половина)|$NUM\\s*(minutes?|mins?|min|минути|минута|мин)))?)$E",
    )

    private val PREFIX = Regex("^(in|after|within|for|след|за|до)\\s")
    private val CLOCK_BEFORE = Regex("(\\d|$B(и|and|в|във|at|по|около|към|half past|quarter past))\\s*$")

    private val DAY_AFTER = Regex("$B(the day after tomorrow|day after tomorrow|вдругиден|в другиден)$E")
    private val TOMORROW = Regex("$B(tomorrow|утре)$E")
    private val TODAY = Regex("$B(today|днес|tonight|довечера)$E")
    private val WEEKDAY = Regex("$B(?:(?:on|next|this|в|във|следващия|следващата|тази|този)\\s+)?(" + WEEKDAYS.keys.joinToString("|") + ")$E")

    private val NOON = Regex("$B(?:at\\s+|в\\s+|по\\s+)?(noon|midday|обед|обяд|midnight|полунощ)$E")
    private val HALF_PAST = Regex("$B(?:at\\s+)?(half past|quarter past|quarter to)\\s+$NUM$E")
    private val CLOCK = Regex("$B(\\d{1,2})\\s?[:.]\\s?(\\d{2})$E")
    private val WITH_MARKER = Regex("$B(\\d{1,2})\\s*(?:o'?clock|часа|час|ч\\.?)?\\s*(?=(?:a\\.?\\s?m\\.?|p\\.?\\s?m\\.?|am|pm)(?![\\p{L}\\d]))")
    private val AT_HOUR = Regex(
        "$B(?:at|around|by|for|в|във|около|към|по|за)\\s+$NUM(?:\\s*(?:o'?clock|часа|час|ч\\.?))?" +
            "(?:\\s+(?:и|and)\\s+(половина|половин|четвърт|half|a half|quarter|$NUM)(?:\\s*(?:минути|минута|мин|minutes?))?" +
            "|\\s+без\\s+(четвърт|$NUM)(?:\\s*(?:минути|минута|мин))?" +
            "|\\s+([0-5]\\d)(?:\\s*(?:минути|минута|мин|minutes?))?)?$E",
    )
    /** "1150" / "730" as speech sometimes writes 11:50 / 7:30 */
    private val HHMM = Regex("$B(?:at|for|в|във|за|около|към|по)\\s+(\\d{1,2})(\\d{2})$E")
    private val BARE_HOUR = Regex("$B(\\d{1,2})\\s*(o'?clock|часа|ч\\.?)$E")

    private val FILLER = listOf(
        "please", "hey google", "ok google", "моля",
        "remind me to", "remind me that", "remind me about", "remind me", "set a reminder for", "set a reminder to",
        "set a reminder", "set an alarm for", "set an alarm", "set alarm for", "set alarm", "wake me up", "wake me",
        "set it for", "set one for", "set it", "set one", "set me", "set", "put", "make",
        "alarm for", "reminder to", "reminder for", "an alarm", "alarm", "reminder", "a reminder",
        "напомни ми да", "напомни ми за", "напомни ми че", "напомни ми", "напомни да", "напомни",
        "сложи аларма за", "сложи аларма", "сложи ми аларма за", "сложи ми аларма", "навий аларма за", "навий аларма",
        "навий ми аларма", "събуди ме", "сложи ми", "сложи я", "сложи", "пусни ми", "пусни", "навий ми", "навий", "напомняне за", "напомняне да", "напомняне", "аларма за", "аларма",
    ).sortedByDescending { it.length }

    fun parse(raw: String, now: LocalDateTime = LocalDateTime.now()): ParsedReminder? {
        val orig = " " + raw.replace('’', '\'').replace(Regex("\\s+"), " ").trim() + " "
        val text = orig.lowercase().takeIf { it.length == orig.length } ?: orig.lowercase()
        val keepCase = text.length == orig.length
        val wake = Regex("$B(wake|събуди|ставане)").containsMatchIn(text)
        val cut = mutableListOf<IntRange>()
        fun mkLabel(): String = cleanLabel(if (keepCase) orig else text, cut)
        fun take(m: MatchResult) { cut += m.range }

        // 1. "in 20 minutes" / "след 2 часа"
        RELATIVE.findAll(text).firstOrNull { m ->
            val v = m.value.trimStart()
            val unit = m.groupValues[4]
            val hoursUnit = unit.startsWith("h") || unit.startsWith("ч")
            val prefixed = PREFIX.containsMatchIn(v)
            when {
                // "аларма за 7 часа" means at 7 o'clock; only "за 10 минути" is relative
                v.startsWith("за") && (hoursUnit || unit.isEmpty()) -> false
                prefixed -> true
                // No "in/for/след": only "10 minutes" counts, and not when it's the minutes of a clock time
                // ("в 7 и 30 минути", "at 7 30 minutes") or an hour ("в 7 часа").
                hoursUnit || m.groupValues[1].isNotEmpty() -> false
                else -> !CLOCK_BEFORE.containsMatchIn(text.substring(0, m.range.first))
            }
        }?.let { m ->
            take(m)
            val g = m.groupValues
            var minutes = 0L
            if (g[1].isNotEmpty()) minutes = 30
            else {
                val n = num(g[3]) ?: return@let
                minutes = if (g[4].startsWith("h") || g[4].startsWith("ч")) n * 60L else n.toLong()
                if (g[5].isNotEmpty()) minutes += 30
                else if (g[6].isNotEmpty()) minutes += num(g[6])?.toLong() ?: 0
            }
            if (minutes <= 0) return null
            return ParsedReminder(now.plusMinutes(minutes).truncatedTo(ChronoUnit.MINUTES), mkLabel())
        }

        // 2. Day
        var day: LocalDate? = null
        DAY_AFTER.find(text)?.let { take(it); day = now.toLocalDate().plusDays(2) }
        if (day == null) TOMORROW.find(text)?.let { take(it); day = now.toLocalDate().plusDays(1) }
        if (day == null) WEEKDAY.find(text)?.let { m ->
            take(m)
            val dow = WEEKDAYS.getValue(m.groupValues[1])
            day = now.toLocalDate().with(TemporalAdjusters.next(dow))
            if (m.value.contains("this") || m.value.contains("тази") || m.value.contains("този")) {
                day = now.toLocalDate().with(TemporalAdjusters.nextOrSame(dow))
            }
        }
        val saidToday = TODAY.find(text)?.also { take(it) } != null

        // 3. Part of day
        val pmMatch = PM.find(text)
        val amMatch = AM.find(text)
        val pm = pmMatch != null || text.contains(" tonight ") || text.contains(" довечера ")
        val am = (amMatch != null || wake) && !pm

        // 4. Time of day
        var hour: Int? = null
        var minute = 0
        var explicit24 = false
        NOON.find(text)?.let { m ->
            take(m); hour = if (m.groupValues[1] in setOf("midnight", "полунощ")) 0 else 12; explicit24 = true
        }
        if (hour == null) HALF_PAST.find(text)?.let { m ->
            val h = num(m.groupValues[2]) ?: return@let
            take(m)
            when (m.groupValues[1]) {
                "half past" -> { hour = h; minute = 30 }
                "quarter past" -> { hour = h; minute = 15 }
                else -> { hour = (h + 23) % 24; minute = 45 }
            }
        }
        if (hour == null) CLOCK.find(text)?.let { m ->
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
            if (h in 0..23 && mi in 0..59) {
                take(m); hour = h; minute = mi; explicit24 = h >= 13 || m.groupValues[1].startsWith("0")
                // also swallow a leading "at"/"в"
                Regex("$B(at|в|във|около|към|по|for|за)\\s*$").find(text.substring(0, m.range.first))?.let { take(it) }
            }
        }
        if (hour == null) HHMM.find(text)?.let { m ->
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
            if (h in 0..23 && mi in 0..59) { take(m); hour = h; minute = mi; explicit24 = h >= 13 }
        }
        if (hour == null) AT_HOUR.find(text)?.let { m ->
            val h = num(m.groupValues[1]) ?: return@let
            if (h !in 0..23) return@let
            take(m); hour = h; explicit24 = h >= 13
            val extra = m.groupValues[2]
            val minus = m.groupValues[4]
            val spokenMinutes = m.groupValues[6]
            when {
                spokenMinutes.isNotEmpty() -> minute = spokenMinutes.toInt()
                extra in setOf("половина", "половин", "half", "a half") -> minute = 30
                extra in setOf("четвърт", "quarter") -> minute = 15
                extra.isNotEmpty() -> minute = num(extra)?.coerceIn(0, 59) ?: 0
                minus.isNotEmpty() -> {
                    val sub = if (minus == "четвърт") 15 else num(minus) ?: 0
                    hour = (h + 23) % 24; minute = 60 - sub.coerceIn(1, 59)
                }
            }
        }
        if (hour == null) WITH_MARKER.find(text)?.let { m -> take(m); hour = m.groupValues[1].toInt() }
        if (hour == null) BARE_HOUR.find(text)?.let { m -> take(m); hour = m.groupValues[1].toInt(); explicit24 = hour!! >= 13 }
        pmMatch?.let { take(it) }
        amMatch?.let { take(it) }

        val h = hour ?: return null
        if (h !in 0..23) return null

        // 5. Resolve am/pm
        val candidates: List<LocalTime> = when {
            explicit24 -> listOf(LocalTime.of(h, minute))
            pm -> listOf(LocalTime.of(if (h < 12) h + 12 else h, minute))
            am -> listOf(LocalTime.of(if (h == 12) 0 else h, minute))
            // nobody means 1–5 at night unless they say so
            h in 1..5 -> listOf(LocalTime.of(h + 12, minute))
            h in 6..12 -> listOf(LocalTime.of(h % 12, minute), LocalTime.of(h % 12 + 12, minute))
            else -> listOf(LocalTime.of(h, minute))
        }

        val at: LocalDateTime = if (day != null) {
            // A named day with an ambiguous hour: 6–11 → morning, 12 → noon (1–5 already became afternoon).
            val t = if (candidates.size == 1) candidates[0]
            else if (h == 12) LocalTime.NOON else candidates[0]
            day!!.atTime(t)
        } else {
            val today = now.toLocalDate()
            val options = candidates.flatMap { listOf(today.atTime(it), today.plusDays(1).atTime(it)) }
                .filter { it.isAfter(now) }
                .filter { !saidToday || it.toLocalDate() == today }
            options.minOrNull() ?: today.plusDays(1).atTime(candidates.last())
        }
        return ParsedReminder(at, mkLabel())
    }

    private fun cleanLabel(text: String, cut: List<IntRange>): String {
        val sb = StringBuilder(text)
        for (r in cut) for (i in r) if (i < sb.length) sb.setCharAt(i, ' ')
        var s = " " + sb.toString().replace(Regex("\\s+"), " ").trim() + " "
        var changed = true
        while (changed) {
            changed = false
            for (f in FILLER) {
                val r = Regex("$B${Regex.escape(f)}$E", RegexOption.IGNORE_CASE)
                val ns = r.replaceFirst(s, " ")
                if (ns != s) { s = ns; changed = true }
            }
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        // dangling words left at the edges after cutting the time out
        val edge = Regex("^(to|for|at|on|that|да|за|в|във|на|че|и|and|me|ми)\\s+|\\s+(to|for|at|on|in|the|да|за|в|във|на|и|and|по|около)$", RegexOption.IGNORE_CASE)
        repeat(3) { s = s.replace(edge, "").trim() }
        s = s.trim(' ', ',', '.', '!', '?', '-')
        return s.replaceFirstChar { it.uppercase() }
    }
}
