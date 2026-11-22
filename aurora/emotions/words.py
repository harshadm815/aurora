"""
How you seem to feel, from your own words: a small, careful word list (English and common Hinglish),
with "not"/"never" turning a feeling around and "very"/"so" strengthening it. It's a hint for AURORA's
tone, never a diagnosis, and it isn't stored anywhere.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

# feeling -> words and phrases (lowercase). Phrases are matched whole.
LEXICON = {
    "happy": ("happy", "glad", "great", "awesome", "amazing", "wonderful", "fantastic", "excited", "thrilled",
              "delighted", "love it", "loving it", "yay", "woohoo", "made my day", "best day", "so good", "proud",
              "relieved", "khush", "maza aa gaya", "mast", "badhiya", "zabardast"),
    "sad": ("sad", "unhappy", "feeling down", "feel down", "so down", "feeling low", "depressed", "miserable",
            "heartbroken", "lonely", "cry", "crying",
            "cried", "upset", "hurt", "lost someone", "miss her", "miss him", "miss them", "dukhi", "udaas",
            "bura lag raha", "rona aa raha"),
    "angry": ("angry", "furious", "annoyed", "irritated", "pissed", "mad at", "hate", "fed up", "sick of",
              "frustrated", "frustrating", "ridiculous", "unfair", "gussa", "pagal kar diya", "bakwas"),
    "anxious": ("anxious", "worried", "worry", "nervous", "scared", "afraid", "panic", "panicking", "stressed",
                "stress", "tense", "overwhelmed", "can't cope", "cannot cope", "freaking out", "stressing me",
                "tension", "dar lag raha", "ghabrahat", "pareshan"),
    "tired": ("tired", "exhausted", "sleepy", "drained", "worn out", "burnt out", "burned out", "no energy",
              "can't sleep", "cannot sleep", "didn't sleep", "thak gaya", "thak gayi"),
    "grateful": ("thank you", "thanks", "thankful", "grateful", "appreciate", "shukriya", "dhanyavaad"),
}
OPPOSITE = {"happy": "sad", "sad": "happy", "angry": "calm", "anxious": "calm", "tired": "rested", "grateful": None}
NEGATIONS = ("not", "never", "no", "isn't", "wasn't", "aren't", "don't", "didn't", "can't", "nahi", "nahin", "mat")
INTENSIFIERS = ("very", "so", "really", "extremely", "super", "totally", "too", "bahut", "itna", "kitna")
SOFTENERS = ("a bit", "a little", "slightly", "kind of", "kinda", "somewhat", "thoda")

_COMPILED = {feeling: [re.compile(r"(?<![\w'])" + re.escape(word) + r"(?![\w'])") for word in words]
             for feeling, words in LEXICON.items()}


@dataclass(frozen=True)
class Reading:
    feeling: str            # happy, sad, angry, anxious, tired, grateful, calm, rested, or "" (nothing clear)
    strength: float         # 0-1
    cues: tuple             # the words it noticed


NEUTRAL = Reading("", 0.0, ())


def read(text: str) -> Reading:
    """The clearest feeling in [text], or NEUTRAL."""
    text = " " + " ".join(str(text).lower().replace("’", "'").split()) + " "
    scores: dict[str, float] = {}
    cues: dict[str, list[str]] = {}
    for feeling, patterns in _COMPILED.items():
        for pattern in patterns:
            for match in pattern.finditer(text):
                before = text[max(0, match.start() - 25):match.start()].split()[-3:]
                weight = 1.0
                if any(w in INTENSIFIERS for w in before[-2:]) or "!" in text[match.end():match.end() + 3]:
                    weight = 1.5
                if any(" ".join(before[i:]) in SOFTENERS for i in range(len(before))):
                    weight = 0.6
                target = feeling
                if any(w in NEGATIONS for w in before):
                    target = OPPOSITE.get(feeling)
                    weight *= 0.7
                if target:
                    scores[target] = scores.get(target, 0.0) + weight
                    cues.setdefault(target, []).append(match.group(0).strip())
    if not scores:
        return NEUTRAL
    feeling = max(scores, key=scores.get)
    if feeling == "grateful" and len(scores) > 1:           # "thanks, but I'm exhausted": the feeling wins
        others = {k: v for k, v in scores.items() if k != "grateful"}
        feeling = max(others, key=others.get)
    return Reading(feeling, min(1.0, scores[feeling] / 2.0), tuple(dict.fromkeys(cues[feeling]))[:4])
