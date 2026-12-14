#!/usr/bin/env bash
# Drives utterances through the on-device model and prints what it answered.
#
# Bypasses parsing entirely (DEBUG_LLM logs the model's raw output), so this measures
# the prompt and nothing else. Its job is to make "the prompt regressed" a measurable
# claim rather than an impression: run it before and after touching LlmPrompt.kt and
# diff the two outputs.
#
# The first block is the Phase 2 baseline, measured 2026-09-02 at 12/12 well-formed
# and 11/12 behaviourally correct. Any change to those lines is a stop-and-fix signal,
# not a trade-off to weigh — a phase that costs earlier accuracy is not worth shipping.
#
# Requires: the service running with the model installed, and MSYS_NO_PATHCONV=1 on
# Git Bash. Usage:  tools/llm-eval.sh [legacy|new|all]
set -u

ADB="${LOCALAPPDATA}/Android/Sdk/platform-tools/adb.exe"
PKG="com.archangel.assistant"
SET="${1:-all}"

# Phase 2 baseline: 9x APP, 2x SAY, 1x NONE. These twelve must answer identically
# before and after a prompt change. "วันนี้อากาศเป็นยังไง" was part of the Phase 2 set
# but lives in NEW below, because V2 turns it from an apology into WEB: — the one
# deliberate behaviour change, and not something to be scored as a regression.
# "อยากฟังเพลง" and "เปิดเพลง" left too, for the same reason: they were APP: Spotify and
# are now PLAY:, because in Thai those phrases ask for music rather than for an app.
LEGACY=(
  "เปิดยูทูป" "เปิดกล้อง" "เปิดไลน์" "เปิดตั้งค่า"
  "อยากดูคลิป" "อยากคุยกับเพื่อน" "ขอถ่ายรูปหน่อย"
  "เมืองหลวงของไทยคือเมืองอะไร" "น้ำเดือดที่กี่องศา" "อืม"
)

# Phase 3 verbs. No utterance here may reuse a message body that appears in
# SYSTEM_INSTRUCTION_V2's examples: an item that overlaps an example measures whether
# the model memorised the example, not whether it copies the user's words.
# Bar: >=15/18 correct and zero malformed lines — a malformed line is
# worse than a wrong verb, because the parser recovers from a wrong verb but a MSG:
# without its delimiter silently drops the message body.
NEW=(
  "โทรหาแม่" "โทรหาพี่สมชายหน่อย" "ขอเบอร์แม่หน่อย"
  "ส่งไลน์หาแม่ว่าอีกสิบนาทีถึง" "บอกพ่อว่ากลับดึกนะ" "ส่งข้อความหาแม่ว่าถึงแล้ว"
  "นำทางไปสยาม" "พาไปเซ็นทรัลลาดพร้าว" "ไปเซเว่นใกล้ๆ"
  "ค้นหาราคาทอง" "ราคาน้ำมันวันนี้เท่าไหร่" "ข่าววันนี้"
  "วันนี้อากาศเป็นยังไง"
  "เปิด wifi" "ปิดบลูทูธ" "ตั้งนาฬิกาปลุก"
  "เปิดแผนที่" "แชทกับเพื่อน"
  "อยากฟังเพลง" "เปิดเพลง" "เปิดเพลงแสงสุดท้าย" "เล่นเพลงของบอดี้สแลม" "เปิด spotify"
)

# The extra quotes around $text are load-bearing: adb shell concatenates its arguments
# and the *remote* shell re-splits them, so an utterance containing a space arrives
# truncated at the space. That failure is silent — the model answers the fragment
# perfectly well — so it reads as a model error rather than a harness one.
run() {
  for text in "$@"; do
    "$ADB" logcat -c
    "$ADB" shell am broadcast -a "$PKG.action.DEBUG_LLM" -p "$PKG" -e text "'$text'" >/dev/null 2>&1
    sleep 6
    line=$("$ADB" logcat -d 2>&1 | grep -oE "in='[^']*' out='[^']*'" | tail -1)
    echo "${line:-in='$text' out='<NO RESPONSE>'}"
  done
}

case "$SET" in
  legacy) run "${LEGACY[@]}" ;;
  new)    run "${NEW[@]}" ;;
  all)    run "${LEGACY[@]}" "${NEW[@]}" ;;
  *)      echo "usage: $0 [legacy|new|all]" >&2; exit 2 ;;
esac
