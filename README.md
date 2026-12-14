# Archangel

A personal Android assistant that runs **entirely on the device**. It hears a wake
word, understands natural Thai with an on-device LLM, answers questions, launches
apps, and prepares deep actions — calls, messages, navigation, web searches, settings
screens — for you to confirm with one tap.

The network is used exactly twice, both during first-time setup: to download the
~40MB wake-word model and the ~2.6GB language model. After that Archangel never
touches the network again.

**Target device: Samsung Galaxy S25 Ultra (256GB), Android 16.** This is a
single-device personal build, not a general-purpose app — model size, backend, and
UI are all chosen for this phone.

Phases 1–3 are built and verified on device. Phase 4 (polish) is not started.

## What it does

| Say | Archangel does |
| --- | --- |
| "เปิดยูทูป", "อยากดูคลิป" | Opens YouTube |
| "เมืองหลวงของไทยคือเมืองอะไร" | Answers out loud, offline |
| "โทรหาแม่" | Opens the dialer with your mum's number filled in — **you** press call |
| "บอกแม่ว่าเดี๋ยวถึง" | Opens a composer with the message written — **you** press send |
| "เปิดเพลงแสงสุดท้าย" | Opens Spotify on that song, ready to play — **you** press play |
| | *(with Spotify connected it plays by itself; otherwise you tap once)* |
| "เปิดเพลย์ลิสต์ Bocchi" | Plays that playlist — or your Liked Songs for "เพลย์ลิสต์โปรด" |
| "เปิด spotify" | Opens Spotify itself. Thai distinguishes these two, and so does Archangel |
| "นำทางไปสยาม" | Opens Maps at that place |
| "ราคาน้ำมันวันนี้เท่าไหร่" | Opens a web search, instead of inventing a number it cannot know |
| "ตั้งปลุกตี 5" | Sets the alarm — Thai names hours by stretch of day, so "ตี 5" and "5 โมงเย็น" are 12 hours apart |
| "เปิด wifi" | Opens the Wi-Fi settings screen — it cannot flip the switch itself |

Everything above works with the phone offline, apart from what the destination app
itself needs (a map or a web search obviously wants a connection).

## The one design decision everything rests on

**Archangel prepares actions. It never performs the irreversible one.**

The roadmap originally called for an `AccessibilityService` that would drive other
apps' UIs directly. That was deliberately abandoned in favour of Android Intents that
open a pre-filled screen and stop. Reasons, in order of weight:

1. **Every layer above it is probabilistic.** A wake word can false-trigger on a
   passing conversation; a 2B-parameter model can mis-parse; a fuzzy name matcher can
   pick the wrong "แม่". Three probabilistic layers in series must not be able to send
   a message to the wrong person. Prepare-only makes that structurally impossible
   rather than unlikely.
2. **The app holds no `CALL_PHONE` and no `SEND_SMS` permission.** Not by convention —
   they are absent from the manifest, so no code path, present or future, can place a
   call or send a message even by mistake.
3. UI automation against other apps breaks whenever those apps change. Intents don't.
4. Android 13+ makes sideloaded apps go through the "Allow restricted settings"
   flow for accessibility access, and Android 17 blocks `AccessibilityService`
   entirely for non-assistive apps under Advanced Protection Mode.

This is why every spoken confirmation says *prepared, now tap* — "เปิดหน้าโทรหาแม่ให้
แล้วค่ะ กดโทรออกได้เลย", never "โทรหาแม่ให้แล้วค่ะ". You are usually not looking at the
screen when it speaks, so the wording is a safety feature, not copywriting.

## Architecture

One pipeline, three parsers stacked as decorators, each falling back to the next:

```
raw text
   │
   ▼
LlmActionParser ──── model unavailable / timeout / garbled ──┐
   │ understands natural phrasing                             │
   ▼                                                          ▼
KeywordDeepActionParser ── no deep-action phrase ───▶ RuleBasedActionParser
   │ explicit "โทรหา X", "นำทางไป Y"                          │ "เปิด X" + fuzzy match
   ▼                                                          ▼
                        Action  ──▶  ActionExecutor  ──▶  Intent + spoken confirmation
```

The consequence worth stating plainly: **deleting the language model degrades
Archangel to Phase 1 + explicit keywords, and nothing breaks.** Every failure the
model can produce — missing file, failed GPU init, timeout, malformed output — lands
in the keyword path rather than in an error.

### Key types

- **`command/Action`** — a sealed interface of pure data with *no Android types*:
  `OpenApp`, `Speak`, `Dial`, `ComposeSms`, `ShareToLine`, `PlayMedia`, `Navigate`, `WebSearch`,
  `OpenSystemScreen`, `Failed`, `Unrecognized`. Being pure data is what lets the
  entire parsing layer be unit-tested as plain JVM code, and being sealed means adding
  a capability forces `ActionExecutor`'s `when` to handle it.
- **`command/ActionParser`** — `parse(rawCommand, onResult)`. Callback-shaped rather
  than returning a value, so on-device inference can take a second or two without the
  interface changing.
- **`command/ActionExecutor`** — turns an `Action` into an Intent and a spoken
  confirmation. Every launch is wrapped in `try/catch ActivityNotFoundException` with a
  fallback chain (`Navigate` → `WebSearch`; `WebSearch` → a Google URL; `ShareToLine` →
  the generic share sheet; `OpenSystemScreen` → the top-level settings screen).
- **`command/DeepActionFactory`** — the single place that builds contact-bearing
  actions, shared by the LLM and keyword parsers so the two cannot drift on decisions
  that matter (see the digits guard below).

### Phase 2: the on-device model

- Runtime **LiteRT-LM** `0.16.1`, model **`gemma-4-E2B-it.litertlm`** (2.59GB,
  Apache 2.0 and ungated, which matters because most Gemma repos are licence-gated and
  could not be downloaded in-app).
- **GPU backend**, falling back to CPU. NPU is not possible: the published AAR ships no
  `libLiteRtDispatch_Qualcomm.so`.
- Measured on device: GPU init 3.4–7.4s cold, **inference 270–1400ms** per Thai turn,
  ~2.7GB PSS resident.
- The model **never emits package names.** It echoes an app name in the user's own
  words and the rule-based matcher resolves it against what is actually installed, so
  a hallucinated package name cannot reach an Intent.

**The protocol** (`llm/LlmPrompt.kt`) is one line, one of seven forms:

```
APP: <app or setting name>        CALL: <person>
MSG: <person> | <message>         NAV:  <place>
PLAY: <song or artist>            WEB:  <query>
SAY: <Thai answer>                NONE
```

Every form carries a payload, with no exceptions — a marker alone is not a valid reply.
That regularity is load-bearing rather than tidy: `PLAY:` was briefly allowed to stand
on its own for "play something, anything", and within one build the model started
answering "อยากดูคลิป" with a bare `ยูทูป` and no marker at all. Asking for music
without naming any is `APP: Spotify` instead, which costs nothing — with no song named
there is nothing to open but the app.

Settings deliberately have **no verb of their own** — "เปิด wifi" is `APP: wifi`,
resolved by a curated trigger table. Every added verb is another chance for a small
model to pick the wrong one, so folding an eighth form into an existing one was the
cheapest correctness available.

`LlmResponseParser` is deliberately tolerant of what small models actually do:
markdown they were told not to use, bullets, quotes, full-width colons, wrapped lines.
One asymmetry is load-bearing: **`SAY:` absorbs following lines but `MSG:` never
does**, because a truncated answer is a nuisance while a message body that swallowed
the model's trailing chatter would be handed to another person.

The previous prompt is kept verbatim as `SYSTEM_INSTRUCTION_V1`, so rolling back is
one identifier — and a genuine rollback, since under V1 the deep verbs simply never
fire and Phase 3 keeps working through the keyword path.

### Phase 3: contacts and deep actions

`contacts/ContactMatcher` is pure Kotlin and deliberately **stricter than the app
matcher**. The app matcher's fuzzy threshold is `length * 0.34`, floored at 1 — under
which "แม่" would match "แม้" or "แมว" essentially at random. A wrong app is a shrug; a
wrong person is a privacy leak. Contacts get a tiered ladder instead:

```
exact → kinship alias → name token → prefix → fuzzy (length ≥ 4 only, 1 edit; 2 above 7 chars) → phonetic
```

The last rung exists because speech recognition runs in Thai while a real address book
does not: on the target device, 756 contacts written in a mix of scripts. Saying "จอห์น"
could never reach a contact stored as "JOHN", with no symptom other than the name
appearing not to exist. `contacts/NamePhonetics` reduces both spellings to a rough
shared sound key and compares them for **exact equality** — no fuzzy matching on top,
since allowing edits on an approximation is how a message reaches the wrong person.

It applies **only across scripts**. A phonetic key drops tone, so between two Thai names
it would make "แม่" and "แม้" identical — reintroducing exactly the failure the fuzzy
rung was narrowed to avoid. Between two Thai spellings the written tiers are already
right, so there is nothing to gain and a person to lose.

Ties break deterministically: match tier, then starred, then times contacted, then
name. There is no "which แม่ did you mean?" — each turn is a fresh conversation with no
memory, so a clarifying question is a dead end the user cannot answer. Picking
deterministically is safe *only because* the dialer then shows the choice before
anything happens.

**The digits guard.** A numeric `CALL:`/`MSG:` payload is accepted as a literal phone
number only if those same digits also appear in what the user actually said. Reading a
number aloud is reasonable and the dialer makes it safe; a number the *model* produced
would be plausible, unverifiable, and one tap from calling a stranger.

**With `READ_CONTACTS` denied**, calling says so honestly rather than reporting "not
found"; messaging still works completely, because LINE's share sheet cannot target a
recipient anyway; navigation, search, settings and app launching are untouched. That is
why onboarding does not gate on the permission.

### Privacy in the logs

From Phase 3 on, a command can be a message body or a person's name, and logcat is
readable over USB and by anything holding `READ_LOGS`. So content goes through
`util/logPrivate`, which compiles to nothing in a release build, while plain `Log`
lines describe only *what the code did*. `ContactTarget.toString()` redacts to the last
four digits, because an `Action` is logged on every turn.

## Wake word: "Hey/Hello/Ok Uriel" and "Hey/Hello/Ok Gabriel"

`OverlayService` listens continuously using [Vosk](https://alphacephei.com/vosk) in
**grammar-constrained mode** — restricted to those six phrases plus `[unk]`, so it
cannot transcribe arbitrary speech. On detection it acknowledges, then listens for a
command.

**Trigger words must exist in the model's lexicon.** Vosk does *not* guess a
pronunciation for an unknown spelling — it drops the word from the grammar entirely,
logging `Ignoring word missing in vocabulary: '<word>'` once, after which any phrase
containing it can never match, with no other symptom. An on-device probe established
that `uriel` **is** in the lexicon while `phariel` is **not** (nor are respellings like
`fariel`/`ooriel`, an earlier wrong guess that only broke an otherwise-working
`uriel`). Hence **Gabriel replaces Phariel** — in-lexicon, and a fellow archangel.

Probe any new trigger word the same way before adopting it:

```bash
adb logcat -d | grep "missing in vocabulary"
```

**Detection keys off the name alone**, since Vosk often decodes only part of an
utterance. A bare prefix ("hey"/"ok") never triggers.

**Confidence gating was necessary.** Loose name-only matching produced ~10 ambient
false triggers in one session — the app opening itself while nobody was speaking to it.
Measuring per-word confidence showed ambient matches scoring ≈0.61 against 1.0 for a
genuine utterance, so `MIN_CONFIDENCE = 0.85` is applied to the lead-in + name pair.
False triggers went to zero. Re-triggers are additionally debounced for 5s and ignored
entirely while a turn is in progress.

Vosk also keeps its partial hypothesis across pause/resume, which made Archangel
retrigger on its own previous decode ("hey uriel" → "hey uriel uriel"); `recognizer.reset()`
on resume fixes it.

## Building and running

Android Studio's bundled JBR is JDK 25, which Gradle 8.13's embedded Kotlin-DSL script
compiler cannot parse (`JavaVersion.parse: 25.0.2`). Use JDK 17. There is no `gradlew`
checked in, so invoke the cached distribution directly:

```bash
JAVA_HOME="C:/path/to/jdk-17" \
  "$USERPROFILE/.gradle/wrapper/dists/gradle-8.13-bin/"*/gradle-8.13/bin/gradle.bat \
  :app:assembleDebug
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Then in the app: grant microphone, overlay, notifications and (optionally) contacts,
download both models, and tap "เริ่มใช้งาน Archangel".

Offline *command* recognition (as opposed to the wake word, which is always offline)
needs the device's on-device language pack installed, via Settings → General
management → Voice input. Without it `SpeechRecognizer` silently falls back to online
recognition.

### Testing

**94 unit tests**, all pure JVM — no device, no 2.6GB model:

```bash
JAVA_HOME="C:/path/to/jdk-17" gradle.bat :app:testDebugUnitTest
```

Note `testOptions { unitTests { isReturnDefaultValues = true } }` in the build file:
the parsers call `android.util.Log`, which would otherwise throw.

`OverlayService` registers a debug-only broadcast receiver so the whole pipeline can be
driven from a shell without speaking:

```bash
adb shell am broadcast -a com.archangel.assistant.action.DEBUG_COMMAND -p com.archangel.assistant -e text "'โทรหาแม่'"
```

The `-p <package>` flag is **required** — without it the broadcast reports success and
is never delivered. Quote the text twice as shown, or `adb shell` re-splits a phrase
containing a space and the app sees only the first word.

`tools/llm-eval.sh` measures the prompt against a frozen battery, so "the prompt
regressed" is a measurable claim rather than an impression:

```bash
bash tools/llm-eval.sh legacy   # 12 Phase 2 utterances — must not change
bash tools/llm-eval.sh new      # 18 Phase 3 utterances
```

Current: **12/12 legacy, 18/18 new, zero malformed lines.**

To exercise the keyword path with the model still installed, rename it — `isModelReady()`
is a per-call file check, so this disables and restores the LLM with no rebuild:

```bash
adb shell run-as com.archangel.assistant mv no_backup/gemma-4-E2B-it.litertlm no_backup/gemma.off
```

On Git Bash, prefix any adb command containing a device-side path with
`MSYS_NO_PATHCONV=1`, or `/data/local/tmp` gets rewritten into `C:/Program Files/Git/data/...`.

## Trade-offs worth knowing before daily use

- Android shows a persistent microphone indicator the entire time Archangel runs.
  Expected OS behaviour for continuous capture; not fixable from the app.
- Battery drain is measurably higher than tap-to-talk.
- The model holds ~2.7GB resident while loaded.
- Samsung's background-app management may eventually kill the foreground service. If
  wake words stop working, set Settings → Apps → Archangel → Battery → **Unrestricted**.
- The model sometimes politens a dictated message, appending ค่ะ to your words. Since
  nothing sends without your tap, you see it in the composer first. It is not corrected
  in code, because stripping trailing particles would corrupt messages where you
  genuinely said ค่ะ.

### Playing music

With a Spotify account connected (Premium, one-time OAuth in onboarding), "เปิดเพลง X"
actually plays — in under a second when Spotify is already a known device, without the
screen moving at all: the Web API is asked to search, a device is waited for, and playback
starts. This is the **only** part of Archangel that uses the network in normal use —
justified because streaming music needs it anyway, and because every offline route was
measured and failed. Without a connection, or offline, it falls back to opening the song
for one tap.

Three things that only surfaced on device, kept here because each looked correct in code:

- `Theme.NoDisplay` on the OAuth redirect activity **crashes** — it requires `finish()`
  before `onResume()` returns, and the activity must outlive a token exchange.
- **A freshly-launched Spotify is not yet a device.** `/me/player/devices` is empty for
  about a second after the app opens, so playback silently did nothing until the lookup
  was made to poll.
- **Spotify's own top search hit is often the wrong song.** `limit=1` for "แสงสุดท้าย"
  returned "เสี้ยววินาที" — same artist, different track — which played perfectly and
  looked like a bug here. The search now takes eight results and prefers an exact title,
  then a prefix (catching "ความเชื่อ (feat. …)"), then rank order so that artist-only
  queries still work.

### Why the on-device routes do not work

Asked to "play song X", Archangel lands Spotify on that song and stops. That is not a
shortcut — it is the limit of what a sideloaded app can do, established by measurement
rather than assumption:

- `MEDIA_PLAY_FROM_SEARCH` only ever opens the search screen. Sent with a specific-song
  media focus, with the artist, package-targeted and system-resolved: `dumpsys audio`
  counts zero music streams every time.
- Going through the app's own `MediaSession` **does** work for transport control — with
  notification-listener access, `play()` moved Spotify from PAUSED to PLAYING and audio
  genuinely started. But `playFromSearch`, the one command that chooses a song, is
  ignored: three sends over six seconds left the state PAUSED, and sent mid-playback it
  did not change the track. YouTube Music answers it with `ERROR`. Spotify *advertises*
  `ACTION_PLAY_FROM_SEARCH` in its `actions` bitmask, so the refusal is about **who is
  asking**, not what was asked.
- **YouTube does start audio, and that is a trap.** It opens the search results and
  autoplays whatever is on top — frequently a *sponsored* video. Asked for
  "ยาพิษ บอดี้สแลม" it played "D GERRARD - พระจันทร์เต็มดวง", labelled ได้รับการสนับสนุน,
  while the real Bodyslam track sat below unplayed. With no ad served it plays the
  right thing, so a stream counter reads as success — which is exactly why it is
  not used. Unpredictably playing an advert is worse than predictably not playing.
- The system assistant is exempt because it holds `MEDIA_CONTENT_CONTROL`, whose
  protection level is `signature|privileged`. `pm grant` refuses it for a normal app as
  *"not a changeable permission type"* — the OS declines, whatever the user wants.

Notification-listener access was therefore built, tested, and removed. It is a broad
permission and it bought only pause/resume, not song selection. Asking for it would have
been charging the user privacy for a feature that does not exist.

## Roadmap

- **Phase 4** (not started) — per-app action templates, richer confirmations, a
  settings UI.

Sideloaded for personal use, not intended for Play Store.
