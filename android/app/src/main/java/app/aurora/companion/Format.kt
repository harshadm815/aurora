package app.aurora.companion

/** Small pieces of the screens that don't need Android (unit-tested in FormatTest). */
object Format {
    /** A reply split into text and code blocks (``` fenced), in order. */
    data class Part(val code: Boolean, val text: String)

    fun parts(reply: String): List<Part> {
        val result = mutableListOf<Part>()
        val chunks = reply.split("```")
        val closed = chunks.size % 2 == 1                 // an even count means the last ``` was never closed
        for ((i, chunk) in chunks.withIndex()) {
            val code = i % 2 == 1 && (closed || i != chunks.size - 1)
            val body = if (code) chunk.substringAfter('\n', chunk).trimEnd('\n', ' ')   // without the language line
                       else (if (i % 2 == 1) "```$chunk" else chunk).trim()
            if (body.isNotBlank()) result += Part(code, body)
        }
        return result
    }

    /**
     * What only the PC can do, named anywhere in a message: its files and folders, its devices (lights, fan,
     * plugs), email, screenshots, its webcam and sensors, anything "on my PC".
     */
    private val PC_ONLY = Regex(
        """\b(files?|folders?|documents?|downloads? folder|(?:my|the|on|to) desktop|""" +
            """(the|my|room|bedroom|kitchen|desk|ceiling) (lights?|lamps?|fan|bulbs?|plugs?)|lights? (on|off)|fan (on|off)|""" +
            """e-?mails?|gmail|inbox|mail|screenshots?|screen ?shot|webcam|sensors?|temperature in|room temperature|""" +
            """scheduled tasks?|(pc|computer|laptop)'s|(on|of|from|in|with|to) (my|the) (pc|computer|laptop))\b""",
        RegexOption.IGNORE_CASE)

    /** "Hey AURORA, could you please …": what comes before a command. */
    private val LEAD = Regex(
        """^\W*(?:(?:hey|hi|hello|ok|okay|yo)[,!]?\s+)?(?:aurora[,:!.]?\s+)?(?:(?:please|pls|kindly)\s+)?""" +
            """(?:(?:can|could|would|will) you(?: please)?\s+)?(?:(?:please|pls)\s+)?(?:i (?:want|need) you to\s+)?""",
        RegexOption.IGNORE_CASE)

    private const val REPEAT = """every (?:day|morning|afternoon|evening|night|hour|week|weekday|monday|tuesday|wednesday""" +
        """|thursday|friday|saturday|sunday|\d+ (?:minutes|hours))\b"""

    /**
     * Commands only the PC can carry out, when a message starts with one: forget or delete a memory, schedules,
     * routines and repeating reminders, and its camera ("what do you see").
     */
    private val PC_COMMAND = Regex(
        """^(?:forget(?: about| that)? (?!(?:it|that|this|about it|it then|it now)$)\S""" +
            """|(?:delete|erase|remove|wipe|clear) (?:the |my |your |that |this |all )?(?:memory|memories|facts?|notes?)\b""" +
            """|(?:delete|erase|remove) what i (?:said|told you)""" +
            """|schedule \S|""" + REPEAT + """,? (?:at \d|turn|switch|run|open|play|check|send|remind|tell|start|close|give|read)""" +
            """|(?:remind me|set (?:a |an )?reminder)\b.*\b""" + REPEAT +
            """|(?:run|start|stop|pause|list|show(?: me)?) (?:my |the |all )?(?:[\w-]+ )?(?:routines?|scheduled tasks?)\b""" +
            """|what (?:do|can) you see|look(?: around)?$|take a look(?: around)?$|what(?:'s| is) in front of (?:you|me|the camera)""" +
            """|describe (?:what you see|the room|the scene|your surroundings)|use (?:the|your) camera|can you see me""" +
            """|how do i look$|am i smiling$|read (?:this|that|it|the text|this page|the sign|what i'?m holding)$)""",
        RegexOption.IGNORE_CASE)

    /**
     * Commands for the PC's devices and programs, when a message starts with one: switch something on or off,
     * its volume, close or play things, shut it down. The phone's own tools ("turn on the torch", "put my
     * phone on silent") are caught first by Intents, and [PHONE_THINGS] keeps them out of here too.
     */
    private val PC_SWITCH = Regex(
        """^(?:(?:turn|switch|power) (?:on|off) \S|(?:turn|switch|power) (?:the |my )?[\w'-]+(?: [\w'-]+){0,2} (?:on|off)$""" +
            """|(?:set|change|adjust|turn|put|make) (?:the |my )?volume\b|volume (?:to|at) \d|(?:mute|unmute) \S""" +
            """|(?:close|quit) (?!(?:the )?(?:door|window|gate|curtains?|blinds|deal|account)\b)\S""" +
            """|(?:shut ?down|restart|reboot|lock|hibernate) (?:the |my )?(?:pc|computer|laptop|system)$""" +
            """|play (?!(?:a |some |another )?(?:game|games|quiz|trivia|riddle|riddles|20 questions|twenty questions|with me|along|it)\b)\S""" +
            """|(?:pause|resume|stop|skip)(?: the| this)? (?:music|song|track|video|playback|audio)\b|(?:next|previous) (?:song|track))""",
        RegexOption.IGNORE_CASE)

    /** What the phone switches or changes itself: never queued for the PC. */
    private val PHONE_THINGS = Regex(
        """\b(?:torch|flash ?light|flash|wi-?fi|wi fi|bluetooth|mobile data|data|hotspot|airplane|aeroplane|flight mode""" +
            """|do not disturb|dnd|location|gps|nfc|rotation|auto-?rotate|silent|vibrate|vibration|ringer|ringtone""" +
            """|phone'?s?|mobile|alarm|timer|reminder)\b""",
        RegexOption.IGNORE_CASE)

    /**
     * True when a message asks for something only AURORA on the PC can do (its files, devices, email, memory
     * deletions, schedules, camera), so it waits for the PC instead of the phone's model answering it.
     * Asked only after the phone couldn't do the message itself: reminders, timers, to-dos, notes, weather,
     * news, maths and the phone's own tools never need the PC.
     */
    fun needsPc(message: String): Boolean {
        val text = message.trim().replace(Regex("""\s+"""), " ").replace('’', '\'').trimEnd('?', '!', '.', ' ')
        if (PC_ONLY.containsMatchIn(text)) return true
        val command = text.replace(LEAD, "")
        if (PC_COMMAND.containsMatchIn(command)) return true
        return PC_SWITCH.containsMatchIn(command) && !PHONE_THINGS.containsMatchIn(command)
    }

    /** "Good morning" / "Good afternoon" / "Good evening" for the hour 0-23. */
    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Hello"
    }

    /** Does a memory match the search box and the chosen category ("" = all)? */
    fun matches(value: String, category: String, query: String, chosen: String): Boolean {
        if (chosen.isNotEmpty() && !category.equals(chosen, ignoreCase = true)) return false
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val haystack = "$value $category".lowercase()
        return words.all { haystack.contains(it) }
    }

    /** One line for an event in Home's "Recent" / Control's notifications. */
    fun event(kind: String, text: String, reply: String, source: String, name: String): String = when (kind) {
        "message" -> (if (source == "phone") "You asked: " else "On the PC: ") + text.take(80)
        "reminder" -> "Reminder: " + text.take(80)
        "call" -> "AURORA called"
        "alert" -> "Alert: " + text.take(80)
        "file" -> "File from your PC: $name"
        else -> kind
    }

    /** "2026-11-15T18:00" → "18:00" today, else "15 Nov 18:00". */
    fun due(iso: String, today: String): String {
        val date = iso.substringBefore("T")
        val time = iso.substringAfter("T", "").take(5)
        if (date == today || time.isEmpty()) return time.ifEmpty { iso }
        val parts = date.split("-")
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val month = parts.getOrNull(1)?.toIntOrNull()?.let { months.getOrNull(it - 1) } ?: return "$date $time"
        return "${parts.getOrNull(2)?.trimStart('0')} $month $time"
    }
}
