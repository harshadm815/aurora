package app.aurora.companion

import java.util.Calendar
import java.util.TimeZone

/** What a chat message asks for, when the phone can tell for sure (see [Intents.parse]). */
sealed class Ask {
    data class Remind(val dueMillis: Long, val text: String) : Ask()
    data class Timer(val seconds: Long, val label: String) : Ask()
    object ListReminders : Ask()
    data class Remember(val value: String) : Ask()
    data class Recall(val query: String) : Ask()
    object ListNotes : Ask()
    data class TodoAdd(val text: String) : Ask()
    object TodoList : Ask()
    data class TodoDone(val query: String) : Ask()
    data class TodoRemove(val query: String) : Ask()
    data class Calculate(val expression: String) : Ask()
    data class Convert(val amount: Double, val from: String, val to: String) : Ask()
    data class Dates(val text: String) : Ask()
    object TimeNow : Ask()
    object DateToday : Ask()
    data class OpenApp(val name: String) : Ask()
    data class CallContact(val name: String) : Ask()
    data class TextContact(val name: String, val message: String) : Ask()
    data class Torch(val on: Boolean) : Ask()
    data class SettingsPanel(val which: String) : Ask()
    object Battery : Ask()
    /**
     * change = "up" | "down" | "mute" | "max" | "silent" | "vibrate". [phone] is true only when the message
     * says it is about the phone (phone, ringer, silent, vibrate): only then is it done on the phone while the
     * PC is connected ("volume up" alone may mean the PC's).
     */
    data class Volume(val change: String, val phone: Boolean) : Ask()
    data class WakeAlarm(val hour: Int, val minute: Int, val label: String) : Ask()
    data class Health(val what: String) : Ask()
    data class Weather(val place: String?, val whenWord: String) : Ask()
    data class Wiki(val topic: String) : Ask()
    data class News(val terms: String) : Ask()
    data class Papers(val topic: String, val recent: Boolean) : Ask()
    data class WebQuestion(val question: String) : Ask()
}

/**
 * Works out what a chat message asks for, so the phone can do it itself when your PC is away.
 * Kept apart from Android so it can be tested. It is careful on purpose: a wrong match is worse
 * than none, because then the model answers instead. Anything unsure returns null.
 */
object Intents {
    /** The same limit as the PC's REMINDER_MAX_HOURS. */
    const val REMINDER_MAX_HOURS = 24
    private const val HOUR_MS = 3_600_000L

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    // --- Pieces of time ("at 6", "in 20 minutes", "tomorrow at 9"), shared by reminders, timers and alarms

    private const val MER = """(?:a\.m\.?|p\.m\.?|am|pm)"""
    private const val AMOUNT = """(?:\d+(?:\.\d+)?|half an?|a couple of|a few|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty-five|forty|fifty|sixty|ninety)"""
    private const val UNIT = """(?:seconds?|secs?|minutes?|mins?|hours?|hrs?)"""
    private const val PART = AMOUNT + """[\s-]*""" + UNIT
    private const val DURATION = "(?:" + PART + """(?:(?:,\s*|\s+)(?:and\s+)?""" + PART + """)*(?:\s+and\s+a\s+half)?)"""
    private const val REL = """(?:(?:in|after)\s+""" + DURATION + "|" + DURATION + """\s+from\s+now)"""
    private const val CLOCKNUM = """\d{1,2}(?:[:.]\d{2})?"""
    private const val NAMED = """(?:noon|midday|midnight)"""
    private const val CLOCK = """(?:(?:at|by)\s+(?:""" + CLOCKNUM + """(?:\s*(?:""" + MER + """|o'?clock))?|""" + NAMED + ")|" +
        CLOCKNUM + """\s*""" + MER + """|\d{1,2}:\d{2}|""" + NAMED + ")"
    private const val DAY = """(?:tomorrow\s+(?:morning|afternoon|evening|night)|today|tomorrow|tonight|this\s+(?:morning|afternoon|evening)|in\s+the\s+(?:morning|afternoon|evening)|at\s+night)"""
    private const val ABS = "(?:" + DAY + """,?\s+)?""" + CLOCK + """(?:,?\s+""" + DAY + ")?"
    private const val WHEN = "(?:" + REL + "|" + ABS + ")"
    /** Alarms also take a bare hour ("set an alarm for 7"). */
    private const val ALARM_TIME = "(?:" + REL + "|(?:" + DAY + """,?\s+)?(?:(?:at|by|for)\s+)?(?:""" + CLOCKNUM +
        """(?:\s*(?:""" + MER + """|o'?clock))?|""" + NAMED + """)(?:,?\s+""" + DAY + ")?)"

    private val REL_RX = rx("^$REL$")
    private val PART_RX = rx("""\b(""" + AMOUNT + """)[\s-]*(""" + UNIT + ")")
    private val HALF_TAIL = rx("""\band a half$""")
    private val DAY_RX = rx(DAY)
    private val NOON_RX = rx("""\b(?:noon|midday)\b""")
    private val MIDNIGHT_RX = rx("""\bmidnight\b""")
    private val CLOCK_RX = rx("""(\d{1,2})(?:[:.](\d{2}))?\s*(a\.m\.?|p\.m\.?|am|pm)?""")
    private val NUMBER_WORDS = mapOf(
        "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "six" to 6.0, "seven" to 7.0,
        "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "fifteen" to 15.0,
        "twenty" to 20.0, "thirty" to 30.0, "forty" to 40.0, "forty-five" to 45.0, "fifty" to 50.0,
        "sixty" to 60.0, "ninety" to 90.0, "a" to 1.0, "an" to 1.0, "a couple of" to 2.0, "a few" to 3.0,
    )

    // --- Cleaning

    private val SPACES = Regex("""\s+""")
    private val LEADING = rx(
        """^(?:(?:hey|hi|hello|ok|okay|yo)[,!]?\s+)?(?:aurora[,:!.]?\s+)?(?:(?:please|pls|kindly)\s+)?""" +
            """(?:(?:can|could|would|will) you(?: please)?\s+)?(?:(?:please|pls)\s+)?(?:i (?:want|need) you to\s+)?""")
    private val TRAILING = rx("""(?:[,\s]+(?:please|pls))+$""")
    private val CONTRACTIONS = listOf(
        rx("""\bwhats\b""") to "what's", rx("""\bhows\b""") to "how's", rx("""\bwhos\b""") to "who's",
        rx("""\btodays\b""") to "today's", rx("""\bdont\b""") to "don't",
    )

    /** One line, no politeness around it ("Aurora, could you … please?" → "…"), no end punctuation. */
    private fun clean(message: String): String {
        var text = message.replace('’', '\'').replace('‘', '\'').replace(SPACES, " ").trim()
        text = text.trimEnd('?', '!', '.', ' ')
        text = text.replace(LEADING, "")
        text = text.replace(TRAILING, "").trim().trimEnd('?', '!', '.', ',', ' ')
        for ((pattern, replacement) in CONTRACTIONS) text = text.replace(pattern, replacement)
        return text
    }

    // --- Phone tools

    private val TORCH = listOf(
        rx("""^(?:turn|switch|put|flip) (on|off) (?:the |my )?(?:torch|flashlight|flash light|flash)(?: light)?$"""),
        rx("""^(?:turn|switch|put|flip) (?:the |my )?(?:torch|flashlight|flash light)(?: light)? (on|off)$"""),
        rx("""^(?:the )?(?:torch|flashlight)(?: light)? (on|off)$"""),
    )
    private const val RADIO = """(wi-?fi|wi fi|wireless|bluetooth|mobile data|internet|data|hotspot)"""
    private val PANEL = listOf(
        rx("^(?:turn|switch) (?:on|off) (?:the |my )?$RADIO$"),
        rx("^(?:turn|switch) (?:the |my )?$RADIO (?:on|off)$"),
        rx("^(?:enable|disable|connect to|connect|disconnect from|disconnect)(?: the| my)? $RADIO$"),
        rx("^(?:open|show|show me|go to)(?: the| my)? $RADIO(?: settings| panel| options)?$"),
        rx("^$RADIO (?:settings|panel|on|off)$"),
    )
    private val BATTERY = rx(
        """^(?:(?:what(?:'s| is) (?:my |the )?|check (?:my |the )?|show (?:me )?(?:my |the )?)?(?:phone'?s? )?battery""" +
            """(?: level| percentage| percent| status| charge| left)?(?: on my phone| now)?""" +
            """|how much (?:battery|charge)(?: is| do i have| have i got)?(?: left| remaining)?(?: on my phone)?""" +
            """|how(?:'s| is) (?:my |the )?(?:phone'?s? )?battery|is my phone charged|how charged is my phone)$""")
    /** "the volume", "my phone's volume", "the ringer volume" (a phone word here makes it the phone's). */
    private const val VOL_WORD = """(?:(?:phone'?s?|ringer|ring|media) )?volume"""
    private const val VOL = "(?:the |my )?" + VOL_WORD
    /** Said after a volume request: "… on my phone". */
    private const val ON_PHONE = """(?: on (?:my |the )?phone)?"""
    private val VOLUME_MAX = rx(
        "^(?:(?:turn|put|set) " + VOL + """ (?:to |all the way |up to )?(?:max|maximum|full|100|100%|the max)""" +
            "|max(?:imum)? " + VOL_WORD + "|full " + VOL_WORD +
            "|" + VOL + """ (?:to )?(?:max|maximum|full))""" + ON_PHONE + "$")
    /** Silent mode: the phone stops ringing ("put my phone on silent", "mute the ringer"). */
    private val VOLUME_SILENT = rx(
        """^(?:(?:put|set|switch|turn) (?:my |the )?phone (?:on|to|in|into) silent(?: mode)?""" +
            """|(?:turn on |switch on |switch to |enable |go )?silent(?: mode)?""" +
            """|(?:mute|silence) (?:the |my )?(?:phone|ringer|ringtone|phone'?s? ringer)""" +
            """|turn off (?:the |my )?(?:ringer|ringtone)|make (?:my |the )?phone silent)$""")
    /** Vibrate mode: the phone buzzes instead of ringing. */
    private val VOLUME_VIBRATE = rx(
        """^(?:(?:put|set|switch|turn) (?:my |the )?phone (?:on|to|in|into) vibrat(?:e|ion)(?: mode)?""" +
            """|(?:turn on |switch on |switch to |enable |go )?vibrat(?:e|ion) mode|(?:switch to |go )?vibrate(?: only)?)$""")
    /** Muting the sound (media), not the ringer. */
    private val VOLUME_MUTE = rx(
        """^(?:mute|silence)(?: (?:the |my )?(?:volume|sound|audio|media|music))?""" + ON_PHONE + "$")
    private val VOLUME_UP = rx(
        "^(?:(?:turn|put|crank) " + VOL + " up|(?:turn|crank) up " + VOL + "|" + VOL_WORD + " up" +
            "|(?:increase|raise|boost) " + VOL + "|louder|make it louder)" + ON_PHONE + "$")
    private val VOLUME_DOWN = rx(
        "^(?:(?:turn|put) " + VOL + " down|turn down " + VOL + "|" + VOL_WORD + " down" +
            "|(?:decrease|lower|reduce) " + VOL + "|quieter|softer|make it quieter)" + ON_PHONE + "$")
    /** Words that make a volume request the phone's own. */
    private val PHONE_WORD = rx("""\b(?:phone'?s?|ringer|ring|ringtone)\b""")
    private val STEPS = rx(
        """^(?:how many steps(?: have i| did i| i've)?(?: (?:walked|taken|done|take|walk|do|made))?""" +
            """|(?:what(?:'s| is| are) )?(?:my )?(?:step count|steps)|show(?: me)? my steps|check my steps)""" +
            """(?: (?:today|so far|so far today|for today))?$""")
    private val SLEEP = rx(
        """^(?:how (?:did i|well did i|long did i|much did i) sleep|how was my sleep|how much sleep did i get""" +
            """|how many hours (?:did i sleep|of sleep did i get)|(?:what(?:'s| is| was) )?my sleep(?: (?:score|time|data))?""" +
            """|show(?: me)? my sleep)(?: last night| yesterday| today)?$""")
    private val SCREEN = rx(
        """^(?:(?:what(?:'s| is) |show(?: me)? |check )?my screen ?time""" +
            """|how much screen ?time(?: (?:have i had|did i have|have i used|do i have))?""" +
            """|how (?:long|much time) (?:have i been|was i|did i spend) on (?:my |the )?phone)""" +
            """(?: (?:today|so far|so far today|this week))?$""")
    private val ALARM = rx(
        """^(wake me(?: up)?|get me up|set (?:an? |my |the )?(?:wake[- ]?up )?alarm|alarm|create (?:an? )?alarm|add (?:an? )?alarm)""" +
            "(?: for| at)? (" + ALARM_TIME + """)(?: (?:for|to|called|named|labell?ed|saying) (.+))?$""")

    private val CALL = rx("""^(call|phone|ring|dial)(?: up)? (.+)$""")
    private val CALL_GIVE = rx("""^give (.+?) a (?:call|ring|buzz)$""")
    private val CALL_MAKE = rx("""^(?:make|place) a (?:phone )?call to (.+)$""")
    private const val TEXT_VERB = """(?:send (?:a )?(?:text message|text|sms|message) to|text|sms|message|msg)"""
    private const val SEP = """(?:,|:| -| that| saying| to say| and say)"""
    /** A separator that is only punctuation: "text classification: how does it work" isn't a text. */
    private const val PUNCT_SEP = """(?:,|:| -)"""
    private const val WORD_SEP = """(?: that| saying| to say| and say)"""
    private const val ONE_NAME = """((?:my )?[\p{L}][\p{L}'.\-]*)"""
    /**
     * The text forms, each with whether its name must look like one (written like a name, or a relation such
     * as Mum or boss). Only a word that says so ("saying", "that") makes a name in small letters sure enough:
     * "text classification: how does it work", "message broker: what is it", "text summarization models".
     */
    private val TEXTS = listOf(
        rx("""^send ((?:my )?[\p{L}][\p{L}'.\-]*(?: [\p{L}][\p{L}'.\-]*)?) an? (?:text|message|sms)(?:""" + SEP + """)?(?: (.+))?$""") to false,
        rx("^" + TEXT_VERB + " " + ONE_NAME + WORD_SEP + " (.+)$") to false,
        rx("^" + TEXT_VERB + " " + ONE_NAME + PUNCT_SEP + " (.+)$") to true,
        rx("^" + TEXT_VERB + """ ([\p{L}][\p{L}'.\-]*(?: [\p{L}][\p{L}'.\-]*){1,2}?)""" + SEP + " (.+)$") to false,
        rx("^" + TEXT_VERB + " " + ONE_NAME + " (.+)$") to true,
        rx("""^(?:send (?:a )?(?:text message|text|sms|message) to|text|sms) ((?:my )?[\p{L}][\p{L}'.\-]*(?: [\p{L}][\p{L}'.\-]*)?)$""") to true,
    )
    private val NAME = Regex("""^[\p{L}][\p{L}'.\-]*(?: [\p{L}][\p{L}'.\-]*){0,2}$""")
    private val NAME_TAIL = rx("""\s+(?:now|right now|for me)$""")
    private val NAME_LEAD = rx("""^my\s+""")
    /** Words that show "call …" / "text …" isn't about a person ("call me", "call it a day", "text size"). */
    private val NOT_NAMES = setOf(
        "me", "us", "you", "yourself", "aurora", "it", "this", "that", "these", "those", "him", "her", "them",
        "i", "i'm", "im", "we", "back", "later", "again", "tomorrow", "tonight", "today", "soon", "when", "after",
        "before", "if", "the", "a", "an", "off", "out", "for", "on", "in", "at", "to", "with", "and", "or", "up",
        "dibs", "names", "attention", "time", "quits", "home", "people", "everyone", "someone", "somebody",
        "anyone", "anybody", "nobody", "help", "police", "ambulance", "emergency", "fire", "number", "battery",
        "case", "charger", "screen", "settings", "bell", "shots", "day", "night", "meeting", "function", "method",
        "api", "pc", "computer", "laptop", "cab", "taxi", "uber", "ola", "size", "font", "color", "colour", "box",
        "field", "editor", "file", "message", "messages", "input", "style", "format", "formatting", "received",
        "sent", "delivered", "deleted", "failed", "read", "seen", "from", "history", "app", "late", "running",
        // "phone is not working", "message keeps failing", "dial pad", "ring tone": the phone, not a person
        "is", "isn't", "isnt", "was", "wasn't", "are", "aren't", "were", "be", "been", "has", "hasn't", "have",
        "haven't", "had", "does", "doesn't", "doesnt", "do", "don't", "dont", "did", "didn't", "won't",
        "wont", "would", "can", "can't", "cant", "could", "should", "not", "no", "never", "still", "just", "keeps",
        "kept", "keep", "got", "gets", "getting", "stopped", "stops", "died", "dead", "broke", "broken", "works",
        "working", "slow", "hanging", "hangs", "lagging", "lags", "heating", "overheating", "charging", "crashed",
        "crashing", "freezing", "frozen", "stuck", "passing", "pad", "tone", "tones", "ringtone", "waiting", "log",
        "logs", "recording", "recordings", "forwarding", "quality", "center", "centre", "drop", "drops", "dropped",
        "duration", "list", "button", "cover", "model", "plan", "storage", "memory", "camera", "price",
        "signal", "network", "lock", "pin", "password", "update", "cost", "rate", "rates", "source", "summarization",
        "summary", "queue", "queues", "box", "boxes", "service", "services", "kaise", "karo", "karna", "how", "what",
        "why", "which", "where", "who", "my", "your", "our", "their", "his", "its", "all", "any", "some", "so",
        "very", "too", "than", "then", "there", "here", "by", "of", "about", "like", "as", "into", "number's",
    )
    /** People you call or text by what they are to you ("call my mum", "text Dad"), said in any case. */
    private val RELATIONS = setOf(
        "mum", "mom", "mummy", "mommy", "mother", "mama", "maa", "amma", "aai", "dad", "daddy", "father", "papa",
        "pappa", "baba", "appa", "sister", "sis", "brother", "bro", "wife", "husband", "son", "daughter", "grandma",
        "grandmother", "grandpa", "grandfather", "granny", "nani", "nana", "dadi", "dada", "uncle", "aunt", "auntie",
        "aunty", "boss", "partner", "girlfriend", "boyfriend", "fiance", "fiancee", "friend", "best friend", "cousin",
        "roommate", "flatmate", "manager", "teacher", "doctor", "landlord", "neighbour", "neighbor", "colleague",
        "driver", "tutor", "coach", "dentist", "babe", "honey",
    )
    private val OPEN = rx("""^(?:open|launch|open up|start up|fire up) (.+)$""")
    private val ON_PC = rx("""\s+on (?:my |the )?(?:pc|computer|laptop|desktop)$""")
    private val APP_LEAD = rx("""^(?:up\s+)?(?:the\s+|my\s+)?""")
    private val APP_TAIL = rx("""(?:\s+(?:app|application|for me|now))+$""")
    private val APP_NAME = rx("""^[\p{L}0-9][\p{L}0-9'&+.\- ]*$""")
    private val FILE_LIKE = rx("""\.[a-z0-9]{2,4}$|[/\\]""")
    private val APP_NOT_FIRST = setOf(
        "a", "an", "your", "our", "his", "her", "their", "this", "that", "these", "those", "it", "some", "another",
        "new", "all", "every",
        // "open source software", "open world games", "open book exam", "open up to someone": not apps
        "source", "sourced", "world", "book", "ended", "minded", "mic", "house", "season", "air", "court", "market",
        "access", "question", "questions", "secret", "relationship", "marriage", "water", "sea", "road", "floor",
        "space", "heart", "to", "with", "about", "for", "in", "on", "up", "into", "is", "are", "was", "and", "or",
        "of", "my", "me", "you", "him", "them", "us", "if", "when", "how", "what", "why", "which",
    )
    /** Things people open that aren't apps ("open the window", "open the file", "open my notes"). */
    private val NOT_APPS = setOf(
        "door", "doors", "window", "windows", "gate", "garage", "box", "bottle", "jar", "can", "tin", "fridge",
        "curtain", "curtains", "blinds", "lid", "tab", "tabs", "link", "links", "file", "folder", "document",
        "documents", "pdf", "attachment", "attachments", "email", "emails", "mail", "inbox", "letter", "present",
        "gift", "package", "parcel", "account", "conversation", "chat", "notes", "note", "memories", "memory",
        "reminders", "reminder", "tasks", "task", "to-do", "todo", "todos", "to-dos", "list", "eyes", "eye",
        "mouth", "heart", "mind", "wide", "sesame", "fire", "case", "bag", "drawer", "cupboard", "closet",
        "wardrobe", "car", "boot", "trunk", "shop", "lock", "valve", "tap", "pc", "computer", "laptop", "desktop",
    )

    // --- Reminders and timers

    private const val REMIND = """(?:remind me|set (?:a |an )?reminder|create (?:a )?reminder|add (?:a )?reminder|make (?:a )?reminder|reminder)"""
    private val REMIND_FIRST = rx("^" + REMIND + "(?: for)? (" + WHEN + "),? (?:to|that|about|of) (.+)$")
    private val REMIND_ONLY = rx("^" + REMIND + "(?: for)? (" + WHEN + ")$")
    private val REMIND_LAST = rx("^" + REMIND + "(?: to| that| about| of| for|:)? (.+?),? (" + WHEN + ")$")
    /**
     * A day, date or repeat left in the reminder's words: the time we read doesn't say all of when
     * ("remind me tomorrow to call Mum at 6", "… on Monday at 10", "… every day at 9"). Then the phone doesn't
     * guess (null). "Tomorrow's meeting" is a thing, not a day.
     */
    private val DAY_LEFT = rx(
        """\b(?:today|tonight|tomorrow(?!'s)|day after|yesterday|morning|afternoon|evening|night""" +
            """|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun|(?:mon|tues|wednes|thurs|fri|satur|sun)days?""" +
            """|weekends?|weekdays?|next (?:week|month|year)|this (?:week|month|year)|every|daily|weekly|monthly|each""" +
            """|jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?""" +
            """|nov(?:ember)?|dec(?:ember)?|may \d|\d{1,2}(?:st|nd|rd|th)|\d{1,2}/\d{1,2}|on the \d)\b""")
    private const val TIMER_VERB = """(?:(?:set|start|create|make|put on|begin|run) (?:a |an |the |my )?)?"""
    private const val LABEL = """(?: (?:for|called|named|labell?ed|to) (.+))?"""
    private val TIMERS = listOf(
        rx("^" + TIMER_VERB + "timer (?:for |of |on )?(" + DURATION + ")" + LABEL + "$"),
        rx("^" + TIMER_VERB + "(" + DURATION + ") timer" + LABEL + "$"),
        rx("^(?:count ?down)(?: from| for)? (" + DURATION + ")$"),
    )
    private val LIST_REMINDERS = rx(
        """^(?:(?:what are|show(?: me)?|list|read(?: me)?|tell me|check|see|view)(?: all)? (?:my |the )?reminders""" +
            """|(?:my |the )?reminders|(?:do i have|have i got|are there|any)(?: any)? reminders(?: set)?""" +
            """|what reminders (?:do i have|have i got|are there|are set|have i set))""" +
            """(?: (?:today|for today|for tomorrow|tomorrow|coming up|set|left|pending))?$""")

    // --- To-dos

    private const val TODO_WORD = """(?:to-?dos?|to dos?|todos?|tasks?)(?: list)?"""
    private val TODO_LIST = rx(
        """^(?:(?:what(?:'s| is| are)(?: left| remaining| still)? (?:on |in )?|show(?: me)? |list |read(?: me)?(?: out)? """ +
            """|open |check |see |view |display )?(?:all )?(?:(?:my|the) )?""" + TODO_WORD +
            """(?: (?:for today|today|left|remaining|pending))?""" +
            """|what (?:tasks|to-?dos|todos) (?:do i have|have i got|are left|are there)(?: left| today)?""" +
            """|what(?:'s| is) left to do|(?:do i have|have i got|are there)(?: any)? (?:tasks|to-?dos|todos)(?: left| today)?)$""")
    private val TODO_REMOVE = listOf(
        rx("^(?:remove|delete|take|erase|drop) (.+?) (?:off|from|off of|out of) (?:my |the )?(?:" + TODO_WORD + "|list)$"),
        rx("""^(?:remove|delete) (?:the )?(?:task|to-?do|todo|item)(?: called| named)? (.+)$"""),
    )
    private val TODO_DONE = listOf(
        rx("""^mark (.+?) (?:as )?(?:done|complete|completed|finished|ticked)$"""),
        rx("^(?:tick|check|cross|strike) off (.+?)(?: (?:on|from|off) (?:my |the )?(?:" + TODO_WORD + "|list))?$"),
        rx("^(?:tick|check|cross|strike) (.+?) off(?: (?:my |the )?(?:" + TODO_WORD + "|list))?$"),
        rx("""^done ?[:\-] ?(.+)$"""),
        rx("""^(?:complete|finish) (?:the )?(?:task|to-?do|todo) (.+)$"""),
    )
    private val TODO_ADD = listOf(
        rx("^(?:add|put|write|stick|pop) (.+?) (?:to|on|in|onto|into) (?:my |the )?" + TODO_WORD + "$"),
        // Like the PC's rule, the item comes after a word that says so ("add a task to call the bank"):
        // "make a to-do list for my trip", "create a task scheduler in python" aren't items.
        rx("""^(?:add|create|make|new) (?:a |an )?(?:new )?(?:task|to-?do item|todo item|to-?do|todo)\s*(?:[:\-]\s*| to | that says | saying | called )(.+)$"""),
        rx("""^(?:to-?do|todo|new task|new to-?do|task)\s*[:\-]\s*(.+)$"""),
    )
    /**
     * First words of things people build or plan, not a to-do ("create a to-do: app in react"). Only checked
     * when the message isn't an explicit "add X to my to-do list" (that says it's an item: "add page numbers to
     * my to-do list", "add app store review to my to-do list").
     */
    private val TODO_NOT_FIRST = setOf(
        "list", "lists", "app", "apps", "application", "scheduler", "manager", "tracker", "template", "program",
        "script", "website", "site", "feature", "system", "board", "widget", "api", "database", "bot", "page",
        "extension", "plugin", "module", "class", "component", "item", "items",
    )
    /** "add a task: …" puts an item on the list; "make/create a to-do: app …" may be building one. */
    private val TODO_ADD_VERB = rx("""^add\b""")
    private val TODO_ONLY = rx("^(?:my |the |a )?" + TODO_WORD + "$")
    private val TODO_VAGUE = setOf(
        "a task", "task", "an item", "item", "something", "it", "this", "that", "them", "these", "those", "list",
        "everything", "all", "all of them", "a to-do", "a todo",
    )
    private val TODO_LEAD = rx("""^(?:the\s+)?(?:task|to-?do|todo|item)\s+|^the\s+""")

    // --- Notes and memory

    private val LIST_NOTES = rx(
        """^(?:(?:(?:show(?: me)?|list|read(?: me)?|what are|view|check|display|see|open) )?(?:all )?(?:(?:my|the|your) )?""" +
            """(?:notes|memories|saved notes)|what (?:notes|memories) do (?:i|you) have|what do you remember""" +
            """|what have you (?:remembered|saved|noted)|what notes have i (?:made|saved|taken))$""")
    private val REMEMBER = listOf(
        rx("""^(?:remember|note|don't forget|do not forget|keep in mind|jot down|write down)(?: that |: ?|, ?| - )(.+)$"""),
        rx("""^(?:take|make|save|add|create|write|jot) (?:a |an )?(?:quick )?note(?: of| that| saying| about)?(?:[:,]| -)? (.+)$"""),
        rx("""^remember (?:that )?((?:my|our) .+? (?:is|are|was|were|lives|works|has|goes) .+)$"""),
        rx("""^remember (?:that )?(i(?:'m| am| like| love| prefer| hate| don't like| do not like| live| work| have an?| am allergic to) .+)$"""),
    )
    /** "remember that time we…", "remember when…": talk, not something to keep. */
    private val REMEMBER_NOT = rx(
        """^(?:time|day|night|week|weekend|one|moment|song|movie|film|place|guy|girl|trip|game|party|thing|year""" +
            """|summer|winter|holiday|when|how|what|where|who|why|we|you|us|to|on|in|for|at)\b""")
    private val REMEMBER_VAGUE = setOf("down", "it", "this", "that", "please", "that down", "this down", "it down")
    private val RECALL = listOf(
        rx("""^what do you (?:know|remember) about (.+)$"""),
        rx("""^what(?:'s| is| are| was| were) my (.+)$"""),
        rx("""^do you (?:know|remember) (?:what |where |when |who )?my (.+?)(?: is| are| was| were)?$"""),
        rx("""^what did i (?:tell you|say) about (.+)$"""),
    )
    private val LEAD_THE_MY = rx("""^(?:the|my)\s+""")
    /**
     * "What is my …" that asks for an opinion or a judgement, not something you told AURORA ("what are my
     * chances of …", "what's my mistake in this code", "what's my horoscope today"): the model answers those.
     */
    private val RECALL_NOT = rx(
        """^(?:chances?|odds|mistakes?|errors?|problems?|issues?|faults?|horoscope|fortune|future|destiny|luck|lucky""" +
            """|opinion|rights|options|choices?|best|worst|ideal|next|purpose|role|bmi|iq|ip|location|zodiac|star sign""" +
            """|rashi|weakness(?:es)?|strengths?|personality)\b""" +
            """|\b(?:this|these|that|those|today|tomorrow|tonight|now|should|would|could|if|wrong|right|of getting|in life)\b""" +
            // Something worked out or measured, not something you told AURORA ("what's my credit score", "what is
            // my tax bracket", "what's my heart rate", "what is my BMR"): the model or a tool answers those.
            """|\b(?:risks?|scores?|brackets?|bmr|tdee|rates?|chances?|odds|probability|likelihood|percentile|rank|ranking""" +
            """|ratio|calories|calorie|macros|tax|taxes|emi|interest|eligibility|potential|prognosis|diagnosis""" +
            """|expectancy|time ?zone)\b""")
    /**
     * "What's my …" is recall only for a thing of one or two words ("wifi password", "blood type", "locker
     * code"), or three when the first says whose ("sister's phone number").
     */
    private fun recallSized(query: String): Boolean {
        val words = query.split(" ")
        return words.size <= 2 || (words.size == 3 && words[0].endsWith("'s"))
    }

    // --- Maths, conversions, dates and time

    private val TIME_NOW = rx(
        """^(?:what(?:'s| is) the (?:current )?time|what time is it|tell me the time|(?:the )?time|(?:the )?current time|time now""" +
            """|do you (?:know|have) (?:what time it is|the time)|have you got the time)(?: now| right now| here)?$""")
    private val DATE_TODAY = rx(
        """^(?:what(?:'s| is) (?:the )?(?:date|day)|what(?:'s| is) today(?:'s date)?|what day is it|what date is it""" +
            """|today's date|what day is today|which day is (?:it|today)|(?:the )?date today|(?:the )?date""" +
            """|what month is it|what year is it|tell me the date|tell me today's date)(?: today| now| right now)?$""")
    private val DATES_HINT = rx(
        """^(?:how many (?:days|weeks|months)|how long|days (?:left )?(?:until|till|to|since)|countdown to|what day""" +
            """|what(?:'s| is| was| will be| will)? the date|what (?:date|day) (?:is it|will it be|was it)|the date in""" +
            """|\S+ (?:days?|weeks?) (?:from now|ago))\b""")
    private const val CONV_NUM = """(-?\d+(?:\.\d+)?|an?|one)"""
    private const val CONV_UNIT = """([\p{L}°²³/][\p{L}°²³/ .]*?)"""
    private val CONVERT_1 = rx(
        "^(?:convert |change |turn |what(?:'s| is) |how much is )?" + CONV_NUM + " ?" + CONV_UNIT +
            " (?:in|to|into|as|in to|equals how many|is how many) " + CONV_UNIT + "$")
    private val CONVERT_2 = rx(
        "^how many " + CONV_UNIT + " (?:are |is )?(?:there )?(?:in|is|are|make|make up|equals?) " + CONV_NUM + " ?" + CONV_UNIT + "$")
    private val CALC = rx(
        """^(?:what(?:'s| is| are)|how much is|how much are|calculate|compute|work out|solve|evaluate|calc|what does|what do|find)""" +
            """\s+(.+?)(?:\s*(?:=|equals?|equal to|make|come to))?$""")
    private val LEAD_THE = rx("""^the\s+""")
    private val DATE_LIKE = Regex("""^\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4}$""")
    private val PLAIN_NUMBER = rx("""^[-+]?(?:\d+(?:\.\d+)?|pi|π)%?$""")
    private val PHONE_LIKE = Regex("""^\+?\d[\d -]{6,}$""")

    // --- Weather

    private const val WW = """(?:right now|now|currently|at the moment|today|later today|later|tonight|tomorrow(?: morning| afternoon| evening| night)?""" +
        """|this (?:morning|afternoon|evening|week|weekend)|next week|(?:on |at |over )?the weekend|this coming weekend)"""
    private val WW_RX = rx("^(?:for |on )?$WW$")
    private val WEATHER_REST = rx(
        "^(?: (?:for |on )?(" + WW + """))?(?: (?:in|for|at|near|around|over) ([\p{L}][\p{L} .'-]{0,40}?))?(?: (?:for |on )?(""" + WW + "))?$")
    private val WEATHER_ASK = rx(
        """^(?:(?:what(?:'s| is| will be|'ll be| was)|how(?:'s| is| will be|'ll be)|show(?: me)?|get(?: me)?|check|tell me|give me|any|read(?: me)?) )?""" +
            """(?:(the|today's|tomorrow's|tonight's|this week's|the weekend's) )?(?:weather(?: forecast| report| update| outlook)?|forecast)""" +
            """(?: (?:like|be like|going to be(?: like)?|gonna be(?: like)?|looking like|look like|looking|be))?((?: .*)?)$""")
    private val WEATHER_WILL = rx(
        """^(?:is it going to|is it gonna|will it|is it|does it look like it(?:'s| is) going to|is there going to be|will there be)""" +
            """ (rain|snow|be (?:hot|cold|sunny|windy|cloudy|rainy|warm|humid|nice|stormy)|raining|snowing|hot|cold|sunny|windy""" +
            """|cloudy|rainy|warm|humid|storm|a storm|thunderstorms?)((?: .*)?)$""")
    private val WEATHER_UMBRELLA = rx("""^(?:do i need|should i (?:take|carry|bring)|will i need|need) an umbrella((?: .*)?)$""")
    private val WEATHER_TEMPERATURE = rx("""^(?:what(?:'s| is) the |what )?temperature(?: is it)?(?: outside| out| outdoors)?((?: .*)?)$""")
    private val WEATHER_HOW = rx(
        """^how (?:hot|cold|warm|humid|windy) (?:is it|will it be|is it going to be|is it gonna be)(?: outside| out| outdoors)?((?: .*)?)$""")
    private val HERE = rx("""^(?:here|outside|out there|near me|around me|around here|where i am|my area|my location|my town|my city)$""")
    private val NOT_PLACE = rx(
        """^(?:my|our|your|this|the (?:room|house|office|kitchen|bedroom|living room))\b""" +
            """|\b(?:room|bedroom|kitchen|house|office|fridge|cpu|pc|computer|laptop|oven|freezer)\b""")

    // --- News, papers, Wikipedia and other questions

    private val NEWS_GUARD = rx(
        """\b(?:every|daily|each|weekly|hourly|whenever|regularly|subscribe|schedule|briefing|alert me|notify me)\b""")
    private val NEWS = rx(
        """^(?:(?:what(?:'s| is| are)|tell me|show(?: me)?|get(?: me)?|read(?: me)?|give me|any|check|play)(?: in)?(?: the)? )?""" +
            """(?:(?:latest|today's|top|recent|current|breaking|the latest)\s+)*(?:news|headlines|top stories|news headlines)""" +
            """(?: (?:today|for today|now|right now|this morning|update|updates))?""" +
            """(?: (?:about|on|regarding|for|from|in|of|related to|around) (.+?))?(?: (?:today|now|this week))?$""")
    private val NEWS_TOPIC = rx(
        """^(?:(?:latest|today's|the latest|recent|any|show me|tell me|give me)\s+)?([\p{L}0-9][\p{L}0-9 .&'-]{1,30}?) (?:news|headlines)(?: today| now| this week)?$""")
    private val NEWS_NOT = setOf(
        "good", "bad", "fake", "great", "no", "some", "big", "sad", "the", "any", "old", "more", "that", "this",
        "what", "what's", "is", "it", "i", "my", "me", "you", "your", "our", "we", "us", "much", "such", "happy",
        "terrible", "wonderful", "amazing", "exciting", "interesting", "awful", "breaking", "latest", "top",
    )
    private val PAPERS = rx(
        """^(?:(?:find|search(?: for)?|look up|show(?: me)?|get(?: me)?|any|are there any|list|give me|what are(?: the)?|what's)\s+)?""" +
            """(?:(?:the|some)\s+)?(?:(recent|latest|new|newest|current)\s+)?(?:(?:scientific|research|academic|arxiv|science)\s+)?""" +
            """(?:papers?|research|studies|preprints|publications)(?:\s+papers?)?\s+(?:on|about|into|regarding|for|in|related to)\s+(.+)$""")
    private val ARXIV = rx("""^(?:search |check )?arxiv(?: for| on)? (.+)$""")
    private val RECENT_TAIL = rx("""\s+(?:from |in |published )?(?:this year|this month|recently|lately|in the last year)$""")
    private val TOPIC_NOT = rx("""^(?:my|your|our|me|it|this|that|you|us)\b""")
    private val WIKI = listOf(
        rx("""^who(?:'s| is| was| were) (.+)$"""),
        rx("""^tell me (?:all |more |something |a bit |a little )?(?:about|on) (.+)$"""),
        rx("""^(?:look up|lookup|search wikipedia for|search wiki for|check wikipedia for|wikipedia|wiki)(?: for)? (.+?)(?: on wikipedia| on wiki| in wikipedia)?$"""),
        rx("""^(?:search|look) (?:for |up )?(.+?) (?:on|in) wikipedia$"""),
    )
    private val WIKI_NOT = rx(
        """^(?:me|you|yourself|it|this|that|these|those|my|your|our|him|her|them|he|she|they|there|here|aurora|us|we|i""" +
            """|everything|anything|something|calling|speaking|next|the weather|weather|the news|news|the time|time|the date|date)\b""")
    private val WEB_Q = rx("""^(?:why|when|where|who|which|what|how)(?:'s|'re|'d)?\s+\S.*$""")
    private val PERSONAL = rx("""\b(?:i|i'm|i've|i'd|i'll|me|my|mine|myself|you|your|you're|yours|yourself|u|ur|we|us|our|let's|aurora)\b""")
    private val CHAT = rx(
        """^(?:how(?:'s| is| are| was) (?:it|things|life|everything|the day|today)|what(?:'s| is) (?:up|new|going on|happening|this|that|it|wrong|the matter|the point)""" +
            """|what about|what if|how about|what else|why not|how come|who cares|what the|what now|what then|why so)\b""")
    private val VAGUE_END = rx("""\b(?:this|that|it|these|those|him|her|them|he|she|they|one|so)$""")

    /**
     * What [message] asks for, or null when it's anything else or unsure (then the model answers).
     * Order: phone tools and wake alarms; reminders and timers; to-dos; notes and memory; maths,
     * conversions, dates and time; weather; news; papers; Wikipedia; other factual questions.
     */
    fun parse(message: String, now: Long, zone: TimeZone = TimeZone.getDefault()): Ask? {
        val text = clean(message)
        if (text.isEmpty() || text.length > 500) return null
        return phoneTool(text, now, zone) ?: timed(text, now, zone) ?: todo(text) ?: memory(text) ?: maths(text, now, zone) ?:
            weather(text) ?: news(text) ?: papers(text) ?: wiki(text) ?: webQuestion(text)
    }

    /**
     * Always done on the phone, even with the PC connected. A volume change only when the message said it is
     * the phone's ("volume up" alone goes to the PC, which may mean its own).
     */
    fun phoneOnly(ask: Ask): Boolean = when (ask) {
        is Ask.OpenApp, is Ask.CallContact, is Ask.TextContact, is Ask.Torch, is Ask.SettingsPanel, is Ask.Battery,
        is Ask.WakeAlarm, is Ask.Health -> true
        is Ask.Volume -> ask.phone
        else -> false
    }

    /** Needs the internet (with the PC away, only if you allowed that). */
    fun needsInternet(ask: Ask): Boolean = when (ask) {
        is Ask.Weather, is Ask.Wiki, is Ask.News, is Ask.Papers, is Ask.WebQuestion -> true
        else -> false
    }

    /** Null if a reminder can be set for [dueMillis]; otherwise the reply saying why not (like the PC's). */
    fun reminderProblem(dueMillis: Long, now: Long): String? = when {
        dueMillis <= now -> "That time has already passed."
        dueMillis - now > REMINDER_MAX_HOURS * HOUR_MS ->
            "I can only set reminders up to $REMINDER_MAX_HOURS hours ahead (like on your PC)."
        else -> null
    }

    // --- Phone tools

    private fun phoneTool(text: String, now: Long, zone: TimeZone): Ask? {
        for (pattern in TORCH) {
            val match = pattern.matchEntire(text) ?: continue
            return Ask.Torch(match.groupValues[1].equals("on", ignoreCase = true))
        }
        for (pattern in PANEL) {
            val match = pattern.matchEntire(text) ?: continue
            return Ask.SettingsPanel(radio(match.groupValues[1]))
        }
        if (BATTERY.matches(text)) return Ask.Battery
        val phone = PHONE_WORD.containsMatchIn(text)
        when {
            VOLUME_SILENT.matches(text) -> return Ask.Volume("silent", true)
            VOLUME_VIBRATE.matches(text) -> return Ask.Volume("vibrate", true)
            VOLUME_MAX.matches(text) -> return Ask.Volume("max", phone)
            VOLUME_MUTE.matches(text) -> return Ask.Volume("mute", phone)
            VOLUME_UP.matches(text) -> return Ask.Volume("up", phone)
            VOLUME_DOWN.matches(text) -> return Ask.Volume("down", phone)
        }
        if (STEPS.matches(text)) return Ask.Health("steps")
        if (SLEEP.matches(text)) return Ask.Health("sleep")
        if (SCREEN.matches(text)) return Ask.Health("screen_time")
        alarm(text, now, zone)?.let { return it }
        call(text)?.let { return it }
        textMessage(text)?.let { return it }
        return openApp(text)
    }

    private fun radio(word: String): String {
        val low = word.lowercase()
        return when {
            low.contains("blue") -> "bluetooth"
            low.startsWith("wi") -> "wifi"
            else -> "internet"
        }
    }

    private fun alarm(text: String, now: Long, zone: TimeZone): Ask? {
        val match = ALARM.matchEntire(text) ?: return null
        val morning = match.groupValues[1].lowercase().let { it.startsWith("wake") || it.startsWith("get") }
        val due = whenMillis(match.groupValues[2], now, zone, alarm = true, morning = morning) ?: return null
        val clock = Calendar.getInstance(zone).apply { timeInMillis = due }
        return Ask.WakeAlarm(clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE), match.groupValues[3].trim())
    }

    private fun call(text: String): Ask? {
        CALL_GIVE.matchEntire(text)?.let { return contactName(it.groupValues[1], strict = false)?.let { name -> Ask.CallContact(name) } }
        CALL_MAKE.matchEntire(text)?.let { return contactName(it.groupValues[1], strict = false)?.let { name -> Ask.CallContact(name) } }
        val match = CALL.matchEntire(text) ?: return null
        // "phone is slow", "ring tone", "dial pad": only "call" is sure enough for a name in small letters.
        val strict = !match.groupValues[1].equals("call", ignoreCase = true)
        return contactName(match.groupValues[2], strict)?.let { Ask.CallContact(it) }
    }

    private fun textMessage(text: String): Ask? {
        for ((pattern, strict) in TEXTS) {
            val match = pattern.matchEntire(text) ?: continue
            // With only punctuation or nothing between the name and the message ("text Mum: on my way", "text
            // Mum I'm late"), or no message at all, the name must look like one: "message passing in MPI",
            // "message broker: what is it" aren't texts.
            val name = contactName(match.groupValues[1], strict) ?: continue
            val body = match.groupValues.getOrElse(2) { "" }.trim().trim('"', '\'', '“', '”').trim()
            return Ask.TextContact(name, body)
        }
        return null
    }

    /**
     * A person's name as said ("my mum" → "mum"), or null when it isn't one ("me", "it a day", "is not
     * working"). A name of more than one word, or any name when [strict], must be written like a name
     * ("Rahul Sharma") or be what the person is to you ("my mum", "dad").
     */
    private fun contactName(raw: String, strict: Boolean): String? {
        val name = raw.trim().replace(NAME_TAIL, "").replace(NAME_LEAD, "").trim()
        if (name.isEmpty() || name.length > 40 || !NAME.matches(name)) return null
        val low = name.lowercase()
        if (low in RELATIONS) return name
        if (low.split(" ").any { it in NOT_NAMES }) return null
        if ((strict || name.contains(' ')) && !name.split(" ").all { it.first().isUpperCase() }) return null
        return name
    }

    private fun openApp(text: String): Ask? {
        val match = OPEN.matchEntire(text) ?: return null
        val raw = match.groupValues[1].trim()
        if (ON_PC.containsMatchIn(raw)) return null
        val name = raw.replace(APP_LEAD, "").replace(APP_TAIL, "").trim()
        if (name.isEmpty() || name.length > 30 || !APP_NAME.matches(name) || FILE_LIKE.containsMatchIn(name)) return null
        val words = name.lowercase().split(" ")
        if (words.size > 3 || words.first() in APP_NOT_FIRST || words.any { it in NOT_APPS }) return null
        return Ask.OpenApp(name)
    }

    // --- Reminders and timers

    private fun timed(text: String, now: Long, zone: TimeZone): Ask? {
        for (pattern in TIMERS) {
            val match = pattern.matchEntire(text) ?: continue
            val seconds = durationSeconds(match.groupValues[1]) ?: continue
            if (seconds <= 0) continue
            return Ask.Timer(seconds, match.groupValues.getOrElse(2) { "" }.trim())
        }
        REMIND_FIRST.matchEntire(text)?.let { return remind(it.groupValues[1], it.groupValues[2], now, zone) }
        REMIND_ONLY.matchEntire(text)?.let { return remind(it.groupValues[1], "", now, zone) }
        REMIND_LAST.matchEntire(text)?.let { return remind(it.groupValues[2], it.groupValues[1], now, zone) }
        if (LIST_REMINDERS.matches(text)) return Ask.ListReminders
        return null
    }

    private fun remind(whenText: String, what: String, now: Long, zone: TimeZone): Ask? {
        if (DAY_LEFT.containsMatchIn(what)) return null
        val due = whenMillis(whenText, now, zone) ?: return null
        return Ask.Remind(due, what.trim().trimEnd(',', '.', ' ').ifEmpty { "Reminder" })
    }

    /** "in 20 minutes", "an hour and a half", "1 hour 30 minutes" → seconds; null if none. */
    private fun durationSeconds(text: String): Long? {
        var total = 0.0
        var last = 0.0
        for (match in PART_RX.findAll(text)) {
            val amount = amount(match.groupValues[1]) ?: return null
            val unit = when (match.groupValues[2].lowercase().first()) {
                's' -> 1.0
                'm' -> 60.0
                else -> 3600.0
            }
            total += amount * unit
            last = unit
        }
        if (last == 0.0) return null
        if (HALF_TAIL.containsMatchIn(text.trim())) total += last / 2
        return Math.round(total)
    }

    private fun amount(word: String): Double? {
        val low = word.lowercase().trim()
        if (low.startsWith("half")) return 0.5
        return low.toDoubleOrNull() ?: NUMBER_WORDS[low]
    }

    /**
     * When a time phrase means, as epoch millis. "at 6" is the next 6 o'clock (06:00 or 18:00, whichever
     * comes first); "tonight at 8" is 20:00; "tomorrow at 9" is 09:00 tomorrow; "in 2 hours" is from [now].
     * For alarms, "tomorrow at 6" and (when [morning], "wake me up at 6") a bare hour mean the morning.
     * A time that has passed today with "today" or "tonight" is returned as it is (the caller says so).
     */
    private fun whenMillis(text: String, now: Long, zone: TimeZone, alarm: Boolean = false, morning: Boolean = false): Long? {
        val said = text.lowercase().trim().replace(SPACES, " ")
        if (REL_RX.matches(said)) {
            val seconds = durationSeconds(said) ?: return null
            return now + seconds * 1000
        }
        val day = DAY_RX.find(said)?.value
        val hour: Int
        var minute = 0
        var meridiem: String? = null
        val fixed: Boolean
        when {
            NOON_RX.containsMatchIn(said) -> { hour = 12; fixed = true }
            MIDNIGHT_RX.containsMatchIn(said) -> { hour = if (day == "today" || day == "tonight") 24 else 0; fixed = true }
            else -> {
                val match = CLOCK_RX.find(said) ?: return null
                val digits = match.groupValues[1]
                hour = digits.toInt()
                minute = match.groupValues[2].ifEmpty { "0" }.toInt()
                meridiem = match.groupValues[3].ifEmpty { null }?.let { if (it.startsWith("p")) "pm" else "am" }
                if (hour > 23) return null
                fixed = meridiem == null && (hour == 0 || hour > 12 || digits.startsWith("0"))
            }
        }
        if (minute > 59) return null
        val period = when {
            day == null -> null
            day.contains("morning") -> "am"
            day.contains("afternoon") -> "afternoon"
            day.contains("evening") || day.contains("night") -> "pm"
            else -> null
        }
        val tomorrow = day != null && day.startsWith("tomorrow")
        val hours: List<Int> = when {
            meridiem != null -> {
                if (hour !in 1..12) return null
                listOf(hour % 12 + if (meridiem == "pm") 12 else 0)
            }
            fixed -> listOf(hour)
            else -> {
                val h = hour % 12
                // "tonight at 1", "at 2 at night": the small hours after midnight, not 13:00 or 14:00.
                val smallHours = period == "pm" && day.orEmpty().contains("night") && hour in 1..4
                when {
                    smallHours && tomorrow -> listOf(h + 24)
                    smallHours -> listOf(h, h + 24)
                    period == "am" -> listOf(h)
                    period == "afternoon" -> listOf(h + 12)
                    period == "pm" -> listOf(if (hour == 12) 24 else h + 12)
                    morning -> listOf(h)
                    tomorrow && alarm -> listOf(if (hour == 12) 12 else h)
                    tomorrow -> listOf(
                        when (hour) {
                            in 7..11 -> h
                            12 -> 12
                            else -> h + 12
                        }
                    )
                    else -> listOf(h, h + 12)
                }
            }
        }
        val days = when {
            day == null -> listOf(0, 1)
            day == "today" || day == "tonight" || day.startsWith("this ") -> listOf(0)
            tomorrow -> listOf(1)
            else -> listOf(0, 1)
        }
        val times = days.flatMap { offset -> hours.map { h -> at(now, zone, offset, h, minute) } }.sorted()
        return times.firstOrNull { it > now } ?: times.last()
    }

    /** [days] after [now]'s day, at [hour] (24 = the next midnight) and [minute], in [zone]. */
    private fun at(now: Long, zone: TimeZone, days: Int, hour: Int, minute: Int): Long {
        val clock = Calendar.getInstance(zone)
        clock.timeInMillis = now
        clock.add(Calendar.DAY_OF_MONTH, days + hour / 24)
        clock.set(Calendar.HOUR_OF_DAY, hour % 24)
        clock.set(Calendar.MINUTE, minute)
        clock.set(Calendar.SECOND, 0)
        clock.set(Calendar.MILLISECOND, 0)
        return clock.timeInMillis
    }

    // --- To-dos

    private fun todo(text: String): Ask? {
        if (TODO_LIST.matches(text)) return Ask.TodoList
        for (pattern in TODO_REMOVE) {
            val match = pattern.matchEntire(text) ?: continue
            todoQuery(match.groupValues[1])?.let { return Ask.TodoRemove(it) }
        }
        for (pattern in TODO_DONE) {
            val match = pattern.matchEntire(text) ?: continue
            todoQuery(match.groupValues[1])?.let { return Ask.TodoDone(it) }
        }
        for (pattern in TODO_ADD) {
            val match = pattern.matchEntire(text) ?: continue
            val item = match.groupValues[1].trim().trimEnd(',', '.', ' ')
            if (item.isEmpty() || item.lowercase() in TODO_VAGUE || TODO_ONLY.matches(item)) continue
            val explicit = pattern === TODO_ADD[0] || TODO_ADD_VERB.containsMatchIn(text)
            if (!explicit && item.lowercase().substringBefore(' ') in TODO_NOT_FIRST) continue
            return Ask.TodoAdd(item)
        }
        return null
    }

    private fun todoQuery(raw: String): String? {
        val query = raw.trim().replace(TODO_LEAD, "").trim().trimEnd(',', '.', ' ')
        return if (query.isEmpty() || query.lowercase() in TODO_VAGUE || TODO_ONLY.matches(query)) null else query
    }

    // --- Notes and memory

    private fun memory(text: String): Ask? {
        if (LIST_NOTES.matches(text)) return Ask.ListNotes
        for (pattern in REMEMBER) {
            val match = pattern.matchEntire(text) ?: continue
            val value = match.groupValues[1].trim().trimEnd(',', '.', ' ')
            if (value.length < 2 || value.lowercase() in REMEMBER_VAGUE || REMEMBER_NOT.containsMatchIn(value)) continue
            return Ask.Remember(value)
        }
        for (pattern in RECALL) {
            val match = pattern.matchEntire(text) ?: continue
            val query = match.groupValues[1].trim().replace(LEAD_THE_MY, "").trim()
            if (query.isEmpty()) continue
            if (pattern !== RECALL[0] && (query.split(" ").size > 5 || RECALL_NOT.containsMatchIn(query))) return null
            if ((pattern === RECALL[1] || pattern === RECALL[2]) && !recallSized(query)) return null
            return Ask.Recall(query)
        }
        return null
    }

    // --- Maths, conversions, dates and time

    private fun maths(text: String, now: Long, zone: TimeZone): Ask? {
        if (TIME_NOW.matches(text)) return Ask.TimeNow
        if (DATE_TODAY.matches(text)) return Ask.DateToday
        if (DATES_HINT.containsMatchIn(text)) {
            val ask = Ask.Dates(text)
            if (Maths.answer(ask, now, zone) != null) return ask
        }
        conversion(text)?.let { return it }
        return calculation(text)
    }

    private fun conversion(text: String): Ask? {
        CONVERT_1.matchEntire(text)?.let { match ->
            val amount = amount(match.groupValues[1])
            val from = match.groupValues[2].trim()
            val to = match.groupValues[3].trim()
            if (amount != null && Maths.convert(amount, from, to) != null) return Ask.Convert(amount, from, to)
        }
        CONVERT_2.matchEntire(text)?.let { match ->
            val amount = amount(match.groupValues[2])
            val from = match.groupValues[3].trim()
            val to = match.groupValues[1].trim()
            if (amount != null && Maths.convert(amount, from, to) != null) return Ask.Convert(amount, from, to)
        }
        return null
    }

    private fun calculation(text: String): Ask? {
        val asked = CALC.matchEntire(text)
        val rest = (asked?.groupValues?.get(1) ?: text).trim().replace(LEAD_THE, "").trim()
        if (asked == null && (rest.none { it.isDigit() } || PHONE_LIKE.matches(rest) || rest == "24/7")) return null
        if (DATE_LIKE.matches(rest) || PLAIN_NUMBER.matches(rest)) return null
        return if (Maths.calculate(rest) != null) Ask.Calculate(rest) else null
    }

    // --- Weather

    private fun weather(text: String): Ask? {
        WEATHER_ASK.matchEntire(text)?.let { match ->
            val default = when (match.groupValues[1].lowercase()) {
                "today's" -> "today"
                "tomorrow's" -> "tomorrow"
                "tonight's" -> "tonight"
                "this week's" -> "this week"
                "the weekend's" -> "this weekend"
                else -> "now"
            }
            return weatherAsk(match.groupValues[2], default)
        }
        WEATHER_WILL.matchEntire(text)?.let { match ->
            val low = text.lowercase()
            val present = low.startsWith("is it ") && !low.startsWith("is it going") && !low.startsWith("is it gonna")
            return weatherAsk(match.groupValues[2], if (present) "now" else "today")
        }
        WEATHER_UMBRELLA.matchEntire(text)?.let { return weatherAsk(it.groupValues[1], "today") }
        WEATHER_TEMPERATURE.matchEntire(text)?.let { return weatherAsk(it.groupValues[1], "now") }
        WEATHER_HOW.matchEntire(text)?.let { match ->
            val low = text.lowercase()
            val later = low.contains(" will ") || low.contains("going to") || low.contains("gonna")
            return weatherAsk(match.groupValues[1], if (later) "today" else "now")
        }
        return null
    }

    /** The place and day after the weather words (" in Pune tomorrow"); null if anything else is there. */
    private fun weatherAsk(rest: String, default: String): Ask? {
        val match = WEATHER_REST.matchEntire(rest) ?: return null
        var said = match.groupValues[1].ifEmpty { match.groupValues[3] }
        var place: String? = match.groupValues[2].trim().ifEmpty { null }
        if (place != null && WW_RX.matches(place)) {               // "forecast for this weekend"
            if (said.isEmpty()) said = place
            place = null
        }
        if (place != null) {
            val low = place.lowercase()
            if (HERE.matches(low)) place = null
            else if (NOT_PLACE.containsMatchIn(low)) return null       // a room: the PC's sensors, not the weather
        }
        return Ask.Weather(place, if (said.isEmpty()) default else whenWord(said))
    }

    private fun whenWord(said: String): String {
        val low = said.lowercase()
        return when {
            low.contains("tomorrow") -> "tomorrow"
            low.contains("tonight") || low.contains("evening") -> "tonight"
            low.contains("weekend") -> "this weekend"
            low.contains("next week") -> "next week"
            low.contains("this week") -> "this week"
            low.contains("now") || low.contains("currently") || low.contains("moment") -> "now"
            else -> "today"
        }
    }

    // --- News, papers, Wikipedia and other questions

    private fun news(text: String): Ask? {
        if (NEWS_GUARD.containsMatchIn(text)) return null          // a standing request, not a question now
        NEWS.matchEntire(text)?.let { match ->
            val terms = match.groupValues[1].trim()
            return if (terms.isEmpty() || newsTermsOk(terms)) Ask.News(terms) else null
        }
        NEWS_TOPIC.matchEntire(text)?.let { match ->
            val terms = match.groupValues[1].trim()
            if (newsTermsOk(terms)) return Ask.News(terms)
        }
        return null
    }

    private fun newsTermsOk(terms: String): Boolean = terms.lowercase().split(" ").none { it in NEWS_NOT }

    private fun papers(text: String): Ask? {
        val match = PAPERS.matchEntire(text)
        val arxiv = if (match == null) ARXIV.matchEntire(text) else null
        val raw = match?.groupValues?.get(2) ?: arxiv?.groupValues?.get(1) ?: return null
        var recent = match != null && match.groupValues[1].isNotEmpty()
        var topic = raw.trim()
        val tail = RECENT_TAIL.find(topic)
        if (tail != null) {
            recent = true
            topic = topic.substring(0, tail.range.first).trim()
        }
        if (topic.isEmpty() || topic.length > 120 || TOPIC_NOT.containsMatchIn(topic)) return null
        return Ask.Papers(topic, recent)
    }

    private fun wiki(text: String): Ask? {
        for (pattern in WIKI) {
            val match = pattern.matchEntire(text) ?: continue
            val topic = match.groupValues[1].trim()
            return if (topic.isEmpty() || topic.length > 100 || WIKI_NOT.containsMatchIn(topic)) null else Ask.Wiki(topic)
        }
        return null
    }

    /** Other factual questions ("why is the sky blue?"), never about you or me, and never small talk. */
    private fun webQuestion(text: String): Ask? {
        if (!WEB_Q.matches(text)) return null
        if (text.split(" ").size < 3) return null
        if (PERSONAL.containsMatchIn(text) || CHAT.containsMatchIn(text) || VAGUE_END.containsMatchIn(text)) return null
        return Ask.WebQuestion("$text?")
    }
}
