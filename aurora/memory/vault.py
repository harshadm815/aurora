"""
Your secure memory: things only you can add, change or delete; AURORA may read them (and use them in
its answers) but has no way to change them.

- Stored encrypted with Windows' per-user encryption (DPAPI), in VAULT_FILE, apart from AURORA's
  ordinary memory (which AURORA learns into and edits itself).
- Changes need your PIN: the Memory page unlocks a short session (VaultSession, 5 minutes) after
  checking the PIN against its scrypt hash. Five wrong PINs lock it for a while (doubling each time).
- AURORA's side gets a VaultReader: read-only, no write methods, entries as frozen copies. Chat's
  "remember" / "forget" and AURORA's own learning only ever touch the ordinary memory.
- Self-development can't change this file or its page (aurora/develop/fence.py).
- A read-only copy on your phone (for AURORA there while the PC is away) only if you switch it on while
  unlocked: the "phone copy" flag lives inside the encrypted data, and only a VaultSession can change it.
  The phone's Sync asks GET /api/vault; with the flag off it gets nothing (and deletes its copy). A file
  that can't be read just then is an error there, never "off", so the phone keeps the copy it has.

Honest limits: DPAPI ties the data to your Windows account, so another program running as you could
decrypt it (or put back an older copy of the file, which also has the older wrong-PIN count), and whoever
unlocks Windows as you can open AURORA. The PIN guards AURORA's own way in, not your Windows account.
Forgot the PIN: the only way out is erasing the secure memory and starting again.
A file that exists but can't be read is never treated as empty: nothing is saved over it.
"""

from __future__ import annotations

import hashlib
import hmac
import secrets
import threading
import time
from dataclasses import dataclass
from pathlib import Path

from aurora.config import settings

SESSION_SECONDS = 5 * 60
MAX_FAILURES = 5
FIRST_LOCKOUT = 60.0            # seconds after MAX_FAILURES wrong PINs; doubles each further time
MAX_ENTRIES = 300
MAX_TEXT = 1000
_SCRYPT = {"n": 2 ** 14, "r": 8, "p": 1}


class VaultError(Exception):
    pass


@dataclass(frozen=True)
class VaultEntry:
    id: int
    text: str
    updated: float


def _store():
    from aurora.email.secrets import SecretFile
    return SecretFile(settings.VAULT_FILE)


def _hash(pin: str, salt: bytes) -> bytes:
    return hashlib.scrypt(pin.encode("utf-8"), salt=salt, dklen=32, **_SCRYPT)


def valid_pin(pin: str) -> bool:
    return isinstance(pin, str) and 4 <= len(pin) <= 64 and pin == pin.strip()


UNREADABLE = ("Your secure memory couldn't be read (it's encrypted for your Windows account, and Windows couldn't "
              "open it). Nothing was changed. If this keeps happening, \"Forgot PIN\" is the only way to start again.")
_generation = 0                       # bumped on every change, so AURORA's reader never shows something removed


class _Data:
    """The file's contents, read and written under one lock (shared by the reader and sessions)."""
    _lock = threading.RLock()

    def __init__(self, store=None):
        self.store = store

    def _s(self):
        if self.store is None:
            self.store = _store()
        return self.store

    def load(self) -> dict:
        with self._lock:
            store = self._s()
            try:
                data = store.load()
            except Exception:
                raise VaultError(UNREADABLE)
            if data is None:
                path = getattr(store, "path", None)
                if path is not None and Path(path).exists():
                    raise VaultError(UNREADABLE)      # there, but unreadable: never "empty"
                data = {}
            data.setdefault("entries", [])
            data.setdefault("failures", 0)
            data.setdefault("lockouts", 0)
            data.setdefault("locked_until", 0.0)
            return data

    def save(self, data: dict) -> None:
        global _generation
        with self._lock:
            self._s().save(data)
            _generation += 1

    def delete(self) -> None:
        global _generation
        with self._lock:
            self._s().delete()
            _generation += 1


class VaultReader:
    """AURORA's view of your secure memory: read-only. There is deliberately no way to write here."""

    def __init__(self, store=None):
        self._data = _Data(store)
        # (generation, when, entries, phone copy on, the read failed)
        self._cache: tuple[int, float, tuple[VaultEntry, ...], bool, bool] | None = None

    def _read(self, strict: bool = False) -> tuple[tuple[VaultEntry, ...], bool]:
        """The entries and the phone-copy flag. A file that can't be read gives nothing, or with [strict]
        raises VaultError (so "couldn't read" is never taken for "nothing there" or "switched off")."""
        cache = self._cache
        if cache and cache[0] == _generation and time.monotonic() - cache[1] < 10 and not (strict and cache[4]):
            return cache[2], cache[3]
        failed = False
        try:
            data = self._data.load()
        except VaultError:
            if strict:
                raise
            data, failed = {"entries": []}, True
        found = tuple(VaultEntry(int(r["id"]), str(r["text"]), float(r.get("updated", 0))) for r in data["entries"])
        self._cache = (_generation, time.monotonic(), found, data.get("phone_copy") is True, failed)
        return found, self._cache[3]

    def entries(self) -> tuple[VaultEntry, ...]:
        return self._read()[0]

    def phone_copy(self) -> bool:
        """True if you chose (while unlocked) to keep a read-only copy on your phone."""
        return self._read()[1]

    def phone_entries(self) -> tuple[VaultEntry, ...] | None:
        """What goes to your phone: every entry if you switched the phone copy on, None if it's off.
        Raises VaultError if the file can't be read just now: that isn't "off", and the phone mustn't
        delete its copy over it."""
        found, on = self._read(strict=True)
        return found if on else None

    def context_lines(self) -> list[str]:
        return [entry.text for entry in self.entries()]


class Vault:
    """Your side: setting the PIN, unlocking, erasing. Used only by the Memory page."""

    def __init__(self, store=None, clock=time.time):
        self._data = _Data(store)
        self.clock = clock

    @property
    def has_pin(self) -> bool:
        return bool(self._data.load().get("pin"))

    def locked_for(self) -> float:
        """Seconds until a PIN may be tried again (0 if now)."""
        return max(0.0, float(self._data.load()["locked_until"]) - self.clock())

    def set_pin(self, pin: str) -> "VaultSession":
        """The first PIN (only when none is set). Returns an open session."""
        if not valid_pin(pin):
            raise VaultError("Use 4 to 64 characters, without spaces at the ends.")
        data = self._data.load()                       # raises if the file is there but unreadable
        if data.get("pin"):
            raise VaultError("A PIN is already set. Unlock to change it.")
        salt = secrets.token_bytes(16)
        data["pin"] = {"salt": salt.hex(), "hash": _hash(pin, salt).hex()}
        self._data.save(data)
        return VaultSession(self._data, self.clock, _key=_SESSION_KEY)

    def unlock(self, pin: str) -> "VaultSession":
        data = self._data.load()
        if not data.get("pin"):
            raise VaultError("Set a PIN first.")
        wait = float(data["locked_until"]) - self.clock()
        if wait > 0:
            raise VaultError(f"Too many wrong PINs. Try again in {int(wait) + 1} seconds.")
        stored = data["pin"]
        if not hmac.compare_digest(_hash(str(pin), bytes.fromhex(stored["salt"])), bytes.fromhex(stored["hash"])):
            data["failures"] = int(data["failures"]) + 1
            if data["failures"] >= MAX_FAILURES:
                data["locked_until"] = self.clock() + FIRST_LOCKOUT * (2 ** int(data["lockouts"]))
                data["lockouts"] = int(data["lockouts"]) + 1
                data["failures"] = 0
            self._data.save(data)
            raise VaultError("That PIN isn't right.")
        data["failures"], data["lockouts"], data["locked_until"] = 0, 0, 0.0
        self._data.save(data)
        return VaultSession(self._data, self.clock, _key=_SESSION_KEY)

    def erase(self) -> None:
        """Forgot the PIN: deletes the secure memory entirely (you confirm this on the page)."""
        self._data.delete()


_SESSION_KEY = object()               # only Vault (after a right PIN) can make a session


class VaultSession:
    """An unlocked moment (SESSION_SECONDS without use) in which you may read in full and change your secure
    memory. Only Vault.set_pin and Vault.unlock make one."""

    def __init__(self, data: _Data, clock=time.time, _key=None):
        if _key is not _SESSION_KEY:
            raise VaultError("The secure memory opens only with your PIN.")
        self._data = data
        self.clock = clock
        self.until = clock() + SESSION_SECONDS

    @property
    def open(self) -> bool:
        return self.clock() < self.until

    def _check(self, touch: bool = True):
        if not self.open:
            raise VaultError("Locked again (after 5 minutes without use). Unlock with your PIN.")
        if touch:
            self.until = self.clock() + SESSION_SECONDS   # your actions keep it open; just showing it doesn't

    def lock(self) -> None:
        self.until = 0.0

    def entries(self, touch: bool = False) -> list[VaultEntry]:
        self._check(touch)
        return [VaultEntry(int(r["id"]), str(r["text"]), float(r.get("updated", 0))) for r in self._data.load()["entries"]]

    def add(self, text: str) -> VaultEntry:
        self._check()
        text = " ".join(str(text).split())[:MAX_TEXT]
        if not text:
            raise VaultError("Write something to keep.")
        data = self._data.load()
        if len(data["entries"]) >= MAX_ENTRIES:
            raise VaultError(f"The secure memory holds up to {MAX_ENTRIES} entries.")
        entry = {"id": max((int(r["id"]) for r in data["entries"]), default=0) + 1, "text": text,
                 "updated": self.clock()}
        data["entries"].append(entry)
        self._data.save(data)
        return VaultEntry(entry["id"], text, entry["updated"])

    def edit(self, entry_id: int, text: str) -> bool:
        self._check()
        text = " ".join(str(text).split())[:MAX_TEXT]
        if not text:
            raise VaultError("An entry can't be empty: delete it instead.")
        data = self._data.load()
        for row in data["entries"]:
            if int(row["id"]) == int(entry_id):
                row["text"], row["updated"] = text, self.clock()
                self._data.save(data)
                return True
        return False

    def delete(self, entry_id: int) -> bool:
        self._check()
        data = self._data.load()
        kept = [r for r in data["entries"] if int(r["id"]) != int(entry_id)]
        if len(kept) == len(data["entries"]):
            return False
        data["entries"] = kept
        self._data.save(data)
        return True

    def phone_copy(self) -> bool:
        self._check(touch=False)
        return self._data.load().get("phone_copy") is True

    def set_phone_copy(self, on: bool) -> None:
        """Keep (or stop keeping) a read-only copy on your phone. Only you, unlocked, can change this."""
        self._check()
        data = self._data.load()
        data["phone_copy"] = bool(on)
        self._data.save(data)

    def change_pin(self, new_pin: str) -> None:
        self._check()
        if not valid_pin(new_pin):
            raise VaultError("Use 4 to 64 characters, without spaces at the ends.")
        data = self._data.load()
        salt = secrets.token_bytes(16)
        data["pin"] = {"salt": salt.hex(), "hash": _hash(new_pin, salt).hex()}
        self._data.save(data)
