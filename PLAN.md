# PLAN — current state and next work

_The current state only, not a log. Over ~200 lines: move finished entries to `docs/archive/PLAN-<date>.md` and leave a pointer._

## Current checkpoint (2026-12-16)
Phases 1–3 are complete and were verified on device (see DECISIONS D-003 to D-012 for what each phase settled). Phase 4 (settings and confirmations) is partly done:

- **M0–M3 done, verified on device 2026-09-10.** `settings/ArchangelPrefs`, a settings pane in `MainActivity`, TTS rate and pitch, wake-word sensitivity sliders, and an LLM on/off toggle. Changes take effect without restarting the service (D-013).
- **M4 in-app search: built, verified on device 2026-12-16.** `command/AppSearch.kt` and `AppSearchParser.kt` cover YouTube, Maps, Play Store, Spotify and Shopee search.
  - Test method: the debug broadcast, with the `detail:` log line checked and a screenshot of each screen.
  - Verified: "หาคลิปแมวในยูทูป", "หาร้านกาแฟในแผนที่", "ค้นหาแอปสแกนเอกสารใน play store", "หาเพลงแสงสุดท้ายในสปอติฟาย" and "เปิดยูทูปหาเพลงบอดี้สแลม" each landed on that app's results screen for the right query.
  - Shopee was added and verified on device on 2026-12-16: "หาร่มกันแดดในช้อปปี้" and "เปิดช้อปปี้หาเคสมือถือ" both land on Shopee's results. It uses the https link, because `shopeeth://` drops the query (see the comment in `AppSearch.kt`).
  - "เปิดยูทูป" still gives `OpenApp`.
  - Not tested by spoken input.
- **M5 confirmation content: done** (D-016).
- **M6 active-wake-words setting: not started.**
- Unit tests: **152 pass, 0 fail**. `:app:testDebugUnitTest` ran on 2026-12-16 with the Shopee change included.
- Device-only behaviour last measured: `tools/llm-eval.sh` legacy 10/10, new 23/23, zero malformed (2026-09-04). The prompt has not changed since; not re-run today.
- **Not verified:** the speech-alternatives retry for playlist names (built 2026-09-10, never tested with real speech). The app as a whole working offline has also never been proven; only the Spotify path was exercised with `DEBUG_OFFLINE`.

## Next
1. M6: setting for which wake words are active. "Done" means it is read at point of use (D-013) and verified on device without a restart.
2. Say "เปิดเพลย์ลิสต์โปรด" aloud to confirm the alternatives retry picks the right hypothesis.

## Later / ideas
- Lazada and TikTok search links: neither app is installed on the phone, so they were not probed. Probe and add them only if the owner installs them.
- After a debug-broadcast command, the overlay panel stays open on "กำลังคิด..." on top of the opened app for at least 15 s. This happens with the old command "เปิดยูทูป" too, so it is not M4. Not yet checked whether it also happens with spoken commands.
- README is stale: it still says 94 unit tests and "Phase 4 (not started)". Refresh it (M4 is now committed).
