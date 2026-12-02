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
    assert public == {"entries", "context_lines", "phone_copy", "phone_entries"}   # nothing that writes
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


# --- Found in review (2026-11-23) ---------------------------------------------------------------

def test_showing_the_entries_doesnt_keep_it_unlocked():
    clock = Clock()
    session = Vault(clock=clock).set_pin("4821")
    for _ in range(100):                                          # the panel refreshing every 10 s
        clock.now += 10
        if session.open:
            session.entries()
    assert not session.open                                       # locked after 5 minutes without use
    with pytest.raises(VaultError, match="Locked"):
        session.add("x")


def test_your_actions_do_keep_it_open():
    clock = Clock()
    session = Vault(clock=clock).set_pin("4821")
    for _ in range(10):
        clock.now += vault_module.SESSION_SECONDS - 10
        session.add("note")
    assert session.open


def test_an_unreadable_file_is_never_treated_as_empty():
    from aurora.config import settings
    Vault().set_pin("4821").add("precious")
    settings.VAULT_FILE.write_bytes(b"not decryptable")           # damaged, or Windows can't decrypt it
    with pytest.raises(VaultError, match="couldn't be read"):
        Vault().set_pin("1111")                                   # no "fresh start" over your data
    assert settings.VAULT_FILE.read_bytes() == b"not decryptable"
    assert VaultReader().context_lines() == []                    # AURORA sees nothing, and saves nothing


def test_a_session_can_only_come_from_the_pin():
    from aurora.memory.vault import VaultSession, _Data
    with pytest.raises(VaultError, match="PIN"):
        VaultSession(_Data())


def test_aurora_stops_seeing_a_deleted_entry_at_once():
    session = Vault().set_pin("4821")
    entry = session.add("old secret")
    reader = VaultReader()
    assert reader.context_lines() == ["old secret"]
    session.delete(entry.id)
    assert reader.context_lines() == []
    session.add("new")
    Vault().erase()
    assert reader.context_lines() == []


def test_the_secure_memory_reaches_answers_even_with_learning_off(memory, fake_provider):
    from aurora.brain.brain import Brain
    from aurora.kernel.engine import AuroraEngine
    Vault().set_pin("4821").add("I'm allergic to penicillin")
    engine = AuroraEngine(Brain(fake_provider), memory=memory)
    engine.start()
    engine.permissions.revoke("AutoMemory", "memory.write")               # you switched learning off
    assert not engine.auto_memory_enabled
    engine.process_message("what medicine is safe for a sore throat?")
    assert "penicillin" in str(fake_provider.calls[-1])


# --- A read-only copy on the phone (0.64.0) -----------------------------------------------------

def test_only_you_unlocked_can_allow_a_phone_copy():
    clock = Clock()
    vault = Vault(clock=clock)
    session = vault.set_pin("4821")
    session.add("My blood group is O+")
    reader = VaultReader()
    assert not reader.phone_copy() and not session.phone_copy()        # off until you switch it on
    session.set_phone_copy(True)
    assert reader.phone_copy() and session.phone_copy()
    assert not hasattr(reader, "set_phone_copy")                       # AURORA's side can't change it
    session.lock()
    with pytest.raises(VaultError, match="Locked"):
        session.set_phone_copy(False)
    assert VaultReader().phone_copy()
    vault.unlock("4821").set_phone_copy(False)
    assert not reader.phone_copy()


def test_the_phone_copy_flag_is_kept_encrypted_and_goes_with_an_erase():
    from aurora.config import settings
    vault = Vault()
    vault.set_pin("4821").set_phone_copy(True)
    assert b"phone_copy" not in settings.VAULT_FILE.read_bytes()
    vault.erase()
    assert not VaultReader().phone_copy()


def test_an_unreadable_file_means_no_phone_copy():
    from aurora.config import settings
    Vault().set_pin("4821").set_phone_copy(True)
    settings.VAULT_FILE.write_bytes(b"not decryptable")
    assert not VaultReader().phone_copy() and VaultReader().entries() == ()


def test_the_phone_is_told_when_the_file_cant_be_read_not_that_the_copy_is_off():
    # A file McAfee holds for a moment mustn't make the phone delete its copy: "couldn't read" isn't "off".
    from aurora.config import settings
    session = Vault().set_pin("4821")
    session.add("My blood group is O+")
    reader = VaultReader()
    assert reader.phone_entries() is None                               # off: the phone deletes its copy
    session.set_phone_copy(True)
    assert [e.text for e in reader.phone_entries()] == ["My blood group is O+"]
    good = settings.VAULT_FILE.read_bytes()
    settings.VAULT_FILE.write_bytes(b"not decryptable")
    fresh = VaultReader()
    assert fresh.entries() == ()                                        # AURORA's answers: just nothing
    with pytest.raises(VaultError):
        fresh.phone_entries()                                           # even after a failed read was kept
    settings.VAULT_FILE.write_bytes(good)
    vault_module._generation += 1
    assert [e.text for e in fresh.phone_entries()] == ["My blood group is O+"]


def test_the_panel_offers_the_phone_copy_only_while_unlocked(qapp):
    from aurora.interface.vault_panel import VaultPanel
    Vault().set_pin("4821").add("secret thing")
    panel = VaultPanel()
    assert panel.phone_copy.isHidden()
    panel.session = Vault().unlock("4821")
    panel.refresh()
    assert not panel.phone_copy.isHidden() and not panel.phone_copy.isChecked()
    panel.phone_copy.setChecked(True)                                  # you tick it
    assert VaultReader().phone_copy()
    panel.lock()
    assert panel.phone_copy.isHidden()
    panel.session = Vault().unlock("4821")
    panel.refresh()
    assert panel.phone_copy.isChecked()
    panel.phone_copy.setChecked(False)
    assert not VaultReader().phone_copy()
