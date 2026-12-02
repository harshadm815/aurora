package app.aurora.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedesignTest {
    // --- Chat formatting

    @Test
    fun code_blocks_are_split_from_text() {
        val parts = Format.parts("Here you go:\n```kotlin\nval x = 1\nprintln(x)\n```\nThat prints 1.")
        assertEquals(listOf(
            Format.Part(false, "Here you go:"),
            Format.Part(true, "val x = 1\nprintln(x)"),
            Format.Part(false, "That prints 1."),
        ), parts)
    }

    @Test
    fun plain_text_and_unclosed_fences_are_kept() {
        assertEquals(listOf(Format.Part(false, "Just words.")), Format.parts("Just words."))
        val unclosed = Format.parts("Start\n```\nnever closed")
        assertEquals(Format.Part(false, "Start"), unclosed[0])
        assertFalse(unclosed[1].code)
        assertTrue(unclosed[1].text.contains("never closed"))
    }

    // --- Memory search

    @Test
    fun memory_search_matches_every_word_and_the_category() {
        assertTrue(Format.matches("Likes green tea", "Preference", "green tea", ""))
        assertTrue(Format.matches("Likes green tea", "Preference", "TEA pref", ""))
        assertFalse(Format.matches("Likes green tea", "Preference", "coffee", ""))
        assertTrue(Format.matches("Lives in Pune", "Place", "", "place"))
        assertFalse(Format.matches("Lives in Pune", "Place", "", "Preference"))
    }

    // --- Home

    @Test
    fun greetings_follow_the_time_of_day() {
        assertEquals("Good morning", Format.greeting(8))
        assertEquals("Good afternoon", Format.greeting(14))
        assertEquals("Good evening", Format.greeting(19))
        assertEquals("Hello", Format.greeting(2))
    }

    @Test
    fun due_times_are_short_for_today() {
        assertEquals("18:00", Format.due("2026-11-15T18:00", "2026-11-15"))
        assertEquals("16 Nov 09:30", Format.due("2026-11-16T09:30", "2026-11-15"))
    }

    // --- AURORA on the phone (offline plan C)

    @Test
    fun only_pc_requests_wait_for_the_pc() {
        assertTrue(Format.needsPc("turn on the light"))
        assertTrue(Format.needsPc("switch the bedroom fan off"))
        assertTrue(Format.needsPc("open the folder with my invoices"))
        assertTrue(Format.needsPc("check my email"))
        assertTrue(Format.needsPc("take a screenshot"))
        assertTrue(Format.needsPc("what's the temperature in the room"))
        assertTrue(Format.needsPc("turn down the PC's volume"))
        assertTrue(Format.needsPc("play some music on my computer"))
        // The phone does these itself now (Skills.kt), or its model answers.
        assertFalse(Format.needsPc("Remind me to call Mum at 6"))
        assertFalse(Format.needsPc("what's the weather in Pune?"))
        assertFalse(Format.needsPc("what are my memories about work"))
        assertFalse(Format.needsPc("open WhatsApp"))
        assertFalse(Format.needsPc("set a timer for 10 minutes"))
        assertFalse(Format.needsPc("latest news about cricket"))
        assertFalse(Format.needsPc("Explain photosynthesis simply"))
        assertFalse(Format.needsPc("Help me write a birthday message for my sister"))
    }

    // --- Skills on the phone (SkillRules)

    @Test
    fun memories_are_found_by_their_words() {
        val memories = listOf("Sister's birthday is 3 March", "Car insurance renews in June", "Likes masala chai")
        assertEquals(listOf("Sister's birthday is 3 March"), SkillRules.relevant(memories, "when is my sister's birthday?", 3))
        assertEquals(listOf("Car insurance renews in June"), SkillRules.relevant(memories, "insurance", 3))
        assertEquals(listOf("Sister's birthday is 3 March"), SkillRules.relevant(memories, "birth", 3))   // longer forms too
        assertTrue(SkillRules.relevant(memories, "what do you know about me?", 3).isEmpty())     // only small words
        assertTrue(SkillRules.relevant(memories, "chai", 0).isEmpty())
    }

    @Test
    fun apps_are_matched_by_name() {
        val labels = listOf("WhatsApp Business", "WhatsApp", "Camera", "Google Maps", "Calculator")
        assertEquals(1, SkillRules.bestApp(labels, "WhatsApp"))                  // the same name beats a longer one
        assertEquals(1, SkillRules.bestApp(labels, "whatsapp app"))
        assertEquals(3, SkillRules.bestApp(labels, "maps"))
        assertEquals(4, SkillRules.bestApp(labels, "calc"))
        assertEquals(null, SkillRules.bestApp(labels, "Spotify"))
        assertEquals(null, SkillRules.bestApp(labels, "ma"))                     // too short to guess
    }

    @Test
    fun contacts_are_picked_only_when_clear() {
        val one = SkillRules.pickContact("Rahul", listOf("Rahul Sharma" to "+91 98765 43210", "Rahul Sharma" to "022 1234"))
        assertEquals("Rahul Sharma" to "+91 98765 43210", one.chosen)              // the best number of one contact
        val exact = SkillRules.pickContact("mum", listOf("Mum" to "111", "Mummy's office" to "222"))
        assertEquals("Mum" to "111", exact.chosen)
        val two = SkillRules.pickContact("Rahul", listOf("Rahul Sharma" to "1", "Rahul Verma" to "2"))
        assertEquals(null, two.chosen)                                            // never guess between people
        assertEquals(listOf("Rahul Sharma", "Rahul Verma"), two.choices)
        assertEquals(null, SkillRules.pickContact("Zed", emptyList()).chosen)
        assertTrue(SkillRules.pickContact("Zed", emptyList()).choices.isEmpty())          // nobody: the PC may answer
    }

    @Test
    fun a_contact_found_only_inside_a_word_is_never_picked() {
        // "text mum …" with only "Mummy's office" in the contacts: asked, never sent there.
        val inside = SkillRules.pickContact("mum", listOf("Mummy's office" to "222"))
        assertEquals(null, inside.chosen)
        assertEquals(listOf("Mummy's office"), inside.choices)
        val broker = SkillRules.pickContact("broker", listOf("Stockbrokers Ltd" to "333"))
        assertEquals(null, broker.chosen)
        // Whole words of the only contact found: picked.
        assertEquals("Rahul Sharma" to "1", SkillRules.pickContact("rahul", listOf("Rahul Sharma" to "1")).chosen)
        assertEquals("Anna Maria Lopez" to "4", SkillRules.pickContact("maria lopez", listOf("Anna Maria Lopez" to "4")).chosen)
        assertEquals("D’Souza Priya" to "5", SkillRules.pickContact("d'souza", listOf("D’Souza Priya" to "5")).chosen)
        assertTrue(SkillRules.wholeWords("Rahul", "Rahul Sharma"))
        assertFalse(SkillRules.wholeWords("Rahul", "Rahulkumar"))
        assertFalse(SkillRules.wholeWords("sharma rahul", "Rahul Sharma"))                 // in order
        assertFalse(SkillRules.wholeWords("", "Rahul Sharma"))
    }

    // --- The secure copy and the phone's model

    @Test
    fun the_secure_copy_reaches_the_model_only_soon_after_the_screen_lock_and_never_in_a_call() {
        val checked = 1_000_000L
        assertFalse(SkillRules.secureOpen(0L, 5_000L, inCall = false))                   // no check since AURORA started
        assertTrue(SkillRules.secureOpen(checked, checked + 60_000, inCall = false))
        assertTrue(SkillRules.secureOpen(checked, checked + SkillRules.SECURE_OPEN_MS, inCall = false))
        assertFalse(SkillRules.secureOpen(checked, checked + SkillRules.SECURE_OPEN_MS + 1, inCall = false))
        assertFalse(SkillRules.secureOpen(checked, checked + 1_000, inCall = true))       // spoken aloud: never
        assertFalse(SkillRules.secureOpen(checked, checked - 1, inCall = false))          // a clock that went back
    }

    @Test
    fun only_a_clear_match_points_to_the_secure_copy() {
        val secure = listOf("Bank PIN 4821", "Locker code 1234")
        assertTrue(SkillRules.clearly(secure, "what's my bank pin?"))
        assertTrue(SkillRules.clearly(secure, "locker"))
        assertFalse(SkillRules.clearly(secure, "is the bank open on sunday"))           // one word of a longer question
        assertFalse(SkillRules.clearly(secure, "what is it?"))                          // only small words
        assertFalse(SkillRules.clearly(emptyList(), "bank pin"))
    }

    @Test
    fun times_and_durations_read_naturally() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val now = 1_795_000_000_000L - 1_795_000_000_000L % 86_400_000L + 10 * 3_600_000L     // 10:00 UTC
        assertEquals("at 18:00", SkillRules.clock(now + 8 * 3_600_000L, now, utc))
        assertEquals("tomorrow at 09:00", SkillRules.clock(now + 23 * 3_600_000L, now, utc))
        assertTrue(SkillRules.clock(now + 3 * 86_400_000L, now, utc).matches(Regex("""on \d{1,2} \w{3} at 10:00""")))
        assertEquals("10 minutes", SkillRules.duration(600))
        assertEquals("1 minute 30 seconds", SkillRules.duration(90))
        assertEquals("1 hour 5 minutes", SkillRules.duration(3900))
        assertEquals("45 seconds", SkillRules.duration(45))
    }

    @Test
    fun replies_are_made_easy_to_say_in_a_call() {
        assertEquals("Pune: 24°C, clear.", SkillRules.spoken("Pune: 24°C, clear.\n(Source: Open-Meteo)"))
        assertEquals("On your to-do list: Buy milk. Call the bank.",
            SkillRules.spoken("On your to-do list:\n☐ Buy milk\n☐ Call the bank"))
        assertEquals("Read it at.", SkillRules.spoken("Read it at https://example.com/page"))
        val long = SkillRules.spoken("word ".repeat(200), max = 50)
        assertTrue(long.length <= 51 && long.endsWith("…"))
    }

    @Test
    fun only_topic_words_go_to_wikipedia() {
        val contacts = setOf("priya", "rahul")
        val isContact = { word: String -> word.lowercase() in contacts }
        assertEquals("sky blue", SkillRules.webTopic("why is the sky blue?", isContact))
        assertEquals("photosynthesis work", SkillRules.webTopic("How does photosynthesis work?", isContact))
        assertEquals("World War 2 start", SkillRules.webTopic("when did World War 2 start?", isContact))   // a short number is fine
        // Anything about you stays on the phone.
        assertEquals(null, SkillRules.webTopic("Should I tell Priya about my HIV test results?", isContact))
        assertEquals(null, SkillRules.webTopic("what are my test results", isContact))
        assertEquals(null, SkillRules.webTopic("is mine the best?", isContact))
        assertEquals(null, SkillRules.webTopic("who is Rahul", isContact))                 // a contact's name
        assertEquals(null, SkillRules.webTopic("whose number is +91 98765 43210", isContact))   // a phone number
        assertEquals(null, SkillRules.webTopic("what is 4111-1111-1111", isContact))
        assertEquals(null, SkillRules.webTopic("what is it?", isContact))                  // nothing to search for
    }

    @Test
    fun only_look_ups_are_done_when_the_pc_may_have_the_message() {
        assertTrue(SkillRules.readOnly(Ask.Calculate("2+2")))
        assertTrue(SkillRules.readOnly(Ask.TimeNow))
        assertTrue(SkillRules.readOnly(Ask.Weather(null, "today")))
        assertTrue(SkillRules.readOnly(Ask.Wiki("Pune")))
        assertTrue(SkillRules.readOnly(Ask.News("cricket")))
        assertTrue(SkillRules.readOnly(Ask.Battery))
        assertTrue(SkillRules.readOnly(Ask.Health("steps")))
        assertTrue(SkillRules.readOnly(Ask.Recall("birthday")))
        assertTrue(SkillRules.readOnly(Ask.TodoList))
        // These change something: done once, by the PC (the same op), never again here.
        assertFalse(SkillRules.readOnly(Ask.Remind(1L, "call Mum")))
        assertFalse(SkillRules.readOnly(Ask.Timer(60, "")))
        assertFalse(SkillRules.readOnly(Ask.Remember("the car is in bay 4")))
        assertFalse(SkillRules.readOnly(Ask.TodoAdd("milk")))
        assertFalse(SkillRules.readOnly(Ask.TodoDone("milk")))
        assertFalse(SkillRules.readOnly(Ask.TodoRemove("milk")))
        assertFalse(SkillRules.readOnly(Ask.TextContact("Mum", "hi")))
        assertFalse(SkillRules.readOnly(Ask.WakeAlarm(6, 0, "")))
        assertFalse(SkillRules.readOnly(Ask.OpenApp("notepad")))
        assertFalse(SkillRules.readOnly(Ask.Volume("up", false)))
    }

    @Test
    fun several_matching_to_dos_are_asked_about() {
        assertEquals("I couldn't find \"tea\" on your to-do list.", SkillRules.whichTodo("tea", emptyList()))
        val two = SkillRules.whichTodo("call", listOf("call mum", "call the plumber about the leak"))
        assertTrue(two.startsWith("Several items match: call mum; call the plumber about the leak."))
        assertTrue(two.contains("Which one?"))
        assertTrue(SkillRules.whichTodo("a", (1..7).map { "a$it" }).contains("(and 2 more)"))
    }

    @Test
    fun a_failed_text_says_why() {
        assertTrue(SkillRules.smsProblem(android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE).contains("signal"))
        assertTrue(SkillRules.smsProblem(android.telephony.SmsManager.RESULT_ERROR_RADIO_OFF).contains("airplane"))
        assertTrue(SkillRules.smsProblem(android.telephony.SmsManager.RESULT_ERROR_GENERIC_FAILURE).isNotEmpty())
    }

    // --- The phone model's prompt (PromptBudget)

    private fun chat(n: Int, length: Int = 20) =
        (0 until n).map { (if (it % 2 == 0) "user" else "assistant") to "turn $it ".padEnd(length, 'x') }

    @Test
    fun the_prompt_keeps_the_newest_turns_and_your_message() {
        val history = chat(5)
        val plan = PromptBudget.plan(history, emptyList(), room = 100_000, systemTokens = 300)
        assertEquals(history, plan.history)                                           // all fits
        val many = chat(21)
        val kept = PromptBudget.plan(many, emptyList(), room = 100_000, systemTokens = 300).history
        assertTrue(kept.size <= PromptBudget.MAX_TURNS)
        assertEquals(many.last(), kept.last())
        assertEquals("user", kept.first().first)
    }

    @Test
    fun the_oldest_turns_go_first_when_the_prompt_is_too_long() {
        val history = chat(9, length = 600)
        val room = PromptBudget.room(2048, 220)
        assertEquals(2048 - 220 - PromptBudget.SPARE_TOKENS, room)                      // in tokens, with 128 spare
        val plan = PromptBudget.plan(history, listOf("a note"), room, systemTokens = 300)
        assertEquals(history.last(), plan.history.last())
        assertTrue(plan.history.size < history.size)
        assertEquals(listOf("a note"), plan.notes)
        val used = 300 + 10 + plan.history.sumOf { PromptBudget.tokens(it.second) + if (it.first == "user") 14 else 10 } +
            PromptBudget.tokens(LocalBrain.NOTES) + 10 + plan.notes.sumOf { PromptBudget.tokens(it) + 2 }
        assertTrue(used <= room)
        // Too little room even for the notes: your message stays, cut if it must be, and the notes go.
        val tight = PromptBudget.plan(listOf("user" to "y".repeat(5000)), listOf("n".repeat(700)), room = 600, systemTokens = 300)
        assertTrue(tight.notes.isEmpty())
        assertEquals(1, tight.history.size)
        assertTrue(tight.history[0].second.isNotEmpty())
        assertTrue(300 + 10 + PromptBudget.tokens(tight.history[0].second) + 14 <= 600)
    }

    @Test
    fun digits_and_other_scripts_are_counted_generously() {
        assertEquals(10, PromptBudget.tokens("1234567890"))                             // Qwen reads digits one by one
        assertTrue(PromptBudget.tokens("नमस्ते दुनिया") >= "नमस्ते दुनिया".length)              // at least a token a character
        assertTrue(PromptBudget.tokens("hello there") <= 4)                            // English stays cheap
        assertEquals(3, PromptBudget.tokens("😀"))
        assertEquals("😀", PromptBudget.cut("😀😀", 4))                                  // never half a character
        assertEquals("", PromptBudget.cut("abc", 0))
        // A pasted list of numbers (or Devanagari) as the newest message: kept inside the context, so the
        // native code never has to cut the instructions off the prompt's start.
        val room = PromptBudget.room(2048, 220)
        for (pasted in listOf("98765 43210\n".repeat(400), "नमस्ते ".repeat(700))) {
            val plan = PromptBudget.plan(listOf("user" to pasted), listOf("a note"), room, systemTokens = 300)
            val used = 300 + 10 + PromptBudget.tokens(plan.history[0].second) + 14 +
                (if (plan.notes.isEmpty()) 0 else PromptBudget.tokens(LocalBrain.NOTES) + 10 + plan.notes.sumOf { PromptBudget.tokens(it) + 2 })
            assertTrue(used <= room)
            assertTrue(pasted.startsWith(plan.history[0].second))                       // its start is what's kept
        }
    }

    @Test
    fun the_prompt_start_stays_the_same_while_the_conversation_grows() {
        val room = 100_000
        val firsts = (9..16 step 2).map { n -> PromptBudget.plan(chat(n), emptyList(), room, 900).history.first() }
        assertEquals(firsts[0], firsts[1])                    // the first turn kept moves only every few messages
        assertTrue(firsts.distinct().size < firsts.size)
    }

    @Test
    fun notes_and_older_turns_are_kept_short() {
        val notes = PromptBudget.notes(listOf("a".repeat(500), "b".repeat(500), "c".repeat(500)))
        assertTrue(notes.sumOf { it.length } <= PromptBudget.NOTES_CHARS)
        assertEquals("a".repeat(500), notes[0])
        val shaped = PromptBudget.shape("Read https://news.google.com/rss/articles/CBMiAAAAAAAAAAAAAAAA?oc=5 now")
        assertEquals("Read (link) now", shaped)
        assertTrue(PromptBudget.shape("word ".repeat(400)).length <= PromptBudget.TURN_CHARS + 1)
    }

    @Test
    fun a_call_ends_only_after_twenty_seconds_of_real_silence() {
        val heard = 1_000_000L
        val answered = heard + 30_000                           // AURORA thought and spoke for 30 s
        assertFalse(CallQuiet.tooLong(answered + 1_000, heard, answered))
        assertTrue(CallQuiet.tooLong(answered + CallQuiet.SILENCE_MS + 1, heard, answered))
        assertTrue(CallQuiet.tooLong(heard + CallQuiet.SILENCE_MS + 1, heard, 0L))
    }

    @Test
    fun thinking_is_never_shown() {
        assertEquals("Hello!", Thinking.strip("<think>\n\n</think>\n\nHello!"))
        assertEquals("", Thinking.strip("<think>still working on it"))
        assertEquals("Plain answer.", Thinking.strip("Plain answer."))
    }

    // --- Offline reminders

    @Test
    fun reminder_times_are_read_as_local_time() {
        val due = Alarms.dueAt("2026-11-15T18:00")!!
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = due }
        assertEquals(18, calendar.get(java.util.Calendar.HOUR_OF_DAY))
        assertEquals(15, calendar.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(null, Alarms.dueAt("not a time"))
        assertEquals("r7", Alarms.key(7))
        assertTrue(Alarms.GRACE_MS in 10_000..120_000)          // the PC's announcement wins if it's on
    }

    // --- Call

    @Test
    fun call_states_drive_the_core() {
        assertEquals(CoreState.CONNECTING, CoreStates.of("connecting", muted = false, connected = false))
        assertEquals(CoreState.LISTENING, CoreStates.of("listening", muted = false, connected = true))
        assertEquals(CoreState.THINKING, CoreStates.of("thinking", muted = false, connected = true))
        assertEquals(CoreState.SPEAKING, CoreStates.of("speaking", muted = false, connected = true))
        assertEquals(CoreState.MUTED, CoreStates.of("listening", muted = true, connected = true))
        assertEquals(CoreState.RECONNECTING, CoreStates.of("reconnecting", muted = false, connected = false))
        assertEquals(CoreState.DISCONNECTED, CoreStates.of("ended", muted = false, connected = false))
        assertEquals("Muted: AURORA can't hear you", CoreStates.label(CoreState.MUTED))
    }

    @Test
    fun loudness_of_silence_and_speech() {
        assertEquals(0f, Levels.of(ByteArray(3200)), 0.001f)
        val loud = ByteArray(3200) { i -> if (i % 2 == 1) 0x30 else 0 }           // 12288 every sample
        assertTrue(Levels.of(loud) > 0.9f)
    }

    @Test
    fun transcript_skips_repeats_and_blanks() {
        val t = CallTranscript()
        t.you("What's the weather?"); t.you("What's the weather?"); t.aurora("  "); t.aurora("Sunny, 24 degrees.")
        assertEquals(listOf(Turn("you", "What's the weather?"), Turn("aurora", "Sunny, 24 degrees.")), t.turns())
        t.clear()
        assertTrue(t.turns().isEmpty())
    }

    @Test
    fun after_call_summary() {
        val summary = CallSummary(listOf(
            Turn("you", "What's on today?"),
            Turn("aurora", "You have a dentist appointment at 4. Nothing else."),
            Turn("you", "Remind me to buy milk at 6."),
            Turn("aurora", "Okay, I'll remind you to buy milk at 18:00."),
            Turn("you", "My sister's birthday is on the 3rd of March"),
            Turn("aurora", "Shall I remember that?"),
        ), durationMs = 125_000)
        assertEquals(3, summary.exchanges)
        assertEquals(listOf("You have a dentist appointment at 4.", "Okay, I'll remind you to buy milk at 18:00."), summary.points)
        assertEquals(listOf("Remind me to buy milk at 6"), summary.tasks)
        assertEquals(listOf("Shall I remember that?"), summary.followUps)
        assertEquals(listOf("My sister's birthday is on the 3rd of March"), summary.memoryCandidates)    // not questions or commands
        assertEquals("2:05", CallSummary.duration(125_000))
        assertEquals("2 min 5 s", CallSummary.spokenDuration(125_000))
        val text = summary.text("AURORA call")
        assertTrue(text.contains("You: Remind me to buy milk at 6.") && text.contains("AURORA: Shall I remember that?"))
    }
}
