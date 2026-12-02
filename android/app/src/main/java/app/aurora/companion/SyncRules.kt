package app.aurora.companion

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The rules behind the phone's own stores (reminders made while the PC was away, the to-do list) and
 * how they meet the PC's copies when it's back, kept apart from Android so they can be tested.
 */
object SyncRules {
    /** Local reminders use their own alarm numbers, far above the PC's reminder ids. */
    const val LOCAL_BASE = 1_000_000
    /** Local reminder numbers go round after this, so the alarm number always fits. */
    const val LOCAL_MAX = 900_000
    /** The same limits as the PC's to-do list (aurora/automation/todos.py). */
    const val TODO_MAX_TEXT = 300
    /** The PC keeps a reminder's text to this many characters (mobile_bridge.add_reminder). */
    const val REMINDER_MAX_TEXT = 500

    private val UID = Regex("^t-[0-9a-f]{16}$")
    // Exactly the PC's one_line (aurora/tools/untrusted.py): its _CONTROL characters go (they don't become
    // a space), and every character Python's str.split() splits on becomes one space. Nothing else is
    // touched (a soft hyphen or a BOM stays, as on the PC), so the two texts can be compared.
    private val GONE = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069]")
    private val SPACES = Regex("[\\t\\n\\r \\u0085\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+")

    // ------------------------------------------------------------------ text

    /**
     * One line, no control or direction characters, single spaces, at most [max] characters (counted as
     * Python counts them, so an emoji is one): the same text the PC makes of it, so the two can be
     * compared. [strip] false keeps a space the cut may leave at the end, as the PC's reminders do
     * (one_line(text)[:500]); its to-do list strips it.
     */
    fun oneLine(text: String, max: Int, strip: Boolean = true): String {
        val line = text.replace(GONE, "").split(SPACES).filter { it.isNotEmpty() }.joinToString(" ")
        val cut = if (line.codePointCount(0, line.length) <= max) line
                  else line.substring(0, line.offsetByCodePoints(0, maxOf(max, 0)))
        return if (strip) cut.trim(' ') else cut
    }

    // ------------------------------------------------------------------ local reminders

    data class LocalReminder(val n: Int, val text: String, val due: String, val at: Long)

    /** The alarm number for local reminder [n] (the PC's reminders use their own ids). */
    fun requestCode(n: Int): Int = LOCAL_BASE + n

    /** The "already shown" key for local reminder [n] (the PC's are "r<id>"). */
    fun localKey(n: Int): String = "l$n"

    /** The next local reminder number after [last], skipping ones still in use. */
    fun nextNumber(last: Int, inUse: Collection<Int>): Int {
        var n = last.coerceAtLeast(0) % (LOCAL_MAX - 1) + 1                 // 1 … LOCAL_MAX - 1
        repeat(LOCAL_MAX) {
            if (n !in inUse) return n
            n = n % (LOCAL_MAX - 1) + 1
        }
        return 1
    }

    /** "2026-11-15T18:00" (local time) for [millis]: the minute the PC rings it. */
    fun dueText(millis: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = zone }.format(millis)

    /** When "2026-11-15T18:00" (local time) is, in ms, or null. Seconds after the minute are ignored. */
    fun dueMillis(text: String, zone: TimeZone = TimeZone.getDefault()): Long? = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = zone; isLenient = false }
            .parse(text.take(16))?.time
    } catch (error: Exception) {
        null
    }

    /**
     * The local reminders to keep once the PC's list ([pc], text and due) is known: one the PC now has
     * (same text and minute) goes, because the PC's copy rings from now on; so does one already past
     * ([graceMs] after it was due, it has rung or never will).
     */
    fun keepLocal(local: List<LocalReminder>, pc: List<Pair<String, String>>, now: Long,
                  graceMs: Long): List<LocalReminder> {
        val onPc = pc.map { (text, due) -> sameText(text) to due.take(16) }.toSet()
        return local.filter { r -> r.at + graceMs >= now && (sameText(r.text) to r.due.take(16)) !in onPc }
    }

    /** Text as the PC stores it, for comparing (it cleans it to one line of up to 500 characters). */
    fun sameText(text: String) = oneLine(text, REMINDER_MAX_TEXT, strip = false)

    // ------------------------------------------------------------------ to-dos

    data class Todo(val uid: String, val text: String, val done: Boolean, val updated: Long,
                    val pending: Boolean = false)

    /** A to-do change still waiting in the queue: kind "todo_add", "todo_done" or "todo_delete". */
    data class Waiting(val kind: String, val uid: String, val text: String = "", val done: Boolean = false,
                       val time: Long = 0)

    /** A to-do id like the PC's: "t-" and 16 hex characters. */
    fun isUid(value: String): Boolean = UID.matches(value)

    /** A new to-do id from 8 random bytes. */
    fun uid(random: ByteArray): String {
        require(random.size == 8) { "8 bytes" }
        return "t-" + random.joinToString("") { "%02x".format(it) }
    }

    /** Not done first, then the most recently changed. */
    fun sorted(items: List<Todo>): List<Todo> =
        items.sortedWith(compareBy<Todo> { it.done }.thenByDescending { it.updated })

    /**
     * The list after a pull: the PC's items ([pc]), with the changes still waiting in the queue
     * ([waiting], oldest first) applied on top, so nothing you did offline vanishes before the PC has it.
     * [local] is the phone's copy before the pull (where a waiting add's item comes from).
     */
    fun merge(pc: List<Todo>, local: List<Todo>, waiting: List<Waiting>): List<Todo> {
        val result = LinkedHashMap<String, Todo>()
        for (item in pc) if (isUid(item.uid) && item.text.isNotBlank()) result[item.uid] = item.copy(pending = false)
        val before = local.associateBy { it.uid }
        for (change in waiting) {
            val current = result[change.uid]
            when (change.kind) {
                "todo_add" -> if (current == null) {
                    val text = before[change.uid]?.text ?: oneLine(change.text, TODO_MAX_TEXT)
                    if (text.isNotEmpty()) result[change.uid] = Todo(change.uid, text,
                        before[change.uid]?.done ?: false, before[change.uid]?.updated ?: change.time, pending = true)
                }
                "todo_done" -> if (current != null)
                    result[change.uid] = current.copy(done = change.done, updated = maxOf(current.updated, change.time),
                        pending = true)
                "todo_delete" -> result.remove(change.uid)
            }
        }
        return sorted(result.values.toList())
    }

    /**
     * The item [query] means, by its words (all of them in the text): one not done yet first, then an
     * exact match, then the shortest. Null if none matches. This picks one even when several fit: to act
     * on a change, use [matches] and ask which one when there are several.
     */
    fun find(items: List<Todo>, query: String): Todo? = matches(items, query).firstOrNull()

    /**
     * Every item [query] may mean (all its words are in the text, as the PC's TodoStore.matches does),
     * most likely first: not done yet, then the exact text, then the shortest, then the newest. When
     * exactly one of the best ones (the not-done ones if any match, else the done ones) is the query
     * itself, only that one comes back, as the PC's tool does; otherwise you get them all, so you can ask
     * which one. [includeDone] false leaves out the ones already done (for ticking off).
     */
    fun matches(items: List<Todo>, query: String, includeDone: Boolean = true): List<Todo> {
        val wanted = oneLine(query, TODO_MAX_TEXT).lowercase()
        // Whole words, as on the PC: "milk" doesn't pick "buttermilk", nor "it" "submit".
        fun wordsOf(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        val words = wordsOf(wanted)
        if (words.isEmpty()) return emptyList()
        fun exact(item: Todo) = oneLine(item.text, TODO_MAX_TEXT).lowercase() == wanted
        val found = items.filter { item ->
            val text = wordsOf(item.text).toSet()
            (includeDone || !item.done) && words.all { it in text }
        }.sortedWith(compareBy<Todo>({ it.done }, { !exact(it) }, { it.text.length }, { -it.updated }))
        if (found.isEmpty()) return found
        val best = found.filter { it.done == found[0].done }
        val exactOnes = best.filter { exact(it) }
        return if (exactOnes.size == 1) exactOnes else found
    }

    // ------------------------------------------------------------------ the offline queue

    /** Queued kinds that only copy a conversation to the PC's history: the first to go when it's full. */
    const val HISTORY = "history_import"
    /** To-do changes: the PC answers 423 for these while its to-do file can't be read. */
    val TODO_KINDS = setOf("todo_add", "todo_done", "todo_delete")
    /**
     * Changes that say when they were made ("changed_at"), so a newer change on the PC wins, and so an
     * item added on the phone carries the time you made it (a tick right after it isn't older than it).
     */
    val TIMED = setOf("memory_edit", "memory_delete", "todo_add", "todo_done", "todo_delete")

    /** What trimming the queue gives: the positions to drop, and whether it's still too long. */
    data class Trim(val drop: Set<Int>, val over: Boolean)

    /**
     * Keeps the queue (its items' kinds, oldest first) to [max] items without losing anything that
     * changes your data: only conversation copies ("history_import", oldest first) are dropped. If it's
     * still longer after that, nothing else goes and [Trim.over] is true, so you can be told.
     */
    fun trimQueue(kinds: List<String>, max: Int): Trim {
        var extra = kinds.size - max
        if (extra <= 0) return Trim(emptySet(), false)
        val drop = mutableSetOf<Int>()
        for ((i, kind) in kinds.withIndex()) {
            if (extra == 0) break
            if (kind == HISTORY) { drop += i; extra-- }
        }
        return Trim(drop, extra > 0)
    }

    /** What to do with a queued change after the PC's answer. */
    enum class Verdict {
        /** Applied (or already there): it leaves the queue. */
        DONE,
        /** The PC can't be used now (AURORA closed, or not signed in): it and the rest wait; no pull. */
        WAIT,
        /** A passing problem on the PC (an error, a busy store): it and the rest wait, but still pull. */
        LATER,
        /** Only this kind can't be done now (the PC's to-do file can't be read): keep it, go on. */
        SKIP,
        /** A 404 for a kind an older AURORA may not know: keep it and the rest, but still pull. */
        OLDER,
        /** Refused for good (the request itself is wrong): it leaves the queue, and you're told. */
        REFUSED,
    }

    /** Kinds an older AURORA may not know yet (it answers 404): kept for later instead of dropped. */
    val NEWER = setOf("history_import", "reminder_add", "todo_add", "todo_done", "todo_delete")

    /** What to do with a queued [kind] that got HTTP [status]. */
    fun verdict(kind: String, status: Int): Verdict = when {
        status == 200 -> Verdict.DONE
        status == 503 || status == 401 -> Verdict.WAIT
        status == 423 && kind in TODO_KINDS -> Verdict.SKIP
        status == 404 && kind in NEWER -> Verdict.OLDER
        status in 400..499 -> Verdict.REFUSED
        else -> Verdict.LATER                  // 5xx and anything unexpected: never thrown away for it
    }

    /** What a pull does with the secure copy: keep the PC's new one, delete it, or leave it as it is. */
    enum class VaultAction { SAVE, CLEAR, LEAVE }

    /**
     * What a pull does with the secure copy after GET /api/vault answered [status] and "on" ([on] null
     * when the answer had none). Only the PC's own clear answer (200: switched off, or "not_allowed")
     * deletes it. Any other status leaves it: a 401 or 403 can be a skewed clock or a new address the PC
     * doesn't know yet, and when the PC really disconnected this phone, Aurora.forget wipes it anyway.
     */
    fun vaultAction(status: Int, on: Boolean?): VaultAction = when {
        status == 200 && on == true -> VaultAction.SAVE
        status == 200 && on == false -> VaultAction.CLEAR
        else -> VaultAction.LEAVE
    }

    /**
     * Whether a pull may save the secure copy it fetched: only while the phone is still [paired] and no
     * wipe happened since the pull began ([since], the wipe count then; [now], the count at saving).
     * Signing out while a pull is saving must not bring the copy back.
     */
    fun mayKeepCopy(paired: Boolean, since: Int, now: Int): Boolean = paired && since == now

    /** A file name that is safe to keep in the phone's own folder (letters, digits, spaces, ".-_()"). */
    fun safeFileName(name: String): String {
        val clean = oneLine(name, 120).replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim('.', ' ')
        return clean.ifEmpty { "AURORA call.txt" }
    }

    // ------------------------------------------------------------------ reminders the PC took

    /** A reminder in the PC's list as the phone keeps it (GET /api/today's "reminders"). */
    data class PcReminder(val id: Int, val text: String, val due: String)

    /**
     * The PC's list after it accepted a local reminder as [taken] (POST /api/reminders answered its id):
     * the phone sets that alarm under the PC's id from now on, so it can ring only once, even before the
     * next pull. Nothing changes if the list already has that id.
     */
    fun withTaken(list: List<PcReminder>, taken: PcReminder): List<PcReminder> =
        if (taken.id <= 0 || list.any { it.id == taken.id }) list else list + taken

    // ------------------------------------------------------------------ one bad change doesn't hold the rest

    /** After this many passing failures (5xx) in a row, a queued change no longer holds back the others. */
    const val MAX_PASSING_FAILS = 3

    /** True when a change that failed [fails] times in a row (5xx) is passed over for this run, not waited on. */
    fun passOver(fails: Int): Boolean = fails >= MAX_PASSING_FAILS

    /**
     * The to-do items held back in one sync run. A change kept in the queue (the PC's list can't be read,
     * or it keeps failing) holds back every later change to the same item, so a tick or a delete never
     * reaches the PC before the item's add (it would answer 404, and the tick would be lost).
     */
    class TodoHold {
        private val held = HashSet<String>()

        /** [kind] for item [uid] stays in the queue this run: later changes to it wait too. */
        fun keep(kind: String, uid: String) {
            if (kind in TODO_KINDS && uid.isNotEmpty()) held += uid
        }

        /** True when [kind] for [uid] must wait, because an earlier change to the same item was kept. */
        fun waits(kind: String, uid: String): Boolean = kind in TODO_KINDS && uid.isNotEmpty() && uid in held
    }

    /**
     * True when a to-do change for [uid] that the PC answered 404 (no such item) can go: only when no
     * add for that item still waits in [queued] (kind to uid). Otherwise the PC simply doesn't have it yet.
     */
    fun missingTodoMayGo(uid: String, queued: List<Pair<String, String>>): Boolean =
        queued.none { (kind, other) -> kind == "todo_add" && other == uid }

    // ------------------------------------------------------------------ one at a time

    /** Lets only one caller in at a time; the others are turned away at once (check and set together). */
    class Gate {
        private val busy = AtomicBoolean(false)
        fun enter(): Boolean = busy.compareAndSet(false, true)
        fun leave() = busy.set(false)
    }
}
