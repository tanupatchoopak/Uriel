# PLAN — current state and next work

_The current state only, not a log. Over ~200 lines: move finished entries to `docs/archive/PLAN-<date>.md` and leave a pointer._

## Current checkpoint (2026-12-16)
Phases 1–3 are complete and were verified on device (see DECISIONS D-003 to D-012 for what each phase settled). Phase 4 (settings and confirmations) is partly done:

- **M0–M3 done, verified on device 2026-09-10.** `settings/ArchangelPrefs`, a settings pane in `MainActivity`, TTS rate and pitch, wake-word sensitivity sliders, and an LLM on/off toggle. Changes take effect without restarting the service (D-013).
- **M4 in-app search: built, not verified on device.** `command/AppSearch.kt` and `AppSearchParser.kt` cover YouTube, Maps, Play Store and Spotify search. The change is **uncommitted**: `AppSearch.kt`, `AppSearchParser.kt` and `AppSearchParserTest.kt` are new, and `Action.kt`, `ActionExecutor.kt`, `OverlayService.kt`, `strings.xml` and `.gitignore` are modified.
- **M5 confirmation content: done** (D-016).
- **M6 active-wake-words setting: not started.**
- Unit tests: **151 pass, 0 fail, 0 skipped**. `:app:testDebugUnitTest` exited 0 on 2026-12-16. Gradle found the task up to date, so the results are from the 2026-12-15 run on the same inputs, which include the uncommitted M4 code.
- Device-only behaviour last measured: `tools/llm-eval.sh` legacy 10/10, new 23/23, zero malformed (2026-09-04). The prompt has not changed since; not re-run today.
- **Not verified:** the speech-alternatives retry for playlist names (built 2026-09-10, never tested with real speech). The app as a whole working offline has also never been proven; only the Spotify path was exercised with `DEBUG_OFFLINE`.

## Next
1. Verify M4 on device: "หาคลิปแมวในยูทูป", a Maps search, a Play Store search and a Spotify search each open the right app on the right results screen, and the `detail:` log line matches. Then commit M4.
2. Probe Shopee, Lazada and TikTok search deep links on device before adding them to `SearchApp`. Add only the ones that land on results.
3. M6: setting for which wake words are active. "Done" means it is read at point of use (D-013) and verified on device without a restart.
4. Say "เปิดเพลย์ลิสต์โปรด" aloud to confirm the alternatives retry picks the right hypothesis.

## Later / ideas
- README is stale: it still says 94 unit tests and "Phase 4 (not started)". Refresh it once M4 is committed.
