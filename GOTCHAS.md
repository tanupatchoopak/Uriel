# GOTCHAS

_Repeatable, non-obvious traps only. Each: symptom / cause / avoidance / verification._

## Gradle fails with `JavaVersion.parse: 25.0.2`
- Symptom: The build fails before compiling anything.
- Cause: Android Studio's bundled JBR is JDK 25, which Gradle 8.13's Kotlin-DSL compiler cannot parse. The repo has no `gradlew`.
- Avoid: Set `JAVA_HOME` to JDK 17 (`~/.jdk/temurin-17` on the dev machine) and run the cached `~/.gradle/wrapper/dists/gradle-8.13-bin/*/gradle-8.13/bin/gradle.bat` directly. Keep long-lived tools out of the session scratchpad, which gets cleaned.
- Verify: `:app:testDebugUnitTest` runs.

## Git Bash rewrites device paths in adb commands
- Symptom: `adb push … /data/local/tmp` or `run-as … cp` fails, or writes to `C:/Program Files/Git/data/...`.
- Cause: MSYS path conversion.
- Avoid: Prefix any adb command that contains a device-side path with `MSYS_NO_PATHCONV=1`.
- Verify: `adb shell ls /data/local/tmp` shows the file.

## Debug broadcasts report success but never arrive
- Symptom: `am broadcast` prints "Broadcast completed" and nothing happens.
- Cause: `OverlayService` is not exported. The debug receiver is runtime-registered and needs the package named.
- Avoid: Always pass `-p com.archangel.assistant`. Quote the text twice (`-e text "'…'"`), or `adb shell` re-splits a phrase containing a space and the app sees only the first word. That looks like a model error.
- Verify: The `detail: '<cmd>' -> <action>` log line shows the full phrase.

## Reading someone else's turn from logcat
- Symptom: A test seems to resolve to the wrong contact or song.
- Cause: The owner uses the phone during tests. The newest log line can be their own turn.
- Avoid: grep for the exact command you sent. `ActionExecutor` logs `detail: '<cmd>' -> <action>` on one line for this reason.
- Verify: The command in the log line matches the one sent.

## Model `-gpu` variant does not load
- Symptom: Engine creation fails with `NOT_FOUND` on both backends.
- Cause: The `-gpu` `.litertlm` has no `TF_LITE_PREFILL_DECODE` section for litertlm-android 0.16.1.
- Avoid: Use the canonical `gemma-4-E2B-it.litertlm` (2,588,147,712 bytes). See D-004.
- Verify: The byte count matches and the `DEBUG_LLM` probe answers.

## First inference fails: "Can not find OpenCL library"
- Symptom: The engine initializes on GPU, then the first `generate()` fails.
- Cause: Missing `<uses-native-library>` entries.
- Avoid: Keep `libOpenCL.so` and `libvndksupport.so` declared with `required="false"` in the manifest.
- Verify: The first turn returns a protocol line.

## Constrained decoding kills the process
- Symptom: SIGTRAP inside `liblitertlm_jni.so` on the first inference.
- Cause: `ResponseFormat.regex` with `enableResponseFormat = true` is accepted and then crashes natively.
- Avoid: Keep `LlmPrompt.CONSTRAIN_OUTPUT = false`. See D-005.
- Verify: `tools/llm-eval.sh` reports zero malformed lines without it.

## `Message.text` does not exist in LiteRT-LM
- Symptom: Code written from the docs does not compile.
- Cause: The docs are wrong.
- Avoid: Read `message.contents.contents` and filter `Content.Text`.
- Verify: It compiles.

## A prompt "regression" that is really sampling noise, or the reverse
- Symptom: One eval run differs from the last one.
- Cause: At temperature 0.1 this model is effectively deterministic, so a change that repeats is real.
- Avoid: Re-sample 3× before concluding anything. Run `bash tools/llm-eval.sh legacy` and `new` before and after every prompt change. Never reuse a message body from a prompt example as an eval utterance.
- Verify: The result is the same across 3 samples.

## Vosk drops out-of-lexicon words
- Symptom: The wake word silently never matches.
- Cause: Vosk drops unknown grammar words. It logs only `Ignoring word missing in vocabulary: '<word>'`.
- Avoid: Probe candidate words by putting them in the grammar and running `adb logcat -d | grep "missing in vocabulary"`. When a wake word "does nothing with no log line", also check whether the name survived from the partial to the final decode (Vosk often collapses it to `[unk]`) before you touch thresholds.
- Verify: The panel opens on the spoken phrase.

## Tapping onboarding buttons by fixed coordinates
- Symptom: The 2.6 GB model gets deleted.
- Cause: "ลบโมเดล" sits directly above "เริ่มใช้งาน Archangel". One added row shifts the layout.
- Avoid: Screenshot and locate the button every time. Recover by pushing the spare model copy (`~/.archangel-models/`) to `/data/local/tmp`, then `run-as com.archangel.assistant cp … no_backup/` (about 85 s, no re-download).
- Verify: `run-as … ls -l no_backup/` shows the full byte count.

## Measuring whether music is actually playing
- Symptom: "Playback works" turns out to be a PiP video or a call.
- Cause: `dumpsys audio | grep state:started` counts every stream. `query-activities` output cut off with `head` hid Spotify's handler once.
- Avoid: Force-stop all players for a baseline, filter for `CONTENT_TYPE_MUSIC`, and compare the media session's `description=` with the song you requested. Never truncate a `query-activities` list before claiming an app has no handler. Log track names, not URIs.
- Verify: `description=` matches the requested title.

## Spotify plays on the laptop, or not at all
- Symptom: Spotify returns `play -> 204` and the phone is silent.
- Cause: A signed-in desktop stays `is_active`. A freshly launched Spotify is not a device for about 1 s.
- Avoid: Target `type == "Smartphone"` and use `awaitDevice()`. See D-010.
- Verify: The log shows `using phone '…'` and the session shows `state=PLAYING`.

## Widening Spotify `SCOPES` does not upgrade the token
- Symptom: New endpoints return 403.
- Cause: The existing token keeps its old grant.
- Avoid: Disconnect and reconnect Spotify in the app after changing `SCOPES`.
- Verify: `/me/tracks` returns 200.

## `Theme.NoDisplay` on the OAuth redirect activity crashes
- Symptom: "Unable to resume activity".
- Cause: NoDisplay requires `finish()` before `onResume()`, but the activity must outlive a network call.
- Avoid: Use `Theme.Translucent.NoTitleBar`.

## Offline testing while tethered
- Symptom: Airplane mode cuts adb.
- Cause: The dev machine tethers from the phone under test.
- Avoid: Send the `DEBUG_OFFLINE` broadcast (debug builds only). It points `SpotifyPlayer.API` at `offline.invalid`, which fails in about 50 ms. This covers only the Spotify path.

## Foreground-service notification silently missing
- Symptom: There is no notification and no stop control.
- Cause: `POST_NOTIFICATIONS` was declared but not requested at runtime (Android 13+).
- Avoid: Request it at runtime. After every `adb install -r`, re-tap start in the app, because a reinstall stops the service.

## Model download and Gradle in parallel
- Symptom: "No such host is known (dl.google.com)", or `curl` exits 0 with a truncated file.
- Avoid: Don't run both at once. Always check the byte count.
