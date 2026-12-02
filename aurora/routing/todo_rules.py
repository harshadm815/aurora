"""
Routing for the to-do list (the To-do tool), the same requests the phone understands offline:

    add milk to my to-do list           to-do: buy milk           add a task to call the bank
    what's on my to-do list             show my to-do list
    mark milk as done                   tick off milk             done: milk
    mark milk as not done               untick milk
    remove milk from my to-do list

"show my tasks" stays with scheduled tasks (automation_rules), as before. Vague sentences ("I bought
milk", "remove it from my to-do list", "add that to my to-do list") are left to the conversation: a
wrong match is worse than none, and "it" would otherwise pick or add an item nobody named.
"""

import re

from aurora.automation.todos import vague
from aurora.routing import decision as targets
from aurora.routing.decision import RouteDecision
from aurora.routing.intent import Intent

_LIST_NAME = r"(?:to-?\s?do|todo)(?:\s+list)?|task\s+list|list\s+of\s+(?:to-?\s?dos|things\s+to\s+do)"
_MY_LIST = rf"(?:my|the)\s+(?:{_LIST_NAME})"

_ADD = [
    re.compile(rf"^(?:please\s+)?(?:add|put|write)\s+(?P<text>.+?)\s+(?:to|on|onto|in)\s+{_MY_LIST}$", re.I),
    re.compile(rf"^(?:please\s+)?add\s+to\s+{_MY_LIST}\s*[:,-]?\s*(?P<text>.+)$", re.I),
    re.compile(r"^(?:to-?\s?do|todo)\s*[:-]\s*(?P<text>.+)$", re.I),
    re.compile(r"^(?:please\s+)?add\s+(?:a\s+)?(?:new\s+)?(?:task|to-?\s?do|todo)\s*(?:[:-]\s*|\s+to\s+)(?P<text>.+)$", re.I),
]
_LIST = re.compile(
    rf"^(?:what(?:'s|\s+is)\s+on|show(?:\s+me)?|list|read(?:\s+me)?|open|check)\s+{_MY_LIST}$"
    rf"|^what(?:'s|\s+is|\s+are)\s+(?:my|the)\s+(?:to-?\s?dos|todos|to-?\s?do\s+list|todo\s+list)$"
    rf"|^(?:my\s+)?(?:to-?\s?do|todo)\s+list$|^(?:my\s+)?to-?\s?dos$", re.I)
_FROM_LIST = rf"(?:\s+(?:on|from|in)\s+{_MY_LIST})?"
_DONE = [
    re.compile(rf"^(?:please\s+)?mark\s+(?P<which>.+?){_FROM_LIST}\s+as\s+(?:done|complete|completed|finished)$", re.I),
    re.compile(rf"^(?:please\s+)?(?:tick|check|cross)\s+off\s+(?P<which>.+?){_FROM_LIST}$", re.I),
    re.compile(rf"^(?:please\s+)?(?:tick|check|cross)\s+(?P<which>.+?)\s+off(?:\s+(?:{_MY_LIST}|my\s+list))?$", re.I),
    re.compile(r"^done\s*:\s*(?P<which>.+)$", re.I),
]
_UNDONE = [
    re.compile(rf"^(?:please\s+)?mark\s+(?P<which>.+?){_FROM_LIST}\s+as\s+(?:not\s+done|undone|unfinished|"
               rf"not\s+finished)$", re.I),
    re.compile(rf"^(?:please\s+)?(?:untick|uncheck)\s+(?P<which>.+?){_FROM_LIST}$", re.I),
]
_REMOVE = re.compile(
    rf"^(?:please\s+)?(?:remove|delete|take|erase)\s+(?P<which>.+?)\s+(?:off|from)\s+{_MY_LIST}$", re.I)

_TRAILING = re.compile(r"[\s?.!]+$")
_ARTICLE = re.compile(r"^(?:the|my)\s+(?:item\s+|task\s+)?", re.I)


def _clean(value: str) -> str:
    return _TRAILING.sub("", value).strip().strip("\"'“”‘’").strip()


def _which(match) -> str | None:
    """The item a sentence names, or None if it names none ("it", "that", "everything")."""
    which = _ARTICLE.sub("", _clean(match.group("which")))
    return None if not which or vague(which) else which


def _decision(arguments: dict, reason: str) -> RouteDecision:
    return RouteDecision(Intent.TODO, 0.95, targets.TODO, arguments, reason)


def todo_rule(original: str, body: str) -> RouteDecision | None:
    text = _clean(body or original)
    if not text:
        return None
    if _LIST.match(text):
        return _decision({"action": "list"}, "Show the to-do list.")
    match = _REMOVE.match(text)
    if match:
        which = _which(match)
        return _decision({"action": "remove", "which": which}, "Remove a to-do item.") if which else None
    for pattern in _UNDONE:
        match = pattern.match(text)
        if match:
            which = _which(match)
            return _decision({"action": "undone", "which": which}, "Put a to-do item back.") if which else None
    for pattern in _DONE:
        match = pattern.match(text)
        if match:
            which = _which(match)
            return _decision({"action": "done", "which": which}, "Tick off a to-do item.") if which else None
    for pattern in _ADD:
        match = pattern.match(text)
        if match:
            item = _clean(match.group("text"))
            if not item or re.fullmatch(_MY_LIST, item, re.I) or vague(item):
                return None
            return _decision({"action": "add", "text": item}, "Add a to-do item.")
    return None
