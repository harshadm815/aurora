# Emergency calls: AURORA rings your phone

AURORA 0.61.0 and phone app 0.14.0. When something needs you, AURORA rings your phone on its own
call screen. Answer, and it says what happened. If you miss the call, it stays as a notification.

## What calls you (your rules, 2026-11-22)

| Source | Calls when | Never calls for |
|---|---|---|
| Gmail | an email about a **meeting**, or about **money** | offers, subscriptions, renewals, discounts; Promotions, Social and Forums mail and newsletters; anything that looks like phishing; replies in a conversation that already called |
| YouTube | a video crosses **10,000 views**, once per video; the channel's total crosses it, once | videos already past 10,000 when you switch this on (raising the number later calls again at the new one) |

**What counts as a meeting:**
- a Google Calendar invitation (subjects like "Invitation: Sync @ Tue 3pm", "Updated invitation:",
  "Canceled event:"), which always counts, whatever else it says;
- a subject with *meeting*, *appointment*, *interview*, *one-on-one* or *stand-up*, unless it's a
  reply (Re:/Fwd:);
- a Zoom, Google Meet or Teams join link in the preview.

Not "Invitation to …" ads, webinars, or "order cancelled".

**What counts as money:** payments, credits and debits, invoices, salary, refunds, UPI, NEFT or IMPS,
EMIs, bills due.

**What counts as an offer** (never calls): phrases like "special offer", "% off", "cashback", "promo
code", "subscribe now", "free trial", "pre-approved", "you've won". Single words like "deal" or
"offer" on their own don't count, so "Meeting to close the deal" or a job offer still gets through.

**Money emails must also be verified,** because scammers imitate exactly these. A money email calls
only when **Gmail's own check** (mx.google.com) says either:
- **DMARC pass** for the From domain, or
- **DKIM pass** signed by the From domain (or its parent domain).

These don't count:
- SPF alone;
- a pass for some other domain, such as a look-alike sent through a mailing service;
- a fake verification line the sender added further down;
- words hidden in an address or comment.

Otherwise you get a notification saying the sender couldn't be verified, never a call.

**Limits:**
- At most one call every 10 minutes. Alerts that arrive together share one call ("2 things: …"),
  and the rest come as notifications.
- Gmail is checked every 5 minutes and YouTube every 15.
- No quiet hours (your choice: the PC and phone are off at night).

## Setting it up

1. **Settings → Emergency calls**:
   - tick **Call my phone when something needs me**;
   - choose emails and/or YouTube, and the view threshold.
2. **YouTube API key** (once, free, about 5 minutes, in the same Google Cloud project as Gmail):
   1. console.cloud.google.com → **APIs & Services → Library** → **YouTube Data API v3** → **Enable**.
   2. **APIs & Services → Credentials → Create credentials → API key**.
   3. **Edit API key** → **API restrictions → Restrict key → YouTube Data API v3** → Save.
   4. In AURORA, paste the key and your channel's **@handle** (or its link), then **Save YouTube**.

   The key is stored encrypted on this PC and never shown again.
   - An API key reads only public numbers, so it needs no sign-in and never expires after 7 days
     like Gmail's.
   - YouTube gives each project 10,000 free units a day; AURORA uses about 300 (up to 900 for a channel with 200 videos).
3. **While AURORA is closed:** tick **Also while AURORA is closed**. This turns on the same small
   helper as "Let my phone start AURORA" on the Phone page. It starts with Windows and checks
   while AURORA is closed. When something should call you, it starts AURORA in the notification
   area, which rings the phone about 20 seconds later.
4. **Test call** rings your phone now.

## What has to be on

- **The PC: on and awake.** Asleep or off, nothing is checked. Calling with the PC off would need
  the phone to do its own checking, or a paid always-on service.
- **On the phone: "Stay connected in the background",** and on ColorOS, AURORA allowed to auto
  launch and run in the background. Closing the app's screen is fine. Force-stopping it, or ColorOS
  killing it, stops calls until it's opened again.
- **Gmail still signed in.** The sign-in ends every 7 days, and AURORA reminds you the day before.

## Privacy

- **What's remembered:** which emails and videos already called you, kept as hashes in
  `Data\alerts_state.json` (no subjects, senders or titles).
- **What's encrypted:** alerts waiting for AURORA to start, in `Data\alerts_pending.bin`.
- **What's logged:** only that a check ran or failed, never what was found.

## How it was checked (2026-11-22)

Two independent reviews (four plus two reviewers) went over the code before it was installed.
They found, and the fixes cover:
- **The sender check could be faked** in three ways: a second verification header lower down, a
  "pass" for another domain, and "dmarc=pass" hidden in the sender's own address.
- **The meeting and offer rules were too broad or too narrow:** shopping and social mail rang, and
  single words hid real mail.
- **Alerts found while AURORA was closed could be lost** if the phone link came up late, and the
  helper and AURORA could overwrite each other's record.
- **Raising the view threshold** didn't call again.

Each one now has a test in `Tests/test_alerts.py` (41 tests).
