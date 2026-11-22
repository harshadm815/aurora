"""Your secure memory (aurora/memory/vault.py): only you change it, with your PIN; AURORA only reads it."""

import inspect

import pytest

from aurora.memory import vault as vault_module
from aurora.memory.vault import Vault, VaultError, VaultReader


class Clock:
    def __init__(self):
        self.now = 1_000_000.0

    def __call__(self):
        return self.now


def test_set_a_pin_unlock_and_change_things():
    clock = Clock()
    vault = Vault(clock=clock)
    assert not vault.has_pin
    session = vault.set_pin("4821")
    entry = session.add("I'm allergic to penicillin")
    assert [e.text for e in session.entries()] == ["I'm allergic to penicillin"]
    assert session.edit(entry.id, "I'm allergic to penicillin and peanuts")
    assert session.delete(entry.id) and session.entries() == []
    with pytest.raises(VaultError):
        vault.set_pin("9999")                                     # a second "first" PIN isn't possible


def test_the_session_locks_itself():
    clock = Clock()
    session = Vault(clock=clock).set_pin("4821")
    clock.now += vault_module.SESSION_SECONDS + 1
    with pytest.raises(VaultError, match="Locked"):
        session.add("x")


def test_wrong_pins_lock_it_for_longer_each_time():
    clock = Clock()
    vault = Vault(clock=clock)
    vault.set_pin("4821")
    for _ in range(vault_module.MAX_FAILURES):
        with pytest.raises(VaultError, match="isn't right"):
            vault.unlock("0000")
    with pytest.raises(VaultError, match="Too many"):
        vault.unlock("4821")                                       # even the right PIN waits
    clock.now += vault_module.FIRST_LOCKOUT + 1
    for _ in range(vault_module.MAX_FAILURES):
        with pytest.raises(VaultError):
            vault.unlock("1111")
    assert vault.locked_for() > vault_module.FIRST_LOCKOUT        # doubled
    clock.now += 10 * vault_module.FIRST_LOCKOUT
    assert vault.unlock("4821").open


def test_the_pin_and_entries_are_never_stored_in_the_clear():
    from aurora.config import settings
    Vault().set_pin("4821").add("My passport number is in the blue folder")
    raw = settings.VAULT_FILE.read_bytes()
    assert b"4821" not in raw and b"passport" not in raw


def test_aurora_can_read_but_has_no_way_to_write():
    session = Vault().set_pin("4821")
    session.add("My daughter's birthday is 12 March")
    reader = VaultReader()
    assert reader.context_lines() == ["My daughter's birthday is 12 March"]
    public = {name for name, _ in inspect.getmembers(reader) if not name.startswith("_")}
    assert public == {"entries", "context_lines"}                 # nothing that writes
    entry = reader.entries()[0]
    with pytest.raises(Exception):
        entry.text = "changed"                                     # frozen copies


def test_the_secure_memory_reaches_aurora_s_answers(memory):
    from aurora.memory.auto import VAULT_HEADER, AutoMemory
    Vault().set_pin("4821").add("I'm vegetarian")
    context = AutoMemory(memory).context_message("what should I cook tonight?")
    assert context and VAULT_HEADER in context["content"] and "I'm vegetarian" in context["content"]


def test_chat_remember_and_forget_never_touch_it(memory):
    from aurora.tool_plugins.memory_tools import ForgetTool, RememberTool
    session = Vault().set_pin("4821")
    session.add("I'm vegetarian")
    RememberTool(memory).execute(content="I am vegetarian")
    ForgetTool(memory).execute(query="vegetarian")
    assert VaultReader().context_lines() == ["I'm vegetarian"]


def test_forgetting_the_pin_means_erasing():
    vault = Vault()
    vault.set_pin("4821").add("x")
    vault.erase()
    assert not vault.has_pin and VaultReader().context_lines() == []


def test_self_development_can_never_change_it():
    from aurora.develop import fence
    for path in ("aurora/memory/vault.py", "aurora/memory/auto.py", "aurora/interface/vault_panel.py",
                 "Tests/test_vault.py", "aurora/memory/vault/__init__.py"):
        assert not fence.allowed(path), path


def test_the_memory_page_panel_starts_locked(qapp):
    from aurora.interface.vault_panel import VaultPanel
    Vault().set_pin("4821").add("secret thing")
    panel = VaultPanel()
    assert not panel.unlocked and panel.list.count() == 0 and "Locked" in panel.status.text()
    panel.session = Vault().unlock("4821")
    panel.refresh()
    assert panel.list.count() == 1
    panel.lock()
    assert panel.list.count() == 0


@pytest.fixture(scope="module")
def qapp():
    from PySide6.QtWidgets import QApplication
    return QApplication.instance() or QApplication([])
