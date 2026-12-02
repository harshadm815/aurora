package app.aurora.companion

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Reminders that ring from the phone itself, so they come even when the PC is off. The phone keeps the
 * upcoming reminders (Sync.kt) and sets an Android alarm for each, [GRACE_MS] after it's due. When the
 * PC announces the reminder first (the usual case), the alarm stays quiet: whichever comes first marks
 * it shown (Offline.markShown).
 *
 * Reminders you make on the phone while the PC is away ("local reminders") ring at the time you asked,
 * with their own alarm numbers (SyncRules.requestCode). They go to the PC too ("reminder_add" in the
 * queue); as soon as the PC accepts one (and gives it its id), the PC's copy rings from then on and the
 * local one goes (handedOver). A pull also drops local ones the PC's list has, or past ones (Sync.remember).
 */
object Alarms {
    const val GRACE_MS = 30_000L
    private const val ACTION = "app.aurora.companion.REMINDER"
    private const val LOCAL = "local-reminders"              // offline-local-reminders.json
    private val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
    private val nextNotification = AtomicInteger(5000)

    fun key(id: Int) = "r$id"

    /** When a reminder ("2026-11-15T18:00", local time) should ring, in ms, or null. */
    fun dueAt(iso: String): Long? = try { synchronized(format) { format.parse(iso.take(16))?.time } } catch (e: Exception) { null }

    private fun intent(context: Context, id: Int, text: String) = PendingIntent.getBroadcast(
        context, id, Intent(context, AlarmReceiver::class.java).setAction(ACTION).putExtra("id", id).putExtra("text", text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Sets alarms for [reminders] (id, text, due) and cancels ones no longer there. */
    fun schedule(context: Context, reminders: JSONArray) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val prefs = Aurora.get(context).prefs
        val before = prefs.getString("alarm_ids", "")!!.split(",").mapNotNull { it.toIntOrNull() }.toSet()
        val now = System.currentTimeMillis()
        val set = mutableSetOf<Int>()
        for (i in 0 until reminders.length()) {
            val r = reminders.getJSONObject(i)
            val id = r.optInt("id")
            val due = dueAt(r.optString("due")) ?: continue
            if (id <= 0 || due + GRACE_MS < now) continue
            val at = due + GRACE_MS
            ring(manager, at, intent(context, id, r.optString("text")))
            set += id
        }
        for (old in before - set) manager.cancel(intent(context, old, ""))
        prefs.edit().putString("alarm_ids", set.joinToString(",")).apply()
    }

    private fun ring(manager: AlarmManager, at: Long, pending: PendingIntent) {
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms())
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
    }

    /** After a restart Android forgets alarms: set them again from the phone's copy (local ones too). */
    fun reschedule(context: Context) {
        schedule(context, Offline.reminders(context))
        for (r in local(context)) setLocal(context, r.optInt("n"), r.optString("text"), localAt(r))
    }

    // ------------------------------------------------------------------ reminders made on the phone

    private fun localIntent(context: Context, n: Int, text: String) = PendingIntent.getBroadcast(
        context, SyncRules.requestCode(n),
        Intent(context, AlarmReceiver::class.java).setAction(ACTION).putExtra("local", n).putExtra("text", text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun setLocal(context: Context, n: Int, text: String, at: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        ring(manager, at, localIntent(context, n, text))
    }

    private fun localAt(r: JSONObject): Long =
        r.optLong("at", 0).takeIf { it > 0 } ?: dueAt(r.optString("due")) ?: 0L

    private fun localItems(context: Context): MutableList<JSONObject> {
        val items = Offline.read(context, LOCAL).optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.toMutableList()
    }

    private fun saveLocal(context: Context, items: List<JSONObject>, last: Int? = null) {
        val data = Offline.read(context, LOCAL).put("items", JSONArray(items))
        if (last != null) data.put("last", last)
        Offline.write(context, LOCAL, data)
    }

    /**
     * A reminder made on the phone while the PC is away: kept here, rung by the phone at [dueMillis], and
     * queued for the PC ("reminder_add"). Check it with Intents.reminderProblem first. Returns its number.
     */
    fun addLocal(context: Context, text: String, dueMillis: Long): Int {
        val clean = SyncRules.oneLine(text, SyncRules.REMINDER_MAX_TEXT).ifEmpty { "Time's up." }
        val due = SyncRules.dueText(dueMillis)
        val op = Offline.newId()
        val n = Offline.locked {
            val items = localItems(context)
            val next = SyncRules.nextNumber(Offline.read(context, LOCAL).optInt("last"), items.map { it.optInt("n") })
            items += JSONObject().put("n", next).put("text", clean).put("due", due)
                .put("made", System.currentTimeMillis() / 1000).put("at", dueMillis).put("op", op)
            saveLocal(context, items, last = next)
            next
        }
        setLocal(context, n, clean, dueMillis)
        Offline.enqueue(context, "reminder_add", JSONObject().put("text", clean).put("due", due), op)
        return n
    }

    /** The reminders made on the phone that haven't rung yet, soonest first ("n", "text", "due", "made"). */
    fun local(context: Context): List<JSONObject> {
        val now = System.currentTimeMillis()
        return localItems(context).filter { localAt(it) + GRACE_MS >= now }.sortedBy { localAt(it) }
    }

    /**
     * Cancels a reminder made on the phone. If the PC hasn't had it yet, it never will; if it has, the
     * PC's copy stays (cancel it there).
     */
    fun cancelLocal(context: Context, n: Int) {
        val op = forgetLocal(context, n)
        if (op != null) Offline.remove(context, op)
        context.getSystemService(AlarmManager::class.java)?.cancel(localIntent(context, n, ""))
    }

    /** Drops local reminder [n] from the list (it rang, or was cancelled). Returns its queue id. */
    internal fun forgetLocal(context: Context, n: Int): String? = Offline.locked {
        val items = localItems(context)
        val gone = items.firstOrNull { it.optInt("n") == n }
        if (gone != null) saveLocal(context, items.filter { it !== gone })
        gone?.optString("op")?.takeIf { it.isNotEmpty() }
    }

    /**
     * The PC accepted the local reminder queued as [op] and gave it [pcId]. Its local alarm is cancelled
     * at once, and the reminder joins the phone's copy of the PC's list under that id, with the phone's
     * own alarm for it ("r<pcId>"), so it rings exactly once: from the PC's announcement or, if the PC
     * is off by then, from the phone. This doesn't wait for the next pull or compare texts.
     */
    fun handedOver(context: Context, op: String, pcId: Int) {
        if (op.isEmpty() || pcId <= 0) return
        val gone: JSONObject = Offline.locked<JSONObject?> {
            val items = localItems(context)
            val item = items.firstOrNull { it.optString("op") == op } ?: return@locked null
            saveLocal(context, items.filter { it !== item })
            val pc = Offline.reminders(context)
            val list = (0 until pc.length()).mapNotNull { pc.optJSONObject(it) }
                .map { SyncRules.PcReminder(it.optInt("id"), it.optString("text"), it.optString("due")) }
            val taken = SyncRules.PcReminder(pcId, item.optString("text"), item.optString("due"))
            if (SyncRules.withTaken(list, taken).size > list.size) {
                Offline.saveReminders(context, JSONArray((0 until pc.length()).map { pc.get(it) } +
                    JSONObject().put("id", pcId).put("text", taken.text).put("due", taken.due)))
            }
            item
        } ?: return
        context.getSystemService(AlarmManager::class.java)?.cancel(localIntent(context, gone.optInt("n"), ""))
        schedule(context, Offline.reminders(context))
    }

    /**
     * Keeps only the local reminders the PC doesn't have yet ([pc]: its pending list, "text" and "due")
     * and that aren't past; the others' alarms are cancelled (the PC's copy rings instead).
     */
    fun settleLocal(context: Context, pc: JSONArray) {
        val pcList = (0 until pc.length()).mapNotNull { pc.optJSONObject(it) }
            .map { it.optString("text") to it.optString("due") }
        val now = System.currentTimeMillis()
        val dropped: List<JSONObject> = Offline.locked {
            val items = localItems(context)
            val rules = items.map {
                SyncRules.LocalReminder(it.optInt("n"), it.optString("text"), it.optString("due"), localAt(it))
            }
            val keep = SyncRules.keepLocal(rules, pcList, now, GRACE_MS).map { it.n }.toSet()
            val (kept, dropped) = items.partition { it.optInt("n") in keep }
            if (dropped.isNotEmpty()) saveLocal(context, kept)
            dropped
        }
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pcTexts = pcList.map { (text, due) -> SyncRules.sameText(text) to due.take(16) }.toSet()
        for (r in dropped) {
            val n = r.optInt("n")
            manager.cancel(localIntent(context, n, ""))
            // Still on the list after its time means it never rang (a ring takes it off the list): Android
            // held the alarm back. Unless the PC has it, it rings now, late, rather than never.
            val past = localAt(r) + GRACE_MS < now
            val text = r.optString("text")
            if (past && (SyncRules.sameText(text) to r.optString("due").take(16)) !in pcTexts &&
                Offline.markShown(context, SyncRules.localKey(n))) remind(context, text)
        }
    }

    /** Shows a reminder: sound, the reminder screen (also over the lock screen), then AURORA says it. */
    fun remind(context: Context, text: String) {
        val id = nextNotification.incrementAndGet()
        val screen = PendingIntent.getActivity(
            context, id, Intent(context, ReminderActivity::class.java)
                .putExtra(ReminderActivity.TEXT, text)
                .putExtra(ReminderActivity.NOTIFICATION, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        LinkService.channels(context)
        val builder = Notification.Builder(context, LinkService.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Reminder")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(screen)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, LinkService.CHANNEL_REMINDERS)
                .setSmallIcon(R.drawable.ic_notify).setContentTitle("AURORA: reminder").build())
        if (LinkService.option(context, "reminder_screen")) builder.setFullScreenIntent(screen, true)
        context.getSystemService(NotificationManager::class.java).notify(id, builder.build())
        if (LinkService.option(context, "speak_reminders")) {
            thread(name = "aurora-say-reminder") {
                Thread.sleep(1500)                              // after the notification sound
                Speech.say(context, "Reminder: $text", alarm = true)
            }
        }
    }
}

/** The phone's own reminder alarm went off: ring unless the PC already announced it (or it already rang). */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", 0)
        val local = intent.getIntExtra("local", 0)
        val text = intent.getStringExtra("text") ?: return
        if (local > 0) {
            // One you made on the phone: it rang, so it leaves the list ("l<n>", so it never rings twice).
            Alarms.forgetLocal(context, local)
            if (Offline.markShown(context, SyncRules.localKey(local))) Alarms.remind(context, text)
            return
        }
        // The PC is probably off (it would have announced it), so no "ring as a call": just the reminder.
        if (id > 0 && Offline.markShown(context, Alarms.key(id))) Alarms.remind(context, text)
    }
}
