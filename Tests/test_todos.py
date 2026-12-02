"""Your to-do list (aurora/automation/todos.py), the To-do tool and its routing, and the Knowledge Centre tab."""

from pathlib import Path

import pytest

from aurora.automation import todos as todos_module
from aurora.automation.todos import KEPT, TodoError, TodoFull, TodoStore
from aurora.routing.intent import Intent
from aurora.routing.router import IntentRouter
from aurora.tool_plugins.todos import TodoTool


class Clock:
    def __init__(self):
        self.now = 1_000_000.0

    def __call__(self):
        self.now += 1                       # every change a moment later
        return self.now


# --- The store ------------------------------------------------------------------------------

def test_add_tick_and_delete():
    store = TodoStore(clock=Clock())
    milk = store.add("buy milk")
    assert todos_module.UID.match(milk["uid"]) and milk["done"] is False
    bank = store.add("call the bank")
    assert [i["text"] for i in store.items()] == ["call the bank", "buy milk"]       # newest first
    assert store.set_done(milk["uid"], True) is True
    assert [i["text"] for i in store.items()] == ["call the bank", "buy milk"]       # not done first
    store.set_done(bank["uid"], True)
    assert [i["text"] for i in store.items()] == ["call the bank", "buy milk"]       # then the newest
    assert store.delete(milk["uid"]) is True and store.delete(milk["uid"]) is False
    assert store.set_done("t-0000000000000000", True) is False
    assert [i["text"] for i in store.items()] == ["call the bank"]


def test_the_same_uid_twice_is_kept_once():
    store = TodoStore()
    first = store.add("buy milk", uid="t-0123456789abcdef")
    again = store.add("buy MILK!", uid="t-0123456789abcdef")
    assert again == first and len(store.items()) == 1
    with pytest.raises(TodoError):
        store.add("x", uid="../../evil")


def test_text_is_one_clean_line_and_not_too_long():
    store = TodoStore()
    item = store.add("buy‮ milk\n\nand  eggs" + "x" * 400)
    assert "‮" not in item["text"] and "\n" not in item["text"]
    assert item["text"].startswith("buy milk and eggs") and len(item["text"]) == todos_module.MAX_TEXT
    with pytest.raises(TodoError):
        store.add("   ")


def test_the_list_has_a_limit(monkeypatch):
    monkeypatch.setattr(todos_module, "MAX_ITEMS", 2)
    store = TodoStore()
    store.add("one")
    store.add("two")
    with pytest.raises(TodoFull):
        store.add("three")


def test_the_newer_change_on_the_pc_stays():
    clock = Clock()
    store = TodoStore(clock=clock)
    item = store.add("water the plants")
    store.set_done(item["uid"], True)                                 # ticked on the PC
    ticked_at = store.items()[0]["updated"]
    assert store.set_done(item["uid"], False, changed_at=ticked_at - 10) == KEPT
    assert store.delete(item["uid"], changed_at=ticked_at - 10) == KEPT
    assert store.items()[0]["done"] is True
    assert store.set_done(item["uid"], False, changed_at=ticked_at + 10) is True
    assert store.delete(item["uid"], changed_at=clock.now + 10) is True


def test_an_add_from_the_phone_keeps_the_time_it_was_made():
    # The phone added "milk" at 500 and ticked it at 510; both reach the PC at 1000. The add is stamped
    # 500, not 1000, so the tick is newer and stays.
    store = TodoStore(clock=lambda: 1000.0)
    milk = store.add("milk", uid="t-0123456789abcdef", changed_at=500)
    assert milk["updated"] == milk["created"] == 500
    assert store.set_done(milk["uid"], True, changed_at=510) is True
    assert store.items()[0]["done"] is True and store.items()[0]["updated"] == 510
    assert store.set_done(milk["uid"], False, changed_at=520) is True        # untick, also made offline
    assert store.delete(milk["uid"], changed_at=530) is True
    assert store.items() == []


def test_a_time_from_the_phone_is_never_later_than_now():
    store = TodoStore(clock=lambda: 1000.0)
    item = store.add("bread", changed_at=5000)                                 # a phone clock running fast
    assert item["updated"] == 1000
    assert store.set_done(item["uid"], True, changed_at=float("inf")) is True  # not a time: as if none came
    assert store.add("eggs", changed_at=float("nan"))["updated"] == 1000


def test_an_add_without_a_time_is_stamped_now():
    store = TodoStore(clock=lambda: 1000.0)
    assert store.add("milk")["updated"] == 1000                                # older phones send no time


def test_ticked_items_dont_fill_the_list(monkeypatch):
    monkeypatch.setattr(todos_module, "MAX_ITEMS", 3)
    clock = Clock()
    store = TodoStore(clock=clock)
    first, second = store.add("one"), store.add("two")
    store.set_done(first["uid"], True)
    store.set_done(second["uid"], True)
    store.add("three")
    store.add("four")                                       # the oldest ticked one ("one") makes room
    assert sorted(i["text"] for i in store.items()) == ["four", "three", "two"]
    store.add("five")                                       # then "two"
    assert sorted(i["text"] for i in store.items()) == ["five", "four", "three"]
    with pytest.raises(TodoFull, match="not done yet"):
        store.add("six")                                    # three not done: that is full
    assert len(store.items()) == 3


def test_find_by_words():
    store = TodoStore()
    store.add("buy milk and bread")
    store.add("buy milk")
    done = store.add("call the bank")
    store.set_done(done["uid"], True)
    assert store.find("milk")["text"] == "buy milk"                  # the shortest match
    assert store.find("bread milk")["text"] == "buy milk and bread"  # every word, any order
    assert store.find("bank") is None                                 # done items aren't offered
    assert store.find("bank", include_done=True)["text"] == "call the bank"
    assert store.find("") is None and store.find("eggs") is None


def test_find_matches_whole_words_and_never_it():
    store = TodoStore()
    store.add("submit tax return")
    store.add("buy buttermilk")
    store.add("buy milk, eggs")
    assert store.matches("it") == [] and store.matches("that") == [] and store.matches("everything") == []
    assert store.find("milk")["text"] == "buy milk, eggs"                     # not "buttermilk"
    assert sorted(i["text"] for i in store.matches("buy")) == ["buy buttermilk", "buy milk, eggs"]
    assert store.find("tax")["text"] == "submit tax return"


def test_an_unreadable_list_can_be_set_aside():
    from aurora.config import settings
    store = TodoStore()
    store.add("one")
    assert store.set_aside_unreadable() is None                              # readable: nothing changes
    settings.TODO_FILE.write_bytes(b"not decryptable")
    moved = store.set_aside_unreadable()
    assert moved.name == "todos.bin.bad" and moved.read_bytes() == b"not decryptable"
    assert store.items() == [] and store.add("two")["text"] == "two"         # a new list
    settings.TODO_FILE.write_bytes(b"again")
    assert store.set_aside_unreadable().name == "todos.bin.bad-2"            # the first one is kept


def test_stored_encrypted_and_never_overwritten_when_unreadable():
    from aurora.config import settings
    store = TodoStore()
    store.add("pick up the passport")
    assert b"passport" not in settings.TODO_FILE.read_bytes()
    settings.TODO_FILE.write_bytes(b"not decryptable")
    with pytest.raises(TodoError, match="couldn't be read"):
        store.items()
    with pytest.raises(TodoError):
        store.add("x")
    assert settings.TODO_FILE.read_bytes() == b"not decryptable"


def test_separate_stores_share_one_list():
    TodoStore().add("one")
    assert [i["text"] for i in TodoStore().items()] == ["one"]


# --- The tool -------------------------------------------------------------------------------

def test_the_tool_adds_lists_ticks_and_removes():
    tool = TodoTool()
    assert "empty" in tool.execute(action="list").message
    assert tool.execute(action="add", text="buy milk").message == "Added to your to-do list: buy milk."
    tool.execute(action="add", text="call the bank")
    listed = tool.execute(action="list").message
    assert "1. call the bank" in listed and "2. buy milk" in listed
    result = tool.execute(action="done", which="milk")
    assert result.success and "Ticked off: buy milk" in result.message
    assert "(1 done.)" in tool.execute(action="list").message
    assert tool.execute(action="undone", which="milk").success
    assert tool.execute(action="remove", which="the bank").success
    assert [i["text"] for i in tool.store.items()] == ["buy milk"]


def test_the_tool_asks_when_several_match_and_says_when_none_do():
    tool = TodoTool()
    tool.execute(action="add", text="buy milk")
    tool.execute(action="add", text="buy bread")
    several = tool.execute(action="done", which="buy")
    assert not several.success and "Which one" in several.message
    none = tool.execute(action="done", which="eggs")
    assert not none.success and "can't find" in none.message
    assert not tool.execute(action="add", text="").success
    assert tool.execute(action="done", which="buy milk").success               # exact text wins


def test_the_tool_never_picks_or_adds_it():
    tool = TodoTool()
    tool.execute(action="add", text="submit tax return")
    for action in ("remove", "done"):
        result = tool.execute(action=action, which="it")
        assert not result.success and "Which item" in result.message
    added = tool.execute(action="add", text="that")
    assert not added.success and "What should I add" in added.message
    assert [(i["text"], i["done"]) for i in tool.store.items()] == [("submit tax return", False)]


def test_everything_done():
    tool = TodoTool()
    tool.execute(action="add", text="one")
    tool.execute(action="done", which="one")
    assert "Everything on your to-do list is done" in tool.execute(action="list").message


# --- Routing --------------------------------------------------------------------------------

@pytest.fixture(scope="module")
def router():
    return IntentRouter()


@pytest.mark.parametrize("message, arguments", [
    ("add milk to my to-do list", {"action": "add", "text": "milk"}),
    ("Aurora, could you add bread to my to do list?", {"action": "add", "text": "bread"}),
    ("to-do: buy milk", {"action": "add", "text": "buy milk"}),
    ("add a task to call the bank", {"action": "add", "text": "call the bank"}),
    ("what's on my to-do list?", {"action": "list"}),
    ("show my todo list", {"action": "list"}),
    ("mark milk as done", {"action": "done", "which": "milk"}),
    ("tick off the milk", {"action": "done", "which": "milk"}),
    ("cross milk off my list", {"action": "done", "which": "milk"}),
    ("done: milk", {"action": "done", "which": "milk"}),
    ("mark milk as not done", {"action": "undone", "which": "milk"}),
    ("remove milk from my to-do list", {"action": "remove", "which": "milk"}),
])
def test_to_do_requests_reach_the_tool(router, message, arguments):
    decision = router.route(message)
    assert decision.intent is Intent.TODO and dict(decision.arguments) == arguments


@pytest.mark.parametrize("message, intent", [
    ("show my tasks", Intent.SCHEDULE),                     # scheduled tasks, as before
    ("I bought milk", Intent.CONVERSATION),                 # too vague
    ("remind me to buy milk at 6", Intent.REMINDER),
    ("remember that the milk is in the fridge", Intent.REMEMBER),
    ("what do I have today", Intent.BRIEFING),
    ("mark it as done", Intent.CONVERSATION),
    ("remove it from my to-do list", Intent.CONVERSATION),   # "it" names no item
    ("Aurora, take that off my to-do list", Intent.CONVERSATION),
    ("delete this from the task list", Intent.CONVERSATION),
    ("untick it", Intent.CONVERSATION),
    ("mark them as not done", Intent.CONVERSATION),
    ("add that to my to-do list", Intent.CONVERSATION),
    ("add this to my to-do list", Intent.CONVERSATION),
    ("tick everything off", Intent.CONVERSATION),
])
def test_other_requests_stay_where_they_were(router, message, intent):
    assert router.route(message).intent is intent


def test_chat_uses_the_to_do_tool(memory, fake_provider):
    from aurora.brain.brain import Brain
    from aurora.kernel.engine import AuroraEngine
    engine = AuroraEngine(Brain(fake_provider), memory=memory)
    engine.start()
    reply = engine.process_message("add oat milk to my to-do list")
    assert "Added to your to-do list: oat milk" in str(reply)
    assert [i["text"] for i in TodoStore().items()] == ["oat milk"]
    assert fake_provider.calls == []                        # the model wasn't asked


# --- Knowledge Centre -----------------------------------------------------------------------

@pytest.fixture(scope="module")
def qapp():
    from PySide6.QtWidgets import QApplication
    return QApplication.instance() or QApplication([])


def test_the_knowledge_centre_has_a_to_do_tab(qapp):
    from PySide6.QtCore import Qt
    from aurora.interface.knowledge_view import KnowledgeView

    from PySide6.QtCore import QObject, Signal

    class Backend(QObject):
        engine_ready = Signal()
        engine = None

        def tool(self, name):
            return None

    TodoStore().add("buy milk")
    view = KnowledgeView(Backend())
    try:
        assert "To-do" in [view.tabs.tabText(i) for i in range(view.tabs.count())]
        view.on_shown()
        assert view.todos.count() == 1 and view.todos.item(0).text() == "buy milk"
        view.todo_entry.setText("call the bank")
        view._add_todo()
        assert [view.todos.item(i).text() for i in range(view.todos.count())] == ["call the bank", "buy milk"]
        view.todos.item(1).setCheckState(Qt.Checked)                       # you tick it
        assert next(i for i in TodoStore().items() if i["text"] == "buy milk")["done"] is True
        view.todos.setCurrentRow(0)
        view._delete_todo()
        assert [i["text"] for i in TodoStore().items()] == ["buy milk"]
        assert "0 to do, 1 done" in view.todo_status.text()
    finally:
        view.deleteLater()


def test_the_knowledge_centre_starts_a_new_list_when_the_old_one_cant_be_read(qapp, monkeypatch):
    from PySide6.QtCore import QObject, Signal
    from aurora.config import settings
    from aurora.interface.knowledge_view import KnowledgeView

    class Backend(QObject):
        engine_ready = Signal()
        engine = None

        def tool(self, name):
            return None

    TodoStore().add("buy milk")
    settings.TODO_FILE.write_bytes(b"not decryptable")             # Windows can't open it any more
    view = KnowledgeView(Backend())
    try:
        view.on_shown()
        assert "can't be read" in view.todo_status.text()
        assert not view.todo_restart.isHidden() and not view.todo_entry.isEnabled()
        asked = []
        monkeypatch.setattr(view, "_confirm_restart", lambda: asked.append(1) or False)
        view.todo_restart.click()                                    # you said no: nothing changes
        assert asked and settings.TODO_FILE.read_bytes() == b"not decryptable"
        monkeypatch.setattr(view, "_confirm_restart", lambda: True)
        view.todo_restart.click()
        kept = settings.TODO_FILE.with_name("todos.bin.bad")
        assert kept.read_bytes() == b"not decryptable"               # never deleted
        assert view.todo_restart.isHidden() and view.todo_entry.isEnabled()
        assert "todos.bin.bad" in view.todo_status.text()
        view.todo_entry.setText("call the bank")
        view._add_todo()
        assert [i["text"] for i in TodoStore().items()] == ["call the bank"]
    finally:
        view.deleteLater()


def test_the_restart_question_names_the_kept_file(qapp, monkeypatch):
    from PySide6.QtCore import QObject, Signal
    from PySide6.QtWidgets import QMessageBox
    from aurora.interface.knowledge_view import KnowledgeView

    class Backend(QObject):
        engine_ready = Signal()
        engine = None

        def tool(self, name):
            return None

    asked = []
    monkeypatch.setattr(QMessageBox, "question",
                        lambda parent, title, text, *rest: asked.append(text) or QMessageBox.No)
    view = KnowledgeView(Backend())
    try:
        assert view._confirm_restart() is False and "todos.bin.bad" in asked[0]
    finally:
        view.deleteLater()


def test_a_new_list_gets_a_new_generation_so_phones_offer_their_items_back(tmp_path):
    from aurora.automation.todos import TodoStore
    store = TodoStore()
    store.add("milk")
    assert store.generation() == ""                       # the first list
    path = Path(store.store.path)
    path.write_bytes(b"not a list Windows can read")
    moved = store.set_aside_unreadable()
    assert moved is not None and moved.exists()
    first = store.generation()
    assert first and store.items() == []                  # a new, empty list with its own generation
    store.add("bread")
    assert store.generation() == first                    # kept while the list is used
