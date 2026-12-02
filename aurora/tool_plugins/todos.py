"""
The to-do list in Chat: "add milk to my to-do list", "what's on my to-do list", "mark milk as done",
"remove milk from my to-do list". The same list as the phone's (aurora/automation/todos.py).
"""

from aurora.automation.todos import KEPT, TodoError, TodoStore, vague
from aurora.tools.result import ToolResult
from aurora.tools.tool import BaseTool
from aurora.tools.untrusted import one_line

SHOWN = 30


def _ending(text: str) -> str:
    return "" if text[-1:] in ".!?" else "."


class TodoTool(BaseTool):
    """Add, list, tick off and remove to-do items (kept on disk, encrypted, shared with the phone)."""

    def __init__(self, store: TodoStore | None = None):
        super().__init__("To-do")
        self.store = store or TodoStore()

    def execute(self, action: str = "list", text: str = "", which: str = "", **_) -> ToolResult:
        try:
            if action == "add":
                return self._add(text)
            if action in ("done", "undone"):
                return self._done(which or text, action == "done")
            if action == "remove":
                return self._remove(which or text)
            return self._list()
        except TodoError as error:
            return ToolResult(False, str(error))

    def _list(self) -> ToolResult:
        items = self.store.items()
        open_items = [i for i in items if not i["done"]]
        done_items = [i for i in items if i["done"]]
        if not items:
            return ToolResult(True, "Your to-do list is empty. Say \"add milk to my to-do list\" to start one.", [])
        if not open_items:
            return ToolResult(True, f"Everything on your to-do list is done ({len(done_items)} ticked off).", items)
        lines = [f"  {n}. {item['text']}" for n, item in enumerate(open_items[:SHOWN], 1)]
        if len(open_items) > SHOWN:
            lines.append(f"  … and {len(open_items) - SHOWN} more (all of them are in the Knowledge Centre → To-do).")
        tail = f"\n({len(done_items)} done.)" if done_items else ""
        return ToolResult(True, "On your to-do list:\n" + "\n".join(lines) + tail, items)

    def _add(self, text: str) -> ToolResult:
        if vague(text):                    # "add that": that isn't an item, so you're asked what it is
            return ToolResult(False, "What should I add? For example: \"add milk to my to-do list\".")
        item = self.store.add(text)
        return ToolResult(True, f"Added to your to-do list: {item['text']}{_ending(item['text'])}", item)

    def _pick(self, which: str, include_done: bool) -> tuple[dict | None, ToolResult | None]:
        if not one_line(which) or vague(which):            # "it" names no item: you're asked which
            return None, ToolResult(False, "Which item? For example: \"mark milk as done\".")
        found = self.store.matches(which, include_done)
        if not found:
            return None, ToolResult(False, f"I can't find \"{one_line(which)}\" on your to-do list. "
                                           "Say \"what's on my to-do list\" to see it.")
        exact = [i for i in found if i["text"].lower() == one_line(which).lower()]
        if len(exact) == 1 or len(found) == 1:
            return (exact or found)[0], None
        listed = "; ".join(i["text"] for i in found[:5])
        return None, ToolResult(False, f"Several items match: {listed}. Which one? Say a few more of its words.")

    def _done(self, which: str, done: bool) -> ToolResult:
        item, problem = self._pick(which, include_done=not done)
        if problem is not None:
            return problem
        if self.store.set_done(item["uid"], done) in (False, KEPT):
            return ToolResult(False, "That item isn't on your to-do list any more.")
        if done:
            return ToolResult(True, f"Ticked off: {item['text']}{_ending(item['text'])}", item)
        return ToolResult(True, f"Back on your to-do list: {item['text']}{_ending(item['text'])}", item)

    def _remove(self, which: str) -> ToolResult:
        item, problem = self._pick(which, include_done=True)
        if problem is not None:
            return problem
        if self.store.delete(item["uid"]) in (False, KEPT):
            return ToolResult(False, "That item isn't on your to-do list any more.")
        return ToolResult(True, f"Removed from your to-do list: {item['text']}{_ending(item['text'])}", item)
