"""
The alert watcher: checks Gmail and YouTube on a timer and decides what calls you.

Runs inside AURORA (backend timer) and, while AURORA is closed, inside the phone helper (which then
starts AURORA so it can ring the phone). What already called is remembered by id only, in
ALERTS_STATE_FILE; the very first check of each source only remembers what's there (nothing old
calls you). Alerts found by the helper wait, encrypted, in ALERTS_PENDING_FILE.
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import threading
import time
from pathlib import Path

from aurora.alerts import rules
from aurora.alerts.rules import Alert
from aurora.config import settings

logger = logging.getLogger(__name__)

KEEP_SEEN = 2000


def _hash(key: str) -> str:
    """Ids are remembered as hashes: the state file says nothing about your mail or videos."""
    return hashlib.sha256(key.encode("utf-8")).hexdigest()[:24]


class State:
    """What already called you. Shared by AURORA and the phone helper (one at a time, but either may
    have written since the other loaded it), and by AURORA's timer thread and its window: every change
    is merged with what's on disk, under a lock, so neither side's record is lost."""

    def __init__(self, path: Path | None = None):
        self.path = Path(path or settings.ALERTS_STATE_FILE)
        self.data = {"seen": [], "started": {}, "last_call": 0.0}
        self._lock = threading.RLock()
        self.reload()

    def _read(self) -> dict:
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else {}
        except (OSError, ValueError):
            return {}

    def reload(self) -> None:
        """Merges what the other process saved: seen ids from both, the latest call, every start."""
        with self._lock:
            disk = self._read()
            seen = list(disk.get("seen", []))
            seen += [h for h in self.data["seen"] if h not in set(seen)]
            self.data = {"seen": seen[-KEEP_SEEN:],
                         "started": {**disk.get("started", {}), **self.data["started"]},
                         "last_call": max(float(disk.get("last_call", 0)), float(self.data["last_call"]))}

    def seen(self, key: str) -> bool:
        with self._lock:
            return _hash(key) in self.data["seen"]

    def mark(self, keys) -> None:
        with self._lock:
            seen = self.data["seen"]
            for key in keys:
                if _hash(key) not in seen:
                    seen.append(_hash(key))
            self.data["seen"] = seen[-KEEP_SEEN:]

    def started(self, source: str) -> bool:
        with self._lock:
            return bool(self.data["started"].get(source))

    def start(self, source: str) -> None:
        with self._lock:
            self.data["started"][source] = time.time()

    def save(self) -> bool:
        """Writes the merged record. False (logged, not raised) if the file couldn't be written."""
        with self._lock:
            self.reload()
            try:
                self.path.parent.mkdir(parents=True, exist_ok=True)
                temporary = self.path.with_name(f"{self.path.name}.{os.getpid()}.{threading.get_ident()}.tmp")
                temporary.write_text(json.dumps(self.data), encoding="utf-8")
                temporary.replace(self.path)
                return True
            except OSError as error:
                logger.warning("Alerts: couldn't save what already called (%s)", type(error).__name__)
                return False


class Watcher:
    def __init__(self, preferences: dict, state: State | None = None, inbox_factory=None, youtube_factory=None,
                 approve=None, clock=time.time):
        self.preferences = preferences
        self.state = state or State()
        self.inbox_factory = inbox_factory or self._inbox
        self.youtube_factory = youtube_factory or self._youtube
        self.approve = approve or self._approve
        self.clock = clock
        self.last = {"email": 0.0, "youtube": 0.0}
        self.problems: dict[str, str] = {}

    # ------------------------------------------------------------------ sources

    @staticmethod
    def _approve(component: str) -> None:
        from aurora.network import gate
        gate.approve(component)          # switching alerts on is your yes to these checks

    @staticmethod
    def _inbox():
        from aurora.email.inbox import Inbox
        from aurora.tool_plugins.gmail import service
        _, client = service()
        return Inbox(client, tuple(settings.GMAIL_WORK_DOMAINS))

    @staticmethod
    def _youtube():
        from aurora.alerts.youtube import YouTubeClient, load
        from aurora.network import gate
        config = load()
        if not config.get("api_key") or not config.get("channel_id"):
            return None, config
        return YouTubeClient(config["api_key"], gate.client("YouTube", timeout=20)), config

    # ------------------------------------------------------------------ checks

    def due(self, source: str) -> bool:
        minutes = settings.ALERT_EMAIL_MINUTES if source == "email" else settings.ALERT_YOUTUBE_MINUTES
        return self.clock() - self.last[source] >= minutes * 60

    def check(self, force: bool = False, save: bool = True) -> list[Alert]:
        """New alerts from the sources that are on and due. Never raises: problems are kept in .problems.
        save=False leaves saving to the caller (the helper keeps the alerts first, then saves)."""
        if not self.preferences.get("alerts_on"):
            return []
        self.state.reload()                           # the phone helper may have written since
        found: list[Alert] = []
        if self.preferences.get("alerts_email", True) and (force or self.due("email")):
            found += self._guard("email", self.check_email)
        if self.preferences.get("alerts_youtube", True) and (force or self.due("youtube")):
            found += self._guard("youtube", self.check_youtube)
        if save:
            self.state.save()
        return found

    def _guard(self, source: str, check) -> list[Alert]:
        self.last[source] = self.clock()
        try:
            alerts = check()
            self.problems.pop(source, None)
            return alerts
        except Exception as error:
            self.problems[source] = str(error) or type(error).__name__
            logger.warning("Alerts: %s check failed (%s)", source, type(error).__name__)
            return []

    def check_email(self) -> list[Alert]:
        self.approve("Gmail")
        inbox = self.inbox_factory()
        items = inbox._items("newer_than:1d in:inbox", 30)
        first = not self.state.started("email")
        alerts = []
        for item in items:
            key = f"email:{item.email.id}"
            if self.state.seen(key):
                continue
            self.state.mark([key])
            if first:
                continue                               # what was already there doesn't call
            alert = rules.email_alert(item.email, item.sorted)
            thread = f"thread:{item.email.thread_id}"
            if alert and alert.call and item.email.thread_id and self.state.seen(thread):
                continue                               # this conversation already called you
            if alert:
                if alert.call and item.email.thread_id:
                    self.state.mark([thread])
                alerts.append(alert)
        if first:
            self.state.start("email")
        return alerts

    def check_youtube(self) -> list[Alert]:
        client, config = self.youtube_factory()
        if client is None:
            return []
        self.approve("YouTube")
        total, videos = client.stats(config["channel_id"])
        threshold = int(self.preferences.get("alerts_views", 10_000))
        seen = {key for key in [f"video:{v.id}:{threshold}" for v in videos] +
                [f"channel:{config['channel_id']}:{threshold}"] if self.state.seen(key)}
        alerts = rules.youtube_alerts(videos, config["channel_id"], config.get("channel_title", "your channel"),
                                      total, threshold, seen)
        self.state.mark(a.key for a in alerts)
        source = f"youtube:{threshold}"
        if not self.state.started(source):              # already past it when switched on: no call
            self.state.start(source)
            return []
        return alerts

    # ------------------------------------------------------------------ calling

    def calls(self, alerts: list[Alert]) -> tuple[str | None, list[Alert]]:
        """(what to say on one call, or None) and the alerts that come only as notifications.
        At most one call per ALERT_CALL_GAP_MINUTES; several alerts at once share a call."""
        ringing = [a for a in alerts if a.call]
        quiet = [a for a in alerts if not a.call]
        if not ringing:
            return None, quiet
        self.state.reload()
        with self.state._lock:
            if self.clock() - float(self.state.data.get("last_call", 0)) < settings.ALERT_CALL_GAP_MINUTES * 60:
                return None, quiet + ringing
            self.state.data["last_call"] = self.clock()
        self.state.save()
        return rules.spoken(ringing), quiet


# --- Alerts the closed-app helper found, for AURORA to ring ------------------------------------

def _pending():
    from aurora.email.secrets import SecretFile
    return SecretFile(settings.ALERTS_PENDING_FILE)


def keep_pending(alerts: list[Alert]) -> None:
    store = _pending()
    waiting = (store.load() or {}).get("alerts", [])
    waiting += [{"key": a.key, "kind": a.kind, "text": a.text, "call": a.call} for a in alerts]
    store.save({"alerts": waiting[-20:]})


def take_pending() -> list[Alert]:
    store = _pending()
    try:
        waiting = (store.load() or {}).get("alerts", [])
    except Exception:
        waiting = []
    store.delete()
    return [Alert(a["key"], a["kind"], a["text"], bool(a["call"])) for a in waiting]
