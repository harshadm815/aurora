package app.aurora.companion

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.TimeZone

/**
 * Exact answers the phone works out itself: sums, unit conversions, dates and the time.
 * Kept apart from Android so it can be tested. Nothing here guesses: it returns null instead.
 */
object Maths {
    // --- Sums

    private class Token(val kind: Char, val value: Double = 0.0, val name: String = "")

    /** Words for sums, in the order they are replaced ("the square root of" before "the"). */
    private val WORDS: List<Pair<Regex, String>> = listOf(
        Regex("""(?<=\d),(?=\d{3}(?!\d))""") to "",
        Regex("""\b(?:the )?(?:square root|sqrt)(?: of)?\b""") to " sqrt ",
        Regex("""\b(?:the )?cube root(?: of)?\b""") to " cbrt ",
        Regex("""\bmultiplied by\b""") to " * ",
        Regex("""\btimes\b""") to " * ",
        Regex("""\bdivided by\b""") to " / ",
        Regex("""\bover\b""") to " / ",
        Regex("""\bplus\b""") to " + ",
        Regex("""\bminus\b""") to " - ",
        Regex("""\b(?:raised )?to the power(?: of)?\b""") to " ^ ",
        Regex("""\braised to\b""") to " ^ ",
        Regex("""\bsquared\b""") to " ^ 2 ",
        Regex("""\bcubed\b""") to " ^ 3 ",
        Regex("""\bper ?cent\b""") to " % ",
        Regex("""(?<=[\d)])\s*x\s*(?=[\d(.])""") to " * ",
        Regex("""\bx\b""") to " * ",
        Regex("""\bthe\b""") to " ",
    )

    /**
     * The value of a sum: + - * / ^ %, brackets, "x"/"×" as times, "÷", "sqrt"/"square root of",
     * "N% of M", "squared"/"cubed". Null when it isn't a sum (or divides by zero).
     */
    fun calculate(expression: String): Double? {
        if (expression.length > 300) return null
        val tokens = tokens(expression) ?: return null
        if (tokens.none { it.kind == 'n' }) return null
        val parser = Parser(tokens)
        val value = parser.sum() ?: return null
        if (!parser.done() || value.isNaN() || value.isInfinite()) return null
        return value
    }

    private fun tokens(expression: String): List<Token>? {
        var text = expression.lowercase().trim()
            .replace('×', '*').replace('÷', '/').replace('−', '-').replace('–', '-')
            .replace("**", "^").replace("π", " pi ")
            .trimEnd('?', '=', '!', '.', ' ')
        for ((pattern, replacement) in WORDS) text = text.replace(pattern, replacement)
        val out = ArrayList<Token>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || c == '.' -> {
                    var j = i
                    while (j < text.length && (text[j].isDigit() || text[j] == '.')) j++
                    out += Token('n', text.substring(i, j).toDoubleOrNull() ?: return null)
                    i = j
                }
                c in "+-*/^%()" -> {
                    out += Token(c)
                    i++
                }
                c.isLetter() -> {
                    var j = i
                    while (j < text.length && text[j].isLetter()) j++
                    when (val word = text.substring(i, j)) {
                        "sqrt", "cbrt" -> out += Token('f', name = word)
                        "pi" -> out += Token('n', Math.PI)
                        "of" -> if (out.lastOrNull()?.kind == '%') out += Token('*') else return null   // "15% of 240"
                        else -> return null
                    }
                    i = j
                }
                else -> return null
            }
        }
        return out
    }

    /** A small recursive-descent parser: sum → product → sign → power → percent → number/brackets/root. */
    private class Parser(private val tokens: List<Token>) {
        private var at = 0

        fun done(): Boolean = at == tokens.size

        private fun peek(): Char? = tokens.getOrNull(at)?.kind

        /**
         * Terms added or taken away. Like a calculator, "1000 + 18%" adds 18% of 1000 (1180) and "500 - 10%"
         * takes 10% off (450). A bare percent first ("18% + 1000") could mean either, so it isn't a sum (null).
         */
        fun sum(): Double? {
            val first = at
            var value = product() ?: return null
            if ((peek() == '+' || peek() == '-') && barePercent(first, at)) return null
            while (peek() == '+' || peek() == '-') {
                val op = peek()
                at++
                val start = at
                val right = product() ?: return null
                value = when {
                    barePercent(start, at) -> if (op == '+') value * (1 + right) else value * (1 - right)
                    op == '+' -> value + right
                    else -> value - right
                }
            }
            return value
        }

        /** Are tokens [from, to) just "N%" or "(…)%", with nothing multiplied ("15% of 240" isn't)? */
        private fun barePercent(from: Int, to: Int): Boolean {
            if (to - from < 2 || tokens[to - 1].kind != '%' || tokens[to - 2].kind == '%') return false
            if (to - from == 2) return tokens[from].kind == 'n'
            if (tokens[from].kind != '(' || tokens[to - 2].kind != ')') return false
            var depth = 0
            for (i in from until to - 1) {                    // the bracket opened first must close last
                when (tokens[i].kind) {
                    '(' -> depth++
                    ')' -> { depth--; if (depth == 0 && i != to - 2) return false }
                }
            }
            return true
        }

        private fun product(): Double? {
            var value = sign() ?: return null
            while (true) {
                val op = peek()
                if (op == '*' || op == '/') {
                    at++
                    val right = sign() ?: return null
                    if (op == '/') {
                        if (right == 0.0) return null
                        value /= right
                    } else {
                        value *= right
                    }
                } else if (op == '(' || op == 'f') {       // "2(3+4)", "2 sqrt 9"
                    val right = sign() ?: return null
                    value *= right
                } else {
                    break
                }
            }
            return value
        }

        private fun sign(): Double? = when (peek()) {
            '-' -> { at++; sign()?.let { -it } }
            '+' -> { at++; sign() }
            else -> power()
        }

        private fun power(): Double? {
            val base = percent() ?: return null
            if (peek() != '^') return base
            at++
            val exponent = sign() ?: return null
            return Math.pow(base, exponent)
        }

        private fun percent(): Double? {
            var value = primary() ?: return null
            while (peek() == '%') {
                at++
                value /= 100
            }
            return value
        }

        private fun primary(): Double? {
            val token = tokens.getOrNull(at) ?: return null
            at++
            return when (token.kind) {
                'n' -> token.value
                '(' -> {
                    val inside = sum() ?: return null
                    if (peek() != ')') return null
                    at++
                    inside
                }
                'f' -> {
                    val argument = sign() ?: return null
                    if (token.name == "sqrt") Math.sqrt(argument) else Math.cbrt(argument)
                }
                else -> null
            }
        }
    }

    // --- Units

    private class Measure(val kind: String, val factor: Double, val one: String, val many: String) {
        fun label(amount: Double): String = if (amount == 1.0) one else many
    }

    private val UNITS = HashMap<String, Measure>()

    private fun unit(kind: String, factor: Double, one: String, many: String, vararg names: String) {
        val measure = Measure(kind, factor, one, many)
        for (name in names) {
            UNITS[name] = measure
            if (name.length >= 3 && !name.endsWith("s") && !name.contains("/")) {   // "mile" → "miles", "inch" → "inches"
                if (name + "s" !in UNITS) UNITS[name + "s"] = measure
                if ((name.endsWith("ch") || name.endsWith("sh")) && name + "es" !in UNITS) UNITS[name + "es"] = measure
            }
        }
    }

    init {
        unit("length", 0.001, "mm", "mm", "mm", "millimetre", "millimeter")
        unit("length", 0.01, "cm", "cm", "cm", "centimetre", "centimeter")
        unit("length", 1.0, "m", "m", "m", "metre", "meter", "mtr")
        unit("length", 1000.0, "km", "km", "km", "kms", "kilometre", "kilometer")
        unit("length", 0.0254, "inch", "inches", "in", "inch")
        unit("length", 0.3048, "foot", "feet", "ft", "foot", "feet")
        unit("length", 0.9144, "yard", "yards", "yd", "yds", "yard")
        unit("length", 1609.344, "mile", "miles", "mi", "mile")
        unit("length", 1852.0, "nautical mile", "nautical miles", "nmi", "nautical mile")

        unit("mass", 0.000001, "mg", "mg", "mg", "milligram", "milligramme")
        unit("mass", 0.001, "g", "g", "g", "gm", "gms", "gram", "gramme")
        unit("mass", 1.0, "kg", "kg", "kg", "kgs", "kilogram", "kilogramme", "kilo")
        unit("mass", 1000.0, "tonne", "tonnes", "tonne", "ton", "metric ton")
        unit("mass", 0.45359237, "lb", "lb", "lb", "lbs", "pound")
        unit("mass", 0.028349523125, "oz", "oz", "oz", "ounce")
        unit("mass", 6.35029318, "stone", "stone", "st", "stone")

        unit("temperature", 0.0, "°C", "°C", "c", "celsius", "centigrade")
        unit("temperature", 0.0, "°F", "°F", "f", "fahrenheit")
        unit("temperature", 0.0, "K", "K", "k", "kelvin")

        unit("volume", 0.001, "mL", "mL", "ml", "mls", "millilitre", "milliliter")
        unit("volume", 0.01, "cL", "cL", "cl", "centilitre", "centiliter")
        unit("volume", 0.1, "dL", "dL", "dl", "decilitre", "deciliter")
        unit("volume", 1.0, "L", "L", "l", "ltr", "ltrs", "litre", "liter")
        unit("volume", 1000.0, "m³", "m³", "m3", "cubic metre", "cubic meter")
        unit("volume", 0.001, "cm³", "cm³", "cc", "cm3", "cubic centimetre", "cubic centimeter")
        unit("volume", 3.785411784, "US gallon", "US gallons", "gal", "gallon", "us gallon")
        unit("volume", 4.54609, "UK gallon", "UK gallons", "uk gallon", "imperial gallon")
        unit("volume", 0.946352946, "US quart", "US quarts", "qt", "quart")
        unit("volume", 0.473176473, "US pint", "US pints", "pt", "pint", "us pint")
        unit("volume", 0.56826125, "UK pint", "UK pints", "uk pint", "imperial pint")
        unit("volume", 0.2365882365, "cup", "cups", "cup")
        unit("volume", 0.0295735295625, "fl oz", "fl oz", "fl oz", "fluid ounce")
        unit("volume", 0.01478676478125, "tbsp", "tbsp", "tbsp", "tablespoon")
        unit("volume", 0.00492892159375, "tsp", "tsp", "tsp", "teaspoon")

        unit("speed", 1.0, "m/s", "m/s", "m/s", "mps", "metre per second", "metres per second", "meter per second", "meters per second")
        unit("speed", 1 / 3.6, "km/h", "km/h", "km/h", "kmh", "kmph", "kph", "km/hr", "km per hour",
            "kilometre per hour", "kilometres per hour", "kilometer per hour", "kilometers per hour")
        unit("speed", 0.44704, "mph", "mph", "mph", "mile per hour", "miles per hour")
        unit("speed", 1852.0 / 3600, "knot", "knots", "kn", "knot")
        unit("speed", 0.3048, "ft/s", "ft/s", "ft/s", "fps", "foot per second", "feet per second")

        unit("area", 1.0, "m²", "m²", "m2", "sq m", "sqm", "square metre", "square meter")
        unit("area", 1_000_000.0, "km²", "km²", "km2", "sq km", "square kilometre", "square kilometer")
        unit("area", 0.0001, "cm²", "cm²", "cm2", "sq cm", "square centimetre", "square centimeter")
        unit("area", 0.09290304, "sq ft", "sq ft", "ft2", "sq ft", "sqft", "square foot", "square feet")
        unit("area", 0.00064516, "sq in", "sq in", "in2", "sq in", "square inch")
        unit("area", 0.83612736, "sq yd", "sq yd", "yd2", "sq yd", "square yard")
        unit("area", 2589988.110336, "sq mi", "sq mi", "mi2", "sq mi", "square mile")
        unit("area", 4046.8564224, "acre", "acres", "acre", "ac")
        unit("area", 10000.0, "hectare", "hectares", "hectare", "ha")

        unit("data", 0.125, "bit", "bits", "bit")
        unit("data", 1.0, "byte", "bytes", "b", "byte")
        unit("data", 1e3, "kB", "kB", "kb", "kilobyte")
        unit("data", 1e6, "MB", "MB", "mb", "megabyte")
        unit("data", 1e9, "GB", "GB", "gb", "gigabyte")
        unit("data", 1e12, "TB", "TB", "tb", "terabyte")

        unit("time", 0.001, "ms", "ms", "ms", "millisecond")
        unit("time", 1.0, "second", "seconds", "s", "sec", "second")
        unit("time", 60.0, "minute", "minutes", "min", "minute")
        unit("time", 3600.0, "hour", "hours", "h", "hr", "hrs", "hour")
        unit("time", 86400.0, "day", "days", "day")
        unit("time", 604800.0, "week", "weeks", "wk", "week")
        unit("time", 1209600.0, "fortnight", "fortnights", "fortnight")
        unit("time", 31536000.0, "year", "years", "yr", "yrs", "year")
    }

    private val DEGREES = Regex("""\b(?:degrees?|deg)\b""")
    private val SPACES = Regex("""\s+""")

    private fun measure(name: String): Measure? {
        val key = name.lowercase()
            .replace("°", " ").replace("²", "2").replace("³", "3").replace("sq.", "sq")
            .replace(DEGREES, " ").replace(SPACES, " ").trim().trimEnd('.')
        return UNITS[key]
    }

    /**
     * [amount] of [from] in [to]: length, mass, temperature (c/f/k), volume, speed, area, data
     * (kB/MB/GB, decimal) and time, by common names and abbreviations. Null if unknown or mismatched.
     */
    fun convert(amount: Double, from: String, to: String): Double? {
        val a = measure(from) ?: return null
        val b = measure(to) ?: return null
        if (a.kind != b.kind) return null
        val value = if (a.kind == "temperature") fromKelvin(toKelvin(amount, a.one), b.one) else amount * a.factor / b.factor
        return if (value.isNaN() || value.isInfinite()) null else value
    }

    private fun toKelvin(value: Double, scale: String): Double = when (scale) {
        "°C" -> value + 273.15
        "°F" -> (value - 32) * 5 / 9 + 273.15
        else -> value
    }

    private fun fromKelvin(value: Double, scale: String): Double = when (scale) {
        "°C" -> value - 273.15
        "°F" -> (value - 273.15) * 9 / 5 + 32
        else -> value
    }

    /** "12", "3.5", "0.333333": at most 6 decimals, no trailing zeros, thousands not grouped. */
    fun number(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        val rounded = BigDecimal(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }

    // --- Answers

    private val LONG_DATE = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)
    private val PLAIN_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** The reply for a sum, conversion, date question, the time or today's date; null for anything else. */
    fun answer(ask: Ask, now: Long, zone: TimeZone = TimeZone.getDefault()): String? = when (ask) {
        is Ask.Calculate -> calculate(ask.expression)?.let { "${ask.expression.trim().replace(SPACES, " ")} = ${number(it)}" }
        is Ask.Convert -> {
            val from = measure(ask.from)
            val to = measure(ask.to)
            val value = convert(ask.amount, ask.from, ask.to)
            if (from == null || to == null || value == null) null
            else "${number(ask.amount)} ${from.label(ask.amount)} = ${number(value)} ${to.label(value)}"
        }
        is Ask.Dates -> dates(ask.text, today(now, zone))
        is Ask.TimeNow -> "It's " + CLOCK.format(Instant.ofEpochMilli(now).atZone(zone.toZoneId())) + "."
        is Ask.DateToday -> "Today is " + LONG_DATE.format(today(now, zone)) + "."
        else -> null
    }

    private fun today(now: Long, zone: TimeZone): LocalDate = Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate()

    // --- Dates

    private const val MONTH = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    private val DAY_MONTH = Regex("""^(\d{1,2})(?:st|nd|rd|th)?(?: of)? """ + MONTH + """(?:,? (\d{4}))?$""")
    private val MONTH_DAY = Regex("^" + MONTH + """ (\d{1,2})(?:st|nd|rd|th)?(?:,? (\d{4}))?$""")
    private val NUMERIC = Regex("""^(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})$""")      // day/month/year
    private val ISO = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""")
    private val WEEKDAY = Regex("""^(?:(next|this|coming|last) )?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)$""")
    private val HOLIDAYS = mapOf(
        "christmas" to (12 to 25), "christmas day" to (12 to 25), "christmas eve" to (12 to 24),
        "new year" to (1 to 1), "new year's" to (1 to 1), "new year's day" to (1 to 1), "new years day" to (1 to 1),
        "new year's eve" to (12 to 31), "new years eve" to (12 to 31), "valentine's day" to (2 to 14),
        "halloween" to (10 to 31), "republic day" to (1 to 26), "independence day" to (8 to 15),
    )
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val COUNT_WORDS = mapOf(
        "a" to 1L, "an" to 1L, "one" to 1L, "two" to 2L, "three" to 3L, "four" to 4L, "five" to 5L, "six" to 6L,
        "seven" to 7L, "eight" to 8L, "nine" to 9L, "ten" to 10L, "eleven" to 11L, "twelve" to 12L,
        "fifteen" to 15L, "twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fifty" to 50L, "sixty" to 60L,
        "ninety" to 90L, "hundred" to 100L, "a hundred" to 100L,
    )

    private val UNTIL = Regex(
        """^(?:how many (days|weeks|months)(?: (?:are there|are left|is it|left|remain|remaining|to go|do i have|have i got))?""" +
            """|how long(?: is it| is left| left| do i have)?|days(?: left)?|countdown)""" +
            """ (?:until|till|til|to|before|for|left until) (.+?)(?: from (?:today|now))?$""")
    private val SINCE = Regex(
        """^(?:how many (days|weeks|months)(?: (?:has it been|have passed|have gone by|is it|are there|ago was it))?""" +
            """|how long(?: has it been| ago was it| is it)?|days) (?:since|from|after) (.+?)(?: (?:to|until|till) (?:today|now))?$""")
    private val WEEKDAY_OF = Regex(
        """^what day (?:of the week )?(?:is|was|will be|falls on|does|did|will|is it on) (.+?)(?: (?:be|fall on|fall|land on|land|fall in))?$""")
    private val OFFSET_IN = Regex(
        """^(?:what(?:'s| is| will be| was| will)? (?:the )?(?:date|day)(?: will it be| is it| be)?|the date|date)""" +
            """ (?:in|after) (\S+(?: \S+)?) (days?|weeks?|months?|years?)(?: from (?:now|today))?$""")
    private val OFFSET_FROM = Regex(
        """^(?:what(?:'s| is| will be| was)? (?:the )?(?:date|day)(?: was it| will it be| is it| be)? )?""" +
            """(\S+(?: \S+)?) (days?|weeks?|months?|years?) (from now|from today|later|ago)$""")

    /** Replies for "how many days until 25 December", "what day is 15 Jan 2027", "the date in 10 days". */
    private fun dates(text: String, today: LocalDate): String? {
        val said = text.lowercase().replace('’', '\'').replace(SPACES, " ").trim().trimEnd('?', '.', '!', ' ')
        UNTIL.matchEntire(said)?.let { match ->
            val (date, _) = findDate(match.groupValues[2], today, past = false) ?: return null
            val days = ChronoUnit.DAYS.between(today, date)
            return when {
                days == 0L -> "That's today: ${LONG_DATE.format(date)}."
                days < 0 -> "That was ${count(-days, "day")} ago (${LONG_DATE.format(date)})."
                else -> "${span(today, date, days, match.groupValues[1])} until ${LONG_DATE.format(date)}."
            }
        }
        SINCE.matchEntire(said)?.let { match ->
            val (date, _) = findDate(match.groupValues[2], today, past = true) ?: return null
            val days = ChronoUnit.DAYS.between(date, today)
            return when {
                days == 0L -> "That's today: ${LONG_DATE.format(date)}."
                days < 0 -> "That's still ${count(-days, "day")} away (${LONG_DATE.format(date)})."
                else -> "It's been ${span(date, today, days, match.groupValues[1])} since ${LONG_DATE.format(date)}."
            }
        }
        WEEKDAY_OF.matchEntire(said)?.let { match ->
            val past = said.contains(" was ") || said.contains(" did ")
            val (date, _) = findDate(match.groupValues[1], today, past) ?: return null
            val name = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            return when {
                date == today -> "That's today, a $name."
                date.isBefore(today) -> "${PLAIN_DATE.format(date)} was a $name."
                else -> "${PLAIN_DATE.format(date)} is a $name."
            }
        }
        val offset = OFFSET_IN.matchEntire(said)?.let { Triple(it.groupValues[1], it.groupValues[2], false) }
            ?: OFFSET_FROM.matchEntire(said)?.let { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3] == "ago") }
            ?: return null
        val amount = offset.first.toLongOrNull() ?: COUNT_WORDS[offset.first] ?: return null
        if (amount <= 0 || amount > 100_000) return null
        val unit = offset.second.removeSuffix("s")
        val step = if (offset.third) -amount else amount
        val date = when (unit) {
            "day" -> today.plusDays(step)
            "week" -> today.plusWeeks(step)
            "month" -> today.plusMonths(step)
            else -> today.plusYears(step)
        }
        return if (offset.third) "${count(amount, unit).replaceFirstChar { it.uppercase() }} ago it was ${LONG_DATE.format(date)}."
        else "In ${count(amount, unit)} it will be ${LONG_DATE.format(date)}."
    }

    /** "24 days", "3 weeks and 3 days (24 days)", "2 months and 4 days (65 days)". */
    private fun span(from: LocalDate, to: LocalDate, days: Long, unit: String): String = when {
        unit == "weeks" && days >= 7 -> {
            val weeks = days / 7
            val rest = days % 7
            (if (rest == 0L) count(weeks, "week") else "${count(weeks, "week")} and ${count(rest, "day")}") +
                " (${count(days, "day")})"
        }
        unit == "months" && days >= 28 -> {
            val period = Period.between(from, to)
            val months = period.toTotalMonths()
            if (months < 1) count(days, "day")
            else (if (period.days == 0) count(months, "month") else "${count(months, "month")} and ${count(period.days.toLong(), "day")}") +
                " (${count(days, "day")})"
        }
        else -> count(days, "day")
    }

    private fun count(n: Long, word: String): String = if (n == 1L) "1 $word" else "$n ${word}s"

    /** A date as said, with whether its year was given. Without a year: the next one (or the last, if [past]). */
    private fun findDate(raw: String, today: LocalDate, past: Boolean): Pair<LocalDate, Boolean>? {
        val said = raw.trim().removePrefix("the ").trim()
        when (said) {
            "today" -> return today to true
            "tomorrow" -> return today.plusDays(1) to true
            "yesterday" -> return today.minusDays(1) to true
        }
        HOLIDAYS[said]?.let { (month, day) -> return yearly(month, day, today, past) }
        WEEKDAY.matchEntire(said)?.let { match ->
            val day = DayOfWeek.valueOf(match.groupValues[2].uppercase(Locale.ROOT))
            val date = when {
                match.groupValues[1] == "next" -> today.with(TemporalAdjusters.next(day))
                match.groupValues[1] == "last" -> today.with(TemporalAdjusters.previous(day))
                past -> today.with(TemporalAdjusters.previousOrSame(day))
                else -> today.with(TemporalAdjusters.nextOrSame(day))
            }
            return date to false
        }
        DAY_MONTH.matchEntire(said)?.let { return dated(it.groupValues[3], month(it.groupValues[2]), it.groupValues[1].toInt(), today, past) }
        MONTH_DAY.matchEntire(said)?.let { return dated(it.groupValues[3], month(it.groupValues[1]), it.groupValues[2].toInt(), today, past) }
        NUMERIC.matchEntire(said)?.let { return dated(it.groupValues[3], it.groupValues[2].toInt(), it.groupValues[1].toInt(), today, past) }
        ISO.matchEntire(said)?.let { return dated(it.groupValues[1], it.groupValues[2].toInt(), it.groupValues[3].toInt(), today, past) }
        return null
    }

    private fun month(name: String): Int = MONTHS.indexOf(name.take(3)) + 1

    private fun dated(year: String, month: Int, day: Int, today: LocalDate, past: Boolean): Pair<LocalDate, Boolean>? =
        if (year.isEmpty()) yearly(month, day, today, past)
        else safeDate(year.toInt(), month, day)?.let { it to true }

    /** The next [month]/[day] from today (today included), or the last one if [past]. */
    private fun yearly(month: Int, day: Int, today: LocalDate, past: Boolean): Pair<LocalDate, Boolean>? {
        for (step in 0..8) {                       // up to 8 years, for 29 February
            val date = safeDate(if (past) today.year - step else today.year + step, month, day) ?: continue
            if (past && !date.isAfter(today)) return date to false
            if (!past && !date.isBefore(today)) return date to false
        }
        return null
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (error: DateTimeException) {
            null
        }
}
