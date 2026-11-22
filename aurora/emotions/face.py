"""
Facial expression in a picture you chose to show AURORA (the camera page, or a photo from your
phone): YuNet finds the face, FER+ reads its expression. Both models run on this PC (Models/vision);
the picture isn't kept. Expressions aren't feelings: a smile can be polite and a frown can be focus,
so AURORA says what it sees, gently, and only as a hint.
"""

from __future__ import annotations

import logging
import threading
from dataclasses import dataclass
from pathlib import Path

import numpy as np

from aurora.config import settings

logger = logging.getLogger(__name__)

DETECTOR = "face_detection_yunet_2023mar.onnx"
EXPRESSIONS_MODEL = "emotion-ferplus-8.onnx"
LABELS = ("neutral", "happy", "surprised", "sad", "angry", "disgusted", "afraid", "contemptuous")
SIZE = 640                 # YuNet 2023mar takes 640 x 640 pictures


@dataclass(frozen=True)
class Expression:
    label: str
    confidence: float      # 0-1
    box: tuple             # x, y, w, h in the original picture


def available() -> bool:
    folder = Path(settings.VISION_MODELS_DIR)
    return (folder / DETECTOR).is_file() and (folder / EXPRESSIONS_MODEL).is_file()


class FaceReader:
    _lock = threading.Lock()

    def __init__(self):
        self._detector = None
        self._session = None

    def _load(self):
        if self._session is None:
            import cv2
            import onnxruntime as ort
            folder = Path(settings.VISION_MODELS_DIR)
            self._detector = cv2.FaceDetectorYN.create(str(folder / DETECTOR), "", (SIZE, SIZE), 0.8)
            self._session = ort.InferenceSession(str(folder / EXPRESSIONS_MODEL), providers=["CPUExecutionProvider"])

    def read(self, image: np.ndarray) -> list[Expression]:
        """Expressions of the faces in a BGR picture, largest face first (at most 3)."""
        import cv2
        with self._lock:
            self._load()
            height, width = image.shape[:2]
            scale = SIZE / max(height, width)
            canvas = np.zeros((SIZE, SIZE, 3), np.uint8)
            resized = cv2.resize(image, (int(width * scale), int(height * scale)))
            canvas[:resized.shape[0], :resized.shape[1]] = resized
            _, faces = self._detector.detect(canvas)
            if faces is None:
                return []
            found = []
            gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
            for face in sorted(faces, key=lambda f: -f[2] * f[3])[:3]:
                x, y, w, h = (int(v / scale) for v in face[:4])
                pad = int(0.1 * max(w, h))
                crop = gray[max(0, y - pad):y + h + pad, max(0, x - pad):x + w + pad]
                if crop.size == 0 or min(crop.shape) < 24:
                    continue
                tensor = cv2.resize(crop, (64, 64)).astype(np.float32).reshape(1, 1, 64, 64)
                scores = self._session.run(None, {self._session.get_inputs()[0].name: tensor})[0][0]
                probabilities = np.exp(scores - scores.max())
                probabilities /= probabilities.sum()
                best = int(np.argmax(probabilities))
                found.append(Expression(LABELS[best], float(probabilities[best]), (x, y, w, h)))
            return found


def describe(expressions: list[Expression]) -> str:
    """"You look happy (fairly sure)." — gentle, and only what's visible."""
    if not expressions:
        return ""
    first = expressions[0]
    sure = "fairly sure" if first.confidence >= 0.7 else "not very sure"
    who = "You look" if len(expressions) == 1 else "The nearest face looks"
    return f"{who} {first.label} ({sure}; expressions aren't always feelings)."
