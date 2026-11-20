package app.aurora.companion

import java.util.Calendar
import java.util.TimeZone

/**
 * The arithmetic behind phone health tracking, kept apart from Android so it can be tested:
 * steps from Android's step counter into hourly buckets, screen time, a sleep estimate from when
 * the phone was left alone at night, and when to suggest moving. Estimates, not measurements.
 */
object HealthRules {
    const val HOUR_MS = 3_600_000L
    const val MINUTE_MS = 60_000L
    /** A screen-on stretch at least this long means you were awake (shorter: a glance at a notification). */
    const val AWAKE_SCREEN_MS = 3 * MINUTE_MS
    /** An hour with more steps than this isn't sleep. */
    const val SLEEP_MAX_STEPS_PER_HOUR = 60
    /** Shorter still stretches aren't counted as a night's sleep. */
    const val SLEEP_MIN_MS = 3 * HOUR_MS
    /** The night searched for sleep: from 20:00 the day before to 12:00 on the day. */
    const val NIGHT_FROM_HOUR = 20
    const val NIGHT_TO_HOUR = 12
    /** The move suggestion: after this long with fewer than [STILL_STEPS] steps, between these hours. */
    const val STILL_MS = 2 * HOUR_MS
    const val STILL_STEPS = 100
    const val NUDGE_FROM_HOUR = 9
    const val NUDGE_TO_HOUR = 21

    /**
     * Steps since the last reading of Android's step counter (which counts from the last restart).
     * A smaller number means the phone restarted: everything since then is new. No last reading: 0.
     */
    fun counterDelta(last: Long?, now: Long): Long = when {
        last == null || now < 0 -> 0
        now >= last -> now - last
        else -> now
    }

    /** "2026-11-20T14": the local hour [time] falls in. */
    fun hourKey(time: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone).apply { timeInMillis = time }
        return "%04d-%02d-%02dT%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY))
    }

    fun dayKey(time: Long, zone: TimeZone = TimeZone.getDefault()) = hourKey(time, zone).take(10)

    /** Midnight (local) of the day [time] falls in, plus [days]. */
    fun midnight(time: Long, days: Int = 0, zone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(zone).apply {
            timeInMillis = time
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, days)
        }.timeInMillis

    /**
     * Spreads [steps] counted between [from] and [to] evenly over the hours in between (by time),
     * so a reading that came late (the phone was asleep) doesn't pile everything into one hour.
     * Gaps over a day are put into the last hour only. Returns hour → steps.
     */
    fun spread(from: Long, to: Long, steps: Long, zone: TimeZone = TimeZone.getDefault()): Map<String, Long> {
        if (steps <= 0) return emptyMap()
        if (to <= from || to - from > 24 * HOUR_MS) return mapOf(hourKey(to, zone) to steps)
        val shares = linkedMapOf<String, Long>()
        var t = from
        while (t < to) {
            val hourStart = Calendar.getInstance(zone).apply {
                timeInMillis = t; set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val end = minOf(hourStart + HOUR_MS, to)
            shares[hourKey(t, zone)] = (shares[hourKey(t, zone)] ?: 0) + (end - t)
            t = end
        }
        val total = to - from
        val result = linkedMapOf<String, Long>()
        var given = 0L
        for ((key, ms) in shares) {
            val part = steps * ms / total
            result[key] = part
            given += part
        }
        val last = result.keys.last()
        result[last] = result[last]!! + (steps - given)            // what rounding left goes to the latest hour
        return result.filterValues { it > 0 }
    }

    /** One of Android's screen events, simplified. */
    enum class Screen { ON, OFF, UNLOCK }

    data class Span(val start: Long, val end: Long) {
        val length get() = end - start
    }

    /** Longest believable screen-on stretch without an unlock (the lock screen, a notification). */
    const val GLANCE_MAX_MS = 10 * MINUTE_MS
    /** Longest believable stretch after an unlock, when Android recorded no "off" (some phones miss it). */
    const val USE_MAX_MS = 2 * HOUR_MS

    /**
     * Screen-on stretches from the events (time-ordered); one still on at [now] ends at [now].
     * Some phones (ColorOS seen doing it) don't always record the screen going off, so: a new "on" ends
     * the stretch before it, and a stretch is capped at [GLANCE_MAX_MS] without an unlock or
     * [USE_MAX_MS] with one.
     */
    fun screenSpans(events: List<Pair<Long, Screen>>, now: Long): List<Span> {
        val spans = mutableListOf<Span>()
        var on: Long? = null
        var unlocked = false
        fun close(at: Long) {
            on?.let { start ->
                val end = minOf(at, start + if (unlocked) USE_MAX_MS else GLANCE_MAX_MS)
                if (end > start) spans += Span(start, end)
            }
            on = null
            unlocked = false
        }
        for ((time, kind) in events.sortedBy { it.first }) when (kind) {
            // On again: it went off unrecorded (an "on" a moment after the unlock is the same stretch).
            Screen.ON -> if (on == null || time - on!! > 10_000) { close(time); on = time }
            Screen.OFF -> close(time)
            Screen.UNLOCK -> { if (on == null) on = time; unlocked = true }
        }
        close(now)
        return spans
    }

    /** Minutes of screen time between [from] and [to]. */
    fun screenMinutes(spans: List<Span>, from: Long, to: Long): Int =
        (spans.sumOf { maxOf(0L, minOf(it.end, to) - maxOf(it.start, from)) } / MINUTE_MS).toInt()

    /**
     * The night's sleep, estimated: the longest stretch between [nightFrom] and [nightTo] with no unlock,
     * no screen use of [AWAKE_SCREEN_MS] or more, and no hour with more than [SLEEP_MAX_STEPS_PER_HOUR]
     * steps. [stepsByHour] uses [hourKey]. Null when no stretch reaches [SLEEP_MIN_MS].
     */
    fun sleep(nightFrom: Long, nightTo: Long, events: List<Pair<Long, Screen>>, stepsByHour: Map<String, Long>,
              now: Long, zone: TimeZone = TimeZone.getDefault()): Span? {
        val awake = mutableListOf<Span>()
        awake += screenSpans(events, now).filter { it.length >= AWAKE_SCREEN_MS }
        awake += events.filter { it.second == Screen.UNLOCK }.map { Span(it.first, it.first) }
        var t = nightFrom
        while (t < nightTo) {                                       // busy hours (walking about) count as awake
            if ((stepsByHour[hourKey(t, zone)] ?: 0) > SLEEP_MAX_STEPS_PER_HOUR) awake += Span(t, t + HOUR_MS)
            t += HOUR_MS
        }
        val end = minOf(nightTo, now)
        val stretches = mutableListOf<Span>()
        var free = nightFrom
        for (span in awake.filter { it.end > nightFrom && it.start < end }.sortedBy { it.start }) {
            if (span.start > free) stretches += Span(free, span.start)
            free = maxOf(free, span.end)
        }
        // The stretch running up to "now" counts only once the night is over (you might still be asleep).
        if (end == nightTo && end > free) stretches += Span(free, end)
        // Sleep covers part of 02:00–05:00, so a morning with the phone left on a desk isn't taken for it.
        val core = midnight(nightTo, zone = zone).let { Span(it + 2 * HOUR_MS, it + 5 * HOUR_MS) }
        return stretches.filter { it.length >= SLEEP_MIN_MS && it.start < core.end && it.end > core.start }
            .maxByOrNull { it.length }
    }

    /** Whether to suggest a short walk now: daytime, awake, still for [STILL_MS], not suggested in that time. */
    fun nudgeDue(now: Long, stepsLastTwoHours: Long, usedPhoneRecently: Boolean, lastNudge: Long,
                 zone: TimeZone = TimeZone.getDefault()): Boolean {
        val hour = Calendar.getInstance(zone).apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return hour in NUDGE_FROM_HOUR until NUDGE_TO_HOUR && usedPhoneRecently &&
            stepsLastTwoHours < STILL_STEPS && now - lastNudge >= STILL_MS
    }

    /** "7 h 25 min". */
    fun duration(ms: Long): String {
        val minutes = ms / MINUTE_MS
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }
}
