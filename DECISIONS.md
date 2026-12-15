# DECISIONS (append-only)

_Supersede an entry by adding a new one that references it; never edit an old entry's text. The only change to an old entry is a `> Superseded by D-NNN (<date>): ...` or `> Update <date>: ...` line under its heading. Add every entry to the index._

D-001 to D-016 were made between 2026-08-26 and 2026-12-16 and recorded on 2026-12-16 from the project's working notes. The README explains the architecture and the reasons behind it. These entries record the choices and what they rule out.

## Index
- D-001 — 2026-08-26 — Single device, sideloaded, offline-first
- D-002 — 2026-08-26 — Rebuilds restructure seams, never rewrite working logic
- D-003 — 2026-09-01 — Wake words: Uriel and Gabriel only
- D-004 — 2026-09-02 — LiteRT-LM + canonical Gemma 4 E2B on GPU, not llama.cpp
- D-005 — 2026-09-02 — One-line text protocol, unconstrained decoding, rule-based fallback
- D-006 — 2026-09-03 — Prepare-only deep actions via Intents, no AccessibilityService
- D-007 — 2026-09-03 — Prompt V2 frozen alongside V1; settings get no verb
- D-008 — 2026-09-03 — Content-carrying logs go through `logPrivate`
- D-009 — 2026-09-04 — Cross-script phonetic contact tier, deterministic tie-break
- D-010 — 2026-09-04 — Music plays through the Spotify Web API
- D-011 — 2026-09-04 — Free text the model rewrites is read from `rawCommand`
- D-012 — 2026-09-04 — Parsers that need the user's words sit outside the model
- D-013 — 2026-09-10 — Settings are read at point of use
- D-014 — 2026-09-10 — No confirmation turn, no multi-turn state
- D-015 — 2026-09-10 — Duplicate-name ties stay alphabetical; no call-log access
- D-016 — 2026-12-16 — Phase 4 M4 re-scoped to in-app search; M5 judged done
- D-017 — 2026-12-16 — In-app search covers only apps on the phone; no Lazada or TikTok

## D-001 — 2026-08-26 — Single device, sideloaded, offline-first
Status: accepted
Decision: Archangel targets the Samsung Galaxy S25 Ultra only and is sideloaded, not published to the Play Store. The network is used only for the one-time model download. Spotify playback (D-010) is the single exception.
Rationale: Model size and backend can be chosen for one chipset and one RAM size. An app built this way would not pass Play Store review.
Consequences: Older Android versions, other screen sizes and other Android skins are out of scope.
Evidence: README.md § What it does

## D-002 — 2026-08-26 — Rebuilds restructure seams, never rewrite working logic
Status: accepted
Decision: A "รื้อ" (rebuild) of a phase restructures the extension points and keeps working logic as it is. The Phase 1 rebuild split one parser/executor into `ActionParser` → sealed `Action` → `ActionExecutor`. Multi-file architectural changes go through plan mode and the owner's approval, one phase at a time.
Rationale: The existing code already handles real Android quirks (mic hand-off, TTS sequencing). Rewriting it would bring those bugs back.
Evidence: `command/ActionParser.kt`, `command/Action.kt`, `command/ActionExecutor.kt`

## D-003 — 2026-09-01 — Wake words: Uriel and Gabriel only
Status: accepted
Decision: The wake words are "Hey/Hello/Ok Uriel" and "Hey/Hello/Ok Gabriel". "Phariel" is not used.
Rationale: Vosk silently drops grammar words that are not in its lexicon (see GOTCHAS § Vosk drops out-of-lexicon words). Probing showed uriel and gabriel are in the lexicon and phariel is not. The owner chose Gabriel over Ariel.
Consequences: Probe any new trigger word before adopting it. Phariel can come back only if the STT model changes.
Evidence: README.md § Wake word

## D-004 — 2026-09-02 — LiteRT-LM + canonical Gemma 4 E2B on GPU, not llama.cpp
Status: accepted
Decision: The runtime is `com.google.ai.edge.litertlm:litertlm-android:0.16.1` (from `google()`). The model is `litert-community/gemma-4-E2B-it-litert-lm`, canonical `gemma-4-E2B-it.litertlm` file, on the GPU backend.
Rationale: LiteRT-LM has an official Kotlin API and is one Gradle line, where llama.cpp would need JNI. This model repo is Apache-2.0 and not gated, so the app can download it. NPU fails because the AAR ships no Qualcomm dispatch library. The `-gpu` variant does not load (see GOTCHAS).
Evidence: README.md § Phase 2; verified on device 2026-09-02: GPU init 3.4–7.4 s, 270–1100 ms per Thai turn, about 2.7 GB PSS.

## D-005 — 2026-09-02 — One-line text protocol, unconstrained decoding, rule-based fallback
Status: accepted
Decision: The model answers with one line in a marker protocol (`APP:` `CALL:` `MSG:` `NAV:` `WEB:` `PLAY:` `SAY:` `NONE`). It never emits package names; `RuleBasedActionParser` resolves the app name the model echoes. Any malformed output falls back to the rule-based parser. Constrained decoding stays off (`LlmPrompt.CONSTRAIN_OUTPUT = false`).
Rationale: Constrained decoding is C++-only, and through the Kotlin API it crashes the native library. Every protocol form must carry a payload: a payload-less `PLAY:` example taught the model to drop markers.
Evidence: `llm/LlmPrompt.kt`, `LlmResponseParserTest`

## D-006 — 2026-09-03 — Prepare-only deep actions via Intents, no AccessibilityService
Status: accepted
Decision: Calls, messages, navigation, search and settings open the target app pre-filled. The user performs the final irreversible action. The manifest has no `CALL_PHONE` and no `SEND_SMS`.
Rationale: Every layer above this one (wake word, LLM, fuzzy matching) is probabilistic. Prepare-only means the app cannot message the wrong person, and it does not break when other apps change their UI. It also avoids the restricted-settings flow that Android 13+ imposes on sideloaded accessibility apps.
Evidence: README.md § The one design decision everything rests on; verified 2026-09-03: "โทรหาแม่" leaves `dumpsys telecom` at 0 calls.

## D-007 — 2026-09-03 — Prompt V2 frozen alongside V1; settings get no verb
Status: accepted
Decision: `SYSTEM_INSTRUCTION_V1` stays frozen verbatim, so rolling back is a one-identifier change. "เปิด wifi" is answered `APP: wifi` and resolved by `SystemScreens`, with no settings verb. The prompt teaches with an explicit activity → app table and rules that distinguish "เปิด + setting" from "เปิด + activity".
Rationale: Each extra verb is another chance for the model to pick the wrong one. Stating a mapping as a rule worked where hoping the model generalizes from examples did not.
Evidence: `tools/llm-eval.sh`; 2026-09-04: legacy 10/10, new 23/23, zero malformed.

## D-008 — 2026-09-03 — Content-carrying logs go through `logPrivate`
Status: accepted
Decision: Logs that contain user content use `logPrivate(tag) { }` (`util/PrivateLog.kt`), which is guarded by `BuildConfig.DEBUG`. A plain `Log.d` names the step. Contacts are redacted to the last four digits by `ContactTarget.toString`.
Rationale: The string is never built in release builds. This was verified by grepping the dex of both APKs: the format strings are present in debug and absent from release.
Evidence: README.md § Privacy in the logs

## D-009 — 2026-09-04 — Cross-script phonetic contact tier, deterministic tie-break
Status: accepted
Decision: `contacts/NamePhonetics` adds a final tier for Thai↔Latin names using exact phonetic-key equality. The tier fires only across scripts (`isThaiScript` gates it). Ties are broken deterministically, and the confirmation names the person chosen.
Rationale: Speech arrives in Thai script, but the address book mixes Thai and Latin names. A refuse-on-tie rule was tried and reverted: it gave opposite answers to the same ambiguity. Romanisation needs to be consistent on both sides, not correct.
Evidence: `contacts/NamePhonetics.kt` and its tests

## D-010 — 2026-09-04 — Music plays through the Spotify Web API
Status: accepted
Decision: `spotify/` (PKCE OAuth, `SpotifyPlayer`, `SpotifyAuthActivity`) plays tracks and playlists through the Web API, always on the phone (`type == "Smartphone"`). The app launches Spotify only when the phone is not yet a Spotify Connect device. On any failure it falls back to opening the song page for one tap. The client ID lives in `local.properties` (`spotify.clientId`); the redirect URI is `archangel://spotify`.
Rationale: Every on-device route was measured and failed. `MEDIA_PLAY_FROM_SEARCH` starts no audio. The MediaSession ignores `playFromSearch` from non-privileged callers. MediaBrowser connections are refused by Spotify's allowlist. The YouTube search route autoplays sponsored results. Notification-listener access bought only pause/resume, so it was deleted.
Consequences: This is the only network use in normal operation. Do not revisit the on-device routes without re-running the probes.
Evidence: README.md § Playing music, § Why the on-device routes do not work; verified 2026-09-04: warm path 925 ms from action to playing.

## D-011 — 2026-09-04 — Free text the model rewrites is read from `rawCommand`
Status: accepted
Decision: Message bodies, playlist names and the LINE-vs-SMS channel are taken from the user's raw command, in one shared place (for example `PlayIntent.nameFrom()`), not from the model's payload. Song titles still use the payload.
Rationale: The model normalises proper nouns ("เจป็อป" → "เจแปน") and adds ค่ะ/ครับ to bodies. Do not strip particles in code, because that corrupts bodies where the user really said them.
Evidence: `command/PlayIntent.kt`

## D-012 — 2026-09-04 — Parsers that need the user's words sit outside the model
Status: accepted
Decision: `AlarmActionParser` (with `ThaiTime`) and `AppSearchParser` run before the LLM, not after it.
Rationale: The model answers "ตั้งปลุก 7 โมง" or "หาคลิปแมวในยูทูป" with `APP: …`, which loses the time or the query. `ThaiTime` returns null rather than guess which half of the day was meant.
Evidence: `command/AlarmActionParser.kt`, `command/ThaiTime.kt`, `command/AppSearchParser.kt`

## D-013 — 2026-09-10 — Settings are read at point of use
Status: accepted
Decision: Every preference in `settings/ArchangelPrefs` is read through when it is used, not captured at construction. There is no `OnSharedPreferenceChangeListener`. The LLM toggle is applied at `OverlayService`'s `isLlmAvailable` call site, not inside `LlmEngine.isAvailable()`.
Rationale: Changes take effect without restarting the service (verified). Gating inside `LlmEngine` would break the `DEBUG_LLM` probe and `tools/llm-eval.sh` whenever the toggle is off.

## D-014 — 2026-09-10 — No confirmation turn, no multi-turn state
Status: accepted
Decision: There is no spoken yes/no gate and no "which one?" follow-up question. "Richer confirmations" means richer spoken content only.
Rationale: The owner rejected the gate. Prepare-only (D-006) already puts the result on screen before anything is sent.

## D-015 — 2026-09-10 — Duplicate-name ties stay alphabetical; no call-log access
Status: accepted
Decision: When contact names tie, the alphabetical tie-break stays. A `READ_CALL_LOG` frequency fix was built and then reverted at the owner's request.
Rationale: `TIMES_CONTACTED` reads 0 on Android 10+. Asking the user to choose is ruled out by D-014. Do not rebuild the call-log fix unless asked.

## D-016 — 2026-12-16 — Phase 4 M4 re-scoped to in-app search; M5 judged done
Status: accepted
Decision: M4 (per-app templates) is now in-app search: `command/AppSearch.kt` (`SearchApp`: YouTube, Maps, Play Store, Spotify search page) plus `AppSearchParser` (D-012). M5 (confirmation content) is complete, because confirmations already name the person, song or time and say "prepared" rather than "done".
Rationale: The Spotify, LINE, settings and Maps templates already existed.
Evidence: uncommitted work in `command/AppSearch*.kt`, `AppSearchParserTest.kt`

## D-017 — 2026-12-16 — In-app search covers only apps on the phone; no Lazada or TikTok
Status: accepted
Decision: `SearchApp` holds only apps that are installed on the owner's phone and whose search link has been probed on it: YouTube, Maps, Play Store, Spotify, Shopee. Lazada and TikTok are not installed, the owner will not install them, and they are not to be added.
Rationale: An entry must be proven to land on a results screen on the device (see `AppSearch.kt`). An app that is not installed cannot be probed, and it would never be used anyway (D-001: one device).
Consequences: Don't propose Lazada or TikTok support again. A new app is added only after it is installed and its link has been probed.
Evidence: `pm list packages --user 0` on 2026-12-16 showed only `com.shopee.th` among the three.
