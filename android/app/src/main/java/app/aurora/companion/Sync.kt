package app.aurora.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Brings the phone and the PC back in step whenever the phone reaches AURORA (cable, home Wi-Fi or
 * Tailscale: whichever works):
 *  1. phone → PC: what was done offline, oldest first (messages and conversations, memories added,
 *     changed or deleted, reminders, to-do changes, call transcripts). Each carries its id, so the PC
 *     applies it once; a change the PC refuses for good (a 4xx answer) is dropped and reported (a call
 *     transcript is kept on the phone first); if the PC can't be reached, AURORA is closed or the PC has
 *     a passing problem (5xx), the rest waits. One change that fails 3 times in a row is passed over
 *     from then on (kept, tried again each run, you're told once), so it can't hold the rest forever. An older AURORA that doesn't know a kind of change yet
 *     keeps it (and everything after it) for later. While the PC's to-do list can't be read (423), to-do
 *     changes wait and the rest goes on (SyncRules.verdict).
 *  2. PC → phone: the upcoming reminders (which the phone then rings itself if the PC is off, Alarms.kt),
 *     the memories (if allowed), the to-do list, the read-only copy of the secure memory (only if you
 *     allowed it on the PC), and what the phone needs to answer on its own; then the last 30 days of
 *     health data go to the PC (if you share them).
 */
object Sync {
    private const val PULL_EVERY_MS = 10 * 60 * 1000L
    private val PATHS = mapOf("chat" to "/api/chat", "memory_add" to "/api/memories",
        "memory_edit" to "/api/memories/edit", "memory_delete" to "/api/memories/delete",
        "history_import" to "/api/history/import", "reminder_add" to "/api/reminders",
        "todo_add" to "/api/todos", "todo_done" to "/api/todos/done", "todo_delete" to "/api/todos/delete",
        "upload" to "/api/file")
    /** Only one sync at a time: a second one started meanwhile (by the service or a screen) just returns. */
    private val gate = SyncRules.Gate()
    @Volatile private var lastPull = 0L

    /** Problems from the last run that the user should hear about (a refused change), shown once. */
    @Volatile var problem: String? = null

    private fun tell(message: String) {
        problem = listOfNotNull(problem, message).joinToString("\n\n")
    }

    fun needed(context: Context): Boolean =
        Offline.queue(context).isNotEmpty() || System.currentTimeMillis() - lastPull > PULL_EVERY_MS

    /** Runs a sync (blocking; call it off the screen's thread). Returns how many queued items were sent. */
    fun run(context: Context): Int {
        val aurora = Aurora.get(context)
        if (!aurora.paired || !gate.enter()) return 0
        var sent = 0
        try {
            val hold = SyncRules.TodoHold()
            for (item in Offline.queue(context)) {
                val kind = item.optString("kind")
                val op = item.optString("op")
                val path = PATHS[kind]
                if (path == null) { Offline.remove(context, op); continue }
                val body = JSONObject(item.optJSONObject("body")?.toString() ?: "{}").put("op", op)
                val uid = body.optString("uid")
                if (hold.waits(kind, uid)) continue                   // an earlier change to this to-do waits
                if (kind in SyncRules.TIMED) body.put("changed_at", item.optDouble("time"))
                val reply = try {
                    if (kind == "upload") upload(aurora, body, op)
                    else aurora.post(path, body, timeoutMs = if (kind == "chat") 300_000 else 20_000)
                } catch (error: IOException) {
                    return sent                                       // not reachable: everything else waits
                }
                val verdict = SyncRules.verdict(kind, reply.status)
                if (verdict != SyncRules.Verdict.LATER && verdict != SyncRules.Verdict.DONE && item.optInt("fails", 0) > 0) {
                    Offline.mark(context, op, "fails", 0)            // another answer: no longer failing in a row
                }
                when (verdict) {
                    SyncRules.Verdict.DONE -> {
                        Offline.remove(context, op)
                        sent++
                        if (kind == "chat" && !reply.json.optBoolean("duplicate")) {
                            Live.event(JSONObject().put("kind", "queued_reply")
                                .put("text", body.optString("text")).put("reply", reply.json.optString("reply")))
                        }
                        // The PC took a reminder made here: from now on it rings under the PC's id only. A
                        // retry whose first answer was lost ({"duplicate": true, "id"}) is handed over the same way.
                        val id = reply.json.optInt("id", 0)
                        if (kind == "reminder_add" && id > 0) Alarms.handedOver(context, op, id)
                    }
                    SyncRules.Verdict.WAIT -> return sent             // AURORA closed or not ready
                    SyncRules.Verdict.SKIP -> {                       // the PC's to-do list can't be read now
                        hold.keep(kind, uid)
                        continue
                    }
                    SyncRules.Verdict.LATER -> {
                        // A passing problem on the PC: it and the rest wait. But one change that keeps failing
                        // (a folder the PC can't write to, say) mustn't hold everything behind it forever: after
                        // a few times in a row it's passed over in each run, still kept, and you're told once.
                        val fails = Offline.failedAgain(context, op)
                        if (!SyncRules.passOver(fails)) break         // kept, with the rest; still fetch
                        if (kind == "upload" && !item.optBoolean("kept")) {
                            // The transcript exists only here: a copy stays on the phone meanwhile.
                            if (keepOnPhone(context, body)) Offline.mark(context, op, "kept", true)
                        }
                        if (fails == SyncRules.MAX_PASSING_FAILS) {
                            tell(if (kind == "upload")
                                "Your PC keeps failing to save a call transcript. It's kept on the phone, and AURORA tries again each time."
                            else "Your PC keeps failing to take one change made on the phone. It's kept, AURORA tries again each time, and the others go on.")
                            android.util.Log.w("AURORA.sync", "A queued $kind keeps failing on the PC (HTTP ${reply.status})")
                        }
                        hold.keep(kind, uid)
                        continue
                    }
                    SyncRules.Verdict.OLDER -> {
                        // A to-do the PC no longer has (deleted there): nothing left to change, so it goes,
                        // unless its add still waits in the queue (then the PC just doesn't have it yet).
                        // Otherwise an older AURORA on the PC that doesn't know this kind of change yet:
                        // keep it (and what came after it) for later, but still fetch what the PC has.
                        if ((kind == "todo_done" || kind == "todo_delete") && knowsTodos(aurora)) {
                            val queued = Offline.queue(context).map {
                                it.optString("kind") to (it.optJSONObject("body")?.optString("uid") ?: "")
                            }
                            if (SyncRules.missingTodoMayGo(uid, queued)) Offline.remove(context, op)
                            else hold.keep(kind, uid)
                            continue
                        }
                        break
                    }
                    SyncRules.Verdict.REFUSED -> {                    // refused for good: don't retry forever
                        if (kind == "upload") {
                            // The transcript exists only here: keep it on the phone before it leaves the queue
                            // (unless a copy is there already, from failing before).
                            if (!item.optBoolean("kept") && !keepOnPhone(context, body)) break
                            tell("Your PC didn't take a call transcript (${reply.error}). It's kept on the phone.")
                        } else {
                            tell(reply.error)
                        }
                        Offline.remove(context, op)
                    }
                }
            }
            pull(context)
            return sent
        } finally {
            gate.leave()
        }
    }

    /**
     * Sends a queued file ({"name","text"}: an offline call's transcript) to the PC's "From phone" folder,
     * with its queue id [op], so the PC saves it once even if an answer was lost and it's sent again.
     */
    private fun upload(aurora: Aurora, body: JSONObject, op: String): Reply {
        val bytes = body.optString("text").toByteArray(Charsets.UTF_8)
        val name = body.optString("name").ifBlank { "AURORA call.txt" }
        val open = { ByteArrayInputStream(bytes) }
        val (sha, size) = Files.checksum(open)
        return aurora.upload(name, size, sha, open, op = op)
    }

    /**
     * Keeps a transcript the PC refused in the phone's own storage (filesDir/transcripts), never over
     * another one. False if it couldn't be written: then it stays in the queue.
     */
    private fun keepOnPhone(context: Context, body: JSONObject): Boolean = try {
        val folder = java.io.File(context.filesDir, "transcripts").apply { mkdirs() }
        val name = SyncRules.safeFileName(body.optString("name"))
        var target = java.io.File(folder, name)
        var n = 2
        while (target.exists()) target = java.io.File(folder, "${name.substringBeforeLast('.')} ($n).txt").also { n++ }
        target.writeText(body.optString("text"), Charsets.UTF_8)
        true
    } catch (error: Exception) {
        android.util.Log.w("AURORA.sync", "Keeping a transcript: ${error.javaClass.simpleName}")
        false
    }

    /** True when the PC has a to-do list at all (an older AURORA answers 404). */
    private fun knowsTodos(aurora: Aurora): Boolean = try {
        aurora.get("/api/todos", timeoutMs = 20_000).status != 404
    } catch (error: IOException) {
        false
    }

    private fun pull(context: Context) {
        val aurora = Aurora.get(context)
        try {
            val today = aurora.get("/api/today", timeoutMs = 30_000)
            if (today.ok) remember(context, today.json.optJSONArray("reminders") ?: JSONArray())
            val memories = aurora.get("/api/memories", timeoutMs = 30_000)
            if (memories.ok) {
                Offline.saveMemories(context, memories.json.optJSONArray("memories") ?: JSONArray())
                Offline.reapplyQueuedMemories(context)               // ones still waiting stay on screen
            }
            // An older AURORA answers 404 to each of these: what the phone has stays as it is.
            val todos = aurora.get("/api/todos", timeoutMs = 30_000)
            if (todos.ok) todos.json.optJSONArray("todos")?.let {
                Todos.offerBack(context, it, todos.json.optString("generation", ""))
                Todos.save(context, it)
            }
            // The copy is kept only while the PC says so: switched off or not allowed, it goes (any other
            // answer leaves it; a phone the PC disconnected is wiped by Aurora.forget).
            val since = SecureCopy.wipes()                           // a sign-out meanwhile: nothing is saved
            val vault = aurora.get("/api/vault", timeoutMs = 30_000)
            val on = if (vault.json.has("on")) vault.json.optBoolean("on") else null
            when (SyncRules.vaultAction(vault.status, on)) {
                SyncRules.VaultAction.SAVE -> SecureCopy.save(context, vault.json.optJSONArray("entries") ?: JSONArray(), since)
                SyncRules.VaultAction.CLEAR -> SecureCopy.clear(context)
                SyncRules.VaultAction.LEAVE -> {}
            }
            val setup = aurora.get("/api/phone/setup", timeoutMs = 30_000)
            if (setup.ok) {
                val edit = aurora.prefs.edit()
                if (setup.json.has("research_contact")) edit.putString("research_contact", setup.json.optString("research_contact"))
                if (setup.json.has("weather_place")) edit.putString("pc_weather_place", setup.json.optString("weather_place"))
                edit.apply()
            }
            // Health days (if tracking and sharing are on), only when they changed. An older AURORA
            // without /api/health/days answers 404: tried again next time.
            Health.pending(context)?.let { body ->
                if (aurora.post("/api/health/days", body, timeoutMs = 20_000).ok) Health.sent(context, body)
            }
            if (today.ok) lastPull = System.currentTimeMillis()
        } catch (error: IOException) {
            // try again next time
        }
    }

    /**
     * Keeps the upcoming reminders and sets the phone's own alarms for them. Reminders made on the phone
     * that the PC now has (or that are past) go: the PC's copy rings from now on.
     */
    fun remember(context: Context, reminders: JSONArray) {
        Offline.saveReminders(context, reminders)
        Alarms.schedule(context, reminders)
        Alarms.settleLocal(context, reminders)
    }
}
