"""Voice Studio (aurora/voice/studio.py, studio_worker.py, interface/voice_studio_view.py).
The real Kokoro model is never loaded: a stand-in engine makes a tone per piece."""

import io
import json
import wave
from datetime import datetime

import numpy as np
import pytest
from PySide6.QtCore import QObject, Signal
from PySide6.QtWidgets import QApplication

from aurora.config import settings
from aurora.voice import studio, studio_worker
from aurora.voice.studio import Piece


class FakeEngine:
    def __init__(self):
        self.calls = []

    def create(self, text, voice, speed, lang):
        self.calls.append((text, voice, speed, lang))
        return np.full(int(studio.SAMPLE_RATE * 0.5), 0.1, dtype=np.float32), studio.SAMPLE_RATE


# --- The script -------------------------------------------------------------------------

def test_sentences_lines_and_paragraphs_get_their_pauses():
    script = "Welcome back! Today a story.\nIt is short.\n\nOnce upon a time. [pause 2s] The end."
    assert studio.pieces(script) == [
        Piece("Welcome back!", studio.SENTENCE_PAUSE),
        Piece("Today a story.", studio.LINE_PAUSE),          # line break
        Piece("It is short.", studio.PARAGRAPH_PAUSE),       # blank line
        Piece("Once upon a time.", 0.0),
        Piece("", 2.0),                                      # [pause 2s]: exactly 2 s
        Piece("The end.", 0.0),                              # nothing after the last words
    ]


def test_pause_marks_are_flexible_and_capped():
    assert [p.pause for p in studio.pieces("A. [pause] B.") if not p.text] == [1.0]
    assert [p.pause for p in studio.pieces("A. [Pause 1.5 seconds] B.") if not p.text] == [1.5]
    assert [p.pause for p in studio.pieces("A. [pause 60s] B.") if not p.text] == [studio.MAX_PAUSE]


def test_long_sentences_are_cut_where_a_reader_would_breathe():
    sentence = ", ".join(["the quick brown fox jumps over the lazy dog"] * 20) + "."
    parts = [p.text for p in studio.pieces(sentence)]
    assert len(parts) > 1 and all(len(p) <= studio.MAX_CHUNK for p in parts)
    assert " ".join(parts).replace(" ", "") == sentence.replace(" ", "")       # nothing lost
    no_commas = "word " * 200
    assert all(len(p.text) <= studio.MAX_CHUNK for p in studio.pieces(no_commas))


def test_hindi_sentences_split_at_the_danda():
    parts = [p.text for p in studio.pieces("एक समय की बात है। लोमड़ी रहती थी।")]
    assert parts == ["एक समय की बात है।", "लोमड़ी रहती थी।"]


def test_empty_or_punctuation_only_scripts_have_nothing_to_say():
    assert studio.pieces("") == []
    assert not any(p.text for p in studio.pieces("... !!! [pause 2s]"))


def test_estimate_is_about_150_words_a_minute():
    script = " ".join(["word"] * 150) + "."
    assert 55 <= studio.estimate_seconds(script) <= 65
    assert studio.estimate_seconds(script, speed=2.0) < 35
    assert studio.words("one two [pause 3s] three") == 3


def test_only_offered_voices_are_listed_english_first():
    listed = studio.voices(["jf_alpha", "hf_alpha", "bm_george", "af_heart", "zf_xiaoyi", "am_adam", "nonsense"])
    assert [v.name for v in listed] == ["af_heart", "am_adam", "bm_george", "hf_alpha"]   # no Japanese/Chinese
    assert studio.voice("bf_emma").label == "Emma (British English, female)"
    assert studio.voice("hm_omega").code == "hi"


# --- Files ---------------------------------------------------------------------------------

def test_wav_and_licence_record(tmp_path):
    out = tmp_path / "out" / "fox.wav"
    studio.write_wav(out, np.array([0.0, 0.5, -2.0], dtype=np.float32))      # -2 is clipped
    with wave.open(str(out)) as w:
        assert (w.getnchannels(), w.getsampwidth(), w.getframerate(), w.getnframes()) == (1, 2, 24000, 3)
    assert not list(out.parent.glob("*.part"))
    note = studio.record(out, "bf_emma", 1.1, "Secret script text", 61.25, now=datetime(2026, 11, 21, 17, 5))
    text = note.read_text(encoding="utf-8")
    assert note.name == "fox.wav.licence.txt"
    assert "Apache License 2.0" in text and "bf_emma" in text and "speed 1.1" in text and "2026-11-21 17:05" in text
    assert "Secret script text" not in text                                   # only its SHA-256
    assert "Altered content: Yes" in text


def test_file_names_are_safe():
    assert studio.safe_name("The curious fox: part 2!") == "The_curious_fox_part_2"
    assert studio.safe_name("???").startswith("voiceover_")


# --- The worker -----------------------------------------------------------------------------

def test_the_worker_speaks_each_piece_and_reports_progress(tmp_path):
    engine, said = FakeEngine(), []
    out, seconds = studio_worker.make({"script": "Hello there. [pause 1s] Bye.", "voice": "bm_george",
                                       "speed": 1.2, "out": str(tmp_path / "v.wav")}, engine,
                                      report=lambda **m: said.append(m))
    assert [c[0] for c in engine.calls] == ["Hello there.", "Bye."]
    assert engine.calls[0][1:] == ("bm_george", 1.2, "en-gb")
    assert said[-1] == {"progress": 3, "total": 3}
    assert seconds == pytest.approx(0.5 + 1.0 + 0.5)                            # speech, pause, speech
    assert out.exists() and (tmp_path / "v.wav.licence.txt").exists()


def test_a_preview_speaks_only_the_first_two_sentences_and_keeps_no_record(tmp_path):
    engine = FakeEngine()
    studio_worker.make({"script": "One. Two. Three. Four.", "voice": "af_heart", "preview": True,
                        "out": str(tmp_path / "p.wav")}, engine, report=lambda **m: None)
    assert [c[0] for c in engine.calls] == ["One.", "Two."]
    assert not (tmp_path / "p.wav.licence.txt").exists()


@pytest.mark.parametrize("job, problem", [
    ({"script": "Hi.", "voice": "jf_alpha"}, "voice"),
    ({"script": "Hi.", "voice": "af_heart", "speed": 5}, "Speed"),
    ({"script": "  ", "voice": "af_heart"}, "empty"),
])
def test_bad_jobs_are_refused(tmp_path, job, problem):
    with pytest.raises(ValueError, match=problem):
        studio_worker.make({**job, "out": str(tmp_path / "x.wav")}, FakeEngine(), report=lambda **m: None)


def _install_fake_model():
    folder = settings.KOKORO_DIR
    folder.mkdir(parents=True, exist_ok=True)
    (folder / studio.MODEL_FILE).write_bytes(b"not a real model")
    np.savez(folder / "voices.npz", af_heart=np.zeros(3), bf_emma=np.zeros(3), jf_alpha=np.zeros(3))
    (folder / "voices.npz").replace(folder / studio.VOICES_FILE)


def test_the_serving_worker_loads_once_and_makes_each_job(tmp_path):
    _install_fake_model()
    said, engines = [], []
    jobs = [json.dumps({"id": 1, "script": "First.", "voice": "af_heart", "out": str(tmp_path / "a.wav")}),
            "", "not json", json.dumps({"id": 3, "script": "Second.", "voice": "bf_emma", "out": str(tmp_path / "b.wav")})]
    studio_worker.serve(io.StringIO("\n".join(jobs) + "\n"), report=lambda **m: said.append(m),
                        engine_factory=lambda: engines.append(FakeEngine()) or engines[-1])
    assert len(engines) == 1
    assert said[0] == {"status": "loading"} and said[1]["status"] == "ready"
    done = [m for m in said if "done" in m]
    assert [m["id"] for m in done] == [1, 3]
    assert any("error" in m and m["id"] is None for m in said)                 # the bad line, reported
    assert (tmp_path / "a.wav").exists() and (tmp_path / "b.wav").exists()


def test_without_the_model_the_worker_says_so():
    said = []
    assert studio_worker.serve(io.StringIO(""), report=lambda **m: said.append(m)) == 1
    assert "isn't installed" in said[-1]["error"]


# --- The page --------------------------------------------------------------------------------

class FakeBackend(QObject):
    engine_ready = Signal()


@pytest.fixture(scope="module")
def qapp():
    return QApplication.instance() or QApplication([])


def test_the_page_lists_the_voices_and_follows_a_job(qapp, tmp_path):
    from aurora.interface.voice_studio_view import VoiceStudioView
    _install_fake_model()
    page = VoiceStudioView(FakeBackend())
    assert [page.voice.itemData(i) for i in range(page.voice.count())] == ["af_heart", "bf_emma"]
    assert page.voice.currentData() == "af_heart"
    page.script.setPlainText("Hello there. This is a test.")
    assert "words" in page.estimate.text()

    page.current = {"id": 7, "preview": False}
    page._set_busy(True)
    page.handle({"id": 7, "progress": 1, "total": 4})
    assert page.progress.value() == 25 and "part 1 of 4" in page.status.text()
    page.handle({"id": 6, "progress": 4, "total": 4})                          # another job's message: ignored
    assert page.progress.value() == 25
    out = tmp_path / "done.wav"
    studio.write_wav(out, np.zeros(10, dtype=np.float32))
    page.handle({"id": 7, "done": str(out), "seconds": 90, "took": 200})
    assert page.current is None and page.last_file == out and page.make_button.isEnabled()
    assert "done.wav" in page.status.text() and page.play_button.isEnabled()

    page.current = {"id": 8}
    page.handle({"id": 8, "error": "ValueError: That voice isn't available."})
    assert page.current is None and "Couldn't make it" in page.status.text()


def test_without_the_model_the_page_says_where_to_put_it(qapp):
    from aurora.interface.voice_studio_view import VoiceStudioView
    page = VoiceStudioView(FakeBackend())
    assert page.voice.count() == 0 and not page.make_button.isEnabled()
    assert "isn't installed" in page.status.text()
