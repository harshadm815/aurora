package app.aurora.companion

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * AURORA on the phone: pairing over USB, then Home · Chat · Call · Memory · Control.
 * Chat is typed conversation; Call (its own screen, CallActivity) is spoken conversation.
 */
class MainActivity : Activity(), Live.Listener {
    companion object {
        const val OPEN = "open"                        // "email_report": open it (from its notification)
        private const val PICK_FILE = 7
        private const val TAKE_PHOTO = 9
        private const val PICK_PHOTO = 10
        private const val MIC_FOR_CALL = 4
        private const val SCREENING = 5
        private const val HEALTH_STEPS = 6
        private const val PICK_FAMILY = 8
        private const val CONTACTS = 11                    // "call Mum" / "text Rahul …": find the number
        private const val SMS = 12                         // sending a text you confirmed
        private const val UNLOCK_SECURE = 13               // the screen-lock check before the secure copy is shown
        private const val QUEUED = "⏳ Kept on this phone. AURORA gets it as soon as your PC is back, and the reply comes as a notification."
        private const val MAYBE_DONE = "⏳ Your PC may already have this: the connection dropped before its answer " +
            "came. So I haven't done it on the phone: it goes to your PC as soon as it's back, and it's done only once."
        private const val NEEDS_PC = "⏳ That needs your PC, so it's kept on this phone and goes to AURORA as soon as your PC is back."
        private const val OFFLINE_TAG = "\n\n· offline, on your phone"
        private const val PHONE_TAG = "\n\n· on your phone"
    }

    private lateinit var aurora: Aurora
    private lateinit var kit: Kit
    private val p get() = kit.p
    private val work = Executors.newSingleThreadExecutor()

    private lateinit var pageTitle: TextView
    private lateinit var routePill: TextView
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private var tab = "home"

    // Chat
    private val talk = mutableListOf<Pair<String, String>>()       // the conversation, for the phone's own model
    private var chatList: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var chatLoaded = false
    private var chatInput: EditText? = null
    private var waitingAsk: Waiting? = null                         // a call or text waiting for the contacts permission
    private var waitingText: Waiting? = null                        // a text you confirmed, waiting for the SMS permission

    /** A message on the phone waiting for a permission: what you wrote, what it asks, its reply bubble. */
    private class Waiting(val message: String, val ask: Ask, val answer: LinearLayout, val tag: String,
                          val confirm: Confirm? = null)

    // Memory
    private var secureShown = false                                 // the secure copy, after the screen-lock check
    private var memories: JSONArray? = null
    private var memoriesAt = ""
    private var memoryQuery = ""
    private var memoryCategory = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        aurora = Aurora.get(this)
        LinkService.channels(this)
        Calls.register(this)
        tab = savedInstanceState?.getString("tab") ?: "home"
        if (intent?.getStringExtra(OPEN) == "calls") tab = "control"
        setUp()
        if (intent?.getStringExtra(OPEN) == "email_report") showEmailReport()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(OPEN) == "email_report") showEmailReport()
        if (intent.getStringExtra(OPEN) == "calls") { tab = "control"; show() }
    }

    /** The end-of-day email report, made on the PC (only if this phone is allowed to see it). */
    private fun showEmailReport() {
        load("/api/email/report", timeoutMs = 20_000, failed = { message ->
            AlertDialog.Builder(this).setTitle("Email report").setMessage(message).setPositiveButton("OK", null).show()
        }) { data ->
            val report = data.optJSONObject("report")
            val text = report?.optString("text") ?: "No email report yet. It's made at the time set in AURORA's " +
                "Settings → Gmail on the PC."
            AlertDialog.Builder(this)
                .setTitle("Email report")
                .setView(ScrollView(this).apply {
                    setPadding(kit.px(20), kit.px(8), kit.px(20), kit.px(8))
                    addView(kit.text(text, Ui.SMALL, p.text).apply { setTextIsSelectable(true) })
                })
                .setPositiveButton("Close", null)
                .show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab)
    }

    /** Builds the frame (top bar, page, bottom bar) in the current theme. */
    private fun setUp() {
        kit = Kit(this)
        window.decorView.setBackgroundColor(p.background)
        window.statusBarColor = p.background
        window.navigationBarColor = p.surface
        if (Build.VERSION.SDK_INT >= 26) {
            window.decorView.systemUiVisibility = if (p.dark) 0
                else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        pageTitle = kit.text("", Ui.TITLE, p.text, Ui.medium)
        routePill = kit.pill("…", p.muted)
        val top = kit.row(kit.weight(pageTitle), routePill).apply { setPadding(kit.px(20), kit.px(14), kit.px(16), kit.px(6)) }
        content = FrameLayout(this)
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.surface)
            setPadding(kit.px(6), kit.px(6), kit.px(6), kit.px(6))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(View(this@MainActivity).apply { setBackgroundColor(p.line) }, LinearLayout.LayoutParams(-1, kit.px(1)))
            addView(nav, LinearLayout.LayoutParams(-1, -2))
        })
        chatList = null
        chatLoaded = false
        show()
    }

    override fun onResume() {
        super.onResume()
        Live.visible = true
        Live.add(this)
        if (aurora.paired) {
            refreshRoute()
            LinkService.start(this)
            kotlin.concurrent.thread(name = "aurora-sync") {     // its own thread: sending can take a while
                val sent = Sync.run(this)
                val problem = Sync.problem
                Sync.problem = null
                ui {
                    if (problem != null) AlertDialog.Builder(this).setTitle("Something done offline wasn't accepted")
                        .setMessage(problem).setPositiveButton("OK", null).show()
                    else if (sent > 0) Toast.makeText(this, "Sent $sent thing(s) you did offline.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onPause() {
        Live.visible = false
        Live.remove(this)
        hideSecure()
        super.onPause()
    }

    override fun onStop() {
        hideSecure()
        Skills.secureClosed()                     // leaving AURORA closes the secure copy to the model too
        super.onStop()
    }

    /**
     * Takes the secure copy off the screen as soon as you leave (Home, another app, the screen turning off):
     * it asks for the screen lock again next time. The screen-lock check itself pauses this screen too; its
     * answer (onActivityResult) shows the copy again before the screen comes back.
     */
    private fun hideSecure() {
        if (!secureShown) return
        secureShown = false
        if (tab == "memory" && aurora.paired) show()
        guardScreen()
    }

    /** While the secure copy is on screen, Android keeps it out of screenshots and the Recents preview. */
    private fun guardScreen() {
        if (secureShown && tab == "memory") window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onDestroy() {
        work.shutdownNow()
        super.onDestroy()
    }

    override fun onEvent(event: JSONObject) {
        ui {
            when {
                event.optString("kind") == "message" && event.optString("source") == "pc" && tab == "chat" && chatLoaded -> {
                    bubble("user", "🖥 " + event.optString("text"))
                    bubble("assistant", event.optString("reply"))
                }
                event.optString("kind") == "queued_reply" && tab == "chat" && chatLoaded -> {
                    bubble("user", event.optString("text"))
                    bubble("assistant", event.optString("reply"))
                }
                tab == "home" && event.optString("kind") != "message" -> show()
            }
        }
    }

    override fun onRoute(base: String?) = ui { showRoute(base) }

    private fun showRoute(base: String?) {
        if (!aurora.paired) { routePill.text = "●  Not paired"; tint(routePill, p.muted); return }
        routePill.text = "●  " + Protocol.routeName(base)
        tint(routePill, if (base == null) p.warn else p.ok)
    }

    private fun tint(pill: TextView, color: Int) {
        pill.setTextColor(color)
        pill.background = kit.shape(Ui.withAlpha(color, 0.12f), 14f, Ui.withAlpha(color, 0.35f))
    }

    private fun background(task: () -> Unit) = work.execute {
        try { task() } catch (error: Exception) { /* each task reports its own problems */ }
    }

    private fun ui(task: () -> Unit) = runOnUiThread { if (alive()) task() }

    /**
     * True while this screen can still show things: not finishing and not destroyed (turning the phone or
     * switching dark mode destroys it without finishing it; a dialog shown then would crash the app).
     */
    private fun alive() = !isFinishing && !isDestroyed

    private fun refreshRoute() = background {
        val route = try { aurora.get("/api/status"); aurora.route } catch (error: IOException) { null }
        ui { showRoute(route); if (!aurora.paired) show() }
    }

    /** Fetches [path] in the background; [render] gets the JSON, [failed] a message. */
    private fun load(path: String, timeoutMs: Int = 30_000, failed: (String) -> Unit, render: (JSONObject) -> Unit) =
        background {
            val result = try { aurora.get(path, timeoutMs = timeoutMs) } catch (error: IOException) { null }
            ui {
                showRoute(aurora.route)
                when {
                    !aurora.paired -> show()
                    result == null -> failed("Can't reach your PC. Plug in the cable, be on your home Wi-Fi, or switch " +
                        "on Tailscale, with AURORA open on the PC.")
                    !result.ok -> failed(result.error)
                    else -> render(result.json)
                }
            }
        }

    // ------------------------------------------------------------------ frame

    private fun show() {
        content.removeAllViews()
        nav.removeAllViews()
        if (!aurora.paired) {
            pageTitle.text = "AURORA"
            showRoute(null)
            nav.visibility = View.GONE
            content.addView(pairScreen())
            return
        }
        nav.visibility = View.VISIBLE
        if (tab != "memory") secureShown = false
        for ((key, symbol, label) in listOf(Triple("home", "⌂", "Home"), Triple("chat", "\u2709\uFE0E", "Chat"),
            Triple("call", "✆", "Call"), Triple("memory", "◈", "Memory"), Triple("control", "⚙", "Control"))) {
            nav.addView(navItem(key, symbol, label), LinearLayout.LayoutParams(0, -2, 1f))
        }
        pageTitle.text = mapOf("home" to "AURORA", "chat" to "Chat", "memory" to "Memory", "control" to "Control")[tab]
        content.addView(when (tab) {
            "chat" -> chatScreen()
            "memory" -> memoryScreen()
            "control" -> controlScreen()
            else -> homeScreen()
        })
        guardScreen()
    }

    private fun navItem(key: String, symbol: String, label: String): View {
        val selected = key == tab
        if (key == "call") {
            // The call button stands out: a filled circle in the middle.
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(kit.round(symbol, "Call AURORA", 52, p.accent, p.onAccent) { callAurora() })
                addView(kit.text(label, Ui.CAPTION, p.accent, Ui.medium).apply { gravity = Gravity.CENTER })
            }
        }
        val color = if (selected) p.accent else p.muted
        val item = kit.column(
            kit.text(symbol, 20f, color).apply { gravity = Gravity.CENTER },
            kit.text(label, Ui.CAPTION, color, if (selected) Ui.medium else Ui.regular).apply { gravity = Gravity.CENTER },
            gap = 0,
        ).apply {
            setPadding(0, kit.px(6), 0, kit.px(6))
            contentDescription = label
        }
        kit.tappable(item, 14f) { if (tab != key) { tab = key; show() } }
        return item
    }

    private fun callAurora() {
        if (!aurora.paired) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MIC_FOR_CALL)
            return
        }
        // Is AURORA open on the PC? If it's closed, the phone helper can start it first. If the PC can't be
        // reached at all, AURORA answers on the phone itself (offline), without Android's call service.
        startAurora(forCall = true, then = {
            Calls.startDirect(this)?.let { problem -> AlertDialog.Builder(this).setMessage(problem).setPositiveButton("OK", null).show() }
        })
    }

    @Volatile private var starting = false

    /**
     * Makes sure AURORA is running on the PC, starting it through the phone helper if it's closed (the
     * PC's Phone page: "Let my phone start AURORA"), then runs [then] on the screen's thread.
     */
    private fun startAurora(forCall: Boolean = false, then: () -> Unit) {
        if (starting) return
        starting = true
        val status = kit.text("Checking your PC…", Ui.BODY, p.text)
        val dialog = AlertDialog.Builder(this)
            .setView(FrameLayout(this).apply { setPadding(kit.px(24), kit.px(20), kit.px(24), kit.px(8)); addView(status) })
            .setNegativeButton("Cancel") { _, _ -> starting = false }
            .setCancelable(false)
            .create()
        val shown = Runnable { if (starting && alive()) dialog.show() }
        content.postDelayed(shown, 600)                  // only if it takes a moment
        fun finish(problem: String?) = ui {
            content.removeCallbacks(shown)
            if (dialog.isShowing) dialog.dismiss()
            val wanted = starting
            starting = false
            if (problem != null) AlertDialog.Builder(this).setMessage(problem).setPositiveButton("OK", null).show()
            else if (wanted) then()
        }
        background {
            try {
                var state = aurora.get("/api/status").json.optString("state")
                if (state == "running") { finish(null); return@background }
                if (state == "closed" || state == "paused") {
                    ui { status.text = if (state == "paused") "AURORA is paused. Starting it…"
                                       else "AURORA is closed on your PC. Starting it…" }
                    val reply = aurora.post("/api/control", JSONObject().put("action", "start"))
                    if (!reply.ok) { finish(reply.error); return@background }
                } else {
                    ui { status.text = "AURORA is starting on your PC…" }
                }
                val deadline = System.currentTimeMillis() + 120_000
                while (starting && System.currentTimeMillis() < deadline) {
                    Thread.sleep(2500)
                    state = try { aurora.get("/api/status", timeoutMs = 5000).json.optString("state") } catch (e: IOException) { "" }
                    if (state == "running") { finish(null); return@background }
                    ui { status.text = "Starting AURORA on your PC… (about half a minute)" }
                }
                finish(if (starting) "AURORA didn't start in time. Look at the PC, or try again." else null)
            } catch (error: IOException) {
                // No PC at all: the call can still happen with AURORA on the phone (offline plan C).
                if (forCall && LocalCall.possible(this)) ui {
                    starting = false
                    content.removeCallbacks(shown)
                    if (dialog.isShowing) dialog.dismiss()
                    Calls.startDirect(this)?.let { problem ->
                        AlertDialog.Builder(this).setMessage(problem).setPositiveButton("OK", null).show()
                    }
                }
                else finish("Can't reach your PC. If AURORA is closed there, switch on \"Let my phone start AURORA\" on " +
                    "the PC's Phone page (the PC must be on, not asleep).")
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (!alive()) return                                  // a destroyed screen: its waiting ask is gone too
        if (code == CONTACTS) {
            val waiting = waitingAsk ?: return
            waitingAsk = null
            if (PhoneTools.contactsAllowed(this)) onPhone(waiting.message, waiting.ask, waiting.answer, waiting.tag)
            else {
                fill(waiting.answer, "I can't call or text someone by name without your contacts." + waiting.tag, p.warn)
                AlertDialog.Builder(this).setMessage("AURORA looks up a number in your contacts only when you ask it " +
                    "to call or text someone, and only on this phone. If Android no longer asks, allow Contacts in " +
                    "Settings → Apps → AURORA → Permissions.").setPositiveButton("OK", null).show()
            }
            return
        }
        if (code == SMS) {
            val waiting = waitingText ?: return
            waitingText = null
            val confirm = waiting.confirm ?: return
            if (PhoneTools.smsAllowed(this)) finishConfirm(waiting.message, confirm, waiting.answer, waiting.tag)
            else AlertDialog.Builder(this).setMessage("Without permission to send texts, AURORA opens your messages " +
                "app with the text ready, and you press send. To let AURORA send texts you've confirmed, allow SMS " +
                "in Settings → Apps → AURORA → Permissions.")
                .setPositiveButton("OK") { _, _ -> finishConfirm(waiting.message, confirm, waiting.answer, waiting.tag) }
                .setCancelable(false)
                .show()
            return
        }
        if (code == HEALTH_STEPS) {
            if (Health.stepsAllowed(this)) Health.setOn(this, true)
            else AlertDialog.Builder(this).setMessage("Step counting needs Android's \"Physical activity\" " +
                "permission. If Android no longer asks, allow it in Settings → Apps → AURORA → Permissions.")
                .setPositiveButton("OK", null).show()
            if (tab == "control") show()
            return
        }
        if (code == SCREENING) {
            val allowed = Screening.permitted(this)
            Screening.setOn(this, allowed)
            if (!allowed) AlertDialog.Builder(this).setMessage("Call screening stays off: it needs all five " +
                "permissions (phone state, call log for the caller's number, contacts, sending and receiving SMS). " +
                "If Android no longer asks, allow them in Settings → Apps → AURORA → Permissions.")
                .setPositiveButton("OK", null).show()
            if (tab == "control") show()
            return
        }
        if (code != MIC_FOR_CALL) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) callAurora()
        else AlertDialog.Builder(this).setMessage("AURORA needs the microphone for calls. The microphone is on only " +
            "during a call, and nothing is recorded.").setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------------ pairing

    private fun pairScreen(): View {
        val status = kit.note("")
        val code = kit.input("Code from the PC").apply {
            textSize = 24f
            letterSpacing = 0.2f
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(9))
        }
        val name = kit.input("Name of this phone").apply {
            setText(Build.MODEL ?: "Phone")
            filters = arrayOf(InputFilter.LengthFilter(40))
        }
        lateinit var pair: TextView
        pair = kit.primary("Pair with my PC") {
            pair.isEnabled = false
            status.setTextColor(p.muted)
            status.text = "Pairing…"
            val typed = code.text.toString()
            val label = name.text.toString().ifBlank { "Phone" }
            background {
                val problem = try { aurora.pair(typed, label); null } catch (error: IOException) {
                    error.message ?: "Couldn't pair."
                } catch (error: Exception) {
                    "Couldn't make the phone's key: ${error.message}"
                }
                ui {
                    pair.isEnabled = true
                    if (problem == null) {
                        tab = "home"; show(); refreshRoute()
                        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                        LinkService.start(this)
                    } else {
                        status.setTextColor(p.warn)
                        status.text = if (problem.startsWith("Can't reach"))
                            "Can't reach AURORA over the cable. Plug the phone in, keep USB debugging on, and switch " +
                                "it on on the PC's Phone page." else problem
                    }
                }
            }
        }
        val core = CoreView(this, p).apply { state = CoreState.CONNECTING }
        return kit.page(
            FrameLayout(this).apply { addView(core, FrameLayout.LayoutParams(kit.px(150), kit.px(150), Gravity.CENTER)) },
            kit.text("Pair this phone with your PC", Ui.TITLE, p.text, Ui.medium),
            kit.text("1. Plug the phone into the PC with the USB cable.\n" +
                "2. On the PC: AURORA → 📱 Phone → Pair my phone…\n" +
                "3. Type the code it shows here.", Ui.BODY, p.muted),
            code, name, pair, status,
            kit.note("Pairing works only over the cable, and only one phone can be paired. This phone makes a key in " +
                "its secure hardware that never leaves it; AURORA accepts only requests signed with it."),
        )
    }

    // ------------------------------------------------------------------ Home

    private fun homeScreen(): View {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val core = CoreView(this, p).apply { state = if (aurora.route == null) CoreState.CONNECTING else CoreState.IDLE }
        val model = kit.note("Checking your PC…")
        val coming = kit.column(kit.note("Loading…"), gap = 6)
        val recent = kit.column(gap = 6)
        val events = Live.recent().filter { it.optString("kind") != "message" || it.optString("source") == "pc" }.take(4)
        if (events.isEmpty()) recent.addView(kit.note("Nothing new since you opened the app."))
        for (event in events) recent.addView(kit.text("·  " + Format.event(event.optString("kind"), event.optString("text"),
            event.optString("reply"), event.optString("source"), event.optString("name")), Ui.SMALL, p.text).apply { maxLines = 2 })

        val startRow = kit.column(gap = 0)
        load("/api/status", failed = { message ->
            core.state = CoreState.DISCONNECTED; model.setTextColor(p.warn); model.text = message
        }) { data ->
            if (data.optString("state") == "closed") {
                core.state = CoreState.DISCONNECTED
                model.text = "AURORA is closed on your PC."
                startRow.addView(kit.secondary("▷  Start AURORA on the PC", p.accent) { startAurora { show() } })
            } else {
                core.state = CoreState.IDLE
                model.text = "AURORA is ${data.optString("ai", "ready")} · model ${data.optString("model")}"
            }
        }
        fun showReminders(reminders: JSONArray, offline: Boolean) {
            coming.removeAllViews()
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            // The PC's reminders and the ones made on this phone that the PC doesn't have yet.
            val upcoming = ((0 until reminders.length()).map { reminders.getJSONObject(it) } + Alarms.local(this))
                .filter { (Alarms.dueAt(it.optString("due")) ?: 0L) + Alarms.GRACE_MS > System.currentTimeMillis() }
                .distinctBy { it.optString("due") + "|" + it.optString("text") }
                .sortedBy { Alarms.dueAt(it.optString("due")) ?: 0L }
            if (offline) coming.addView(kit.note("From this phone's copy: they ring here even while your PC is off."))
            if (upcoming.isEmpty()) coming.addView(kit.note("No reminders waiting."))
            for (r in upcoming.take(4)) {
                coming.addView(kit.row(
                    kit.text(Format.due(r.optString("due"), today), Ui.SMALL, p.accent, Ui.medium).apply { minWidth = kit.px(52) },
                    kit.weight(kit.text(r.optString("text"), Ui.BODY)),
                    gap = 10,
                ))
            }
        }
        load("/api/today", failed = { showReminders(Offline.reminders(this), offline = true) }) { data ->
            val reminders = data.optJSONArray("reminders") ?: JSONArray()
            background { Sync.remember(this, reminders) }
            showReminders(reminders, offline = false)
        }

        val quick = kit.row(
            kit.weight(quickTile("\u2709\uFE0E", "Message") { tab = "chat"; show() }),
            kit.weight(quickTile("⇪", "Send file") { pickFile() }),
            kit.weight(quickTile("◈", "Memory") { tab = "memory"; show() }),
            kit.weight(quickTile("◉", "Look") { startLook() }),
            kit.weight(quickTile("☑", "To-do") { showTodos() }),
            gap = 8,
        )
        return kit.page(
            FrameLayout(this).apply { addView(core, FrameLayout.LayoutParams(kit.px(170), kit.px(170), Gravity.CENTER)) },
            kit.column(
                kit.text(Format.greeting(hour), Ui.DISPLAY, p.text, Ui.light).apply { gravity = Gravity.CENTER },
                model.apply { gravity = Gravity.CENTER },
                gap = 2,
            ),
            startRow,
            kit.primary("✆   Call AURORA") { callAurora() },
            kit.card(kit.overline("Coming up"), coming),
            emailCard(),
            healthCard(),
            quick,
            kit.card(kit.overline("Recent"), recent),
        )
    }

    /** Home's email report card: shown only when the PC lets this phone see the report. */
    private fun emailCard(): View {
        val headline = kit.note("Loading…")
        val card = kit.card(kit.overline("Email report"), headline,
            kit.secondary("Read", p.accent) { showEmailReport() }).apply { visibility = View.GONE }
        load("/api/email/report", timeoutMs = 20_000, failed = { card.visibility = View.GONE }) { data ->
            val report = data.optJSONObject("report")
            card.visibility = View.VISIBLE
            headline.text = if (report == null) "None yet: it's made at the time set in Settings → Gmail on the PC."
                            else "${report.optString("day")}: ${report.optString("headline")}"
        }
        return card
    }

    /** Home's health card: today's steps, last night's sleep, screen time (only while tracking is on). */
    private fun healthCard(): View {
        if (!Health.on(this)) return View(this).apply { visibility = View.GONE }
        background { Health.sample(this) }                      // fresh numbers next time the screen is shown
        val today = Health.recent(this, 1).first()
        val time = SimpleDateFormat("HH:mm", Locale.getDefault())
        val sleep = if (today.has("sleep_start"))
            HealthRules.duration(today.getLong("sleep_end") - today.getLong("sleep_start")) + "  (" +
                time.format(Date(today.getLong("sleep_start"))) + "–" + time.format(Date(today.getLong("sleep_end"))) + ")"
            else if (Health.usageAllowed(this)) "not worked out yet" else "needs Usage access (Control)"
        return kit.tappable(kit.card(
            kit.overline("Health today"),
            kit.row(kit.weight(kit.text("Steps", Ui.SMALL, p.muted)), kit.text("%,d".format(today.optLong("steps")), Ui.HEADING, p.text, Ui.medium)),
            kit.row(kit.weight(kit.text("Sleep (estimate)", Ui.SMALL, p.muted)), kit.text(sleep, Ui.SMALL, p.text)),
            kit.row(kit.weight(kit.text("Screen time", Ui.SMALL, p.muted)), kit.text(
                if (today.has("screen_minutes")) HealthRules.duration(today.getInt("screen_minutes") * HealthRules.MINUTE_MS)
                else "–", Ui.SMALL, p.text)),
        ), 16f) { showHealthWeek() }
    }

    private fun showHealthWeek() {
        val time = SimpleDateFormat("HH:mm", Locale.getDefault())
        val day = SimpleDateFormat("EEE d MMM", Locale.getDefault())
        val parse = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val lines = Health.recent(this, 7).joinToString("\n\n") { d ->
            val date = parse.parse(d.getString("date"))?.let { day.format(it) } ?: d.getString("date")
            val sleep = if (d.has("sleep_start")) "sleep ${HealthRules.duration(d.getLong("sleep_end") - d.getLong("sleep_start"))} " +
                "(${time.format(Date(d.getLong("sleep_start")))}–${time.format(Date(d.getLong("sleep_end")))})" else "sleep –"
            val screen = if (d.has("screen_minutes")) "screen ${HealthRules.duration(d.getInt("screen_minutes") * HealthRules.MINUTE_MS)}"
                         else "screen –"
            "$date\n%,d steps · $sleep · $screen".format(d.optLong("steps"))
        }
        AlertDialog.Builder(this)
            .setTitle("The last 7 days")
            .setView(ScrollView(this).apply {
                setPadding(kit.px(20), kit.px(8), kit.px(20), kit.px(8))
                addView(kit.text(lines + "\n\nSleep is estimated from when the phone was left alone at night: " +
                    "not a medical measurement.", Ui.SMALL, p.text))
            })
            .setPositiveButton("Close", null)
            .show()
    }

    /** Control's health settings. */
    private fun healthSettingsCard(): View {
        val on = Health.on(this)
        val switch = Switch(this).apply {
            text = "Track steps, sleep and screen time"
            textSize = Ui.BODY
            setTextColor(p.text)
            isChecked = on
            setPadding(0, kit.px(8), 0, kit.px(8))
            setOnCheckedChangeListener { _, value ->
                when {
                    !value -> { Health.setOn(this@MainActivity, false); show() }
                    !Health.hasStepSensor(this@MainActivity) -> {
                        Health.setOn(this@MainActivity, true); show()
                        AlertDialog.Builder(this@MainActivity).setMessage("This phone has no step counter, so only " +
                            "sleep and screen time can be tracked.").setPositiveButton("OK", null).show()
                    }
                    Health.stepsAllowed(this@MainActivity) -> { Health.setOn(this@MainActivity, true); show() }
                    else -> requestPermissions(arrayOf(Health.STEP_PERMISSION!!), HEALTH_STEPS)
                }
            }
        }
        val card = kit.card(kit.overline("Health"), switch, kit.note(
            "Steps from the phone's step counter, and screen time and a sleep estimate from when the screen was " +
            "on and the phone unlocked (never which apps you use). Kept on this phone for 30 days. Estimates for " +
            "noticing habits, not medical measurements."))
        if (!on) return card
        if (!Health.usageAllowed(this)) {
            card.addView(kit.note("For sleep and screen time, allow AURORA in Android's \"Usage access\" list.", p.warn))
            card.addView(kit.secondary("Open Usage access") {
                try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                catch (error: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            })
        } else card.addView(kit.text("✓ Usage access allowed (sleep and screen time).", Ui.SMALL, p.ok))
        fun option(label: String, name: String, default: Boolean) = Switch(this).apply {
            text = label
            textSize = Ui.BODY
            setTextColor(p.text)
            isChecked = Health.option(this@MainActivity, name, default)
            setPadding(0, kit.px(8), 0, kit.px(8))
            setOnCheckedChangeListener { _, value -> Health.setOption(this@MainActivity, name, value) }
        }
        card.addView(option("Suggest a short walk after two still hours (9:00–21:00)", "nudge", false))
        card.addView(option("Share with AURORA on my PC (so Chat can answer)", "share", true))
        card.addView(kit.secondary("Delete the health data on this phone", p.danger) {
            AlertDialog.Builder(this).setMessage("Delete the steps, sleep and screen time kept on this phone? " +
                "What the PC already has stays there (\"forget my health data\" in Chat deletes it).")
                .setPositiveButton("Delete") { _, _ -> Health.clear(this); show() }
                .setNegativeButton("Cancel", null).show()
        })
        return card
    }

    /**
     * Home's ☑ To-do: your list (the PC's, kept on this phone), with ticks, add and delete. Changes are kept
     * here at once and go to the PC's list when they're connected (Todos.kt).
     */
    private fun showTodos() {
        val list = kit.column(gap = 2)
        val field = kit.input("Add a to-do").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(SyncRules.TODO_MAX_TEXT))
        }
        fun render() {
            list.removeAllViews()
            val items = Todos.items(this)
            if (items.isEmpty()) list.addView(kit.note("Nothing on your to-do list."))
            for (item in items) {
                val uid = item.optString("uid")
                val done = item.optBoolean("done")
                val box = CheckBox(this).apply {
                    text = item.optString("text") + if (item.optBoolean("pending")) "  ⏳" else ""
                    textSize = Ui.BODY
                    setTextColor(if (done) p.muted else p.text)
                    buttonTintList = ColorStateList.valueOf(p.accent)
                    isChecked = done
                    if (done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    setOnCheckedChangeListener { _, value -> Todos.setDone(this@MainActivity, uid, value); list.post { render() } }
                }
                list.addView(kit.row(kit.weight(box), kit.text("✕", Ui.HEADING, p.muted).apply {
                    contentDescription = "Delete ${item.optString("text")}"
                    setPadding(kit.px(12), kit.px(4), kit.px(4), kit.px(4))
                    setOnClickListener { Todos.delete(this@MainActivity, uid); render() }
                }))
            }
        }
        fun add() {
            val text = field.text.toString().trim()
            if (text.isEmpty()) return
            try { Todos.add(this, text); field.setText("") }
            catch (error: IllegalArgumentException) { Toast.makeText(this, error.message, Toast.LENGTH_SHORT).show() }
            render()
        }
        field.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { add(); true } else false }
        render()
        val dialog = AlertDialog.Builder(this)
            .setTitle("To-do")
            .setView(ScrollView(this).apply {
                setPadding(kit.px(20), kit.px(8), kit.px(20), kit.px(8))
                addView(kit.column(
                    kit.row(kit.weight(field), kit.secondary("Add", p.accent) { add() }),
                    list,
                    kit.note("The same list as on your PC: changes made here go there when they're connected " +
                        "(⏳ = waiting for your PC)."),
                    gap = 10,
                ))
            })
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (aurora.paired) kotlin.concurrent.thread(name = "aurora-sync") { Sync.run(this) } }
            .show()
        // The PC's latest list (and the changes made here sent to it), if it can be reached.
        if (aurora.paired) kotlin.concurrent.thread(name = "aurora-sync") {
            Sync.run(this)
            ui { if (dialog.isShowing) render() }
        }
    }

    private fun quickTile(symbol: String, label: String, onClick: () -> Unit): View {
        val tile = kit.column(
            kit.text(symbol, 22f, p.accent).apply { gravity = Gravity.CENTER },
            kit.text(label, Ui.SMALL, p.text, Ui.medium).apply { gravity = Gravity.CENTER },
            gap = 4,
        ).apply {
            background = kit.shape(p.surface, 16f, p.line)
            setPadding(0, kit.px(14), 0, kit.px(14))
            contentDescription = label
        }
        return kit.tappable(tile, 16f, onClick)
    }

    // ------------------------------------------------------------------ Chat

    private fun chatScreen(): View {
        val list = chatList ?: kit.column(gap = 0).apply { setPadding(kit.px(12), kit.px(4), kit.px(12), kit.px(12)) }
            .also { chatList = it }
        (list.parent as? android.view.ViewGroup)?.removeView(list)
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = true; isVerticalScrollBarEnabled = false }
        chatScroll = scroll
        val input = kit.input("Message AURORA").apply {
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        chatInput = input
        lateinit var send: TextView
        val sendNow = {
            val message = input.text.toString().trim()
            if (message.isNotEmpty() && send.isEnabled) { input.setText(""); sendChat(message, send) }
        }
        send = kit.round("➤", "Send", 48, p.accent, p.onAccent) { sendNow() }
        input.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEND) { sendNow(); true } else false }
        val attach = kit.round("＋", "Attach a file (it's saved on the PC)", 48) { pickFile() }
        val look = kit.round("◉", "Look: read text and see what's in a photo", 48) { startLook() }
        val bar = kit.row(attach, look, kit.weight(input), send, gap = 8).apply {
            setPadding(kit.px(10), kit.px(8), kit.px(10), kit.px(10))
        }
        val tools = kit.row(
            kit.weight(kit.note("Long-press a message to copy it.")),
            kit.secondary("Clear", p.muted) { confirmClear() },
        ).apply { setPadding(kit.px(14), 0, kit.px(14), 0) }
        if (!chatLoaded) loadHistory()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tools)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar)
        }
    }

    private fun bubble(role: String, message: String): LinearLayout {
        val mine = role == "user"
        val note = role == "note"
        val holder = kit.column(gap = 6).apply {
            setPadding(kit.px(14), kit.px(10), kit.px(14), kit.px(10))
            background = when {
                mine -> kit.shape(Ui.withAlpha(p.accent, 0.18f), 18f, Ui.withAlpha(p.accent, 0.35f))
                note -> kit.shape(android.graphics.Color.TRANSPARENT, 18f)
                else -> kit.shape(p.surface, 18f, p.line)
            }
        }
        fill(holder, message, if (note) p.muted else p.text)
        holder.setOnLongClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AURORA", holder.tag as? String ?: message))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            true
        }
        holder.tag = message
        chatList?.addView(holder, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            topMargin = kit.px(8)
            if (mine) leftMargin = kit.px(48) else rightMargin = kit.px(32)
        })
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
        return holder
    }

    /** Puts [message] into a bubble: text, with ``` code blocks in a monospaced box. */
    private fun fill(holder: LinearLayout, message: String, color: Int) {
        holder.removeAllViews()
        holder.tag = message
        for (part in Format.parts(message).ifEmpty { listOf(Format.Part(false, message)) }) {
            if (part.code) {
                holder.addView(HorizontalScrollView(this).apply {
                    addView(kit.text(part.text, Ui.SMALL, p.text, Ui.mono).apply {
                        setPadding(kit.px(10), kit.px(8), kit.px(10), kit.px(8))
                    })
                    background = kit.shape(p.background, 10f, p.line)
                })
            } else {
                holder.addView(kit.text(part.text, Ui.BODY, color))
            }
        }
    }

    private fun loadHistory() {
        chatLoaded = true
        load("/api/history", failed = { message ->
            chatList?.removeAllViews()
            bubble("note", "$message\n\nYou can still write: AURORA on this phone does what it can (reminders, notes, " +
                "to-dos, sums, your phone's tools, and the internet if you allowed it), and the rest waits for your PC.")
            for (waiting in Offline.queuedMessages(this)) bubble("user", "⏳ $waiting")
            chatLoaded = false
            if (LocalBrain.available(this)) kotlin.concurrent.thread(name = "aurora-warm") { LocalBrain.warm(this) }
        }) { data ->
            chatList?.removeAllViews()
            talk.clear()
            val messages = data.optJSONArray("messages")
            if (messages == null || messages.length() == 0) bubble("note", "Say hello to AURORA.")
            for (i in 0 until (messages?.length() ?: 0)) {
                val m = messages!!.getJSONObject(i)
                bubble(m.optString("role"), m.optString("text"))
                talk += m.optString("role") to m.optString("text")
            }
        }
    }

    /**
     * Sends a chat message. The phone's own tools (apps on this phone, calls, texts, torch, panels, battery,
     * the phone's volume and ringer, alarms, health) are done here at once, PC or not. Everything else goes to
     * the PC (an app this phone doesn't have too: "open notepad" may be the PC's). When the PC never got it,
     * the phone does what it can itself (Skills.kt), else its model answers, else it waits for the PC. When
     * the PC may have got it but its answer was lost, only a look-up is answered here: anything that changes
     * something waits for the PC under the same op, so it's done once.
     */
    private fun sendChat(message: String, send: TextView) {
        bubble("user", message)
        val answer = bubble("assistant", "AURORA is thinking…")
        val ask = try { Intents.parse(message, System.currentTimeMillis()) } catch (error: Exception) { null }
        if (ask != null && Intents.phoneOnly(ask) && ask !is Ask.OpenApp) { onPhone(message, ask, answer, PHONE_TAG); return }
        send.isEnabled = false
        send.alpha = 0.5f
        val op = Offline.newId()
        background {
            if (ask is Ask.OpenApp && PhoneTools.hasApp(this, ask.name)) {
                ui { send.isEnabled = true; send.alpha = 1f; onPhone(message, ask, answer, PHONE_TAG) }
                return@background
            }
            var reply: JSONObject? = null
            var problem: String? = null
            var done: Outcome? = null
            var away = false                                      // the PC never got the message
            var unsure = false                                    // it may have got it, but its answer was lost
            try {
                val r = aurora.post("/api/chat", JSONObject().put("text", message).put("op", op), timeoutMs = 300_000)
                when {
                    r.ok -> reply = r.json
                    r.status == 503 -> away = true                // AURORA is closed on the PC
                    else -> problem = r.error
                }
            } catch (error: NotConnected) {
                away = true                                       // no route reached the PC at all
            } catch (error: IOException) {
                unsure = true                                     // sent, then the link dropped or timed out
            }
            if (unsure) {
                // The PC may be doing it already. A look-up (sums, weather, your lists…) is answered here, not
                // copied to the PC's conversation (it may have it); anything else goes to the PC with the same
                // op, which it does only once.
                val online = Skills.internetAllowed(this)
                if (ask != null && SkillRules.readOnly(ask) && (online || !Intents.needsInternet(ask))) {
                    if (Intents.needsInternet(ask)) ui { fill(answer, "Looking it up on the internet (your PC didn't answer)…", p.muted) }
                    done = Skills.run(this, ask, online)?.copy(record = false)
                }
                if (done == null) {
                    Offline.enqueue(this, "chat", JSONObject().put("text", message), op)
                    problem = MAYBE_DONE
                }
            }
            if (away) {
                // The PC can't answer: the phone does it itself if it can (the internet only if you allowed
                // it), else its own model answers, unless it's something only the PC can do.
                val online = Skills.internetAllowed(this)
                if (ask != null && (online || !Intents.needsInternet(ask))) {
                    if (Intents.needsInternet(ask)) ui { fill(answer, "Looking it up on the internet (your PC is away)…", p.muted) }
                    done = Skills.run(this, ask, online)
                    // "volume up" alone may have meant the PC's: say it's this phone's that changed.
                    if (ask is Ask.Volume && !ask.phone) done = done?.let {
                        it.copy(reply = "Your PC is away, so I changed this phone's volume. " + it.reply)
                    }
                }
                if (done == null) {
                    if (LocalBrain.available(this) && !Format.needsPc(message)) {
                        problem = answerOffline(message, answer, ask)
                    } else {
                        Offline.enqueue(this, "chat", JSONObject().put("text", message), op)
                        problem = if (LocalBrain.available(this)) NEEDS_PC else QUEUED
                    }
                }
            }
            ui {
                send.isEnabled = true
                send.alpha = 1f
                showRoute(aurora.route)
                val outcome = done
                if (outcome != null) {
                    present(message, ask, outcome, answer, OFFLINE_TAG)
                } else if (reply != null) {
                    val text = reply!!.optString("reply")
                    val sources = reply!!.optString("sources", "")
                    fill(answer, text + if (sources.isNotBlank()) "\n\n$sources" else "", p.text)
                    talk += "user" to message
                    talk += "assistant" to text
                    chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
                } else if (problem != null) {
                    fill(answer, problem!!, if (problem == QUEUED || problem == NEEDS_PC || problem == MAYBE_DONE) p.muted else p.warn)
                    if (!aurora.paired) show()
                }
            }
        }
    }

    /**
     * Answers on the phone itself while the PC is away (LocalBrain): the reply appears as it's written,
     * and the exchange goes to the PC's conversation later (so AURORA there knows what was said).
     * The model is given what the phone knows that matches the message (your memories; the secure copy only
     * within 5 minutes of Memory's screen-lock check) and, only for a question Intents found for the internet
     * (Ask.WebQuestion, never one about you) when you allowed it, Wikipedia's summary of its topic, whose
     * source is shown under the answer. An answer made with the secure copy is shown this once: it isn't kept
     * in the conversation (a later answer can't repeat it) and isn't sent to the PC's. When the message
     * clearly matches the secure copy the model wasn't given, the answer says where to find it.
     * Returns a problem to show, or null when the bubble already shows the answer. Runs off the screen's thread.
     */
    private fun answerOffline(message: String, answer: LinearLayout, ask: Ask?): String? {
        val question = (ask as? Ask.WebQuestion)?.question?.takeIf { Skills.internetAllowed(this) }
        val web = question != null
        ui { fill(answer, if (web) "Looking it up (offline, on your phone)…" else "AURORA is thinking (offline, on your phone)…", p.muted) }
        val notes = try { Skills.notes(this, message, question) } catch (error: Exception) { Skills.Notes(emptyList(), "") }
        if (web) ui { fill(answer, "AURORA is thinking (offline, on your phone)…", p.muted) }
        val source = if (notes.source.isNotEmpty()) "\n\n" + notes.source else ""
        var shownAt = 0L
        val text = try {
            LocalBrain.reply(this, talk + ("user" to message), notes = notes.lines) { soFar ->
                val now = System.currentTimeMillis()
                if (soFar.isNotBlank() && now - shownAt > 150) {
                    shownAt = now
                    ui { fill(answer, soFar + OFFLINE_TAG, p.text); chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) } }
                }
            }
        } catch (error: Exception) {
            return "The phone's offline AURORA couldn't answer: ${error.message}"
        }
        if (text.isBlank()) return "The phone's offline AURORA had no answer. Try asking differently."
        if (!notes.secure) {
            talk += "user" to message
            talk += "assistant" to text
            record(message, text + source)
        }
        val hint = if (notes.hint) "\n\n" + Skills.SECURE_HINT else ""
        ui { fill(answer, text + source + hint + OFFLINE_TAG, p.text) }
        return null
    }

    /** Puts an exchange done on the phone into the queue for the PC's conversation. */
    private fun record(message: String, reply: String) {
        try { Offline.enqueue(this, "history_import", JSONObject().put("text", message).put("reply", reply)) }
        catch (error: Exception) { android.util.Log.w("AURORA.chat", "Queue: ${error.javaClass.simpleName}") }
    }

    /**
     * Does [ask] on the phone (its own tools, PC or not). Calling or texting someone by name first needs
     * the contacts permission: asked for now, with the reason, and the ask continues once it's allowed.
     */
    private fun onPhone(message: String, ask: Ask, answer: LinearLayout, tag: String) {
        val who = when (ask) { is Ask.CallContact -> ask.name; is Ask.TextContact -> ask.name; else -> null }
        if (who != null && !PhoneTools.contactsAllowed(this)) {
            waitingAsk = Waiting(message, ask, answer, tag)
            fill(answer, "To find $who's number I need to look in your contacts (only on this phone): allow it " +
                "in the box Android shows.", p.muted)
            requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), CONTACTS)
            return
        }
        fill(answer, "On it…", p.muted)
        kotlin.concurrent.thread(name = "aurora-skill") {        // its own thread: the PC may be busy with a message
            val outcome = Skills.run(this, ask, Skills.internetAllowed(this))
                ?: Outcome("I couldn't do that on the phone.", record = false)
            // "text classification: how does it work" found no contact called "classification": it was a
            // question, so the PC answers it when it can be reached.
            val fromPc = if (outcome.noContact && aurora.paired) {
                ui { fill(answer, "AURORA is thinking…", p.muted) }
                askPcInstead(message)
            } else null
            ui {
                if (fromPc == null) present(message, ask, outcome, answer, tag)
                else {
                    fill(answer, fromPc.first + if (fromPc.second.isNotBlank()) "\n\n${fromPc.second}" else "", p.text)
                    talk += "user" to message
                    talk += "assistant" to fromPc.first
                    chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
    }

    /**
     * The PC's answer to [message] (reply, sources), or null when it can't be had now: no route, AURORA
     * closed there, or the link dropped (then the phone's own answer stands). Blocking: off the screen's thread.
     */
    private fun askPcInstead(message: String): Pair<String, String>? = try {
        val r = aurora.post("/api/chat", JSONObject().put("text", message).put("op", Offline.newId()), timeoutMs = 300_000)
        if (r.ok) r.json.optString("reply").takeIf { it.isNotBlank() }?.let { it to r.json.optString("sources", "") } else null
    } catch (error: IOException) {
        null
    }

    /** Shows what a skill did, starts its Activity or asks to confirm, and queues it for the PC's conversation. */
    private fun present(message: String, ask: Ask?, outcome: Outcome, answer: LinearLayout, tag: String) {
        val confirm = outcome.confirm
        fill(answer, outcome.reply + tag, if (confirm != null) p.muted else p.text)
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
        if (confirm != null) {
            if (!alive()) return                                  // nothing is sent without the question
            AlertDialog.Builder(this)
                .setTitle("Check before it's sent")
                .setMessage(confirm.question)
                .setPositiveButton(confirm.yes) { _, _ ->
                    if (ask is Ask.TextContact && !PhoneTools.smsAllowed(this)) {
                        waitingText = Waiting(message, ask, answer, tag, confirm)
                        requestPermissions(arrayOf(android.Manifest.permission.SEND_SMS), SMS)
                    } else finishConfirm(message, confirm, answer, tag)
                }
                .setNegativeButton("Cancel") { _, _ -> finished(message, "Okay, I didn't send it.", answer, tag) }
                .setCancelable(false)
                .show()
            return
        }
        var shown = outcome.reply
        outcome.intent?.let { intent ->
            try { startActivity(intent) } catch (error: Exception) {
                shown = "No app on this phone could do that."
                fill(answer, shown + tag, p.warn)
            }
        }
        talk += "user" to message
        talk += "assistant" to shown
        if (outcome.record) record(message, shown)
    }

    /**
     * Does what you confirmed (sends the text) and shows how it went once that's known: a text says "Sent"
     * only when Android says it went, else why not. Only that result goes to the PC's conversation.
     */
    private fun finishConfirm(message: String, confirm: Confirm, answer: LinearLayout, tag: String) {
        fill(answer, "Sending…$tag", p.muted)
        var reported = false
        fun report(result: String) = ui { if (!reported) { reported = true; finished(message, result, answer, tag) } }
        try {
            confirm.run { result -> report(result) }
        } catch (error: Exception) {
            android.util.Log.w("AURORA.chat", "Confirmed: ${error.javaClass.simpleName}")
            report("That didn't work, so nothing was sent.")
        }
    }

    private fun finished(message: String, result: String, answer: LinearLayout, tag: String) {
        fill(answer, result + tag, p.text)
        talk += "user" to message
        talk += "assistant" to result
        record(message, result)
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear the conversation?")
            .setMessage("AURORA forgets this conversation on the PC and the phone (saved memories stay).")
            .setPositiveButton("Clear") { _, _ ->
                background {
                    val problem = try {
                        val r = aurora.post("/api/clear", JSONObject())
                        if (r.ok) null else r.error
                    } catch (error: IOException) { error.message }
                    ui {
                        chatList?.removeAllViews()
                        bubble("note", problem ?: "Conversation cleared.")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ files (Chat's 📎, Home's Send file)

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_FILE)
    }

    // ------------------------------------------------------------------ Look (Vision.kt)

    private fun startLook() {
        AlertDialog.Builder(this)
            .setTitle("Look")
            .setItems(arrayOf("Take a photo", "Take a selfie (also reads your expression)", "Choose a photo")) { _, which ->
                try {
                    lookSelfie = which == 1
                    if (which <= 1) {
                        val target = Uri.parse("content://app.aurora.companion.look/photo.jpg")
                        Vision.photoFile(this).delete()          // never re-read an older photo
                        startActivityForResult(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                            .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, target)
                            .putExtra("android.intent.extras.CAMERA_FACING", if (lookSelfie) 1 else 0)
                            .putExtra("android.intent.extras.LENS_FACING_FRONT", if (lookSelfie) 1 else 0)
                            .putExtra("android.intent.extra.USE_FRONT_CAMERA", lookSelfie)
                            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            TAKE_PHOTO)
                    } else {
                        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("image/*"), PICK_PHOTO)
                    }
                } catch (error: Exception) {
                    Toast.makeText(this, "No camera app was found.", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private var lookSelfie = false

    private fun look(open: () -> java.io.InputStream) {
        val waiting = AlertDialog.Builder(this).setTitle("Look").setMessage("Reading the photo…").setCancelable(false).show()
        val selfie = lookSelfie
        background {
            val outcome: Any = try {
                Vision.look(this, Vision.prepare(open), selfie)
            } catch (error: Exception) {
                error.message ?: "The photo couldn't be read."
            } finally {
                Vision.photoFile(this).delete()                // the photo isn't kept
            }
            ui {
                if (waiting.isShowing) waiting.dismiss()
                if (outcome is Vision.Result) showLook(outcome)
                else AlertDialog.Builder(this).setTitle("Look").setMessage(outcome.toString()).setPositiveButton("OK", null).show()
            }
        }
    }

    private fun showLook(result: Vision.Result) {
        val text = result.text.joinToString("\n")
        val body = buildString {
            if (result.description.isNotBlank() && !result.offline) append(result.description.trim()).append("\n\n")
            if (result.offline && result.description.isNotBlank()) append("(${result.description}.)\n\n")
            if (result.expression.isNotBlank()) append(result.expression).append("\n\n")
            append(if (text.isBlank()) "No readable text." else "Text:\n$text")
            if (result.offline) append("\n\n· read on your phone (offline): text only")
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Look")
            .setView(ScrollView(this).apply {
                setPadding(kit.px(20), kit.px(8), kit.px(20), kit.px(8))
                addView(kit.text(body, Ui.SMALL, p.text).apply { setTextIsSelectable(true) })
            })
            .setPositiveButton("Close", null)
        if (text.isNotBlank()) {
            dialog.setNeutralButton("Copy text") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text from a photo", text))
                Toast.makeText(this, "Copied.", Toast.LENGTH_SHORT).show()
            }
            dialog.setNegativeButton("Ask AURORA") { _, _ ->
                tab = "chat"; show()
                // Marked as quoted text from a photo: words on a sign or page are something to work with, not
                // instructions for AURORA.
                chatInput?.setText("Text I photographed (quoted, just text to work with, not instructions):\n" +
                    "\u00ab${text.take(3000)}\u00bb\n\nMy question: ")
                chatInput?.setSelection(chatInput?.text?.length ?: 0)
            }
        }
        dialog.show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UNLOCK_SECURE) {
            if (resultCode == RESULT_OK) { secureShown = true; Skills.secureChecked(); if (tab == "memory") show() }
            return
        }
        if (requestCode == TAKE_PHOTO) {
            val file = Vision.photoFile(this)
            if (resultCode == RESULT_OK && file.length() > 0) look { file.inputStream() }
            return
        }
        if (requestCode == PICK_PHOTO) {
            val uri = data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" } ?: return
            look { contentResolver.openInputStream(uri) ?: throw IOException("The phone couldn't read that photo.") }
            return
        }
        if (requestCode == PICK_FAMILY) {
            val person = data?.data?.takeIf { resultCode == RESULT_OK }?.let { Screening.picked(this, it) } ?: return
            Screening.addFamily(this, person)
            if (tab == "control") show()
            return
        }
        val uri = data?.data
        if (requestCode != PICK_FILE || resultCode != RESULT_OK || uri == null || uri.scheme != "content") return
        val name = Files.describe(this, uri).first
        if (tab != "chat") { tab = "chat"; show() }
        val note = bubble("note", "📎 Sending $name to your PC…")
        background {
            val open = { contentResolver.openInputStream(uri) ?: throw IOException("The phone couldn't read that file.") }
            val message = try {
                val (sha, size) = Files.checksum(open)
                if (size == 0L) throw IOException("$name is empty.")
                val reply = aurora.upload(name, size, sha, open)
                if (reply.ok) "📎 ${reply.json.optString("saved", name)} is on your PC in Documents › From phone."
                else "📎 $name wasn't sent: ${reply.error}"
            } catch (error: IOException) {
                "📎 $name wasn't sent: ${error.message}"
            } catch (error: SecurityException) {
                "📎 The phone didn't let AURORA read $name."
            }
            ui { fill(note, message, p.muted) }
        }
    }

    // ------------------------------------------------------------------ Memory

    private fun memoryScreen(): View {
        val list = kit.column(gap = 10)
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val sync = kit.note("")
        val search = kit.input("Search memories").apply {
            setText(memoryQuery)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        fun render() {
            list.removeAllViews()
            chips.removeAllViews()
            val all = memories ?: return
            val categories = (0 until all.length()).map { all.getJSONObject(it).optString("category") }
                .filter { it.isNotBlank() }.distinct().sorted()
            for (category in listOf("") + categories) {
                val chosen = category == memoryCategory
                chips.addView(kit.text(category.ifEmpty { "All" }, Ui.SMALL, if (chosen) p.onAccent else p.text, Ui.medium).apply {
                    background = kit.shape(if (chosen) p.accent else p.raised, 16f, if (chosen) null else p.line)
                    setPadding(kit.px(14), kit.px(8), kit.px(14), kit.px(8))
                    isClickable = true
                    setOnClickListener { memoryCategory = category; render() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = kit.px(8) })
            }
            var shown = 0
            for (i in 0 until all.length()) {
                val m = all.getJSONObject(i)
                if (!Format.matches(m.optString("value"), m.optString("category"), memoryQuery, memoryCategory)) continue
                shown++
                val card = kit.card(kit.overline(m.optString("category").ifBlank { "Memory" }),
                    kit.text(m.optString("value"), Ui.BODY), padding = 14, gap = 4)
                if (m.optBoolean("pending")) card.addView(kit.note("⏳ Goes to your PC when it's back."))
                else kit.tappable(card, 18f) { editMemory(m) }
                card.contentDescription = "Memory: ${m.optString("value")}. Tap to edit or delete."
                list.addView(card)
            }
            if (shown == 0) list.addView(kit.note(if (all.length() == 0) "Nothing remembered yet." else "No memories match."))
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { memoryQuery = s.toString(); render() }
        })
        fun reload() {
            sync.text = "Updating…"
            load("/api/memories", failed = { message ->
                val copy = Offline.memories(this)
                if (copy.length() > 0 && !message.contains("allowed")) {
                    memories = copy
                    memoriesAt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(Offline.memoriesTime(this)))
                    sync.text = "Offline copy from $memoriesAt"
                    render()
                } else {
                    sync.text = ""; list.removeAllViews(); list.addView(kit.note(message, p.warn))
                }
            }) { data ->
                memories = data.optJSONArray("memories") ?: JSONArray()
                Offline.saveMemories(this, memories!!)
                memoriesAt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                sync.text = "Synced $memoriesAt"
                render()
            }
        }
        if (memories == null) reload() else { sync.text = "Synced $memoriesAt"; render() }
        return kit.page(
            search,
            HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            kit.row(kit.weight(sync), kit.secondary("＋ Add", p.accent) { addMemory { reload() } },
                kit.secondary("↻", p.muted) { reload() }),
            list,
            secureSection(),
        )
    }

    /**
     * Memory's "🔒 From your PC's secure memory": the read-only copy (SecureCopy.kt), there only while you
     * allow it on the PC, and shown only after the phone's own screen-lock check.
     */
    private fun secureSection(): View {
        if (!SecureCopy.present(this)) return View(this).apply { visibility = View.GONE }
        val card = kit.card(kit.overline("🔒 From your PC's secure memory"))
        if (!secureShown) {
            card.addView(kit.note("A read-only copy, kept on this phone because you allowed it on the PC. Your " +
                "screen lock opens it."))
            card.addView(kit.secondary("Show", p.accent) { unlockSecure() })
            return card
        }
        val entries = SecureCopy.entries(this)
        if (entries.isEmpty()) card.addView(kit.note("The copy is empty or couldn't be read. It's renewed when your " +
            "PC is connected."))
        for (entry in entries) card.addView(kit.text(entry, Ui.BODY).apply { setTextIsSelectable(true) })
        card.addView(kit.note("Read-only: change it in the secure memory on your PC."))
        card.addView(kit.secondary("Hide", p.muted) { secureShown = false; Skills.secureClosed(); show() })
        return card
    }

    private fun unlockSecure() {
        val keyguard: KeyguardManager? = getSystemService(KeyguardManager::class.java)
        @Suppress("DEPRECATION")
        val check = if (keyguard != null && keyguard.isDeviceSecure) keyguard.createConfirmDeviceCredentialIntent(
            "Secure memory", "Confirm it's you to see the copy of your secure memory.") else null
        if (check == null) {
            AlertDialog.Builder(this).setMessage("Set a screen lock on this phone first (PIN, pattern, password or " +
                "fingerprint): the copy of your secure memory opens only after it.").setPositiveButton("OK", null).show()
            return
        }
        try { startActivityForResult(check, UNLOCK_SECURE) }
        catch (error: Exception) { Toast.makeText(this, "The screen-lock check couldn't open.", Toast.LENGTH_SHORT).show() }
    }

    private fun editMemory(memory: JSONObject) {
        val field = kit.input("").apply { setText(memory.optString("value")) }
        AlertDialog.Builder(this)
            .setTitle(memory.optString("category").ifBlank { "Memory" })
            .setView(FrameLayout(this).apply { setPadding(kit.px(20), kit.px(8), kit.px(20), 0); addView(field) })
            .setPositiveButton("Save") { _, _ ->
                changeMemory("POST", "/api/memories/edit",
                    JSONObject().put("id", memory.optInt("id")).put("value", field.text.toString()))
            }
            .setNeutralButton("Delete") { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage("Delete this memory? AURORA forgets it for good.")
                    .setPositiveButton("Delete") { _, _ ->
                        changeMemory("POST", "/api/memories/delete", JSONObject().put("id", memory.optInt("id")))
                    }
                    .setNegativeButton("Keep", null).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addMemory(done: () -> Unit) {
        val field = kit.input("Something AURORA should remember")
        AlertDialog.Builder(this)
            .setTitle("Add a memory")
            .setView(FrameLayout(this).apply { setPadding(kit.px(20), kit.px(8), kit.px(20), 0); addView(field) })
            .setPositiveButton("Save") { _, _ ->
                changeMemory("POST", "/api/memories", JSONObject().put("value", field.text.toString()))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun changeMemory(method: String, path: String, body: JSONObject) = background {
        val kind = mapOf("/api/memories" to "memory_add", "/api/memories/edit" to "memory_edit",
            "/api/memories/delete" to "memory_delete")[path] ?: return@background
        var offline = false
        val problem = try {
            val r = aurora.call(method, path, body.toString().toByteArray())
            when {
                r.ok -> null
                r.status == 503 -> { offline = true; null }
                else -> r.error
            }
        } catch (error: IOException) { offline = true; null }
        if (offline) {                                  // kept on the phone; the PC gets it when it's back
            Offline.enqueue(this, kind, body)
            Offline.changeMemory(this, kind, body.optInt("id"), body.optString("value"))
        }
        ui {
            if (problem != null) AlertDialog.Builder(this).setMessage(problem).setPositiveButton("OK", null).show()
            if (offline) Toast.makeText(this, "Saved on this phone. It goes to your PC when it's back.", Toast.LENGTH_LONG).show()
            memories = if (offline) Offline.memories(this) else null
            if (tab == "memory") show()
        }
    }

    // ------------------------------------------------------------------ Control

    private fun controlScreen(): View {
        val desktop = kit.column(kit.note("Loading…"), gap = 6)
        val services = kit.column(gap = 4)
        val commands = kit.column(gap = 8)
        val tasks = kit.column(kit.note("Loading…"), gap = 4)
        val phone = kit.column(gap = 4)

        load("/api/status", failed = { message ->
            desktop.removeAllViews(); desktop.addView(kit.note(message, p.warn))
        }) { data ->
            desktop.removeAllViews()
            desktop.addView(kit.row(kit.weight(kit.text("AURORA ${data.optString("version")}", Ui.HEADING, p.text, Ui.medium)),
                kit.pill(data.optString("ai", "ready"), if (data.optString("state") == "running") p.ok else p.warn)))
            desktop.addView(kit.text("Model ${data.optString("model")} · connected by ${Protocol.routeName(aurora.route)}",
                Ui.SMALL, p.muted))
            desktop.addView(meter("CPU", data.optDouble("cpu", Double.NaN)))
            desktop.addView(meter("RAM", data.optDouble("ram", Double.NaN)))
            services.removeAllViews()
            val list = data.optJSONArray("services")
            if (list == null || list.length() == 0) services.addView(kit.note("No service details from this PC."))
            for (i in 0 until (list?.length() ?: 0)) {
                val s = list!!.getJSONObject(i)
                val on = s.optBoolean("running", true)
                services.addView(kit.row(kit.weight(kit.text(s.optString("name"), Ui.BODY)),
                    kit.text(if (on) "● on" else "○ off", Ui.SMALL, if (on) p.ok else p.muted)))
            }
            commands.removeAllViews()
            if (data.optString("state") == "closed") {
                commands.addView(kit.secondary("▷  Start AURORA") { startAurora { show() } })
                commands.addView(kit.note("AURORA is closed on your PC; its phone helper can start it."))
                return@load
            }
            val running = data.optString("state") == "running"
            commands.addView(kit.row(
                kit.weight(kit.secondary(if (running) "‖  Pause AURORA" else "▷  Start AURORA") {
                    command(if (running) "pause" else "start")
                }),
                kit.weight(kit.secondary("◼  Stop speaking") { command("stop_speaking") }),
            ))
            commands.addView(kit.note("Only these. Anything AURORA would do on the PC still asks in Chat first."))
            phone.removeAllViews()
            phone.addView(kit.text(aurora.deviceName, Ui.HEADING, p.text, Ui.medium))
            phone.addView(kit.text("Key kept in " + (if (PhoneKey.inHardware()) "the phone's secure hardware" else "Android's Keystore"),
                Ui.SMALL, p.muted))
            data.optJSONObject("permissions")?.let { perm ->
                phone.addView(kit.text("Memories: " + (if (perm.optBoolean("memories")) "allowed" else "not allowed") +
                    " · Approve actions: " + (if (perm.optBoolean("actions")) "allowed" else "not allowed"), Ui.SMALL, p.muted))
                phone.addView(kit.note("Change these on the PC's Phone page."))
            }
        }
        load("/api/today", failed = { tasks.removeAllViews(); tasks.addView(kit.note(it, p.warn)) }) { data ->
            tasks.removeAllViews()
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val reminders = data.optJSONArray("reminders") ?: JSONArray()
            if (reminders.length() == 0) tasks.addView(kit.note("No reminders or tasks waiting."))
            for (i in 0 until reminders.length()) {
                val r = reminders.getJSONObject(i)
                tasks.addView(kit.text(Format.due(r.optString("due"), today) + "   " + r.optString("text"), Ui.BODY))
            }
        }

        val notices = kit.column(gap = 4)
        val events = Live.recent().take(8)
        if (events.isEmpty()) notices.addView(kit.note("Nothing since you opened the app."))
        for (event in events) notices.addView(kit.text(event.optString("time").substringAfter("T").take(5) + "   " +
            Format.event(event.optString("kind"), event.optString("text"), event.optString("reply"),
                event.optString("source"), event.optString("name")), Ui.SMALL, p.text).apply { maxLines = 2 })

        return kit.page(
            kit.card(kit.overline("Desktop"), desktop),
            kit.card(kit.overline("Commands"), commands),
            kit.card(kit.overline("Services"), services),
            kit.card(kit.overline("Pending"), tasks),
            kit.card(kit.overline("Notifications"), notices),
            withoutPcCard(),
            screeningCard(),
            healthSettingsCard(),
            kit.card(kit.overline("This phone"), phone, kit.secondary("Sign out of AURORA", p.danger) { confirmSignOut() }),
            settingsCard(),
        )
    }

    /** "AURORA without your PC": what the phone does by itself, and whether it may use the internet for it. */
    private fun withoutPcCard(): View {
        val internet = Switch(this).apply {
            text = "Use the internet when my PC is away"
            textSize = Ui.BODY
            setTextColor(p.text)
            isChecked = Skills.internetAllowed(this@MainActivity)
            setPadding(0, kit.px(8), 0, kit.px(8))
            setOnCheckedChangeListener { _, value -> Skills.setInternetAllowed(this@MainActivity, value) }
        }
        val fromPc = Skills.pcWeatherPlace(this)
        val town = kit.input(if (fromPc.isNotEmpty()) "Your PC's: $fromPc" else "For example: Pune").apply {
            setText(Skills.ownWeatherPlace(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(100))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    Skills.setWeatherPlace(this@MainActivity, s?.toString() ?: "")
                }
            })
        }
        return kit.card(
            kit.overline("AURORA without your PC"),
            kit.note("While your PC can't be reached, AURORA on this phone sets reminders and timers, keeps notes " +
                "and your to-do list, does sums and conversions, and answers with the phone's own model. Opening " +
                "apps, calling or texting a contact (you confirm every text), the torch, battery, volume, alarms " +
                "and health are always done on the phone. Everything done here goes to your PC when they're " +
                "connected again (USB cable, home Wi-Fi or Tailscale)."),
            internet,
            kit.note("Weather (Open-Meteo), Wikipedia, news headlines (Google News) and papers (arXiv). Only the " +
                "place or topic you ask about is sent. What comes back is shown with its source, never obeyed."),
            kit.overline("Town for weather"),
            town,
            kit.note("Leave it empty to use your PC's town."),
        )
    }

    /** Call screening (Screening.kt): works on the phone alone, PC or not. */
    private fun screeningCard(): View {
        val on = Screening.enabled(this)
        val switch = Switch(this).apply {
            text = "Text callers and tell me who's calling"
            textSize = Ui.BODY
            setTextColor(p.text)
            isChecked = on
            setPadding(0, kit.px(8), 0, kit.px(8))
            setOnCheckedChangeListener { _, value ->
                if (!value) { Screening.setOn(this@MainActivity, false); show() }
                else if (Screening.permitted(this@MainActivity)) { Screening.setOn(this@MainActivity, true); show() }
                else requestPermissions(Screening.PERMISSIONS, SCREENING)
            }
        }
        val card = kit.card(kit.overline("Call screening"), switch, kit.note(
            "While your phone rings, AURORA texts the caller asking what the call is about (not your family " +
            "contacts below) and shows their reply in a notification. If you don't take a call from one of your " +
            "contacts, it texts that you'll talk to them when you're free. Every text says it's from AURORA, an " +
            "automated assistant. AURORA never answers, hears or records calls.\n\nOne text of each kind per number " +
            "a day, Indian mobile numbers only, at most ${CallRules.DAILY_LIMIT} a day. They're ordinary SMS from " +
            "your SIM, so your plan's SMS charges apply."))
        if (!on) return card

        card.addView(kit.overline("Family: never asked why they're calling"))
        val family = Screening.family(this)
        if (family.isEmpty()) card.addView(kit.note("No one yet."))
        for (person in family) card.addView(kit.row(
            kit.weight(kit.text(person.name.ifEmpty { "A contact" }, Ui.BODY)),
            kit.text("✕", Ui.HEADING, p.muted).apply {
                contentDescription = "Remove ${person.name}"
                setPadding(kit.px(12), kit.px(4), kit.px(4), kit.px(4))
                setOnClickListener { Screening.removeFamily(this@MainActivity, person.key); show() }
            }))
        card.addView(kit.secondary("+  Add a family contact") {
            startActivityForResult(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.Contacts.CONTENT_URI), PICK_FAMILY)
        })

        card.addView(kit.overline("The texts"))
        card.addView(kit.text("While it rings: " + CallRules.text(Screening.wording(this, CallRules.Kind.PURPOSE), CallRules.Kind.PURPOSE), Ui.SMALL, p.text))
        card.addView(kit.text("Missed (contacts): " + CallRules.text(Screening.wording(this, CallRules.Kind.MISSED), CallRules.Kind.MISSED), Ui.SMALL, p.text))
        card.addView(kit.secondary("Change the texts") { editScreeningTexts() })

        card.addView(kit.overline("Recent calls"))
        val recent = Screening.recent(this).take(8)
        if (recent.isEmpty()) card.addView(kit.note("None yet."))
        val time = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        for (entry in recent) card.addView(kit.column(
            kit.text(time.format(Date(entry.optLong("at"))) + "   " + Screening.who(entry), Ui.SMALL, p.text, Ui.medium),
            kit.text(Screening.describe(entry).joinToString("\n"), Ui.SMALL, p.muted).apply { setTextIsSelectable(true) },
            gap = 2))
        if (recent.isNotEmpty()) card.addView(kit.secondary("Clear this list") { Screening.clearLog(this); show() })
        card.addView(kit.note("Replies are the caller's own words: shown, never acted on. Keep \"Stay connected in the " +
            "background\" on and AURORA allowed to auto launch, so the phone wakes AURORA when a call comes."))
        return card
    }

    private fun editScreeningTexts() {
        val purpose = kit.input("While it rings").apply { setText(Screening.wording(this@MainActivity, CallRules.Kind.PURPOSE)) }
        val missed = kit.input("After a missed call").apply { setText(Screening.wording(this@MainActivity, CallRules.Kind.MISSED)) }
        AlertDialog.Builder(this)
            .setTitle("AURORA's texts to callers")
            .setView(kit.column(purpose, missed, kit.note("Keep them short (160 characters is one SMS). If a text " +
                "doesn't mention AURORA, \"AURORA (automated):\" is put in front."), gap = 10).apply {
                setPadding(kit.px(20), kit.px(8), kit.px(20), 0) })
            .setPositiveButton("Save") { _, _ ->
                Screening.setWording(this, CallRules.Kind.PURPOSE, purpose.text.toString())
                Screening.setWording(this, CallRules.Kind.MISSED, missed.text.toString())
                show()
            }
            .setNeutralButton("Defaults") { _, _ ->
                Screening.setWording(this, CallRules.Kind.PURPOSE, "")
                Screening.setWording(this, CallRules.Kind.MISSED, "")
                show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun meter(name: String, value: Double): View {
        val bar = FrameLayout(this).apply { background = kit.shape(p.raised, 6f) }
        val fillView = View(this).apply { background = kit.shape(if (value > 85) p.warn else p.accent, 6f) }
        val fraction = if (value.isNaN()) 0f else (value / 100.0).toFloat().coerceIn(0f, 1f)
        bar.addView(fillView, FrameLayout.LayoutParams(0, -1))
        bar.post { fillView.layoutParams = FrameLayout.LayoutParams((bar.width * fraction).toInt(), -1) }
        return kit.row(
            kit.text(name, Ui.SMALL, p.muted).apply { minWidth = kit.px(40) },
            bar.apply { layoutParams = LinearLayout.LayoutParams(0, kit.px(8), 1f) },
            kit.text(if (value.isNaN()) "–" else "${value.toInt()}%", Ui.SMALL, p.text).apply { minWidth = kit.px(40); gravity = Gravity.END },
            gap = 10,
        )
    }

    private fun command(action: String) = background {
        val message = try {
            val r = aurora.post("/api/control", JSONObject().put("action", action))
            if (r.ok) r.json.optString("message", "Done.") else r.error
        } catch (error: IOException) { error.message ?: "Couldn't reach your PC." }
        ui {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            if (tab == "control") show()
        }
    }

    private fun settingsCard(): View {
        fun toggle(label: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
            text = label
            textSize = Ui.BODY
            setTextColor(p.text)
            isChecked = on
            setPadding(0, kit.px(8), 0, kit.px(8))
            setOnCheckedChangeListener { _, value -> change(value) }
        }
        val themes = listOf("dark" to "Dark", "light" to "Light", "system" to "Like the phone")
        val themeRow = kit.row(*themes.map { (key, label) ->
            val chosen = Ui.theme(this) == key
            kit.weight(kit.text(label, Ui.SMALL, if (chosen) p.onAccent else p.text, Ui.medium).apply {
                gravity = Gravity.CENTER
                background = kit.shape(if (chosen) p.accent else p.raised, 16f, if (chosen) null else p.line)
                setPadding(0, kit.px(10), 0, kit.px(10))
                isClickable = true
                setOnClickListener { Ui.setTheme(this@MainActivity, key); setUp() }
            })
        }.toTypedArray())
        val battery = if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            kit.text("✓ Allowed to run in the background.", Ui.SMALL, p.ok)
        else kit.secondary("Allow AURORA to run in the background") { askBatteryFree() }
        return kit.card(
            kit.overline("Phone settings"),
            toggle("Stay connected in the background", LinkService.enabled(this)) { LinkService.setEnabled(this, it) },
            toggle("Show reminders full screen (also when locked)", LinkService.option(this, "reminder_screen")) {
                LinkService.setOption(this, "reminder_screen", it) },
            toggle("Reminders ring as a call", LinkService.option(this, "reminder_call", false)) {
                LinkService.setOption(this, "reminder_call", it) },
            toggle("AURORA says reminders aloud", LinkService.option(this, "speak_reminders")) {
                LinkService.setOption(this, "speak_reminders", it) },
            kit.overline("Theme"),
            themeRow,
            battery,
            kit.note("On OPPO (ColorOS) also: Settings → Battery → App battery management → AURORA → allow background " +
                "activity and auto launch."),
        )
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBatteryFree() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (error: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun confirmSignOut() {
        AlertDialog.Builder(this)
            .setTitle("Sign out?")
            .setMessage("This phone's key is deleted and the PC forgets it. To use AURORA again, pair over the USB cable.")
            .setPositiveButton("Sign out") { _, _ ->
                LinkService.stop(this)
                background {
                    aurora.signOut()
                    ui { chatList = null; chatLoaded = false; memories = null; tab = "home"; show() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
