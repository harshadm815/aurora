"""
Starts the AURORA Command Centre.

    command_centre.py              open the window
    command_centre.py --minimized  start in the notification area (used by "start with Windows")
    command_centre.py --wake       start (or wake the running one), greet and listen (the Wake Engine)
    command_centre.py --wake-helper   the Wake Engine's small background helper (no main window)
    command_centre.py --phone-helper  lets the paired phone start AURORA while it's closed (no window)
    command_centre.py --train …    run a training job (used by the Training monitor; no window)
    command_centre.py --voice-check / --vision-check   self-tests (no window)
    command_centre.py --voice-studio JOB.json   make one voiceover (used by Voice Studio; no window)

Only one Command Centre runs per Windows user: launching it again just
brings the running one to the front.
"""

import argparse
import logging
import sys

from aurora.utils.log import setup_logging

logger = logging.getLogger("aurora.interface")


def parse(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(prog="AURORA Command Centre", add_help=False)
    parser.add_argument("--minimized", action="store_true")
    parser.add_argument("--wake", action="store_true")
    known, _ = parser.parse_known_args(argv[1:])
    return known


def train(arguments: list[str]) -> int:
    """`--train …`: run AURORA's trainer instead of opening the window.

    The Training monitor starts runs this way as a separate process, so the
    packaged .exe (which has no Python of its own to call) can train too.
    The arguments are those of `python -m aurora_core.training`."""
    import os

    setup_logging()
    if sys.stdout is None:                     # the windowed .exe has no console
        sys.stdout = open(os.devnull, "w", encoding="utf-8")
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w", encoding="utf-8")
    from aurora_core.training.__main__ import main

    logger.info("Training run started from the Command Centre")
    return main(arguments)


def voice_check(arguments: list[str]) -> int:
    """`--voice-check [--out results.json]`: the voice loop-back test (speech
    synthesis -> file -> recognition), without a window, microphone or sound.
    Lets the packaged .exe prove its voice parts work."""
    import os

    setup_logging()
    if sys.stdout is None:
        sys.stdout = open(os.devnull, "w", encoding="utf-8")
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w", encoding="utf-8")
    from aurora.voice.selftest import main

    return main(arguments)


def vision_check(arguments: list[str]) -> int:
    """`--vision-check [--labels labels.json] [--out results.json]`: the vision
    self-check (pictures made in memory; no camera, no window), or a benchmark
    on labelled photos. Lets the packaged .exe prove its vision parts work."""
    import os

    setup_logging()
    if sys.stdout is None:
        sys.stdout = open(os.devnull, "w", encoding="utf-8")
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w", encoding="utf-8")
    from aurora.vision.evaluate import main

    return main(arguments)


def run(argv: list[str] | None = None) -> int:
    argv = list(argv if argv is not None else sys.argv)
    if argv[1:2] == ["--train"]:
        return train(argv[2:])
    if argv[1:2] == ["--voice-studio"]:
        from aurora.voice.studio_worker import main as voice_studio
        return voice_studio(argv[2:])
    if argv[1:2] == ["--voice-check"]:
        return voice_check(argv[2:])
    if argv[1:2] == ["--vision-check"]:
        return vision_check(argv[2:])
    if argv[1:2] == ["--phone-helper"]:
        from aurora.mobile.launcher import main as phone_helper
        return phone_helper(argv[2:])
    if argv[1:2] == ["--wake-helper"]:
        setup_logging()
        from aurora.wake.helper import main as wake_helper
        return wake_helper(argv[2:])
    options = parse(argv)
    setup_logging()

    try:
        from PySide6.QtGui import QIcon
        from PySide6.QtWidgets import QApplication
    except ImportError:
        print("The Command Centre needs PySide6. Install it with:\n"
              "  .venv\\Scripts\\python.exe -m pip install PySide6-Essentials")
        return 1

    from aurora.interface.windows import integration
    from aurora.interface.windows.single_instance import SingleInstance

    # Before any window exists: AURORA's own taskbar identity (not Python's).
    integration.set_app_id()

    # Qt WebEngine (the Browser page, started only when opened) needs this
    # set before the application exists.
    from PySide6.QtCore import QCoreApplication, Qt
    QCoreApplication.setAttribute(Qt.AA_ShareOpenGLContexts)

    app = QApplication(argv)
    app.setApplicationName("AURORA Command Centre")
    app.setStyle("Fusion")
    app.setWindowIcon(QIcon(str(integration.icon_path())))

    from aurora.interface.windows.single_instance import SHOW, WAKE
    guard = SingleInstance()
    if not guard.acquire(message=WAKE if options.wake else SHOW):
        return 0   # Already running: it has been asked to show its window (or to wake up).
    try:                                             # the phone helper stops watching for alerts now:
        from aurora.mobile import launcher as phone_launcher   # only one of us checks at a time
        phone_launcher.stop_helper()
    except Exception:
        logger.warning("Couldn't ask the phone helper to stop")
    if getattr(sys, "frozen", False):
        # Start-with-Windows entries point at the AURORA that's running now: after a rebuild into another folder
        # they'd otherwise keep starting an old version (and its old helpers).
        try:
            from aurora.config import preferences as startup_preferences
            from aurora.interface.windows import integration as startup_integration
            from aurora.wake import launcher as wake_launcher
            if startup_preferences.load().get("mobile_launcher"):
                phone_launcher.set_helper_startup(True)
            if wake_launcher.helper_startup_enabled():
                wake_launcher.set_helper_startup(True)
            if startup_integration.startup_enabled():
                startup_integration.set_startup(True)
        except Exception:
            logger.warning("Couldn't refresh the start-with-Windows entries")

    from aurora.interface.backend import Backend
    from aurora.interface.main_window import MainWindow

    backend = Backend()
    window = MainWindow(backend)
    guard.activated.connect(window.show_from_tray)
    guard.woken.connect(window.wake)

    # With a tray icon, closing or hiding the window must not end the program;
    # only Exit (or closing with "close to tray" off) does.
    app.setQuitOnLastWindowClosed(window.tray is None)

    def finish():
        backend.shutdown()     # Safe if the window already did it.
        guard.release()
        logger.info("Command Centre stopped")
        prefs = backend.preferences
        if prefs.get("mobile_launcher") and prefs.get("mobile_enabled"):
            try:                                     # the phone can start AURORA again while it's closed
                from aurora.mobile import launcher
                launcher.start_helper()
            except Exception:
                logger.exception("Couldn't start the phone helper")

    app.aboutToQuit.connect(finish)

    if options.minimized and window.tray is not None:
        window.tray.tell_once()
    elif backend.preferences.get("start_maximized"):
        window.showMaximized()
    else:
        window.show()

    backend.start()   # The engine starts in the background; the window appears at once.
    if options.wake:
        window.wake()
    window.start_wake_helper()   # if the Wake Engine is switched on and its helper isn't running
    logger.info("Command Centre started")
    return app.exec()
