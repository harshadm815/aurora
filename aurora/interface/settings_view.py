"""
Settings. Saved to aurora_preferences.json (ignored by git) and applied
straight away: every change saves itself a moment after you make it
(no button to forget), and the line at the top says so. Permissions,
devices and paths are deliberately NOT editable here: they stay in
settings.py / local_settings.py.

A model name Ollama doesn't have is not saved (AURORA couldn't answer
with it); the rest still is.
"""

import logging
from datetime import datetime

from PySide6.QtCore import QTime, QTimer
from PySide6.QtWidgets import (
    QCheckBox, QComboBox, QFormLayout, QHBoxLayout, QLineEdit, QMessageBox, QPlainTextEdit, QPushButton, QSpinBox,
    QTimeEdit,
)

from aurora.config import preferences, settings
from aurora.interface.components.base_view import BaseView
from aurora.interface.components.widgets import Panel, label
from aurora.interface.voice_control import input_devices
from aurora.interface.windows import integration

logger = logging.getLogger(__name__)

AUTOSAVE_MS = 600            # after a tick box, list or number changes
TYPING_MS = 1500             # after you stop typing the personality
WAKE_KEYS = ("wake_enabled", "wake_key", "wake_phrase", "wake_sound")

PAGES = ["Dashboard", "Chat", "Memory", "Knowledge", "Tools", "Vision", "Sensors", "Phone", "System", "Settings"]


class SettingsView(BaseView):
    title = "Settings"
    subtitle = "Changes apply immediately and are kept for next time."
    nav_icon = "⚙"

    def __init__(self, backend, parent=None):
        super().__init__(backend, parent)
        values = backend.preferences
        self.save_status = label("Changes are saved automatically.", "Faint")
        self.body.addWidget(self.save_status)

        ai = Panel("AI")
        form = QFormLayout()
        self.model = QComboBox()
        self.model.setEditable(True)
        self.model.addItem(values["model"])
        form.addRow("Model", self.model)
        self.personality = QPlainTextEdit(values["personality"])
        self.personality.setFixedHeight(110)
        form.addRow("Personality", self.personality)
        reset = QPushButton("Restore default personality")
        reset.clicked.connect(lambda: self.personality.setPlainText(preferences.defaults()["personality"]))
        form.addRow("", reset)
        self.streaming = QCheckBox("Show replies as they are written (streaming)")
        self.streaming.setChecked(values["chat_streaming"])
        form.addRow("", self.streaming)
        ai.add_layout(form)
        self.body.addWidget(ai)

        memory = Panel("Memory")
        form = QFormLayout()
        self.announce = QCheckBox("Tell me when AURORA saves or updates a memory")
        self.announce.setChecked(values["memory_announce"])
        form.addRow("", self.announce)
        self.context_limit = QSpinBox()
        self.context_limit.setRange(0, 20)
        self.context_limit.setValue(values["memory_context_limit"])
        form.addRow("Memories given to the model", self.context_limit)
        memory.add_layout(form)
        memory.add(label("Automatic learning is switched on or off with the AutoMemory grant in "
                         "PERMISSION_GRANTS (settings.py), not here.", "Faint", wrap=True))
        self.body.addWidget(memory)

        interface = Panel("Interface")
        form = QFormLayout()
        self.accent = QComboBox()
        self.accent.addItems(["cyan", "blue", "purple"])
        self.accent.setCurrentText(values["accent"])
        form.addRow("Accent colour", self.accent)
        self.start_page = QComboBox()
        self.start_page.addItems(PAGES)
        self.start_page.setCurrentText(values["start_page"])
        form.addRow("Open on start", self.start_page)
        self.maximized = QCheckBox("Start maximised")
        self.maximized.setChecked(values["start_maximized"])
        form.addRow("", self.maximized)
        self.animations = QCheckBox("Subtle animations")
        self.animations.setChecked(values["animations"])
        form.addRow("", self.animations)
        self.performance = QComboBox()
        for text, value in (("Automatic: lighter while the PC is busy", "auto"), ("Always on", "on"),
                            ("Off", "off")):
            self.performance.addItem(text, value)
        self.performance.setCurrentIndex(max(0, self.performance.findData(values["performance_mode"])))
        self.performance.setToolTip("Lighter graphics (a still AI core while idle, 5 frames a second while busy, "
                                    "no page fades) keep more of the CPU for the model.\nAutomatic turns on "
                                    "after 6 seconds of CPU above 85% or RAM above 92%.")
        form.addRow("Performance mode", self.performance)
        interface.add_layout(form)
        self.body.addWidget(interface)

        voice = Panel("Voice (Chat's microphone button and spoken replies, and the terminal's listen / voice on)")
        form = QFormLayout()
        self.voice_engine = QComboBox()
        self.voice_engine.addItem("Natural voice (Piper, offline)", "piper")
        self.voice_engine.addItem("Windows voices (offline)", "sapi")
        self.voice_engine.setCurrentIndex(max(0, self.voice_engine.findData(values["voice_synthesiser"])))
        self.voice_engine.setToolTip("Piper sounds more natural and uses about 250 MB of memory while speaking.\n"
                                     "If its voice file is missing, AURORA uses the Windows voice instead.")
        form.addRow("Voice engine", self.voice_engine)
        self.voice_name = QComboBox()
        self.voice_name.addItems(["Zira", "David", ""])
        self.voice_name.setCurrentText(values["voice_name"])
        self.voice_name.setToolTip("Which Windows voice (with the Windows voices engine).")
        form.addRow("Windows voice", self.voice_name)
        self.voice_rate = QSpinBox()
        self.voice_rate.setRange(80, 300)
        self.voice_rate.setValue(values["voice_rate"])
        form.addRow("Speaking speed (words/min)", self.voice_rate)
        self.voice_volume = QSpinBox()
        self.voice_volume.setRange(0, 100)
        self.voice_volume.setSuffix(" %")
        self.voice_volume.setValue(round(values["voice_volume"] * 100))
        form.addRow("Volume", self.voice_volume)
        self.voice_pitch = QSpinBox()
        self.voice_pitch.setRange(-10, 10)
        self.voice_pitch.setValue(values["voice_pitch"])
        self.voice_pitch.setToolTip("Lower (-10) or higher (10) than the voice's own pitch (0). Windows voices only.")
        form.addRow("Pitch", self.voice_pitch)
        self.voice_device = QComboBox()
        self.voice_device.addItem("Windows default microphone", "")
        for name in input_devices():
            self.voice_device.addItem(name, name)
        index = self.voice_device.findData(values["voice_input_device"])
        self.voice_device.setCurrentIndex(max(0, index))
        form.addRow("Microphone", self.voice_device)
        self.barge_in = QCheckBox("Stop speaking when I start talking (use headphones: with speakers, "
                                  "the microphone hears AURORA and cuts it off)")
        self.barge_in.setChecked(values["voice_barge_in"])
        form.addRow("", self.barge_in)
        self.speak_reminders = QCheckBox("Say reminders aloud when they're due")
        self.speak_reminders.setChecked(values["speak_reminders"])
        form.addRow("", self.speak_reminders)
        voice.add_layout(form)
        tests = QHBoxLayout()
        test_voice = QPushButton("Test the voice")
        test_voice.clicked.connect(self._test_voice)
        test_mic = QPushButton("Test the microphone")
        test_mic.clicked.connect(self._test_microphone)
        tests.addWidget(test_voice)
        tests.addWidget(test_mic)
        tests.addStretch(1)
        voice.add_layout(tests)
        self.voice_result = voice.add(label(
            "The microphone is opened only when you press Chat's microphone button or Test the microphone. "
            "Speech is recognised on this laptop (Vosk) and never saved.", "Faint", wrap=True))
        self.body.addWidget(voice)

        wake = Panel("Wake Engine (hold a key, say the phrase, and AURORA starts and listens)")
        form = QFormLayout()
        self.wake_enabled = QCheckBox("Run the Wake Engine in the background")
        self.wake_enabled.setChecked(values["wake_enabled"])
        self.wake_enabled.setToolTip("A small helper (about 45 MB) watches for the key. The microphone opens only "
                                     "while you hold it.")
        form.addRow("", self.wake_enabled)
        self.wake_key = QComboBox()
        self.wake_key.addItem("Hold Right Ctrl (doesn't affect typing)", "right_ctrl")
        self.wake_key.addItem("Hold Space (a space is typed on release; held Space no longer repeats)", "space")
        self.wake_key.setCurrentIndex(max(0, self.wake_key.findData(values["wake_key"])))
        form.addRow("Activation key", self.wake_key)
        self.wake_phrase = QLineEdit(values["wake_phrase"])
        self.wake_phrase.setMaxLength(40)
        self.wake_phrase.setToolTip("Up to four ordinary English words, letters only.")
        form.addRow("Wake phrase", self.wake_phrase)
        self.wake_sound = QCheckBox("Beep when the microphone opens")
        self.wake_sound.setChecked(values["wake_sound"])
        form.addRow("", self.wake_sound)
        self.wake_startup = QCheckBox("Start the Wake Engine when I sign in to Windows")
        from aurora.wake import launcher as wake_launcher
        self.wake_startup.setChecked(wake_launcher.helper_startup_enabled())
        self.wake_startup.setEnabled(integration.IS_WINDOWS)
        form.addRow("", self.wake_startup)
        wake.add_layout(form)
        wake.add(label("Hold the key for half a second: a small panel shows the microphone is on. Say the phrase "
                       "while holding it. Releasing the key closes the microphone; pressing another key cancels. "
                       "Nothing is recorded or saved.", "Faint", wrap=True))
        self.body.addWidget(wake)

        phone = Panel("Phone")
        phone.add(label("Your phone has its own page now: 📱 Phone in the sidebar (connection, pairing, calls "
                        "and files).", "Faint", wrap=True))
        self.body.addWidget(phone)

        gmail = Panel("Gmail (read-only: AURORA can read and sort your mail, never send)")
        self.gmail_status = gmail.add(label("", "Faint", wrap=True))
        gmail_row = QHBoxLayout()
        self.gmail_connect = QPushButton("Connect Gmail…")
        self.gmail_connect.setToolTip("Opens Google's sign-in in your browser. AURORA never sees your password; it "
                                      "asks only for permission to read your mail.")
        self.gmail_connect.clicked.connect(self._connect_gmail)
        self.gmail_disconnect = QPushButton("Disconnect")
        self.gmail_disconnect.setObjectName("Danger")
        self.gmail_disconnect.clicked.connect(self._disconnect_gmail)
        self.gmail_replies = QPushButton("Allow replies…")
        self.gmail_replies.setToolTip("Asks Google (in your browser) to let AURORA send replies. Even then, AURORA "
                                      "sends nothing unless you say yes to each exact email it shows you.")
        self.gmail_replies.clicked.connect(lambda: self._connect_gmail(replies=True))
        self.gmail_reconnect = QPushButton("Reconnect…")
        self.gmail_reconnect.setToolTip("Signs in again in your browser with the same permissions, so Google's "
                                        "7-day limit starts over.")
        self.gmail_reconnect.clicked.connect(self._reconnect_gmail)
        backend.gmail_reconnected.connect(lambda ok, message: self._refresh_gmail(message))
        gmail_row.addWidget(self.gmail_connect)
        gmail_row.addWidget(self.gmail_replies)
        gmail_row.addWidget(self.gmail_reconnect)
        gmail_row.addWidget(self.gmail_disconnect)
        gmail_row.addStretch(1)
        gmail.add_layout(gmail_row)
        report_row = QHBoxLayout()
        self.report_on = QCheckBox("End-of-day email report at")
        self.report_on.setChecked(bool(values.get("email_report")))
        self.report_on.setToolTip("Every day at this time AURORA reads today's mail and prepares a report: what "
                                  "came, what's important, what needs a reply, deadlines, and tomorrow. Switching it "
                                  "on lets AURORA contact Gmail for it each day, also when internet access is \"ask\". "
                                  "AURORA must be running (the notification area is enough).")
        self.report_time = QTimeEdit()
        self.report_time.setDisplayFormat("HH:mm")
        hour, minute = (values.get("email_report_time") or "21:00").split(":")
        self.report_time.setTime(QTime(int(hour), int(minute)))
        self.report_where = QComboBox()
        for label_text, key in (("on this PC and my phone", "both"), ("on this PC", "pc"), ("on my phone", "phone")):
            self.report_where.addItem(label_text, key)
        self.report_where.setCurrentIndex(max(0, self.report_where.findData(values.get("email_report_where", "both"))))
        self.report_now = QPushButton("Make it now")
        self.report_now.clicked.connect(self._report_now)
        for widget in (self.report_on, self.report_time, self.report_where, self.report_now):
            report_row.addWidget(widget)
        report_row.addStretch(1)
        gmail.add_layout(report_row)
        self.report_on.toggled.connect(lambda _: self._save_report())
        self.report_time.timeChanged.connect(lambda _: self._save_report())
        self.report_where.currentIndexChanged.connect(lambda _: self._save_report())
        self.report_note = gmail.add(label("", "Faint", wrap=True))
        gmail.add(label("Then ask in Chat: \"check my Gmail\", \"today's important emails\", \"unanswered emails\", "
                        "\"find the email about …\". Setup: Docs/GMAIL_SETUP.md.", "Faint", wrap=True))
        self.body.addWidget(gmail)
        self._refresh_gmail()
        self._build_alerts(values)
        self._build_emotions(values)

        network = Panel("Internet and network")
        form = QFormLayout()
        self.internet = QComboBox()
        for text, mode in (("Ask before each service first goes online", "ask"),
                           ("Allowed without asking", "on"),
                           ("Off: nothing goes to the internet", "off")):
            self.internet.addItem(text, mode)
        self.internet.setCurrentIndex(max(0, self.internet.findData(values["internet_access"])))
        form.addRow("Internet access", self.internet)
        self.local_network = QCheckBox("Allow AURORA to reach the sensor hub and device controller on my Wi-Fi")
        self.local_network.setChecked(values["local_network_access"])
        form.addRow("", self.local_network)
        network.add_layout(form)
        services = "; ".join(
            f"{name} → {', '.join(info['hosts'])} (sends {info['sends']})"
            for name, info in settings.NETWORK_SERVICES.items() if info.get("hosts"))
        network.add(label(
            "Your conversations, memories and documents never leave this PC. Only these services go online, "
            f"each only to its own hosts: {services}. Every request is listed on the System page.",
            "Faint", wrap=True))
        self.body.addWidget(network)

        windows = Panel("Windows")
        form = QFormLayout()
        self.minimize_to_tray = QCheckBox("Minimising the window sends AURORA to the notification area")
        self.minimize_to_tray.setChecked(values["minimize_to_tray"])
        form.addRow("", self.minimize_to_tray)
        self.close_to_tray = QCheckBox("Closing the window keeps AURORA running in the notification area")
        self.close_to_tray.setChecked(values["close_to_tray"])
        form.addRow("", self.close_to_tray)
        self.startup = QCheckBox("Start AURORA when I sign in to Windows (minimised to the notification area)")
        self.startup.setChecked(integration.startup_enabled())
        self.startup.setEnabled(integration.IS_WINDOWS)
        form.addRow("", self.startup)
        windows.add_layout(form)
        shortcut_row = QHBoxLayout()
        shortcut = QPushButton("Create desktop shortcut")
        shortcut.clicked.connect(self._create_shortcut)
        shortcut.setEnabled(integration.IS_WINDOWS)
        shortcut_row.addWidget(shortcut)
        shortcut_row.addStretch(1)
        windows.add_layout(shortcut_row)
        windows.add(label("To pin AURORA to the taskbar: right-click its taskbar button → Pin to taskbar "
                          "(Windows doesn't let apps pin themselves). Exit AURORA from the tray menu.",
                          "Faint", wrap=True))
        self.body.addWidget(windows)

        buttons = QHBoxLayout()
        save = QPushButton("Save now")
        save.setToolTip("Changes are saved automatically; this saves straight away.")
        save.clicked.connect(self.save)
        buttons.addWidget(save)
        buttons.addStretch(1)
        buttons.addWidget(label(f"Saved to {preferences.PATH.name}", "Faint"))
        self.body.addLayout(buttons)
        self.body.addStretch(1)

        backend.ollama_checked.connect(self._models)
        self._autosave = QTimer(self, singleShot=True, timeout=self.auto_save)
        self._watch_changes()

    # --- Saving -------------------------------------------------------------------

    def _watch_changes(self):
        """Every control saves itself shortly after it changes."""
        from PySide6.QtWidgets import QCheckBox as Check, QComboBox as Combo, QSpinBox as Spin

        def later(widget, delay=AUTOSAVE_MS):
            def start(*_):
                self._changed = widget                  # where to show "Saved" (the top line may be scrolled away)
                self._autosave.start(delay)
            return start

        self._changed = None
        for check in self.findChildren(Check):
            check.toggled.connect(later(check))
        for spin in self.findChildren(Spin):
            spin.valueChanged.connect(later(spin))
        for combo in self.findChildren(Combo):
            if combo is not self.model:
                combo.currentIndexChanged.connect(later(combo))
        self.model.activated.connect(later(self.model))                        # chosen from the list
        self.model.lineEdit().editingFinished.connect(later(self.model))       # typed, then Enter or click away
        self.wake_phrase.editingFinished.connect(later(self.wake_phrase))
        self.personality.textChanged.connect(later(self.personality, TYPING_MS))

    def _status(self, text: str, problem: bool = False):
        text = ("⚠  " if problem else "✓  ") + text
        widget, self._changed = self._changed, None
        if widget is not None and widget.isVisible():
            from PySide6.QtCore import QPoint
            from PySide6.QtWidgets import QToolTip
            # Next to the control just changed, for a moment.
            QToolTip.showText(widget.mapToGlobal(QPoint(0, widget.height())),
                              text if problem else "✓  Saved", widget, widget.rect(), 4000 if problem else 1500)
        self.save_status.setText(text)
        self.save_status.setObjectName("Warning" if problem else "Saved")
        self.save_status.style().unpolish(self.save_status)
        self.save_status.style().polish(self.save_status)

    def _installed(self, model: str) -> bool:
        installed = self.backend.ollama.get("models") or []
        from aurora.providers.core_provider import is_core_model
        return not installed or is_core_model(model) or model in installed or f"{model}:latest" in installed

    def auto_save(self) -> bool:
        """Saves what's on the page now. Returns True if everything was saved."""
        self._autosave.stop()
        values = self.values()
        notes = []
        if not values["model"] or not self._installed(values["model"]):
            if values["model"]:
                notes.append(f"Ollama doesn't have '{values['model']}', so the model wasn't changed "
                             f"(install it with: ollama pull {values['model']})")
            values["model"] = self.backend.preferences.get("model", settings.DEFAULT_MODEL)
        if not values["personality"]:
            values["personality"] = self.backend.preferences.get("personality", "")
            notes.append("The personality can't be empty, so it wasn't changed")
        if not preferences._valid("wake_phrase", values["wake_phrase"]):
            values["wake_phrase"] = self.backend.preferences.get("wake_phrase", settings.WAKE_PHRASE)
            notes.append("The wake phrase must be one to four words, letters only, so it wasn't changed")

        changed = {key: value for key, value in values.items() if self.backend.preferences.get(key) != value}
        wake_changed = any(key in changed for key in WAKE_KEYS)
        if changed:
            self.backend.save_preferences(values)
        ok = self._apply_startup() and self._apply_wake(changed=wake_changed)
        if notes:
            logger.info("Settings: some changes not saved (%d)", len(notes))
            self._status(". ".join(notes) + ".", problem=True)
        elif ok:
            self._status(f"Saved at {datetime.now():%H:%M:%S}. New settings are in use." if changed or wake_changed
                         else "Everything is saved.")
        return ok and not notes

    def on_hidden(self):
        if self._autosave.isActive():
            self.auto_save()             # leaving the page: don't lose a change still waiting to be saved
        super().on_hidden()

    def _models(self, state: dict):
        current = self.model.currentText()
        models = state.get("models") or []
        self.model.blockSignals(True)
        self.model.clear()
        self.model.addItems(sorted(set(models) | {current}))
        self.model.setCurrentText(current)
        self.model.blockSignals(False)

    def values(self) -> dict:
        model = self.model.currentText().strip()
        # Ollama lists "tinyllama:latest"; settings use the short name.
        if model.endswith(":latest"):
            model = model[: -len(":latest")]
        return {
            "model": model,
            "personality": self.personality.toPlainText().strip(),
            "chat_streaming": self.streaming.isChecked(),
            "memory_announce": self.announce.isChecked(),
            "memory_context_limit": self.context_limit.value(),
            "accent": self.accent.currentText(),
            "start_page": self.start_page.currentText(),
            "start_maximized": self.maximized.isChecked(),
            "animations": self.animations.isChecked(),
            "performance_mode": self.performance.currentData(),
            "voice_name": self.voice_name.currentText(),
            "voice_synthesiser": self.voice_engine.currentData(),
            "voice_rate": self.voice_rate.value(),
            "voice_volume": self.voice_volume.value() / 100,
            "voice_pitch": self.voice_pitch.value(),
            "voice_input_device": self.voice_device.currentData() or "",
            "voice_barge_in": self.barge_in.isChecked(),
            "speak_reminders": self.speak_reminders.isChecked(),
            "wake_enabled": self.wake_enabled.isChecked(),
            "wake_key": self.wake_key.currentData(),
            "wake_phrase": " ".join(self.wake_phrase.text().lower().split()),
            "wake_sound": self.wake_sound.isChecked(),
            "minimize_to_tray": self.minimize_to_tray.isChecked(),
            "close_to_tray": self.close_to_tray.isChecked(),
            "internet_access": self.internet.currentData(),
            "local_network_access": self.local_network.isChecked(),
        }

    def _test_voice(self):
        """Speaks one sentence with the voice settings on this page (saved first)."""
        self.backend.save_preferences(self.values())
        self.voice_result.setText("Speaking…")
        self.backend.voice.speak("Hello, I'm AURORA. This is how I sound.",
                                 lambda finished: self.voice_result.setText(
                                     "Done." if finished else "Stopped."))

    def _test_microphone(self):
        """Listens once and shows what was heard (nothing is sent to AURORA)."""
        self.backend.save_preferences(self.values())
        self.voice_result.setText("🎙  Say something, for example \"what is the weather in Delhi\"…")
        self.backend.voice.listen(
            lambda text: self.voice_result.setText(f"I heard: “{text}”" if text else
                                                   "I didn't hear anything. Check the microphone and its volume."),
            lambda error: self.voice_result.setText(f"The microphone isn't available: {error}"))

    def _create_shortcut(self):
        try:
            path = integration.create_shortcut()
        except Exception as error:
            QMessageBox.warning(self, "Desktop shortcut", f"Couldn't create the shortcut: {error}")
            return
        QMessageBox.information(self, "Desktop shortcut", f"Created {path.name} on your desktop.")

    def _apply_startup(self) -> bool:
        wanted = self.startup.isChecked()
        if not integration.IS_WINDOWS or wanted == integration.startup_enabled():
            return True
        try:
            integration.set_startup(wanted)
            return True
        except Exception as error:
            QMessageBox.warning(self, "Start with Windows", f"Couldn't change the startup setting: {error}")
            self.startup.setChecked(integration.startup_enabled())
            return False

    def _apply_wake(self, changed: bool = True) -> bool:
        """Starts, reloads or stops the Wake Engine's helper, and its start with Windows."""
        from aurora.wake import launcher

        try:
            if changed and self.wake_enabled.isChecked():
                if not launcher.reload_helper():
                    launcher.start_helper()
            elif changed:
                launcher.stop_helper()
            wanted = self.wake_startup.isChecked() and self.wake_enabled.isChecked()
            if integration.IS_WINDOWS and wanted != launcher.helper_startup_enabled():
                launcher.set_helper_startup(wanted)
            self.wake_startup.setChecked(launcher.helper_startup_enabled())
            return True
        except Exception as error:
            QMessageBox.warning(self, "Wake Engine", f"Couldn't change the Wake Engine: {error}")
            return False

    def save(self):
        """The "Save now" button: saves at once (changes also save themselves)."""
        self.auto_save()

    # --- Gmail ------------------------------------------------------------------------

    def _gmail_auth(self):
        from aurora.tool_plugins.gmail import service
        return service()[0]

    # --- Emotions ---------------------------------------------------------------------------

    def _build_emotions(self, values: dict):
        panel = Panel("Emotions: how you seem to feel shapes AURORA's tone")
        self.emotions = {}
        for key, text, tip in (
                ("emotions_words", "From what I write or say (Chat and calls)",
                 "A careful word list (English and common Hinglish): \"exhausted\", \"so happy\", \"not okay\"."),
                ("emotions_voice", "From my voice on calls",
                 "Loudness, pitch and pace compared with earlier in the same call. It can tell \"tense or excited\" "
                 "from \"quieter and slower\", not the feeling itself."),
                ("emotions_face", "From my face, in pictures I show AURORA",
                 "Only when you use the camera or send a photo. Read on this PC (YuNet and FER+ models); expressions "
                 "aren't always feelings.")):
            box = QCheckBox(text)
            box.setToolTip(tip)
            box.setChecked(bool(values.get(key, True)))
            box.toggled.connect(lambda on, k=key: self.backend.save_preferences({k: on}))
            panel.add(box)
            self.emotions[key] = box
        panel.add(label("Only AURORA's tone changes (gentler, shorter, warmer). Nothing about your feelings is stored, "
                        "logged or sent anywhere, and AURORA doesn't mention it unless you ask how it knows.",
                        "Faint", wrap=True))
        self.body.addWidget(panel)

    # --- Emergency calls ----------------------------------------------------------------

    def _build_alerts(self, values: dict):
        alerts = Panel("Emergency calls (AURORA rings your phone)")
        self.alerts_on = QCheckBox("Call my phone when something needs me")
        self.alerts_on.setChecked(bool(values.get("alerts_on")))
        self.alerts_email = QCheckBox("Emails about meetings or money (never offers, subscriptions or possible scams)")
        self.alerts_email.setChecked(bool(values.get("alerts_email", True)))
        self.alerts_youtube = QCheckBox("YouTube: a video (or the channel) crosses")
        self.alerts_youtube.setChecked(bool(values.get("alerts_youtube", True)))
        self.alerts_views = QSpinBox()
        self.alerts_views.setRange(100, 1_000_000_000)
        self.alerts_views.setSingleStep(1000)
        self.alerts_views.setGroupSeparatorShown(True)
        self.alerts_views.setValue(int(values.get("alerts_views", 10_000)))
        self.alerts_views.setSuffix(" views")
        self.alerts_views.setKeyboardTracking(False)   # typing 50000 saves 50000, not 5, 50, 500 …
        self.alerts_closed = QCheckBox("Also while AURORA is closed (a small helper keeps checking; the PC must be on)")
        self.alerts_closed.setChecked(bool(values.get("mobile_launcher")))
        self.alerts_closed.setToolTip("The same helper as \"Let my phone start AURORA\" on the Phone page. When it "
                                      "finds something, it starts AURORA in the notification area, which rings you.")
        alerts.add(self.alerts_on)
        alerts.add(self.alerts_email)
        youtube_row = QHBoxLayout()
        youtube_row.addWidget(self.alerts_youtube)
        youtube_row.addWidget(self.alerts_views)
        youtube_row.addStretch(1)
        alerts.add_layout(youtube_row)
        key_row = QHBoxLayout()
        self.youtube_key = QLineEdit()
        self.youtube_key.setEchoMode(QLineEdit.Password)
        self.youtube_key.setPlaceholderText("YouTube API key (Docs/ALERTS.md says how to make one)")
        self.youtube_channel = QLineEdit()
        self.youtube_channel.setPlaceholderText("Your channel: @handle or link")
        self.youtube_save = QPushButton("Save YouTube")
        self.youtube_save.clicked.connect(self._save_youtube)
        for widget in (self.youtube_key, self.youtube_channel, self.youtube_save):
            key_row.addWidget(widget)
        alerts.add_layout(key_row)
        alerts.add(self.alerts_closed)
        test_row = QHBoxLayout()
        self.alerts_test = QPushButton("Test call")
        self.alerts_test.setToolTip("Rings your phone now, like a real alert.")
        self.alerts_test.clicked.connect(self._test_alert)
        self.alerts_check = QPushButton("Check now")
        self.alerts_check.clicked.connect(self._check_alerts_now)
        test_row.addWidget(self.alerts_test)
        test_row.addWidget(self.alerts_check)
        test_row.addStretch(1)
        alerts.add_layout(test_row)
        self.alerts_note = alerts.add(label("", "Faint", wrap=True))
        alerts.add(label("The phone rings with AURORA's call screen; answer and AURORA says what happened. At most one "
                         "call every 10 minutes (more come as notifications). Needs the phone's \"Stay connected\" on. "
                         "Details: Docs/ALERTS.md.", "Faint", wrap=True))
        for box in (self.alerts_on, self.alerts_email, self.alerts_youtube):
            box.toggled.connect(lambda _: self._save_alerts())
        self.alerts_views.valueChanged.connect(lambda _: self._save_alerts())
        self.alerts_closed.toggled.connect(self._alerts_when_closed)
        self.body.addWidget(alerts)
        self._note_alerts()

    def _save_alerts(self):
        self.backend.save_preferences({"alerts_on": self.alerts_on.isChecked(),
                                       "alerts_email": self.alerts_email.isChecked(),
                                       "alerts_youtube": self.alerts_youtube.isChecked(),
                                       "alerts_views": self.alerts_views.value()})
        if self.alerts_on.isChecked():
            self.backend.check_alerts()
        self._note_alerts()

    def _alerts_when_closed(self, on: bool):
        self.backend.save_preferences({"mobile_launcher": on})
        try:
            from aurora.mobile import launcher
            launcher.set_helper_startup(on)
        except Exception as error:
            self._note_alerts(f"Saved, but Windows sign-in couldn't be changed: {error}")
            return
        self._note_alerts()

    def _note_alerts(self, note: str = ""):
        from aurora.alerts import youtube
        config = youtube.load()
        parts = []
        if config.get("channel_id"):
            parts.append(f"YouTube: {config.get('channel_title', 'your channel')}.")
            self.youtube_channel.setPlaceholderText(config.get("channel_title", "") + " (saved)")
            self.youtube_key.setPlaceholderText("API key saved (type a new one to replace it)")
        elif self.alerts_youtube.isChecked():
            parts.append("YouTube: add your API key and channel.")
        for source, problem in self.backend.alerts.problems.items():
            parts.append(f"Last {source} check failed: {problem}")
        if self.alerts_on.isChecked() and self.backend.mobile is None:
            parts.append("The phone connection is off (Phone page), so AURORA can't call.")
        self.alerts_note.setText(" ".join(parts + ([note] if note else [])))

    def _save_youtube(self):
        from aurora.alerts import youtube
        from aurora.network import gate
        key = self.youtube_key.text().strip() or youtube.load().get("api_key", "")
        channel = self.youtube_channel.text().strip()
        if not key or not channel:
            self._note_alerts("Enter the API key and your channel's @handle or link.")
            return
        gate.approve("YouTube")                   # pressing Save is your yes to asking YouTube
        self.youtube_save.setEnabled(False)

        def find():
            found = youtube.YouTubeClient(key, gate.client("YouTube", timeout=20)).find_channel(channel)
            youtube.save({"api_key": key, **found})
            return found

        def done(found):
            self.youtube_save.setEnabled(True)
            self.youtube_key.clear()
            self.youtube_channel.clear()
            self._note_alerts(f"Saved: {found['channel_title']}.")

        def failed(error):
            self.youtube_save.setEnabled(True)
            self._note_alerts(f"Not saved: {error}")

        self.backend.run_io(find, done, failed)

    def _check_alerts_now(self):
        if not self.backend.preferences.get("alerts_on"):
            self._note_alerts("Switch emergency calls on first.")
        elif self.backend.check_alerts(force=True, then=lambda: self._note_alerts("Checked.")):
            self._note_alerts("Checking…")
        else:
            self._note_alerts("A check is already running.")

    def _test_alert(self):
        self._note_alerts("Ringing your phone…" if self.backend.test_alert() else
                          "No phone connection: switch on the phone service on the Phone page.")

    def _refresh_gmail(self, note: str = ""):
        from aurora.email.oauth import AuthError
        from aurora.email.oauth import SEND
        replies = False
        try:
            auth = self._gmail_auth()
            connected = auth.connected
            replies = connected and SEND in auth.scopes
            text = ("Connected (read and reply: every email needs your yes)." if replies else
                    "Connected (read-only)." if connected else "Not connected.")
            ends = auth.signin_ends_at(settings.GMAIL_SIGNIN_DAYS) if connected else None
            if ends is not None:
                import time
                from datetime import datetime
                when = datetime.fromtimestamp(ends).strftime("%a %d %b, %H:%M")
                text += (f" Google ended the sign-in on {when}: press Reconnect." if ends <= time.time() else
                         f" Google ends the sign-in on {when} (every 7 days while the project is in Testing); "
                         "AURORA reminds you the day before.")
        except AuthError as error:
            connected, text = False, str(error)
        self.gmail_status.setText(text + (f"  {note}" if note else ""))
        self.gmail_connect.setEnabled(not connected and "missing" not in text and "isn't a" not in text)
        self.gmail_replies.setEnabled(connected and not replies)
        self.gmail_reconnect.setEnabled(connected)
        self.gmail_disconnect.setEnabled(connected)

    def _save_report(self):
        self.backend.save_preferences({"email_report": self.report_on.isChecked(),
                                       "email_report_time": self.report_time.time().toString("HH:mm"),
                                       "email_report_where": self.report_where.currentData()})
        latest = self.backend.email_reporter.latest()
        self.report_note.setText(("Next report today or tomorrow at " + self.report_time.time().toString("HH:mm") +
                                  ". " if self.report_on.isChecked() else "") +
                                 (f"Latest: {latest.day}, {latest.headline()}" if latest else ""))

    def _report_now(self):
        from aurora.network import gate
        gate.approve("Gmail")                     # pressing the button is your yes to contacting Gmail
        self.report_now.setEnabled(False)
        self.report_note.setText("Reading today's mail…")

        def done(report):
            self.report_now.setEnabled(True)
            self.report_note.setText(f"Made: {report.headline()} Ask \"email report\" in Chat to read it.")
            self.backend._email_report_made(report)

        def failed(error):
            self.report_now.setEnabled(True)
            self.report_note.setText(f"Couldn't make the report: {error}")

        self.backend.run_io(lambda: self.backend.email_reporter.make(scheduled=False), done, failed)

    def _connect_gmail(self, replies: bool = False):
        from aurora.email.oauth import READ_ONLY, SEND
        from aurora.network import gate
        gate.approve("Gmail")                     # pressing Connect is your yes to contacting Google (this session)
        self.gmail_connect.setEnabled(False)
        self.gmail_replies.setEnabled(False)
        self.gmail_status.setText("Waiting for you to sign in in the browser (up to 5 minutes)…")
        scopes = (READ_ONLY, SEND) if replies else (READ_ONLY,)
        self.backend.run_io(lambda: self._gmail_auth().connect(scopes),
                            lambda granted: self._refresh_gmail("Gmail is ready: ask \"check my Gmail\" in Chat."),
                            lambda error: self._refresh_gmail(f"Not connected: {error}"))

    def _reconnect_gmail(self):
        self.gmail_reconnect.setEnabled(False)
        self.gmail_status.setText("Waiting for you to sign in in the browser (up to 5 minutes)…")
        self.backend.reconnect_gmail()

    def _disconnect_gmail(self):
        if QMessageBox.question(self, "Disconnect Gmail", "Disconnect AURORA from Gmail? Google will revoke its "
                                "access and the sign-in is deleted from this PC.") != QMessageBox.Yes:
            return
        from aurora.network import gate
        gate.approve("Gmail")                     # to ask Google to revoke AURORA's access
        self.backend.run_io(lambda: self._gmail_auth().disconnect(), lambda message: self._refresh_gmail(message),
                            lambda error: self._refresh_gmail(f"Couldn't disconnect: {error}"))

    def on_shown(self):
        self.model.setCurrentText(settings.DEFAULT_MODEL)
