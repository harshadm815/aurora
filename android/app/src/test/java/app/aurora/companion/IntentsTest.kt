package app.aurora.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class IntentsTest {
    private val utc = TimeZone.getTimeZone("UTC")

    /** 2026-12-[day] at [hour]:[minute], UTC. 1 December 2026 is a Tuesday. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(utc).apply {
        clear(); set(2026, Calendar.DECEMBER, day, hour, minute)
    }.timeInMillis

    private val morning = at(1, 10)

    private fun ask(message: String, now: Long = morning): Ask? = Intents.parse(message, now, utc)

    // --- Reminders

    @Test
    fun at_six_means_the_next_six_oclock() {
        assertEquals(Ask.Remind(at(1, 18), "call Mum"), ask("remind me at 6 to call Mum"))
        assertEquals(Ask.Remind(at(1, 6), "call Mum"), ask("remind me at 6 to call Mum", now = at(1, 5)))
        assertEquals(Ask.Remind(at(2, 6), "call Mum"), ask("Remind me at 6 to call Mum.", now = at(1, 19)))
        assertEquals(Ask.Remind(at(1, 18), "call Mum"), ask("remind me to call Mum at 6"))
        assertEquals(Ask.Remind(at(1, 18, 30), "pay the rent"), ask("remind me at 6:30 to pay the rent"))
    }

    @Test
    fun explicit_times_and_day_words() {
        assertEquals(Ask.Remind(at(1, 18), "call"), ask("remind me at 6 pm to call"))
        assertEquals(Ask.Remind(at(1, 18, 30), "leave"), ask("remind me at 18:30 to leave"))
        assertEquals(Ask.Remind(at(2, 9), "stretch"), ask("remind me at 9 am to stretch"))      // 9 am has passed today
        assertEquals(Ask.Remind(at(2, 9), "submit the report"), ask("remind me tomorrow at 9 to submit the report"))
        assertEquals(Ask.Remind(at(2, 9), "submit the report"), ask("remind me to submit the report tomorrow at 9"))
        assertEquals(Ask.Remind(at(1, 20), "take the bins out"), ask("remind me tonight at 8 to take the bins out"))
        assertEquals(Ask.Remind(at(1, 20), "take the bins out"), ask("remind me to take the bins out at 8 tonight"))
        assertEquals(Ask.Remind(at(1, 12), "eat"), ask("remind me at noon to eat"))
        assertEquals(Ask.Remind(at(2, 0), "lock up"), ask("remind me at midnight to lock up"))
        assertEquals(Ask.Remind(at(1, 19), "water the plants"), ask("set a reminder for 7 pm to water the plants"))
        assertEquals(Ask.Remind(at(1, 15), "the meeting"), ask("remind me about the meeting at 3"))
        assertEquals(Ask.Remind(at(2, 9), "the plumber is coming"), ask("remind me tomorrow at 9 that the plumber is coming"))
        assertEquals(Ask.Remind(at(2, 6), "leave"), ask("remind me at 06:00 to leave"))          // 24-hour: not 18:00
        assertEquals(Ask.Remind(at(1, 15), "call"), ask("remind me this afternoon at 3 to call"))
    }

    @Test
    fun relative_times() {
        assertEquals(Ask.Remind(morning + 20 * 60_000L, "stretch"), ask("remind me in 20 minutes to stretch"))
        assertEquals(Ask.Remind(morning + 3_600_000L, "call Mum"), ask("remind me to call Mum in an hour"))
        assertEquals(Ask.Remind(morning + 2 * 3_600_000L, "check the oven"), ask("Remind me in 2 hours to check the oven"))
        assertEquals(Ask.Remind(morning + 1_800_000L, "turn the gas off"), ask("remind me in half an hour to turn the gas off"))
        assertEquals(Ask.Remind(morning + 9_000_000L, "leave"), ask("remind me in 2 hours 30 minutes to leave"))
        assertEquals(Ask.Remind(morning + 600_000L, "Reminder"), ask("remind me in 10 minutes"))
    }

    @Test
    fun politeness_around_a_request_is_ignored() {
        assertEquals(Ask.Remind(at(1, 18), "call Mum"), ask("Aurora, could you please remind me at 6 to call Mum?"))
        assertEquals(Ask.Remind(at(1, 18), "call Mum"), ask("hey aurora remind me to call Mum at 6 please"))
    }

    @Test
    fun things_that_are_not_reminders() {
        assertNull(ask("remind me when you're free"))
        assertNull(ask("remind me to read chapter 9"))             // "9" alone isn't a time
        assertNull(ask("remind me at 25 to call"))
        assertNull(ask("remind me at 6:75 to call"))
        assertNull(ask("remind me"))
    }

    @Test
    fun reminder_limits_match_the_pc() {
        assertNull(Intents.reminderProblem(morning + 60_000L, morning))
        assertNull(Intents.reminderProblem(morning + 24 * 3_600_000L, morning))
        assertEquals("That time has already passed.", Intents.reminderProblem(morning - 1, morning))
        assertEquals("That time has already passed.", Intents.reminderProblem(morning, morning))
        assertEquals("I can only set reminders up to 24 hours ahead (like on your PC).",
            Intents.reminderProblem(morning + 24 * 3_600_000L + 60_000L, morning))
        val today = ask("remind me today at 8 am to call") as Ask.Remind      // 8 am today has passed
        assertEquals(at(1, 8), today.dueMillis)
        assertEquals("That time has already passed.", Intents.reminderProblem(today.dueMillis, morning))
        assertEquals(24, Intents.REMINDER_MAX_HOURS)
    }

    @Test
    fun reminders_are_listed() {
        assertEquals(Ask.ListReminders, ask("what are my reminders"))
        assertEquals(Ask.ListReminders, ask("any reminders today?"))
        assertEquals(Ask.ListReminders, ask("show my reminders"))
        assertEquals(Ask.ListReminders, ask("do I have any reminders"))
    }

    // --- Timers and alarms

    @Test
    fun timers() {
        assertEquals(Ask.Timer(600, ""), ask("set a timer for 10 minutes"))
        assertEquals(Ask.Timer(90, "the eggs"), ask("timer 90 seconds for the eggs"))
        assertEquals(Ask.Timer(600, ""), ask("10 minute timer"))
        assertEquals(Ask.Timer(300, "pasta"), ask("set a 5-minute timer for pasta"))
        assertEquals(Ask.Timer(5400, ""), ask("set a timer for an hour and a half"))
        assertEquals(Ask.Timer(5400, ""), ask("start a timer for 1 hour 30 minutes"))
        assertNull(ask("set a timer"))
        assertNull(ask("timer"))
    }

    @Test
    fun wake_alarms() {
        assertEquals(Ask.WakeAlarm(6, 30, ""), ask("wake me up at 6:30"))        // waking up: the morning
        assertEquals(Ask.WakeAlarm(7, 0, ""), ask("set an alarm for 7 am"))
        assertEquals(Ask.WakeAlarm(18, 0, ""), ask("set an alarm for 6"))         // the next 6 o'clock
        assertEquals(Ask.WakeAlarm(6, 0, "the flight"), ask("wake me up at 6 tomorrow for the flight"))
        assertEquals(Ask.WakeAlarm(6, 0, ""), ask("wake me up tomorrow at 6"))
        assertEquals(Ask.WakeAlarm(6, 30, "gym"), ask("set an alarm for 6:30 am for gym"))
        assertEquals(Ask.WakeAlarm(18, 0, ""), ask("set an alarm in 8 hours"))
        assertNull(ask("set an alarm"))
        assertNull(ask("my alarm didn't go off"))
        assertNull(ask("wake me up when september ends"))
    }

    // --- Phone tools

    @Test
    fun torch_panels_battery_and_volume() {
        assertEquals(Ask.Torch(true), ask("turn on the torch"))
        assertEquals(Ask.Torch(true), ask("switch on the flashlight"))
        assertEquals(Ask.Torch(false), ask("torch off"))
        assertEquals(Ask.Torch(false), ask("turn the flashlight off"))
        assertEquals(Ask.SettingsPanel("wifi"), ask("turn on wifi"))
        assertEquals(Ask.SettingsPanel("wifi"), ask("Turn off the Wi-Fi"))
        assertEquals(Ask.SettingsPanel("bluetooth"), ask("open bluetooth settings"))
        assertEquals(Ask.SettingsPanel("internet"), ask("turn on mobile data"))
        assertEquals(Ask.Battery, ask("how much battery"))
        assertEquals(Ask.Battery, ask("battery level"))
        assertEquals(Ask.Battery, ask("what's my battery?"))
        assertEquals(Ask.Volume("up", false), ask("turn up the volume"))
        assertEquals(Ask.Volume("down", false), ask("volume down"))
        assertEquals(Ask.Volume("mute", false), ask("mute"))
        assertEquals(Ask.Volume("max", false), ask("max volume"))
        assertNull(ask("turn on the lights"))                      // the PC's lights
        assertNull(ask("turn up the volume on my pc"))
        assertFalse(ask("what's the battery life of the iPhone 15") is Ask.Battery)
    }

    @Test
    fun health_questions() {
        assertEquals(Ask.Health("steps"), ask("how many steps today"))
        assertEquals(Ask.Health("steps"), ask("how many steps have I walked"))
        assertEquals(Ask.Health("sleep"), ask("how did I sleep"))
        assertEquals(Ask.Health("sleep"), ask("how long did I sleep last night"))
        assertEquals(Ask.Health("screen_time"), ask("my screen time"))
        assertEquals(Ask.Health("screen_time"), ask("what's my screen time today"))
    }

    @Test
    fun calls_need_a_person() {
        assertEquals(Ask.CallContact("Mum"), ask("call Mum"))
        assertEquals(Ask.CallContact("Rahul"), ask("phone Rahul"))
        assertEquals(Ask.CallContact("Dad"), ask("give Dad a call"))
        assertEquals(Ask.CallContact("mum"), ask("call my mum"))
        assertEquals(Ask.CallContact("Rahul Sharma"), ask("ring Rahul Sharma"))
        assertNull(ask("call me"))
        assertNull(ask("call me when you're free"))
        assertNull(ask("call me later"))
        assertNull(ask("call AURORA"))
        assertNull(ask("call it a day"))
        assertNull(ask("call the shots"))
        assertNull(ask("call an ambulance"))
    }

    @Test
    fun texts_need_a_person_and_split_the_message() {
        assertEquals(Ask.TextContact("Mum", "I'm running late"), ask("text Mum I'm running late"))
        assertEquals(Ask.TextContact("Rahul", "hi"), ask("send a message to Rahul saying hi"))
        assertEquals(Ask.TextContact("Dad", "the train is late"), ask("sms Dad that the train is late"))
        assertEquals(Ask.TextContact("Mum", "on my way"), ask("message Mum: on my way"))
        assertEquals(Ask.TextContact("Rahul", "hi"), ask("send Rahul a message saying hi"))
        assertEquals(Ask.TextContact("Mum", "I'm late, sorry"), ask("text Mum I'm late, sorry"))
        assertEquals(Ask.TextContact("Mum", ""), ask("text Mum"))
        assertNull(ask("text me the link"))
        assertNull(ask("message received"))
        assertNull(ask("text size bigger"))
    }

    @Test
    fun opening_apps_but_not_doors_or_files() {
        assertEquals(Ask.OpenApp("WhatsApp"), ask("open WhatsApp"))
        assertEquals(Ask.OpenApp("camera"), ask("launch camera"))
        assertEquals(Ask.OpenApp("camera"), ask("open the camera app"))
        assertEquals(Ask.OpenApp("Google Maps"), ask("can you open Google Maps"))
        assertNull(ask("open"))
        assertNull(ask("open the window"))
        assertNull(ask("open the door"))
        assertNull(ask("open the pod bay doors"))
        assertNull(ask("open report.pdf"))
        assertNull(ask("open my email"))
        assertNull(ask("open a new tab"))
        assertNull(ask("open YouTube on my PC"))
    }

    // --- To-dos

    @Test
    fun todos() {
        assertEquals(Ask.TodoAdd("milk"), ask("add milk to my to-do list"))
        assertEquals(Ask.TodoAdd("buy milk"), ask("to-do: buy milk"))
        assertEquals(Ask.TodoAdd("call the bank"), ask("add a task to call the bank"))
        assertEquals(Ask.TodoAdd("renew passport"), ask("put renew passport on my todo list"))
        assertEquals(Ask.TodoList, ask("what's on my to-do list"))
        assertEquals(Ask.TodoList, ask("show my tasks"))
        assertEquals(Ask.TodoList, ask("open my to-do list"))
        assertEquals(Ask.TodoDone("milk"), ask("mark milk as done"))
        assertEquals(Ask.TodoDone("milk"), ask("tick off milk"))
        assertEquals(Ask.TodoDone("milk"), ask("done: milk"))
        assertEquals(Ask.TodoDone("milk"), ask("cross milk off my list"))
        assertEquals(Ask.TodoRemove("milk"), ask("remove milk from my to-do list"))
        assertEquals(Ask.TodoRemove("milk"), ask("delete the task milk"))
        assertNull(ask("I bought milk"))                            // too vague
        assertNull(ask("mark my words"))
        assertNull(ask("mark it as done"))
        assertNull(ask("add a task to my to-do list"))
    }

    // --- Notes and memory

    @Test
    fun notes_and_memory() {
        assertEquals(Ask.Remember("my locker code is 4512"), ask("remember that my locker code is 4512"))
        assertEquals(Ask.Remember("the meeting moved to Friday"), ask("note that the meeting moved to Friday"))
        assertEquals(Ask.Remember("buy stamps"), ask("take a note: buy stamps"))
        assertEquals(Ask.Remember("the parking spot, level 3"), ask("make a note of the parking spot, level 3"))
        assertEquals(Ask.Remember("my car is on level 3"), ask("remember my car is on level 3"))
        assertEquals(Ask.Recall("black holes"), ask("what do you know about black holes"))
        assertEquals(Ask.Recall("sister's birthday"), ask("what do you remember about my sister's birthday"))
        assertEquals(Ask.Recall("wifi password"), ask("what's my wifi password"))
        assertEquals(Ask.Recall("name"), ask("what is my name?"))
        assertEquals(Ask.ListNotes, ask("show my notes"))
        assertEquals(Ask.ListNotes, ask("what are my notes"))
        assertEquals(Ask.ListNotes, ask("open my notes"))
        assertNull(ask("remember when we went to Goa"))
        assertNull(ask("remember that time we went to Goa"))
        assertNull(ask("remember to buy milk"))
        assertNull(ask("note that down"))
        assertNull(ask("remember that?"))
    }

    // --- Maths, conversions, dates and time

    @Test
    fun maths_and_conversions() {
        assertEquals(Ask.Calculate("15% of 240"), ask("what's 15% of 240"))
        assertEquals(Ask.Calculate("12*7+3"), ask("12*7+3"))
        assertEquals(Ask.Calculate("(4+5)/3"), ask("calculate (4+5)/3"))
        assertEquals(Ask.Calculate("square root of 81"), ask("square root of 81"))
        assertEquals(Ask.Calculate("square root of 81"), ask("what is the square root of 81?"))
        assertEquals(Ask.Calculate("5 plus 3"), ask("what is 5 plus 3"))
        assertEquals(Ask.Calculate("2+2"), ask("what does 2+2 equal"))
        assertNull(ask("what's 5"))                                // a number alone isn't a sum
        assertFalse(ask("what is 2024") is Ask.Calculate)
        assertNull(ask("+91 98765 43210"))
        assertEquals(Ask.Convert(5.0, "km", "miles"), ask("5 km in miles"))
        assertEquals(Ask.Convert(100.0, "f", "c"), ask("convert 100 f to c"))
        assertEquals(Ask.Convert(2.5, "kg", "pounds"), ask("2.5 kg to pounds"))
        assertEquals(Ask.Convert(5.0, "km", "miles"), ask("how many miles is 5 km"))
        assertEquals(Ask.Convert(1.0, "year", "days"), ask("how many days in a year"))
        assertNull(ask("5 apples in a basket"))
    }

    @Test
    fun dates_and_the_time() {
        assertEquals(Ask.TimeNow, ask("what time is it?"))
        assertEquals(Ask.TimeNow, ask("what's the time"))
        assertEquals(Ask.DateToday, ask("what's the date today"))
        assertEquals(Ask.DateToday, ask("what day is it"))
        assertEquals(Ask.Dates("how many days until 25 December"), ask("how many days until 25 December"))
        assertEquals(Ask.Dates("what day is 15 Jan 2027"), ask("what day is 15 Jan 2027?"))
        assertEquals(Ask.Dates("what's the date in 10 days"), ask("what's the date in 10 days"))
        assertEquals(Ask.Dates("10 days from now"), ask("10 days from now"))
        assertFalse(ask("what time is the match") is Ask.TimeNow)
    }

    // --- Weather

    @Test
    fun weather_with_place_and_day() {
        assertEquals(Ask.Weather(null, "now"), ask("what's the weather"))
        assertEquals(Ask.Weather(null, "now"), ask("what's the weather like?"))
        assertEquals(Ask.Weather("Pune", "tomorrow"), ask("weather in Pune tomorrow"))
        assertEquals(Ask.Weather("Pune", "tomorrow"), ask("what's the weather like in Pune tomorrow"))
        assertEquals(Ask.Weather("New York", "now"), ask("what's the weather in New York"))
        assertEquals(Ask.Weather(null, "tomorrow"), ask("will it rain tomorrow"))
        assertEquals(Ask.Weather(null, "now"), ask("is it raining"))
        assertEquals(Ask.Weather("Goa", "this weekend"), ask("how's the weather this weekend in Goa"))
        assertEquals(Ask.Weather(null, "tomorrow"), ask("forecast for tomorrow"))
        assertEquals(Ask.Weather(null, "today"), ask("do I need an umbrella"))
        assertEquals(Ask.Weather("Pune", "now"), ask("what's the temperature in Pune"))
        assertEquals(Ask.Weather("Delhi", "tonight"), ask("how cold is it in Delhi tonight"))
        assertEquals(Ask.Weather(null, "tomorrow"), ask("tomorrow's weather"))
        assertNull(ask("what's the temperature in my room"))       // the PC's sensors
        assertNull(ask("weather the storm"))
    }

    // --- News, papers, Wikipedia, questions

    @Test
    fun news_but_never_standing_requests() {
        assertEquals(Ask.News(""), ask("news"))
        assertEquals(Ask.News(""), ask("headlines"))
        assertEquals(Ask.News(""), ask("what's the news?"))
        assertEquals(Ask.News("cricket"), ask("latest news about cricket"))
        assertEquals(Ask.News("Tesla"), ask("any news on Tesla"))
        assertEquals(Ask.News("cricket"), ask("cricket news"))
        assertNull(ask("news every morning"))
        assertNull(ask("send me the news every day"))
        assertNull(ask("latest news about cricket every morning"))
        assertNull(ask("good news"))
    }

    @Test
    fun papers_and_wikipedia() {
        assertEquals(Ask.Papers("battery chemistry", true), ask("recent papers on battery chemistry"))
        assertEquals(Ask.Papers("sleep apnea", false), ask("research on sleep apnea"))
        assertEquals(Ask.Papers("graph neural networks", true), ask("find papers about graph neural networks from this year"))
        assertEquals(Ask.Wiki("Ada Lovelace"), ask("who is Ada Lovelace"))
        assertEquals(Ask.Wiki("black holes"), ask("tell me about black holes"))
        assertEquals(Ask.Wiki("the Eiffel Tower"), ask("look up the Eiffel Tower"))
        assertNull(ask("who are you"))
        assertNull(ask("who is it"))
        assertNull(ask("tell me about yourself"))
        assertNull(ask("tell me a joke"))
    }

    @Test
    fun other_factual_questions_only() {
        assertEquals(Ask.WebQuestion("why is the sky blue?"), ask("why is the sky blue?"))
        assertEquals(Ask.WebQuestion("When did India become independent?"), ask("When did India become independent"))
        assertEquals(Ask.WebQuestion("who won the world cup in 2022?"), ask("who won the world cup in 2022"))
        assertNull(ask("how are you"))
        assertNull(ask("what do you think"))
        assertNull(ask("what should I eat tonight"))
        assertNull(ask("what's up"))
        assertNull(ask("what's going on"))
        assertNull(ask("what if it rains"))
        assertNull(ask("hello"))
        assertNull(ask("thanks"))
        assertNull(ask(""))
        assertNull(ask("Explain photosynthesis simply"))
    }

    @Test
    fun what_runs_where() {
        assertTrue(Intents.phoneOnly(Ask.Battery))
        assertTrue(Intents.phoneOnly(Ask.Torch(true)))
        assertTrue(Intents.phoneOnly(Ask.CallContact("Mum")))
        assertTrue(Intents.phoneOnly(Ask.WakeAlarm(6, 0, "")))
        assertTrue(Intents.phoneOnly(Ask.Health("steps")))
        assertFalse(Intents.phoneOnly(Ask.Remind(1L, "x")))
        assertFalse(Intents.phoneOnly(Ask.Weather(null, "now")))
        assertTrue(Intents.needsInternet(Ask.Weather(null, "now")))
        assertTrue(Intents.needsInternet(Ask.WebQuestion("why?")))
        assertTrue(Intents.needsInternet(Ask.Papers("x", false)))
        assertFalse(Intents.needsInternet(Ask.Calculate("1+1")))
        assertFalse(Intents.needsInternet(Ask.TodoList))
    }

    // --- Review fixes: wrong actions are worse than no match

    @Test
    fun phone_problems_and_ordinary_questions_are_not_calls_or_texts() {
        assertNull(ask("phone is not working"))
        assertNull(ask("phone is slow"))
        assertNull(ask("phone keeps restarting"))
        assertNull(ask("phone overheating"))
        assertNull(ask("dial pad not showing"))
        assertNull(ask("ring tone"))
        assertNull(ask("call waiting"))
        assertNull(ask("call log"))
        assertNull(ask("call recording not working"))
        assertNull(ask("call is dropping"))
        assertNull(ask("call quality bad"))
        assertNull(ask("message passing in MPI"))
        assertNull(ask("text summarization models"))
        assertNull(ask("message is not sending"))
        assertNull(ask("message keeps failing"))
        assertNull(ask("text summarization: how does it work"))
        assertNull(ask("text messages not delivered"))
        assertNull(ask("call rahul sharma"))                          // more than one word in small letters: not sure
    }

    @Test
    fun calls_and_texts_still_work_for_names_and_relations() {
        assertEquals(Ask.CallContact("rahul"), ask("call rahul"))          // "call" is sure enough
        assertEquals(Ask.CallContact("Rahul"), ask("phone Rahul"))
        assertEquals(Ask.CallContact("mum"), ask("phone my mum"))
        assertEquals(Ask.CallContact("Dad"), ask("ring Dad"))
        assertEquals(Ask.CallContact("best friend"), ask("call my best friend"))
        assertEquals(Ask.CallContact("Priya Nair"), ask("dial Priya Nair"))
        assertEquals(Ask.CallContact("Will"), ask("call Will"))
        assertEquals(Ask.CallContact("Bill"), ask("call Bill"))
        assertEquals(Ask.CallContact("Rahul"), ask("make a call to Rahul"))
        assertEquals(Ask.CallContact("rahul"), ask("give rahul a call"))
        assertNull(ask("phone rahul"))                                // "phone …" needs a written name or a relation
        assertEquals(Ask.TextContact("boss", "I'm late"), ask("text my boss I'm late"))
        assertEquals(Ask.TextContact("mum", "on my way"), ask("text mum on my way"))
        assertEquals(Ask.TextContact("Rahul", "hi"), ask("text Rahul: hi"))
        assertEquals(Ask.TextContact("mum", "on my way"), ask("text mum: on my way"))        // a relation is sure enough
        assertEquals(Ask.TextContact("rahul", "on my way"), ask("text rahul saying on my way"))   // so is "saying"
        assertNull(ask("text rahul: on my way"))                      // punctuation alone, small letters: not sure
        assertEquals(Ask.TextContact("Rahul Sharma", "see you"), ask("message Rahul Sharma that see you"))
        assertNull(ask("text rahul on my way"))                       // no separator, small letters: not sure
        assertNull(ask("text rahul"))
        assertEquals(Ask.TextContact("Dad", ""), ask("sms Dad"))
    }

    @Test
    fun open_source_and_other_phrases_are_not_apps() {
        assertNull(ask("open source software"))
        assertNull(ask("open source alternatives to photoshop"))
        assertNull(ask("open world games"))
        assertNull(ask("open book exam"))
        assertNull(ask("open up to someone"))
        assertNull(ask("open with notepad"))
        assertEquals(Ask.OpenApp("WhatsApp"), ask("open up WhatsApp"))
        assertEquals(Ask.OpenApp("notepad"), ask("open notepad"))     // the chat screen sends it to the PC if the phone has none
        assertEquals(Ask.OpenApp("Spotify"), ask("launch Spotify"))
    }

    @Test
    fun volume_says_whose_it_is() {
        assertEquals(Ask.Volume("up", false), ask("volume up"))
        assertEquals(Ask.Volume("up", true), ask("volume up on my phone"))
        assertEquals(Ask.Volume("up", true), ask("turn up the phone volume"))
        assertEquals(Ask.Volume("up", true), ask("increase my phone's volume"))
        assertEquals(Ask.Volume("up", true), ask("ringer volume up"))
        assertEquals(Ask.Volume("down", false), ask("turn the volume down"))
        assertEquals(Ask.Volume("down", true), ask("lower the volume on the phone"))
        assertEquals(Ask.Volume("max", false), ask("set the volume to max"))
        assertEquals(Ask.Volume("max", true), ask("max phone volume"))
        assertEquals(Ask.Volume("mute", false), ask("mute the sound"))
        assertEquals(Ask.Volume("mute", true), ask("mute the sound on my phone"))
        assertNull(ask("turn up the volume on my pc"))
        assertFalse(Intents.phoneOnly(Ask.Volume("up", false)))
        assertTrue(Intents.phoneOnly(Ask.Volume("up", true)))
        assertTrue(Intents.phoneOnly(Ask.Volume("silent", true)))
        assertTrue(Intents.phoneOnly(Ask.OpenApp("notepad")))
    }

    @Test
    fun silent_and_vibrate_are_the_ringer_not_the_media() {
        assertEquals(Ask.Volume("silent", true), ask("put my phone on silent"))
        assertEquals(Ask.Volume("silent", true), ask("Put the phone on silent mode please"))
        assertEquals(Ask.Volume("silent", true), ask("silent mode"))
        assertEquals(Ask.Volume("silent", true), ask("turn on silent mode"))
        assertEquals(Ask.Volume("silent", true), ask("silent"))
        assertEquals(Ask.Volume("silent", true), ask("mute the ringer"))
        assertEquals(Ask.Volume("silent", true), ask("silence my phone"))
        assertEquals(Ask.Volume("silent", true), ask("mute my phone"))
        assertEquals(Ask.Volume("silent", true), ask("set my phone to silent"))
        assertEquals(Ask.Volume("silent", true), ask("turn off the ringer"))
        assertEquals(Ask.Volume("vibrate", true), ask("put my phone on vibrate"))
        assertEquals(Ask.Volume("vibrate", true), ask("vibrate mode"))
        assertEquals(Ask.Volume("vibrate", true), ask("switch to vibrate"))
        assertEquals(Ask.Volume("vibrate", true), ask("set phone to vibration mode"))
        assertEquals(Ask.Volume("vibrate", true), ask("vibrate"))
        assertNull(ask("silent night lyrics"))
        assertNull(ask("why does my phone vibrate randomly"))
        assertFalse(ask("make my phone vibrate") is Ask.Volume)
    }

    @Test
    fun plans_and_programs_are_not_todo_items() {
        assertNull(ask("make a to-do list for my trip to Goa"))
        assertNull(ask("can you make a todo app in react"))
        assertNull(ask("create a task scheduler in python"))
        assertNull(ask("make a todo list"))
        assertNull(ask("todo app in python"))
        assertNull(ask("create a to-do: app in flutter"))
        assertNull(ask("add a task manager to my website"))
        assertNull(ask("make a task tracker"))
        assertEquals(Ask.TodoAdd("call the bank"), ask("add a task to call the bank"))
        assertEquals(Ask.TodoAdd("groceries"), ask("create a task called groceries"))
        assertEquals(Ask.TodoAdd("buy milk"), ask("add a to-do: buy milk"))
        assertEquals(Ask.TodoAdd("buy milk"), ask("new task - buy milk"))
        assertEquals(Ask.TodoAdd("pay rent"), ask("make a todo that says pay rent"))
        assertEquals(Ask.TodoAdd("buy milk"), ask("todo: buy milk"))
    }

    @Test
    fun a_separator_alone_does_not_make_a_word_a_name() {
        assertNull(ask("text classification: how does it work"))
        assertNull(ask("message broker: what is it"))
        assertNull(ask("message broker - what is it"))
        assertNull(ask("text classification, explain it"))
        assertNull(ask("sms gateway: which one is cheapest"))
        assertEquals(Ask.TextContact("Mum", "on my way"), ask("message Mum: on my way"))
        assertEquals(Ask.TextContact("Dad", "call me"), ask("text Dad - call me"))
        assertEquals(Ask.TextContact("wife", "home soon"), ask("text my wife: home soon"))
        assertEquals(Ask.TextContact("boss", "running late"), ask("message boss, running late"))
        assertEquals(Ask.TextContact("Priya", "hi"), ask("text Priya, hi"))
    }

    @Test
    fun an_explicit_add_to_my_todo_list_is_always_an_item() {
        assertEquals(Ask.TodoAdd("page numbers"), ask("add page numbers to my to-do list"))
        assertEquals(Ask.TodoAdd("class notes"), ask("add class notes to my to-do list"))
        assertEquals(Ask.TodoAdd("app store review"), ask("add app store review to my to-do list"))
        assertEquals(Ask.TodoAdd("list the spare parts"), ask("put list the spare parts on my todo list"))
        assertEquals(Ask.TodoAdd("page the plumber"), ask("add a task: page the plumber"))
        // Making a list or a program is still not an item.
        assertNull(ask("make a to-do list for my trip"))
        assertNull(ask("make a todo app"))
        assertNull(ask("create a to-do: app in flutter"))
        assertNull(ask("make a task: tracker in python"))
    }

    @Test
    fun a_day_the_time_does_not_cover_is_never_guessed() {
        assertNull(ask("remind me tomorrow to call mum at 6"))
        assertNull(ask("remind me day after tomorrow at 5"))
        assertNull(ask("remind me to call the bank on Monday at 10"))
        assertNull(ask("remind me on Friday at 5 to call dad"))
        assertNull(ask("remind me to take my pills every day at 9"))
        assertNull(ask("remind me to pay rent on the 5th at 9"))
        assertNull(ask("remind me to book tickets on 25 December at 10"))
        assertNull(ask("remind me this evening to call at 6"))
        assertNull(ask("remind me at 9 to call the bank on Monday"))
        // The time and its day word together are fine; "tomorrow's" is a thing, not a day.
        assertEquals(Ask.Remind(at(2, 9), "submit the report"), ask("remind me to submit the report tomorrow at 9"))
        assertEquals(Ask.Remind(at(1, 18), "prepare tomorrow's slides"), ask("remind me at 6 to prepare tomorrow's slides"))
        assertEquals(Ask.Remind(at(1, 18), "take 2.5 mg"), ask("remind me to take 2.5 mg at 6"))
    }

    @Test
    fun tonight_at_one_is_after_midnight() {
        assertEquals(Ask.Remind(at(2, 1), "take pills"), ask("remind me tonight at 1 to take pills", now = at(1, 11)))
        assertEquals(Ask.Remind(at(2, 2), "check the oven"), ask("remind me at 2 tonight to check the oven", now = at(1, 22)))
        assertEquals(Ask.Remind(at(2, 3, 30), "stop"), ask("remind me at 3:30 at night to stop", now = at(1, 23)))
        assertEquals(Ask.Remind(at(1, 1), "sleep"), ask("remind me tonight at 1 to sleep", now = at(1, 0, 30)))   // still the small hours
        assertEquals(Ask.Remind(at(1, 20), "take the bins out"), ask("remind me tonight at 8 to take the bins out"))
        assertEquals(Ask.Remind(at(1, 23), "lock up"), ask("remind me tonight at 11 to lock up"))
        assertEquals(Ask.Remind(at(2, 0), "lock up"), ask("remind me tonight at 12 to lock up"))
        assertEquals(Ask.Remind(at(1, 17), "leave"), ask("remind me this evening at 5 to leave"))
        assertEquals(Ask.WakeAlarm(2, 0, ""), ask("set an alarm for 2 tonight", now = at(1, 21)))
    }

    @Test
    fun opinions_and_judgements_are_not_recall() {
        assertNull(ask("what are my chances of getting into IIT"))
        assertNull(ask("what's my horoscope today"))
        assertNull(ask("what is my mistake in this code"))
        assertNull(ask("what are my options"))
        assertNull(ask("what should my next step be"))
        assertNull(ask("what is my purpose in life"))
        assertNull(ask("what's my ip address"))
        assertNull(ask("what is my best option for a laptop under 50000"))
        assertEquals(Ask.Recall("wifi password"), ask("what's my wifi password"))
        assertEquals(Ask.Recall("sister's birthday"), ask("what is my sister's birthday"))
        assertEquals(Ask.Recall("blood type"), ask("what's my blood type"))
        assertEquals(Ask.Recall("locker code"), ask("do you remember my locker code"))
    }

    @Test
    fun recall_is_only_a_short_thing_you_told_aurora() {
        // Worked out or measured, or a whole question: the model answers.
        assertNull(ask("what is my risk of diabetes"))
        assertNull(ask("what's my credit score"))
        assertNull(ask("what is my BMR"))
        assertNull(ask("what is my tax bracket"))
        assertNull(ask("what's my heart rate"))
        assertNull(ask("what is my chance of rain"))
        assertNull(ask("what's my score"))
        assertNull(ask("what is my interest rate"))
        assertNull(ask("what is my daily calorie need"))
        assertNull(ask("what's my favourite thing to do on weekends"))
        assertNull(ask("what is my car's fuel efficiency on the highway"))
        assertNull(ask("do you know my risk of diabetes"))
        // One or two words, or three starting with whose: recall.
        assertEquals(Ask.Recall("name"), ask("what's my name"))
        assertEquals(Ask.Recall("wifi password"), ask("what's my wifi password"))
        assertEquals(Ask.Recall("blood type"), ask("what is my blood type"))
        assertEquals(Ask.Recall("sister's phone number"), ask("what's my sister's phone number"))
        assertEquals(Ask.Recall("locker code"), ask("do you know my locker code"))
        assertEquals(Ask.Recall("passport number"), ask("what's my passport number"))
        // Asking about what you told it stays recall.
        assertEquals(Ask.Recall("favourite thing to do"), ask("what did i tell you about my favourite thing to do"))
    }
}
