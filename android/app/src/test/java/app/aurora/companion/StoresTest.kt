package app.aurora.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class StoresTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val minute = 60_000L

    // ------------------------------------------------------------------ local reminders

    @Test
    fun local_reminders_have_their_own_alarm_numbers_and_keys() {
        assertEquals(1_000_001, SyncRules.requestCode(1))
        assertEquals("l7", SyncRules.localKey(7))                      // the PC's are "r<id>": never the same
        assertTrue(SyncRules.requestCode(SyncRules.LOCAL_MAX) > 0)      // always fits in an Int
    }

    @Test
    fun next_number_counts_up_skips_used_and_goes_round() {
        assertEquals(1, SyncRules.nextNumber(0, emptyList()))
        assertEquals(5, SyncRules.nextNumber(4, emptyList()))
        assertEquals(7, SyncRules.nextNumber(4, listOf(5, 6)))
        assertEquals(1, SyncRules.nextNumber(SyncRules.LOCAL_MAX - 1, emptyList()))   // round again
        assertEquals(2, SyncRules.nextNumber(SyncRules.LOCAL_MAX - 1, listOf(1)))
        assertEquals(1, SyncRules.nextNumber(-3, emptyList()))           // a broken file starts again
    }

    @Test
    fun due_text_is_the_pcs_minute_and_reads_back() {
        val at = 1_795_000_000_000L                                      // 2026-11-18 (UTC), some seconds in
        val text = SyncRules.dueText(at, utc)
        assertEquals(16, text.length)
        assertEquals(at - at % minute, SyncRules.dueMillis(text, utc))   // seconds dropped, like the PC
        assertEquals(SyncRules.dueMillis("2026-11-15T18:00", utc), SyncRules.dueMillis("2026-11-15T18:00:42", utc))
        assertNull(SyncRules.dueMillis("tomorrow", utc))
        assertNull(SyncRules.dueMillis("2026-13-40T99:99", utc))         // not lenient
    }

    @Test
    fun local_reminders_the_pc_has_or_past_ones_go() {
        val now = SyncRules.dueMillis("2026-11-15T12:00", utc)!!
        fun local(n: Int, text: String, due: String) = SyncRules.LocalReminder(n, text, due, SyncRules.dueMillis(due, utc)!!)
        val items = listOf(
            local(1, "call  Mum", "2026-11-15T18:00"),                    // the PC has it (its text is cleaned)
            local(2, "water the plants", "2026-11-15T19:00"),             // the PC doesn't have it yet
            local(3, "call Mum", "2026-11-15T20:00"),                     // same text, another minute: kept
            local(4, "old one", "2026-11-15T11:00"),                      // past
            local(5, "just due", "2026-11-15T12:00"),                     // due now: still within the grace
        )
        val pc = listOf("call Mum" to "2026-11-15T18:00", "something else" to "2026-11-15T19:00")
        val kept = SyncRules.keepLocal(items, pc, now + 10_000, Alarms.GRACE_MS).map { it.n }
        assertEquals(listOf(2, 3, 5), kept)
        assertEquals(listOf(2, 3), SyncRules.keepLocal(items, pc, now + 5 * minute, Alarms.GRACE_MS).map { it.n })
        assertEquals(listOf(1, 2, 3, 5), SyncRules.keepLocal(items, emptyList(), now, Alarms.GRACE_MS).map { it.n })
    }

    // ------------------------------------------------------------------ text

    @Test
    fun one_line_removes_control_and_direction_characters() {
        assertEquals("buy milk now", SyncRules.oneLine("  buy\nmilk\t‮now\u0000 ", 300))
        assertEquals("abc", SyncRules.oneLine("abcdef", 3))
        assertEquals("", SyncRules.oneLine(" \n ", 300))
    }

    // ------------------------------------------------------------------ to-dos

    private fun todo(uid: Char, text: String, done: Boolean = false, updated: Long = 100, pending: Boolean = false) =
        SyncRules.Todo("t-" + uid.toString().repeat(16), text, done, updated, pending)

    @Test
    fun uids_match_the_pcs() {
        val uid = SyncRules.uid(byteArrayOf(0, 1, 2, 10, 15, 16, 127, -1))
        assertEquals("t-0001020a0f107fff", uid)
        assertTrue(SyncRules.isUid(uid))
        assertFalse(SyncRules.isUid("t-0001020A0F107FFF"))              // the PC accepts lower-case hex only
        assertFalse(SyncRules.isUid("t-123"))
        assertFalse(SyncRules.isUid("op-0001020a0f107fff"))
    }

    @Test
    fun not_done_first_then_newest() {
        val items = listOf(todo('a', "old", updated = 1), todo('b', "done", done = true, updated = 9),
            todo('c', "new", updated = 5))
        assertEquals(listOf("new", "old", "done"), SyncRules.sorted(items).map { it.text })
    }

    @Test
    fun a_pull_keeps_what_still_waits_for_the_pc() {
        val pc = listOf(todo('a', "milk"), todo('b', "bread"), todo('c', "eggs", done = true),
            SyncRules.Todo("bad", "no uid", false, 1))
        val local = listOf(todo('d', "call the bank", updated = 200, pending = true), todo('a', "milk"))
        val waiting = listOf(
            SyncRules.Waiting("todo_add", todo('d', "").uid, "call the bank", time = 200),
            SyncRules.Waiting("todo_done", todo('a', "").uid, done = true, time = 300),
            SyncRules.Waiting("todo_delete", todo('b', "").uid, time = 300),
            SyncRules.Waiting("todo_done", todo('z', "").uid, done = true, time = 300),   // gone on the PC: nothing
        )
        val merged = SyncRules.merge(pc, local, waiting)
        assertEquals(listOf("call the bank", "milk", "eggs"), merged.map { it.text })
        assertTrue(merged.first { it.text == "call the bank" }.pending)
        val milk = merged.first { it.text == "milk" }
        assertTrue(milk.done && milk.pending && milk.updated == 300L)
        assertFalse(merged.first { it.text == "eggs" }.pending)          // straight from the PC
    }

    @Test
    fun a_pull_with_nothing_waiting_is_the_pcs_list() {
        val pc = listOf(todo('a', "milk", pending = true))
        val merged = SyncRules.merge(pc, listOf(todo('q', "only here", pending = true)), emptyList())
        assertEquals(listOf("milk"), merged.map { it.text })              // the PC deleted "only here"
        assertFalse(merged[0].pending)
    }

    @Test
    fun an_add_the_pc_already_has_isnt_doubled() {
        val pc = listOf(todo('a', "milk from PC"))
        val merged = SyncRules.merge(pc, listOf(todo('a', "milk")), listOf(SyncRules.Waiting("todo_add", todo('a', "").uid, "milk")))
        assertEquals(listOf("milk from PC"), merged.map { it.text })
    }

    @Test
    fun find_by_words_prefers_not_done_then_exact() {
        val items = listOf(todo('a', "buy milk", done = true), todo('b', "buy oat milk"), todo('c', "Milk"),
            todo('d', "call Mum"))
        assertEquals("Milk", SyncRules.find(items, "milk")?.text)          // exact
        assertEquals("buy oat milk", SyncRules.find(items, "buy milk")?.text)   // "buy milk" is already done
        assertEquals("buy oat milk", SyncRules.find(items, "oat")?.text)
        assertEquals("call Mum", SyncRules.find(items, "MUM")?.text)
        assertNull(SyncRules.find(items, "bread"))
        assertNull(SyncRules.find(items, "  "))
        assertEquals("buy milk", SyncRules.find(listOf(todo('a', "buy milk", done = true)), "milk")?.text)
    }

    // ------------------------------------------------------------------ several to-dos match (#18)

    @Test
    fun several_matches_all_come_back_most_likely_first() {
        val items = listOf(todo('a', "call the plumber about the leak"), todo('b', "call mum"),
            todo('c', "buy bread"))
        assertEquals(listOf("call mum", "call the plumber about the leak"),
            SyncRules.matches(items, "call").map { it.text })              // ask which one: don't pick
        assertEquals(listOf("call mum"), SyncRules.matches(items, "mum").map { it.text })
        assertTrue(SyncRules.matches(items, "rent").isEmpty())
        assertTrue(SyncRules.matches(items, "  ").isEmpty())
        val words = listOf(todo('a', "buttermilk"), todo('b', "submit the form"))
        assertTrue(SyncRules.matches(words, "milk").isEmpty())             // whole words, as on the PC
        assertTrue(SyncRules.matches(words, "it").isEmpty())
    }

    @Test
    fun one_exact_match_is_clear_like_on_the_pc() {
        val items = listOf(todo('a', "pay rent"), todo('b', "repay Rahul"), todo('c', "Pay"))
        assertEquals(listOf("Pay"), SyncRules.matches(items, "pay").map { it.text })
        val twice = listOf(todo('a', "milk", updated = 1), todo('b', "Milk", updated = 2), todo('c', "oat milk"))
        assertEquals(3, SyncRules.matches(twice, "milk").size)             // two exact ones: still ask
    }

    @Test
    fun a_done_exact_match_doesnt_hide_a_not_done_one() {
        val items = listOf(todo('a', "milk", done = true), todo('b', "buy oat milk"))
        assertEquals(listOf("buy oat milk", "milk"), SyncRules.matches(items, "milk").map { it.text })
        assertEquals(listOf("buy oat milk"), SyncRules.matches(items, "milk", includeDone = false).map { it.text })
        assertEquals("buy oat milk", SyncRules.find(items, "milk")?.text)
    }

    // ------------------------------------------------------------------ the queue (#2, #6, #0/#28)

    @Test
    fun a_full_queue_drops_conversation_copies_first_and_never_your_changes() {
        val kinds = listOf("todo_add") + List(250) { "history_import" }
        val trim = SyncRules.trimQueue(kinds, 200)
        assertFalse(0 in trim.drop)                                        // the to-do add stays
        assertEquals(51, trim.drop.size)
        assertEquals((1..51).toSet(), trim.drop)                           // the oldest copies go
        assertFalse(trim.over)
    }

    @Test
    fun only_changes_left_means_nothing_is_dropped_and_you_are_told() {
        val kinds = listOf("history_import") + List(205) { listOf("todo_add", "memory_add", "upload", "chat", "reminder_add")[it % 5] }
        val trim = SyncRules.trimQueue(kinds, 200)
        assertEquals(setOf(0), trim.drop)
        assertTrue(trim.over)
        assertEquals(SyncRules.Trim(emptySet(), false), SyncRules.trimQueue(List(200) { "todo_add" }, 200))
    }

    @Test
    fun only_a_clear_refusal_drops_a_queued_change() {
        val v = SyncRules::verdict
        assertEquals(SyncRules.Verdict.DONE, v("upload", 200))
        assertEquals(SyncRules.Verdict.WAIT, v("chat", 503))
        assertEquals(SyncRules.Verdict.WAIT, v("memory_add", 401))
        for (status in listOf(500, 502, 504)) {
            assertEquals(SyncRules.Verdict.LATER, v("upload", status))      // a passing PC problem: kept
            assertEquals(SyncRules.Verdict.LATER, v("todo_add", status))
        }
        for (status in listOf(400, 403, 413, 422)) assertEquals(SyncRules.Verdict.REFUSED, v("upload", status))
        assertEquals(SyncRules.Verdict.REFUSED, v("reminder_add", 409))
        assertEquals(SyncRules.Verdict.OLDER, v("todo_add", 404))
        assertEquals(SyncRules.Verdict.REFUSED, v("memory_edit", 404))
    }

    @Test
    fun a_change_that_keeps_failing_stops_holding_the_rest_after_three_times() {
        assertEquals(3, SyncRules.MAX_PASSING_FAILS)
        assertFalse(SyncRules.passOver(1))                                  // waited on, with the rest
        assertFalse(SyncRules.passOver(2))
        assertTrue(SyncRules.passOver(3))                                   // passed over, still kept
        assertTrue(SyncRules.passOver(40))
    }

    @Test
    fun a_tick_waits_while_its_add_is_held_back() {
        val uid = "t-0123456789abcdef"
        val hold = SyncRules.TodoHold()
        assertFalse(hold.waits("todo_done", uid))
        hold.keep("todo_add", uid)                                          // 423, or failing: kept this run
        assertTrue(hold.waits("todo_done", uid))                            // so the tick isn't sent (and lost)
        assertTrue(hold.waits("todo_delete", uid))
        assertFalse(hold.waits("todo_done", "t-fedcba9876543210"))          // other items go on
        assertFalse(hold.waits("memory_add", uid))
        hold.keep("chat", "t-fedcba9876543210")                             // only to-do changes hold
        assertFalse(hold.waits("todo_done", "t-fedcba9876543210"))
        hold.keep("todo_done", "")
        assertFalse(hold.waits("todo_done", ""))
    }

    @Test
    fun a_404_drops_a_tick_only_when_its_add_no_longer_waits() {
        val uid = "t-0123456789abcdef"
        assertTrue(SyncRules.missingTodoMayGo(uid, listOf("todo_done" to uid, "chat" to "")))
        assertFalse(SyncRules.missingTodoMayGo(uid, listOf("todo_add" to uid, "todo_done" to uid)))
        assertTrue(SyncRules.missingTodoMayGo(uid, listOf("todo_add" to "t-fedcba9876543210")))
    }

    @Test
    fun an_unreadable_todo_list_on_the_pc_holds_only_todo_changes() {
        for (kind in listOf("todo_add", "todo_done", "todo_delete"))
            assertEquals(SyncRules.Verdict.SKIP, SyncRules.verdict(kind, 423))
        assertEquals(SyncRules.Verdict.REFUSED, SyncRules.verdict("memory_add", 423))
    }

    @Test
    fun an_add_carries_when_you_made_it() {
        assertTrue("todo_add" in SyncRules.TIMED)                          // so a tick right after it isn't "older"
        assertTrue("todo_done" in SyncRules.TIMED && "todo_delete" in SyncRules.TIMED)
        assertFalse("chat" in SyncRules.TIMED)
    }

    @Test
    fun a_refused_transcript_gets_a_safe_name_on_the_phone() {
        assertEquals("AURORA call 2026-11-15 1800.txt", SyncRules.safeFileName("AURORA call 2026-11-15 1800.txt"))
        assertEquals("_.._secret.txt", SyncRules.safeFileName("/../secret.txt"))
        assertEquals("AURORA call.txt", SyncRules.safeFileName("..."))
        assertFalse(SyncRules.safeFileName("a/b\\c:d").contains(Regex("[/\\\\:]")))
    }

    // ------------------------------------------------------------------ the secure copy (#1)

    @Test
    fun the_secure_copy_goes_unless_the_pc_keeps_allowing_it() {
        val a = SyncRules::vaultAction
        assertEquals(SyncRules.VaultAction.SAVE, a(200, true))
        assertEquals(SyncRules.VaultAction.CLEAR, a(200, false))           // switched off, or "not_allowed"
        assertEquals(SyncRules.VaultAction.LEAVE, a(200, null))            // no clear answer: kept
        assertEquals(SyncRules.VaultAction.LEAVE, a(404, false))           // an older PC
        assertEquals(SyncRules.VaultAction.LEAVE, a(500, false))
    }

    @Test
    fun only_the_pcs_clear_answer_deletes_the_secure_copy() {
        // A skewed clock (401) or an address the PC doesn't know yet (403) must not delete the copy you
        // need away from home; a phone the PC really disconnected is wiped by Aurora.forget instead.
        for (status in listOf(401, 403, 409, 423, 503))
            for (on in listOf(true, false, null))
                assertEquals(SyncRules.VaultAction.LEAVE, SyncRules.vaultAction(status, on))
    }

    @Test
    fun a_copy_fetched_before_a_sign_out_is_never_saved() {
        assertTrue(SyncRules.mayKeepCopy(paired = true, since = 4, now = 4))
        assertFalse(SyncRules.mayKeepCopy(paired = false, since = 4, now = 4))   // signed out, not wiped yet
        assertFalse(SyncRules.mayKeepCopy(paired = true, since = 4, now = 5))    // wiped (and paired again) since
    }

    // ------------------------------------------------------------------ a reminder the PC took (#5)

    @Test
    fun a_taken_reminder_joins_the_pcs_list_once() {
        val list = listOf(SyncRules.PcReminder(3, "water the plants", "2026-11-15T19:00"))
        val taken = SyncRules.PcReminder(7, "call Mum", "2026-11-15T18:00")
        assertEquals(listOf(3, 7), SyncRules.withTaken(list, taken).map { it.id })
        assertEquals(list, SyncRules.withTaken(list, taken.copy(id = 3)))  // already there
        assertEquals(list, SyncRules.withTaken(list, taken.copy(id = 0)))
    }

    @Test
    fun text_is_cleaned_like_the_pc_so_reminders_still_match() {
        assertEquals("call Mum", SyncRules.oneLine("call Mum", 500))  // Python splits on it too
        assertEquals("ab", SyncRules.oneLine("a​b", 500))             // zero-width: deleted, not a space
        assertEquals("ab", SyncRules.oneLine("a\rb", 500))
        assertEquals("a b", SyncRules.oneLine("a b　", 500))
        val now = SyncRules.dueMillis("2026-11-15T12:00", utc)!!
        val local = listOf(SyncRules.LocalReminder(1, "call Mum​", "2026-11-15T18:00",
            SyncRules.dueMillis("2026-11-15T18:00", utc)!!))
        assertTrue(SyncRules.keepLocal(local, listOf("call Mum" to "2026-11-15T18:00"), now, Alarms.GRACE_MS).isEmpty())
    }

    @Test
    fun text_is_stripped_of_exactly_the_pcs_characters() {
        // The same as aurora/tools/untrusted.py one_line (checked against it): only its _CONTROL characters
        // go, and only what Python's split() splits on becomes a space.
        assertEquals("a\u00adb", SyncRules.oneLine("a\u00adb", 500))         // soft hyphen stays
        assertEquals("\ufeffab", SyncRules.oneLine("\ufeffab", 500))         // BOM stays
        assertEquals("a\u0080b", SyncRules.oneLine("a\u0080b", 500))         // C1 stays
        assertEquals("a\u2060b", SyncRules.oneLine("a\u2060b", 500))         // word joiner stays
        assertEquals("a b", SyncRules.oneLine("a\u0085b", 500))               // NEL is a space to Python
        assertEquals("ab", SyncRules.oneLine("a\u001cb", 500))                // a control character goes
        assertEquals("ab", SyncRules.oneLine("a\u200bb\u2066", 500))
        assertEquals("a b", SyncRules.oneLine("a\u202fb\u3000", 500))
        // Cut where Python cuts (code points), and a reminder keeps a space the cut leaves, as the PC does.
        assertEquals("\ud83d\ude00\ud83d\ude00", SyncRules.oneLine("\ud83d\ude00\ud83d\ude00\ud83d\ude00", 2))
        assertEquals("ab ", SyncRules.oneLine("ab cd", 3, strip = false))
        assertEquals("ab", SyncRules.oneLine("ab cd", 3))
    }

    // ------------------------------------------------------------------ the cable: asked before sending (R11)

    @Test
    fun the_cable_counts_as_not_connected_only_when_nothing_answers_before_the_request() {
        // Something that answers (AURORA's "GET /"): reachable.
        java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val answering = Thread {
                try {
                    server.accept().use { socket ->
                        // Read the request first, as AURORA does (closing with it unread resets the line on Windows).
                        val reader = socket.getInputStream().bufferedReader()
                        while (reader.readLine()?.isNotEmpty() == true) { }
                        socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    }
                } catch (error: java.io.IOException) { }
            }.apply { start() }
            assertTrue(answersAt("127.0.0.1", server.localPort, 2000))
            answering.join(2000)
        }
        // What adb does when nothing listens on the PC: takes the connection, then closes it without a byte.
        java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val closing = Thread {
                try { server.accept().close() } catch (error: java.io.IOException) { }
            }.apply { start() }
            assertFalse(answersAt("127.0.0.1", server.localPort, 2000))
            closing.join(2000)
        }
        // Nothing there at all.
        val port = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFalse(answersAt("127.0.0.1", port, 500))
    }

    // ------------------------------------------------------------------ one sync at a time (#4)

    @Test
    fun only_one_caller_gets_through_the_gate() {
        val gate = SyncRules.Gate()
        val inside = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val entered = java.util.concurrent.atomic.AtomicInteger()
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = List(16) {
            Thread {
                start.await()
                repeat(500) {
                    if (gate.enter()) {
                        entered.incrementAndGet()
                        most.accumulateAndGet(inside.incrementAndGet()) { a, b -> maxOf(a, b) }
                        inside.decrementAndGet()
                        gate.leave()
                    }
                }
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, most.get())
        assertTrue(entered.get() > 0)
        assertTrue(gate.enter())
        assertFalse(gate.enter())                                          // a second one is turned away
    }
}
