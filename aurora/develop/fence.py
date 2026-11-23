"""
The fence: which files AURORA's self-development may change. Enforced here, in code, on the actual
git diff of every change (and again before applying), whatever the coding AI was told. A change
touching anything outside the fence is thrown away whole.

The fence protects FILES. It can't stop code in an allowed file from doing something unwanted when
it runs, so nothing AURORA writes runs on this PC until you've read it (see runner.py and scan.py).

Allowed: AURORA's features and pages, its own AI (aurora_core), docs and most tests. Everything else
is protected, including anything new or unlisted: permissions and confirmations, the internet gate,
Gmail, the phone link, alerts, settings, secrets, devices and automation, startup, logging, the
build, dependencies, test configuration and the tests guarding those areas, the package files that
load first, and this feature itself (it can't move its own fence).
"""

from __future__ import annotations

import unicodedata
from fnmatch import fnmatchcase
from pathlib import PurePosixPath

# Where changes may go (git paths, forward slashes; compared case-insensitively).
ALLOWED = (
    "aurora/**",
    "aurora_core/**",
    "Tests/**",
    "Docs/**",
    "README.md",
)

# Never, even inside ALLOWED.
PROTECTED = (
    # Safety rules: permissions, confirmations, tool execution, untrusted content, what loads first
    "aurora/__init__.py", "aurora/kernel/**", "aurora/tools/**", "aurora/tool_plugins/registry.py",
    "aurora/tool_plugins/__init__.py", "aurora/routing/intent.py",
    # Internet access control
    "aurora/network/**",
    # Gmail: sign-in, tokens, sending, audit, secrets
    "aurora/email/**", "aurora/tool_plugins/gmail.py", "aurora/tool_plugins/gmail_reply.py",
    # The phone link, calls and emergency alerts
    "aurora/mobile/**", "aurora/alerts/**", "aurora/interface/mobile_bridge.py", "aurora/interface/phone_view.py",
    # Settings (permission grants, network services), personal settings
    "aurora/config/**",
    # Devices, hardware, automation that acts without asking each time
    "aurora/devices/**", "aurora/automation/**", "aurora/tool_plugins/devices.py", "aurora/tool_plugins/apps.py",
    "aurora/tool_plugins/files.py", "aurora/tool_plugins/schedule.py",
    # Startup, single instance, Windows integration, the wake helper, logging
    "aurora/interface/app.py", "aurora/interface/backend.py", "aurora/interface/windows/**", "aurora/wake/**",
    "aurora/utils/log.py",
    # This feature
    "aurora/develop/**", "aurora/interface/develop_view.py", "aurora/tool_plugins/develop.py",
    # Your secure memory: only you change it (AURORA reads it); its code and page are off limits too
    "aurora/memory/vault.py", "aurora/memory/auto.py", "aurora/interface/vault_panel.py",
    "aurora/interface/memory_view.py", "Tests/test_vault.py",
    # The tests guarding the protected areas
    "Tests/test_develop.py", "Tests/test_alerts.py", "Tests/test_gmail.py", "Tests/test_mobile.py",
    "Tests/test_phone*.py", "Tests/test_permissions*.py", "Tests/test_network*.py", "Tests/test_gate*.py",
    "Tests/test_automation*.py", "Tests/test_devices*.py", "Tests/test_wake*.py", "Tests/test_executor*.py",
    "Tests/test_tool_execution*.py", "Tests/test_kernel*.py", "Tests/test_log_privacy*.py",
    "Tests/test_windows_integration*.py", "Tests/test_settings*.py", "Tests/test_untrusted*.py",
    "Tests/test_security*.py", "Tests/test_routing*.py", "Tests/test_browser*.py", "Tests/test_agents*.py",
    "Tests/test_workflows*.py", "Tests/test_research*.py", "Tests/test_knowledge*.py", "Tests/test_memory_system*.py",
    "Tests/test_news*.py", "Tests/test_interface*.py", "Tests/test_command_centre*.py",
    # Docs that describe protected features' safety
    "Docs/ALERTS.md", "Docs/GMAIL_SETUP.md", "Docs/SELF_DEVELOPMENT.md", "Docs/SECURITY*.md",
    "Docs/SECURE_MEMORY*.md",
)

# File names protected wherever they are: test and tool configuration, and files Python or git load
# by themselves (a nested conftest.py or a .pth file runs without being imported).
PROTECTED_NAMES = (
    "conftest.py", "pytest.ini", "tox.ini", "setup.cfg", "setup.py", "pyproject.toml", "sitecustomize.py",
    "usercustomize.py", "*.pth", ".gitattributes", ".gitmodules", ".gitignore", "__main__.py",
)

# Anything else (build, dependencies, the phone app, firmware, git and tool settings) is outside
# ALLOWED and therefore protected: packaging/**, Requirements.txt, android/**, firmware/**,
# command_centre.py, main.py, .github/**, .claude/**, LICENSE.


def _match(path: str, pattern: str) -> bool:
    pattern = pattern.casefold()
    if pattern.endswith("/**"):
        return path.startswith(pattern[:-2])
    return fnmatchcase(path, pattern)


def normal(path: str) -> str | None:
    """The path in one canonical form (forward slashes, case-folded), or None if it's odd in any way
    Windows could read differently: empty or "." / ".." parts, a trailing dot or space, an 8.3 short
    name (FOO~1), a drive or stream colon, control or non-ASCII characters."""
    path = path.replace("\\", "/")
    while path.startswith("./"):
        path = path[2:]
    if not path or not path.isascii() or unicodedata.normalize("NFKC", path) != path:
        return None
    parts = path.split("/")
    for part in parts:
        if part in ("", ".", "..") or part.endswith((".", " ")) or ":" in part:
            return None
        if any(ord(ch) < 32 for ch in part) or ("~" in part and any(c.isdigit() for c in part.split("~", 1)[1][:1])):
            return None
    return path.casefold()


def allowed(path: str) -> bool:
    """True if [path] (a git path) may be changed by self-development."""
    p = normal(path)
    if p is None:
        return False
    if any(fnmatchcase(PurePosixPath(p).name, name.casefold()) for name in PROTECTED_NAMES):
        return False
    if any(_match(p, pattern) for pattern in PROTECTED):
        return False
    # A folder can stand in for a module of the same name (Python prefers aurora/routing/intent/ to
    # aurora/routing/intent.py), so a protected module's name is protected as a folder too.
    parts = p.split("/")
    for depth in range(1, len(parts)):
        stand_in = "/".join(parts[:depth]) + ".py"
        if any(_match(stand_in, pattern) for pattern in PROTECTED if not pattern.endswith("/**")):
            return False
    return any(_match(p, pattern) for pattern in ALLOWED)


def violations(changes: list[tuple[str, str]]) -> list[str]:
    """The paths in a change list [(status, path), ...] (from `git diff --name-status`, renames as
    both old and new path) that are outside the fence."""
    return sorted({path for _, path in changes if not allowed(path)})


def code_free(paths) -> bool:
    """True if every changed file is documentation (no code runs from it): the only kind of change
    that may apply itself without your read-through."""
    paths = list(paths)
    return bool(paths) and all((normal(p) or "").endswith((".md", ".txt")) and allowed(p) for p in paths)


def protected_summary() -> str:
    """For the coding AI's instructions (the fence is enforced afterwards regardless)."""
    return ("You may change only: " + ", ".join(ALLOWED) + ". Never change: " + ", ".join(PROTECTED) +
            ", or any file named " + ", ".join(PROTECTED_NAMES) + ". Anything outside the allowed list "
            "(packaging, dependencies, android, firmware, .claude, git settings) is also off limits.")
