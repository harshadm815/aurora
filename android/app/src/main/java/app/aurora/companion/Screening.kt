package app.aurora.companion

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Call screening (Approach A, as far as Android 10 allows an ordinary app):
 *
 * - While the phone rings, AURORA texts the caller (everyone except the family contacts you chose)
 *   asking what the call is about, and shows a notification.
 * - When the caller texts back within an hour, their words are shown in that notification. They're
 *   shown, never followed: AURORA does nothing because of what a reply says.
 * - When you don't take a call from one of your contacts (missed or declined), AURORA texts them that
 *   you'll talk to them when you're free.
 *
 * AURORA never answers, hears or records the call, and every text says it's from AURORA, an automated
 * assistant. Texts are ordinary SMS from the SIM the call came in on. The log keeps no numbers or text.
 */
object Screening {
    private const val TAG = "AURORA.screen"
    const val CHANNEL = "call_screening"
    private const val SENT = "app.aurora.companion.SCREEN_SMS_SENT"
    private const val KEEP_DAYS = 7
    private const val KEEP_ENTRIES = 40

    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_PHONE_STATE,      // that the phone is ringing, answered or idle
        Manifest.permission.READ_CALL_LOG,         // the ringing call's number (Android 10)
        Manifest.permission.READ_CONTACTS,         // who it is, and whether they're family
        Manifest.permission.SEND_SMS,              // the two texts
        Manifest.permission.RECEIVE_SMS,           // the caller's reply, shown in the notification
    )

    private fun prefs(context: Context) = Aurora.get(context).prefs
    private val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private fun today() = synchronized(day) { day.format(Date()) }

    // ------------------------------------------------------------------ settings

    fun permitted(context: Context) = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    fun switchedOn(context: Context) = prefs(context).getBoolean("screen_on", false)
    fun enabled(context: Context) = switchedOn(context) && permitted(context)
    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean("screen_on", on).apply()

    fun wording(context: Context, kind: CallRules.Kind): String =
        prefs(context).getString("screen_text_${kind.name}", null) ?: CallRules.text(null, kind)
    fun setWording(context: Context, kind: CallRules.Kind, text: String) =
        prefs(context).edit().putString("screen_text_${kind.name}", text.trim().ifEmpty { null }).apply()

    data class Contact(val key: String, val name: String)

    fun family(context: Context): List<Contact> {
        val list = JSONArray(prefs(context).getString("screen_family", "[]"))
        return (0 until list.length()).map { list.getJSONObject(it).let { c -> Contact(c.getString("key"), c.optString("name")) } }
    }

    private fun saveFamily(context: Context, people: List<Contact>) = prefs(context).edit().putString("screen_family",
        JSONArray(people.map { JSONObject().put("key", it.key).put("name", it.name) }).toString()).apply()

    fun addFamily(context: Context, person: Contact) = saveFamily(context, family(context).filter { it.key != person.key } + person)
    fun removeFamily(context: Context, key: String) = saveFamily(context, family(context).filter { it.key != key })

    /** The contact a picker returned (a Contacts content URI), or null. */
    fun picked(context: Context, uri: Uri): Contact? = try {
        context.contentResolver.query(uri, arrayOf(ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.DISPLAY_NAME),
            null, null, null)?.use { c -> if (c.moveToFirst()) Contact(c.getString(0), c.getString(1) ?: "") else null }
    } catch (error: Exception) { null }

    /** Who [number] is in your contacts, or null. */
    fun lookup(context: Context, number: String): Contact? = try {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.LOOKUP_KEY, ContactsContract.PhoneLookup.DISPLAY_NAME),
            null, null, null)?.use { c -> if (c.moveToFirst()) Contact(c.getString(0) ?: "", c.getString(1) ?: "") else null }
    } catch (error: Exception) { null }

    // ------------------------------------------------------------------ the log of screened calls (on this phone only)

    fun recent(context: Context): List<JSONObject> {
        val list = JSONArray(prefs(context).getString("screen_log", "[]"))
        return (0 until list.length()).map { list.getJSONObject(it) }.reversed()
    }

    @Synchronized
    private fun update(context: Context, id: Int, change: (JSONObject) -> Unit): JSONObject? {
        val list = JSONArray(prefs(context).getString("screen_log", "[]"))
        var found: JSONObject? = null
        for (i in 0 until list.length()) if (list.getJSONObject(i).optInt("id") == id) found = list.getJSONObject(i)
        found?.let(change)
        prefs(context).edit().putString("screen_log", list.toString()).apply()
        return found
    }

    @Synchronized
    private fun add(context: Context, entry: JSONObject) {
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        val list = JSONArray(prefs(context).getString("screen_log", "[]"))
        val kept = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optLong("at") >= cutoff } + entry
        prefs(context).edit().putString("screen_log", JSONArray(kept.takeLast(KEEP_ENTRIES)).toString()).apply()
    }

    fun clearLog(context: Context) = prefs(context).edit().remove("screen_log").apply()

    /** Texts sent today ("KIND:+91…") and how many. */
    private fun sentToday(context: Context): Set<String> {
        val stored = prefs(context).getString("screen_sent", "")!!.split("|")
        return if (stored.firstOrNull() == today()) stored.drop(1).toSet() else emptySet()
    }

    @Synchronized
    private fun markSent(context: Context, key: String) =
        prefs(context).edit().putString("screen_sent", (listOf(today()) + sentToday(context) + key).joinToString("|")).apply()

    // ------------------------------------------------------------------ the call (CallWatch below sends these)

    @Synchronized
    fun ringing(context: Context, number: String?, subscription: Int) {
        if (!enabled(context)) return
        val current = prefs(context).getString("screen_call", null)?.let { JSONObject(it) }
        if (current != null && current.optString("number") == (number ?: "") &&
            System.currentTimeMillis() - current.optLong("at") < 120_000) return              // the same ring, told twice
        val contact = number?.takeIf { it.isNotBlank() }?.let { lookup(context, it) }
        val family = contact != null && family(context).any { it.key == contact.key }
        val id = prefs(context).getInt("screen_next", 1).also { prefs(context).edit().putInt("screen_next", it + 1).apply() }
        val entry = JSONObject().put("id", id).put("at", System.currentTimeMillis()).put("number", number ?: "")
            .put("name", contact?.name ?: "").put("contact", contact != null).put("family", family)
        val caller = CallRules.Caller(number, contact != null, family)
        val sent = sentToday(context)
        val decision = CallRules.decide(CallRules.Kind.PURPOSE, caller, sent, sent.size)
        entry.put("purpose", if (decision.send) "sending" else "not texted: ${decision.why}")
        add(context, entry)
        prefs(context).edit().putString("screen_call", JSONObject().put("id", id).put("number", number ?: "")
            .put("at", System.currentTimeMillis())
            .put("sub", subscription).put("answered", false).toString()).apply()
        Log.i(TAG, "Call ringing; purpose text: ${if (decision.send) "yes" else "no"}")
        if (decision.send) {
            send(context, id, CallRules.Kind.PURPOSE, CallRules.mobile(number)!!, subscription)
            show(context, entry)
        }
    }

    @Synchronized
    fun answered(context: Context) {
        val current = prefs(context).getString("screen_call", null)?.let { JSONObject(it) } ?: return
        prefs(context).edit().putString("screen_call", current.put("answered", true).toString()).apply()
        update(context, current.getInt("id")) { it.put("answered", true) }
    }

    @Synchronized
    fun ended(context: Context) {
        val current = prefs(context).getString("screen_call", null)?.let { JSONObject(it) } ?: return
        prefs(context).edit().remove("screen_call").apply()
        if (current.optBoolean("answered") || !enabled(context)) return
        val id = current.getInt("id")
        val entry = update(context, id) { it.put("missed", true) } ?: return
        val number = current.optString("number")
        val caller = CallRules.Caller(number, entry.optBoolean("contact"), entry.optBoolean("family"))
        val sent = sentToday(context)
        val decision = CallRules.decide(CallRules.Kind.MISSED, caller, sent, sent.size)
        update(context, id) { it.put("missed_text", if (decision.send) "sending" else "not texted: ${decision.why}") }
        Log.i(TAG, "Call not taken; missed-call text: ${if (decision.send) "yes" else "no"}")
        if (decision.send) send(context, id, CallRules.Kind.MISSED, CallRules.mobile(number)!!, current.optInt("sub", -1))
        update(context, id) {}?.let { show(context, it) }
    }

    /** A text arrived: if it's from a number AURORA asked in the last hour, show it as their reply. */
    fun received(context: Context, from: String?, body: String) {
        if (!enabled(context)) return
        val number = CallRules.mobile(from) ?: return
        val now = System.currentTimeMillis()
        val match = recent(context).firstOrNull {
            CallRules.mobile(it.optString("number")) == number && it.optString("purpose") == "sent" &&
                CallRules.isReply(number, mapOf(number to it.optLong("at")), now)
        } ?: return
        val shown = CallRules.replyShown(body)
        Log.i(TAG, "A caller replied to the purpose text")
        update(context, match.getInt("id")) {
            it.put("reply", if (it.optString("reply").isEmpty()) shown else CallRules.replyShown(it.optString("reply") + " " + shown))
        }?.let { show(context, it, alert = true) }
    }

    // ------------------------------------------------------------------ texts

    private fun send(context: Context, id: Int, kind: CallRules.Kind, number: String, subscription: Int) {
        val field = if (kind == CallRules.Kind.PURPOSE) "purpose" else "missed_text"
        val text = CallRules.text(wording(context, kind), kind)
        val done = PendingIntent.getBroadcast(context, id * 2 + kind.ordinal,
            Intent(context, SmsSent::class.java).setAction(SENT).putExtra("id", id).putExtra("field", field),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            val manager = smsManager(context, subscription)
            val parts = manager.divideMessage(text)
            if (parts.size == 1) manager.sendTextMessage(number, null, text, done, null)
            else manager.sendMultipartTextMessage(number, null, parts, ArrayList(parts.mapIndexed { i, _ ->
                if (i == parts.lastIndex) done else null }), null)
            markSent(context, CallRules.key(kind, number))
        } catch (error: Exception) {
            Log.w(TAG, "The text couldn't be sent: ${error.javaClass.simpleName}")
            update(context, id) { it.put(field, "couldn't be sent") }?.let { show(context, it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun smsManager(context: Context, subscription: Int): SmsManager {
        if (subscription > 0) return SmsManager.getSmsManagerForSubscriptionId(subscription)
        val fallback = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (fallback > 0) return SmsManager.getSmsManagerForSubscriptionId(fallback)
        return SmsManager.getDefault()
    }

    fun sendResult(context: Context, id: Int, field: String, ok: Boolean) {
        Log.i(TAG, "Text $field: ${if (ok) "sent" else "failed"}")
        update(context, id) { it.put(field, if (ok) "sent" else "couldn't be sent") }?.let { show(context, it) }
    }

    // ------------------------------------------------------------------ the notification

    private fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(
            CHANNEL, "Calls AURORA texted", NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Who called, what AURORA texted them, and their reply." })
    }

    /** The lines shown for a screened call (also used by the app's list). */
    fun describe(entry: JSONObject): List<String> {
        val lines = mutableListOf<String>()
        when (val purpose = entry.optString("purpose")) {
            "sent" -> lines += "AURORA texted them asking what the call is about."
            "sending" -> lines += "AURORA is texting them to ask what the call is about…"
            "couldn't be sent" -> lines += "AURORA's text to them couldn't be sent."
            else -> if (purpose.isNotEmpty()) lines += "No text (${purpose.removePrefix("not texted: ")})."
        }
        entry.optString("reply").takeIf { it.isNotEmpty() }?.let { lines += "Their reply: “$it”" }
        if (entry.optBoolean("missed")) lines += when (entry.optString("missed_text")) {
            "sent" -> "Missed. AURORA texted that you'll talk to them when you're free."
            "sending" -> "Missed. AURORA is texting that you'll talk to them when you're free…"
            "couldn't be sent" -> "Missed. The text that you'll talk later couldn't be sent."
            else -> "Missed."
        } else if (entry.optBoolean("answered")) lines += "You answered."
        return lines
    }

    fun who(entry: JSONObject) = entry.optString("name").ifEmpty { CallRules.shown(entry.optString("number")) }

    private fun show(context: Context, entry: JSONObject, alert: Boolean = false) {
        val texted = entry.optString("purpose") != "" && !entry.optString("purpose").startsWith("not texted") ||
            entry.optString("missed_text").let { it.isNotEmpty() && !it.startsWith("not texted") }
        if (!texted) return
        channel(context)
        val title = (if (entry.optString("reply").isNotEmpty()) "Why ${who(entry)} called" else "Call from ${who(entry)}")
        val body = describe(entry).joinToString("\n")
        val open = PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.OPEN, "calls").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(body.lineSequence().last())
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_CALL)
            .setOnlyAlertOnce(!alert)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("AURORA: a call").build())
            .build()
        context.getSystemService(NotificationManager::class.java).notify(7000 + entry.optInt("id") % 1000, notification)
    }
}

/** Android's "the phone is ringing / in a call / idle" broadcast. */
class CallWatch : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION") val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val subscription = intent.getIntExtra("subscription", -1)
        val pending = goAsync()
        thread(name = "call-watch") {
            try {
                when (state) {
                    // Android tells twice: once with the number (for apps that may see it), once without.
                    TelephonyManager.EXTRA_STATE_RINGING -> if (number != null) Screening.ringing(context, number, subscription)
                    TelephonyManager.EXTRA_STATE_OFFHOOK -> Screening.answered(context)
                    TelephonyManager.EXTRA_STATE_IDLE -> Screening.ended(context)
                }
            } catch (error: Exception) {
                Log.w("AURORA.screen", "Call watch: ${error.javaClass.simpleName}")
            } finally { pending.finish() }
        }
    }
}

/** A text arrived (the caller's reply, maybe). Only the sender and words are read, only to show them. */
class SmsArrived : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (error: Exception) { null } ?: return
        val from = messages.firstOrNull()?.originatingAddress
        val body = messages.joinToString("") { it.messageBody ?: "" }
        val pending = goAsync()
        thread(name = "sms-arrived") {
            try { Screening.received(context, from, body) }
            catch (error: Exception) { Log.w("AURORA.screen", "Reply: ${error.javaClass.simpleName}") }
            finally { pending.finish() }
        }
    }
}

/** Whether Android sent AURORA's text. */
class SmsSent : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Screening.sendResult(context, intent.getIntExtra("id", 0), intent.getStringExtra("field") ?: return,
            resultCode == Activity.RESULT_OK)
    }
}
