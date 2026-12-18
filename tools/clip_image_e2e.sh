#!/usr/bin/env bash
set -euo pipefail

PORT=18081
python3 tools/clip_image_e2e_server.py "$PORT" > clip-e2e-server.log 2>&1 &
SRV_PID=$!
dump_on_err() {
  echo "=== E2E server events ==="
  curl -s "http://127.0.0.1:${PORT}/events" || true
  echo ""
  echo "=== MediaStore images ==="
  adb shell "content query --uri content://media/external/images/media --projection _id:_display_name:relative_path:_size:is_pending:date_added" || true
  echo "=== VitMobile services ==="
  adb shell "dumpsys activity services com.shunp.vitmobile | head -n 60" || true
  echo "=== VitMobile media perms ==="
  adb shell "dumpsys package com.shunp.vitmobile | grep -E 'READ_MEDIA|READ_EXTERNAL'" || true
  echo "=== VIT/VIT_ACC logcat ==="
  adb logcat -d -s VIT:D VIT_ACC:D | tail -n 80 || true
  echo "=== chromium log ==="
  adb logcat -d -s chromium:W chromium:E | tail -n 30 || true
}
trap dump_on_err ERR
trap 'kill "$SRV_PID" 2>/dev/null || true' EXIT

sleep 1
adb reverse "tcp:${PORT}" "tcp:${PORT}"

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.shunp.vitmobile android.permission.RECORD_AUDIO
adb shell pm grant com.shunp.vitmobile android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.shunp.vitmobile android.permission.READ_EXTERNAL_STORAGE || true
adb shell appops set com.shunp.vitmobile READ_MEDIA_IMAGES allow || true
adb shell appops set com.shunp.vitmobile READ_EXTERNAL_STORAGE allow || true
adb shell pm grant com.shunp.vitmobile android.permission.POST_NOTIFICATIONS || true
adb shell appops set com.shunp.vitmobile SYSTEM_ALERT_WINDOW allow
adb shell settings put secure enabled_accessibility_services com.shunp.vitmobile/com.shunp.vitmobile.InputAccessibilityService
adb shell settings put secure accessibility_enabled 1

# Note: Chrome intentionally does NOT get READ_MEDIA_IMAGES to match real device behavior.
adb shell 'echo "chrome --disable-fre --no-default-browser-check --no-first-run" > /data/local/tmp/chrome-command-line'
adb shell am set-debug-app --persistent com.android.chrome
adb shell pm grant com.android.chrome android.permission.POST_NOTIFICATIONS || true

# Seed dummy Groq key so MainActivity starts OverlayService (which runs ScreenshotClipboardWatcher)
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="groq_api_key">dummy_e2e_key</string></map>\n' | \
  adb shell "run-as com.shunp.vitmobile sh -c 'mkdir -p shared_prefs && cat > shared_prefs/vit_prefs.xml'"

adb logcat -c
adb shell am start -W -n com.shunp.vitmobile/.MainActivity

# Wait for both InputAccessibilityService and ScreenshotClipboardWatcher
for i in $(seq 1 25); do
  if adb logcat -d -s VIT:D | grep -q "screenshot watcher started" && \
     adb logcat -d -s VIT_ACC:D | grep -q "service connected"; then
    break
  fi
  sleep 1
done
adb logcat -d -s VIT:D VIT_ACC:D | grep -E "screenshot watcher started|service connected" || {
  echo "VitMobile services failed to initialize"
  adb logcat -d -s VIT:D VIT_ACC:D
  exit 1
}

# Create a valid 200x200 PNG test image
python3 - <<'PY'
import struct, zlib
w, h = 200, 200
raw = b"".join(b"\x00" + b"\xff\x40\x20" * w for _ in range(h))
def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
with open("/tmp/test_clip_shot.png", "wb") as f:
    f.write(png)
PY
adb push /tmp/test_clip_shot.png /data/local/tmp/test_clip_shot.png

insert_mediastore_image() {
  local name="$1"
  local rel_path="$2"
  local dir="/storage/emulated/0/${rel_path%/}"
  local dst="${dir}/${name}"
  adb shell "mkdir -p '${dir}' && cp /data/local/tmp/test_clip_shot.png '${dst}'"
  adb shell "content call --uri content://media --method scan_file --arg '${dst}'" >&2 || true
  local id="" row=""
  for _ in $(seq 1 20); do
    row=$(adb shell "content query --uri content://media/external/images/media --projection _id:_size:is_pending:relative_path:date_added --where \"_display_name='${name}'\"" 2>/dev/null | tr -d '\r' | head -n 1)
    if printf '%s\n' "$row" | grep -q "is_pending=0" && ! printf '%s\n' "$row" | grep -Eq "_size=(NULL|0)(,|$)"; then
      id=$(printf '%s\n' "$row" | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' | head -n 1)
      if [ -n "$id" ]; then
        break
      fi
    fi
    adb shell "content call --uri content://media --method scan_file --arg '${dst}'" >/dev/null 2>&1 || true
    sleep 0.5
  done
  if [ -z "$id" ]; then
    echo "Failed to index ready MediaStore row for ${dst} (last row: ${row})" >&2
    return 1
  fi
  echo "Indexed row: ${row}" >&2
  echo "$id"
}

open_chrome_case() {
  local c="$1"
  curl -sf -X POST "http://127.0.0.1:${PORT}/reset" >/dev/null
  adb shell am force-stop com.android.chrome
  sleep 1
  adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:${PORT}/clip-test?case=${c}" com.android.chrome
  for i in $(seq 1 20); do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    if adb shell cat /sdcard/ui.xml 2>/dev/null | grep -q "Copy text"; then
      return 0
    fi
    sleep 1
  done
  echo "Page did not load in time"
  return 1
}

find_node_center() {
  local pattern="$1"
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/ui.xml 2>/dev/null | python3 -c "
import sys, xml.etree.ElementTree as ET, re
raw = sys.stdin.read()
start = raw.find('<hierarchy')
if start < 0: sys.exit(1)
root = ET.fromstring(raw[start:])
pat = sys.argv[1]
cands = []
for n in root.iter('node'):
    txt = n.attrib.get('text', '')
    desc = n.attrib.get('content-desc', '')
    cls = n.attrib.get('class', '')
    bnd = n.attrib.get('bounds', '')
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', bnd)
    if not m: continue
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 <= x1 or y2 <= y1: continue
    if pat == '__TEXTAREA__' and 'EditText' in cls and 'url_bar' not in n.attrib.get('resource-id', ''):
        cands.append((0, (x1+x2)//2, (y1+y2)//2, x1, y1, x2, y2))
    elif pat == '__PASTE__':
        if 'EditText' in cls or 'WebView' in cls: continue
        for v in (txt, desc):
            vl = v.strip().lower()
            if vl in ('paste', '貼り付け'):
                cands.append((0, (x1+x2)//2, (y1+y2)//2, y1))
    else:
        if pat in txt or pat in desc:
            cands.append((0, (x1+x2)//2, (y1+y2)//2))
if not cands:
    sys.exit(1)
cands.sort(key=lambda t: (t[0], t[-1]))
print(cands[0][1], cands[0][2])
" "$pattern"
}

trigger_chrome_paste() {
  local xy
  xy=$(find_node_center "__TEXTAREA__")
  local tx=${xy% *}
  local ty=${xy#* }
  local cx=$((tx - 100))
  if [ "$cx" -lt 30 ]; then cx=30; fi
  local cy=$((ty - 40))
  # Focus textarea, then trigger floating selection menu near caret
  adb shell input tap "$tx" "$ty"
  sleep 0.6
  for attempt in 1 2 3; do
    if [ "$attempt" -eq 1 ]; then
      adb shell input swipe "$cx" "$cy" "$cx" "$cy" 900
    elif [ "$attempt" -eq 2 ]; then
      adb shell input tap "$cx" "$cy"
    else
      adb shell input swipe "$tx" "$ty" "$tx" "$ty" 900
    fi
    sleep 0.8
    local pxy=""
    if pxy=$(find_node_center "__PASTE__"); then
      local px=${pxy% *}
      local py=${pxy#* }
      echo "Tapping Paste button at ($px, $py)"
      adb shell input tap "$px" "$py"
      return 0
    fi
  done
  echo "Paste button not found after retries"
  adb shell cat /sdcard/ui.xml 2>/dev/null | python3 -c "import sys,xml.etree.ElementTree as ET; r=sys.stdin.read(); s=r.find('<hierarchy'); print('\n'.join(f'{n.attrib.get(\"class\")} t={n.attrib.get(\"text\")!r} d={n.attrib.get(\"content-desc\")!r} b={n.attrib.get(\"bounds\")}' for n in ET.fromstring(r[s:]).iter('node') if n.attrib.get('text') or n.attrib.get('content-desc'))) if s>=0 else print('no xml')" || true
  return 1
}

wait_paste_event() {
  local c="$1"
  local expect_kind="$2"
  for i in $(seq 1 16); do
    if curl -sf "http://127.0.0.1:${PORT}/events?case=${c}" | python3 -c "
import json, sys
evs = [e for e in json.load(sys.stdin) if e.get('kind') == 'paste']
if not evs:
    sys.exit(1)
ev = evs[-1]
mode = sys.argv[1]
print('PASTE_EVENT:', ev)
if mode == 'image':
    files = ev.get('files') or []
    assert any(f.get('type', '').startswith('image/') and f.get('size', 0) > 100 for f in files), f'expected image file, got {ev}'
    sys.exit(0)
elif mode == 'text_plain':
    assert 'latest plain text' in (ev.get('text') or ''), f'expected text, got {ev}'
    assert not (ev.get('files') or []), f'unexpected image files: {ev}'
    sys.exit(0)
elif mode == 'not_image':
    assert not (ev.get('files') or []), f'stale image resurrected: {ev}'
    sys.exit(0)
" "$expect_kind"; then
      return 0
    fi
    sleep 0.5
  done
  echo "FAILED waiting paste event ($c / $expect_kind)"
  curl -s "http://127.0.0.1:${PORT}/events" || true
  return 1
}

# -------- Test A: Phone screenshot -> floating Paste in Chrome -> image/png received --------
echo "=== Test A: Phone screenshot -> floating Paste ==="
open_chrome_case "testA"
adb logcat -c
idA=$(insert_mediastore_image "Screenshot_20261218_150001.png" "DCIM/Screenshots/")
echo "Inserted MediaStore id=$idA"
for i in $(seq 1 30); do
  adb logcat -d -s VIT:D | grep -q "screenshot -> clipboard ok=true id=${idA}" && break
  sleep 0.5
done
adb logcat -d -s VIT:D | grep "screenshot -> clipboard"
trigger_chrome_paste
wait_paste_event "testA" "image"
adb exec-out screencap -p > shot-clip-A.png

# -------- Test B: Voice input after screenshot -> floating Paste STILL pastes image --------
echo "=== Test B: Voice input after screenshot keeps image clip ==="
open_chrome_case "testB"
xyB=$(find_node_center "__TEXTAREA__")
adb shell input tap "${xyB% *}" "${xyB#* }"
sleep 0.5
adb shell am broadcast -p com.shunp.vitmobile -a com.shunp.vitmobile.DEBUG_INSERT --es text "'voice_text_after_shot'"
for i in $(seq 1 20); do
  adb logcat -d -s VIT_ACC:D | grep -q "restored remembered image clip after paste" && break
  sleep 0.3
done
adb logcat -d -s VIT_ACC:D | grep -E "restored remembered image|insert: pasted"
clxy=$(find_node_center "Clear")
adb shell input tap "${clxy% *}" "${clxy#* }"
sleep 0.4
trigger_chrome_paste
wait_paste_event "testB" "image"
adb exec-out screencap -p > shot-clip-B.png

# -------- Test C: External text copy invalidates remembered image -> Paste & post-voice keep text --------
echo "=== Test C: External text copy invalidates stale image ==="
open_chrome_case "testC"
cxy=$(find_node_center "Copy text")
adb shell input tap "${cxy% *}" "${cxy#* }"
sleep 1.0
trigger_chrome_paste
wait_paste_event "testC" "text_plain"

curl -sf -X POST "http://127.0.0.1:${PORT}/reset" >/dev/null
adb logcat -c
# Trigger voice insert while textarea is still focused, then verify stale image is NOT restored
t_xy=$(find_node_center "__TEXTAREA__")
adb shell input tap "${t_xy% *}" "${t_xy#* }"
sleep 0.4
adb shell am broadcast -p com.shunp.vitmobile -a com.shunp.vitmobile.DEBUG_INSERT --es text "'after_copy_voice'"
for i in $(seq 1 16); do
  adb logcat -d -s VIT_ACC:D | grep -q "insert: pasted" && break
  sleep 0.3
done
sleep 0.6
if adb logcat -d -s VIT_ACC:D | grep -q "restored remembered image clip"; then
  echo "FAILED (testC): stale image was restored after external copy!"
  adb logcat -d -s VIT_ACC:D
  exit 1
fi
# Also verify via clipboard binder that no FileProvider image URI remains on primary clipboard
if adb shell "service call clipboard 4 s16 com.android.shell s16 x i32 0 i32 0" | grep -E -q "f.i.l.e.p.r.o.v.i.d.e.r|V.I.T._.R.E.S.T.O.R.E"; then
  echo "FAILED (testC): stale image URI still in clipboard!"
  exit 1
fi
adb exec-out screencap -p > shot-clip-C.png

# -------- Test D: PhoneClip image (Pictures/PhoneClip) -> floating Paste pastes image --------
echo "=== Test D: PhoneClip image -> floating Paste ==="
open_chrome_case "testD"
adb logcat -c
idD=$(insert_mediastore_image "pc_20261218_150002.png" "Pictures/PhoneClip/")
echo "Inserted PhoneClip MediaStore id=$idD"
for i in $(seq 1 30); do
  adb logcat -d -s VIT:D | grep -q "screenshot -> clipboard ok=true id=${idD}" && break
  sleep 0.5
done
adb logcat -d -s VIT:D | grep "screenshot -> clipboard"
trigger_chrome_paste
wait_paste_event "testD" "image"
adb exec-out screencap -p > shot-clip-D.png

adb logcat -d > logcat.txt || true
if grep -q "FATAL EXCEPTION" logcat.txt; then
  grep -A40 "FATAL EXCEPTION" logcat.txt | head -80
  exit 1
fi

echo "ALL_CLIP_IMAGE_E2E_PASSED"
