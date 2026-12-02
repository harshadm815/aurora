"""
Your to-do list: short things to do, ticked off when done. Shared with the phone app, which keeps its own
copy and works on it while the PC is away (GET/POST /api/todos*, aurora/mobile/server.py).

- Stored encrypted with Windows' per-user encryption (DPAPI), in TODO_FILE, like the phone's health data.
- Every item has a uid ("t-" and 16 hex digits). The phone makes its own uids, so the same item added
  twice (a retried request) is kept once.
- A change the phone made offline carries the time it was made (changed_at), adds included. The item is
  stamped with that time (never later than the PC's now), not with when it reached the PC: otherwise a
  tick queued after an add would look older than the add and be lost. If the PC's copy changed after
  changed_at, the PC's newer change stays ("kept") and the phone's is dropped.
- At most MAX_ITEMS items not done yet, of MAX_TEXT characters. Ticked items don't count: when the file
  holds MAX_ITEMS in all, the oldest ticked ones are let go to make room.
- A file that exists but can't be read is never treated as empty: nothing is saved over it. You can set
  it aside (set_aside_unreadable: renamed, never deleted) and start a new list.
"""

from __future__ import annotations

import math
import re
import secrets
import threading
import time
from pathlib import Path

from aurora.config import settings
from aurora.tools.untrusted import one_line

MAX_ITEMS = 500
MAX_TEXT = 300
UID = re.compile(r"^t-[0-9a-f]{16}$")
KEPT = "kept"

UNREADABLE = ("Your to-do list couldn't be read (it's encrypted for your Windows account, and Windows couldn't "
              "open it). Nothing was changed.")


class TodoError(ValueError):
    pass


class TodoFull(TodoError):
    """The list already holds MAX_ITEMS items not done yet."""


_VAGUE = re.compile(r"(?:it|this|that|these|those|them|everything|all|all\s+of\s+(?:it|them)|the\s+above|"
                    r"what\s+i\s+(?:just\s+)?said|something|anything)", re.I)


def vague(text) -> bool:
    """True for words that point at something instead of naming it ("it", "that", "everything"): they
    can't pick an item, and they aren't an item to add."""
    return bool(_VAGUE.fullmatch(" ".join(str(text or "").split()).strip(" .!?\"'")))


def _when(changed_at) -> float | None:
    """[changed_at] as a time, or None if it isn't one."""
    if changed_at is None:
        return None
    value = float(changed_at)
    return value if math.isfinite(value) else None


def new_uid() -> str:
    return "t-" + secrets.token_hex(8)


def clean_text(text) -> str:
    """One line, no control characters, at most MAX_TEXT characters."""
    return one_line(str(text or ""))[:MAX_TEXT].strip()


def _store():
    from aurora.email.secrets import SecretFile
    return SecretFile(settings.TODO_FILE)


def _words(text: str) -> list[str]:
    """The words of [text], lower case, without the punctuation around them ("milk," is "milk")."""
    return re.findall(r"[\w'-]+", text.lower())


class TodoStore:
    """The to-do list on disk. Every method reads the file afresh, so the Chat tool, the Knowledge Centre and
    the phone link can each have their own TodoStore and still agree."""

    _lock = threading.RLock()                 # one lock for every TodoStore: they share one file

    def __init__(self, store=None, clock=time.time):
        self._store = store
        self.clock = clock

    @property
    def store(self):
        if self._store is None:
            self._store = _store()
        return self._store

    # --- the file ---------------------------------------------------------------------------

    def _load(self) -> list[dict]:
        try:
            data = self.store.load()
        except Exception:
            raise TodoError(UNREADABLE)
        if data is None:
            path = getattr(self.store, "path", None)
            if path is not None and Path(path).exists():
                raise TodoError(UNREADABLE)     # there, but unreadable: never "empty"
            return []
        self._generation = str(data.get("generation", "")) if isinstance(data, dict) else ""
        rows = data.get("items") if isinstance(data, dict) else None
        return [dict(r) for r in rows if isinstance(r, dict) and r.get("uid")] if isinstance(rows, list) else []

    def _save(self, rows: list[dict]) -> None:
        data = {"items": rows}
        if getattr(self, "_generation", ""):
            data["generation"] = self._generation
        self.store.save(data)

    def generation(self) -> str:
        """Which list this is: "" for the first one, a new value each time a new list was started because the
        old one couldn't be read. A phone that sees it change offers its copy of the items back."""
        with self._lock:
            self._load()
            return getattr(self, "_generation", "")

    @staticmethod
    def _public(row: dict) -> dict:
        return {"uid": str(row["uid"]), "text": str(row.get("text", "")), "done": bool(row.get("done")),
                "updated": float(row.get("updated", 0)), "created": float(row.get("created", 0))}

    # --- reading ----------------------------------------------------------------------------

    def items(self) -> list[dict]:
        """Every item: not done first, then the newest."""
        with self._lock:
            rows = [self._public(r) for r in self._load()]
        return sorted(rows, key=lambda r: (r["done"], -r["updated"], -r["created"]))

    def matches(self, query: str, include_done: bool = False) -> list[dict]:
        """Items whose text holds every word of [query] as a whole word ("it" doesn't match "submit"), best
        first: the exact text, then the shortest. Vague words ("it", "that") match nothing."""
        if vague(clean_text(query)):
            return []
        wanted = _words(clean_text(query))
        if not wanted:
            return []
        phrase = " ".join(wanted)
        found = [item for item in self.items()
                 if (include_done or not item["done"]) and set(wanted) <= set(_words(item["text"]))]
        return sorted(found, key=lambda item: (" ".join(_words(item["text"])) != phrase, item["done"],
                                               len(item["text"])))

    def find(self, query: str, include_done: bool = False) -> dict | None:
        """The best not-done match for [query] (by words), or None."""
        found = self.matches(query, include_done)
        return found[0] if found else None

    # --- changing ---------------------------------------------------------------------------

    def add(self, text: str, uid: str | None = None, changed_at: float | None = None) -> dict:
        """Adds an item (a new uid if none is given). The same uid twice is kept once: the first stays.
        [changed_at] is when the phone made it: the item is stamped then (or now, if that's earlier), so a
        tick or delete the phone made after it is newer, however late the add reaches the PC."""
        made = _when(changed_at)
        text = clean_text(text)
        if not text:
            raise TodoError("Say what to add to your to-do list.")
        if uid is None:
            uid = new_uid()
        elif not isinstance(uid, str) or not UID.match(uid):
            raise TodoError("That isn't a to-do item's id.")
        with self._lock:
            rows = self._load()
            for row in rows:
                if row["uid"] == uid:
                    return self._public(row)
            if sum(1 for row in rows if not row.get("done")) >= MAX_ITEMS:
                raise TodoFull(f"Your to-do list holds up to {MAX_ITEMS} items not done yet. "
                               "Tick off or delete some first.")
            if len(rows) >= MAX_ITEMS:              # room for it: let the oldest ticked items go
                ticked = sorted((row for row in rows if row.get("done")), key=lambda row: float(row.get("updated", 0)))
                for row in ticked[:len(rows) - MAX_ITEMS + 1]:
                    rows.remove(row)
            now = self.clock()
            stamp = now if made is None else min(now, made)
            row = {"uid": uid, "text": text, "done": False, "updated": stamp, "created": stamp}
            rows.append(row)
            self._save(rows)
        return self._public(row)

    @staticmethod
    def _newer_on_pc(row: dict, changed_at: float | None) -> bool:
        return changed_at is not None and float(row.get("updated", 0)) > changed_at

    def _stamp(self, row: dict, changed_at: float | None) -> float:
        """When a change happened: now, or for the phone's change, when it made it (never later than now,
        never before the item's last change)."""
        now = self.clock()
        if changed_at is None:
            return now
        return max(float(row.get("updated", 0)), min(now, changed_at))

    def set_done(self, uid: str, done: bool, changed_at: float | None = None) -> bool | str:
        """Ticks an item (or unticks it). False if it isn't there; "kept" if the PC's copy changed after
        [changed_at] (then nothing changes)."""
        changed_at = _when(changed_at)
        with self._lock:
            rows = self._load()
            for row in rows:
                if row["uid"] == uid:
                    if self._newer_on_pc(row, changed_at):
                        return KEPT
                    if bool(row.get("done")) != bool(done):
                        row["done"], row["updated"] = bool(done), self._stamp(row, changed_at)
                        self._save(rows)
                    return True
        return False

    def delete(self, uid: str, changed_at: float | None = None) -> bool | str:
        """Deletes an item. False if it isn't there; "kept" if the PC's copy changed after [changed_at]."""
        changed_at = _when(changed_at)
        with self._lock:
            rows = self._load()
            for row in rows:
                if row["uid"] == uid:
                    if self._newer_on_pc(row, changed_at):
                        return KEPT
                    rows.remove(row)
                    self._save(rows)
                    return True
        return False

    def set_aside_unreadable(self) -> Path | None:
        """When the list can't be read: renames its file (todos.bin.bad, or .bad-2 and so on; nothing is
        deleted, so a later Windows restore can still open it), so a new, empty list starts. Returns where
        the old one went, or None if the list could be read (then nothing changes)."""
        with self._lock:
            try:
                self._load()
                return None
            except TodoError:
                pass
            path = Path(self.store.path)
            target, n = path.with_name(path.name + ".bad"), 1
            while target.exists():
                n += 1
                target = path.with_name(f"{path.name}.bad-{n}")
            path.rename(target)
            self._generation = secrets.token_hex(8)       # a new list: phones add back what they still have
            self._save([])
            return target
