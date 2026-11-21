"""
`--voice-studio JOB.json`: makes one voiceover with Kokoro in its own process (started by the Voice
Studio page). The job file holds the script, voice, speed and output path. Progress goes to stdout
as one JSON object per line: {"progress": 3, "total": 40}, then {"done": path, "seconds": 61.2} or
{"error": "..."}. Nothing about the script is logged.
"""

from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path

import numpy as np

from aurora.voice import studio


def _say(**message) -> None:
    sys.stdout.write(json.dumps(message) + "\n")
    sys.stdout.flush()


def load_engine():
    """Kokoro on the CPU, tuned for this PC (all its threads, full graph optimisation)."""
    import onnxruntime as ort
    from kokoro_onnx import Kokoro
    options = ort.SessionOptions()
    options.intra_op_num_threads = os.cpu_count() or 2
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    session = ort.InferenceSession(str(studio.model_dir() / studio.MODEL_FILE), options,
                                   providers=["CPUExecutionProvider"])
    return Kokoro.from_session(session, str(studio.model_dir() / studio.VOICES_FILE))


def make(job: dict, engine, report=_say) -> tuple[Path, float]:
    """Speaks the job's script piece by piece and writes the WAV and its licence record."""
    voice = studio.voice(str(job.get("voice", "")))
    if voice is None:
        raise ValueError("That voice isn't available.")
    speed = float(job.get("speed", 1.0))
    if not 0.5 <= speed <= 2.0:
        raise ValueError("Speed must be between 0.5 and 2.")
    script = str(job.get("script", ""))
    parts = studio.pieces(script)
    if job.get("preview"):
        parts = [p for p in parts if p.text][:2]
    if not any(p.text for p in parts):
        raise ValueError("The script is empty.")
    out = Path(job["out"])
    audio: list[np.ndarray] = []
    for index, piece in enumerate(parts, start=1):
        if piece.text:
            samples, rate = engine.create(piece.text, voice=voice.name, speed=speed, lang=voice.code)
            if rate != studio.SAMPLE_RATE:
                raise RuntimeError(f"Unexpected sample rate {rate}.")
            audio.append(np.asarray(samples, dtype=np.float32))
        if piece.pause:
            audio.append(studio.silence(piece.pause))
        report(progress=index, total=len(parts))
    sound = np.concatenate(audio) if audio else studio.silence(0.1)
    studio.write_wav(out, sound)
    seconds = len(sound) / studio.SAMPLE_RATE
    if not job.get("preview"):
        studio.record(out, voice.name, speed, script, seconds)
    return out, seconds


def serve(lines=sys.stdin, report=_say, engine_factory=load_engine) -> int:
    """`--voice-studio --serve`: loads Kokoro once, then makes each job read from stdin (one JSON object
    per line, with an "id"), so previews don't wait for the model again. Ends when stdin closes."""
    started = time.monotonic()
    report(status="loading")
    try:
        if not studio.installed():
            raise RuntimeError(f"Kokoro isn't installed in {studio.model_dir()}.")
        engine = engine_factory()
    except Exception as error:
        report(error=f"{type(error).__name__}: {error}")
        return 1
    report(status="ready", loaded_in=round(time.monotonic() - started, 1))
    for line in lines:
        if not line.strip():
            continue
        job_id = None
        try:
            job = json.loads(line)
            job_id = job.get("id")
            began = time.monotonic()
            out, seconds = make(job, engine, report=lambda **m: report(id=job_id, **m))
            report(id=job_id, done=str(out), seconds=round(seconds, 1), took=round(time.monotonic() - began, 1))
        except Exception as error:
            report(id=job_id, error=f"{type(error).__name__}: {error}")
    return 0


def main(arguments: list[str]) -> int:
    if arguments[:1] == ["--serve"]:
        for stream in (sys.stdin, sys.stdout):              # scripts may be Hindi: UTF-8 both ways
            if hasattr(stream, "reconfigure"):
                stream.reconfigure(encoding="utf-8")
        return serve()
    if not arguments:
        _say(error="No job file.")
        return 2
    try:
        job = json.loads(Path(arguments[0]).read_text(encoding="utf-8"))
        if not studio.installed():
            raise RuntimeError(f"Kokoro isn't installed in {studio.model_dir()}.")
        started = time.monotonic()
        _say(status="loading")
        engine = load_engine()
        _say(status="speaking", loaded_in=round(time.monotonic() - started, 1))
        out, seconds = make(job, engine)
        _say(done=str(out), seconds=round(seconds, 1), took=round(time.monotonic() - started, 1))
        return 0
    except Exception as error:                      # reported to the page; the script itself never is
        _say(error=f"{type(error).__name__}: {error}")
        return 1
