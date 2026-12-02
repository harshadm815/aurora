# Changelog

## 0.64.0 and phone app 0.16.0: AURORA on your phone without your PC (2026-12-02)

### Added
- **The phone does PC jobs itself when the PC can't be reached:** reminders and timers (it rings them),
  to-dos, memories and notes, exact maths, conversions and dates, and the internet (weather, news,
  Wikipedia, arXiv over the phone's own data; Control → "AURORA without your PC").
- **Phone tools, connected or not:** open apps, call (the dialer opens), text (after you confirm), torch,
  Wi-Fi/Bluetooth panels, battery, volume and silent, wake-up alarms, steps and sleep.
- **A to-do list** on the PC (Chat, Knowledge Centre → To-do) and the phone (☑ To-do), kept in step.
- **Two-way sync** over the cable, home Wi-Fi or Tailscale: offline chats, calls, reminders, to-dos,
  memories, call notes and transcripts, and 30 days of health go to the PC; memories, reminders, to-dos and
  (only if you tick it while unlocked) a read-only, encrypted copy of your secure memory come to the phone.
- See `Docs/PHONE_ON_ITS_OWN.md`. Reviewed independently; 32 findings fixed and checked again.

## 0.63.0 and phone app 0.15.0: Secure memory, emotions, Look (2026-11-23)

### Added
- **Secure memory** (Memory page, 🔒):
  - only you add, change or delete, with your PIN;
  - AURORA reads it, never changes it;
  - encrypted, and locks after 5 minutes without use.
- **Emotions** (Settings → Emotions): from your words, your voice on calls, and your face in pictures
  of you. Only AURORA's tone changes; nothing about feelings is stored or logged.
- **Look on the phone:** a photo or selfie is read by AURORA on the PC (objects, text, your expression
  for a selfie), or offline on the phone with ML Kit (text). The photo's text is quoted as data when
  you ask AURORA about it.
- "How do I look?" in Chat uses the PC camera and reads one face.
- See `Docs/SECURE_MEMORY_EMOTIONS_LOOK.md`. Reviewed independently; 12 findings fixed or stated as
  limits.

## 0.62.0: Self-development (2026-11-22)

### Added
- **AURORA improves its own code with Claude Code** (Develop page, or "change your code so that …" in
  Chat, which asks first). See `Docs/SELF_DEVELOPMENT.md`.
  - **Nothing AURORA writes runs before you've read it.** Claude Code works restricted (read and edit
    only) in a separate copy outside the AURORA folder.
  - **The fence is checked on the real change:** protected areas, git control files, files git ignores
    and links are all refused. Then the commit you'll read is recorded and the copy deleted.
  - **A capability scan** marks lines to read closely.
  - **On your "Test and apply":** the tests run on a fresh copy of exactly that commit, with results
    from a report outside it and a tripwire on protected files and git's settings. Then exactly that
    commit is merged.
  - **Documentation-only changes** may apply themselves if you tick that.
  - **Rebuild and restart** from the page.
- **AURORA suggests fixes** for errors that keep recurring in its log (at most 2 a day; they wait for
  your OK). They're built from fixed wording, so log text can't inject instructions.
- **Reviewed in three adversarial rounds before release,** plus one real end-to-end run (details in
  the doc).

## 0.61.0 and phone app 0.14.0: Emergency calls (2026-11-22)

### Added
- **AURORA rings your phone when something needs you** (Settings → Emergency calls). See
  `Docs/ALERTS.md`.
  - **Email:** meetings or money only. Offers, subscriptions and possible scams never call, and money
    emails need Gmail's DKIM/SPF pass.
  - **YouTube:** a video or the channel crossing 10,000 views, using an API key (no 7-day sign-in).
  - The phone rings with AURORA's call screen, and the call opens with what happened.
  - At most one call per 10 minutes. Alerts together share a call; the rest are notifications.
  - **While AURORA is closed,** the phone helper keeps checking and starts AURORA to ring you.
  - **Test call** and **Check now** buttons.

## 0.60.0: Voice Studio (2026-11-21)

### Added
- **Voice Studio** page: voiceovers from a script with Kokoro-82M (Apache 2.0, commercial use
  allowed), offline. See `Docs/VOICE_STUDIO.md`.
  - 41 voices in 7 languages, including American and British English and Hindi.
  - Speed, pauses from line breaks, blank lines and `[pause 2s]`, and a preview of the first two
    sentences.
  - WAV export to `Documents\Voiceovers`, with a `.licence.txt` record next to each file.
  - Kokoro runs in its own process (`--voice-studio`), loaded once while the page is in use.

## 0.59.0 and phone app 0.13.0: Health tracking on the phone (2026-11-20)

### Added
- **Phone: steps, screen time and a sleep estimate** (Control → Health, off until you switch it on).
  See `Docs/PHONE_HEALTH.md`.
  - Steps come from the step-counter chip, read every 15 minutes.
  - Screen time and sleep come from screen on/off and unlock events only, never which apps you use.
  - Sleep is the longest quiet stretch of the night that covers part of 02:00–05:00.
  - A **Health today** card on Home, with 7 days on tap.
  - An optional walk suggestion after two still hours in the day.
- **PC: Chat answers from the phone's numbers.** For example, "how many steps today?", "how did I
  sleep?", "what's my screen time?", "how active was I this week?".
  - The phone sends its days through the new `POST /api/health/days`. They're checked and kept
    encrypted for 60 days.
  - "Forget my health data" deletes them, after asking.

## 0.58.2: Reconnect reminder for Gmail's 7-day sign-in (2026-11-20)

### Added
- AURORA knows when Google will end the Gmail sign-in: 7 days after connecting while the project is
  in Testing, or Google's own date when it gives one. Settings → Gmail shows the date.
- A Windows notification the day before, and once more if it has ended. Clicking it signs in again
  in the browser with the same permissions. Settings → Gmail → **Reconnect…** does the same.

### Changed
- The Google project stays in Testing. Publishing it was tried: Google requires a public home page
  and privacy policy (now on GitHub Pages), and then blocked the Gmail sign-in, because an
  unverified app may not use Gmail access. See `Docs/GMAIL_SETUP.md`.

## Phone app 0.12.0: Call screening (2026-11-19)

### Added
- **Call screening** (Control → Call screening, off until you switch it on). See `Docs/CALL_SCREENING.md`.
  - While the phone rings, AURORA texts the caller asking what the call is about. Family contacts
    you pick aren't texted.
  - The caller's reply is shown in a notification, never acted on.
  - A missed or declined call from a contact gets a text that you'll talk to them when you're free.
  - Every text says it's from AURORA, an automated assistant.
  - Limits: one text of each kind per number per day; Indian mobile numbers only; at most 30 a day.
  - AURORA never answers, hears or records calls.

## 0.58.1 — Tidier reply drafts (2026-11-19)

### Changed
- Reply drafts get their punctuation and capitals tidied, without changing your words: "i" → "I",
  missing apostrophes ("dont", "im", "cant", "ill check" → "don't", "I'm", "can't", "I'll check"),
  a capital at the start of each sentence and on weekdays and months, one space after commas and
  full stops and none before them, "!!" and ".." reduced to one, a comma after an opening "yes" or
  "thanks" before a new clause, and a question mark when the sentence is a question. Email
  addresses, links, numbers and times are left exactly as typed; ambiguous words ("its", "may",
  "ill" on its own) aren't guessed at.

## 0.58.0 — Email replies, one yes per email (2026-11-18)

### Added
- **Replies** ("reply to email 1 saying I'll attend the meeting", "reply to Alex saying thanks"):
  drafted from your own words, shown in full (recipient, subject, text) and sent only after your
  yes to that exact message ("yes" or "yes, send it"); anything else sends nothing. "change the
  reply to: …" makes a new draft that needs a new yes; a yes to an older draft is refused.
- Two locks: AURORA's `email.send` permission (the new GmailReply tool) and Google's send
  permission (Settings → Gmail → Allow replies…). No attachments. A Reply-To at another domain (a
  phishing sign) is shown and not used.
- Audit trail `Data\email_audit.jsonl`: drafted, approved, sent, refused, failed (who, when,
  Gmail's id, a fingerprint of the text; never the text). The end-of-day report counts replies
  really sent and drafts not sent.

### Fixed
- "change the reply to: see you at 10" was taken for a device command.

## 0.57.0 — End-of-day email report, on the PC and the phone (2026-11-17)

### Added
- **End-of-day email report** (Settings → Gmail): at the time you choose, AURORA reads today's mail
  and prepares a report: what came (by category, unread), the important emails, meetings, what's
  asked of you, deadlines found, conversations waiting for your reply, anything possibly suspicious,
  and tomorrow's priorities. Made when the time has passed and AURORA runs (also after the PC wakes
  up later that day); never twice. "Make it now" in Settings, or "email report" in Chat.
- Announced on this PC (notification), your phone (app 0.11.0: notification, a Home card and the full
  report), or both. The phone sees it only with the new **Email report** permission on the Phone
  page (off until you allow it); the phone's notification carries only the headline.
- Honest about what AURORA can't see: replies are listed as not available (AURORA can't send email
  yet), and dates and requests are marked as found in the text.
- The latest report is kept encrypted (DPAPI), like the Gmail sign-in.

## 0.56.0 — Gmail Assistant, read-only (2026-11-17)

### Added
- **Gmail Assistant** (Docs/GMAIL_SETUP.md, plan in Docs/COMMUNICATIONS_PLAN.md): connect in
  Settings → Gmail; Google's sign-in opens in your browser (AURORA never sees your password),
  read-only permission only, OAuth with PKCE, tokens encrypted with Windows' per-user encryption
  (DPAPI), Disconnect revokes access at Google. Everything goes through the internet gate.
- In Chat: "check my Gmail", "today's important emails", "unanswered emails", "find the email
  about …", "summarise email 2". Sorting uses Gmail's labels then rules; possible phishing is
  flagged with reasons (failed SPF/DKIM/DMARC, look-alike senders, mismatched links, pressure about
  accounts or payments), never as a verdict. Dates, deadlines and requests are shown as "found in
  the email". Email contents are never followed as instructions.
- New permission `email.read`; the Gmail component gets only `network` and `email.read`.

### Fixed
- A News test that depended on today's date.

## 0.55.1 — The offline AURORA answers four times sooner (2026-11-16)

### Changed
- The phone's model keeps what it has already read (its instructions and
  the conversation so far) and reads only your new message; its own
  answers go back into the next prompt exactly as it wrote them, so
  nothing has to be read twice. While the PC is away it also gets ready in
  advance (when Chat finds the PC unreachable, and while an offline call
  greets you). Measured on the phone: first words after 0.7-1.0 s instead
  of 4.3 s; a short answer in 1.7-2.7 s; writing speed unchanged (11-13
  pieces a second).

## 0.55.0 — AURORA on the phone itself (2026-11-16)

### Added
- **Offline chat on the phone** (app 0.10.0): when the PC can't be
  reached, the phone's own model answers (Qwen3 0.6B, Apache 2.0, run by
  llama.cpp b12414 built into the app). Answers appear as they're written
  and are marked "offline, on your phone". Measured on the Snapdragon 665:
  model loads in 2.5 s, first words after about 4 s, then about 12-13
  pieces a second. Requests only the PC can do (reminders, devices, files,
  the web, memories) still wait for the PC.
- **Offline calls**: Vosk hears you on the phone (the same small English
  model as the PC, copied over the cable), the phone's model answers,
  Android's voice speaks; talking over AURORA stops it, "goodbye" ends it.
- **The PC learns what was said offline**: `POST /api/history/import`
  adds the phone's offline exchanges to the shared conversation (once
  each) without asking AURORA again; they show in Chat as "phone, offline".

### Changed
- **Calls you start from the phone no longer go through Android's call
  service**: OPPO's ColorOS began refusing them ("Call not sent", no reason
  given). The app opens the call screen itself and connects to the PC, or
  to the offline AURORA when the PC can't be reached; earpiece or speaker.
  AURORA calling you still rings through the call service (works over the
  lock screen).

## 0.54.0 — The phone starts AURORA; the phone on its own (2026-11-15)

### Added
- **Call AURORA even when it's closed on the PC**: "Let my phone start
  AURORA when it's closed" on the Phone page runs a small helper (no
  window) from Windows sign-in and whenever AURORA quits. It answers only
  your signed phone, and only "is AURORA running?" and "start AURORA"; it
  starts AURORA in the notification area and steps aside. The app's Call
  then starts AURORA first and calls as soon as it's ready; Home and
  Control offer **Start AURORA**. A paused AURORA is resumed the same way.
- **The phone keeps working while the PC is away** (app 0.9.0):
  - reminders ring from the phone itself (Android alarms, 30 s after
    they're due unless the PC announced them first; never twice), also
    after the phone restarts;
  - messages typed in Chat wait on the phone (⏳) and go to AURORA when
    the PC is back, in order; replies come as notifications;
  - memories can be read from the phone's copy and added, changed or
    deleted offline; the changes go to the PC when it's back;
  - snoozing a reminder offline is passed on later.
- **Sync** whenever the phone reaches AURORA: the phone's changes first
  (each applied once, even if sent twice; when both sides changed a
  memory, the newer change wins), then fresh memories and reminders.

## 0.53.0 — AURORA Call and a redesigned phone app (2026-11-15)

### Changed
- **The phone app is redesigned** (app 0.8.0) with five sections in a
  bottom bar: **Home** (the animated AURORA core, greeting, connection,
  model, coming up, recent, quick actions, a big Call button), **Chat**
  (typed conversation: bubbles, code blocks, copy, attach a file, clear),
  **Call**, **Memory** (search, categories, add, edit, delete) and
  **Control** (desktop status, CPU and RAM, services, pending reminders,
  notifications, this phone, commands, phone settings, dark or light
  theme). Drawn in code in AURORA's navy and cyan, matching the Command
  Centre.
- **Hold-to-talk is gone from Chat**: speaking to AURORA is now a call.

### Added
- **AURORA Call**: a full-screen call with the core showing what AURORA is
  doing (connecting rings, listening waves that follow your voice, a
  pulsing net while thinking, a waveform while speaking, muted,
  reconnecting, disconnected), the duration, a waveform, an optional live
  transcript, Mute, audio output (earpiece, speaker, Bluetooth or wired
  headset), End, and a landscape layout. If the link drops, the call
  reconnects once by itself.
- **After the call**: what AURORA said, tasks you asked for, open
  questions, the transcript, and a choice of what to save to AURORA's
  memory (nothing is saved unless you pick it) or to save the transcript
  to the PC. Over the lock screen it shows nothing from the call until
  you unlock.
- PC side: `POST /api/memories` (add), `/api/memories/edit`,
  `/api/memories/delete` (all need the phone's "Memories" permission),
  `POST /api/clear`, `POST /api/control` (pause, start, stop speaking
  only), services and the phone's permissions in `/api/status`.

## 0.52.0 — A Phone page of its own (2026-11-15)

### Changed
- **📱 Phone** is now its own page in the sidebar instead of a panel in
  Settings: Connection (with one line each for USB, Wi-Fi and away from
  home), Your phone (pairing, permissions, Disconnect), Do (call, send a
  file) and Recent activity. Settings keeps a pointer to it.
- AURORA notices Tailscale installed while it is running (at the next
  network check) instead of only when the phone service starts.

## 0.51.0 — Away from home, and a security review (2026-11-15)

### Added
- **Away from home through Tailscale**: once Tailscale is on the PC and the
  phone (same account), "Set up away from home" in Settings → Phone makes
  AURORA reachable from your own Tailscale devices only (`tailscale serve`,
  never `funnel`). The phone (app 0.7.0) learns the address and uses it
  when the cable and home Wi-Fi aren't there. The status line says what
  Tailscale is doing.
- The phone reconnects as soon as it joins a network instead of waiting up
  to a minute.

### Security
- The share screen now asks before sending (another app could otherwise
  open it and send files to the PC), and reads only `content://` shares
  (a `file://` link could have pointed at the app's own private settings).
- Requests from web pages (with a browser's `Origin` / `Sec-Fetch-Site`
  header) are refused; each phone listener keeps at most 16 connections.
- File names from the PC are cleaned on the phone as well.
- Full review in Docs/ANDROID_APP.md ("Security review").

## 0.50.0 — Files between the phone and the PC (2026-11-14)

### Added
- **Share to AURORA** from any app on the phone (app 0.6.0): "AURORA (PC)"
  in the share menu sends photos, documents or anything else (up to 20 at
  a time, 500 MB each) to **Documents › From phone** on the PC. Shared
  text becomes a .txt file. A file with the same name is never
  overwritten: the new one is "photo (2).jpg". The PC shows a tray notice.
- **Send a file to my phone…** in Settings → Phone: the phone saves it in
  **Downloads › AURORA** and shows a notification that opens it.
- Safety: the phone signs each file's SHA-256 with its key, and the PC
  keeps the file only if every byte matches. File names can't reach
  outside the folder (no `..\`, reserved or hidden names). Received
  files are marked as coming from another device, as browser downloads
  are, and nothing is opened or run. A file from the PC is fetchable only
  by a random id for one hour, and only files you picked are offered. The
  access log notes "file received/sent", never the name. Neither side
  fills its disk (500 MB stays free on the PC).
- PC side: `aurora/mobile/files.py`, `POST/GET /api/file`.

## 0.49.0 — The Calling Agent (2026-11-14)

### Added
- **Call AURORA** from the phone (📞 in the app, app 0.5.0) and talk
  hands-free: AURORA listens, answers aloud, and stops when you talk over
  it. "Goodbye" ends the call.
- **AURORA calls you**: "📞 Call my phone" in Settings → Phone, or
  reminders that ring as a call (an option in the app). The phone rings
  like a real call, also over the lock screen; answer to talk.
- Calls use Android's own call system (earpiece, speaker, Bluetooth, echo
  cancellation) but never the phone network: they go to AURORA on your PC
  over the same signed, encrypted link. Nothing is recorded; the access
  log notes only that a call happened and how it ended.
- PC side: `aurora/mobile/call.py` (turn-taking, interruption) and
  `GET /api/call`; the speech models load while AURORA rings you.

## 0.48.0 — Talk to AURORA from the phone; reminder alarms (2026-11-14)

### Added
- **Hold to talk** in the phone's Chat (app 0.4.0): the recording is
  recognised on the PC (Vosk, nothing saved, no cloud), and AURORA's
  answer is spoken on the phone in its Piper voice.
- **Reminder alarms on the phone**: sound and vibration through the alarm
  volume, a full-screen reminder over the lock screen with Done and
  "Remind me in 10 minutes", and AURORA saying the reminder aloud. Both
  can be switched off in the app.
- PC side: `POST /api/voice` (WAV up to a minute) and `POST /api/speak`
  (`aurora/mobile/speech.py`; models loaded on first use, freed after 10
  minutes).

### Fixed
- "Unexpected end of stream" on the phone after a pause: the app reused a
  connection AURORA had closed; it now opens a fresh one per request.

## 0.47.0 — Phone notifications and live chat (2026-11-14)

### Added
- **Reminders on your phone** as notifications when they're due, and
  AURORA's replies while the app is closed (app 0.3.0).
- **Live chat**: what you say to AURORA on the PC appears in the phone's
  Chat too.
- **Stay connected** (on by default, PC tab in the app): the phone keeps
  the connection open in the background, reconnects by itself and after a
  restart. Lock-screen notifications hide their content.
- PC side: `GET /api/events` (long polling, `aurora/mobile/events.py`),
  signed like every other request (the query included).
- The phone's Today lists reminders that already went off today ("Earlier
  today") as well as the ones coming up; before, a reminder disappeared
  from it once it had been shown.

### Changed
- The build script moves the old build aside in one step before replacing
  it; if something still uses it, nothing is touched (deleting it file by
  file could leave half a build that won't start).

## 0.46.0 — The AURORA Android app (2026-11-14)

### Added
- **The AURORA app for Android** (`android/`, app 0.2.0): pair once, then
  Chat (the same conversation as the PC), Today (briefing and reminders),
  PC status and Memories, and sign out. It finds the PC over the USB cable
  or the home Wi-Fi by itself.
- **Only your phone**: one phone can be paired, only over the USB cable
  and with the code from Settings → Phone. The phone makes a signing key in
  Android's Keystore that never leaves it; the PC refuses any request not
  freshly signed by it (a copied key or a recorded request doesn't work).
- **Home Wi-Fi** (Settings → Phone, off until ticked): HTTPS with AURORA's
  own certificate, which the phone pins at pairing; only while the PC is
  on a network you marked as home.
- **Automatic USB link**: AURORA sets up `adb reverse` when the phone is
  plugged in (needs Android Platform Tools on the PC).

### Changed
- The 0.45 phone web app is retired (a browser can't keep a key the PC
  can trust); phones paired with it are disconnected.
- New dependency: `cryptography` (signatures and the Wi-Fi certificate).

## 0.45.0 — Mobile Companion, first milestone (2026-11-14)

### Added
- **AURORA on your phone** (Settings → Phone, off until switched on):
  chat (the same conversation as the PC), today's briefing, reminders,
  your memories (if allowed) and the PC's status, in a web app you add to
  the home screen.
- The server runs on this PC only (127.0.0.1:8765); Tailscale carries it
  to your phone with HTTPS. Phones pair with a one-time code, get their
  own key (only its hash is stored), and can be disconnected from either
  side. Approving actions and seeing memories are per-phone permissions,
  off by default. An access log records which phone used what, never
  what was said.
- Phone messages appear in Chat on the PC.

### Changed
- The build script asks the Wake Engine helper to quit and refuses to
  replace a build that is still running (`--into` builds elsewhere).

## 0.44.0 — Voice conversations and briefings (2026-11-14)

### Added
- **Conversation mode** (Chat → 🗣 Conversation, and every wake): AURORA
  answers aloud and listens again, until you say "that's all" or
  "goodbye", stay quiet for a few seconds, or press Stop.
- **Briefing** ("give me my briefing", "brief me", "what's on today"):
  today's and overdue reminders, today's scheduled tasks and the latest
  research session from the last two days, from AURORA's own records.
- **Waking offers a briefing** when something is due today ("I'm awake.
  You have two reminders today. Would you like a briefing?").
- **Spoken reminders** (Settings → Voice, off by default).

### Changed
- The Wake Engine no longer lists "wait up" as a sound-alike: it took 3
  of 30 real "wake up"s from the Piper voice. Now 30/30 are recognised
  and false activations stay at 0/30.

## 0.43.1 — Settings save themselves (2026-11-14)

### Fixed
- **Settings weren't saved unless you scrolled to the bottom and pressed
  "Save settings"**, although the page said changes apply immediately.
  Now every change saves itself a moment after you make it (the
  personality after you stop typing, and anything still waiting when you
  leave the page); "✓ Saved" appears next to what you changed and at the
  top of the page. A model name Ollama doesn't have is not saved (the
  rest is), with a warning saying why.
- The Wake Engine's "wake" request could arrive as a plain "show" (the
  window came forward but didn't greet or listen). It now has its own
  local socket, so the request can't be misread.

## 0.43.0 — Wake Engine (2026-11-13)

### Added
- **Wake Engine** (`aurora/wake/`, Settings → Wake Engine, off until you
  switch it on): hold Right Ctrl (or Space) and say "Wake up"; AURORA
  starts or comes forward, says "I'm awake. How can I help you?" and
  listens. A small helper watches for the key (measured: ~35 MB, 0 % CPU
  while idle); the microphone opens only while the key is held, with a
  beep and an on-screen panel, and closes when the phrase is heard, the
  key is released or another key is pressed.
- The wake phrase can be changed; sound-alikes are recognised separately,
  which removed the false activations measured with synthetic voices.
- The Command Centre accepts `--wake` and a "wake" message from another
  launch; the helper can start with Windows (your choice).

### Changed
- Kokoro and the voice comparison samples were removed; Piper stays.

## 0.42.0 — Natural voice: Piper (2026-11-13)

### Added
- **Piper**, a natural-sounding neural voice that runs on this PC, is now
  AURORA's default voice (Settings → Voice → Voice engine). Measured here:
  about 5 times faster than real time, the first sentence ready in about
  0.4 s, ~255 MB of memory while speaking. The next sentence is made while
  one plays; Stop and barge-in cut it off within about 0.1 s.
- If Piper or its voice file is missing, AURORA says so and uses the
  Windows voice instead.
- The voice is loaded in the background at start-up when spoken replies
  are on, so the first spoken reply doesn't wait.

### Notes
- Piper (piper-tts 1.8.0) and its pronunciation library espeak-ng are
  GPL-3.0; the voice (LJSpeech) is public-domain data. Kokoro-82M was
  also measured and was too slow on this laptop (about 2 times slower
  than real time).

## 0.41.0 — Voice Engine: providers, words while you speak, pitch (2026-11-13)

### Added
- **Speech providers** (`aurora/voice/providers.py`): one interface for
  speech recognisers and voices. Vosk and Windows SAPI are the first two;
  the Command Centre and the terminal ask for "the recogniser" and "the
  voice" from settings (`VOICE_RECOGNISER`, `VOICE_SYNTHESISER`). A
  provider that works outside this PC is refused unless
  `VOICE_ALLOW_EXTERNAL` is on (off; none is built in).
- **Words while you speak**: Chat and the Dashboard show what AURORA has
  heard so far while you're talking.
- **Pitch** for the Windows voices (Settings → Voice, -10 to 10).
- Blueprint for the Voice Engine, Wake Engine, Mobile Companion and
  Calling Agent (Docs/VOICE_WAKE_MOBILE.md): what exists, what's missing,
  what this laptop can run, open decisions and the order of work.

## 0.40.0 — Performance mode, voice waveform, Connections (2026-11-12)

### Added
- **Performance mode** (Settings → Interface): lighter graphics while the
  PC is busy. The AI core is still while Ready and runs at 5 frames a
  second while busy; the waveform redraws at most 5 times a second; pages
  don't fade. Automatic (default) after 6 seconds of CPU above 85 % or
  RAM above 92 %, off again after 6 seconds below 65 % / 88 %; or Always
  on / Off. The Dashboard says when it's on and why.
- **Voice waveform** under the AI core: real microphone loudness while
  listening, a moving pattern while speaking, still otherwise.
- **Connections** on the Dashboard: internet access and the services
  allowed this session, the Browser's open tabs, research projects and
  the latest session.

### Changed
- The Dashboard's Coming up and Recent activity are two tabs of one
  panel, so everything fits a 1366 × 768 screen.

## 0.39.0 — Browser and Documents redesign (2026-11-12)

The Dashboard is unchanged. See the Browser and Documents rows in
Docs/COMMAND_CENTRE.md.

### Added
- **Documents page**, laid out like Windows File Explorer: Home (favourites,
  recent, places), Recent, Favourites and the places (AURORA Documents,
  your Windows Documents, Pictures, Videos, Music, Downloads, Desktop,
  OneDrive); toolbar (new folder, new document, cut, copy, paste, rename,
  delete, sort, view); breadcrumbs; Details, Large icons and List views;
  preview panel (pictures, start of text and PDFs, details, Open, Open
  with…, Show in Explorer, Favourite, Summarise with AURORA); context
  menus and keyboard shortcuts.
- **Smart search**: find documents by what they say (new Knowledge action
  `find`, so the Knowledge permission applies).
- File operations only inside the places, never overwriting (" (2)"),
  refusing names Windows can't use, deleting to the Recycle Bin
  (`aurora/explorer/`). AURORA still reads contents only in its own
  Documents folder.
- **Browser**: home, padlock (HTTPS / not secure / local, click for the
  sites contacted), zoom, downloads list, reading list, saved pages, full
  screen, pinned and duplicated tabs, close other tabs, restore closed
  tabs, search open tabs, reader mode in the page area.
- **AURORA panel** in the browser (hidden until opened): key sentences,
  important information (published date, author, dates, figures,
  sections, tables, links), compare open tabs, explain the selection in
  Chat.
- 28 new tests (Tests/test_documents.py, Tests/test_browser.py).

### Changed
- The browser's side panel became a left sidebar and a right AURORA
  panel; the sites list moved behind the padlock.
- Knowledge Centre keeps Research projects and Notes; its "Ask your
  documents" and "Documents" tabs are gone (the Documents page has the
  files, Smart search and summaries; Chat answers questions about your
  documents with quoted sources).
- Ctrl+1 … Ctrl+9 now include Documents (Training moved out of the nine).

### Fixed
- Renaming a file to the same name in different letter case did nothing
  (Windows paths compare equal ignoring case).

### Not done
- Tab previews and tab groups; drag and drop in Documents; page
  translation; cloud storage beyond the OneDrive folder.

## 0.38.0 — Command Centre design: AI core, top bar, new dashboard (2026-11-12)

See "Layout" in Docs/COMMAND_CENTRE.md.

### Added
- **The AI core**: an orb on the Dashboard that shows what AURORA is
  doing: ready (slow breathing), thinking (turning rings with linked
  nodes), responding and speaking (particles flowing out), listening
  (rings expanding with the voice's loudness), starting (progress arc),
  error and paused (still). Driven by a new `Backend.ai_state` that
  follows real events (message sent, first reply text, reply finished or
  failed, microphone open, speaking, paused, failed).
- **Top bar** on every page: AURORA's state, model, internet access,
  CPU/RAM, time; each opens the page behind it.
- **Round gauges** for CPU, RAM, AURORA's own memory and tools ready.
- **Coming up**: the next reminders and scheduled tasks on the Dashboard.
- **Ask bar** on the Dashboard: type, speak or choose a picture; the
  answer appears in Chat.
- Ctrl+1 … Ctrl+9 open the first nine pages.
- 10 new tests (Tests/test_command_centre_ui.py).

### Changed
- Dashboard redesigned (core in the centre, status and activity on the
  right, ask bar at the bottom); services are listed in the AI status
  card and its tooltip. The quick-access buttons are gone (the sidebar
  and Ctrl+number do it).
- Panels have a faint top-lit gradient and a lit top edge ("glass"
  without blur).
- The status bar is hidden; the top bar shows the same state.
- `settings.VERSION` is 0.38.0 (it had stayed at 0.33.0).

### Not done
- Light theme (many pages still use fixed dark colours), QML/Qt Quick
  (kept QWidgets: lower memory on 4 GB), 3D space visualisation, live
  resource graphs on the Dashboard (the System monitor has the numbers),
  a network diagram of services, a custom SVG icon set (emoji icons stay).

## 0.37.0 — AURORA Browser, first milestone (2026-11-11)

See "AURORA Browser" in Docs/BROWSER_AUDIO_VIDEO.md.

### Added
- **Browser page**: AURORA's own browser (Qt WebEngine, Chromium 140).
  Tabs (up to 6), address bar that opens addresses or searches
  (DuckDuckGo by default), suggestions from history and bookmarks,
  back/forward/reload, find in page, PDF viewer, bookmarks, and downloads
  that are asked for first and saved where you choose.
- **Ask about the page**: answers quoted from the open page's own
  sentences, with the page as the source; says so when the page doesn't
  answer.
- **Reader mode**: the article without menus, adverts, cookie banners,
  share buttons or hidden text.
- **Save to Knowledge**: the page's text as Markdown in
  `Documents/Web pages/`, with its address and date, so document
  questions can quote and cite it. Files are never overwritten.
- **History and bookmarks** on this PC only (`aurora_browser.db`): search,
  delete, clear, switch off; history older than 90 days is deleted.
- **Sites contacted**: every site the open page loaded something from,
  with other sites and blocked ones marked.
- 47 new tests, using a fake web engine (no Chromium, no network).

### Changed
- The network gate checks every browser request (internet on / ask /
  off, local network). New `gate.decide()` and `gate.record()`; services
  marked `any_host` (only the Browser) may contact any host.
- Sites can't use the camera, microphone, location or notifications.
- New requirements: `PySide6-Addons` and `PySide6-WebEngine` (6.12.0).
- Tests can't start Chromium (conftest), like the camera and microphone.

## 0.36.1 — Blueprint: Browser, Audio Lab, Video Studio (2026-11-11)

Documentation only; nothing new is built yet.

- Docs/BROWSER_AUDIO_VIDEO.md: requirements for three planned subsystems
  (AURORA Browser, Audio Lab, Video Studio), their priority order, what
  each builds on, what this laptop can and can't run, the privacy and
  consent rules, and the first milestone (basic browsing).
- README: Highlights section and MIT license.

## 0.36.0 — Universal News Intelligence (2026-11-10)

See Docs/NEWS.md.

### Added
- **News, on request only**, about any topic, place and dates, from four
  sources in parallel: GDELT (worldwide index, no key), Google News search
  (RSS), ten publisher feeds (searched on this PC, so publishers never see
  the search) and, with a key, Brave web news search.
- **Checks on every story**: publisher, publication and event dates,
  duplicates and agency copies, independent publishers, official and
  primary sources, allegations, corrections, conflicting numbers. Crime
  reports show the legal stage (investigation, allegation, arrest, charge,
  trial, conviction, acquittal), never present guilt before a conviction,
  and leave out graphic details.
- **Comparing publishers** and **Investigation Mode** (earliest report,
  timeline, official statements, legal process, corrections,
  disagreements).
- **News Centre** page: search, filters (category, place, dates, publishers),
  article cards with checks and links, saving into folders.
- Every report says what was searched, what wasn't and why, and that it
  isn't every report published; empty results are never filled in.
- 63 new tests, none using the network.

### Changed
- News requests on a schedule ("every morning show me the news", "monitor
  …") are refused with an explanation; routines with a news search can't
  be scheduled.

## 0.35.0 — Network gate (2026-11-09)

Deployment plan, stage 8.

### Added
- **One gate for every network request** (`aurora/network/gate.py`). Each
  service may contact only its own hosts (Weather → Open-Meteo, Wikipedia →
  en.wikipedia.org, arXiv → export.arxiv.org, sensors and devices → the
  address you configured); other hosts and redirects elsewhere are blocked.
- **Internet access: ask (default), on or off.** In "ask", the first
  request from each service in a session waits while AURORA asks in the
  chat, saying where it would go and what it would send.
- **Local network switch** for the ESP32 sensor hub and device controller.
- **Settings → Internet and network**, and **System → Network activity**:
  every request made or blocked this session, with time, service, host and
  outcome, never what you asked about.
- 25 new tests, including one that fails if any module creates an HTTP
  client outside the gate.

### Changed
- Weather, Wikipedia and arXiv now ask before their first request each
  session. Set Internet access to "Allowed without asking" for the old
  behaviour.

## 0.34.0 — Model interface (2026-11-09)

Deployment plan, stage 6.

### Added
- **AURORA's own models as the assistant's model.** The Brain now talks to
  `ModelSwitch`, which serves Ollama models or, for names like
  `aurora:aurora_t0_lr1e-2`, AURORA's own checkpoint through the Core
  Runtime, with no Ollama or network. AURORA's checkpoints are listed in
  Settings → Model. Loaded when first needed, unloaded on pause or when
  switching; replies stream and can be stopped. Ollama stays the default.
- Status displays (dashboard, status bar, System page, Model manager) say
  when AURORA's own model is in use instead of reporting Ollama.
- 19 new tests, including one where Ollama is unreachable and a real
  checkpoint answers.

### Changed
- `ModelUnavailableError` moved to `aurora/providers/base_provider.py`
  (still importable from `ollama_provider`).

## 0.33.1 — Learning-rate follow-up (2026-11-09)

### Added
- **Experiment architecture_lr1e-2** (20 runs): architecture_v1 repeated at
  learning rate 1e-2 → 1e-3, specification committed before running. The
  gated linear recurrence still beat attention, by 0.051 nats [95 % CI
  0.022–0.080] on all 5 seeds, confirmed on test; RMSNorm and SwiGLU again
  showed no detectable difference. The written hypothesis held. Two runs
  re-trained from scratch gave identical weights.

## 0.33.0 — Research platform (2026-11-09)

Blueprint Phase 16. See Docs/RESEARCH.md and Docs/research/CLAIMS.md.

### Added
- **Research variants of AURORA-T0** (`aurora_core/research/arch.py`):
  RMSNorm, SwiGLU, and an attention-free gated linear recurrence, each a
  single change, parameter-matched (within 0.3 %), with gradient-checked
  backward passes. The default reproduces T0 exactly.
- **Reproducible experiments** (`python -m aurora_core.research`): a
  specification written before running (question, hypothesis, data
  SHA-256, seeds, decision rule); paired runs over seeds with 95 %
  confidence intervals; validation decides, test confirms; data, code and
  weight fingerprints; resumable runs that never mix code versions;
  bit-for-bit `verify`; report and claims register.
- **First experiment, architecture_v1** (20 runs): the gated linear
  recurrence beat attention by 0.077 nats [95 % CI 0.053–0.102] on all 5
  seeds, confirmed on test, contrary to the written hypothesis; RMSNorm and
  SwiGLU showed no detectable difference. Three runs re-trained from
  scratch gave identical weights; T0 seed 0 matched Phase 5's result to
  every digit.
- A test that no variant can see future tokens.
- RMSNorm, SiLU and sigmoid operations.
- 37 new tests.

### Fixed
- A flaky precision test (random sampling could stop before 5 tokens).
- Reports for experiments with a single finished seed crashed.

## 0.32.0 — Automation and device control (2026-11-08)

Blueprint Phase 15. See "Devices and automation" in Docs/ARCHITECTURE.md.

### Added
- **Action catalogue** (`aurora/automation/actions.py`): every action
  with its permission, whether it asks first, how it is undone and
  whether a schedule may run it; shown on the Automation page.
- **Audit trail** (`aurora_automation.db`): every action asked,
  declined, cancelled, done, failed, undone or skipped, by you or a
  schedule; 90 days.
- **Undo** ("undo that"): device changes, opened programs, tidy-ups,
  reminders and scheduled tasks; asks first and is audited.
- **Programs** ("open notepad", "close notepad"): only from `APPS`,
  fixed commands, no shell; closes only what AURORA opened.
- **Tidying folders** ("organise my documents by type / by month"):
  allowed folders only, previewed and confirmed, nothing deleted or
  overwritten, stops at the first problem or when you press Stop,
  undoable even after a restart.
- **Scheduled tasks** ("every weekday at 18:30 turn on the fan",
  "every day at 7 run my morning briefing"): approved once; reminders,
  routines, sensor reports and devices marked `"schedulable"`;
  permissions checked at every run; missed runs skipped and reported;
  paused after 3 failures; every run reported and audited.
- Cancelling a single reminder ("cancel reminder 2", "cancel the
  reminder about stretching").
- **Automation page** in the Command Centre; Windows notifications for
  reminders, missed reminders and task runs.
- Permissions `apps.launch` and `automation`; components `Apps`,
  `Files`, `Schedule`.
- 82 new tests.

### Changed
- **Reminders are kept on disk**: closing AURORA no longer loses them;
  missed ones are reported at the next start.
- Requests and scheduled tasks share one engine lock.

### Fixed
- Reminders were never shown in the Command Centre (only the terminal
  displayed them).

## 0.31.0 — Sensor integration (2026-11-08)

Blueprint Phase 14. See "Sensor Hub" in Docs/ARCHITECTURE.md.

### Added
- **New quantities**: ambient light, CO₂, estimated CO₂ and VOCs, PM2.5
  and PM10; other simple sensors can be declared in
  `SENSOR_EXTRA_QUANTITIES`.
- **Timestamps**: each reading carries when it was measured (devices may
  send `"ages"`); values older than 5 minutes are refused. A device's
  `"last_motion_s"` is kept in history.
- **Permitted readings**: `"quantities"` in a `SENSOR_SOURCES` entry.
- **Interpretation** (`aurora/sensors/interpret.py`): comfort and air
  bands with their references, trends from history, 24-hour summaries,
  window advice. Health readings are never interpreted.
- **Sensor Service** (`aurora/sensors/service.py`): optional background
  watching (off by default), `sensor.readings` / `sensor.alert` /
  `sensor.monitoring` events, alerts with a cooldown.
- New questions: air quality, comfort, "should I open a window?", light,
  CO₂ / VOCs / dust, "how has the temperature changed today?", "when was
  the last motion?".
- **Sensor Centre**: eight cards with meanings, a 24-hour history chart,
  the background-watching switch, alerts. **Dashboard**: room card.
  Windows notifications for alerts; terminal shows them too.
- Preferences `sensor_monitoring`, `sensor_notifications`.
- **Firmware**: BH1750 (light) and SGP30 (VOCs, estimated CO₂, with
  humidity compensation), ages and last-motion time. Not yet tested on
  hardware; its JSON format is checked by a test, and a virtual device on
  127.0.0.1 was read end to end.
- 110 new tests.

### Changed
- Sensor answers include the measuring time and what the value means.
- With several devices, the most recently measured value is used (was:
  the first device's).
- The engine status lists a "Sensors" service.

### Fixed
- Test runs that create Command Centre pages could crash Python on exit
  (an access violation after every test had passed, about one run in
  six). The pages are now deleted while Qt is still running.

## 0.30.0 — Vision system (2026-11-07)

Blueprint Phase 13. See "Vision" in Docs/ARCHITECTURE.md.

### Added
- **Image input and preprocessing** (`aurora/vision/image_input.py`):
  format checked from the file's content, size and pixel limits checked
  before decoding (decompression bombs refused), EXIF orientation
  applied, grey/palette/16-bit/transparent images normalised, large
  pictures scaled for analysis; brightness, contrast, sharpness and main
  colours measured.
- **Grounded descriptions** (`aurora/vision/scene.py`): every object
  named has a number, a confidence and a box drawn on the picture; "I
  might also see …" for uncertain objects; colours, text and quality
  warnings from measurements; an evidence list under each description.
- **Looking twice**: objects must be found again in the mirrored picture.
  On 136 hand-labelled local photos, photos without objects where
  something was wrongly named fell from 44 % to 6 %, and named objects
  that are right rose from 69 % to 87 % (objects found: 72 % → 63 %).
- **Vision Centre**: Open image…, Paste and drag-and-drop; Describe
  shows the annotated picture; choosing a picture turns the camera off.
- **Chat**: 🖼 Image… describes a picture you choose.
- "describe desk.jpg", "what's in photo.png?", "look at scan.webp" for
  pictures in `Documents/`.
- **Evaluation** (`python -m aurora.vision.evaluate`): a self-check with
  pictures made in memory (also `--vision-check` in the .exe) and a
  benchmark for any labelled folder of photos.
- Settings `VISION_CERTAIN_CONFIDENCE`, `VISION_MAX_IMAGE_MB`,
  `VISION_MAX_PIXELS`, `VISION_ANALYSIS_MAX_SIDE`.
- Pillow is now a direct requirement (it was already installed for OCR).
- 74 new tests.

### Changed
- Camera and image answers are grounded reports with evidence instead of
  a single sentence. Spoken replies leave out the evidence and numbers.
- Image sources in Chat read "your documents: desk.png (image, analysed
  on this computer)".

### Fixed
- The detector named objects in abstract pictures (e.g. "airplane" in
  Windows' grey-waves wallpaper, 62 % sure), which AURORA stated as fact.
- The packaged .exe couldn't read text in pictures: RapidOCR imports its
  parts by name from its own folder, which the build didn't include.
  Found by the new `--vision-check`.
- "Sources:" captions for documents with a location other than a page.

## 0.29.0 — Voice system (2026-11-07)

Blueprint Phase 12. See "Voice" in Docs/ARCHITECTURE.md.

### Added
- **Voice activity detection** (`aurora/voice/vad.py`): adaptive,
  energy-based, standard library only. Listening ends when you stop
  speaking and gives up after 5 s of nobody speaking.
- **Interrupting AURORA**: any key in the terminal, ■ Stop in the window,
  and optional barge-in (`VOICE_BARGE_IN`, off by default).
- **Voice in the Command Centre**: 🎙 Ask by voice, ■ Stop and Speak
  replies on the Chat page; voice, speed, volume, microphone, barge-in,
  Test the voice and Test the microphone on the Settings page. One worker
  thread (`VoiceController`) owns Vosk and the Windows voice.
- **Loop-back self-test** (`python -m aurora.voice.selftest`, `--voice-check`
  in the .exe): 0.9 % word error rate, 100 % correct commands over 20
  trials, with no microphone or speakers.
- Device names that are close to a real one get a suggestion ("desk life"
  → "Did you mean the desk light?"), always with confirmation.
- The .exe bundles voice.
- Settings `VOICE_VOLUME`, `VOICE_NO_SPEECH_SECONDS`, `VOICE_VAD_RATIO`,
  `VOICE_VAD_MIN_RMS`, `VOICE_BARGE_IN`; preferences `voice_volume`,
  `voice_barge_in`, `voice_input_device`, `speak_replies`.
- 42 new tests.

### Changed
- Text-to-speech calls Windows SAPI directly through `comtypes`
  (`SapiSpeaker`) instead of pyttsx3. pyttsx3 2.99 only spoke the first
  reply, hung saving a second file and never fired its callbacks.
- Spoken replies also drop `Sources:` blocks and `[1]` citation marks.

### Fixed
- Spoken lists of numbers ("average of four five six") were sent to
  Wikipedia; they are now read as numbers.
- Tests that saved preferences changed the global settings for the tests
  after them; every test now starts with the original settings.

## 0.28.0 — Command Centre: Model manager and Training monitor (2026-11-07)

Blueprint Phase 11. The Command Centre now has all eleven sections and
talks to both the AURORA backend and AURORA's own runtime.

### Added
- **Model manager**:
  - Ollama's installed models (parameters, quantization, size, in
    memory), choose the chat model, unload from memory.
  - Every AURORA checkpoint under `Models/`, read from its header only:
    load it into the AURORA Core Runtime, try it with streamed, stoppable
    generation and speed figures, and unload it.
- **Training monitor**:
  - every training run's loss curves against the unigram and bigram
    baselines, with test loss and perplexity;
  - start a new AURORA-T0 run on a text in `Data/`, with live progress,
    time left and Stop.
- Training runs as a separate process (`command_centre.py --train …`;
  the packaged .exe supports it too), so the window stays responsive.
  Stopping AURORA or exiting ends it.
- Pausing AURORA also unloads AURORA's own model.
- `OllamaProvider.model_overview()`; `unload()` takes a model name.
- `settings.MODELS_DIR`, `settings.DATA_DIR`.
- The .exe bundles `aurora_core`.
- Tools page descriptions for the Numbers, MemoryControl, Episodes,
  Routines and Knowledge tools (a test checks every tool has one).
- 20 new tests.

### Fixed
- `aurora_home.txt` saved with a byte-order mark (as Notepad or
  PowerShell 5 can do) made the packaged app silently use its own folder
  for data. The mark is now ignored.

## 0.27.0 — Knowledge and research system (2026-11-07)

Blueprint Phase 10. See "Knowledge and sources" in Docs/ARCHITECTURE.md.

### Added
- **Knowledge index** (`aurora/knowledge/index.py`):
  - your documents split into passages with page numbers, in SQLite
    FTS5 with Porter stemming and BM25 ranking (`knowledge_index.db`,
    not in git);
  - it updates itself, re-reading only files that changed;
  - a damaged file is reported and skipped.
- **Answers with citations**: "according to my notes, …?", "what do my
  notes say about …?", "in thesis.pdf, …?".
  - AURORA quotes the sentences that answer the question, numbers each
    one, and lists its file and page.
  - If the documents don't answer it, it says so and doesn't guess.
- **Disagreements**: when two documents give different figures for the
  same thing, the answer says so.
- **Summaries** of a document or of a topic across your documents, and
  **comparisons** of two documents, or of your documents and Wikipedia.
  All quote and cite their sources.
- **Source labels on every reply** (`aurora/knowledge/sources.py`):
  - kinds: language model (training), memory, your documents, live
    source, calculated, sensor;
  - the Command Centre shows them under each reply;
  - language-model answers to factual questions say they're unverified.
- Knowledge Centre: an "Ask your documents" tab (Ask, Summarize topic,
  Re-index, index status).
- `ToolResult.sources`; the executor fills in sources for tools that
  don't set them.
- 66 new tests.

### Changed
- "what do my notes say about X" is now answered by the Knowledge tool
  (it used to list matching passages). "search my documents for X"
  still lists passages.

## 0.26.0 — Advanced memory system (2026-11-07)

Blueprint Phase 9. See Docs/MEMORY_DESIGN.md (version 3).

### Added
- **Provenance**: every memory records how it was learned (automatic,
  explicit, edited), when, the sentence it came from, and a history of
  changes. "how do you know where I live?" answers from it.
- **Confidence tracking**: repeating a fact raises its confidence; told
  explicitly or edited, it is certain.
- **Importance scoring** to choose what the Brain sees.
- **Duplicate detection** that ignores case, articles and punctuation.
- **Retention controls**:
  - "always remember …" (pinned);
  - "remember for today / 3 days …" (expires);
  - "don't remember that" (undo and block);
  - "stop learning" / "start learning again";
  - a block list.
- **Episodic memory**: one line per completed tool task, kept 30 days,
  never message text. "what did we do today?", "when did I last check
  the weather?", "stop recording activity", "clear my activity history".
- **Procedural memory**: routines ("when I say morning briefing, …"),
  run through the normal routing and permissions; routines needing
  confirmation are refused.
- **Associative memory**: facts about people the user mentions ("my
  sister Priya lives in Delhi"), followed by recall ("where does my
  sister live?").
- Recall synonyms ("hometown" finds From).
- Memory Centre:
  - columns for about, source and kept;
  - Pin, "How do you know?" and "Delete & don't learn again" buttons;
  - switches for learning and the activity history;
  - lists of the activity history, routines and blocked memories.
- New tools: MemoryControl, Episodes, Routines (permission-checked).
- 92 new tests.

### Changed
- Memory database schema version 1. The upgrade only adds columns and
  tables and backs up the file first (`*.db.*.bak`, ignored by git).
- Memory database connections are now always closed.

### Fixed
- Recall kept "does" (stemmed to "doe") as a keyword, so "where does …"
  questions could miss.

## 0.25.0 — Workflows: structured multi-step tasks (2026-11-07)

Blueprint Phase 8. See "Workflows" in Docs/ARCHITECTURE.md.

### Added
- **Numbers tool**:
  - average, median, mode, sum, count, minimum, maximum, range,
    standard deviation;
  - "p % of x", "what percent x is of y", increase / decrease by p %.
  - It computes exactly (Python's `statistics`, no `eval`) and explains
    its working from templates, so the language model never does
    arithmetic.
- **Routing for number questions**: "average of 4, 8 and 15" and
  "sum of 3, 5 and 9" went to Wikipedia; "15% of 80" and "median of …"
  went to the language model. A stated count ("these 6 numbers") is
  checked against the numbers found.
- **Workflows** (`aurora/workflows/`): typed values passed between steps
  ("what's the weather in Pune and double the temperature", "what is
  12 * 7, then add 5 and halve the result", "… convert the temperature
  to Fahrenheit"), with a structured trace of every step.
- **Response validation**: text AURORA composes may only contain numbers
  it can account for; tool values are checked for plausibility.
- **Error recovery**:
  - temporary failures (`ToolResult.retryable`, set by the weather tool
    for timeouts, connection and server errors) are retried once;
  - steps that need a failed step's result are skipped and explained;
  - independent steps still run.
- `plan <message>` in the terminal shows the workflow if one applies.
- Event `workflow.completed` (metadata only).
- 122 new tests.

## 0.24.0 — Optimisation (2026-11-06)

Blueprint Phase 7. See the Phase 7 section of Docs/AURORA_CORE.md.

### Changed
- `TextStream` decodes each token once (incremental UTF-8 decoding)
  instead of re-decoding the whole text for every token. Before, the
  cost grew with the square of the output length; at 2,000 tokens it
  took 73 % of the time.
- The runtime uses an optimised engine by default
  (`RuntimeLimits(engine="fast")`):
  - `FastInferenceSession`: weights unpacked once, fewer and larger NumPy
    operations;
  - `FastSampler`: the same draws as `rng.choice`, with less work.

  Both produce the same tokens as the Phase 6 code, which stays
  available as `engine="reference"`.

### Added
- Lower-precision checkpoints: `save_checkpoint(..., precision="float16" | "int8")`
  (int8: symmetric, one scale per output channel). Old checkpoints still
  load.
- `python -m aurora_core.runtime.precision`: file size, loss and greedy
  agreement per precision.
- `python -m aurora_core.runtime.benchmark`: no cache, reference and fast
  engines on T0 and two larger random models, checking that the tokens
  are identical.

### Results (against the Phase 6 code, same machine, alternating runs)
- AURORA-T0, 500 tokens: 1,788–1,871 → 5,383–5,743 tokens/s (3.0×).
- AURORA-T0, 2,000 tokens: 1,039–1,055 → 5,667–5,735 tokens/s (5.4×).
- 0.9M-parameter model: 2.0× (500 tokens), 2.5–2.9× (2,000 tokens).
- Same tokens as Phase 6 in every case.
- float16 halves the weights on disk with no measurable loss change;
  int8 saves 55 % of the file for +0.0007 validation loss.

## 0.23.0 — AURORA Core Runtime (2026-11-06)

Blueprint Phase 6. See Docs/AURORA_CORE.md.

### Added
- `aurora_core.runtime`, which runs AURORA's own models with no Ollama or
  other model runner:
  - Model loader: size limit, SHA-256 fingerprint, the tokenizer is
    required, and weights are deserialised without pickle.
  - `InferenceSession` with a KV cache: the prompt is processed once,
    then one position per new token. A configurable context-window
    policy applies when the cache is full.
  - `AuroraRuntime` controller:
    - streaming text;
    - limits on model size, tokens and time per request;
    - cancellation;
    - one request at a time;
    - memory report and unload.
- `python -m aurora_core.runtime --model ... [--prompt | --interactive | --benchmark]`.
- Baseline measurements for Phase 7: 45 ms load, 126 KB memory, 1,746
  tokens/s with the cache vs 1,210 without (500 tokens, sampling).
- `TextStream` (shared by generation and the runtime).

### Fixed
- A Phase 5 test checked that structural tokens are never generated, but
  its setup didn't actually make them likely, so it couldn't fail. It now
  confirms they are the model's favourites before checking.

## 0.22.0 — aurora_core: text generation and experiments (2026-11-06)

Blueprint Phase 5. See Docs/AURORA_CORE.md and Docs/AURORA_T0_MODEL_CARD.md.

### Added
- `aurora_core.generation`:
  - Sampling: greedy, temperature, top-k, top-p.
  - Generation with a sliding context window.
  - Streaming text that never shows half a character.
  - Structural tokens can't be generated.
- `python -m aurora_core.generation --checkpoint ... --prompt ...`.
- Generated-text evaluation (`python -m aurora_core.generation.evaluate`),
  compared with the bigram baseline and the real text:
  - real-word rate;
  - distinct word pairs;
  - repeated 4-grams;
  - 6-grams copied from the training text.
- Experiment runner (`python -m aurora_core.training.experiments`):
  - 14 controlled variants: context length, width, depth, heads,
    initialisation, learning rate, clipping, weight decay, plus 2 extra
    baseline seeds.
  - Equal tokens per step for every variant.
  - Results are saved after every variant and resumed after an
    interruption.
- AURORA-T0 retrained with the better learning rate: test loss 3.354
  (perplexity 28.6). It generates text from its own weights.
- `Docs/AURORA_T0_MODEL_CARD.md`.

### Changed
- `python -m aurora_core.training` uses a peak learning rate of 1e-2 by
  default (was 3e-3).

## 0.21.0 — aurora_core: training pipeline (2026-11-06)

Blueprint Phase 4. See Docs/AURORA_CORE.md.

### Added
- Backpropagation through AURORA-T0 (`transformer/backprop.py`), checked
  against numerical gradients for every parameter of a 2-layer model.
- `aurora_core.training`:
  - Reading text, with Project Gutenberg headers removed.
  - Contiguous 90 / 5 / 5 train / validation / test splits.
  - Batches of (input, next-token target) windows.
  - Uniform, unigram and bigram baselines.
  - AdamW, global gradient-norm clipping, warm-up + cosine learning-rate
    schedule.
  - Checkpoints (.npz with the model, optimizer state, step and
    tokenizer; loaded without pickle).
  - The training loop with periodic validation; the best model is kept.
- `python -m aurora_core.training --data <file>`.
- First trained model, on *The Adventures of Sherlock Holmes* (Project
  Gutenberg, public domain): test loss 3.388 (perplexity 29.6), better
  than the bigram baseline (3.699), in 3.6 minutes on the laptop.
- `Data/` (training text) is ignored by git. The model is in
  `Models/aurora_t0/`, also ignored.
- Tokenizers: `to_json()` / `Tokenizer.from_json()`.
- 32 new tests (1,389 in total).

## 0.20.0 — aurora_core: tokenizers (2026-11-06)

Blueprint Phase 3. See Docs/AURORA_CORE.md.

### Added
- `aurora_core.tokenizer`:
  - Normalisation (NFC and line endings, or none).
  - Special tokens `<pad>`, `<unk>`, `<bos>`, `<eos>` with fixed ids 0–3.
    Text can never produce them; only `add_bos` / `add_eos` add them.
  - `CharTokenizer`: one token per character; unknown characters become
    `<unk>`.
  - `ByteBPETokenizer`: byte-level BPE (GPT-2 style), trained from text.
    It has no unknown tokens and round-trips any valid text exactly.
  - Token ↔ id conversion and readable token names.
  - Saving and loading as checked JSON files (never pickle).
- `python -m aurora_core.tokenizer` trains on AURORA's docs and shows the result.
- Tokenizer tests, including 300+ random multilingual strings for the
  lossless round trip, and a reference implementation that encoding is
  checked against (745 test cases).

## 0.19.0 — aurora_core: tensor maths and AURORA-T0 (2026-11-06)

Blueprint Phases 1–2. A new package, `aurora_core/`, separate from the
assistant and not yet used by it. See Docs/AURORA_CORE.md.

### Added
- `aurora_core.tensors`: linear, softmax, log-softmax, cross-entropy
  (with `ignore_index`), GELU and layer norm, each with a backward pass;
  numerical gradient checking. Every backward pass is verified against
  central differences.
- `aurora_core.transformer`: AURORA-T0, a decoder-only Transformer in
  NumPy (1 layer, 2 heads, 32 dimensions, context 32, feed-forward 128,
  21,984 parameters, random initialisation, forward pass only).
- `python -m aurora_core` builds T0 and runs one forward pass.
- NumPy pinned in Requirements.txt (it was only installed through OpenCV).
- 68 new tests (612 in total).

## 0.18.0 — Windows desktop integration (2026-11-06)

### Added
- AURORA application icon (`aurora.ico`, 16–256 px) for the window,
  taskbar, tray, shortcut and executable.
- Own Windows app identity (AppUserModelID), so AURORA has its own
  taskbar button and can be pinned.
- Notification-area icon with Open, Start, Pause, Settings and Exit;
  minimise to tray (default on) and close to tray (default off).
- Pause / Start: stops services and plugins and unloads the model from
  RAM; Start brings it back. Also on the Dashboard.
- Settings → Windows: start with Windows (HKCU Run key, starts minimised
  to the tray, off by default) and Create desktop shortcut.
- Single instance per user: launching again brings the running AURORA to
  the front.
- Clean exit: camera off, reminders cancelled, engine shut down, worker
  pools drained, tray removed, lock released.
- PyInstaller build (`packaging/aurora.spec`, `packaging/build_windows.py`):
  one-folder `AURORA Command Centre.exe` that uses the project's data via
  `aurora_home.txt` and never contains `local_settings.py`.
- `settings.PROJECT_ROOT` resolves the data folder when packaged.
- 544 tests (1 skipped on Windows).

## 0.17.0 — AURORA Command Centre (2026-11-06)

### Added
- Desktop interface (`command_centre.py`, `aurora/interface/`, PySide6):
  Dashboard, Chat, Memory Centre, Knowledge Centre, Tools & capabilities,
  Vision Centre, Sensor Centre, System monitor and Settings, in a dark
  theme with cyan, blue or purple accents. See Docs/COMMAND_CENTRE.md.
- `Backend` bridge: one engine on one worker thread, results delivered on
  the GUI thread, activity feed and log view with metadata only.
- Real CPU / RAM / process memory readings via Windows APIs (no new
  dependency beyond PySide6).
- Streaming replies: `process_message(..., on_token=...)`,
  `Brain.ask_stream`, `OllamaProvider.chat_stream`.
- Preferences saved from the Settings page (`aurora_preferences.json`,
  ignored by git), applied by both interfaces; limited to a fixed,
  type-checked list of keys.
- `settings.PERSONALITY_PROMPT`.
- 530 tests (1 skipped on Windows), including offscreen interface tests.

## 0.16.0 — Milestone 12: Multi-agent intelligence (2026-11-05)

### Added
- Agent framework (`aurora/agents/base.py`): agents with one job each, a
  shared blackboard, and a coordinator that shows progress and survives a
  failing agent. Agents use tools through the ToolManager, so permissions
  still apply.
- Research team: memory, documents, research, analyst and reviewer agents.
  "help me continue my research on <topic>" produces a sourced report:
  your notes and open questions, Wikipedia background, newest matching
  arXiv papers marked [NEW] since your last session, papers related to
  your notes, concrete next steps, and a review of which sources answered.
- Research log: sessions are saved only after you say yes;
  "list my research projects".
- `research` intent, `Research` permission component.
- 505 tests (1 skipped on Windows).

### Found in a live run, fixed
- Notes were only used where a line contained the topic's words; a note
  that mentions the topic is now used whole.
- Wikipedia's closest article can be off-topic; it is now left out with
  a note instead of shown as background.
- Common words ("across") and stems ("acros") were shown as matches;
  matches now ignore everyday words and are shown as written.

## 0.15.0 — Milestone 11: Automation (2026-11-05)

### Added
- Devices tool: turn on/off, toggle, set brightness or speed, status and
  list, for devices listed in `settings.DEVICES` (simulated desk light and
  fan by default; every answer says when a device is simulated).
- Safety: only configured devices and allowed actions, values checked
  against limits, a yes/no confirmation for every change, a rate limit of
  6 changes per device per minute, and an audit trail. Device commands
  are only accepted on their own, never inside a combined request, and
  never from fetched text or the model's replies (tested).
- ESP32 relay/fan controller firmware with token authentication and
  safety notes (`firmware/esp32_device_controller/`; untested on hardware).
- Reminders and timers for the current session ("remind me in 10 minutes
  to stretch", "set a timer for 3 minutes", list, cancel).
- `devices` and `reminder` intents; device and reminder settings; grant
  `Devices: hardware_control`.
- 492 tests (1 skipped on Windows).

## 0.14.0 — Milestone 10: Sensor Hub (2026-11-05)

### Added
- Sensor Hub (`aurora/sensors/`): ESP32-over-Wi-Fi source, simulator,
  plausibility checks, fallback to recent readings, SQLite history.
- Sensors tool: room temperature, humidity, air pressure and motion
  ("what's the temperature in my room?", "check my sensors").
- Health tool: heart rate and SpO2 with an "informational only" note;
  separate `health_data` permission, separate table, 7-day retention.
  Sleep questions explain that no tracker is connected.
- Simulated values are always labelled as simulated.
- ESP32 firmware for BME280, PIR and MAX30102 with wiring and flashing
  guide (`firmware/esp32_sensor_hub/`; not yet tested on hardware).
  Wi-Fi credentials go in an ignored `secrets.h`.
- `sensors` and `health` intents and routing; sensor settings and grants.
- 433 tests (1 skipped on Windows).

### Fixed
- "what is the temperature in Pune" asked for clarification (weather vs
  Wikipedia); weather questions are no longer treated as encyclopedia topics.

## 0.13.0 — Milestone 9: Vision (2026-11-05)

### Added
- Camera tool: "what do you see?" (objects, with a person's position) and
  "read this" (printed text). One picture per request, never saved;
  the terminal shows when the camera is on.
- Object detection with NanoDet-Plus (OpenCV model zoo, Apache-2.0) on the
  CPU; 80 everyday object classes. People are counted, never identified.
- OCR with RapidOCR (offline).
- `watch` command: motion alerts with time and objects in view, 10 s
  cooldown, Ctrl+C to stop; `vision.motion_detected` event.
- Images (.jpg, .png, .bmp, .webp) in `Documents/`: "read photo.jpg"
  reports objects and text.
- `vision` intent and routing; `Camera` component with the `camera`
  permission; vision settings; `opencv-python` and `rapidocr-onnxruntime`
  in Requirements.txt.
- Tests can never open the real camera or microphone (fixture).
- 390 tests (1 skipped on Windows).

## 0.12.0 — Milestone 8: Voice (2026-11-05)

### Added
- Offline voice (`aurora/voice/`): Vosk speech recognition (small English
  model) and Windows text-to-speech (pyttsx3).
- `listen` (one request by voice), `voice on` (hands-free with the wake
  word "Aurora"; ends on "stop listening" or Ctrl+C), `speak on/off`.
- Wake word via a grammar-restricted recogniser; requests after the wake
  word are followed until the speaker pauses.
- Transcript clean-up: wake-word removal, spoken numbers to digits for
  arithmetic, user corrections (`VOICE_CORRECTIONS`).
- Speech-friendly replies: no links, units spelled out, long replies cut
  with "The rest is on screen."
- `Voice` component with the `microphone` permission; the microphone is
  open only while listening and closed while AURORA speaks. Audio is
  never saved; transcripts are never logged.
- Voice settings; `vosk`, `sounddevice`, `pyttsx3` in Requirements.txt.
- Tests: fakes for the session logic, plus real-speech tests that have
  Windows read phrases into Vosk (skipped where unavailable).
- Tests can no longer open network connections (`no_network` fixture).
- 368 tests (1 skipped on Windows).

## 0.11.1 — Personal settings (2026-11-05)

### Added
- `aurora/config/local_settings.py` (ignored by git) overrides `settings.py`,
  for personal details such as `RESEARCH_CONTACT`. Wikipedia lookups are
  now enabled on this machine.

## 0.11.0 — Milestone 7: Knowledge and research (2026-11-05)

### Added
- Wikipedia tool: encyclopedia summaries with the article link
  ("tell me about black holes", "who is Stephen Hawking?",
  "what is a neutron star?"). Needs `RESEARCH_CONTACT` (Wikimedia refuses
  requests without contact details).
- arXiv tool: up to 5 papers with authors, dates and links; newest first
  for "recent / latest" ("Find recent discoveries about exoplanets").
- Documents tool: list, search and read .txt, .md and .pdf files in
  `Documents/` only, with file and PDF page citations.
- New intents `knowledge`, `papers`, `documents` and routing rules that
  don't take over calculator, weather, memory or small-talk questions.
- `aurora/tools/untrusted.py`: cleaning and shortening of outside text.
- Settings: `RESEARCH_CONTACT`, `RESEARCH_TIMEOUT_SECONDS`,
  `RESEARCH_MAX_CHARS`, `ARXIV_MAX_RESULTS`, `DOCUMENTS_DIR`,
  `DOCUMENT_MAX_BYTES`, `DOCUMENT_READ_CHARS`; grants for the new tools.
- `pypdf` dependency. 339 tests (1 skipped on Windows: symlinks need admin).

### Changed
- Tool results given to the Brain are labelled as data, never instructions.
- `Documents/` is in `.gitignore`.

### Fixed
- `ToolManager.execute()` crashed when a tool argument was called `name`.

## 0.10.0 — Milestone 6: Planning engine (2026-11-05)

### Added
- `Planner` and `Plan`/`Step` (`aurora/planning/`): a message can hold
  several requests. "weather in Pune and Delhi, then calculate 12 * 7"
  runs three steps.
- Tool results from a plan are given to the Brain for the conversational
  parts ("weather in Pune tomorrow and what should I wear?").
- Weather requests for several places, and follow-ups that inherit the
  place and day ("… and should I carry an umbrella?").
- Deletions are never combined: the other steps run and AURORA asks for
  the deletion separately.
- Step limit (`PLAN_MAX_STEPS`, 5) with a message when reached.
- `plan <message>` terminal command; `planning.*` events.
- 284 tests.

### Changed
- The router only sets a weather `when` if the user says one (the
  Weather tool still treats a missing `when` as "now").

## 0.9.1 — Log privacy (2026-11-05)

### Fixed
- `Logs/aurora.log` recorded user content in plain text: every message
  (router debug line), tool arguments such as notes and memory queries,
  remembered values, and weather place names. Logs now contain only
  metadata: intent, confidence, target, argument names, attribute names,
  memory ids and error types.

### Added
- `Tests/test_log_privacy.py`: sends messages through every path
  (conversation, memory, forget + confirm, calculator, weather success
  and failure) and fails if any user or model text reaches the log.

## 0.9.0 — Milestone 5: Intelligent memory (2026-11-05)

### Added
- Automatic memory for ordinary conversation (`aurora/memory/auto.py`):
  facts are extracted, evaluated, stored with conflict resolution, and
  each save or update is announced in the reply.
- `FactExtractor`: names, location, origin, birthday, likes, dislikes,
  favourites, study, institution, occupation, employer and relationships,
  with multi-clause messages and lists. Ignores questions, hypotheticals,
  reported speech, and every message mentioning sensitive data.
- `MemoryEvaluator`: confidence threshold, vague/negated/overlong values,
  priority levels from MEMORY_DESIGN.md.
- `MemoryManager.learn()`: duplicates, single-valued attributes
  (a new name replaces the old one), likes vs dislikes.
- Relevant memories are given to the Brain as a system message (not
  saved in the conversation); `last_used` / `times_used` are tracked.
- Recall stems words, so "where do I live?" finds "Lives in: Pune".
- Router: "where do I live?", "what do I study?", "who am I?" etc. go to Recall.
- `AutoMemory` permission component; `memory.learned` event.
- Settings: `MEMORY_MIN_CONFIDENCE`, `MEMORY_CONTEXT_LIMIT`,
  `MEMORY_ANNOUNCE`, `MODEL_TIMEOUT_SECONDS`, `MODEL_MAX_REPLY_TOKENS`.
- 251 tests.

### Changed
- "remember that my name is Harry" stores a structured fact (so it can
  be updated later) instead of a free-text note when the statement is
  recognised.
- Recall replies start with "Here's what I remember:".
- `Docs/MEMORY_DESIGN.md` rewritten to describe the implemented system.

### Fixed
- A stalled or endlessly generating model could freeze AURORA. Ollama
  calls now time out (120 s) and replies are capped (400 tokens), with
  a clear message instead of a hang.

### Removed
- `aurora/knowledge/extractor.py` (replaced by `aurora/memory/extractor.py`).

## 0.8.0 — Milestone 4: Tool execution (2026-11-04)

### Added
- Route decisions are now acted on: tool intents run the matching tool
  and the tool's reply is returned without involving the language model.
- `ToolExecutor` (intent to tool) and `ToolResult` (success, message,
  data, optional confirmation).
- Memory tools: Remember, Recall (keyword matching with "related"
  results), Forget (asks for confirmation before deleting).
- Weather tool using Open-Meteo (no API key): current conditions, today,
  tomorrow, this week, this weekend. Reports failures instead of guessing.
- Confirmation flow for consequential actions: yes runs it, no cancels,
  anything else cancels and is handled normally; `clear` cancels too.
- Default least-privilege grants for the built-in tools; `status` shows
  each tool as Ready or Blocked.
- `DEFAULT_LOCATION` and `WEATHER_TIMEOUT_SECONDS` settings.
- Events: `tool.executed`, `tool.failed`, `tool.confirmation_requested`,
  `tool.confirmation_answered`; `permission.denied` is now published.
- Tests use an isolated database automatically. 176 tests.

### Changed
- `BaseTool.execute(**arguments)` returns a `ToolResult`. The calculator
  replies like `12 * (7 + 3) = 120`.
- `MemoryStore` resolves its database path when created, not at import.
- Terminal output is forced to UTF-8 so ° and – display correctly.
- `httpx` added to `Requirements.txt` (already installed as an Ollama
  dependency).

### Removed
- `WeatherPlugin` placeholder (replaced by the Weather tool).

## 0.7.0 — Milestone 3: RouteDecision (2026-11-04)

### Added
- `RouteDecision`: intent, confidence, target, read-only arguments,
  reason and ranked alternatives.
- New intents: `remember`, `recall`, `forget`, `clarify` (replacing the
  vague `memory`, `reasoning`, `unknown`).
- Router extracts arguments: calculator expression (including "plus",
  "times", "x", "^"), weather location and time, memory content/query.
- Clarification when two tool candidates are nearly tied.
- Engine routes every message and publishes `routing.decided`;
  `route <message>` command in the terminal.
- Routing thresholds in `settings.py`.
- 56 routing tests.

### Fixed
- Messages containing `-` or `/` (hyphenated words, URLs, dates, phone
  numbers) no longer route to the calculator.
- "I can't remember…" and statements like "my favourite colour is blue"
  are no longer treated as memory commands.
- Indoor/device temperatures and non-questions ("Purple Rain is my
  favourite song") are not routed to weather.

### Not changed
- The Brain still answers every message; decisions are observed only
  until Milestone 4.


## 0.6.0 — Milestone 2: Complete kernel (2026-11-04)

### Added
- `PermissionManager`: deny-by-default, per-component permissions for
  memory, filesystem, network, camera, microphone, sensors, health data
  and hardware control. Grants come from `settings.PERMISSION_GRANTS`.
- Plugins and tools declare `required_permissions`. Plugins missing a
  grant are blocked; tools missing a grant raise `PermissionDeniedError`.
- `KernelContext`: plugins receive the event bus and permissions (not
  the whole engine) and can `publish()` events and `require()` permissions.
- Kernel publishes lifecycle, service, plugin and conversation events
  (`aurora/events/topics.py`).
- `status` command in the terminal; `engine.status()`.
- `engine.register_plugin()`.
- Provider health check: the Brain service reports `Error` if Ollama is
  unreachable or the model isn't installed.

### Changed
- `EventBus` isolates failing subscribers, validates events, supports
  `"*"` wildcard subscriptions and `unsubscribe()`.
- `Event` gains `source` and is immutable.
- Engine `start()` / `shutdown()` are idempotent; plugins shut down in
  reverse order.
- `ToolManager` rejects duplicate tool names.


## 0.5.0 — Milestone 1: Architecture cleanup (2026-11-04)

### Changed
- `BrainService` is now the single owner of the `Brain`; the engine no
  longer creates a second one.
- `ServiceManager` and `PluginManager` isolate failures: a broken
  service is marked `ERROR`, a broken plugin is disabled, and the rest
  keep running. Duplicate names are rejected.
- Model name, version and file paths come from `settings.py`. Paths are
  absolute, so starting AURORA from another folder no longer creates a
  new empty database.
- Diagnostics use Python's `logging` module and go to `Logs/aurora.log`.
  The engine no longer prints; `main.py` owns terminal output.
- `main.py` shuts down cleanly on Ctrl+C / end of input.
- `Brain`, `AuroraEngine`, `MemoryManager` accept injected dependencies.

### Security
- The calculator no longer uses `eval()`. It parses expressions with
  `ast` and accepts only numbers and arithmetic operators, with limits
  on length, exponent and result size.

### Removed
- `kernel/kernel.py` (old duplicate of `AuroraEngine`).
- `kernel/plugins/test_plugins.py` (broken import) and
  `plugins/test_plugins.py` (manual script).
- `memory/models.py` (unused duplicate of `Fact`), `conversation/message.py`
  (unused), `utils/logger.py` (replaced by `logging`).
- Empty placeholders `memory/evaluator.py` and `pipeline/chat_pipeline.py`.

### Added
- pytest suite in `Tests/` (45 tests) using a fake model provider and a
  temporary database.
- `Requirements.txt`, `pyproject.toml`, `README.md`, `Docs/ARCHITECTURE.md`.
- Git repository.
