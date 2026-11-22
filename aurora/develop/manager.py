"""
The Develop page's engine: one job at a time on a background thread (making a change, or testing and
applying one after your yes), with Qt signals when anything changes. Starting a task, reading it and
pressing Test and apply are your actions; AURORA's suggestions only ever wait for you.
"""

from __future__ import annotations

import logging
import threading
import time
from datetime import date
from pathlib import Path

from PySide6.QtCore import QObject, Signal

from aurora.config import settings
from aurora.develop import suggestions
from aurora.develop.runner import Runner, TaskError, claude_path, signed_in
from aurora.develop.tasks import Task, TaskStore

logger = logging.getLogger(__name__)

SIGN_IN = ("Claude Code isn't signed in. In PowerShell: "
           "& \"$env:USERPROFILE\\.local\\bin\\claude.exe\" auth login")

current: "Developer | None" = None          # the window's Developer, for Chat requests (tool_plugins/develop.py)


class Developer(QObject):
    changed = Signal()                  # a task was added or moved on
    finished = Signal(int, str)         # task id, the status it reached (review, applied, failed, refused …)

    def __init__(self, store: TaskStore | None = None, runner: Runner | None = None, parent=None,
                 check_sign_in=signed_in):
        super().__init__(parent)
        self.store = store or TaskStore()
        self.runner = runner or Runner(self.store)
        self.check_sign_in = check_sign_in
        self._thread: threading.Thread | None = None
        self._lock = threading.Lock()
        self.signed_in: bool | None = None          # last known (checked on the worker thread)
        try:
            self.store.recover()
        except Exception:
            logger.warning("Develop: couldn't read the task list")

    # ------------------------------------------------------------------ state

    @property
    def busy(self) -> bool:
        return self._thread is not None and self._thread.is_alive()

    @property
    def rebuild_needed(self) -> bool:
        return (Path(settings.DEVELOP_DIR) / "rebuild_needed").exists()

    def _mark_rebuild(self) -> None:
        marker = Path(settings.DEVELOP_DIR) / "rebuild_needed"
        marker.parent.mkdir(parents=True, exist_ok=True)
        marker.write_text("Changes were applied; AURORA hasn't been rebuilt since.\n", encoding="utf-8")

    def ready(self) -> tuple[bool, str]:
        """Whether tasks can run, and if not, why. Quick: the sign-in itself is checked on the worker."""
        if claude_path() is None:
            return False, "Claude Code isn't installed. See Docs/SELF_DEVELOPMENT.md."
        if self.signed_in is False:
            return False, SIGN_IN
        return True, ""

    # ------------------------------------------------------------------ your actions

    def ask(self, request: str, auto_apply: bool = False) -> Task:
        """Your request: queued and started right away (if nothing else is running)."""
        task = self.store.add(request, source="you", auto_apply=auto_apply)
        logger.info("Develop: task %d requested", task.id)
        self.changed.emit()
        self.pump()
        return task

    def start(self, task_id: int) -> None:
        """Your OK to one of AURORA's suggestions (or to try a failed or refused task again)."""
        task = self.store.get(task_id)
        if task is None or task.status not in ("suggested", "failed", "refused"):
            return
        if task.source == "aurora" and not suggestions.still_valid(task.request):
            self.store.update(task_id, status="rejected", problem="This suggestion no longer points at a real file.")
        else:
            self.store.update(task_id, status="queued", problem="", tests="")
        self.changed.emit()
        self.pump()

    def test_and_apply(self, task_id: int) -> bool:
        """Your yes after reading a change: tests, then the merge, on the worker thread. False if busy."""
        task = self.store.get(task_id)
        if task is None or task.status != "review":
            return False
        return self._work(lambda: self.runner.test_and_apply(task), task.id)

    def reject(self, task_id: int) -> None:
        task = self.store.get(task_id)
        if task and task.status in ("suggested", "review", "failed", "queued"):
            self.runner.reject(task)
            self.changed.emit()

    def diff(self, task_id: int) -> str:
        task = self.store.get(task_id)
        return self.runner.diff(task) if task else ""

    # ------------------------------------------------------------------ running

    def pump(self) -> None:
        """Starts the next queued task, if nothing is running."""
        task = self.store.next_queued()
        if task is not None:
            self._work(lambda: self._make(task), task.id)

    def _make(self, task: Task) -> Task:
        self.signed_in = self.check_sign_in()
        if self.signed_in is False:
            return self.store.update(task.id, status="failed", problem=SIGN_IN)
        return self.runner.run(task)

    def _work(self, job, task_id: int) -> bool:
        with self._lock:
            if self.busy:
                return False

            def work():
                try:
                    result = job()
                    status = result.status if result else "failed"
                except TaskError as error:
                    current_task = self.store.get(task_id)
                    status = current_task.status if current_task else "failed"
                    if current_task and status in ("testing", "working"):
                        self.store.update(task_id, status="failed", problem=str(error))
                        status = "failed"
                    elif current_task:
                        self.store.update(task_id, problem=str(error))
                except Exception as error:                      # never leave a task stuck
                    logger.warning("Develop: job for task %d failed (%s)", task_id, type(error).__name__)
                    self.store.update(task_id, status="failed", problem=type(error).__name__)
                    status = "failed"
                if status == "applied":
                    self._mark_rebuild()
                with self._lock:
                    self._thread = None                         # so pump() below can start the next one
                self.changed.emit()
                self.finished.emit(task_id, status)
                self.pump()

            self._thread = threading.Thread(target=work, name=f"aurora-develop-{task_id}", daemon=True)
            self._thread.start()
        self.changed.emit()
        return True

    def refresh_sign_in(self) -> None:
        """Checks the sign-in in the background (for the page's status line)."""
        def check():
            self.signed_in = self.check_sign_in()
            self.changed.emit()
        threading.Thread(target=check, name="aurora-develop-signin", daemon=True).start()

    # ------------------------------------------------------------------ AURORA's ideas

    def suggest(self, log: Path | None = None, today: date | None = None) -> list[Task]:
        """At most DEVELOP_SUGGESTIONS_PER_DAY new suggestions from AURORA's log. They wait for your OK."""
        today = today or date.today()
        tasks = self.store.all()
        made_today = sum(1 for t in tasks if t.source == "aurora" and date.fromtimestamp(t.created) == today)
        room = settings.DEVELOP_SUGGESTIONS_PER_DAY - made_today
        if room <= 0:
            return []
        ideas = suggestions.find(Path(log or Path(settings.PROJECT_ROOT) / "Logs" / "aurora.log"),
                                 {t.request for t in tasks}, limit=room)
        added = [self.store.add(idea, source="aurora") for idea in ideas]
        if added:
            logger.info("Develop: %d suggestion(s) waiting for your OK", len(added))
            self.changed.emit()
        return added

    def wait(self, timeout: float = 30.0) -> bool:
        """For tests: waits until no job is running."""
        deadline = time.monotonic() + timeout
        while self.busy and time.monotonic() < deadline:
            time.sleep(0.05)
        return not self.busy
