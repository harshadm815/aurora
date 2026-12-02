package app.aurora.companion

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.aurora.companion.HealthRules.Screen
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Health tracking on the phone (off until switched on in Control):
 *  - steps: Android's step-counter chip, read every 15 minutes, filed into hourly totals;
 *  - screen time and a sleep estimate: from Android's record of when the screen was on and the phone
 *    unlocked ("Usage access"), never which apps were used;
 *  - an optional suggestion to move after two still hours in the day.
 * Kept on the phone for 30 days and, if allowed, sent to AURORA on the PC so Chat can answer.
 * Estimates for noticing habits, not medical measurements.
 */
object Health {
    private const val TAG = "AURORA.health"
    const val CHANNEL = "health"
    private const val ACTION = "app.aurora.companion.HEALTH_SAMPLE"
    private const val KEEP_DAYS = 30
    private const val NUDGE_ID = 6100

    private fun prefs(context: Context) = Aurora.get(context).prefs

    // ------------------------------------------------------------------ settings

    fun hasStepSensor(context: Context) =
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    val STEP_PERMISSION: String? = if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null

    fun stepsAllowed(context: Context) =
        STEP_PERMISSION == null || context.checkSelfPermission(STEP_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Whether "Usage access" is on for AURORA (Android settings; needed for sleep and screen time). */
    fun usageAllowed(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun on(context: Context) = prefs(context).getBoolean("health_on", false)
    fun setOn(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("health_on", value).apply()
        if (value) { schedule(context); thread(name = "health-first") { sample(context) } } else cancel(context)
    }
    fun option(context: Context, name: String, default: Boolean) = prefs(context).getBoolean("health_$name", default)
    fun setOption(context: Context, name: String, value: Boolean) = prefs(context).edit().putBoolean("health_$name", value).apply()
    fun nudges(context: Context) = option(context, "nudge", false)
    fun sharing(context: Context) = option(context, "share", true)

    fun clear(context: Context) = prefs(context).edit().remove("health_hours").remove("health_days")
        .remove("health_last_count").remove("health_last_time").remove("health_sent").apply()

    // ------------------------------------------------------------------ the 15-minute reading

    private fun alarm(context: Context) = PendingIntent.getBroadcast(context, 61,
        Intent(context, HealthSample::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule(context: Context) {
        if (!on(context)) return
        context.getSystemService(AlarmManager::class.java)?.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES, AlarmManager.INTERVAL_FIFTEEN_MINUTES,
            alarm(context))
    }

    private fun cancel(context: Context) = context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))

    /** Reads the step counter once (waiting up to 5 s) and records the steps since the last reading. */
    fun sample(context: Context) {
        if (!on(context)) return
        if (stepsAllowed(context)) readCounter(context)?.let { record(context, it, System.currentTimeMillis()) }
        if (usageAllowed(context)) summarise(context, System.currentTimeMillis())
        if (nudges(context)) maybeNudge(context, System.currentTimeMillis())
    }

    private fun readCounter(context: Context): Long? {
        val manager = context.getSystemService(SensorManager::class.java) ?: return null
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        var value: Long? = null
        val got = CountDownLatch(1)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) { value = event.values[0].toLong(); got.countDown() }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        // Its own thread for the answer: waiting on the thread the answer would arrive on never ends.
        val looper = android.os.HandlerThread("step-counter").apply { start() }
        try {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, android.os.Handler(looper.looper))
            got.await(5, TimeUnit.SECONDS)
            manager.unregisterListener(listener)
        } finally { looper.quitSafely() }
        return value
    }

    @Synchronized
    fun record(context: Context, count: Long, now: Long) {
        val p = prefs(context)
        val last = if (p.contains("health_last_count")) p.getLong("health_last_count", 0) else null
        val lastTime = p.getLong("health_last_time", now)
        val delta = HealthRules.counterDelta(last, count)
        val hours = hours(context)
        for ((key, steps) in HealthRules.spread(lastTime, now, delta)) hours.put(key, hours.optLong(key) + steps)
        val oldest = HealthRules.dayKey(now - KEEP_DAYS * 86_400_000L)
        val trimmed = JSONObject()
        for (key in hours.keys()) if (key.take(10) >= oldest) trimmed.put(key, hours.getLong(key))
        p.edit().putLong("health_last_count", count).putLong("health_last_time", now)
            .putString("health_hours", trimmed.toString()).apply()
        if (delta > 0) Log.i(TAG, "Steps recorded")                    // never how many: that's yours
    }

    private fun hours(context: Context) = JSONObject(prefs(context).getString("health_hours", "{}")!!)

    fun stepsOn(context: Context, day: String): Long {
        val hours = hours(context)
        var total = 0L
        for (key in hours.keys()) if (key.startsWith(day)) total += hours.getLong(key)
        return total
    }

    private fun stepsSince(context: Context, from: Long, now: Long): Long {
        val hours = hours(context)
        var total = 0L
        var t = from
        while (t < now) { total += hours.optLong(HealthRules.hourKey(t)); t += HealthRules.HOUR_MS }
        return total
    }

    // ------------------------------------------------------------------ screen time and sleep (Usage access)

    private fun screenEvents(context: Context, from: Long, to: Long): List<Pair<Long, Screen>> {
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val list = mutableListOf<Pair<Long, Screen>>()
        val events = manager.queryEvents(from, to) ?: return emptyList()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {      // only these three: never which app was used
                UsageEvents.Event.SCREEN_INTERACTIVE -> list += event.timeStamp to Screen.ON
                UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                UsageEvents.Event.KEYGUARD_SHOWN -> list += event.timeStamp to Screen.OFF      // locked = off
                UsageEvents.Event.KEYGUARD_HIDDEN -> list += event.timeStamp to Screen.UNLOCK
            }
        }
        return list
    }

    /** Works out screen time for today and the last 2 days, and last night's sleep, and keeps them. */
    @Synchronized
    fun summarise(context: Context, now: Long) {
        val days = days(context)
        val from = HealthRules.midnight(now, -2) - 4 * HealthRules.HOUR_MS        // 20:00 three nights ago
        val events = screenEvents(context, from, now)
        val spans = HealthRules.screenSpans(events, now)
        val hourMap = hours(context).let { h -> h.keys().asSequence().associateWith { h.getLong(it) } }
        for (back in 0 downTo -2) {
            val dayStart = HealthRules.midnight(now, back)
            val key = HealthRules.dayKey(dayStart)
            val day = days.optJSONObject(key) ?: JSONObject()
            day.put("screen_minutes", HealthRules.screenMinutes(spans, dayStart, minOf(now, dayStart + 86_400_000L)))
            val night = HealthRules.sleep(dayStart - 4 * HealthRules.HOUR_MS, dayStart + 12 * HealthRules.HOUR_MS,
                events, hourMap, now)
            if (night != null) day.put("sleep_start", night.start).put("sleep_end", night.end)
            else if (now >= dayStart + 12 * HealthRules.HOUR_MS && !day.has("sleep_start")) day.put("sleep_none", true)
            days.put(key, day)
        }
        val oldest = HealthRules.dayKey(now - KEEP_DAYS * 86_400_000L)
        val trimmed = JSONObject()
        for (key in days.keys()) if (key >= oldest) trimmed.put(key, days.getJSONObject(key))
        prefs(context).edit().putString("health_days", trimmed.toString()).apply()
    }

    private fun days(context: Context) = JSONObject(prefs(context).getString("health_days", "{}")!!)

    /** The last [count] days, newest first: date, steps, and (if known) screen minutes and sleep. */
    fun recent(context: Context, count: Int = 7, now: Long = System.currentTimeMillis()): List<JSONObject> {
        val days = days(context)
        return (0 until count).map { back ->
            val key = HealthRules.dayKey(HealthRules.midnight(now, -back))
            val day = days.optJSONObject(key)
            JSONObject().put("date", key).put("steps", stepsOn(context, key)).apply {
                day?.optInt("screen_minutes", -1)?.takeIf { it >= 0 }?.let { put("screen_minutes", it) }
                if (day?.has("sleep_start") == true) put("sleep_start", day.getLong("sleep_start"))
                    .put("sleep_end", day.getLong("sleep_end"))
            }
        }
    }

    // ------------------------------------------------------------------ the move suggestion

    private fun maybeNudge(context: Context, now: Long) {
        val p = prefs(context)
        val usedRecently = usageAllowed(context) &&
            screenEvents(context, now - 30 * HealthRules.MINUTE_MS, now).any { it.second != Screen.OFF }
        if (!HealthRules.nudgeDue(now, stepsSince(context, now - HealthRules.STILL_MS, now), usedRecently,
                p.getLong("health_last_nudge", 0))) return
        p.edit().putLong("health_last_nudge", now).apply()
        channel(context)
        context.getSystemService(NotificationManager::class.java).notify(NUDGE_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Time for a short walk?")
                .setContentText("You've hardly moved for two hours.")
                .setAutoCancel(true)
                .build())
    }

    fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(
            CHANNEL, "Move suggestions", NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "A suggestion to move after two still hours in the day (if you switched it on)." })
    }

    // ------------------------------------------------------------------ to the PC

    /** The last 30 days to send to AURORA on the PC, or null if sharing is off or nothing changed since last time. */
    fun pending(context: Context): JSONObject? {
        if (!on(context) || !sharing(context)) return null
        val body = JSONObject().put("days", JSONArray(recent(context, KEEP_DAYS)))      // all the phone keeps
        return if (body.toString() == prefs(context).getString("health_sent", null)) null else body
    }

    fun sent(context: Context, body: JSONObject) = prefs(context).edit().putString("health_sent", body.toString()).apply()
}

/** The 15-minute reading (and after a restart, via BootReceiver). */
class HealthSample : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        thread(name = "health-sample") {
            try { Health.sample(context) }
            catch (error: Exception) { Log.w("AURORA.health", "Reading: ${error.javaClass.simpleName}") }
            finally { pending.finish() }
        }
    }
}
