#!/usr/bin/env bash
set -euo pipefail

PORT=18080
python3 tools/aimode_e2e_server.py "$PORT" > e2e-server.log 2>&1 &
SRV_PID=$!
trap 'kill "$SRV_PID" 2>/dev/null || true' EXIT

sleep 1
adb reverse "tcp:${PORT}" "tcp:${PORT}"

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell settings put secure enabled_accessibility_services com.shunp.vitmobile/com.shunp.vitmobile.InputAccessibilityService
adb shell settings put secure accessibility_enabled 1

adb shell 'echo "chrome --disable-fre --no-default-browser-check --no-first-run" > /data/local/tmp/chrome-command-line'
adb shell am set-debug-app --persistent com.android.chrome
adb shell pm grant com.android.chrome android.permission.POST_NOTIFICATIONS || true

# Accessibility サービスが起動し receiver 登録が終わるまで待つ
for i in $(seq 1 20); do
  if adb logcat -d -s VIT_ACC:D | grep -q "service connected"; then
    break
  fi
  sleep 1
done

wait_page_ready() {
  local marker="${1:-Google ホームへ}"
  for i in $(seq 1 20); do
    adb shell uiautomator dump /sdcard/ui_wait.xml >/dev/null 2>&1 || true
    if adb shell cat /sdcard/ui_wait.xml 2>/dev/null | grep -q "$marker"; then
      return 0
    fi
    sleep 1
  done
  echo "Page did not render expected marker '$marker' in time"
  adb shell cat /sdcard/ui_wait.xml 2>/dev/null | head -c 2000 || true
  return 1
}

check_no_ime() {
  local tag="$1"
  local ime_info
  ime_info="$(adb shell dumpsys input_method | grep -E 'mInputShown=|mIsInputViewShown=' | head -n 4 || true)"
  echo "IME check ($tag): $ime_info"
  if echo "$ime_info" | grep -qE 'mInputShown=true|mIsInputViewShown=true'; then
    echo "FAILED ($tag): soft keyboard popped up unexpectedly!"
    return 1
  fi
}

run_case() {
  local mode="$1"
  local text="$2"
  local marker="${3:-Google ホームへ}"
  echo "=== Running E2E case mode=$mode text='$text' marker='$marker' ==="
  curl -sf -X POST "http://127.0.0.1:${PORT}/reset" >/dev/null
  adb shell am force-stop com.android.chrome
  sleep 1
  adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:${PORT}/aimode?mode=${mode}" com.android.chrome
  wait_page_ready "$marker"
  sleep 1
  adb exec-out screencap -p > "shot-${mode}-before.png"
  adb shell am broadcast -p com.shunp.vitmobile -a com.shunp.vitmobile.DEBUG_INSERT --es text "'$text'"

  local ok=0
  for i in $(seq 1 24); do
    set +e
    curl -sf "http://127.0.0.1:${PORT}/events?mode=${mode}" | python3 -c "
import json, sys
evs = json.load(sys.stdin)
bads = [e for e in evs if e.get('kind') == 'bad_click']
subs = [e for e in evs if e.get('kind') == 'submitted']
if bads:
    print('BAD_CLICK detected:', bads)
    sys.exit(2)
if any((e.get('text') or '').strip() == sys.argv[1] for e in subs):
    print('MATCHED:', subs)
    sys.exit(0)
sys.exit(1)
" "$text"
    rc=$?
    set -e
    if [ "$rc" -eq 0 ]; then
      ok=1
      break
    fi
    if [ "$rc" -eq 2 ]; then
      echo "FAILED ($mode): false-positive button clicked!"
      adb exec-out screencap -p > "shot-${mode}-fail.png"
      return 1
    fi
    sleep 0.5
  done

  adb exec-out screencap -p > "shot-${mode}-after.png"
  check_no_ime "${mode}-immediate"
  if [ "$ok" -ne 1 ]; then
    echo "FAILED ($mode): submitted event not received"
    curl -s "http://127.0.0.1:${PORT}/events" || true
    adb shell run-as com.shunp.vitmobile cat files/autosend.log || true
    adb logcat -d -s VIT_ACC:D | tail -n 80 || true
    return 1
  fi
  sleep 1.6
  check_no_ime "${mode}-after-restore"
  if [ "$mode" = "folded" ]; then
    curl -sf "http://127.0.0.1:${PORT}/events?mode=${mode}" | python3 -c "
import json, sys
evs = json.load(sys.stdin)
assert any(e.get('kind') == 'fold_opened' for e in evs), f'fold_opened missing: {evs}'
"
  fi
}

run_case "compact" "test ai mode query 1"
run_case "folded" "follow up question 2"
run_case "tall" "tall composer check 3"
run_case "antigravity" "antigravity auto send 4"
run_case "sakana_like" "sakana like test query 6" "Sakana Like Chat"

echo "=== Running E2E case mode=antigravity_busy ==="
curl -sf -X POST "http://127.0.0.1:${PORT}/reset" >/dev/null
adb shell am force-stop com.android.chrome
sleep 1
adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:${PORT}/aimode?mode=antigravity_busy" com.android.chrome
wait_page_ready
sleep 1
adb shell am broadcast -p com.shunp.vitmobile -a com.shunp.vitmobile.DEBUG_INSERT --es text "'busy query 5'"
sleep 4.5
curl -sf "http://127.0.0.1:${PORT}/events?mode=antigravity_busy" | python3 -c "
import json, sys
evs = json.load(sys.stdin)
bads = [e for e in evs if e.get('kind') == 'bad_click']
assert not bads, f'FALSE_POSITIVE bad_click while busy: {bads}'
print('BUSY_NO_FALSE_POSITIVE_OK', evs)
"
check_no_ime "antigravity_busy"

adb shell run-as com.shunp.vitmobile cat files/autosend.log > autosend.log || true
echo "---- autosend.log ----"
cat autosend.log || true
grep -q "softKb: hidden" autosend.log
grep -q "softKb: restored auto" autosend.log
if grep -q "fallback ime_enter" autosend.log; then
  echo "FAILED: browser should never fallback to ime_enter (causes newline only)"
  exit 1
fi
sent_count=$(grep -c "sent (input cleared)" autosend.log || true)
echo "sent_count=$sent_count"
if [ "$sent_count" -gt 5 ]; then
  echo "FAILED: sent (input cleared) logged multiple times per session ($sent_count > 5)"
  exit 1
fi

echo "---- VIT_ACC ----"
adb logcat -d -s VIT_ACC:D | tail -n 80 || true

adb logcat -d > logcat.txt || true
if grep -q "FATAL EXCEPTION" logcat.txt; then
  grep -A40 "FATAL EXCEPTION" logcat.txt | head -80
  exit 1
fi

echo "ALL_AIMODE_E2E_PASSED"
