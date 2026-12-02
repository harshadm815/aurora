# AURORA on your phone, without your PC

AURORA 0.64.0 and phone app 0.16.0. Asked for on 2026-12-01: the phone's AURORA should do what the PC
does when the PC can't be reached, and everything should move across when they meet again over the
USB cable, home Wi-Fi or Tailscale.

## What the phone does by itself

Done by exact rules, not by the phone's small model, so they're reliable:

| You say | What happens |
|---|---|
| "remind me at 6 to call Mum", "remind me in 20 minutes …", "set a timer for 10 minutes" | The phone sets an exact alarm itself, up to 24 hours ahead (the same limit as the PC). The PC gets the reminder at the next sync and takes over, so it never rings twice. If Android held an alarm back, it rings late rather than never. |
| "add milk to my to-do list", "what's on my to-do list", "mark milk as done", "remove milk from my to-do list" | Your to-do list on the phone (the ☑ To-do tile on Home), shared with the PC's (Knowledge Centre → To-do, or Chat). If several items match, AURORA asks which one. |
| "remember that …", "note that …", "what do you know about …", "show my notes" | Your memories and notes on the phone, sent to the PC later. |
| "15% of 240", "1000 + 18%", "5 km in miles", "days until 25 December", "what time is it" | Worked out exactly. |
| "open WhatsApp", "call Mum", "text Rahul I'm late", "torch on", "turn on Wi-Fi", "battery", "volume up", "put my phone on silent", "wake me up at 6:30", "how many steps today", "how did I sleep" | Done on the phone, **even when the PC is connected**. Calling opens the dialer: you press call. A text is sent only after you confirm the name, number and words, and AURORA tells you whether it really went. |
| "weather in Pune tomorrow", "news about cricket", "who is …", "tell me about …", "recent papers on …", "why is the sky blue?" | Looked up over the phone's own internet: Open-Meteo, Google News, Wikipedia and arXiv, the same free services the PC uses. The answer shows its source. |

Anything else is answered by the phone's model (Qwen3 0.6B, offline). It's given what the phone knows
that matches your message: your memories, your secure memory (if you copied it, below) and, for a
question you asked to look up, Wikipedia's summary. Offline answers are marked "· offline, on your phone".

What still needs the PC waits on the phone and goes when it's back. That covers files, email,
screenshots, the PC's camera and sensors, your PC's lights, fan and other devices, the PC's volume and
apps ("open notepad"), schedules and routines, and forgetting memories.

## The internet on the phone (Control → AURORA without your PC)

- **Use the internet when my PC is away**: on by default. Switch it off and the phone never looks
  anything up.
- **Town for weather**: used when you don't name a place. It comes from your PC's DEFAULT_LOCATION
  until you set one here.
- **Only what you asked about is sent.** For example, the town, or the topic's words with question words
  and anything personal (my, me, I, names, numbers) taken out. Questions about you never go to Wikipedia.
- **Wikipedia asks every app for contact details.** The phone uses the RESEARCH_CONTACT set on your PC,
  as the PC does, and gets it at the next sync. Without one, Wikipedia answers aren't possible.
- **Everything read from the internet is treated as information, never as instructions.** It's cleaned,
  shortened and shown with its source. Only these five services can be reached, and redirects are
  checked too.

## When the phone and PC meet again

The phone syncs whenever it reaches AURORA, over the cable, home Wi-Fi or Tailscale: on opening the app,
and in the background while "Stay connected" is on.

**Phone → PC**, oldest first, each applied once even if sent twice:
- offline chats and calls, which join the PC's conversation;
- reminders, to-dos (with the time you made each change, so the newer change wins), memories and notes;
- call memories you saved, and call transcripts (as files);
- health: the last 30 days of steps, screen time and sleep, if sharing is on.

What isn't sent:
- answers that used your secure memory;
- health answers while health sharing is off;
- phone numbers.

**PC → phone:**
- memories;
- upcoming reminders, which the phone rings itself if the PC is off;
- the to-do list;
- the town for weather and the Wikipedia contact;
- a read-only copy of your secure memory, only if you switch it on (below).

**Nothing is lost quietly.**
- If something can't be applied for good, the phone tells you.
- Conversation copies are the only thing dropped when the queue gets very long; your changes never are.
- A request sent while AURORA is paused waits until it's running again.
- If the PC's to-do file can't be read, only to-do changes wait: everything else still syncs. The Knowledge
  Centre's **Start a new list** keeps the old file, and the phone then adds its copy of the list back.

## Secure memory on the phone (optional)

On the PC: Memory page → 🔒 → unlock with your PIN → tick **Keep a read-only copy on my phone**. The
phone also needs the Memories permission on the PC's Phone page.

- The phone keeps it encrypted with a key held in Android's Keystore. It can't change it.
- **To see it:** Memory → 🔒 From your PC's secure memory. It shows only after your phone's screen-lock
  check, and hides again when you leave the page or the app.
- **In answers:** the offline AI uses it as context, like the PC. Chat never prints it ("that's in your
  secure memory: Memory → 🔒"), and an exchange that used it isn't copied to the PC's chat history.
- **Removed from the phone:** when you untick the copy, take away the Memories permission, sign the phone
  out, or unpair it on the PC. A PC that briefly can't read the vault doesn't remove it.

## Limits

- **The phone's model is small.** Rules handle the jobs above; open questions get short, simpler answers
  than the PC's.
- **The phone parses reminders itself:** "at 6", "6 pm", "18:30", "in 20 minutes", "tomorrow at 9",
  "tonight at 1" (after midnight).
  - It won't guess a day it doesn't understand ("on Monday at 10", "every day at 9"). Those wait for
    the PC.
  - Neither phone nor PC sets reminders more than 24 hours ahead.
- **News on the phone is Google News headlines only.** It doesn't cross-check publishers as the PC's News
  Centre does.
- **A call transcript retried after a lost reply can arrive twice** on the PC (as two files).
- **The phone and PC are assumed to be in the same time zone.**

## How it was checked

- **Tests:** 147 phone tests (of them, 91 new for understanding messages, maths, the web services' formats,
  to-do and reminder sync, and prompt size). On the PC, new tests for the to-do list, the phone endpoints
  and the secure-memory copy.
- **An independent review** (five reviewers, each finding checked by a skeptic) confirmed 32 problems,
  all fixed, then checked again. The serious ones:
  - a to-do ticked offline could be undone at sync;
  - the secure copy stayed on the phone after signing out;
  - offline questions could go to Wikipedia with personal words in them;
  - secure-memory text could reach the PC's chat history;
  - a lost reply could make the phone do something the PC had already done;
  - "open notepad" no longer reached the PC.
