"""
Understanding how you feel, from what you choose to share (Settings → Emotions): your words (Chat and
calls), your voice on calls, and your face when you show AURORA a picture. It only shapes AURORA's tone;
nothing about your feelings is stored, logged or sent anywhere.
"""

from __future__ import annotations

import threading
import time

from aurora.config import settings
from aurora.emotions.words import Reading, read

_recent: dict[str, tuple[float, str]] = {}
_lock = threading.Lock()
FRESH = {"voice": 45.0, "face": 180.0}          # seconds a signal stays relevant


def note(kind: str, text: str) -> None:
    """A call's voice tone or a picture's expression, for the next answer (memory only, then dropped)."""
    with _lock:
        if text:
            _recent[kind] = (time.monotonic(), text)
        else:
            _recent.pop(kind, None)


def recent(kind: str) -> str:
    with _lock:
        stamp, text = _recent.get(kind, (0.0, ""))
        if time.monotonic() - stamp > FRESH.get(kind, 60.0):
            _recent.pop(kind, None)
            return ""
        return text

GUIDANCE = {
    "happy": "they sound happy: share it warmly",
    "sad": "they sound sad: be gentle and kind, keep it simple, don't rush to fix things",
    "angry": "they sound annoyed or angry: stay calm and respectful, acknowledge it, be brief and practical",
    "anxious": "they sound worried or stressed: be calm and reassuring, break things into small steps",
    "tired": "they sound tired: keep it short and easy, suggest rest if it fits",
    "grateful": "they sound grateful: accept it warmly and simply",
    "calm": "they sound calm",
    "rested": "they sound rested",
}


def hint(message: str, voice: str | None = None, face: str | None = None) -> dict | None:
    """A quiet note for AURORA's answer about how the user seems, or None. Never mentions that it was
    worked out unless the user asks how AURORA knows."""
    voice = recent("voice") if voice is None else voice
    face = recent("face") if face is None else face
    parts = []
    if settings.EMOTIONS_WORDS:
        reading: Reading = read(message)
        if reading.feeling and reading.strength >= 0.5:
            parts.append(f"From their words ({', '.join(reading.cues)}), {GUIDANCE[reading.feeling]}.")
    if settings.EMOTIONS_VOICE and voice:
        parts.append(f"Their voice sounds {voice} compared with earlier in this call.")
    if settings.EMOTIONS_FACE and face:
        parts.append(face)
    if not parts:
        return None
    return {"role": "system", "content": "How the user seems right now (a hint, not a fact; don't mention it "
                                         "unless they ask how you know): " + " ".join(parts)}
