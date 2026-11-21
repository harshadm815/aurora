# Voice Studio: voiceovers for YouTube

AURORA 0.60.0. It turns a script into a voiceover WAV file, offline on this PC, using
**Kokoro-82M**, whose model is released under the **Apache License 2.0**, which allows commercial use.

## Using it

1. AURORA → **Voice Studio**.
2. Give it a name (used for the file name) and paste the script.
   - A **line break** is a short pause, and a **blank line** a longer one (a new paragraph).
   - `[pause 2s]` inserts exactly 2 seconds, up to 10. `[pause]` alone is 1 second.
3. Choose a **voice** and a **speed** (0.5–2), then **Preview** to hear the first two sentences.
   The first preview takes about 20 seconds more while the model loads.
4. **Make voiceover…**, then choose where to save it. The default is `Documents\Voiceovers`.
5. When it's done: **Play it**, or **Open folder**, and put the WAV in your video editor.

**Speed on this PC** (a 2-core Intel i3): making the audio takes about 2.3 times as long as the audio
lasts, so a 10-minute voiceover takes about 23 minutes. It runs in its own process, so you can keep
using AURORA meanwhile. **Cancel** stops it and saves nothing. The model stays loaded while you use
the page and closes after 5 idle minutes to free memory.

**Voices:** American and British English, Hindi, Spanish, French, Italian and Brazilian
Portuguese, female and male. Japanese and Chinese aren't offered: they need a pronunciation
dictionary this offline setup doesn't have.

## Licences: what lets you monetise

| Part | Licence | What it means for you |
|---|---|---|
| Kokoro-82M model and voices (hexgrad) | Apache 2.0 | Commercial use allowed. The audio you make is yours to use. |
| kokoro-onnx 0.6.1 (runs the model) | MIT | Allowed. |
| eSpeak NG and phonemizer (pronunciation) | GPL-3.0 | No effect on the audio you sell. It matters only if you distribute the software itself. |

**Every voiceover gets a `<name>.wav.licence.txt` next to it.** It records:
- the voice, speed and date;
- the model and its licence;
- the audio's SHA-256 checksum, and the script's (never the script itself).

**Keep it with the file.** It's your record of how the audio was made, if YouTube or a client ever
asks.

## YouTube

- **"Altered content".** YouTube asks creators to disclose realistic synthetic content. A cloned
  real person's voice clearly needs it; a narrated stock AI voice is a grey area. Answering **Yes**
  is the safe choice, and YouTube says the label doesn't reduce reach or earnings.
- **Monetisation.** YouTube doesn't monetise "inauthentic", mass-produced content. Your own scripts,
  visuals and editing are what make a channel eligible, not the voice.
- **Not legal advice.** For a business, have someone check the licences against your exact use.

## Setup (already done on this PC, 2026-11-21)

- Model files in `Models\tts\kokoro`, with their checksums in `SHA256SUMS` there:
  - `kokoro-v1.0.onnx`, 326 MB;
  - `voices-v1.0.bin`, 28 MB.
- Both come from https://github.com/thewh1teagle/kokoro-onnx/releases (tag `model-files-v1.0`).
- Packages: `pip install phonemizer==3.6.0 espeakng-loader==0.2.4`, then
  `pip install --no-deps --ignore-requires-python kokoro-onnx==0.6.1`. The package declares Python
  3.13 at most, but works on 3.14.
- The packaged `.exe` includes the packages, `espeak-ng.dll` and its data (`packaging/aurora.spec`).
  The model stays in the data folder.
