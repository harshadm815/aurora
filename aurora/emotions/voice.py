"""
How you sound on a call: loudness, pitch and pace compared with how you sounded earlier in the same
call (people differ, so only the change means anything). It can tell "more tense or excited" from
"quieter and slower", not what the feeling is; your words say more. Nothing is recorded or kept: each
utterance's numbers are used and dropped.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

RATE = 16_000


@dataclass(frozen=True)
class Prosody:
    loudness: float        # RMS of the speech, 0-32767 scale
    pitch: float           # Hz (0 if none found)
    pace: float            # words per second


def measure(pcm: bytes, words: int, rate: int = RATE) -> Prosody | None:
    """Numbers for one utterance (16-bit mono PCM), or None if it's too short."""
    audio = np.frombuffer(pcm, dtype="<i2").astype(np.float32)
    if len(audio) < rate // 2:
        return None
    frame = rate // 50                                       # 20 ms frames
    frames = audio[: len(audio) // frame * frame].reshape(-1, frame)
    energy = np.sqrt((frames ** 2).mean(axis=1))
    voiced = frames[energy >= max(300.0, 0.5 * float(np.percentile(energy, 90)))]     # the speech, not the pauses
    if len(voiced) == 0:
        return None
    seconds = len(voiced) * frame / rate
    return Prosody(float(np.sqrt((voiced ** 2).mean())), _pitch(voiced, rate), words / seconds if seconds else 0.0)


def _pitch(frames: np.ndarray, rate: int) -> float:
    """Median pitch by autocorrelation over voiced frames (70-400 Hz)."""
    found = []
    low, high = rate // 400, rate // 70
    for f in frames[:: max(1, len(frames) // 40)]:
        f = f - f.mean()
        corr = np.correlate(f, f, mode="full")[len(f) - 1:]
        if corr[0] <= 0 or high >= len(corr):
            continue
        lag = low + int(np.argmax(corr[low:high]))
        if corr[lag] / corr[0] > 0.3:
            found.append(rate / lag)
    return float(np.median(found)) if found else 0.0


@dataclass
class CallTone:
    """Follows one call: the first few utterances make your baseline; later ones are compared with it."""
    baseline: list = field(default_factory=list)
    BASELINE = 3

    def hear(self, prosody: Prosody | None) -> str:
        """"tense or excited", "quieter and slower" or "" (as usual, or not enough to say)."""
        if prosody is None:
            return ""
        if len(self.baseline) < self.BASELINE:
            self.baseline.append(prosody)
            return ""
        loud = np.median([p.loudness for p in self.baseline])
        pitches = [p.pitch for p in self.baseline if p.pitch]
        pitch = np.median(pitches) if pitches else 0
        pace = np.median([p.pace for p in self.baseline])
        # counted as numbers: in NumPy 2, adding True/False values gives True/False, not a count
        up = sum(int(bool(x)) for x in (prosody.loudness > 1.4 * loud, pitch and prosody.pitch > 1.15 * pitch,
                                        prosody.pace > 1.3 * pace))
        down = sum(int(bool(x)) for x in (prosody.loudness < 0.65 * loud, pitch and 0 < prosody.pitch < 0.88 * pitch,
                                          0 < prosody.pace < 0.7 * pace))
        if up >= 2:
            return "tense or excited"
        if down >= 2:
            return "quieter and slower than earlier"
        return ""
