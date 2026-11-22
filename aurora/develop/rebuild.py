"""
"Rebuild and restart" after a change was applied: a small separate process waits until AURORA has
closed (gracefully, by AURORA itself), builds the new version into the first build folder that isn't
locked (McAfee sometimes holds old ones), points the desktop and taskbar shortcuts at it and starts it
in the notification area. Building needs this PC's Python environment (I:\\Aurora\\.venv).
"""

from __future__ import annotations

import logging
import os
import subprocess
import sys
import time
from pathlib import Path

from aurora.config import settings

logger = logging.getLogger(__name__)

FOLDERS = ("dist-new", "dist-2", "dist-3", "dist-4", "dist-5")
DETACHED = 0x00000008 | 0x00000200 | 0x08000000          # detached, own group, no window


def python() -> Path:
    return Path(settings.PROJECT_ROOT) / ".venv" / "Scripts" / "python.exe"


def possible() -> bool:
    return os.name == "nt" and python().is_file() and (Path(settings.PROJECT_ROOT) / "packaging" / "build_windows.py").is_file()


def launch(pid: int | None = None) -> None:
    """Starts the rebuilder; AURORA should then close itself (the rebuilder waits for it)."""
    previous = sys.executable if getattr(sys, "frozen", False) else ""
    subprocess.Popen([str(python()), "-m", "aurora.develop.rebuild", str(pid or os.getpid()), previous],
                     cwd=str(settings.PROJECT_ROOT), creationflags=DETACHED, close_fds=True)
    logger.info("Develop: rebuild started; AURORA will close and come back")


def _running(pid: int) -> bool:
    import ctypes
    handle = ctypes.windll.kernel32.OpenProcess(0x1000, False, pid)        # PROCESS_QUERY_LIMITED_INFORMATION
    if not handle:
        return False
    code = ctypes.c_ulong()
    ctypes.windll.kernel32.GetExitCodeProcess(handle, ctypes.byref(code))
    ctypes.windll.kernel32.CloseHandle(handle)
    return code.value == 259                                               # STILL_ACTIVE


def _shortcuts(exe: Path) -> None:
    script = (
        "$sh = New-Object -ComObject WScript.Shell; "
        "foreach ($l in @([Environment]::GetFolderPath('Desktop') + '\\AURORA Command Centre.lnk', "
        "\"$env:APPDATA\\Microsoft\\Internet Explorer\\Quick Launch\\User Pinned\\TaskBar\\AURORA Command Centre.lnk\")) {"
        " if (Test-Path $l) { $s = $sh.CreateShortcut($l); $s.TargetPath = $env:AURORA_EXE;"
        " $s.WorkingDirectory = (Split-Path $env:AURORA_EXE); $s.IconLocation = \"$env:AURORA_EXE,0\"; $s.Save() } }")
    subprocess.run(["powershell", "-NoProfile", "-Command", script], env={**os.environ, "AURORA_EXE": str(exe)},
                   capture_output=True, timeout=60, creationflags=0x08000000)


def main(arguments: list[str]) -> int:
    from aurora.utils.log import setup_logging
    setup_logging()
    pid = int(arguments[0]) if arguments else 0
    for _ in range(120):                                  # up to 2 minutes for AURORA to close
        if not pid or not _running(pid):
            break
        time.sleep(1)
    root = Path(settings.PROJECT_ROOT)
    previous = Path(arguments[1]) if len(arguments) > 1 and arguments[1] else None
    for folder in FOLDERS:
        if previous and (root / folder) in previous.parents:
            continue                                      # never rebuild over the fallback
        built = subprocess.run([str(python()), "packaging/build_windows.py", "--into", folder], cwd=root,
                               capture_output=True, text=True, encoding="utf-8", errors="replace",
                               creationflags=0x08000000)
        if "Built " in built.stdout:
            exe = root / folder / "AURORA Command Centre" / "AURORA Command Centre.exe"
            _shortcuts(exe)
            marker = Path(settings.DEVELOP_DIR) / "rebuild_needed"
            if marker.exists():
                marker.unlink()
            subprocess.Popen([str(exe), "--minimized"], cwd=str(exe.parent), creationflags=DETACHED)
            logger.info("Develop: rebuilt into %s and restarted", folder)
            return 0
        if "in use" not in built.stdout:                  # a real build failure: don't wreck the other folders
            logger.warning("Develop: the build failed (not a locked folder); stopping")
            break
    logger.warning("Develop: rebuild failed in every folder; starting the previous AURORA")
    if previous and previous.is_file():
        subprocess.Popen([str(previous), "--minimized"], cwd=str(previous.parent), creationflags=DETACHED)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
