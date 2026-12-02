"""
The secure memory on the Memory page: locked until you enter your PIN; then you see, add, edit and
delete entries (AURORA only reads them). Locks again after 5 minutes without use, or when you leave the page.
While unlocked you can also choose to keep a read-only copy on your phone (for AURORA there while the PC is away).
"""

from __future__ import annotations

from datetime import datetime

from PySide6.QtCore import Qt, QTimer
from PySide6.QtWidgets import (
    QCheckBox, QHBoxLayout, QInputDialog, QLineEdit, QListWidget, QListWidgetItem, QMessageBox, QPushButton,
)

from aurora.interface.components.widgets import Panel, label
from aurora.memory.vault import Vault, VaultError, VaultSession


class VaultPanel(Panel):
    def __init__(self, parent=None, vault: Vault | None = None):
        super().__init__("🔒 Secure memory: only you can change it", parent)
        self.vault = vault or Vault()
        self.session: VaultSession | None = None
        self.status = self.add(label("", "Faint", wrap=True))
        self.list = QListWidget()
        self.list.setMinimumHeight(140)
        self.add(self.list)
        row = QHBoxLayout()
        self.unlock_button = QPushButton("Unlock…")
        self.unlock_button.clicked.connect(self._unlock)
        self.add_button = QPushButton("Add…")
        self.add_button.clicked.connect(self._add)
        self.edit_button = QPushButton("Edit…")
        self.edit_button.clicked.connect(self._edit)
        self.delete_button = QPushButton("Delete")
        self.delete_button.setObjectName("Danger")
        self.delete_button.clicked.connect(self._delete)
        self.lock_button = QPushButton("Lock")
        self.lock_button.clicked.connect(self.lock)
        self.pin_button = QPushButton("Change PIN…")
        self.pin_button.clicked.connect(self._change_pin)
        self.forgot_button = QPushButton("Forgot PIN…")
        self.forgot_button.clicked.connect(self._forgot)
        for button in (self.unlock_button, self.add_button, self.edit_button, self.delete_button, self.lock_button,
                       self.pin_button, self.forgot_button):
            row.addWidget(button)
        row.addStretch(1)
        self.add_layout(row)
        self.phone_copy = QCheckBox("Keep a read-only copy on my phone")
        self.phone_copy.setToolTip("The phone gets a copy the next time it connects, keeps it encrypted, and shows it "
                                   "only after your phone's screen lock. AURORA on the phone may read it but can't "
                                   "change it. Switch this off and the phone deletes its copy when it next connects.")
        self.phone_copy.toggled.connect(self._phone_copy_changed)
        self.phone_copy.setVisible(False)                 # shown only while unlocked
        self.add(self.phone_copy)
        self.add(label("AURORA reads these and uses them in its answers, but it has no way to change them: not in "
                       "Chat, not by learning, not through self-development. Encrypted for your Windows account.",
                       "Faint", wrap=True))
        self.timer = QTimer(self, interval=10_000, timeout=self.refresh)
        self.refresh()

    # ------------------------------------------------------------------ state

    @property
    def unlocked(self) -> bool:
        return self.session is not None and self.session.open

    def refresh(self):
        try:
            has_pin = self.vault.has_pin
        except VaultError as error:
            self.status.setText(str(error))
            return
        if self.session is not None and not self.session.open:
            self.session = None
        self.list.clear()
        if self.unlocked:
            self.timer.start()
            try:
                entries = self.session.entries()
            except VaultError as error:
                self.session = None
                self.status.setText(str(error))
                return self.refresh()
            for entry in entries:
                item = QListWidgetItem(f"{entry.text}    ·  {datetime.fromtimestamp(entry.updated):%d %b %Y}")
                item.setData(Qt.UserRole, entry.id)
                self.list.addItem(item)
            self.status.setText(f"Unlocked: {len(entries)} entr{'y' if len(entries) == 1 else 'ies'}. Locks after 5 "
                                "minutes without use.")
        else:
            self.timer.stop()
            self.status.setText("Locked. Unlock with your PIN to see or change it." if has_pin else
                                "Not set up yet. Choose a PIN to start (4 or more characters; there's no way to "
                                "recover it, only to erase and start again).")
        self.unlock_button.setText("Unlock…" if has_pin else "Set a PIN…")
        self.unlock_button.setVisible(not self.unlocked)
        for button in (self.add_button, self.edit_button, self.delete_button, self.lock_button, self.pin_button):
            button.setVisible(self.unlocked)
        on = False
        if self.unlocked:
            try:
                on = self.session.phone_copy()
            except VaultError:
                on = False
        self.phone_copy.blockSignals(True)
        self.phone_copy.setChecked(on)
        self.phone_copy.blockSignals(False)
        self.phone_copy.setVisible(self.unlocked)
        self.forgot_button.setVisible(has_pin and not self.unlocked)

    def lock(self):
        if self.session is not None:
            self.session.lock()
        self.session = None
        self.refresh()

    # ------------------------------------------------------------------ actions

    def _pin(self, title: str, prompt: str) -> str | None:
        text, ok = QInputDialog.getText(self, title, prompt, QLineEdit.Password)
        return text if ok else None

    def _unlock(self):
        try:
            if not self.vault.has_pin:
                first = self._pin("Secure memory", "Choose a PIN (4 or more characters):")
                if first is None:
                    return
                again = self._pin("Secure memory", "The same PIN again:")
                if again is None:
                    return
                if first != again:
                    self.status.setText("The two PINs were different. Nothing was set.")
                    return
                self.session = self.vault.set_pin(first)
            else:
                pin = self._pin("Secure memory", "Your PIN:")
                if pin is None:
                    return
                self.session = self.vault.unlock(pin)
        except VaultError as error:
            self.status.setText(str(error))
            return
        self.refresh()

    def _selected(self) -> int | None:
        item = self.list.currentItem()
        return item.data(Qt.UserRole) if item else None

    def _act(self, action):
        try:
            action()
        except VaultError as error:
            QMessageBox.information(self, "Secure memory", str(error))
        self.refresh()

    def _add(self):
        text, ok = QInputDialog.getMultiLineText(self, "Add to secure memory", "What should AURORA always know?")
        if ok and text.strip():
            self._act(lambda: self.session.add(text))

    def _edit(self):
        entry_id = self._selected()
        if entry_id is None or not self.unlocked:
            return
        current = next((e.text for e in self.session.entries() if e.id == entry_id), "")
        text, ok = QInputDialog.getMultiLineText(self, "Edit", "Change it to:", current)
        if ok and text.strip():
            self._act(lambda: self.session.edit(entry_id, text))

    def _delete(self):
        entry_id = self._selected()
        if entry_id is None:
            return
        if QMessageBox.question(self, "Delete", "Delete this entry from your secure memory?") == QMessageBox.Yes:
            self._act(lambda: self.session.delete(entry_id))

    def _phone_copy_changed(self, on: bool):
        if not self.unlocked:
            self.refresh()
            return
        self._act(lambda: self.session.set_phone_copy(on))

    def _change_pin(self):
        first = self._pin("Change PIN", "New PIN (4 or more characters):")
        if first is None:
            return
        if self._pin("Change PIN", "The new PIN again:") != first:
            self.status.setText("The two PINs were different. The PIN wasn't changed.")
            return
        self._act(lambda: self.session.change_pin(first))

    def _forgot(self):
        if QMessageBox.warning(self, "Forgot PIN", "There's no way to recover the PIN. The only way out is to ERASE "
                               "your whole secure memory and start again. Erase it now?",
                               QMessageBox.Yes | QMessageBox.No, QMessageBox.No) == QMessageBox.Yes:
            self.vault.erase()
            self.session = None
            self.refresh()
