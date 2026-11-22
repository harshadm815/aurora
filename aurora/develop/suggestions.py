"""
AURORA's own improvement ideas, from its log: errors that keep happening in files it's allowed to
change. Each becomes a "suggested" task that waits for your OK; a suggestion never applies itself.

Log text can come from outside (a web page's title, an email subject in an error message), so a
suggestion is built ONLY from fixed wording, a file path that matches a strict pattern and exists in
AURORA's code, and an exception class name: nothing else from the log reaches Claude Code.
"""

from __future__ import annotations

import re
from collections import Counter
from pathlib import Path

from aurora.config import settings
from aurora.develop import fence

_FRAME = re.compile(r'^\s+File "[^"]*?[\\/](aurora[\\/][A-Za-z0-9_\\/]+\.py)", line \d+, in [A-Za-z_][A-Za-z0-9_]*\s*$')
_EXCEPTION = re.compile(r"^([A-Z][A-Za-z0-9_]{2,60}(?:Error|Exception))(?::|\s*$)")
_PATH = re.compile(r"^aurora/[A-Za-z0-9_/]+\.py$")
_REQUEST = re.compile(r'^Fix a recurring problem: (\w+) happened (\d+) times recently in (aurora/[A-Za-z0-9_/]+\.py)\. ')
MIN_TIMES = 3


def _real(path: str) -> bool:
    return bool(_PATH.match(path)) and fence.allowed(path) and (Path(settings.PROJECT_ROOT) / path).is_file()


def find(log: Path, already: set[str], limit: int = 2, tail_bytes: int = 2_000_000) -> list[str]:
    """Up to [limit] requests for exceptions seen at least MIN_TIMES times in the log's last part, raised in
    files the fence allows, and not already suggested ([already]: earlier requests)."""
    try:
        with open(log, "rb") as source:
            source.seek(0, 2)
            source.seek(max(0, source.tell() - tail_bytes))
            lines = source.read().decode("utf-8", errors="replace").splitlines()
    except OSError:
        return []
    counts: Counter = Counter()
    where = None
    for line in lines:
        frame = _FRAME.match(line)
        if frame:
            where = frame.group(1).replace("\\", "/")     # the innermost frame wins (the last one listed)
            continue
        if where is not None:
            exception = _EXCEPTION.match(line)
            if exception:
                counts[(where, exception.group(1))] += 1
                where = None
            elif not line.startswith(" "):
                where = None                               # not a traceback's last line: forget the frame
    ideas = []
    for (path, name), times in counts.most_common():
        if times < MIN_TIMES or not _real(path):
            continue
        request = (f"Fix a recurring problem: {name} happened {times} times recently in {path}. Find the cause and "
                   "handle it properly, with a test.")
        if any(f" {name} " in old and path in old for old in already):
            continue
        ideas.append(request)
        if len(ideas) >= limit:
            break
    return ideas


def still_valid(request: str) -> bool:
    """A suggestion's request is still exactly AURORA's own wording about a real, allowed file."""
    match = _REQUEST.match(request)
    return bool(match) and _real(match.group(3))
