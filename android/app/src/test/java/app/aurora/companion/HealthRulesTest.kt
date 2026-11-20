package app.aurora.companion

import app.aurora.companion.HealthRules.HOUR_MS
import app.aurora.companion.HealthRules.MINUTE_MS
import app.aurora.companion.HealthRules.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HealthRulesTest {
    private val utc = TimeZone.getTimeZone("UTC")

    /** 2026-11-[day] at [hour]:[minute], UTC. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(utc).apply {
        clear(); set(2026, Calendar.NOVEMBER, day, hour, minute)
    }.timeInMillis

    @Test
    fun the_step_counter_survives_a_restart() {
        assertEquals(0, HealthRules.counterDelta(null, 5000))       // the first reading only sets the start
        assertEquals(250, HealthRules.counterDelta(1000, 1250))
        assertEquals(40, HealthRules.counterDelta(9000, 40))        // restarted: counting from 0 again
    }

    @Test
    fun steps_are_spread_over_the_hours_they_were_walked_in() {
        val parts = HealthRules.spread(at(20, 9, 30), at(20, 11, 30), 1200, utc)
        assertEquals(mapOf("2026-11-20T09" to 300L, "2026-11-20T10" to 600L, "2026-11-20T11" to 300L), parts)
        assertEquals(1200L, parts.values.sum())
        assertEquals(mapOf("2026-11-20T09" to 7L), HealthRules.spread(at(20, 9, 0), at(20, 9, 15), 7, utc))
        assertEquals(mapOf("2026-11-22T08" to 50L), HealthRules.spread(at(20, 8), at(22, 8), 50, utc))   // over a day
        assertTrue(HealthRules.spread(at(20, 8), at(20, 9), 0, utc).isEmpty())
    }

    @Test
    fun screen_time_counts_screen_on_minutes() {
        val events = listOf(at(20, 8, 0) to Screen.ON, at(20, 8, 0) to Screen.UNLOCK, at(20, 8, 20) to Screen.OFF,
            at(20, 23, 50) to Screen.ON, at(20, 23, 50) to Screen.UNLOCK, at(21, 0, 10) to Screen.OFF)
        val spans = HealthRules.screenSpans(events, at(21, 9))
        assertEquals(20 + 10, HealthRules.screenMinutes(spans, at(20, 0), at(21, 0)))   // only that day's part
        val stillOn = HealthRules.screenSpans(listOf(at(20, 9) to Screen.ON), at(20, 9, 5))
        assertEquals(5, HealthRules.screenMinutes(stillOn, at(20, 0), at(21, 0)))
    }

    @Test
    fun sleep_is_the_long_quiet_stretch_of_the_night() {
        val events = listOf(
            at(19, 22, 30) to Screen.ON, at(19, 22, 30) to Screen.UNLOCK, at(19, 23, 15) to Screen.OFF,  // reading in bed
            at(20, 3, 0) to Screen.ON, at(20, 3, 0, ) to Screen.OFF,     // a notification lit the screen: still asleep
            at(20, 6, 45) to Screen.UNLOCK, at(20, 6, 46) to Screen.OFF, // awake
        )
        val sleep = HealthRules.sleep(at(19, 20), at(20, 12), events, emptyMap(), now = at(20, 13), zone = utc)!!
        assertEquals(at(19, 23, 15), sleep.start)
        assertEquals(at(20, 6, 45), sleep.end)
        assertEquals("7 h 30 min", HealthRules.duration(sleep.length))
    }

    @Test
    fun walking_about_at_night_breaks_the_sleep() {
        val events = listOf(at(19, 22, 0) to Screen.UNLOCK, at(19, 22, 5) to Screen.OFF,
            at(20, 7, 0) to Screen.UNLOCK)
        val steps = mapOf("2026-11-20T02" to 400L)                   // up and about at 2 in the morning
        val sleep = HealthRules.sleep(at(19, 20), at(20, 12), events, steps, now = at(20, 13), zone = utc)!!
        assertEquals(at(20, 3), sleep.start)                          // 03:00–07:00 is longer than 22:05–02:00
        assertEquals(at(20, 7), sleep.end)
    }

    @Test
    fun a_phone_left_on_the_desk_in_the_morning_is_not_sleep() {
        val events = listOf(at(19, 23, 0) to Screen.UNLOCK, at(19, 23, 30) to Screen.OFF,
            at(20, 1, 0) to Screen.UNLOCK, at(20, 1, 30) to Screen.OFF, at(20, 5, 30) to Screen.UNLOCK,
            at(20, 7, 0) to Screen.UNLOCK, at(20, 7, 10) to Screen.OFF)        // then untouched until noon
        val sleep = HealthRules.sleep(at(19, 20), at(20, 12), events, emptyMap(), now = at(20, 13), zone = utc)!!
        assertEquals(at(20, 1, 30), sleep.start)                      // 4 h at night, not the 4 h 50 min at work
        assertEquals(at(20, 5, 30), sleep.end)
    }

    @Test
    fun a_screen_off_the_phone_forgot_to_record_does_not_hide_the_night() {
        // Seen on an OPPO: "on" at 19:50, the next "off" only at 04:59, though the screen went off.
        val events = listOf(at(19, 19, 50) to Screen.ON, at(19, 22, 40) to Screen.ON, at(19, 22, 40) to Screen.UNLOCK,
            at(20, 4, 59) to Screen.OFF, at(20, 6, 50) to Screen.ON, at(20, 6, 50) to Screen.UNLOCK,
            at(20, 6, 58) to Screen.OFF)
        val spans = HealthRules.screenSpans(events, at(20, 13))
        assertEquals(listOf(10L, 120L, 8L), spans.map { it.length / MINUTE_MS })    // capped, not 9 hours
        val sleep = HealthRules.sleep(at(19, 20), at(20, 12), events, emptyMap(), now = at(20, 13), zone = utc)!!
        assertEquals(at(20, 0, 40), sleep.start)                       // the 2-hour cap after the last unlock
        assertEquals(at(20, 6, 50), sleep.end)
    }

    @Test
    fun an_unlock_just_before_the_screen_on_is_one_stretch() {
        val events = listOf(at(20, 9, 0) to Screen.UNLOCK, at(20, 9, 0) + 2_000 to Screen.ON, at(20, 9, 40) to Screen.OFF)
        assertEquals(40, HealthRules.screenMinutes(HealthRules.screenSpans(events, at(20, 12)), at(20, 0), at(21, 0)))
    }

    @Test
    fun no_sleep_is_guessed_without_a_long_quiet_stretch_or_before_the_night_is_over() {
        val restless = (0 until 16).map { at(19, 20) + it * HOUR_MS to Screen.UNLOCK }
        assertNull(HealthRules.sleep(at(19, 20), at(20, 12), restless, emptyMap(), now = at(20, 13), zone = utc))
        val asleepNow = listOf(at(19, 23, 0) to Screen.UNLOCK)
        assertNull(HealthRules.sleep(at(19, 20), at(20, 12), asleepNow, emptyMap(), now = at(20, 4), zone = utc))
    }

    @Test
    fun a_walk_is_suggested_only_by_day_when_still_and_not_too_often() {
        assertTrue(HealthRules.nudgeDue(at(20, 15), 40, usedPhoneRecently = true, lastNudge = 0, zone = utc))
        assertFalse(HealthRules.nudgeDue(at(20, 15), 900, true, 0, utc))               // walked enough
        assertFalse(HealthRules.nudgeDue(at(20, 23), 0, true, 0, utc))                // night
        assertFalse(HealthRules.nudgeDue(at(20, 15), 0, false, 0, utc))                // not using the phone: maybe away
        assertFalse(HealthRules.nudgeDue(at(20, 15), 0, true, at(20, 14), utc))        // suggested an hour ago
        assertEquals("45 min", HealthRules.duration(45 * MINUTE_MS))
    }
}
