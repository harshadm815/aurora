"""
AURORA in the Windows notification area (system tray).

Menu: Open AURORA · Start AURORA · Pause AURORA · Settings · Exit.
Double-click (or single click) the icon to open the window. The tooltip
and the enabled menu items follow AURORA's real state.
"""

from pathlib import Path

from PySide6.QtCore import QObject, Signal
from PySide6.QtGui import QAction, QIcon
from PySide6.QtWidgets import QMenu, QSystemTrayIcon

STATE_TEXT = {
    "starting": "starting…",
    "running": "online",
    "paused": "paused (model unloaded)",
    "failed": "couldn't start",
    "stopped": "stopped",
}


class Tray(QObject):

    open_requested = Signal()
    settings_requested = Signal()
    exit_requested = Signal()

    def __init__(self, backend, icon: QIcon, parent=None):
        super().__init__(parent)
        self.backend = backend
        self.icon = QSystemTrayIcon(icon, parent)
        self._told_about_tray = False

        menu = QMenu()
        self.open_action = QAction("Open AURORA", menu)
        self.start_action = QAction("Start AURORA", menu)
        self.pause_action = QAction("Pause AURORA", menu)
        self.settings_action = QAction("Settings", menu)
        self.exit_action = QAction("Exit", menu)
        font = self.open_action.font()
        font.setBold(True)
        self.open_action.setFont(font)

        self.open_action.triggered.connect(self.open_requested)
        self.start_action.triggered.connect(backend.resume)
        self.pause_action.triggered.connect(backend.pause)
        self.settings_action.triggered.connect(self.settings_requested)
        self.exit_action.triggered.connect(self.exit_requested)

        menu.addAction(self.open_action)
        menu.addSeparator()
        menu.addAction(self.start_action)
        menu.addAction(self.pause_action)
        menu.addSeparator()
        menu.addAction(self.settings_action)
        menu.addSeparator()
        menu.addAction(self.exit_action)
        self.menu = menu
        self.icon.setContextMenu(menu)
        self.icon.activated.connect(self._activated)

        backend.state_changed.connect(self.update_state)
        self.update_state(backend.state)
        # Background sensor watching: alerts as Windows notifications (if switched on).
        self.notified: list[str] = []
        backend.sensor_alert.connect(self.sensor_alert)
        # Reminders and scheduled tasks are always shown (you asked for them).
        backend.reminder_due.connect(lambda data: self.notify("AURORA: reminder", f"⏰ {data.get('text', '')}"))
        backend.reminders_missed.connect(self.missed)
        backend.email_report_ready.connect(lambda report: self.notify(
            "AURORA: your email report", report.headline() + " Ask \"email report\" in Chat to read it."))
        backend.phone_file.connect(lambda path, device: self.notify(
            "AURORA: from your phone", f"📎 {Path(path).name} is in Documents › {Path(path).parent.name}"))
        backend.task_ran.connect(self.task_ran)
        # Gmail's weekly sign-in end: clicking the notification starts the reconnect in the browser.
        self._on_click = None
        self.icon.messageClicked.connect(self._message_clicked)
        backend.gmail_signin_ending.connect(self.gmail_signin_ending)
        backend.gmail_reconnected.connect(lambda ok, message: self.notify("AURORA: Gmail", message, warning=not ok))
        backend.developer.finished.connect(lambda task_id, status: self.notify(
            "AURORA: self-development", {
                "review": f"Task #{task_id} is ready for you to read on the Develop page (nothing has run). Then "
                          "Test and apply, or Reject.",
                "applied": f"Task #{task_id} passed its tests and was applied. Rebuild AURORA to use it (Develop page).",
                "refused": f"Task #{task_id} touched a protected area, so the change was thrown away.",
            }.get(status, f"Task #{task_id} didn't work out: see the Develop page."),
            warning=status not in ("review", "applied")))
        backend.alert_raised.connect(lambda text, rang: self.notify(
            "AURORA: calling your phone" if rang else "AURORA: needs your attention", text, warning=True))

    def gmail_signin_ending(self, ends_at: float, ended: bool) -> None:
        from datetime import datetime
        when = datetime.fromtimestamp(ends_at).strftime("%a %d %b, %H:%M")
        text = ("Google ended AURORA's Gmail sign-in." if ended else f"AURORA's Gmail sign-in ends {when}.")
        self.notify("AURORA: reconnect Gmail", text + " Click here to reconnect (one sign-in in your browser), "
                    "or use Settings → Gmail → Reconnect.", warning=True, on_click=self.backend.reconnect_gmail)

    def _message_clicked(self) -> None:
        action, self._on_click = self._on_click, None
        if action is not None:
            action()

    def notify(self, title: str, message: str, warning: bool = False, on_click=None) -> None:
        self._on_click = on_click                 # a click acts on the latest notification only
        message = message[:250]
        self.notified.append(message)
        self.icon.showMessage(title, message, QSystemTrayIcon.Warning if warning else QSystemTrayIcon.Information,
                              8000)

    def missed(self, reminders: list) -> None:
        if reminders:
            lines = "; ".join(f"{item.get('due', '')[11:16]} {item.get('text', '')}" for item in reminders)
            self.notify("AURORA: missed reminders", f"While AURORA was closed: {lines}", warning=True)

    def task_ran(self, data: dict) -> None:
        state = {True: "done", False: "failed", None: "skipped"}[data.get("success")]
        self.notify(f"AURORA: scheduled task {data.get('id')} {state}", str(data.get("message", "")),
                    warning=data.get("success") is not True)

    def sensor_alert(self, alert: dict):
        from aurora.config import settings

        if not settings.SENSOR_NOTIFICATIONS:
            return
        message = str(alert.get("message", ""))[:250]
        self.notified.append(message)
        self.icon.showMessage("AURORA: room sensors", message, QSystemTrayIcon.Warning, 8000)

    @staticmethod
    def available() -> bool:
        return QSystemTrayIcon.isSystemTrayAvailable()

    def show(self):
        self.icon.show()

    def hide(self):
        self.icon.hide()

    def update_state(self, state: str):
        self.icon.setToolTip(f"AURORA: {STATE_TEXT.get(state, state)}")
        self.start_action.setEnabled(state in ("paused", "failed"))
        self.pause_action.setEnabled(state == "running")

    def _activated(self, reason):
        if reason in (QSystemTrayIcon.Trigger, QSystemTrayIcon.DoubleClick):
            self.open_requested.emit()

    def tell_once(self):
        """The first time the window goes to the tray, say where AURORA went."""
        if not self._told_about_tray:
            self._told_about_tray = True
            self.icon.showMessage("AURORA is still running",
                                  "AURORA is in the notification area. Right-click its icon for options.",
                                  QSystemTrayIcon.Information, 4000)
