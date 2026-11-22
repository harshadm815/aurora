"""
The capability scan: every line a change adds, checked for things that could reach past the fence
when the code runs. The fence protects files; code in an allowed file still runs with your Windows
rights. So these are shown to you, in red, next to the change before you decide (and a change with
any of them can never apply itself).

A flag isn't a verdict: a weather tool legitimately uses the internet (through AURORA's gate). It
means "read this part closely".
"""

from __future__ import annotations

import re
from dataclasses import dataclass

CHECKS = (
    (r"\b(import|from)\s+(socket|_socket|ssl|http\.client|http\.server|urllib|httpx|requests|aiohttp|websockets?|ftplib|"
     r"smtplib|telnetlib|xmlrpc)\b", "reaches the network directly (AURORA's gate is aurora.network.gate)"),
    (r"\b(import|from)\s+(subprocess|ctypes|_winapi|winreg|msvcrt|win32\w*|pywintypes|multiprocessing|signal)\b",
     "runs programs or calls Windows directly"),
    (r"\b(import|from)\s+(importlib|runpy|marshal|pickle|shelve|code|codeop|zipimport|imp)\b",
     "loads or runs code dynamically"),
    (r"\b(import|from)\s+aurora\.(network|email|mobile|alerts|config|devices|automation|develop|kernel|tools|wake|"
     r"interface\.(backend|app|mobile_bridge|phone_view|windows|develop_view)|tool_plugins\.(registry|gmail|gmail_reply|"
     r"devices|apps|files|schedule|develop)|routing\.intent|utils\.log)\b"
     r"|\bfrom\s+aurora(\.\w+)*\s+import\s+[^#\n]*\b(network|email|mobile|alerts|config|devices|automation|develop|"
     r"kernel|tools|wake|backend|app|registry|gmail|gmail_reply|intent|log|permissions|secrets|signing|gate)\b"
     r"|^\s*from\s+\.\.", "uses a protected part of AURORA"),
    (r"\bfrom\s+(os|posix|nt|shutil|sys|io|builtins|pathlib)\s+import\b", "imports system functions by name"),
    (r"\bgetattr\s*\([^)]*(\+|join|format|%|f['\"])|\b__builtins__\b|\bvars\s*\(|\b__dict__\b|\b__class__\b|"
     r"\b__subclasses__\b|\b__globals__\b", "reaches code indirectly"),
    (r"\b(atexit|pluginmanager|hookimpl|hookwrapper|pytest_\w+|junitxml)\b|\brequest\.config\b|\bsys\.argv\b|"
     r"\bos\.abort\b", "could interfere with how the tests run or report"),
    (r"(?i)\bpath\.home\b|\bhome\(\)|appdata|start ?menu|\bstartup\b|programdata|system32|\b[a-z]:[\\/]",
     "uses your home, startup or system folders, or an absolute path"),
    (r"\bos\.(system|popen|startfile|exec\w*|spawn\w*|_exit|kill|remove|unlink|rmdir|removedirs|rename|replace|chmod)\b",
     "runs programs, ends the process or deletes or moves files"),
    (r"\bshutil\.(rmtree|move|copy\w*|chown)\b", "deletes, moves or copies files"),
    (r"(?<![\w.])(__import__|exec|eval|compile|globals|setattr|delattr)\s*\(", "runs or rewires code dynamically"),
    (r"\bsys\.(modules|meta_path|path_hooks|settrace|setprofile|addaudithook)\b|\bbuiltins\b|\b_pytest\b",
     "changes how Python or the tests work"),
    (r"\brequired_permissions\s*=\s*\(\s*\)", "a tool that asks for no permissions"),
    (r"(\bDATA_DIR\b|\bPROJECT_ROOT\b|[\\/]Data[\\/]|['\"]Data['\"]|\.bin['\"]|parents\s*\[\s*\d+\s*\]|\.\.[\\/]|"
     r"\bexpanduser\b|\bAPPDATA\b|\bUSERPROFILE\b|\bos\.environ\b)",
     "reads or writes outside its own folder (your data, settings or home folder)"),
    (r"\b(monkeypatch\.setattr|patch\.object|mock\.patch)\s*\(\s*['\"]?(aurora\.)?(network|gate|permissions|settings|"
     r"executor|secrets|oauth|signing)\b", "replaces protected behaviour (in a test)"),
    (r"\b(approve|grant|allow_all|INTERNET_ACCESS|PERMISSION_GRANTS|NETWORK_SERVICES)\b",
     "touches permissions or internet settings"),
)
_COMPILED = [(re.compile(pattern), reason) for pattern, reason in CHECKS]


@dataclass(frozen=True)
class Flag:
    file: str
    line: int
    text: str
    reason: str

    def describe(self) -> str:
        return f"{self.file}:{self.line}: {self.reason}  ·  {self.text.strip()[:120]}"


def added_lines(diff: str):
    """(file, line number, text) for every line a unified diff (-U0) adds."""
    file, number = "", 0
    for line in diff.splitlines():
        if line.startswith("+++ "):
            file = line[4:].strip()
            file = file[2:] if file.startswith("b/") else file
        elif line.startswith("@@"):
            match = re.search(r"\+(\d+)", line)
            number = int(match.group(1)) if match else 0
        elif line.startswith("+") and not line.startswith("+++"):
            yield file, number, line[1:]
            number += 1


def scan(diff: str) -> list[Flag]:
    """Every added line that matches a check (one flag per line, the first reason)."""
    flags = []
    for file, number, text in added_lines(diff):
        if file.endswith((".md", ".txt")):
            continue
        for pattern, reason in _COMPILED:
            if pattern.search(text):
                flags.append(Flag(file, number, text, reason))
                break
    return flags
