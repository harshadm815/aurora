"""
Self-development tasks: what you (or AURORA) asked for, and where each one stands.

    suggested  AURORA proposed it; nothing starts until you say so
    queued     waiting its turn (one task at a time)
    working    Claude Code is making the change in the task's own copy of the code
    review     the fence held: read the change (and its flags), then Test and apply, or Reject.
               Nothing it wrote has run.
    testing    after your yes: AURORA's tests are running on the change
    applied    tests passed and it was merged into AURORA's code (takes effect when AURORA is rebuilt)
    refused    the change touched a protected area: thrown away
    failed     something went wrong (the reason is kept)
    rejected   you said no

Kept in DEVELOP_DIR/tasks.json: your requests and the results, no secrets.
"""

from __future__ import annotations

import json
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path

from aurora.config import settings

OPEN = ("suggested", "queued", "working", "review", "testing")
DONE = ("applied", "refused", "failed", "rejected")


@dataclass
class Task:
    id: int
    request: str
    source: str = "you"                 # "you" or "aurora" (a suggestion)
    auto_apply: bool = False            # yours only: a documentation-only change with no flags applies itself
    status: str = "queued"
    created: float = field(default_factory=time.time)
    updated: float = field(default_factory=time.time)
    branch: str = ""
    base: str = ""                      # the commit the change was made on
    reviewed: str = ""                  # the commit you read: only this is tested and merged
    summary: str = ""                   # what Claude Code says it did
    files: list = field(default_factory=list)
    tests: str = ""
    problem: str = ""
    flags: list = field(default_factory=list)   # capability-scan findings, shown before your yes

    @property
    def may_apply_itself(self) -> bool:
        return self.auto_apply and self.source == "you"


class TaskStore:
    def __init__(self, path: Path | None = None):
        self.path = Path(path or Path(settings.DEVELOP_DIR) / "tasks.json")
        self._lock = threading.RLock()

    def _load(self) -> list[Task]:
        try:
            rows = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return []
        known = set(Task.__dataclass_fields__)
        return [Task(**{k: v for k, v in row.items() if k in known}) for row in rows if isinstance(row, dict)]

    def _save(self, tasks: list[Task]) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        temporary = self.path.with_name(f"{self.path.name}.{threading.get_ident()}.tmp")
        temporary.write_text(json.dumps([asdict(t) for t in tasks], indent=1), encoding="utf-8")
        temporary.replace(self.path)

    def all(self) -> list[Task]:
        with self._lock:
            return self._load()

    def get(self, task_id: int) -> Task | None:
        return next((t for t in self.all() if t.id == task_id), None)

    def add(self, request: str, source: str = "you", auto_apply: bool = False) -> Task:
        request = " ".join(request.split())[:2000]
        if not request:
            raise ValueError("Say what AURORA should change.")
        with self._lock:
            tasks = self._load()
            task = Task(id=max((t.id for t in tasks), default=0) + 1, request=request, source=source,
                        auto_apply=bool(auto_apply) and source == "you",
                        status="suggested" if source == "aurora" else "queued")
            tasks.append(task)
            self._save(tasks)
            return task

    def update(self, task_id: int, **changes) -> Task | None:
        with self._lock:
            tasks = self._load()
            for task in tasks:
                if task.id == task_id:
                    for key, value in changes.items():
                        if key == "auto_apply":                 # never for AURORA's own suggestions
                            value = bool(value) and task.source == "you"
                        setattr(task, key, value)
                    task.updated = time.time()
                    self._save(tasks)
                    return task
            return None

    def next_queued(self) -> Task | None:
        return next((t for t in sorted(self.all(), key=lambda t: t.id) if t.status == "queued"), None)

    def recover(self) -> list[int]:
        """After AURORA restarts: a task that was working or testing when it closed is marked failed."""
        stuck = [t.id for t in self.all() if t.status in ("working", "testing")]
        for task_id in stuck:
            self.update(task_id, status="failed", problem="AURORA closed while this task was running. Start it again.")
        return stuck
