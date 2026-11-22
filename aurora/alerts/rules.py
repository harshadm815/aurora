"""
When AURORA should call you (your rules, 2026-11-22):

- Email: only meetings or money, and never offers, subscriptions or anything that looks like phishing.
  Money emails also need Gmail's proof the sender is real (DKIM or SPF "pass"), because scams
  imitate exactly these. A money email that can't be verified becomes a notification, never a call.
- YouTube: when a video's views cross the threshold you set (10,000), once per video, and when the
  channel's total views cross it. Videos already past it when alerts were switched on don't call.

Pure functions: no network, nothing stored. aurora/alerts/watcher.py applies them.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

from aurora.email import classify

_MONEY = re.compile(
    r"(₹|\brs\.?\s?\d|\binr\b|\bpayment|\bpaid\b|\binvoice|\bsalary\b|\bcredited\b|\bdebited\b|\brefund|"
    r"\btransaction|\bbill (is )?due\b|\bamount (due|of|paid)\b|\bupi\b|\bneft\b|\bimps\b|\brtgs\b|"
    r"\bbank (transfer|statement)\b|\bemi\b|\bdue date\b|\boverdue\b)", re.I)
# Offers and subscriptions: never a call (your rule: they go with the scams). Phrases, not single
# common words, so "your plan for Monday's payment" or "free" in a real email doesn't hide it.
_OFFER = re.compile(
    r"(\b(special|exclusive|festive|limited[- ]time|best|great|amazing|exciting|new) (offers?|deals?)\b|"
    r"\boffers? (for you|ends|valid|expires|inside|just for)\b|\bdeals? of the (day|week)\b|\b(best|hot|top) deals\b|"
    r"\bdiscount (code|coupon|on)\b|\bflat \d+\s?%|\d+\s?% off\b|\bcashback\b|\bcoupon (code)?\b|\bon sale\b|"
    r"\bsale (ends|is live|starts)\b|\bsubscribe (now|today)\b|\bsubscription (offer|plans?|deal)\b|"
    r"\brenew (now|today|your (subscription|plan|membership))\b|\bfree trial\b|\bupgrade (now|today|to premium)\b|"
    r"\bpromo ?code\b|\byou(\'ve)? (have )?won\b|\bwin (a|an|exciting)\b|\bclaim your (reward|prize|gift)\b|"
    r"\breward points? (expire|expiring)\b|\bpre-?approved\b|\bloan offer\b|\bcredit card offer\b|"
    r"\bshop now\b|\bbuy now\b)", re.I)
# Meetings: a calendar invitation (Google Calendar's own subjects), a meeting / appointment / interview,
# a meeting that moved, or a join link in the preview. Not "order cancelled" or "webinar" ads.
# Google Calendar's own subjects, colon and all ("Invitation: Sync @ Tue 3pm"), not "Invitation to …".
_INVITE = re.compile(r"^((updated )?invitation|(canceled|cancelled) (event|invitation)|updated event|"
                     r"event (updated|changed))( with note)?\s*:", re.I)
_MEETING = re.compile(r"\b(meeting|appointment|interview|one-on-one|1:1|stand-?up)\b", re.I)
_JOIN = re.compile(r"\b(join (zoom|the zoom) meeting|zoom\.us/j/|join with google meet|meet\.google\.com/|"
                   r"microsoft teams meeting|join the meeting now)\b", re.I)
_REPLY = re.compile(r"^(\s*(re|fwd?|aw|wg)\s*:)+", re.I)        # "Fwd: Re: …" all at once


@dataclass(frozen=True)
class Alert:
    key: str          # "email:<id>", "video:<id>", "channel:<id>": each calls once
    kind: str         # "email" | "youtube"
    text: str         # what AURORA says when you answer (and the notification)
    call: bool        # ring the phone (False: a notification only)


# Too general to prove anything on their own ("co.in" signing for "anybank.co.in").
_PUBLIC_SUFFIXES = {"com", "net", "org", "in", "co", "io", "uk", "co.in", "net.in", "org.in", "gov.in", "ac.in",
                    "edu.in", "firm.in", "gen.in", "ind.in", "co.uk", "org.uk", "ac.uk", "com.au", "co.jp"}


def _aligned(signer: str, sender: str) -> bool:
    """The signing domain is the sender's domain, or one is a subdomain of the other (relaxed DMARC
    alignment), never through a bare public suffix like "co.in"."""
    signer, sender = signer.strip(".").lower(), sender.strip(".").lower()
    if not signer or not sender:
        return False
    if signer == sender:
        return True
    shorter, longer = sorted((signer, sender), key=len)
    return (longer.endswith("." + shorter) and shorter.count(".") >= 1 and shorter not in _PUBLIC_SUFFIXES)


def _clauses(header: str) -> tuple[str, list[str]]:
    """Gmail's Authentication-Results as (authserv-id, result clauses). Comments in (...) are dropped
    first: Gmail copies the envelope sender into them (and into smtp.mailfrom=), which a scammer chooses."""
    text = re.sub(r"\([^()]*\)", " ", header)
    text = re.sub(r"\"[^\"]*\"", '""', text)                 # quoted local parts can hide "dkim=pass"
    parts = [p.strip() for p in text.split(";")]
    return (parts[0].lower() if parts else ""), [p.lower() for p in parts[1:] if p]


def _property(clause: str, name: str) -> str:
    match = re.search(rf"(?:^|\s){re.escape(name)}=(\S+)", clause)
    return match.group(1).rsplit("@", 1)[-1] if match else ""


def verified(email) -> bool:
    """Gmail confirmed the sender is who the From address says. Only Gmail's own verdict counts
    (authserv-id mx.google.com), read clause by clause from its start: "dmarc=pass" for the From
    domain, or "dkim=pass" signed by the From domain. SPF alone, a pass for another domain (a look-alike
    sent through a mailing service), or the words inside an address or comment don't count."""
    server, clauses = _clauses(email.headers.get("Authentication-Results", ""))
    if server != "mx.google.com":
        return False
    sender = classify.domain(email.sender)
    for clause in clauses:
        if re.match(r"dmarc=pass\b", clause) and _aligned(_property(clause, "header.from"), sender):
            return True
        if re.match(r"dkim=pass\b", clause) and any(
                _aligned(_property(clause, tag), sender) for tag in ("header.i", "header.d")):
            return True
    return False


def email_alert(email, sorted_: classify.Sorted) -> Alert | None:
    """An alert for [email] under your rules, or None."""
    labels = set(email.labels)
    if (sorted_.category in (classify.SUSPICIOUS, classify.PROMOTIONS, classify.NEWSLETTERS)
            or sorted_.suspicious or labels & {"SPAM", "SENT", "CATEGORY_PROMOTIONS", "CATEGORY_SOCIAL",
                                               "CATEGORY_FORUMS"}
            or email.headers.get("List-Unsubscribe") or email.headers.get("List-Id")):
        return None                                   # scams, ads, newsletters, social and forum mail
    text = f"{email.subject}\n{email.snippet}"
    who = " ".join(email.who.split())[:60] or "someone"
    subject = " ".join(email.subject.split())[:100] or "no subject"
    replying = bool(_REPLY.match(email.subject))
    bare = _REPLY.sub("", email.subject).strip()
    meeting = f"An email about a meeting, from {who}: {subject}."
    if _INVITE.search(bare):                          # a calendar invitation: never hidden by offer words
        return Alert(f"email:{email.id}", "email", meeting, True)
    if _OFFER.search(text):
        return None                                   # offers and subscriptions never call
    if not replying and (_MEETING.search(email.subject) or _JOIN.search(email.snippet)):
        return Alert(f"email:{email.id}", "email", meeting, True)
    if _MONEY.search(text) and not replying:
        if verified(email):
            return Alert(f"email:{email.id}", "email", f"An email about money, from {who}: {subject}.", True)
        return Alert(f"email:{email.id}", "email",
                     f"An email about money, from {who}: {subject}. Gmail couldn't confirm the sender, so I "
                     "didn't call. Be careful with it.", False)
    return None


@dataclass(frozen=True)
class Video:
    id: str
    title: str
    views: int


def youtube_alerts(videos: list[Video], channel_id: str, channel_title: str, channel_views: int,
                   threshold: int, seen: set[str]) -> list[Alert]:
    """Videos (and the channel) that crossed [threshold] views and haven't called yet."""
    alerts = []
    for video in videos:
        key = f"video:{video.id}:{threshold}"          # a higher threshold later calls again
        if video.views >= threshold and key not in seen:
            title = " ".join(video.title.split())[:100]
            alerts.append(Alert(key, "youtube", f"Your video \"{title}\" has crossed {threshold:,} views. It's at "
                                                f"{video.views:,} now.", True))
    key = f"channel:{channel_id}:{threshold}"
    if channel_views >= threshold and key not in seen:
        alerts.append(Alert(key, "youtube", f"Your channel {' '.join(channel_title.split())[:60]} has crossed {threshold:,} views in total: "
                                            f"{channel_views:,}.", True))
    return alerts


SPOKEN_MAX = 550          # the call passes at most 600 characters to the PC (CallAudio, server.py)


def spoken(alerts: list[Alert]) -> str:
    """One call for several alerts: "3 things. 1: ... 2: ... and 1 more in your notifications"."""
    if len(alerts) == 1:
        return alerts[0].text[:SPOKEN_MAX]
    said, parts = f"{len(alerts)} things.", []
    for n, alert in enumerate(alerts, start=1):
        part = f" {n}: {alert.text}"
        rest = len(alerts) - n
        tail = f" And {rest} more in your notifications." if rest else ""
        if len(said) + len("".join(parts)) + len(part) + len(tail) > SPOKEN_MAX:
            if not parts:                              # even the first is long: shorten it
                part = part[:SPOKEN_MAX - len(said) - 60].rstrip() + "…"
            else:
                more = f" And {len(alerts) - n + 1} more in your notifications."
                return (said + "".join(parts) + more)[:SPOKEN_MAX]
        parts.append(part)
    return (said + "".join(parts))[:SPOKEN_MAX]
