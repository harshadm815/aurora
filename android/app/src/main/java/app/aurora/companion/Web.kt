package app.aurora.companion

import org.json.JSONObject
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/**
 * AURORA's internet answers on the phone, for when your PC is away: the weather (Open-Meteo), Wikipedia,
 * Google News headlines and arXiv papers, the same services and wording as on the PC.
 *
 * Only the place or topic you asked about is sent (and, for Wikipedia and arXiv, the contact details set on
 * your PC, because Wikipedia asks for them). Every address is checked against [HOSTS] before each request
 * and on each redirect; only HTTPS, no cookies, at most [MAX_BYTES] per answer. Everything that comes back
 * is untrusted text: cleaned, shortened, shown with its source, never obeyed. If a service can't be
 * reached you get a [WebError] that says so; nothing is ever guessed.
 *
 * The network calls block: call them off the main thread. The formatting and parsing parts don't touch
 * Android, so they can be tested with sample answers.
 */
object Web {
    /** A problem to show you as it is: the message is plain and ends with "I won't guess …". */
    class WebError(message: String) : Exception(message)

    /** The only sites the phone's AURORA connects to on its own. */
    val HOSTS = setOf("geocoding-api.open-meteo.com", "api.open-meteo.com", "en.wikipedia.org",
                      "news.google.com", "export.arxiv.org")

    /** An answer bigger than this is refused (no answer from these services comes near it). */
    const val MAX_BYTES = 2_000_000
    /** Redirects followed at most, each one checked against [HOSTS]. */
    const val MAX_REDIRECTS = 3
    /** How long the weather service gets to answer (as on the PC). */
    const val WEATHER_TIMEOUT_MS = 10_000
    /** How long Wikipedia, Google News and arXiv get to answer (as on the PC). */
    const val TIMEOUT_MS = 15_000
    /** Longest Wikipedia summary shown or given to the model (the PC's RESEARCH_MAX_CHARS). */
    const val WIKI_MAX_CHARS = 700
    /** arXiv papers shown (the PC's ARXIV_MAX_RESULTS). */
    const val ARXIV_RESULTS = 5

    const val NEEDS_CONTACT = "Wikipedia asks for contact details with every request. Set RESEARCH_CONTACT on " +
        "your PC (local_settings.py), connect once so the phone gets it, then ask again."
    const val NEEDS_PLACE = "Which place? For example: \"weather in Pune\". (You can set a town for weather " +
        "in Control.)"

    private const val GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"
    private const val FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
    private const val WIKIPEDIA_SEARCH_URL = "https://en.wikipedia.org/w/rest.php/v1/search/page"
    private const val WIKIPEDIA_SUMMARY_URL = "https://en.wikipedia.org/api/rest_v1/page/summary/"
    private const val GOOGLE_SEARCH_URL = "https://news.google.com/rss/search"
    private const val GOOGLE_TOP_URL = "https://news.google.com/rss"
    private const val ARXIV_URL = "https://export.arxiv.org/api/query"
    private const val ATOM = "http://www.w3.org/2005/Atom"
    private const val JSON_TYPES = "application/json"
    private const val XML_TYPES = "application/rss+xml, application/atom+xml, application/xml, text/xml"
    /** The PC's NEWS_EDITION, "IN:en": India, in English. */
    private const val NEWS_COUNTRY = "IN"
    private const val NEWS_LANGUAGE = "en"

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    // ------------------------------------------------------------------ untrusted text

    /** Text from outside AURORA: shown to you and maybe given to the model as context, never obeyed. */
    object Untrusted {
        private val CONTROL = Regex("[\\x00-\\x08\\x0b-\\x1f\\x7f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
        private val SPACE = Regex("[ \\t\\x0c\\x0b]+")
        private val BLANK_LINES = Regex("\\n\\s*\\n+")
        private val WHITESPACE = Regex("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+")
        private val SENTENCE_END = Regex("[.!?](?=\\s|$)")

        /** Removes control and direction-override characters; tidies whitespace. */
        fun clean(text: String): String {
            var result = CONTROL.replace(text, "")
            result = SPACE.replace(result, " ")
            result = BLANK_LINES.replace(result, "\n\n")
            return result.trim()
        }

        /** [clean], then all on one line. */
        fun oneLine(text: String): String =
            clean(text).split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

        /** Cuts at the last sentence end before [max] characters (or at a word, with " …", if none). */
        fun shorten(text: String, max: Int): String {
            val cleaned = clean(text)
            if (cleaned.length <= max) return cleaned
            val cut = cleaned.substring(0, max)
            val end = SENTENCE_END.findAll(cut).lastOrNull()
            if (end != null && end.range.last + 1 > max / 2) return cut.substring(0, end.range.last + 1)
            val space = cut.lastIndexOf(' ')
            return (if (space >= 0) cut.substring(0, space) else cut) + " …"
        }
    }

    // ------------------------------------------------------------------ addresses and identity

    /** True only for an HTTPS address on one of [HOSTS] (default port, no user name in it). */
    fun allowed(url: String): Boolean {
        val uri = try { URI(url.trim()) } catch (error: URISyntaxException) { return false }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return host in HOSTS
    }

    /** Where a redirect's Location points, relative to the page that sent it; null if it isn't an address. */
    internal fun resolve(base: String, location: String): String? =
        try { URL(URL(base), location.trim()).toString() } catch (error: MalformedURLException) { null }

    /** How the phone introduces itself to Wikipedia and arXiv: with the contact set on your PC, if any. */
    internal fun researchAgent(version: String, contact: String): String {
        val details = headerSafe(contact).take(200)
        return "AURORA/${versionText(version)} (phone; personal research assistant" +
            (if (details.isNotEmpty()) "; $details" else "") + ")"
    }

    /** How the phone introduces itself to the weather and news services: no contact details. */
    internal fun plainAgent(version: String): String = "AURORA/${versionText(version)} (phone)"

    private fun versionText(version: String): String =
        headerSafe(version).replace(" ", "").take(40).ifEmpty { "unknown" }

    /** One line of printable ASCII, safe in a request header. */
    private fun headerSafe(text: String): String =
        Untrusted.oneLine(text).filter { it.code in 0x20..0x7e }.trim()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun address(base: String, vararg params: Pair<String, String>): String =
        if (params.isEmpty()) base
        else base + "?" + params.joinToString("&") { (key, value) -> encode(key) + "=" + encode(value) }

    private fun decimal(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    internal fun geocodeUrl(place: String): String =
        address(GEOCODING_URL, "name" to place, "count" to "1", "language" to "en", "format" to "json")

    internal fun forecastUrl(latitude: Double, longitude: Double): String =
        address(FORECAST_URL,
            "latitude" to decimal(latitude),
            "longitude" to decimal(longitude),
            "current" to "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m",
            "daily" to "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
            "timezone" to "auto",
            "forecast_days" to "7")

    internal fun wikiSearchUrl(topic: String): String = address(WIKIPEDIA_SEARCH_URL, "q" to topic, "limit" to "3")

    internal fun wikiSummaryUrl(key: String): String = WIKIPEDIA_SUMMARY_URL + encode(key)

    /** Google News's top stories ("" terms) or a search, in the PC's edition (India, English). */
    internal fun newsUrl(terms: String): String {
        val edition = arrayOf("hl" to "$NEWS_LANGUAGE-$NEWS_COUNTRY", "gl" to NEWS_COUNTRY,
                              "ceid" to "$NEWS_COUNTRY:$NEWS_LANGUAGE")
        return if (terms.isBlank()) address(GOOGLE_TOP_URL, *edition)
        else address(GOOGLE_SEARCH_URL, "q" to terms, *edition)
    }

    internal fun arxivUrl(topic: String, recent: Boolean): String =
        address(ARXIV_URL,
            "search_query" to arxivQuery(topic),
            "start" to "0",
            "max_results" to ARXIV_RESULTS.toString(),
            "sortBy" to (if (recent) "submittedDate" else "relevance"),
            "sortOrder" to "descending")

    // ------------------------------------------------------------------ fetching

    /** One service's name in the wording of its errors, and what it won't guess. */
    private class Service(val name: String, val reach: String, val guess: String) {
        fun fail(problem: String) = WebError("$problem $guess")
        fun unreadable() = fail("$name sent a response I couldn't read.")
        fun unexpected() = fail("$name sent data I didn't expect.")
    }

    private val WEATHER = Service("The weather service", "the weather service", "I won't guess the weather.")
    private val WIKIPEDIA = Service("Wikipedia", "Wikipedia", "I won't guess the answer.")
    private val NEWS = Service("Google News", "Google News", "I won't guess the news.")
    private val ARXIV = Service("arXiv", "arXiv", "I won't guess what the research says.")

    /**
     * The text at [url] (blocking). Redirects are followed here, never by the connection, so each new
     * address is checked against [HOSTS] first. Returns null for a 404 when [notFoundOk].
     */
    private fun get(url: String, service: Service, timeoutMs: Int, agent: String, accept: String,
                    notFoundOk: Boolean = false): String? {
        var current = url
        for (hop in 0..MAX_REDIRECTS) {
            if (!allowed(current)) throw service.fail("${service.name} tried to send me to a site I don't use, so I stopped.")
            val connection = open(current, service)
            var next: String?
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.setRequestProperty("User-Agent", agent)
                connection.setRequestProperty("Accept", accept)
                val status = connection.responseCode
                when {
                    status in REDIRECT_CODES -> {
                        val location = connection.getHeaderField("Location")
                        if (location.isNullOrBlank()) throw service.fail("${service.name} returned an error ($status).")
                        next = resolve(current, location)
                            ?: throw service.fail("${service.name} tried to send me to a site I don't use, so I stopped.")
                    }
                    status == 404 && notFoundOk -> return null
                    status !in 200..299 -> throw service.fail("${service.name} returned an error ($status).")
                    else -> return read(connection, service)
                }
            } catch (error: WebError) {
                throw error
            } catch (error: SocketTimeoutException) {
                throw service.fail("${service.name} took too long to respond.")
            } catch (error: IOException) {
                throw service.fail("I couldn't reach ${service.reach}.")
            } finally {
                connection.disconnect()
            }
            current = next ?: throw service.fail("I couldn't reach ${service.reach}.")
        }
        throw service.fail("${service.name} redirected me too many times.")
    }

    private fun open(url: String, service: Service): HttpsURLConnection {
        val connection = try {
            URL(url).openConnection()
        } catch (error: IOException) {
            throw service.fail("I couldn't reach ${service.reach}.")
        }
        return connection as? HttpsURLConnection ?: throw service.fail("I couldn't reach ${service.reach}.")
    }

    private fun read(connection: HttpsURLConnection, service: Service): String {
        val tooBig = "${service.name} sent more data than AURORA accepts."
        if (connection.contentLengthLong > MAX_BYTES) throw service.fail(tooBig)
        val out = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > MAX_BYTES) throw service.fail(tooBig)
                out.write(buffer, 0, count)
            }
        }
        return out.toString("UTF-8").removePrefix("﻿")
    }

    // ------------------------------------------------------------------ weather (Open-Meteo)

    /** WMO weather interpretation codes used by Open-Meteo (the PC's wording). */
    private val WEATHER_CODES = mapOf(
        0 to "clear sky", 1 to "mainly clear", 2 to "partly cloudy", 3 to "overcast",
        45 to "fog", 48 to "freezing fog",
        51 to "light drizzle", 53 to "drizzle", 55 to "heavy drizzle",
        56 to "freezing drizzle", 57 to "heavy freezing drizzle",
        61 to "light rain", 63 to "rain", 65 to "heavy rain",
        66 to "freezing rain", 67 to "heavy freezing rain",
        71 to "light snow", 73 to "snow", 75 to "heavy snow", 77 to "snow grains",
        80 to "light showers", 81 to "showers", 82 to "violent showers",
        85 to "snow showers", 86 to "heavy snow showers",
        95 to "thunderstorm", 96 to "thunderstorm with hail", 99 to "severe thunderstorm with hail")

    private val WEEK_DAY = DateTimeFormatter.ofPattern("EEE dd MMM", Locale.ENGLISH)

    /**
     * The weather in [place] ("now", "today", "tonight", "tomorrow", "this week", "this weekend" or
     * "next week"), ending "(Source: Open-Meteo)". Sends only the place name, then its coordinates.
     */
    fun weather(place: String, whenWord: String, version: String): String {
        val where = Untrusted.oneLine(place).take(100).trim()
        if (where.isEmpty()) return NEEDS_PLACE
        val agent = plainAgent(version)
        val found = get(geocodeUrl(where), WEATHER, WEATHER_TIMEOUT_MS, agent, JSON_TYPES)
            ?: throw WEATHER.unreadable()
        val result = firstPlace(found) ?: throw WEATHER.fail("I couldn't find a place called \"$where\".")
        val (latitude, longitude) = try {
            result.getDouble("latitude") to result.getDouble("longitude")
        } catch (error: Exception) {
            throw WEATHER.unexpected()
        }
        val forecast = get(forecastUrl(latitude, longitude), WEATHER, WEATHER_TIMEOUT_MS, agent, JSON_TYPES)
            ?: throw WEATHER.unreadable()
        return formatWeather(placeName(result), forecast, whenWord, LocalDate.now()) + "\n(Source: Open-Meteo)"
    }

    /** The geocoder's best match, or null if it found none. */
    internal fun firstPlace(geocodeJson: String): JSONObject? {
        val data = try { JSONObject(geocodeJson) } catch (error: Exception) { throw WEATHER.unreadable() }
        val results = data.optJSONArray("results") ?: return null
        return if (results.length() == 0) null else results.optJSONObject(0)
    }

    /** "Pune, Maharashtra, India": the place's name, region and country, each once. */
    fun placeName(geocodeResult: JSONObject): String {
        val parts = mutableListOf<String>()
        for (key in listOf("name", "admin1", "country")) {
            val part = Untrusted.oneLine(text(geocodeResult, key)).take(100)
            if (part.isNotEmpty() && part !in parts) parts += part
        }
        return parts.joinToString(", ")
    }

    /**
     * The PC's weather reply for [whenWord], without the source line. [today] finds today's row in the
     * forecast (the first row if it isn't there). Throws [WebError] for data it didn't expect.
     */
    fun formatWeather(place: String, forecastJson: String, whenWord: String, today: LocalDate): String {
        val name = Untrusted.oneLine(place)
        try {
            val data = JSONObject(forecastJson)
            val daily = data.getJSONObject("daily")
            val times = daily.getJSONArray("time")
            val dates = (0 until times.length()).map { LocalDate.parse(times.getString(it)) }
            val base = dates.indexOf(today).let { if (it < 0) 0 else it }
            return when (val word = whenWord.trim().lowercase(Locale.ROOT)) {
                "tomorrow" -> "$name, tomorrow: ${day(daily, base + 1)}."
                "this week", "next week", "this weekend" -> {
                    var days = (base until dates.size).toList()
                    if (word == "this weekend") {
                        days = days.filter { dates[it].dayOfWeek == DayOfWeek.SATURDAY || dates[it].dayOfWeek == DayOfWeek.SUNDAY }
                    }
                    if (days.isEmpty()) return "$name: the forecast doesn't reach that far yet."
                    "$name, $word:\n" + days.joinToString("\n") { "  ${WEEK_DAY.format(dates[it])}: ${day(daily, it)}" }
                }
                else -> {
                    val current = data.getJSONObject("current")
                    "$name, now: ${whole(current.getDouble("temperature_2m"))}°C " +
                        "(feels like ${whole(current.getDouble("apparent_temperature"))}°C), " +
                        "${describe(current, "weather_code")}, " +
                        "humidity ${plain(current.getDouble("relative_humidity_2m"))}%, " +
                        "wind ${whole(current.getDouble("wind_speed_10m"))} km/h.\n" +
                        "Today: ${day(daily, base)}."
                }
            }
        } catch (error: WebError) {
            throw error
        } catch (error: Exception) {
            throw WEATHER.unexpected()
        }
    }

    private fun day(daily: JSONObject, index: Int): String {
        val low = whole(daily.getJSONArray("temperature_2m_min").getDouble(index))
        val high = whole(daily.getJSONArray("temperature_2m_max").getDouble(index))
        val codes = daily.getJSONArray("weather_code")
        if (index >= codes.length()) throw IndexOutOfBoundsException()
        val code = if (codes.isNull(index)) "unknown conditions" else WEATHER_CODES[codes.getInt(index)] ?: "unknown conditions"
        var text = "${low}–${high}°C, $code"
        val rain = daily.optJSONArray("precipitation_probability_max")
        if (rain != null && index < rain.length() && !rain.isNull(index)) {
            text += ", ${plain(rain.getDouble(index))}% chance of rain"
        }
        return text
    }

    private fun describe(json: JSONObject, key: String): String =
        if (json.isNull(key)) "unknown conditions" else WEATHER_CODES[json.getInt(key)] ?: "unknown conditions"

    /** Rounded like Python's round() (halves to even), so the phone says what the PC would. */
    private fun whole(value: Double): String = Math.rint(value).toLong().toString()

    /** 65.0 as "65", 65.5 as "65.5". */
    private fun plain(value: Double): String =
        if (value == Math.rint(value) && abs(value) < 1e15) value.toLong().toString() else value.toString()

    /** A JSON string field, "" when missing or null (Android's org.json would say "null"). */
    private fun text(json: JSONObject, key: String): String =
        if (!json.has(key) || json.isNull(key)) "" else json.optString(key, "")

    // ------------------------------------------------------------------ Wikipedia

    private val QUESTION_WORDS = setOf(
        "who", "what", "when", "where", "why", "which", "how", "whose", "whom", "what's", "whats", "who's",
        "where's", "when's", "how's", "is", "are", "was", "were", "do", "does", "did", "the", "a", "an", "tell",
        "me", "about", "please", "explain", "can", "could", "would", "you", "i", "know", "define", "meaning", "mean")
    private val PUNCTUATION = Regex("[?!.,;:\"“”()]")

    /** What Wikipedia said about [topic]: "Title: summary\nSource: Wikipedia, "Title" (url)". */
    fun wikipedia(topic: String, contact: String, version: String): String {
        val subject = Untrusted.oneLine(topic).take(200).trim()
        if (subject.isEmpty()) return "What should I look up?"
        if (contact.isBlank()) return NEEDS_CONTACT
        val agent = researchAgent(version, contact)
        val pages = wikiPages(get(wikiSearchUrl(subject), WIKIPEDIA, TIMEOUT_MS, agent, JSON_TYPES, notFoundOk = true) ?: "{}")
        if (pages.isEmpty()) return "Wikipedia has no article matching \"$subject\"."
        val (key, title) = pages[0]
        val summary = get(wikiSummaryUrl(key), WIKIPEDIA, TIMEOUT_MS, agent, JSON_TYPES, notFoundOk = true) ?: "{}"
        return formatWikiSummary(summary, title, pages.filter { it.first != key }.map { it.second })
    }

    /**
     * Wikipedia's summary for a question, for the model to answer from: (cleaned extract, source line),
     * or null if there's no contact, no matching article, or Wikipedia can't be reached.
     */
    fun wikiContext(question: String, contact: String, version: String): Pair<String, String>? {
        if (contact.isBlank()) return null
        val terms = wikiTerms(question)
        if (terms.isEmpty()) return null
        return try {
            val agent = researchAgent(version, contact)
            val pages = wikiPages(get(wikiSearchUrl(terms), WIKIPEDIA, TIMEOUT_MS, agent, JSON_TYPES, notFoundOk = true) ?: "{}")
            val first = pages.firstOrNull() ?: return null
            val summary = wikiSummary(get(wikiSummaryUrl(first.first), WIKIPEDIA, TIMEOUT_MS, agent, JSON_TYPES,
                                          notFoundOk = true) ?: "{}", first.second)
            if (summary.disambiguation || summary.extract.isEmpty()) null else summary.extract to summary.source
        } catch (error: WebError) {
            null
        }
    }

    /** A question's search words: "why is the sky blue?" → "sky blue". */
    internal fun wikiTerms(question: String): String =
        PUNCTUATION.replace(Untrusted.oneLine(question), " ")
            .split(' ')
            .filter { it.isNotBlank() && it.lowercase(Locale.ROOT).replace('’', '\'').trim('\'') !in QUESTION_WORDS }
            .take(10)
            .joinToString(" ")

    /** Wikipedia's search answer as (key, title) pairs, best first. */
    internal fun wikiPages(searchJson: String): List<Pair<String, String>> {
        val data = try { JSONObject(searchJson) } catch (error: Exception) { throw WIKIPEDIA.unreadable() }
        val pages = data.optJSONArray("pages") ?: return emptyList()
        try {
            return (0 until pages.length()).map { index ->
                val page = pages.getJSONObject(index)
                val key = page.getString("key")
                if (key.isBlank()) throw IllegalStateException()
                key to Untrusted.oneLine(text(page, "title")).take(200)
            }
        } catch (error: Exception) {
            throw WIKIPEDIA.unexpected()
        }
    }

    internal class WikiSummary(val title: String, val extract: String, val url: String, val disambiguation: Boolean) {
        val source: String get() = "Source: Wikipedia, \"$title\"" + (if (url.isNotEmpty()) " ($url)" else "")
    }

    internal fun wikiSummary(summaryJson: String, fallbackTitle: String = ""): WikiSummary {
        val data = try { JSONObject(summaryJson) } catch (error: Exception) { throw WIKIPEDIA.unreadable() }
        val title = Untrusted.oneLine(text(data, "title")).take(200).ifEmpty { Untrusted.oneLine(fallbackTitle) }
        val extract = Untrusted.shorten(text(data, "extract"), WIKI_MAX_CHARS)
        val page = Untrusted.oneLine(
            data.optJSONObject("content_urls")?.optJSONObject("desktop")?.let { text(it, "page") } ?: "")
        val url = if (page.startsWith("https://") && !page.contains(' ')) page else ""
        return WikiSummary(title.ifEmpty { "that topic" }, extract, url, text(data, "type") == "disambiguation")
    }

    /**
     * The PC's Wikipedia reply from a page summary. [fallbackTitle] is the search's title (used when the
     * summary has none); [others] are the other matches, offered when the title can mean several things.
     */
    fun formatWikiSummary(summaryJson: String, fallbackTitle: String = "", others: List<String> = emptyList()): String {
        val summary = wikiSummary(summaryJson, fallbackTitle)
        if (summary.disambiguation) {
            val options = others.map { Untrusted.oneLine(it) }.filter { it.isNotEmpty() }
            val hint = if (options.isNotEmpty()) " For example: ${options.joinToString(", ")}." else ""
            return "\"${summary.title}\" can mean several things on Wikipedia. Could you be more specific?$hint"
        }
        if (summary.extract.isEmpty()) return "Wikipedia's article on ${summary.title} has no summary."
        return "${summary.title}: ${summary.extract}\n${summary.source}"
    }

    // ------------------------------------------------------------------ news (Google News RSS)

    /** One headline: publisher's own words, cleaned; [date] in this phone's time ("date not given" if none). */
    data class Headline(val title: String, val publisher: String, val date: String, val link: String)

    private val TAGS = Regex("<[^>]+>")
    private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’",
        "ldquo" to "“", "rdquo" to "”")
    private val NEWS_TIME = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH)

    /** Headlines about [terms] ("" for top stories), up to 8, each with publisher, date and link. */
    fun news(terms: String, version: String): String {
        val subject = Untrusted.oneLine(terms).take(200).trim()
        val feed = get(newsUrl(subject), NEWS, TIMEOUT_MS, plainAgent(version), XML_TYPES)
            ?: throw NEWS.unreadable()
        return formatNews(subject, parseNewsRss(feed))
    }

    /** The headlines in a Google News RSS feed, newest as Google orders them, at most [limit]. */
    fun parseNewsRss(xml: String, limit: Int = 8, zone: ZoneId = ZoneId.systemDefault()): List<Headline> {
        val document = parseXml(xml, NEWS)
        val items = document.getElementsByTagName("item")
        val headlines = mutableListOf<Headline>()
        for (index in 0 until items.length) {
            if (headlines.size >= limit) break
            val item = items.item(index) as? Element ?: continue
            val publisher = Untrusted.oneLine(childText(item, "source")).take(100)
            var title = publisherText(childText(item, "title"), 300)
            if (publisher.isNotEmpty() && title.endsWith(" - $publisher")) {
                title = title.substring(0, title.length - publisher.length - 3).trim()
            }
            val link = childText(item, "link").trim()
            if (title.isEmpty() || !link.startsWith("https://") || link.any { it.isWhitespace() }) continue
            headlines += Headline(title, publisher.ifEmpty { "unknown publisher" },
                                  rssDate(childText(item, "pubDate"), zone), link)
        }
        return headlines
    }

    /** The reply for [headlines], ending with the coverage line (what was searched, and what may be missing). */
    fun formatNews(terms: String, headlines: List<Headline>): String {
        val subject = Untrusted.oneLine(terms)
        val header = if (subject.isEmpty()) "News: top stories (India, in English)." else "News: $subject."
        val coverage = "Coverage: Searched: Google News (${headlines.size}), from your phone. Headlines only: " +
            "not checked against other publishers (your PC's News Centre does that). These are the reports " +
            "Google News returned, not every report published: paywalled, unindexed and region-restricted " +
            "sources may be missing. Links go through Google News to the publishers' own pages."
        if (headlines.isEmpty()) {
            return "$header\n\nI found no reports matching that in the sources searched. I won't fill the gap " +
                "with guesses.\n\n$coverage"
        }
        val body = headlines.mapIndexed { index, item ->
            "${index + 1}. ${item.title}\n   ${item.publisher} · ${item.date}\n   ${item.link} (via Google News)"
        }.joinToString("\n\n")
        return "$header\n\n$body\n\n$coverage"
    }

    /** Publisher text: tags removed, entities decoded, one line, shortened. */
    private fun publisherText(text: String, limit: Int): String =
        Untrusted.shorten(Untrusted.oneLine(unescape(unescape(TAGS.replace(text, " ")))), limit)

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val value = match.groupValues[1]
        val code = when {
            value.startsWith("#x") || value.startsWith("#X") -> value.substring(2).toIntOrNull(16)
            value.startsWith("#") -> value.substring(1).toIntOrNull()
            else -> null
        }
        when {
            code != null && code > 0 && Character.isValidCodePoint(code) -> String(Character.toChars(code))
            code != null -> match.value
            else -> NAMED[value] ?: match.value
        }
    }

    private fun rssDate(text: String, zone: ZoneId): String {
        val value = text.trim()
        if (value.isEmpty()) return "date not given"
        val instant = try {
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        } catch (error: DateTimeParseException) {
            try { OffsetDateTime.parse(value).toInstant() } catch (again: DateTimeParseException) { null }
        }
        return if (instant == null) "date not given" else NEWS_TIME.format(instant.atZone(zone))
    }

    // ------------------------------------------------------------------ papers (arXiv)

    private val STOPWORDS = setOf("a", "an", "the", "of", "on", "in", "about", "and", "or", "for", "to",
        "with", "into", "from", "by", "at", "is", "are", "recent", "latest", "new")
    private val WORD = Regex("[\\p{L}\\p{N}_-]+")

    /** arXiv papers on [topic]: the 5 most relevant, or the 5 newest when [recent]. */
    fun papers(topic: String, recent: Boolean, contact: String, version: String): String {
        val subject = Untrusted.oneLine(topic).take(200).trim()
        if (arxivQuery(subject).isEmpty()) return "What topic should I find papers on?"
        val feed = get(arxivUrl(subject, recent), ARXIV, TIMEOUT_MS, researchAgent(version, contact), XML_TYPES)
            ?: throw ARXIV.unreadable()
        return formatPapers(feed, subject, recent)
    }

    /** The PC's search: "recent papers on graph neural networks" → "all:graph AND all:neural AND all:networks". */
    internal fun arxivQuery(topic: String): String =
        WORD.findAll(topic.lowercase(Locale.ROOT)).map { it.value }.filter { it !in STOPWORDS }.take(8)
            .joinToString(" AND ") { "all:$it" }

    /** The PC's arXiv reply from an Atom feed. Throws [WebError] if the feed can't be read. */
    fun formatPapers(atomXml: String, topic: String, recent: Boolean): String {
        val subject = Untrusted.oneLine(topic)
        val entries = parseXml(atomXml, ARXIV).getElementsByTagNameNS(ATOM, "entry")
        val lines = mutableListOf<String>()
        for (index in 0 until entries.length) {
            if (lines.size >= ARXIV_RESULTS) break
            val entry = entries.item(index) as? Element ?: continue
            val title = Untrusted.shorten(Untrusted.oneLine(childText(entry, "title", ATOM)), 300)
            val link = Untrusted.oneLine(childText(entry, "id", ATOM))
            if (title.isEmpty() || !link.startsWith("http") || link.contains(' ')) continue
            val authors = children(entry, "author", ATOM)
                .map { Untrusted.oneLine(childText(it, "name", ATOM)).take(100) }
                .filter { it.isNotEmpty() }
            val names = authors.take(3).joinToString(", ") + (if (authors.size > 3) " et al." else "")
            val published = Untrusted.oneLine(childText(entry, "published", ATOM)).take(10)
            lines += "${lines.size + 1}. $title ($published)\n   $names\n   $link"
        }
        if (lines.isEmpty()) return "I found no arXiv papers matching \"$subject\"."
        val order = if (recent) "Newest" else "Most relevant"
        return "$order arXiv papers on $subject:\n" + lines.joinToString("\n") +
            "\nSource: arXiv. These are preprints; not all have been peer-reviewed."
    }

    // ------------------------------------------------------------------ XML

    private val DECLARATIONS = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)

    /**
     * A feed as a DOM, with DTDs and external entities refused: a document that declares any is not read
     * at all, and the parser is told not to load or expand them either (where it supports being told).
     */
    private fun parseXml(xml: String, service: Service): Document {
        if (DECLARATIONS.containsMatchIn(xml)) throw service.unreadable()
        try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.setNamespaceAware(true)
            factory.setValidating(false)
            factory.setExpandEntityReferences(false)
            for ((feature, on) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
                javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING to true)) {
                try { factory.setFeature(feature, on) } catch (error: Exception) { /* Android's parser has fewer switches */ }
            }
            try { factory.setXIncludeAware(false) } catch (error: Exception) { /* not supported everywhere */ }
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.setErrorHandler(object : ErrorHandler {
                override fun warning(exception: SAXParseException) {}
                override fun error(exception: SAXParseException) {}
                override fun fatalError(exception: SAXParseException) { throw exception }
            })
            return builder.parse(InputSource(StringReader(xml)))
        } catch (error: Exception) {
            throw service.unreadable()
        }
    }

    private fun children(parent: Element, name: String, namespace: String? = null): List<Element> {
        val found = mutableListOf<Element>()
        val nodes = parent.childNodes
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node is Element && (node.localName ?: node.nodeName) == name &&
                (namespace == null || node.namespaceURI == namespace)) found += node
        }
        return found
    }

    private fun childText(parent: Element, name: String, namespace: String? = null): String =
        children(parent, name, namespace).firstOrNull()?.textContent ?: ""
}
