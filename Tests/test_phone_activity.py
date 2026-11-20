"""Steps, sleep and screen time shared by the phone (aurora/sensors/phone_activity.py)."""

from datetime import datetime

from aurora.routing.intent import Intent
from aurora.routing.router import IntentRouter as Router
from aurora.sensors.phone_activity import PhoneActivity, answer, clean
from aurora.tool_plugins.sensors import HealthTool


class MemoryStore:
    def __init__(self, value=None):
        self.value = value

    def load(self):
        return self.value

    def save(self, value):
        self.value = value

    def delete(self):
        self.value = None


NOW = datetime(2026, 11, 20, 18, 0).timestamp()


def _ms(day, hour, minute=0):
    return int(datetime(2026, 11, day, hour, minute).timestamp() * 1000)


DAYS = [
    {"date": "2026-11-20", "steps": 6400, "screen_minutes": 190, "sleep_start": _ms(19, 23, 30), "sleep_end": _ms(20, 6, 45)},
    {"date": "2026-11-19", "steps": 9100, "screen_minutes": 230, "sleep_start": _ms(18, 23, 0), "sleep_end": _ms(19, 7, 0)},
    {"date": "2026-11-18", "steps": 3000},
]


def _activity(days=DAYS):
    activity = PhoneActivity(MemoryStore(), clock=lambda: NOW)
    activity.save(days, "OPPO")
    return activity


def test_only_plausible_days_are_kept():
    kept = clean([
        {"date": "2026-11-20", "steps": 500, "screen_minutes": 30},
        {"date": "2026-13-40", "steps": 5},                                       # no such date
        {"date": "2026-11-19", "steps": -3},
        {"date": "2026-11-18", "steps": 999_999},                                 # nobody walks that much
        {"date": "2026-11-17", "steps": 10, "screen_minutes": 5000,               # more than a day
         "sleep_start": 2_000, "sleep_end": 1_000},                               # ends before it starts
        "nonsense", {"steps": 4},
    ])
    assert kept == [{"date": "2026-11-20", "steps": 500, "screen_minutes": 30},
                    {"date": "2026-11-17", "steps": 10}]
    assert clean("not a list") == []


def test_days_are_merged_and_old_ones_dropped():
    activity = _activity()
    activity.save([{"date": "2026-11-20", "steps": 7000}, {"date": "2026-08-01", "steps": 1}], "OPPO")
    days = activity.days()
    assert days["2026-11-20"]["steps"] == 7000                    # the newer count wins
    assert "2026-08-01" not in days                               # older than 60 days
    assert days["2026-11-19"]["steps"] == 9100
    activity.forget()
    assert activity.days() == {}


def test_chat_answers_steps_sleep_and_screen_time():
    activity = _activity()
    found, text = answer(activity, "steps")
    assert found and "Steps today: 6,400." in text and "6,166 a day on average" in text and "Thu 19 Nov (9,100)" in text
    found, text = answer(activity, "sleep")
    assert "about 7 h 15 min (23:30–06:45)" in text and "Average over 2 nights: 7 h 37 min" in text
    found, text = answer(activity, "screen_time")
    assert "Screen time today: 3 h 10 min." in text
    found, text = answer(activity, "activity")
    assert "Steps today" in text and "Last night" in text and "Screen time today" in text
    assert "not medical measurements" in text


def test_without_phone_data_it_says_how_to_switch_it_on():
    found, text = answer(PhoneActivity(MemoryStore(), clock=lambda: NOW), "sleep")
    assert not found and "Control → Health" in text


def test_the_health_tool_answers_and_asks_before_forgetting():
    activity = _activity()
    tool = HealthTool(hub=None, activity=activity)
    assert tool.execute(quantity="steps").success
    asked = tool.execute(quantity="forget_activity")
    assert asked.confirm is not None and activity.days()             # nothing deleted before the yes
    done = asked.confirm()
    assert done.success and activity.days() == {}


def test_health_questions_are_routed_to_the_health_tool():
    router = Router()
    for text, quantity in (("how many steps did I take today?", "steps"), ("how far did I walk", "steps"),
                           ("how did I sleep?", "sleep"), ("what's my screen time this week", "screen_time"),
                           ("how active was I this week", "activity"), ("forget my health data", "forget_activity"),
                           ("delete my sleep history", "forget_activity")):
        decision = router.route(text)
        assert decision.intent is Intent.HEALTH and decision.arguments["quantity"] == quantity, text
    assert router.route("forget my sister's birthday").intent is Intent.FORGET             # still a memory
    assert router.route("what are steps in a recipe").intent is not Intent.HEALTH
