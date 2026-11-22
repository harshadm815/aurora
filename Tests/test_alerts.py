"""Emergency calls (aurora/alerts): your rules, the watcher, YouTube, and how the phone is rung."""

import json
from datetime import datetime

import httpx
import pytest

from aurora.alerts import rules, watcher as watcher_module, youtube
from aurora.alerts.rules import Alert, Video
from aurora.alerts.watcher import State, Watcher, keep_pending, take_pending
from aurora.email import classify
from aurora.email.gmail import Email
from aurora.mobile.call import greeting_for

PASS = "mx.google.com; dkim=pass header.i=@hdfcbank.net; spf=pass"


def mail(subject, sender="alerts@hdfcbank.net", name="HDFC Bank", snippet="", labels=("INBOX",), auth=PASS, id="m1"):
    return Email(id=id, thread_id="t" + id, sender_name=name, sender=sender, to=["me@example.com"], cc=[],
                 subject=subject, date=datetime(2026, 11, 22, 10), snippet=snippet, labels=list(labels),
                 headers={"Authentication-Results": auth} if auth else {})


def alert_for(email):
    return rules.email_alert(email, classify.sort(email, "me@example.com"))


# --- Your email rules ----------------------------------------------------------------------

def test_meetings_call():
    a = alert_for(mail("Invitation: Project review @ Mon 24 Nov 3pm", sender="priya@company.com", name="Priya"))
    assert a.call and "meeting" in a.text and "Priya" in a.text and "Project review" in a.text
    assert alert_for(mail("Are you free tomorrow? Meeting moved to 4", sender="ravi@company.com", name="Ravi")).call


def test_money_calls_only_when_gmail_confirms_the_sender():
    verified = alert_for(mail("Rs 25,000 credited to your account", snippet="Your salary has been credited"))
    assert verified.call and "money" in verified.text
    unverified = alert_for(mail("Payment of ₹4,999 due today", auth="mx.google.com; dkim=none; spf=neutral"))
    assert unverified is not None and not unverified.call and "couldn't confirm the sender" in unverified.text


def test_offers_subscriptions_and_scams_never_call():
    assert alert_for(mail("Get 50% off: renew your premium subscription", snippet="payment plan")) is None
    assert alert_for(mail("Cashback offer on your next UPI payment")) is None
    assert alert_for(mail("Pre-approved loan offer: Rs 5,00,000")) is None
    assert alert_for(mail("Invoice", labels=("INBOX", "CATEGORY_PROMOTIONS"))) is None
    assert alert_for(mail("Payment failed, update your KYC", auth="mx.google.com; spf=fail")) is None   # phishing signs
    assert alert_for(mail("Your payment of Rs 500", name="SBI", sender="sbi-alerts@sb1-secure.co")) is None
    assert alert_for(mail("Payment received", labels=("SPAM",))) is None


def test_other_mail_does_not_call():
    assert alert_for(mail("Lunch on Sunday?", sender="friend@gmail.com", name="Asha")) is None
    assert alert_for(mail("Your weekly digest", sender="news@site.com", name="Site")) is None


# --- YouTube ------------------------------------------------------------------------------

def test_videos_and_the_channel_call_once_when_they_cross_the_threshold():
    videos = [Video("a", "My first vlog", 9_999), Video("b", "Cooking dal", 10_250), Video("c", "Old hit", 50_000)]
    found = rules.youtube_alerts(videos, "UC1", "My Channel", 61_000, 10_000, seen={"video:c:10000"})
    assert [a.key for a in found] == ["video:b:10000", "channel:UC1:10000"]
    assert "Cooking dal" in found[0].text and "10,250" in found[0].text and found[0].call
    assert rules.youtube_alerts(videos, "UC1", "My Channel", 61_000, 10_000,
                                seen={"video:b:10000", "video:c:10000", "channel:UC1:10000"}) == []


def test_several_alerts_share_one_call():
    alerts = [Alert("a", "email", "First thing.", True), Alert("b", "youtube", "Second thing.", True)]
    assert rules.spoken(alerts) == "2 things. 1: First thing. 2: Second thing."
    assert rules.spoken(alerts[:1]) == "First thing."


def _api(responses, seen=None):
    def handler(request):
        if seen is not None:
            seen.append(request)
        for path, answer in responses:
            if request.url.path.endswith(path):
                status, body = answer(request) if callable(answer) else answer
                return httpx.Response(status, json=body)
        return httpx.Response(404, json={})
    return httpx.Client(transport=httpx.MockTransport(handler))


def test_the_channel_is_found_by_handle_or_link():
    seen = []
    client = youtube.YouTubeClient("KEY", _api([("/channels", (200, {"items": [{"id": "UCabc", "snippet": {"title": "My Channel"}}]}))], seen))
    assert client.find_channel("https://www.youtube.com/@mychannel") == {"channel_id": "UCabc", "channel_title": "My Channel"}
    assert seen[0].url.params["forHandle"] == "@mychannel" and seen[0].url.params["key"] == "KEY"
    client.find_channel("UCabcdefghijklmnopqrstuv")
    assert seen[1].url.params["id"] == "UCabcdefghijklmnopqrstuv"


def test_stats_read_every_upload_page():
    pages = {None: (["v1", "v2"], "P2"), "P2": (["v3"], None)}

    def uploads(request):
        ids, token = pages[request.url.params.get("pageToken")]
        body = {"items": [{"contentDetails": {"videoId": i}} for i in ids]}
        return 200, ({**body, "nextPageToken": token} if token else body)

    def videos(request):
        return 200, {"items": [{"id": i, "snippet": {"title": i.upper()}, "statistics": {"viewCount": str(n * 100)}}
                               for n, i in enumerate(request.url.params["id"].split(","), start=1)]}

    client = youtube.YouTubeClient("KEY", _api([
        ("/channels", (200, {"items": [{"statistics": {"viewCount": "12345"},
                                        "contentDetails": {"relatedPlaylists": {"uploads": "UU1"}}}]})),
        ("/playlistItems", uploads), ("/videos", videos)]))
    total, found = client.stats("UC1")
    assert total == 12345 and [v.id for v in found] == ["v1", "v2", "v3"] and found[2].views == 300


@pytest.mark.parametrize("status, body, message", [
    (400, {"error": {"message": "API key not valid. Please pass a valid API key."}}, "isn't valid"),
    (403, {"error": {"errors": [{"reason": "quotaExceeded"}]}}, "daily limit"),
    (403, {"error": {"errors": [{"reason": "accessNotConfigured"}]}}, "YouTube Data API v3"),
])
def test_youtube_problems_are_explained(status, body, message):
    client = youtube.YouTubeClient("KEY", _api([("/channels", (status, body))]))
    with pytest.raises(youtube.YouTubeError, match=message):
        client.stats("UC1")


def test_the_key_is_kept_encrypted():
    youtube.save({"api_key": "AIza-secret", "channel_id": "UC1", "channel_title": "Mine"})
    from aurora.config import settings
    assert b"AIza-secret" not in settings.YOUTUBE_FILE.read_bytes()
    assert youtube.load()["channel_id"] == "UC1"


# --- The watcher -----------------------------------------------------------------------------

class FakeInbox:
    def __init__(self, emails):
        self.emails = emails

    def _items(self, query, limit):
        from aurora.email.inbox import Item
        return [Item(e, classify.sort(e, "me@example.com")) for e in self.emails]


class FakeYouTube:
    def __init__(self, total, videos):
        self.total, self.videos = total, videos

    def stats(self, channel_id):
        return self.total, self.videos


def _watcher(inbox, tube=None, clock=None, **prefs):
    now = [1_000_000.0]
    w = Watcher({"alerts_on": True, "alerts_views": 10_000, **prefs}, state=State(),
                inbox_factory=lambda: inbox,
                youtube_factory=lambda: (tube, {"channel_id": "UC1", "channel_title": "Mine"}) if tube else (None, {}),
                approve=lambda component: None, clock=clock or (lambda: now[0]))
    return w, now


def test_mail_already_there_when_switched_on_never_calls_but_new_mail_does():
    inbox = FakeInbox([mail("Meeting at 5", id="old", sender="a@b.com", name="A")])
    w, now = _watcher(inbox)
    assert w.check() == []                                      # the first look only remembers
    inbox.emails.append(mail("Meeting moved to 6", id="new", sender="a@b.com", name="A"))
    now[0] += 6 * 60
    found = w.check()
    assert [a.key for a in found] == ["email:new"]
    now[0] += 6 * 60
    assert w.check() == []                                      # once only
    state = json.loads(w.state.path.read_text())
    assert "new" not in json.dumps(state) and "Meeting" not in json.dumps(state)   # hashes, not content


def test_youtube_milestones_already_reached_when_switched_on_do_not_call():
    tube = FakeYouTube(5_000, [Video("old", "Old hit", 20_000), Video("new", "New one", 3_000)])
    w, now = _watcher(FakeInbox([]), tube, alerts_email=False)
    assert w.check() == []
    tube.videos[1] = Video("new", "New one", 10_400)
    tube.total = 10_400 + 20_000
    now[0] += 16 * 60
    assert {a.key for a in w.check()} == {"video:new:10000", "channel:UC1:10000"}


def test_checks_wait_for_their_interval_and_problems_are_kept():
    class Broken:
        def _items(self, query, limit):
            raise RuntimeError("Gmail sign-in ended")
    w, now = _watcher(Broken(), alerts_youtube=False)
    assert w.check() == [] and w.problems["email"] == "Gmail sign-in ended"
    assert not w.due("email")
    now[0] += 5 * 60
    assert w.due("email")
    assert Watcher({"alerts_on": False}).check() == []


def test_one_call_per_ten_minutes():
    w, now = _watcher(FakeInbox([]))
    first = [Alert("a", "email", "A.", True), Alert("q", "email", "Quiet.", False)]
    spoken, quiet = w.calls(first)
    assert spoken == "A." and [a.key for a in quiet] == ["q"]
    now[0] += 60
    spoken, quiet = w.calls([Alert("b", "youtube", "B.", True)])
    assert spoken is None and [a.key for a in quiet] == ["b"]          # too soon: a notification
    now[0] += 10 * 60
    assert w.calls([Alert("c", "email", "C.", True)])[0] == "C."


def test_alerts_found_while_aurora_was_closed_wait_for_it():
    keep_pending([Alert("email:1", "email", "Meeting at 5.", True)])
    keep_pending([Alert("video:2", "youtube", "10,000 views.", True)])
    from aurora.config import settings
    assert b"Meeting" not in settings.ALERTS_PENDING_FILE.read_bytes()        # encrypted
    assert [a.key for a in take_pending()] == ["email:1", "video:2"]
    assert take_pending() == []


def test_the_helper_starts_aurora_when_something_calls(monkeypatch):
    from aurora.mobile.launcher import PhoneHelper
    started = []
    helper = PhoneHelper({"alerts_on": True}, launch=lambda: None)
    helper.service = object()                                   # "running"
    helper.start_aurora = lambda: started.append(True)

    class OneAlert:
        state = State()

        def check(self, save=True):
            return [Alert("email:9", "email", "Meeting at 5.", True)]

    helper.watch_alerts(OneAlert(), every=0).join(2)
    assert started == [True] and take_pending()[0].text == "Meeting at 5."


# --- Ringing ---------------------------------------------------------------------------------

class Hub:
    def __init__(self):
        self.events = []

    def publish(self, kind, **data):
        self.events.append((kind, data))


def test_aurora_rings_once_and_notifies_the_rest():
    from aurora.interface.backend import Backend
    w, _ = _watcher(FakeInbox([]))

    class Fake:
        alerts = w
        mobile = type("M", (), {"events": Hub()})()
        shown = []
        alert_raised = type("S", (), {"emit": lambda _, text, rang: Fake.shown.append((text, rang))})()

    Backend.deliver_alerts(Fake, [Alert("a", "email", "Meeting at 5.", True), Alert("b", "email", "Unverified.", False)])
    assert Fake.mobile.events.events == [("alert", {"text": "Meeting at 5.", "ring": True}),
                                         ("alert", {"text": "Unverified.", "ring": False})]
    assert Fake.shown == [("Meeting at 5.", True), ("Unverified.", False)]


def test_the_call_opens_with_what_happened():
    assert greeting_for("alert", "Your video crossed 10,000 views.") == (
        "Hi, it's AURORA, calling because something needs your attention. Your video crossed 10,000 views. "
        "Anything else?")


# --- Found in review (2026-11-22) -------------------------------------------------------------

def test_a_planted_verification_header_does_not_win():
    from aurora.email.gmail import parse
    message = {"id": "x", "payload": {"headers": [
        {"name": "Authentication-Results", "value": "mx.google.com; dkim=fail header.i=@hdfcbank.net; spf=fail"},
        {"name": "From", "value": "HDFC Bank <alerts@hdfcbank.net>"},
        {"name": "Subject", "value": "Payment of Rs 9,999 due"},
        {"name": "Authentication-Results", "value": "evil; dkim=pass header.i=@hdfcbank.net; dmarc=pass"},
    ]}}
    email = parse(message)
    assert "fail" in email.headers["Authentication-Results"]            # Gmail's own, the first one
    assert not rules.verified(email)


def test_only_a_pass_for_the_senders_own_domain_counts():
    look_alike = mail("Rs 25,000 credited", sender="alerts@hdfc-bank-secure.com",
                      auth="mx.google.com; dkim=pass header.i=@mailgun.org; spf=pass smtp.mailfrom=mailgun.org")
    assert not rules.verified(look_alike)
    spf_only = mail("Rs 25,000 credited", auth="mx.google.com; spf=pass smtp.mailfrom=hdfcbank.net")
    assert not rules.verified(spf_only)
    assert rules.verified(mail("x", auth="mx.google.com; dmarc=pass (p=REJECT) header.from=hdfcbank.net"))
    assert rules.verified(mail("x", sender="info@alerts.hdfcbank.net",
                               auth="mx.google.com; dkim=pass header.i=@hdfcbank.net"))
    assert not rules.verified(mail("x", auth="someserver.example; dmarc=pass"))   # not Gmail's own check


def test_shopping_social_and_newsletter_mail_never_counts_as_a_meeting():
    assert alert_for(mail("Your order has been cancelled", sender="orders@shop.in", name="Shop")) is None
    assert alert_for(mail("Webinar: grow your channel", sender="events@tool.io", name="Tool")) is None
    news = mail("Team meeting tips for managers", sender="news@site.com", name="Site")
    news.headers["List-Unsubscribe"] = "<mailto:u@site.com>"
    assert alert_for(news) is None
    assert alert_for(mail("Meeting you at the party!", labels=("INBOX", "CATEGORY_SOCIAL"))) is None


def test_calendar_invitations_and_join_links_count():
    assert alert_for(mail("Invitation: Sprint review @ Tue 25 Nov 2026 11am", sender="calendar-notification@google.com",
                          name="Google Calendar")).call
    assert alert_for(mail("Updated invitation: Sprint review", sender="calendar-notification@google.com",
                          name="Google Calendar")).call
    assert alert_for(mail("Quick sync", sender="ravi@company.com", name="Ravi",
                          snippet="Join Zoom Meeting https://zoom.us/j/123")).call


def test_replies_in_a_meeting_thread_call_once():
    inbox = FakeInbox([])
    w, now = _watcher(inbox)
    w.check()                                                      # baseline
    inbox.emails += [mail("Team meeting moved to 4", id="1", sender="a@b.com", name="A")]
    now[0] += 6 * 60
    assert len(w.check()) == 1
    reply = mail("Re: Team meeting moved to 4", id="2", sender="c@b.com", name="C")
    reply.thread_id = "t1"
    inbox.emails.append(reply)
    now[0] += 6 * 60
    assert w.check() == []


def test_a_stray_word_doesnt_hide_a_real_money_email():
    assert alert_for(mail("Rs 25,000 credited", snippet="Salary for November. Your plan: none, free to use")).call


def test_a_long_call_text_stays_within_what_the_call_can_carry():
    alerts = [Alert(str(n), "email", "An email about money, from someone: " + "x" * 150 + ".", True) for n in range(6)]
    text = rules.spoken(alerts)
    assert len(text) <= rules.SPOKEN_MAX and text.endswith("more in your notifications.")


def test_raising_the_view_threshold_calls_again():
    tube = FakeYouTube(0, [Video("v", "Hit", 20_000)])
    w, now = _watcher(FakeInbox([]), tube, alerts_email=False)
    w.check()                                                       # baseline at 10,000
    w.preferences["alerts_views"] = 50_000
    now[0] += 16 * 60
    w.check()                                                       # baseline at 50,000
    tube.videos[0] = Video("v", "Hit", 60_000)
    now[0] += 16 * 60
    assert [a.key for a in w.check()] == ["video:v:50000"]


def test_the_helper_and_aurora_merge_their_records():
    one, two = State(), State()
    one.mark(["email:a"])
    one.save()
    two.mark(["email:b"])
    two.data["last_call"] = 500.0
    two.save()
    three = State()
    assert three.seen("email:a") and three.seen("email:b") and three.data["last_call"] == 500.0


def test_a_record_that_cant_be_saved_doesnt_lose_the_alerts(monkeypatch):
    inbox = FakeInbox([])
    w, now = _watcher(inbox)
    w.check()
    inbox.emails.append(mail("Meeting at 5", id="new", sender="a@b.com", name="A"))
    now[0] += 6 * 60
    import pathlib

    def refuse(self, target):
        raise PermissionError("locked")

    monkeypatch.setattr(pathlib.Path, "replace", refuse)
    assert [a.key for a in w.check()] == ["email:new"]


def test_without_the_phone_alerts_show_on_the_pc_and_keep_the_call_slot():
    from aurora.interface.backend import Backend
    w, _ = _watcher(FakeInbox([]))

    class Fake:
        alerts = w
        mobile = None
        shown = []
        alert_raised = type("S", (), {"emit": lambda _, text, rang: Fake.shown.append((text, rang))})()

    Backend.deliver_alerts(Fake, [Alert("a", "email", "Meeting at 5.", True)])
    assert Fake.shown == [("Meeting at 5.", False)] and w.state.data["last_call"] == 0.0
    keep_pending([Alert("b", "email", "Later.", True)])
    Backend.deliver_pending_alerts(Fake)                            # no phone yet: left waiting
    assert [a.key for a in take_pending()] == ["b"]


def test_the_helper_waits_for_aurora_only_for_calls_and_survives_errors():
    from aurora.mobile.launcher import PhoneHelper
    helper = PhoneHelper({"alerts_on": True}, launch=lambda: None)
    helper.service = object()
    started, rounds = [], []
    helper.start_aurora = lambda: started.append(True)

    class Flaky:
        state = State()

        def check(self, save=True):
            rounds.append(1)
            if len(rounds) == 1:
                raise RuntimeError("boom")
            if len(rounds) == 2:
                return [Alert("email:q", "email", "Unverified money.", False)]
            return [Alert("email:c", "email", "Meeting.", True)]

    helper.watch_alerts(Flaky(), every=0).join(2)
    assert len(rounds) == 3 and started == [True]
    assert [a.key for a in take_pending()] == ["email:q", "email:c"]


# --- Found in the second review (2026-11-22) ---------------------------------------------------

def test_words_planted_in_the_envelope_address_or_comments_dont_verify():
    planted = ("mx.google.com; dkim=pass header.i=@evil.com header.s=s1; spf=pass (google.com: domain of "
               "dmarc=pass@evil.com designates 1.2.3.4 as permitted sender) smtp.mailfrom=dmarc=pass@evil.com; "
               "dmarc=fail (p=NONE sp=NONE dis=NONE) header.from=hdfcbank.net")
    assert not rules.verified(mail("Payment due", auth=planted))
    quoted = ('mx.google.com; spf=pass smtp.mailfrom="dkim=pass header.i=@hdfcbank.net"@evil.com; '
              'dmarc=fail header.from=hdfcbank.net')
    assert not rules.verified(mail("Payment due", auth=quoted))
    assert not rules.verified(mail("x", sender="a@evilbank.co.in", auth="mx.google.com; dkim=pass header.d=co.in"))


def test_real_gmail_headers_verify():
    full_address = ("mx.google.com; dkim=pass header.i=alerts@hdfcbank.net header.s=s1 header.b=AbC; "
                    "spf=pass smtp.mailfrom=x@hdfcbank.net")
    assert rules.verified(mail("x", auth=full_address))
    typical = ("mx.google.com; dkim=pass header.i=@hdfcbank.net header.s=selector1 header.b=Xy12; "
               "spf=pass (google.com: domain of alerts@hdfcbank.net designates 1.2.3.4 as permitted sender) "
               "smtp.mailfrom=alerts@hdfcbank.net; dmarc=pass (p=REJECT sp=REJECT dis=NONE) header.from=hdfcbank.net")
    assert rules.verified(mail("x", auth=typical))


@pytest.mark.parametrize("subject, snippet", [
    ("Meeting to discuss the deal", ""),
    ("Interview: offer discussion", ""),
    ("Team meeting", "exclusive preview of Q3 numbers"),
])
def test_ordinary_words_dont_hide_real_meetings(subject, snippet):
    assert alert_for(mail(subject, sender="ravi@company.com", name="Ravi", snippet=snippet)).call


def test_ordinary_words_dont_hide_real_money():
    assert alert_for(mail("Invoice 123 for the deal", snippet="Amount due Rs 5000")).call
    assert alert_for(mail("Salary credited - exclusive of TDS")).call


def test_invitation_means_a_calendar_invitation():
    assert alert_for(mail("Invitation to join the Acme workspace on Notion", sender="notify@notion.so",
                          name="Notion")) is None
    assert alert_for(mail("Invitation to our Diwali get-together", sender="hr@company.com", name="HR")) is None
    assert alert_for(mail("Fwd: Re: Invitation: Sync @ Tue 3pm", sender="ravi@company.com", name="Ravi")).call
    assert alert_for(mail("Invitation: Launch @ Fri — special offers inside", sender="calendar-notification@google.com",
                          name="Google Calendar")).call                     # a real invite is never hidden


def test_a_long_first_alert_is_shortened_not_cut_mid_call():
    text = rules.spoken([Alert("a", "email", "y" * 700, True), Alert("b", "email", "Short.", True)])
    assert len(text) <= rules.SPOKEN_MAX
    long_name = alert_for(mail("Meeting at 5", sender="a@b.com", name="N" * 300))
    assert len(long_name.text) < 200


def test_if_the_helper_cant_keep_an_alert_it_finds_it_again(monkeypatch):
    from aurora.mobile import launcher
    from aurora.mobile.launcher import PhoneHelper
    inbox = FakeInbox([])
    w, now = _watcher(inbox)
    w.check()
    inbox.emails.append(mail("Meeting at 5", id="new", sender="a@b.com", name="A"))
    now[0] += 6 * 60
    attempts = []

    def failing_keep(alerts):
        attempts.append(len(alerts))
        if len(attempts) == 1:
            raise OSError("disk full")
        keep_pending(alerts)

    import aurora.alerts.watcher as watcher_mod
    monkeypatch.setattr(watcher_mod, "keep_pending", failing_keep)
    helper = PhoneHelper({"alerts_on": True}, launch=lambda: None)
    helper.service = object()
    helper.start_aurora = lambda: None

    def tick(seconds):
        now[0] += 6 * 60

    helper.watch_alerts(w, every=0, sleep=tick).join(2)
    assert attempts == [1, 1] and take_pending()[0].key == "email:new"
