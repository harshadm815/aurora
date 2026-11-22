# Self-development: AURORA improves its own code

AURORA 0.62.0. AURORA can change its own code, using **Claude Code** (installed 2026-11-22, signed in
with your Claude Pro plan) as the programmer.

**The one rule that makes it safe: nothing AURORA writes runs on this PC until you've read it.** A
fence (in code) decides which files may change at all. A capability scan points out anything in a
change that could reach past the fence when it runs. You read the change, and only then press **Test
and apply**.

## How a change happens

1. **You ask:**
   - on the **Develop** page; or
   - in Chat, for example "AURORA, change your code so that the weather answer includes humidity".
     AURORA repeats the request and asks yes or no first.

   AURORA can also **suggest** a fix itself, for an error that keeps appearing in its log (at most 2
   a day, only in files it may change). The suggestion is built from fixed wording, a checked file
   path and an error name: nothing else from the log reaches Claude Code. It waits until you press
   **Start this**.
2. **A separate copy:**
   - It's a git *worktree* of AURORA's committed code, on its own branch (`aurora/task-N`).
   - It lives in `%LOCALAPPDATA%\AURORA-develop\work`, outside the AURORA folder, away from your data.
   - Your running AURORA, your settings (`local_settings.py`) and your data are never in it.
3. **Claude Code works in that copy, locked down:**
   - `--restricted` and `--safe-mode`: it can only **read and edit files in that copy**;
   - no commands, no running code, no web, no plugins, hooks or MCP servers;
   - anything that would ask for permission is refused automatically;
   - its environment has nothing that looks like a key or password.
4. **Checks without running anything:**
   - **git can't be tricked into running anything:**
     - AURORA names the repository and the folder explicitly in every git command;
     - it switches off git's hooks, file monitors and filter programs (Git LFS included);
     - it reads file attributes from the original code, not the copy;
     - any new or changed `.gitattributes`, `.lfsconfig` or `.gitmodules` is refused before git looks
       at the copy;
     - git settings from AURORA's own environment are never passed on.
   - **Refused** if the copy's link to git was changed, or if it wrote files git ignores (they'd be
     invisible in the change you read).
   - **The fence,** on the actual `git diff`. If even one protected file was touched (renames and
     copies count under both names), **the whole change is thrown away.**
   - **Ordinary files only:** links, submodules and executable files are refused.
   - **The change is committed and its id recorded.** That exact commit is what you read, test and
     merge, and the folder Claude Code wrote in is deleted.
   - **The capability scan** marks every added line that reaches the network, runs programs,
     touches protected parts of AURORA, reads or writes outside its folder (your data, home folder,
     environment, startup folder), loads code dynamically, reaches code indirectly or by disguised
     imports, or could interfere with how the tests run. A flag isn't a verdict, just a "read this
     closely". No flags isn't a guarantee either: it's a reading aid.
5. **Review:** the task waits for you. Read Claude Code's summary, the red flags and **Show the
   change** (every line, nothing hidden as "binary"). Then **Test and apply**, or **Reject**.
   - **Apply by itself:** if you ticked "Apply by itself if it only changes documentation", a change
     to `.md` and `.txt` files only, with no flags, applies without waiting. A change with any code
     always waits for you.
6. **Test and apply** (your yes):
   - AURORA's full test suite runs, about 30 minutes, on **a fresh copy of exactly the commit you
     read**.
   - Results are read from a **report written outside the copy**, so quitting early or skipping the
     guard tests shows up as a failure. Everything the tests start is ended with them.
   - Code that runs can still interfere with its own test run (pytest's plugin hooks, for example).
     After your read, the tests are a strong check, not proof. That's why your read comes first.
   - A failing test gets one more run, because a few window tests are timing-sensitive on this PC.
     A second failure fails the task.
   - **Tripwire:** every protected file in the AURORA folder, your personal settings, and git's own
     settings, hooks, branch pointers and object-store settings are fingerprinted before and after.
     Any difference throws the change away and says so.
   - Then the fence is checked **again** on exactly what would merge, and **only the commit you read**
     is merged, as a commit, so it can always be undone with git.
7. **Rebuild and restart AURORA** (Develop page; the reminder survives a restart):
   1. AURORA closes.
   2. The new version is built into the first build folder McAfee isn't holding. It never builds
      over the one you're running, and it stops on a real build error.
   3. The shortcuts are pointed at it.
   4. AURORA starts again in the notification area.

   If the build fails, the previous AURORA starts again.

## The fence (aurora/develop/fence.py)

**May change:** `aurora/`, `aurora_core/` (its own AI), `Tests/`, `Docs/`, `README.md`, except the
protected parts below.

Paths are compared case-insensitively. Odd path forms are refused outright: `..`, a trailing dot
or space, 8.3 short names, colons, non-ASCII or look-alike characters.

| Protected | Why |
|---|---|
| `aurora/__init__.py`, `aurora/kernel/`, `aurora/tools/`, `tool_plugins/registry.py`, `tool_plugins/__init__.py`, `routing/intent.py` | permissions, yes/no confirmations, tool execution, untrusted content, and what loads first |
| `aurora/network/` | the internet gate |
| `aurora/email/`, `tool_plugins/gmail*.py` | Gmail sign-in, tokens, sending, the audit |
| `aurora/mobile/`, `aurora/alerts/`, `interface/mobile_bridge.py`, `interface/phone_view.py` | the phone link, pairing, keys, calls, emergency calls |
| `aurora/config/` | permission grants, internet services, your personal settings |
| `aurora/devices/`, `aurora/automation/`, `tool_plugins/devices.py`, `apps.py`, `files.py`, `schedule.py` | things that act in the world or without asking each time |
| `interface/app.py`, `interface/backend.py`, `interface/windows/`, `aurora/wake/`, `utils/log.py` | startup, the single-instance guard, Windows integration, logging |
| `aurora/develop/`, `interface/develop_view.py`, `tool_plugins/develop.py` | this feature, so it can't move its own fence |
| the tests guarding all of the above (`test_develop`, `test_alerts`, `test_gmail`, `test_mobile`, `test_phone*`, `test_tool_execution*`, `test_kernel*`, `test_settings*`, `test_routing*` …) | tests can't be weakened to let a change through |
| **Anywhere:** `conftest.py`, `pytest.ini`, `tox.ini`, `setup.cfg`, `setup.py`, `pyproject.toml`, `sitecustomize.py`, `usercustomize.py`, `*.pth`, `.gitattributes`, `.gitmodules`, `.gitignore`, `__main__.py` | files that configure the tests or run by themselves |
| `Docs/ALERTS.md`, `GMAIL_SETUP.md`, `SELF_DEVELOPMENT.md`, `SECURITY*.md` | the safety documentation |

**Everything else** (the build, dependencies, the phone app, firmware, `.claude`, git settings, new
top-level files) is outside the allowed areas, so it's protected as well.

## Limits (honestly)

- **The fence protects files, not behaviour.** Code in an allowed file runs inside AURORA with your
  Windows rights. It could read your encrypted sign-ins, which your account can decrypt, or reach
  the internet without AURORA's gate. That's why every change with code waits for your read-through,
  why the capability scan exists, and why **Test and apply** asks whether you've read it.
- **No full sandbox.** On one Windows PC, a real sandbox would mean a separate low-privilege account
  or Windows Sandbox for the tests. That's possible later if you want it.
- **What Claude Code reads:** AURORA's committed code, sent to Anthropic, as in a chat with Claude.
- **Cost:** each task uses your Claude plan's usage (Pro has limits per 5 hours and per week).
- **The internet gate doesn't cover Claude Code.** It talks to Anthropic directly; starting a task
  is your yes to that.
- **Sign-in:** if it ends, run `& "$env:USERPROFILE\.local\bin\claude.exe" auth login` in PowerShell.

## How it was checked (2026-11-22)

**First design, reviewed by three attackers and a verifier, 21 confirmed findings.** The serious
ones:
- the tests ran unread code with your rights;
- a stray `Tests/pytest.ini`, a nested `conftest.py`, or a test that quits early could make failing
  tests "pass", and auto-apply would then merge the change unseen;
- `aurora/__init__.py` and the tool registry were editable;
- path tricks like `AURORA/Network/gate.py`;
- log text could inject instructions into suggestions;
- a stalled task queue, and a rebuild that could delete the fallback.

**The redesign, reviewed again (a fix checker and an attacker):**
- 8 of the 14 fixes held; 6 needed more work.
- 6 new holes were found. The two serious ones could still run code before your read: a rewritten
  link to git, and files git ignores. Also: merging the branch by name rather than the commit you
  read, tests faking a pass through pytest hooks, and git hooks planted by tests.
- Also: a folder standing in for a protected module, scan disguises, leftover processes, more
  unprotected guard tests, and Chat false positives.

**A third, narrower round (loop until dry)** found 5 smaller issues, all fixed:
- an attributes file in the copy could start Git LFS's filter program during AURORA's own `git add`,
  before the fence check;
- the test copy could stay behind because ended processes still held files;
- a timeout didn't stop a program when Windows refused the job object;
- the tripwire didn't watch git's branch pointers or "replace" records;
- git settings in AURORA's own environment were passed on.

**A real end-to-end run with Claude Code** (a one-sentence documentation request) went through the
locked-down path to "review", correctly, with a test it added, and was rejected without merging.

**Current version:** 126 tests in `Tests/test_develop.py`.
