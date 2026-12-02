"""
What the Mobile Companion's server may ask of AURORA (aurora/mobile/server.py).

The server runs on its own threads; everything that touches the engine
goes through the Backend exactly as Chat does (same conversation, same
permissions, same confirmations), and the exchange also appears in Chat
on the PC ("You (phone: Pixel)").
"""

import threading
from datetime import datetime

from aurora.config import settings

CHAT_TIMEOUT = 300           # seconds: TinyLlama on this laptop can take a while


def _epoch(moment) -> float | None:
    return moment.timestamp() if moment is not None else None


class MobileBridge:

    def __init__(self, backend, timeout: float = CHAT_TIMEOUT):
        self.backend = backend
        self.timeout = timeout

    def chat(self, text: str, device: str) -> dict:
        done = threading.Event()
        outcome = {}

        def replied(result):
            reply, needs_confirmation, *rest = result
            outcome.update(reply=reply, needs_confirmation=needs_confirmation, sources=rest[0] if rest else "")
            self.backend.remote_exchange.emit(device, text, reply)
            done.set()

        def failed(error):
            outcome["error"] = str(error)
            done.set()

        self.backend.on_gui(lambda _: self.backend.send_message(text, replied, failed, source="phone"))
        if not done.wait(self.timeout):
            raise TimeoutError("AURORA took too long to answer.")
        if "error" in outcome:
            # Not an answer (AURORA is paused, or its model failed): the phone keeps the message and tries
            # again later, instead of a queued request counting as done when it never ran.
            raise RuntimeError(outcome["error"])
        return outcome

    def pending(self) -> bool:
        engine = self.backend.engine
        return engine is not None and getattr(engine, "pending", None) is not None

    def status(self) -> dict:
        sample = self.backend.last_sample or {}
        memory = sample.get("memory")
        engine = self.backend.engine
        services = []
        if engine is not None:
            try:
                services = [{"name": name, "running": str(value).lower() == "running"}
                            for name, value in (engine.status().get("services") or {}).items()]
            except Exception:
                services = []
        return {
            "services": services,
            "ai": self.backend.ai_state,
            "state": self.backend.state,
            "model": engine.status().get("model", settings.DEFAULT_MODEL) if engine else settings.DEFAULT_MODEL,
            "cpu": sample.get("cpu"),
            "ram": getattr(memory, "percent", None),
            "version": settings.VERSION,
            "time": datetime.now().isoformat(timespec="seconds"),
        }

    def history(self, limit: int = 40) -> list[dict]:
        engine = self.backend.engine
        if engine is None:
            return []
        messages = [m for m in engine.conversation.messages if m.get("role") in ("user", "assistant")]
        return [{"role": m["role"], "text": m["content"]} for m in messages[-limit:]]

    def briefing(self) -> str:
        tool = self.backend.tool("Briefing")
        if tool is None:
            return "AURORA is still starting."
        from aurora.tool_plugins.briefing import text
        return text(tool.gather())

    def reminders(self) -> list[dict]:
        tool = self.backend.tool("Reminders")
        if tool is None:
            return []
        return [{"id": r.id, "text": r.text, "due": r.due.isoformat(timespec="minutes")}
                for r in sorted(tool.scheduler.pending(), key=lambda r: r.due)]

    def earlier_reminders(self) -> list[dict]:
        """Today's reminders that already went off, so the phone's Today still shows them."""
        tool = self.backend.tool("Reminders")
        if tool is None:
            return []
        midnight = datetime.now().replace(hour=0, minute=0, second=0, microsecond=0)
        return [{"text": r.text, "due": r.due.isoformat(timespec="minutes")}
                for r in tool.scheduler.shown_since(midnight)]

    def file_received(self, path, device: str) -> None:
        """A file the phone shared was saved; tell the PC (a tray notice)."""
        self.backend.phone_file.emit(str(path), device)

    def memories(self) -> list[dict]:
        engine = self.backend.engine
        if engine is None:
            return []
        return [{"id": f.id, "value": f.value, "category": f.category,
                 "updated": _epoch(f.updated or f.created)} for f in engine.memory.memories()[:300]]

    # --- Changes from the phone (the server checks the "Memories" permission first) ---------------

    def _memory(self):
        engine = self.backend.engine
        if engine is None:
            raise RuntimeError("AURORA is still starting.")
        return engine.memory

    def add_memory(self, value: str) -> bool:
        """A note you chose to keep (the Memory tab's Add, or picked after a call)."""
        from aurora.knowledge.fact import EXPLICIT, Fact
        self._memory().learn(Fact("Note", "User", "Note", value, 3), source=EXPLICIT, source_text=value)
        return True

    def _changed_on_pc_since(self, memory_id: int, changed_at: float | None) -> bool:
        """True if the PC's copy changed after the phone's offline change (then the PC's newer one stays)."""
        if changed_at is None:
            return False
        for fact in self._memory().memories():
            if fact.id == memory_id:
                updated = _epoch(fact.updated or fact.created)
                return updated is not None and updated > changed_at
        return False

    def edit_memory(self, memory_id: int, value: str, changed_at: float | None = None) -> bool | str:
        if self._changed_on_pc_since(memory_id, changed_at):
            return "kept"
        return self._memory().edit(memory_id, value)

    def forget_memory(self, memory_id: int, changed_at: float | None = None) -> bool | str:
        if self._changed_on_pc_since(memory_id, changed_at):
            return "kept"
        return self._memory().forget(memory_id)

    def email_report(self) -> dict | None:
        """The latest end-of-day email report, for the phone (the server checks its Email permission)."""
        report = self.backend.email_reporter.latest()
        if report is None:
            return None
        return {"day": report.day, "made": report.made, "headline": report.headline(), "text": report.text()}

    def vision(self, photo: bytes, selfie: bool = False) -> dict:
        """A photo from the phone: what's in it and any text (untrusted: cleaned, shown as data). Only for a selfie
        (you said it's you) and if Settings → Emotions allows faces, your expression. Decoded with AURORA's safe
        decoder (size limits, transparency on white). The photo is only looked at, never kept."""
        if not photo:
            raise ValueError("No photo arrived.")
        from aurora.vision.image_input import ImageError, decode_image
        try:
            loaded = decode_image(photo, "phone photo")
        except ImageError as error:
            raise ValueError(str(error))
        analyzer = getattr(self, "_vision", None)
        if analyzer is None:
            from aurora.vision.analyzer import VisionAnalyzer
            analyzer = self._vision = VisionAnalyzer()
        report = analyzer.analyse(loaded, read_text=True, name="phone photo")
        lines = [t.text for t in (report.text or [])]
        expression = (analyzer.expressions(loaded)
                      if selfie and any(o.label == "person" for o in report.objects) else "")
        return {"description": report.message(), "text": lines, "expression": expression}

    def health_days(self, days: list, device: str) -> int:
        """Steps, sleep and screen time the phone shared (checked and stored encrypted). Returns how many days."""
        from aurora.sensors.phone_activity import PhoneActivity
        return PhoneActivity().save(days, device)

    def import_exchange(self, text: str, reply: str, device: str) -> None:
        """A conversation the phone had on its own (offline model) joins the shared one, without asking AURORA
        again: AURORA on the PC then knows what was said, and it appears in Chat ("phone, offline")."""
        engine = self.backend.engine
        if engine is None:
            raise RuntimeError("AURORA is still starting.")

        def add(_):
            engine.conversation.add_user(text)
            engine.conversation.add_assistant(reply)
            self.backend.remote_exchange.emit(f"{device}, offline", text, reply)

        self.backend.on_gui(add)

    # --- What the phone did while the PC was away, and what it keeps for next time -------------------

    def add_reminder(self, text: str, due: datetime) -> dict:
        """A reminder made on the phone while the PC was away. From now on the PC keeps it (and rings the
        phone when it's due). One already past or too far ahead is skipped, not refused: the phone rang it
        itself or keeps it. Returns {"id"} or {"skipped": "past"|"too_far"}; ValueError if 20 are set."""
        tool = self.backend.tool("Reminders")
        if tool is None:
            raise RuntimeError("AURORA is still starting.")
        from aurora.tools.untrusted import one_line
        scheduler = tool.scheduler
        text = one_line(text)[:500] or "Time's up."
        due = due.replace(second=0, microsecond=0)
        now = scheduler.clock()
        if due <= now:
            return {"skipped": "past"}
        if (due - now).total_seconds() > settings.REMINDER_MAX_HOURS * 3600:
            return {"skipped": "too_far"}
        for reminder in scheduler.pending():
            if reminder.text == text and reminder.due.replace(second=0) == due:
                return {"id": reminder.id}            # already here (sent twice under different ids)
        return {"id": scheduler.add(text, due).id}

    def find_reminder(self, text: str, due: str) -> int | None:
        """The id of a pending reminder with this text and due ("YYYY-MM-DDTHH:MM"), as add_reminder keeps
        it; None if none (a retry of one whose reply was lost learns its id this way)."""
        from aurora.tools.untrusted import one_line
        text = one_line(text)[:500] or "Time's up."
        for reminder in self.reminders():
            if reminder["text"] == text and reminder["due"] == due:
                return reminder["id"]
        return None

    def _todos(self):
        tool = self.backend.tool("To-do") if self.backend is not None else None
        if tool is not None:
            return tool.store
        from aurora.automation.todos import TodoStore
        return TodoStore()

    def todos(self) -> list[dict]:
        return [{"uid": t["uid"], "text": t["text"], "done": t["done"], "updated": t["updated"]}
                for t in self._todos().items()]

    def todo_generation(self) -> str:
        return self._todos().generation()

    def add_todo(self, text: str, uid: str | None = None, changed_at: float | None = None) -> dict:
        return self._todos().add(text, uid, changed_at)

    def todo_done(self, uid: str, done: bool, changed_at: float | None = None) -> bool | str:
        return self._todos().set_done(uid, done, changed_at)

    def delete_todo(self, uid: str, changed_at: float | None = None) -> bool | str:
        return self._todos().delete(uid, changed_at)

    def vault_copy(self) -> dict:
        """Your secure memory for the phone, read-only, only if you switched "Keep a read-only copy on my
        phone" on while it was unlocked. Otherwise nothing (and the phone deletes any copy it has).
        Raises VaultError if the file can't be read just now (the phone then keeps its copy)."""
        from aurora.memory.vault import VaultReader
        entries = VaultReader().phone_entries()
        if entries is None:
            return {"on": False, "entries": []}
        return {"on": True, "entries": [{"id": e.id, "text": e.text, "updated": e.updated} for e in entries]}

    def phone_setup(self) -> dict:
        """What the phone needs to answer on its own: the contact Wikipedia asks for, and your town for weather."""
        return {"research_contact": settings.RESEARCH_CONTACT or "", "weather_place": settings.DEFAULT_LOCATION or ""}

    def clear_conversation(self) -> None:
        self.backend.on_gui(lambda _: self.backend.clear_conversation())

    def control(self, action: str) -> str:
        """The phone's few remote commands. Returns what happened, in words."""
        backend = self.backend
        if action == "pause":
            if backend.state != "running":
                return "AURORA isn't running."
            backend.on_gui(lambda _: backend.pause())
            return "Pausing AURORA (the model is unloaded to free memory)."
        if action == "start":
            if backend.state == "running":
                return "AURORA is already running."
            backend.on_gui(lambda _: backend.resume())
            return "Starting AURORA."
        if action == "stop_speaking":
            backend.on_gui(lambda _: backend.voice.stop())
            return "AURORA stopped speaking on the PC."
        raise ValueError(action)
