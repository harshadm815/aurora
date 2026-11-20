"""
Steps, sleep and screen time from the phone (phone app → POST /api/health/days), kept on this PC so
Chat can answer "how many steps today?" or "how did I sleep this week?".

The phone works these out itself (android Health.kt / HealthRules.kt): steps from its step counter,
sleep estimated from when it was left alone at night, screen time from when the screen was on.
Estimates for noticing habits, not medical measurements. Stored encrypted with Windows' per-user
encryption (like the Gmail sign-in), at most 60 days; "forget my health data" deletes it.
"""

from __future__ import annotations

import re
import time
from datetime import date, datetime, timedelta

from aurora.config import settings

KEEP_DAYS = 60
_DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def _store():
    from aurora.email.secrets import SecretFile
    return SecretFile(settings.PHONE_ACTIVITY_FILE)


def clean(days) -> list[dict]:
    """The days the phone sent, checked: anything malformed or implausible is left out."""
    kept = []
    for day in days if isinstance(days, list) else []:
        if not isinstance(day, dict) or not _DATE.match(str(day.get("date", ""))):
            continue
        try:
            date.fromisoformat(day["date"])
            entry = {"date": day["date"], "steps": int(day.get("steps", 0))}
        except (TypeError, ValueError):
            continue
        if not 0 <= entry["steps"] <= 200_000:
            continue
        screen = day.get("screen_minutes")
        if isinstance(screen, int) and not isinstance(screen, bool) and 0 <= screen <= 1440:
            entry["screen_minutes"] = screen
        start, end = day.get("sleep_start"), day.get("sleep_end")
        if all(isinstance(v, int) and not isinstance(v, bool) for v in (start, end)) and 0 < end - start <= 16 * 3600_000:
            entry["sleep_start"], entry["sleep_end"] = start, end
        kept.append(entry)
    return kept[:31]


class PhoneActivity:
    def __init__(self, store=None, clock=time.time):
        self._store = store
        self.clock = clock

    @property
    def store(self):
        if self._store is None:
            self._store = _store()
        return self._store

    def days(self) -> dict[str, dict]:
        return dict((self.store.load() or {}).get("days", {}))

    def save(self, days: list[dict], device: str) -> int:
        """Merges the phone's days (newer values win) and keeps the last [KEEP_DAYS]. Returns how many came."""
        incoming = clean(days)
        stored = self.days()
        for day in incoming:
            stored[day["date"]] = day
        oldest = (datetime.fromtimestamp(self.clock()).date() - timedelta(days=KEEP_DAYS)).isoformat()
        stored = {key: value for key, value in stored.items() if key >= oldest}
        self.store.save({"days": stored, "device": device, "updated": self.clock()})
        return len(incoming)

    def updated(self) -> float | None:
        return (self.store.load() or {}).get("updated")

    def forget(self) -> None:
        self.store.delete()


# --- Answers in Chat ------------------------------------------------------------------

NOTE = "(From your phone: estimates for noticing habits, not medical measurements.)"


def _hours(ms: int) -> str:
    minutes = ms // 60_000
    return f"{minutes // 60} h {minutes % 60:02d} min"


def _clock(ms: int) -> str:
    return datetime.fromtimestamp(ms / 1000).strftime("%H:%M")


def _ago(updated: float | None, now: float) -> str:
    if not updated:
        return ""
    minutes = int((now - updated) // 60)
    when = "just now" if minutes < 2 else f"{minutes} min ago" if minutes < 120 else \
        datetime.fromtimestamp(updated).strftime("%d %b %H:%M")
    return f" Last update from the phone: {when}."


def answer(activity: PhoneActivity, what: str, now: float | None = None) -> tuple[bool, str]:
    """(found, text) for what = "steps" | "sleep" | "screen_time" | "activity" (all three, the week)."""
    now = activity.clock() if now is None else now
    days = activity.days()
    if not days:
        return False, ("I don't have anything from your phone yet. On the phone: Control → Health → switch on "
                       "\"Track steps, sleep and screen time\" and \"Share with AURORA on my PC\".")
    today = datetime.fromtimestamp(now).date()
    week = [(today - timedelta(days=back)).isoformat() for back in range(7)]
    got = [days[d] for d in week if d in days]
    lines = []
    if what in ("steps", "activity"):
        steps_today = days.get(week[0], {}).get("steps", 0)
        lines.append(f"Steps today: {steps_today:,}.")
        if len(got) > 1:
            average = sum(d["steps"] for d in got) // len(got)
            best = max(got, key=lambda d: d["steps"])
            lines.append(f"Last {len(got)} days: {average:,} a day on average; most on "
                         f"{date.fromisoformat(best['date']).strftime('%a %d %b')} ({best['steps']:,}).")
    if what in ("sleep", "activity"):
        night = days.get(week[0], {})
        if "sleep_start" in night:
            lines.append(f"Last night: about {_hours(night['sleep_end'] - night['sleep_start'])} "
                         f"({_clock(night['sleep_start'])}–{_clock(night['sleep_end'])}).")
        else:
            lines.append("Last night's sleep isn't worked out yet (the phone needs \"Usage access\", and the night "
                         "counts once it's over).")
        slept = [d for d in got if "sleep_start" in d]
        if len(slept) > 1:
            average = sum(d["sleep_end"] - d["sleep_start"] for d in slept) // len(slept)
            lines.append(f"Average over {len(slept)} nights: {_hours(average)}.")
    if what in ("screen_time", "activity"):
        screen = [d for d in got if "screen_minutes" in d]
        if screen and screen[0]["date"] == week[0]:
            lines.append(f"Screen time today: {_hours(screen[0]['screen_minutes'] * 60_000)}.")
        elif not screen:
            lines.append("No screen time yet (the phone needs \"Usage access\").")
        if len(screen) > 1:
            average = sum(d["screen_minutes"] for d in screen) // len(screen)
            lines.append(f"Average over {len(screen)} days: {_hours(average * 60_000)}.")
    return True, " ".join(lines) + _ago(activity.updated(), now) + "\n" + NOTE
