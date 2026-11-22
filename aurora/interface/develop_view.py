"""
Develop: AURORA improves its own code through Claude Code, inside the fence, with your approval.

Ask for a change; Claude Code makes it in a separate copy of the code; the fence and the capability
scan check it without running it; you read what changed (flags in red), then Test and apply, or
Reject. Nothing AURORA writes runs before your yes. AURORA's own suggestions (from errors in its log)
wait for your Start. After applying, "Rebuild and restart" makes the new AURORA.
"""

from __future__ import annotations

from datetime import datetime

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QHBoxLayout, QListWidget, QListWidgetItem, QMessageBox, QPlainTextEdit, QPushButton,
    QSplitter, QWidget, QVBoxLayout,
)

import html as _html_module

from aurora.interface.components.base_view import BaseView
from aurora.interface.components.widgets import Panel, label

STATUS = {
    "suggested": "💡 AURORA suggests",
    "queued": "⏳ waiting",
    "working": "🛠 Claude Code is working",
    "review": "👀 read it, then Test and apply",
    "testing": "🧪 testing (after your yes)",
    "applied": "✔ applied",
    "refused": "⛔ touched a protected area",
    "failed": "✖ failed",
    "rejected": "✖ rejected",
}


def _html(text: str) -> str:
    return _html_module.escape(str(text)).replace("\n", "<br>")


class DevelopView(BaseView):
    title = "Develop"
    subtitle = "AURORA improves itself with Claude Code: inside the fence, with your approval"
    nav_icon = "🛠"

    def __init__(self, backend, parent=None):
        super().__init__(backend, parent)
        self.developer = backend.developer
        self.selected: int | None = None

        ask = Panel("Ask for a change")
        self.request = QPlainTextEdit()
        self.request.setPlaceholderText("What should AURORA change about itself? e.g. \"In the weather answer, also say "
                                        "the humidity.\" Protected areas (permissions, internet, Gmail, the phone link, "
                                        "alerts, settings, the build) can't be changed.")
        self.request.setMaximumHeight(110)
        ask.add(self.request)
        row = QHBoxLayout()
        self.auto_apply = QCheckBox("Apply by itself if it only changes documentation (no code)")
        self.auto_apply.setToolTip("Changes with code always wait for you to read them: code AURORA writes runs with "
                                   "your Windows rights, so nothing runs before your yes.")
        self.start_button = QPushButton("Start")
        self.start_button.setObjectName("Primary")
        self.start_button.clicked.connect(self._ask)
        row.addWidget(self.auto_apply)
        row.addStretch(1)
        row.addWidget(self.start_button)
        ask.add_layout(row)
        self.state = label("", "Faint", wrap=True)
        ask.add(self.state)
        self.body.addWidget(ask)

        tasks = Panel("Tasks")
        split = QSplitter(Qt.Horizontal)
        self.list = QListWidget()
        self.list.currentItemChanged.connect(lambda item, _: self._show(item.data(Qt.UserRole) if item else None))
        split.addWidget(self.list)
        detail = QWidget()
        column = QVBoxLayout(detail)
        column.setContentsMargins(8, 0, 0, 0)
        self.info = label("Choose a task.", None, wrap=True)
        self.info.setTextFormat(Qt.RichText)
        self.info.setTextInteractionFlags(Qt.TextSelectableByMouse)
        column.addWidget(self.info)
        buttons = QHBoxLayout()
        self.go_button = QPushButton("Start this")
        self.go_button.clicked.connect(lambda: self._act("start"))
        self.diff_button = QPushButton("Show the change")
        self.diff_button.clicked.connect(self._diff)
        self.apply_button = QPushButton("Test and apply")
        self.apply_button.setToolTip("After you've read the change: runs AURORA's tests on it (about 30 minutes), "
                                     "then merges it if they pass.")
        self.apply_button.setObjectName("Primary")
        self.apply_button.clicked.connect(lambda: self._act("apply"))
        self.reject_button = QPushButton("Reject")
        self.reject_button.setObjectName("Danger")
        self.reject_button.clicked.connect(lambda: self._act("reject"))
        for button in (self.go_button, self.diff_button, self.apply_button, self.reject_button):
            buttons.addWidget(button)
        buttons.addStretch(1)
        column.addLayout(buttons)
        self.changes = QPlainTextEdit()
        self.changes.setReadOnly(True)
        self.changes.setPlaceholderText("The change, line by line, appears here.")
        self.changes.setMinimumHeight(260)
        column.addWidget(self.changes, 1)
        split.addWidget(detail)
        split.setSizes([280, 620])
        tasks.add(split)
        self.body.addWidget(tasks)

        rebuild_row = QHBoxLayout()
        self.rebuild_button = QPushButton("Rebuild and restart AURORA")
        self.rebuild_button.setToolTip("Closes AURORA, builds the new version with the applied changes (a few "
                                       "minutes) and starts it again in the notification area.")
        self.rebuild_button.clicked.connect(self._rebuild)
        rebuild_row.addWidget(self.rebuild_button)
        rebuild_row.addStretch(1)
        self.body.addLayout(rebuild_row)
        self.body.addWidget(label("Uses your Claude plan. Claude Code reads AURORA's committed code (never your "
                                  "settings or data) and can only edit files in a separate copy: no commands, no web. "
                                  "The fence is checked on the actual change and again before merging; nothing it wrote "
                                  "runs before you press Test and apply. Docs/SELF_DEVELOPMENT.md.", "Faint", wrap=True))
        self.developer.changed.connect(self.refresh)
        self.refresh()

    # ------------------------------------------------------------------ showing

    def on_shown(self):
        self.developer.refresh_sign_in()                   # in the background; refresh() shows the result
        self.refresh()

    def refresh(self):
        tasks = sorted(self.developer.store.all(), key=lambda t: t.id, reverse=True)
        self.list.blockSignals(True)
        self.list.clear()
        for task in tasks:
            item = QListWidgetItem(f"#{task.id}  {STATUS.get(task.status, task.status)}\n{task.request[:70]}")
            item.setData(Qt.UserRole, task.id)
            self.list.addItem(item)
            if task.id == self.selected:
                self.list.setCurrentItem(item)
        self.list.blockSignals(False)
        self.rebuild_button.setVisible(self.developer.rebuild_needed)
        ok, why = self.developer.ready()
        self.start_button.setEnabled(ok)
        if not ok:
            self.state.setText(why)
        self._show(self.selected)

    def _show(self, task_id):
        self.selected = task_id
        task = self.developer.store.get(task_id) if task_id is not None else None
        for button in (self.go_button, self.diff_button, self.apply_button, self.reject_button):
            button.setEnabled(False)
        if task is None:
            self.info.setText("Choose a task.")
            return
        lines = [f"#{task.id}: {task.request}",
                 f"{STATUS.get(task.status, task.status)} · {'your request' if task.source == 'you' else 'AURORA suggested it'}"
                 f"{' · applies itself if all is well' if task.may_apply_itself else ''} · "
                 f"{datetime.fromtimestamp(task.updated):%d %b %H:%M}"]
        if task.summary:
            lines.append(f"What Claude Code did: {task.summary}")
        if task.files:
            lines.append("Files: " + ", ".join(task.files[:20]))
        if task.flags:
            lines.append("<span style='color:#ef4444'>Read these lines closely (they could reach past the fence when "
                         "they run):</span><br>" + "<br>".join(f"• {_html(f)}" for f in task.flags[:30]))
        elif task.status == "review":
            lines.append("The capability scan found nothing on its list. It's a reading aid, not a guarantee: still "
                         "read the change.")
        if task.tests:
            lines.append(f"Tests: {task.tests}")
        if task.problem:
            lines.append(f"Problem: {task.problem}")
        self.info.setText("<br><br>".join(line if line.startswith("<span") else _html(line) for line in lines))
        self.go_button.setEnabled(task.status in ("suggested", "failed", "refused") and not self.developer.busy)
        self.diff_button.setEnabled(task.status in ("review", "failed") and bool(task.branch))
        self.apply_button.setEnabled(task.status == "review" and not self.developer.busy)
        self.reject_button.setEnabled(task.status in ("suggested", "review", "failed", "queued"))

    # ------------------------------------------------------------------ actions

    def _ask(self):
        text = self.request.toPlainText().strip()
        if not text:
            self.state.setText("Write what AURORA should change first.")
            return
        ok, why = self.developer.ready()
        if not ok:
            self.state.setText(why)
            return
        task = self.developer.ask(text, auto_apply=self.auto_apply.isChecked())
        self.request.clear()
        self.auto_apply.setChecked(False)
        self.selected = task.id
        self.state.setText(f"Task #{task.id} started. Claude Code takes a few minutes; you'll get a notification when "
                           "the change is ready for you to read.")
        self.refresh()

    def _act(self, action: str):
        if self.selected is None:
            return
        if action == "start":
            self.developer.start(self.selected)
        elif action == "reject":
            self.developer.reject(self.selected)
            self.changes.clear()
        elif action == "apply":
            if QMessageBox.question(self, "Test and apply", "Have you read the change? Its code will now run (AURORA's "
                                    "tests, about 30 minutes) and, if they pass, it's merged into AURORA's code. It "
                                    "takes effect when AURORA is rebuilt.") != QMessageBox.Yes:
                return
            started = self.developer.test_and_apply(self.selected)
            self.state.setText("Testing… you'll get a notification when it's done." if started else
                               "Wait until the current task has finished.")
        self.refresh()

    def _diff(self):
        if self.selected is None:
            return
        self.changes.setPlainText("Loading…")
        task_id = self.selected
        self.backend.run_io(lambda: self.developer.diff(task_id),
                            lambda text: self.changes.setPlainText(text or "No change to show."),
                            lambda error: self.changes.setPlainText(f"Couldn't show the change: {error}"))

    def _rebuild(self):
        from aurora.develop import rebuild
        if not rebuild.possible():
            self.state.setText("Rebuilding needs AURORA's Python environment (.venv) on this PC.")
            return
        if self.developer.busy:
            self.state.setText("Wait until the current task has finished.")
            return
        if QMessageBox.question(self, "Rebuild and restart", "Close AURORA now, build the new version and start it "
                                "again? It takes a few minutes.") != QMessageBox.Yes:
            return
        rebuild.launch()
        QApplication.instance().quit()
