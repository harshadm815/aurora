# Health tracking on the phone

Phone app 0.13.0 and AURORA 0.59.0. It's off until you switch it on. Everything here is an
estimate for noticing habits, not a medical measurement.

## What it tracks

| What | How | Needs |
|---|---|---|
| Steps | The phone's step-counter chip, read every 15 minutes and filed into hourly totals | "Physical activity" permission |
| Screen time | When the screen was on (Android's own record) | "Usage access" |
| Sleep (estimate) | The longest stretch between 20:00 and 12:00 when the phone was left alone (see below) | "Usage access" and steps |
| A walk suggestion (optional) | Between 09:00 and 21:00, after two hours with under 100 steps while you're using the phone, at most every two hours | Off by default |

**Usage access:** AURORA reads only three kinds of events: screen on, screen off and unlock. It
never reads which apps you use.

**How sleep is estimated:** a stretch counts as awake when any of these happens:
- the phone is unlocked;
- the screen stays on for 3 minutes or more;
- you take more than 60 steps in an hour.

The longest stretch without any of those counts as sleep if:
- it lasts at least 3 hours;
- it covers part of 02:00 to 05:00, so a morning with the phone left on a desk isn't taken for sleep.

It's worked out once the night is over (at 12:00), and shows as "not worked out yet" until then.

**When the phone forgets to record "screen off":** your OPPO sometimes doesn't record the screen
turning off. On 19–20 Nov Android logged it as "on" from 19:50 to 04:59. So AURORA treats things
like this:
- a new "on" ends the stretch before it;
- the lock screen appearing counts as off;
- a screen-on stretch is capped at 10 minutes without an unlock and 2 hours with one.

The cost: an unbroken session of more than 2 hours, like a film, counts as 2 hours of screen time.
And when "off" goes missing, the evening end of a night's sleep can be early, at the 2-hour cap
after your last unlock.

**What it can't measure:**
- **Lying awake** without touching the phone counts as sleep.
- **Using another device** in bed, such as a TV or laptop, also counts as sleep.
- **Steps without the phone** aren't counted (it has to be with you).

Heart rate and blood oxygen still come from the fingertip sensor on the PC (the Health tool).

## Switching it on (on the phone)

1. Control → **Health** → **Track steps, sleep and screen time**, then allow "Physical activity".
2. **Open Usage access**, then find AURORA in the list and allow it. That's needed for sleep and
   screen time.
3. Optional: **Suggest a short walk after two still hours**.
4. **Share with AURORA on my PC** is on by default. It lets Chat on the PC answer.

The **Health today** card on Home shows today's steps, last night's sleep and screen time. Tap it
for the last 7 days.

## In Chat (on the PC or the phone)

- "How many steps did I take today?" / "How far did I walk?"
- "How did I sleep?" / "My sleep this week"
- "What's my screen time?"
- "How active was I this week?" (all three)
- "Forget my health data" deletes the PC's copy. AURORA asks first.

## Where it's kept

- **On the phone:** 30 days (Control → Health → Delete removes it).
- **On the PC:** 60 days, encrypted with Windows' per-user encryption (`Data\phone_activity.bin`,
  never in git).
- **Sending:** the phone sends the last 14 days when it syncs, and only if something changed.
- **Logs:** neither side's log ever records numbers.
