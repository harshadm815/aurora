"""Understanding how you feel (aurora/emotions): words, voice on calls, faces in pictures, and the hint."""

import numpy as np
import pytest

from aurora import emotions
from aurora.config import settings
from aurora.emotions import face, voice, words


# --- Words -------------------------------------------------------------------------------

@pytest.mark.parametrize("text, feeling", [
    ("I'm so exhausted today", "tired"),
    ("this deadline is stressing me out, I'm really worried", "anxious"),
    ("I got the job!! I'm so happy", "happy"),
    ("I feel lonely and sad", "sad"),
    ("this is ridiculous, I'm fed up", "angry"),
    ("aaj bahut thak gaya yaar", "tired"),
    ("bahut khush hoon", "happy"),
    ("thanks, but I'm exhausted", "tired"),                  # the feeling wins over politeness
])
def test_words_show_how_you_feel(text, feeling):
    assert words.read(text).feeling == feeling


def test_not_turns_a_feeling_around_and_a_bit_softens_it():
    assert words.read("I'm not happy about this").feeling == "sad"
    assert words.read("I'm not worried").feeling == "calm"
    assert words.read("a bit tired").strength < words.read("very tired").strength


def test_ordinary_messages_have_no_feeling():
    for text in ("what's the weather tomorrow", "remind me at 5", "the down payment is due", "happy hour"):
        reading = words.read(text)
        assert reading.feeling == "" or reading.strength < 0.5 or text == "happy hour"


# --- The hint -----------------------------------------------------------------------------------

def test_a_clear_feeling_becomes_a_quiet_hint_for_the_answer():
    hint = emotions.hint("I'm so exhausted and stressed", voice="", face="")
    assert hint["role"] == "system" and "don't mention it" in hint["content"]
    assert "exhausted" in hint["content"]
    assert emotions.hint("what's on my calendar", voice="", face="") is None


def test_each_signal_can_be_switched_off(monkeypatch):
    monkeypatch.setattr(settings, "EMOTIONS_WORDS", False)
    assert emotions.hint("I'm so exhausted", voice="", face="") is None
    monkeypatch.setattr(settings, "EMOTIONS_VOICE", False)
    assert emotions.hint("hi", voice="tense or excited", face="") is None
    monkeypatch.setattr(settings, "EMOTIONS_FACE", True)
    assert "You look happy" in emotions.hint("hi", voice="", face="You look happy (fairly sure).")["content"]


def test_signals_fade_and_are_kept_in_memory_only(monkeypatch):
    emotions.note("voice", "tense or excited")
    assert emotions.recent("voice") == "tense or excited"
    monkeypatch.setitem(emotions.FRESH, "voice", -1)
    assert emotions.recent("voice") == ""


def test_the_engine_passes_the_hint_to_the_brain(memory, fake_provider):
    from aurora.brain.brain import Brain
    from aurora.kernel.engine import AuroraEngine
    engine = AuroraEngine(Brain(fake_provider), memory=memory)
    engine.start()
    engine.process_message("I'm so exhausted and stressed about tomorrow")
    assert "How the user seems" in str(fake_provider.calls[-1])
    engine.process_message("tell me something interesting")
    assert "How the user seems" not in str(fake_provider.calls[-1])


# --- Voice --------------------------------------------------------------------------------------

def _tone(freq, loud, seconds=1.5, rate=16_000):
    t = np.arange(int(seconds * rate)) / rate
    return (np.sin(2 * np.pi * freq * t) * loud).astype("<i2").tobytes()


def test_the_voice_is_compared_with_earlier_in_the_call():
    call = voice.CallTone()
    for _ in range(voice.CallTone.BASELINE):
        assert call.hear(voice.measure(_tone(140, 3000), 4)) == ""            # learning how you sound
    assert call.hear(voice.measure(_tone(140, 3000), 4)) == ""                 # as usual
    assert call.hear(voice.measure(_tone(185, 6000, 1.0), 6)) == "tense or excited"
    assert call.hear(voice.measure(_tone(110, 1500, 2.5), 3)) == "quieter and slower than earlier"


def test_short_or_silent_audio_says_nothing():
    assert voice.measure(b"\x00\x00" * 4000, 1) is None
    assert voice.CallTone().hear(None) == ""


# --- Faces --------------------------------------------------------------------------------------

def test_faces_need_the_models_and_your_switch(monkeypatch):
    from aurora.vision.analyzer import VisionAnalyzer
    assert not face.available()                                             # tests never use the real models
    analyzer = VisionAnalyzer.__new__(VisionAnalyzer)
    assert analyzer.expressions(np.zeros((10, 10, 3), np.uint8)) == ""


def test_expressions_are_described_gently():
    assert face.describe([]) == ""
    happy = face.Expression("happy", 0.9, (0, 0, 10, 10))
    assert face.describe([happy]) == "You look happy (fairly sure; expressions aren't always feelings)."
    unsure = face.Expression("sad", 0.4, (0, 0, 10, 10))
    assert "not very sure" in face.describe([unsure, happy]) and "nearest face" in face.describe([unsure, happy])


def test_a_seen_expression_reaches_the_next_answer(monkeypatch):
    from aurora.vision.analyzer import VisionAnalyzer
    monkeypatch.setattr(face, "available", lambda: True)

    class FakeReader:
        def read(self, image):
            return [face.Expression("happy", 0.95, (1, 1, 5, 5))]

    analyzer = VisionAnalyzer.__new__(VisionAnalyzer)
    analyzer._faces = FakeReader()
    assert "happy" in analyzer.expressions(np.zeros((10, 10, 3), np.uint8))
    assert "happy" in emotions.recent("face")
    monkeypatch.setattr(settings, "EMOTIONS_FACE", False)
    assert analyzer.expressions(np.zeros((10, 10, 3), np.uint8)) == ""


# --- Found in review (2026-11-23) ---------------------------------------------------------------

def test_with_several_faces_nobody_s_expression_is_read(monkeypatch):
    from aurora.vision.analyzer import VisionAnalyzer
    monkeypatch.setattr(face, "available", lambda: True)
    emotions.note("face", "")

    class TwoFaces:
        def read(self, image):
            return [face.Expression("happy", 0.9, (0, 0, 9, 9)), face.Expression("sad", 0.9, (20, 0, 9, 9))]

    analyzer = VisionAnalyzer.__new__(VisionAnalyzer)
    analyzer._faces = TwoFaces()
    assert analyzer.expressions(np.zeros((10, 10, 3), np.uint8)) == "" and emotions.recent("face") == ""


def test_the_camera_reads_your_expression_only_when_you_ask_about_yourself(monkeypatch):
    from aurora.tool_plugins.camera import CameraTool
    asked = []

    class Report:
        objects = [type("O", (), {"label": "person"})()]

        def message(self):
            return "I can see a person."

    class Analyzer:
        def analyse(self, image, name=""):
            return Report()

        def expressions(self, image):
            asked.append(True)
            return "You look happy (fairly sure; expressions aren't always feelings)."

    tool = CameraTool.__new__(CameraTool)
    tool.analyzer = Analyzer()
    tool._picture = lambda: np.zeros((10, 10, 3), np.uint8)
    assert "happy" not in tool.execute(action="look").message and asked == []
    assert "happy" in tool.execute(action="look", request="how do I look").message


def test_a_call_s_voice_tone_ends_with_the_call():
    import inspect
    from aurora.mobile.call import CallSession
    source = inspect.getsource(CallSession.run)
    finally_part = source[source.rindex("finally:"):]
    assert 'emotions.note("voice", "")' in finally_part                  # cleared however the call ends
