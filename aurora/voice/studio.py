"""
Voice Studio: voiceovers from a script, with Kokoro-82M (Apache 2.0, commercial use allowed), offline.

This module is the part without the model: reading the script (paragraphs, line breaks and
[pause 2s] marks), cutting it into pieces the model speaks well, the voice list, writing WAV
files, and the licence record kept next to every voiceover. The model runs in its own process
(studio_worker.py, `--voice-studio`), so a long voiceover never freezes AURORA.
"""

from __future__ import annotations

import hashlib
import re
import wave
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

import numpy as np

from aurora.config import settings

SAMPLE_RATE = 24_000
MODEL_FILE = "kokoro-v1.0.onnx"
VOICES_FILE = "voices-v1.0.bin"
MAX_CHUNK = 350                    # characters per piece: Kokoro reads up to ~510 phonemes at a time
SENTENCE_PAUSE = 0.25              # seconds of silence after a sentence
LINE_PAUSE = 0.45                  # after a line break
PARAGRAPH_PAUSE = 0.8              # after a blank line
MAX_PAUSE = 10.0

LICENCE = ("Kokoro-82M by hexgrad, Apache License 2.0 (commercial use allowed), "
           "https://huggingface.co/hexgrad/Kokoro-82M. Run with kokoro-onnx 0.6.1 (MIT) and eSpeak NG (GPL-3.0).")

# Kokoro's voice names start with language and gender: "af_heart" = American English, female.
LANGUAGES = {"a": ("American English", "en-us"), "b": ("British English", "en-gb"), "h": ("Hindi", "hi"),
             "e": ("Spanish", "es"), "f": ("French", "fr-fr"), "i": ("Italian", "it"),
             "p": ("Brazilian Portuguese", "pt-br")}
GENDERS = {"f": "female", "m": "male"}


def model_dir() -> Path:
    return Path(settings.KOKORO_DIR)


def installed() -> bool:
    return (model_dir() / MODEL_FILE).is_file() and (model_dir() / VOICES_FILE).is_file()


@dataclass(frozen=True)
class Voice:
    name: str            # "af_heart"
    language: str        # "American English"
    code: str            # "en-us" (for pronunciation)
    gender: str          # "female"

    @property
    def label(self) -> str:
        return f"{self.name.split('_', 1)[1].replace('_', ' ').title()} ({self.language}, {self.gender})"


def voice(name: str) -> Voice | None:
    """The voice called [name], or None for a language AURORA doesn't offer (Japanese and Chinese need
    a pronunciation dictionary Kokoro's offline setup here lacks)."""
    if len(name) < 4 or name[2] != "_" or name[0] not in LANGUAGES or name[1] not in GENDERS:
        return None
    language, code = LANGUAGES[name[0]]
    return Voice(name, language, code, GENDERS[name[1]])


def voices(names) -> list[Voice]:
    """The offered voices among [names], English first."""
    order = list(LANGUAGES)
    found = [v for v in (voice(n) for n in names) if v is not None]
    return sorted(found, key=lambda v: (order.index(v.name[0]), v.gender, v.name))


# --- The script -------------------------------------------------------------------------

@dataclass(frozen=True)
class Piece:
    text: str            # what to say ("" = only a pause)
    pause: float         # seconds of silence after it


_PAUSE = re.compile(r"\[\s*pause(?:\s+(\d+(?:\.\d+)?)\s*(?:s|sec|secs|seconds?)?)?\s*\]", re.I)
_SENTENCE_END = re.compile(r"(?<=[.!?…।])[\"')\]]*\s+")


def _split_long(sentence: str) -> list[str]:
    """A sentence longer than MAX_CHUNK, cut at commas, semicolons or dashes, then at spaces."""
    if len(sentence) <= MAX_CHUNK:
        return [sentence]
    parts, current = [], ""
    for bit in re.split(r"(?<=[,;:—–])\s+", sentence):
        while len(bit) > MAX_CHUNK:
            cut = bit.rfind(" ", 0, MAX_CHUNK)
            cut = cut if cut > 0 else MAX_CHUNK
            if current:
                parts.append(current)
                current = ""
            parts.append(bit[:cut].strip())
            bit = bit[cut:].strip()
        if current and len(current) + 1 + len(bit) > MAX_CHUNK:
            parts.append(current)
            current = bit
        else:
            current = f"{current} {bit}".strip()
    if current:
        parts.append(current)
    return parts


def pieces(script: str) -> list[Piece]:
    """The script as pieces to speak, each with the silence after it. Blank lines are longer pauses than
    line breaks, which are longer than between sentences; "[pause 2s]" adds exactly that much (up to 10 s)."""
    result: list[Piece] = []

    def add_pause(seconds: float):
        if result:
            last = result[-1]
            result[-1] = Piece(last.text, max(last.pause, seconds) if last.text else last.pause + seconds)
        else:
            result.append(Piece("", seconds))

    paragraphs = re.split(r"\n\s*\n", script.replace("\r\n", "\n").strip())
    for p_index, paragraph in enumerate(paragraphs):
        lines = [line.strip() for line in paragraph.split("\n") if line.strip()]
        for l_index, line in enumerate(lines):
            position = 0
            for match in list(_PAUSE.finditer(line)) + [None]:
                segment = line[position:match.start()] if match else line[position:]
                for sentence in _SENTENCE_END.split(" ".join(segment.split())):
                    for part in _split_long(sentence.strip()):
                        if part and re.search(r"\w", part):
                            result.append(Piece(part, SENTENCE_PAUSE))
                if match:
                    seconds = float(match.group(1)) if match.group(1) else 1.0
                    if result and result[-1].text:                     # [pause 2s] means 2 s, not 2.25
                        result[-1] = Piece(result[-1].text, 0.0)
                    result.append(Piece("", min(seconds, MAX_PAUSE)))
                    position = match.end()
            if l_index < len(lines) - 1:
                add_pause(LINE_PAUSE)
        if p_index < len(paragraphs) - 1:
            add_pause(PARAGRAPH_PAUSE)
    if result and result[-1].text:                                   # no trailing silence
        result[-1] = Piece(result[-1].text, 0.0)
    return result


def words(script: str) -> int:
    return len(_PAUSE.sub(" ", script).split())


def estimate_seconds(script: str, speed: float = 1.0) -> float:
    """Roughly how long the voiceover will be (about 150 words a minute at speed 1)."""
    return words(script) / (150 * speed) * 60 + sum(p.pause for p in pieces(script))


# --- Audio files --------------------------------------------------------------------------

def silence(seconds: float) -> np.ndarray:
    return np.zeros(int(round(seconds * SAMPLE_RATE)), dtype=np.float32)


def write_wav(path: Path, audio: np.ndarray, rate: int = SAMPLE_RATE) -> None:
    """16-bit mono WAV, written to a temporary file first so a half-made file never has the real name."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    pcm = (np.clip(np.asarray(audio, dtype=np.float32), -1.0, 1.0) * 32767).astype("<i2")
    temporary = path.with_name(path.name + ".part")
    with wave.open(str(temporary), "wb") as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(pcm.tobytes())
    temporary.replace(path)


def record(path: Path, voice_name: str, speed: float, script: str, seconds: float, now: datetime | None = None) -> Path:
    """The licence record next to a voiceover: what made it, under which licence, from which script
    (its SHA-256, not the text). Keep it with the file: it's the proof the audio may be used commercially."""
    now = now or datetime.now()
    audio = Path(path)
    sha = hashlib.sha256(audio.read_bytes()).hexdigest() if audio.is_file() else ""
    note = audio.with_suffix(audio.suffix + ".licence.txt")
    v = voice(voice_name)
    note.write_text(
        f"Voiceover: {audio.name}\n"
        f"Made: {now:%Y-%m-%d %H:%M} with AURORA Voice Studio, offline on this PC\n"
        f"Voice: {voice_name}" + (f" ({v.label})" if v else "") + f", speed {speed:g}\n"
        f"Length: {seconds:.1f} s\n"
        f"Model: {LICENCE}\n"
        f"Audio SHA-256: {sha}\n"
        f"Script SHA-256: {hashlib.sha256(script.encode('utf-8')).hexdigest()}\n"
        "This is AI-generated speech. On YouTube, answer \"Altered content: Yes\" when it could be "
        "taken for a real person's voice.\n",
        encoding="utf-8")
    return note


def default_folder() -> Path:
    return Path(settings.VOICEOVER_DIR)


def safe_name(title: str) -> str:
    name = re.sub(r"[^\w\- ]+", "", title).strip().replace(" ", "_")[:60]
    return name or f"voiceover_{datetime.now():%Y%m%d_%H%M}"
