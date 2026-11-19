# Call screening on the phone

Phone app 0.12.0. It's the phone-only part of the communications plan (Approach A), as far as
Android 10 lets an ordinary app go.

## What it does

- **While your phone rings:** AURORA texts the caller asking what the call is about. Your family
  contacts (the list in Control → Call screening) aren't texted. A notification shows who's calling
  and that AURORA asked.
- **When they reply** within an hour, their words appear in that notification and in Control →
  Call screening → Recent calls. A reply is only shown, never acted on.
- **When you don't take a call** (missed or declined) from someone in your contacts, AURORA texts
  them that you'll talk to them when you're free. Unknown numbers don't get this text.

## What it doesn't do

- **It never answers, hears or records a call.** Android lets only the phone maker's own apps do
  that.
- **Every text says it's from AURORA, an automated assistant.** If you edit that out, "AURORA
  (automated):" is put back in front.

## Limits (to keep it cheap and quiet)

- One text of each kind per number per day.
- At most 30 texts a day.
- Indian mobile numbers only. Landlines, 140-series telemarketing, foreign, hidden and sender-ID
  numbers aren't texted.
- They're ordinary SMS from the SIM the call came in on, so your plan's SMS charges apply.

## Switching it on

1. Phone app → Control → Call screening → **Text callers and tell me who's calling**.
2. Android asks for five permissions:
   - phone state;
   - call log (Android 10 gives the ringing call's number only with it);
   - contacts;
   - send SMS;
   - receive SMS.

   It stays off unless all five are allowed.
3. **Add a family contact** for each person who should never be asked why they're calling.
4. Optional: **Change the texts**.
5. Keep "Stay connected in the background" on. On ColorOS, also allow AURORA's auto launch, so
   Android wakes AURORA when a call comes.

## How it works

- Android 10's call-screening role isn't used: on Android 10 it's never given calls from numbers in
  your contacts, and the missed-call text is for contacts.
- Instead, AURORA listens to Android's own "phone state" broadcast:
  - ringing, with the number;
  - answered;
  - idle.

  Ringing then idle without being answered counts as not taken.
- It also listens to the "SMS received" broadcast, to catch replies.
- Both broadcasts come only from the system (`Screening.kt`, `CallRules.kt`).
- A second caller during a call (call waiting) isn't seen.
- The phone keeps a list of the last 7 days, at most 40 calls, in Control. There's a **Clear this
  list** button.
- Android's log gets no numbers, names or text.
