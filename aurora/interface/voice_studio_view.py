"""
Voice Studio: voiceovers for videos from a script, with Kokoro-82M (Apache 2.0, commercial use
allowed), offline on this PC.

Paste a script, choose a voice and speed, Preview (the first two sentences), then Make voiceover:
a WAV file in Documents\\Voiceovers with a licence record next to it. Kokoro runs in its own
process (aurora/voice/studio_worker.py), loaded once while the page is in use and closed after
five idle minutes, so a long voiceover never freezes AURORA.
"""

from __future__ import annotations

import json
import logging
import os
import wave
from pathlib import Path

import numpy as np
from PySide6.QtCore import QProcess, QProcessEnvironment, QTimer
from PySide6.QtWidgets import (
    QComboBox, QDoubleSpinBox, QFileDialog, QHBoxLayout, QLineEdit, QMessageBox, QPlainTextEdit, QProgressBar,
    QPushButton,
)

from aurora.config import settings
from aurora.interface.components.base_view import BaseView
from aurora.interface.components.widgets import Panel, label
from aurora.interface.models_catalog import program
from aurora.voice import studio

logger = logging.getLogger(__name__)

IDLE_CLOSE_MS = 5 * 60 * 1000

TIP = ("Blank line = longer pause · [pause 2s] = exactly 2 seconds · each voiceover gets a .licence.txt "
       "record: keep it with the file. On YouTube, answer \"Altered content: Yes\" for realistic AI voices.")


def read_wav(path: Path) -> tuple[np.ndarray, int]:
    with wave.open(str(path), "rb") as source:
        rate = source.getframerate()
        data = np.frombuffer(source.readframes(source.getnframes()), dtype="<i2").astype(np.float32) / 32767
    return data, rate


class VoiceStudioView(BaseView):
    title = "Voice Studio"
    subtitle = "Voiceovers from your script, offline (Kokoro-82M, Apache 2.0: commercial use allowed)"
    nav_icon = "🎙"

    def __init__(self, backend, parent=None):
        super().__init__(backend, parent)
        self.process: QProcess | None = None
        self.ready = False
        self.queued: dict | None = None
        self.current: dict | None = None
        self._buffer = b""
        self._next_id = 0
        self.idle = QTimer(self, singleShot=True, interval=IDLE_CLOSE_MS, timeout=self.close_worker)

        script = Panel("Script")
        self.title_edit = QLineEdit()
        self.title_edit.setPlaceholderText("Name (used for the file name), e.g. The curious fox")
        script.add(self.title_edit)
        self.script = QPlainTextEdit()
        self.script.setPlaceholderText("Paste or type what the voice should say…")
        self.script.setMinimumHeight(260)
        self.script.textChanged.connect(self._update_estimate)
        script.add(self.script)
        self.estimate = label("", "Faint")
        script.add(self.estimate)
        script.add(label(TIP, "Faint", wrap=True))
        self.body.addWidget(script)

        voice_panel = Panel("Voice")
        row = QHBoxLayout()
        self.voice = QComboBox()
        self.voice.setMinimumWidth(320)
        self.speed = QDoubleSpinBox()
        self.speed.setRange(0.5, 2.0)
        self.speed.setSingleStep(0.05)
        self.speed.setValue(1.0)
        self.speed.setPrefix("Speed ")
        self.speed.valueChanged.connect(self._update_estimate)
        self.preview_button = QPushButton("▶  Preview")
        self.preview_button.setToolTip("Speaks the first two sentences with this voice and speed.")
        self.preview_button.clicked.connect(self.preview)
        self.stop_play = QPushButton("◼  Stop")
        self.stop_play.clicked.connect(self._stop_playing)
        for widget in (self.voice, self.speed, self.preview_button, self.stop_play):
            row.addWidget(widget)
        row.addStretch(1)
        voice_panel.add_layout(row)
        self.body.addWidget(voice_panel)

        make = Panel("Voiceover")
        row = QHBoxLayout()
        self.make_button = QPushButton("Make voiceover…")
        self.make_button.setObjectName("Primary")
        self.make_button.clicked.connect(self.make_voiceover)
        self.cancel_button = QPushButton("Cancel")
        self.cancel_button.clicked.connect(self.cancel)
        self.play_button = QPushButton("▶  Play it")
        self.play_button.clicked.connect(lambda: self._play(self.last_file))
        self.folder_button = QPushButton("Open folder")
        self.folder_button.clicked.connect(self._open_folder)
        for widget in (self.make_button, self.cancel_button, self.play_button, self.folder_button):
            row.addWidget(widget)
        row.addStretch(1)
        make.add_layout(row)
        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        make.add(self.progress)
        self.status = label("", "Faint", wrap=True)
        make.add(self.status)
        self.body.addWidget(make)
        self.body.addStretch(1)

        self.last_file: Path | None = None
        self._fill_voices()
        self._set_busy(False)
        self._update_estimate()

    # ------------------------------------------------------------------ setup

    def _fill_voices(self):
        self.voice.clear()
        if not studio.installed():
            self.status.setText(f"Kokoro isn't installed: put {studio.MODEL_FILE} and {studio.VOICES_FILE} in "
                                f"{studio.model_dir()}.")
            return
        names = self._voice_names()
        for v in studio.voices(names):
            self.voice.addItem(v.label, v.name)
        index = self.voice.findData("af_heart")
        self.voice.setCurrentIndex(max(index, 0))

    @staticmethod
    def _voice_names() -> list[str]:
        """The voices in the voices file (an .npz archive of style vectors, one per voice)."""
        try:
            with np.load(studio.model_dir() / studio.VOICES_FILE) as data:
                return list(data.files)
        except Exception:
            logger.warning("Voice Studio: couldn't read the voice list")
            return []

    def _update_estimate(self):
        text = self.script.toPlainText()
        if not text.strip():
            self.estimate.setText("")
            return
        seconds = studio.estimate_seconds(text, self.speed.value())
        making = seconds * 2.3                       # this PC: about 2.3 s of work per second of speech
        self.estimate.setText(f"{studio.words(text):,} words · about {seconds / 60:.1f} min of speech · making it "
                              f"takes roughly {max(1, round(making / 60))} min on this PC")

    def _set_busy(self, busy: bool):
        enabled = studio.installed() and self.voice.count() > 0
        self.make_button.setEnabled(enabled and not busy)
        self.preview_button.setEnabled(enabled and not busy)
        self.cancel_button.setEnabled(busy)
        self.play_button.setEnabled(not busy and self.last_file is not None and self.last_file.exists())
        if not busy:
            self.progress.setValue(0)

    # ------------------------------------------------------------------ the worker process

    def _start_worker(self):
        process = QProcess(self)
        process.setWorkingDirectory(str(settings.PROJECT_ROOT))
        environment = QProcessEnvironment.systemEnvironment()
        environment.insert("PYTHONIOENCODING", "utf-8")
        process.setProcessEnvironment(environment)
        process.readyReadStandardOutput.connect(self._read)
        process.readyReadStandardError.connect(lambda: process.readAllStandardError())   # drain
        process.finished.connect(self._worker_finished)
        command = program() + ["--voice-studio", "--serve"]
        self.process, self.ready, self._buffer = process, False, b""
        logger.info("Voice Studio: starting Kokoro")
        process.start(command[0], command[1:])

    def close_worker(self):
        if self.process is not None and self.current is None:
            logger.info("Voice Studio: closing Kokoro (idle)")
            self.process.closeWriteChannel()             # the worker ends when its input closes

    def _worker_finished(self, *_):
        crashed = self.current is not None
        self.process, self.ready = None, False
        if crashed:
            self.current = None
            self._set_busy(False)
            if not self.status.text().startswith("Cancelled"):
                self.status.setText("Kokoro stopped unexpectedly. Try again.")

    def _send(self, job: dict):
        self._next_id += 1
        job["id"] = self._next_id
        self.current = job
        self.idle.stop()
        self._set_busy(True)
        if self.process is None:
            self._start_worker()
        if self.ready:
            self.process.write((json.dumps(job) + "\n").encode("utf-8"))
        else:
            self.queued = job
            self.status.setText("Loading the voice model (about 20 seconds the first time)…")

    def _read(self):
        self._buffer += bytes(self.process.readAllStandardOutput())
        *lines, self._buffer = self._buffer.split(b"\n")
        for line in lines:
            try:
                message = json.loads(line.decode("utf-8"))
            except ValueError:
                continue
            self.handle(message)

    def handle(self, message: dict):
        """One progress message from the worker."""
        if message.get("status") == "ready":
            self.ready = True
            if self.queued is not None:
                job, self.queued = self.queued, None
                self.process.write((json.dumps(job) + "\n").encode("utf-8"))
            return
        job = self.current
        if job is None or message.get("id") not in (None, job["id"]):
            return
        if "progress" in message:
            total = max(1, message.get("total", 1))
            self.progress.setValue(int(100 * message["progress"] / total))
            self.status.setText(("Preview: " if job.get("preview") else "") +
                                f"speaking part {message['progress']} of {total}…")
        elif "done" in message:
            self.current = None
            self._set_busy(False)
            self.idle.start()
            path = Path(message["done"])
            if job.get("preview"):
                self.status.setText(f"Preview ready ({message.get('seconds', 0):.1f} s).")
                self._play(path)
            else:
                self.last_file = path
                self._set_busy(False)
                self.status.setText(f"Saved {path.name} ({message.get('seconds', 0) / 60:.1f} min) in {path.parent}, "
                                    f"with {path.name}.licence.txt. Made in {message.get('took', 0) / 60:.1f} min.")
        elif "error" in message:
            self.current = None
            self._set_busy(False)
            self.idle.start()
            self.status.setText(f"Couldn't make it: {message['error']}")

    # ------------------------------------------------------------------ actions

    def _job(self) -> dict | None:
        text = self.script.toPlainText().strip()
        if not text:
            QMessageBox.information(self, "Voice Studio", "Write or paste a script first.")
            return None
        return {"script": text, "voice": self.voice.currentData(), "speed": round(self.speed.value(), 2)}

    def preview(self):
        job = self._job()
        if job:
            job.update(preview=True, out=str(Path(settings.DATA_DIR) / "voice_studio_preview.wav"))
            self._send(job)

    def make_voiceover(self):
        job = self._job()
        if not job:
            return
        folder = studio.default_folder()
        folder.mkdir(parents=True, exist_ok=True)
        suggested = folder / (studio.safe_name(self.title_edit.text()) + ".wav")
        path, _ = QFileDialog.getSaveFileName(self, "Save the voiceover", str(suggested), "WAV audio (*.wav)")
        if not path:
            return
        job["out"] = str(Path(path).with_suffix(".wav"))
        self._send(job)

    def cancel(self):
        if self.process is not None and self.current is not None:
            self.status.setText("Cancelled. Nothing was saved.")
            self.process.kill()                          # the next job starts a fresh worker

    def _play(self, path: Path | None):
        if path is None or not Path(path).exists():
            return
        try:
            import sounddevice
            data, rate = read_wav(Path(path))
            sounddevice.play(data, rate)
        except Exception as error:
            self.status.setText(f"Couldn't play it here ({type(error).__name__}); opening it instead.")
            os.startfile(str(path))                      # noqa: S606 (Windows only, the user's own file)

    def _stop_playing(self):
        try:
            import sounddevice
            sounddevice.stop()
        except Exception:
            pass

    def _open_folder(self):
        folder = self.last_file.parent if self.last_file else studio.default_folder()
        folder.mkdir(parents=True, exist_ok=True)
        os.startfile(str(folder))                        # noqa: S606

    def on_hidden(self):
        self._stop_playing()
        if self.process is not None and self.current is None:
            self.idle.start()

    def shutdown(self):
        if self.process is not None:
            self.process.kill()
            self.process.waitForFinished(2000)
