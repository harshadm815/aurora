package app.aurora.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Your to-do list on the phone: a copy of the PC's (Sync.kt fetches it), which you can change while the
 * PC is away. Each change is applied here at once and queued for the PC ("todo_add", "todo_done",
 * "todo_delete"), so the list is the same on both once they meet. Items have the PC's shape:
 * {"uid","text","done","updated"(epoch s)}, plus "pending":true while a change waits for the PC.
 */
object Todos {
    private const val NAME = "todos"                          // offline-todos.json
    private val random = SecureRandom()

    private fun toRule(item: JSONObject) = SyncRules.Todo(item.optString("uid"), item.optString("text"),
        item.optBoolean("done"), item.optDouble("updated", 0.0).toLong(), item.optBoolean("pending"))

    private fun toJson(todo: SyncRules.Todo): JSONObject = JSONObject().put("uid", todo.uid).put("text", todo.text)
        .put("done", todo.done).put("updated", todo.updated).apply { if (todo.pending) put("pending", true) }

    private fun stored(context: Context): List<SyncRules.Todo> {
        val items = Offline.read(context, NAME).optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { toRule(it) }
            .filter { SyncRules.isUid(it.uid) && it.text.isNotBlank() }
    }

    private fun store(context: Context, items: List<SyncRules.Todo>) =
        Offline.write(context, NAME, JSONObject().put("items", JSONArray(SyncRules.sorted(items).map { toJson(it) }))
            .put("at", System.currentTimeMillis()))

    private fun now() = System.currentTimeMillis() / 1000

    /** Every item: not done first, then the newest. */
    fun items(context: Context): List<JSONObject> = SyncRules.sorted(stored(context)).map { toJson(it) }

    /**
     * Adds an item (one line, up to 300 characters, like the PC) and queues it for the PC. The queued add
     * carries when you made it ("changed_at", Sync), so the PC dates the item then and a tick or delete
     * you make right after it isn't taken for an older change.
     */
    fun add(context: Context, text: String): JSONObject {
        val clean = SyncRules.oneLine(text, SyncRules.TODO_MAX_TEXT)
        require(clean.isNotEmpty()) { "Type what to add to your to-do list." }
        val todo = SyncRules.Todo(SyncRules.uid(ByteArray(8).also { random.nextBytes(it) }), clean, false, now(),
            pending = true)
        Offline.locked<Unit> {
            store(context, stored(context) + todo)
            Offline.enqueue(context, "todo_add", JSONObject().put("uid", todo.uid).put("text", todo.text))
        }
        return toJson(todo)
    }

    /** Ticks an item (or unticks it) and queues the change for the PC. Nothing happens for an unknown uid. */
    fun setDone(context: Context, uid: String, done: Boolean) {
        Offline.locked<Unit> {
            val items = stored(context)
            if (items.none { it.uid == uid }) return@locked
            store(context, items.map { if (it.uid == uid) it.copy(done = done, updated = now(), pending = true) else it })
            Offline.enqueue(context, "todo_done", JSONObject().put("uid", uid).put("done", done))
        }
    }

    /** Deletes an item and queues that for the PC. */
    fun delete(context: Context, uid: String) {
        Offline.locked<Unit> {
            val items = stored(context)
            if (items.none { it.uid == uid }) return@locked
            store(context, items.filter { it.uid != uid })
            Offline.enqueue(context, "todo_delete", JSONObject().put("uid", uid))
        }
    }

    /** The item [query] most likely means, by its words (one not done yet first), or null. */
    fun find(context: Context, query: String): JSONObject? =
        SyncRules.find(stored(context), query)?.let { toJson(it) }

    /**
     * Every item [query] may mean, most likely first (SyncRules.matches): one item when it's clear,
     * several when you should be asked which one, none when nothing fits. [includeDone] false leaves out
     * the ones already ticked off.
     */
    fun matches(context: Context, query: String, includeDone: Boolean = true): List<JSONObject> =
        SyncRules.matches(stored(context), query, includeDone).map { toJson(it) }

    /**
     * The PC started a new list because its old file couldn't be read ([generation] changed): everything
     * this phone still has, and the new list hasn't, is offered back to it (same uids, so nothing is added
     * twice), ticks included. Call before [save], so the items stay on the phone meanwhile.
     */
    fun offerBack(context: Context, fromPc: JSONArray, generation: String) {
        val prefs = Aurora.get(context).prefs
        if (generation == prefs.getString("todo_generation", "")) return
        val onPc = (0 until fromPc.length()).mapNotNull { fromPc.optJSONObject(it)?.optString("uid") }.toSet()
        Offline.locked<Unit> {
            for (todo in stored(context)) {
                if (todo.uid in onPc || todo.pending) continue            // pending ones are queued already
                Offline.enqueue(context, "todo_add", JSONObject().put("uid", todo.uid).put("text", todo.text))
                if (todo.done) Offline.enqueue(context, "todo_done", JSONObject().put("uid", todo.uid).put("done", true))
            }
        }
        prefs.edit().putString("todo_generation", generation).apply()
    }

    /**
     * Replaces the copy with the PC's list ([fromPc], from GET /api/todos), keeping the changes still
     * waiting in the queue on top of it, so nothing you did offline disappears before the PC has it.
     */
    fun save(context: Context, fromPc: JSONArray) {
        val pc = (0 until fromPc.length()).mapNotNull { fromPc.optJSONObject(it) }.map { toRule(it) }
            .map { it.copy(text = SyncRules.oneLine(it.text, SyncRules.TODO_MAX_TEXT)) }
        Offline.locked<Unit> {
            val waiting = Offline.queue(context).mapNotNull { item ->
                val kind = item.optString("kind")
                val body = item.optJSONObject("body") ?: return@mapNotNull null
                if (kind != "todo_add" && kind != "todo_done" && kind != "todo_delete") return@mapNotNull null
                SyncRules.Waiting(kind, body.optString("uid"), body.optString("text"), body.optBoolean("done"),
                    item.optDouble("time", 0.0).toLong())
            }
            store(context, SyncRules.merge(pc, stored(context), waiting))
        }
    }
}
