#!/usr/bin/env bash
# 下のタブ順・起動時ホーム・バックグラウンド往復後のホーム復帰を検証し、各画面の写真を撮る（launch-check.yml から呼ぶ）
set -euo pipefail

dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1 || true
}

check_tabs() {
  local mode="$1"
  python3 - "$mode" <<'PY'
import re, sys, xml.etree.ElementTree as ET

mode = sys.argv[1]
root = ET.parse('ui.xml').getroot()

def center_of(bounds):
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', bounds or '')
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return ((x1 + x2) // 2, (y1 + y2) // 2)

# 下タブ項目（言葉/アプリ/ホーム/詳細）の位置と選択状態を収集
all_nodes = list(root.iter('node'))
tab_info = {}
parent_map = {c: p for p in root.iter() for c in p}

for label in ['言葉', 'アプリ', 'ホーム', '詳細']:
    found = None
    # content-desc 一致のタブ親ノードを優先
    for n in all_nodes:
        if (n.attrib.get('content-desc') == label or n.attrib.get('text') == label):
            c = center_of(n.attrib.get('bounds', ''))
            if c and c[1] > 1000:
                sel = n.attrib.get('selected') == 'true'
                cur = n
                for _ in range(4):
                    cur = parent_map.get(cur)
                    if cur is None:
                        break
                    if cur.attrib.get('selected') == 'true':
                        sel = True
                # 複数一致する場合は一番親側の選択状態を採用、座標は下端の項目
                if found is None or sel or c[1] > found[1]:
                    found = (c[0], c[1], sel)
    if found is None:
        print(f'ERROR ({mode}): tab not found: {label}')
        sys.exit(1)
    tab_info[label] = found

print(f'TAB_INFO ({mode}):', tab_info)

if mode == 'initial':
    xs = [tab_info[k][0] for k in ['言葉', 'アプリ', 'ホーム', '詳細']]
    if not (xs[0] < xs[1] < xs[2] < xs[3]):
        print(f'ERROR: unexpected tab order X={xs} expected 言葉 < アプリ < ホーム < 詳細')
        sys.exit(1)
    if not tab_info['ホーム'][2]:
        print('ERROR: ホーム tab is not selected on initial launch')
        sys.exit(1)
    texts = [n.attrib.get('text', '') for n in all_nodes]
    if '最近の履歴' not in texts:
        print('ERROR: ホーム content (最近の履歴) not visible on initial launch')
        sys.exit(1)
elif mode == 'after_home_return':
    if not tab_info['ホーム'][2]:
        print('ERROR: ホーム tab is not selected after returning from HOME')
        sys.exit(1)
elif mode == 'tap_words':
    if not tab_info['言葉'][2]:
        print('ERROR: 言葉 tab did not become selected')
        sys.exit(1)
elif mode == 'print_pos':
    label = sys.argv[2] if len(sys.argv) > 2 else ''
PY
}

get_tab_pos() {
  local label="$1"
  python3 - "$label" <<'PY'
import re, sys, xml.etree.ElementTree as ET
label = sys.argv[1]
root = ET.parse('ui.xml').getroot()
best = None
for n in root.iter('node'):
    if n.attrib.get('content-desc') == label or n.attrib.get('text') == label:
        m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.attrib.get('bounds', ''))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
            if cy > 1000 and (best is None or cy > best[1]):
                best = (cx, cy)
print('' if best is None else f'{best[0]} {best[1]}')
PY
}

adb exec-out screencap -p > shot-0-start.png
dump_ui
check_tabs initial

# 言葉タブへ切り替えてから HOME に戻り、再オープンでホームへ復帰することを確認
b=$(get_tab_pos "言葉")
echo "tap 言葉 at $b"
adb shell input tap $b
sleep 2
dump_ui
check_tabs tap_words
adb exec-out screencap -p > shot-tab-言葉.png

adb shell input keyevent KEYCODE_HOME
sleep 2
adb shell am start -W -n com.shunp.vitmobile/.MainActivity
sleep 3
dump_ui
check_tabs after_home_return
adb exec-out screencap -p > shot-after-home-return.png

# 残りのタブも巡回してスクリーンショットを保存
for label in アプリ 詳細 ホーム; do
  dump_ui
  b=$(get_tab_pos "$label")
  echo "tab $label at $b"
  if [ -n "$b" ]; then
    adb shell input tap $b
    sleep 2
    adb exec-out screencap -p > "shot-tab-$label.png"
  fi
done
