package app.aurora.companion

/**
 * The rules for AURORA's texts to callers, kept apart from Android so they can be tested:
 * who gets which text, how often, and what the texts say. Every text says it's from AURORA,
 * an automated assistant; nothing here talks to the caller or records the call.
 */
object CallRules {
    enum class Kind { PURPOSE, MISSED }

    /** At most this many texts a day in all, whatever happens (they're ordinary SMS from your SIM). */
    const val DAILY_LIMIT = 30
    /** A caller's text counts as their reply for this long after AURORA asked. */
    const val REPLY_WINDOW_MS = 60 * 60 * 1000L
    /** Longest reply shown in a notification. */
    const val REPLY_SHOWN = 300

    const val PURPOSE_TEXT = "Automated message from AURORA, an assistant: please reply with what your call is " +
        "about, so it can be passed on. Thank you."
    const val MISSED_TEXT = "Automated message from AURORA, an assistant: sorry, your call was missed. " +
        "They'll talk to you when they're free."

    /** Who's calling, as far as the phone knows. */
    data class Caller(val number: String?, val inContacts: Boolean, val family: Boolean)

    /** Whether to text, and if not, why not (shown in the app, never logged). */
    data class Decision(val send: Boolean, val why: String) {
        companion object { val YES = Decision(true, "") }
    }

    /**
     * An Indian mobile number as "+91XXXXXXXXXX", or null for anything else (landlines, short codes,
     * 140-series telemarketing, foreign numbers, hidden numbers): those aren't texted.
     */
    fun mobile(raw: String?): String? {
        if (raw == null) return null
        if (raw.any { it.isLetter() }) return null
        var digits = raw.filter { it.isDigit() }
        digits = when {
            digits.length == 12 && digits.startsWith("91") -> digits.drop(2)
            digits.length == 13 && digits.startsWith("091") -> digits.drop(3)
            digits.length == 11 && digits.startsWith("0") -> digits.drop(1)
            digits.length == 10 -> digits
            else -> return null
        }
        if (raw.trim().startsWith("+") && !raw.filter { it.isDigit() }.startsWith("91")) return null
        return if (digits[0] in '6'..'9') "+91$digits" else null
    }

    /** "+91 98765 43210" for showing. */
    fun shown(number: String?): String {
        val m = mobile(number) ?: return number?.takeIf { it.isNotBlank() } ?: "A hidden number"
        return "+91 ${m.substring(3, 8)} ${m.substring(8)}"
    }

    /**
     * Whether [caller] gets the [kind] text. [sentToday] holds "KIND:+91…" for each text already
     * sent today; [countToday] is how many texts went today in all.
     */
    fun decide(kind: Kind, caller: Caller, sentToday: Set<String>, countToday: Int): Decision {
        val number = mobile(caller.number) ?: return Decision(false,
            if (caller.number.isNullOrBlank()) "the number was hidden" else "not an Indian mobile number")
        when (kind) {
            Kind.PURPOSE -> if (caller.family) return Decision(false, "family")
            Kind.MISSED -> if (!caller.inContacts) return Decision(false, "not in your contacts")
        }
        if (key(kind, number) in sentToday) return Decision(false, "already texted today")
        if (countToday >= DAILY_LIMIT) return Decision(false, "the day's limit of $DAILY_LIMIT texts was reached")
        return Decision.YES
    }

    fun key(kind: Kind, number: String) = "${kind.name}:$number"

    /** The text as sent: always says it's from AURORA, even if you edited that out. Kept to one SMS where possible. */
    fun text(wording: String?, kind: Kind): String {
        val base = wording?.trim()?.takeIf { it.isNotEmpty() } ?: if (kind == Kind.PURPOSE) PURPOSE_TEXT else MISSED_TEXT
        return if (base.contains("AURORA", ignoreCase = true)) base else "AURORA (automated): $base"
    }

    /** Whether a text from [from] at [now] is a reply to AURORA's question, given when each number was asked. */
    fun isReply(from: String?, asked: Map<String, Long>, now: Long): Boolean {
        val number = mobile(from) ?: return false
        val at = asked[number] ?: return false
        return now - at in 0..REPLY_WINDOW_MS
    }

    /** A caller's reply as shown: their words only, one line, cut to [REPLY_SHOWN] characters. */
    fun replyShown(body: String): String {
        val flat = body.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= REPLY_SHOWN) flat else flat.take(REPLY_SHOWN - 1) + "…"
    }
}
