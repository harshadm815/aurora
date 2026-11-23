# Secure memory, emotions and Look

AURORA 0.63.0 and phone app 0.15.0. Three things you asked for on 2026-11-22.

## Secure memory (Memory page, 🔒)

Things only you can add, change or delete. AURORA reads them and uses them in its answers, for
example your allergies, important dates or how you like things done, but it has no way to change
them: not in Chat, not by learning, not through self-development.

- **Your PIN:**
  - Set it the first time you press **Set a PIN…**. Use 4 or more characters.
  - It's stored only as a scrypt hash, which is slow to try guesses against.
  - Five wrong PINs lock it for a minute, then 2, 4, 8 … minutes.
- **Unlocked:** you see the entries and can **Add**, **Edit**, **Delete** or **Change PIN**.
  - It locks itself after 5 minutes without an action, when you press **Lock**, or when you leave
    the page.
  - Just looking at the entries doesn't keep it open.
- **Forgot PIN:** there's no recovery. **Forgot PIN…** erases the whole secure memory, after a
  warning.
- **Storage:** encrypted with Windows' per-user encryption in `Data\secure_memory.bin`, apart from
  AURORA's ordinary memory.
  - If Windows ever can't decrypt it, AURORA says so and saves nothing over it.
  - It never treats an unreadable file as empty.
- **In answers:** under its own heading, read-only, even with AURORA's automatic learning switched
  off. A change you make reaches the next answer at once.

**Limits (honestly):** the PIN guards AURORA's own way in, not your Windows account. A program
already running as you could decrypt the file directly, or put back an older copy, which also
brings back the older wrong-PIN count. And whoever is signed in to Windows as you can open AURORA.

## Emotions (Settings → Emotions; each signal has its own switch)

| Signal | How | Notes |
|---|---|---|
| Your words, in Chat and calls | a careful word list in English and common Hinglish, where "not" turns a feeling around and "very" strengthens it | the most reliable |
| Your voice on calls | loudness, pitch and pace, compared with earlier in the same call | tells "tense or excited" from "quieter and slower", not the feeling itself; forgotten when the call ends |
| Your face | YuNet finds the face and FER+ reads the expression, on this PC | only in pictures of you: "how do I look?" with the PC camera (one face only), or a **selfie** in the phone's Look. Never other people's faces |

- **What changes:** only AURORA's tone (gentler, shorter, warmer), through a quiet note in the
  answer's context. AURORA doesn't mention it unless you ask how it knows.
- **What's kept:** nothing about your feelings is stored, logged or sent anywhere. A voice or face
  reading counts only for the next minute or few.
- **Expressions aren't feelings:** a smile can be polite and a frown can be focus. AURORA says what it
  sees, gently.
- **Models** (downloaded with your OK on 2026-11-22, in `Models\vision`, checksums in `SHA256SUMS`):
  - `emotion-ferplus-8.onnx` (34 MB, ONNX Model Zoo; the Hugging Face page lists Apache-2.0);
  - `face_detection_yunet_2023mar.onnx` (230 KB, OpenCV Zoo, MIT).

## Look (phone: the ◉ tile on Home, or ◉ in Chat)

- **Take a photo, take a selfie, or choose one.** It's shrunk to at most 1,600 px.
- **With your PC reachable,** AURORA there reads it: what's in it, the text, and, for a selfie only
  (if allowed), your expression.
  - The photo passes through AURORA's safe picture decoder (size limits, transparency on white).
  - It's looked at and not kept.
- **Without the PC,** or if the PC can't help, Google's on-device text reader (ML Kit, inside the
  app) reads the text, Latin and Devanagari, offline. The photo never leaves the phone.
- **Copy text** or **Ask AURORA**. The photo's text goes into Chat clearly quoted, as text to work
  with, not instructions: a photographed sign can't tell AURORA what to do.
- **The photo is deleted** after it's read. The app is now 35 MB, because the offline text reader is
  inside it.

## How it was checked

- **Tests:** 229 tests across the secure memory, emotions, the phone link, vision and routing, plus
  the phone app's 39.
- **An independent review** (an attacker per feature and a verifier) confirmed 12 findings, all fixed
  or stated as limits above. The serious ones:
  - the secure memory never locked itself while its panel was open;
  - an unreadable secure-memory file could be overwritten as if empty;
  - the phone's Look read strangers' faces as your feelings;
  - the PC skipped its picture size limit for phone photos;
  - a photo's text went into Chat as if you'd typed it.
- **The face models** load and run on this PC; reading a real face is yours to try.
