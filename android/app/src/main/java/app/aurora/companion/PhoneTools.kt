package app.aurora.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The phone's own tools for AURORA, done on the phone even while the PC is connected: open an app, call a
 * contact (the dialler opens with the number: you press call), text a contact (only after you confirm the
 * name, number and text), the torch, the Wi-Fi / Bluetooth / internet panels (Android lets apps open
 * them, not switch them), battery, media volume and the ringer (silent, vibrate), an alarm in your clock
 * app, and your health numbers. Contacts are read only when you ask to call or text someone (or, to keep a
 * question about them off the internet, to check a name), and their numbers never leave the phone: only
 * the confirmation box before a text shows one. The log keeps no names, numbers or text.
 */
object PhoneTools {
    private const val TAG = "AURORA.tools"
    private const val SMS_SENT = "app.aurora.companion.SMS_SENT"
    private const val SMS_WAIT_MS = 120_000L                  // no answer from Android by then: say we can't tell

    fun contactsAllowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun smsAllowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ apps

    /** Opens the app called [name] (its label in the app drawer). */
    fun openApp(context: Context, name: String): Outcome {
        val (label, intent) = findApp(context, name)
            ?: return Outcome("I couldn't find an app called \"$name\" on this phone.", record = false)
        return Outcome("Opening $label.", intent = intent)
    }

    /**
     * True when this phone has an app [name] means. "open notepad" with no such app here goes to your PC,
     * which may have it, while the PC can be reached.
     */
    fun hasApp(context: Context, name: String): Boolean = try { findApp(context, name) != null } catch (error: Exception) {
        Log.w(TAG, "Apps: ${error.javaClass.simpleName}")
        false
    }

    /** The app [name] means (its label and the Intent that opens it), or null if there's none on this phone. */
    @Suppress("DEPRECATION")
    private fun findApp(context: Context, name: String): Pair<String, Intent>? {
        val manager = context.packageManager
        val launchers = manager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val labels = launchers.map { it.loadLabel(manager)?.toString() ?: "" }
        val index = SkillRules.bestApp(labels, name)
        if (index != null) {
            val info = launchers[index].activityInfo
            return labels[index] to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // A few that have no single app of their own on every phone.
        val wanted = name.lowercase(Locale.ROOT).removeSuffix(" app").trim()
        val fallback = when (wanted) {
            "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            "settings" -> Intent(Settings.ACTION_SETTINGS)
            "phone", "dialer", "dialler" -> Intent(Intent.ACTION_DIAL)
            else -> null
        } ?: return null
        return "the $wanted" to fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // ------------------------------------------------------------------ contacts, calls and texts

    /**
     * The phone numbers of contacts whose name contains [name]: (name, number), each contact's main or
     * mobile number first. Needs READ_CONTACTS (asked for in Chat when you first call or text someone).
     */
    fun findContacts(context: Context, name: String): List<Pair<String, String>> {
        val wanted = name.trim()
        if (wanted.isEmpty() || !contactsAllowed(context)) return emptyList()
        val like = "%" + wanted.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val found = mutableListOf<Triple<String, String, Int>>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY, ContactsContract.CommonDataKinds.Phone.TYPE),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? ESCAPE '\\'", arrayOf(like),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC",
        )?.use { cursor ->
            while (cursor.moveToNext() && found.size < 200) {
                val who = cursor.getString(0) ?: continue
                val number = cursor.getString(1)?.trim().orEmpty()
                if (number.isEmpty()) continue
                val rank = when {
                    cursor.getInt(2) != 0 -> 0
                    cursor.getInt(3) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> 1
                    else -> 2
                }
                found += Triple(who, number, rank)
            }
        }
        return found.sortedWith(compareBy({ it.first.lowercase(Locale.ROOT) }, { it.third })).map { it.first to it.second }
    }

    /**
     * True when [word] is a whole word of a contact's name ("Priya" for "Priya Sharma"), so a question with it
     * stays off the internet. False without the contacts permission (nothing to compare with).
     */
    fun isContactName(context: Context, word: String): Boolean {
        val wanted = word.trim()
        if (wanted.length < 2 || !contactsAllowed(context)) return false
        val like = "%" + wanted.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return try {
            context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME), "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ? ESCAPE '\\'",
                arrayOf(like), null)?.use { cursor ->
                var found = false
                while (!found && cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    found = name.split(Regex("[^\\p{L}\\p{N}'’]+")).any { it.equals(wanted, ignoreCase = true) }
                }
                found
            } ?: false
        } catch (error: Exception) {
            Log.w(TAG, "Contacts: ${error.javaClass.simpleName}")
            true                                    // can't tell: keep it off the internet
        }
    }

    /**
     * No contact was clearly meant: the names to choose from, or (none at all) [Outcome.noContact], so Chat
     * can give the message to the PC instead ("text classification: …" was never about a contact).
     */
    private fun notFound(name: String, pick: SkillRules.ContactPick, verb: String): Outcome = when {
        pick.choices.size == 1 -> Outcome("Did you mean ${pick.choices[0]}? Say the full name, like " +
            "\"$verb ${pick.choices[0]}\".", record = false)
        pick.choices.isNotEmpty() -> Outcome("I found more than one: ${pick.choices.joinToString(", ")}. Say the " +
            "full name, like \"$verb ${pick.choices[0]}\".", record = false)
        else -> Outcome("I couldn't find \"$name\" in your contacts.", record = false, noContact = true)
    }

    /**
     * Opens the dialler with [name]'s number: you press call (AURORA never places calls itself). The
     * number is shown by the dialler only: the reply (in Chat and the PC's conversation) has just the name.
     */
    fun call(context: Context, name: String): Outcome {
        if (!contactsAllowed(context)) return Outcome("I need your permission to look in your contacts first.", record = false)
        val pick = SkillRules.pickContact(name, findContacts(context, name))
        val (who, number) = pick.chosen ?: return notFound(name, pick, "call")
        return Outcome("Calling $who: press the call button to start.",
            intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * A text to [name], sent only after you confirm the name, number and words. Only the confirmation box
     * shows the number; the reply in Chat has just the name.
     */
    fun text(context: Context, name: String, message: String): Outcome {
        if (!contactsAllowed(context)) return Outcome("I need your permission to look in your contacts first.", record = false)
        val words = SyncRules.oneLine(message, 1000)
        val pick = SkillRules.pickContact(name, findContacts(context, name))
        val (who, number) = pick.chosen ?: return notFound(name, pick, "text")
        if (words.isEmpty()) return Outcome("What should the text to $who say?", record = false)
        return Outcome("Text to $who: “$words”. Waiting for you to confirm.",
            confirm = Confirm("Send this text to $who ($number)?\n\n“$words”\n\nIt's an ordinary SMS from " +
                "your SIM, so your plan's SMS charges apply.", "Send") { report -> sendText(context, who, number, words, report) },
            record = false)
    }

    /**
     * Sends [text] to [number] (you already confirmed it) and gives [report] how it went, once Android has
     * tried (on the screen's thread). Without the SMS permission, or with no default SIM for texts (a
     * dual-SIM phone set to "ask every time"), your messages app opens with the text ready: you pick the SIM
     * and press send.
     */
    fun sendText(context: Context, who: String, number: String, text: String, report: (String) -> Unit) {
        if (smsAllowed(context)) {
            val manager = smsManager(context)
            if (manager != null && sendSms(context, manager, who, number, text, report)) return
        }
        report(try {
            context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
                .putExtra("sms_body", text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Your messages app is open with the text to $who ready: press send."
        } catch (error: ActivityNotFoundException) {
            "No messages app on this phone could take the text, so nothing was sent."
        })
    }

    /**
     * Hands the text to Android with a "sent" answer for each part, and reports the real result: sent, or
     * why not (no signal, airplane mode, no credit). False if Android refused it at once (nothing reported).
     */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun sendSms(context: Context, manager: SmsManager, who: String, number: String, text: String,
                        report: (String) -> Unit): Boolean {
        val app = context.applicationContext
        val action = "$SMS_SENT.${System.nanoTime()}"         // this text's own answers only
        val main = Handler(Looper.getMainLooper())
        val parts = try { manager.divideMessage(text) } catch (error: Exception) { arrayListOf(text) }
        val count = parts.size.coerceAtLeast(1)
        var answers = 0
        var over = false
        lateinit var receiver: BroadcastReceiver
        lateinit var giveUp: Runnable
        fun end(result: String?) {                             // on the screen's thread
            if (over) return
            over = true
            main.removeCallbacks(giveUp)
            try { app.unregisterReceiver(receiver) } catch (error: Exception) { }
            if (result != null) report(result)
        }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val code = resultCode
                if (code != Activity.RESULT_OK) {
                    Log.w(TAG, "Text not sent: $code")         // never the number or the words
                    end("The text to $who wasn't sent: ${SkillRules.smsProblem(code)}. Try again later, or send it " +
                        "from your messages app.")
                } else if (++answers >= count) end("Sent the text to $who.")
            }
        }
        giveUp = Runnable { end("I couldn't tell whether the text to $who went: check your messages app.") }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        val sent = ArrayList((0 until count).map {
            PendingIntent.getBroadcast(app, it, Intent(action).setPackage(app.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        })
        main.postDelayed(giveUp, SMS_WAIT_MS)
        return try {
            if (parts.size <= 1) manager.sendTextMessage(number, null, text, sent[0], null)
            else manager.sendMultipartTextMessage(number, null, parts, sent, null)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Text: ${error.javaClass.simpleName}")     // never the number or the words
            if (Looper.myLooper() == Looper.getMainLooper()) end(null) else main.post { end(null) }
            false
        }
    }

    /** The SmsManager of your default SIM for texts, or null when there's none (you choose each time). */
    @Suppress("DEPRECATION")
    private fun smsManager(context: Context): SmsManager? {
        val subscription = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (subscription == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        if (Build.VERSION.SDK_INT >= 31)
            return context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(subscription)
        return SmsManager.getSmsManagerForSubscriptionId(subscription)
    }

    // ------------------------------------------------------------------ torch, panels, battery, volume, alarm

    fun torch(context: Context, on: Boolean): Outcome {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: return Outcome("This phone has no torch I can use.", record = false)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return Outcome("This phone has no torch I can use.", record = false)
        return try {
            manager.setTorchMode(id, on)
            Outcome(if (on) "Torch on." else "Torch off.")
        } catch (error: Exception) {
            Log.w(TAG, "Torch: ${error.javaClass.simpleName}")
            Outcome("The torch is busy: the camera may be in use.", record = false)
        }
    }

    /** [which]: "wifi", "bluetooth" or "internet". Android lets apps open these, not switch them. */
    fun panel(which: String): Outcome {
        val (intent, name) = when (which) {
            "wifi" -> (if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI)
                       else Intent(Settings.ACTION_WIFI_SETTINGS)) to "Wi-Fi"
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS) to "Bluetooth"
            else -> (if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                     else Intent(Settings.ACTION_WIRELESS_SETTINGS)) to "internet"
        }
        return Outcome("Here are the $name settings: Android lets apps open them, so switch it there.",
            intent = intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun battery(context: Context): Outcome {
        val manager = context.getSystemService(BatteryManager::class.java)
        var level = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        var charging = manager?.isCharging ?: false
        if (level !in 0..100) {                                     // some phones only say it in the sticky broadcast
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val raw = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            level = if (raw >= 0 && scale > 0) raw * 100 / scale else -1
            charging = (status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        }
        if (level !in 0..100) return Outcome("I couldn't read the battery level.", record = false)
        return Outcome("Battery: $level%" + (if (charging) ", charging." else "."))
    }

    /**
     * [change]: "up", "down", "mute" or "max" change the media volume; "silent" and "vibrate" change the
     * ringer, so calls and notifications stop ringing.
     */
    fun volume(context: Context, change: String): Outcome {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return Outcome("I couldn't reach the phone's volume.", record = false)
        if (change == "silent" || change == "vibrate") return ringer(context, audio, change == "silent")
        val stream = AudioManager.STREAM_MUSIC
        return try {
            when (change) {
                "mute" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "max" -> {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                    audio.setStreamVolume(stream, audio.getStreamMaxVolume(stream), AudioManager.FLAG_SHOW_UI)
                }
                "down" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                else -> {
                    if (audio.isStreamMute(stream)) audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                }
            }
            if (change == "mute") Outcome("Media volume muted.")
            else {
                val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                Outcome("Media volume: ${audio.getStreamVolume(stream) * 100 / max}%.")
            }
        } catch (error: SecurityException) {
            Outcome("Android didn't let me change the volume (Do Not Disturb may be on).", record = false)
        }
    }

    /**
     * Puts the phone on silent ([silent]) or vibrate. Android (7 and later) lets an app switch to silent only
     * with "Do Not Disturb access"; without it the phone goes on vibrate, and the reply says how to allow it and
     * opens that settings page (in Chat; a call drops the page and keeps the words).
     */
    private fun ringer(context: Context, audio: AudioManager, silent: Boolean): Outcome {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val dndAllowed = notifications?.isNotificationPolicyAccessGranted == true
        return try {
            if (silent && dndAllowed) {
                audio.ringerMode = AudioManager.RINGER_MODE_SILENT
                Outcome("Your phone is on silent: calls and notifications won't ring or vibrate.")
            } else {
                audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                if (!silent) Outcome("Your phone is on vibrate: calls and notifications will vibrate, not ring.")
                else Outcome("Your phone is on vibrate, so calls won't ring. For full silence, allow AURORA " +
                    "\"Do Not Disturb access\" (Settings → Notifications → Do Not Disturb access) and ask again.",
                    intent = dndSettings())
            }
        } catch (error: SecurityException) {
            // Do Not Disturb is on and AURORA may not change it.
            Outcome("Android didn't let me change the ringer while Do Not Disturb is on. Allow AURORA \"Do Not " +
                "Disturb access\" (Settings → Notifications → Do Not Disturb access), or change it yourself.",
                intent = dndSettings(), record = false)
        }
    }

    /** Android's "Do Not Disturb access" page (AURORA is listed there: it asks for ACCESS_NOTIFICATION_POLICY). */
    private fun dndSettings(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** An alarm in your clock app (it rings even if AURORA is closed). */
    fun wakeAlarm(hour: Int, minute: Int, label: String): Outcome {
        if (hour !in 0..23 || minute !in 0..59) return Outcome("That isn't a time I can set an alarm for.", record = false)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val clean = SyncRules.oneLine(label, 100)
        if (clean.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, clean)
        return Outcome(String.format(Locale.ROOT, "Alarm set for %02d:%02d in your clock app.", hour, minute), intent = intent)
    }

    // ------------------------------------------------------------------ health (Health.kt's numbers)

    /** [what]: "steps", "sleep" or "screen_time". Estimates for noticing habits, not medical measurements. */
    fun health(context: Context, what: String): String {
        if (!Health.on(context)) return "Health tracking is off. Switch it on in Control → Health, and I can tell " +
            "you your steps, sleep and screen time."
        try { Health.sample(context) } catch (error: Exception) { Log.w(TAG, "Health: ${error.javaClass.simpleName}") }
        val days = Health.recent(context, 2)
        val today = days.first()
        return when (what) {
            "sleep" -> when {
                today.has("sleep_start") -> {
                    val time = SimpleDateFormat("HH:mm", Locale.getDefault())
                    val start = today.getLong("sleep_start")
                    val end = today.getLong("sleep_end")
                    "Last night you slept about ${HealthRules.duration(end - start)} (${time.format(Date(start))}–" +
                        "${time.format(Date(end))}), estimated from when the phone was left alone. Not a medical measurement."
                }
                !Health.usageAllowed(context) -> "For sleep I need Android's \"Usage access\" for AURORA: Control → Health."
                else -> "I couldn't work out last night's sleep yet."
            }
            "screen_time" -> when {
                today.has("screen_minutes") ->
                    "Screen time today: ${HealthRules.duration(today.getInt("screen_minutes") * HealthRules.MINUTE_MS)}."
                !Health.usageAllowed(context) -> "For screen time I need Android's \"Usage access\" for AURORA: Control → Health."
                else -> "I don't have today's screen time yet."
            }
            else -> when {
                !Health.hasStepSensor(context) -> "This phone has no step counter."
                !Health.stepsAllowed(context) -> "Step counting needs Android's \"Physical activity\" permission: Control → Health."
                else -> "%,d steps so far today".format(today.optLong("steps")) +
                    (days.getOrNull(1)?.let { " (%,d yesterday).".format(it.optLong("steps")) } ?: ".")
            }
        }
    }
}
