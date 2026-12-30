#!/usr/bin/env bash
# Run only on a disposable, already booted Android x86_64 emulator.
set -euo pipefail
ADB="$1"; SERIAL="$2"; ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$SERIAL" = emulator-* ]] || { echo 'Use a disposable emulator.' >&2; exit 2; }
TEMP="$(mktemp -d)"; trap 'rm -rf "$TEMP"' EXIT
ad(){ "$ADB" -s "$SERIAL" "$@"; }
dump(){ timeout 20 "$ADB" -s "$SERIAL" shell uiautomator dump --windows /sdcard/giga-smoke.xml >/dev/null; ad pull /sdcard/giga-smoke.xml "$TEMP/view.xml" >/dev/null; }
pos(){ python - "$TEMP/view.xml" "$1" <<'PY'
import re,sys,xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).iter('node'):
 s=sys.argv[2]
 if node.get('text','')==s or node.get('content-desc','').startswith(s):
  a,b,c,d=map(int,re.findall(r'[0-9]+',node.get('bounds')))
  print((a+c)//2,(b+d)//2); break
else: raise SystemExit('Missing UI key: '+s)
PY
}
assert_editor(){ python - "$TEMP/view.xml" "$1" <<'PY'
import sys,xml.etree.ElementTree as ET
a=[n.get('text','') for n in ET.parse(sys.argv[1]).iter('node') if n.get('class')=='android.widget.EditText']
assert any(sys.argv[2] in t for t in a),(a,sys.argv[2])
PY
}
tap(){ local xy; dump; xy=$(pos "$1"); ad shell input tap $xy; }
ad shell input keyevent 82
version=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/app/src/main/AndroidManifest.xml")
ad install -r -g "$ROOT/out/gigaam-keyboard-$version-preview-dev.apk"
ad install -r "$ROOT/out/test-fixture.apk"
ad shell settings put secure show_ime_with_hard_keyboard 1
IME=com.dot.gigamin.preview/com.dot.gigaime.GigaKeyboard
ad shell ime enable "$IME"
ad shell ime set "$IME"
ad shell am start -W -n com.dot.gigafixture/.FixtureActivity
sleep 3
tap 'Incognito editor'
sleep 2
dump
E=$(pos 'е')
ad shell input tap $E
ad shell input swipe $E $E 650
dump; assert_editor 'её'
echo 'PASS: tap е and hold ё'
D=$(pos 'д'); A=$(pos 'а')
ad shell input swipe $D $A 270
sleep 1; dump; assert_editor 'да'
echo 'PASS: actual RU gesture inserts in no-personalized-learning field'
tap 'RU'
dump
G=$(pos 'g'); O=$(pos 'o')
ad shell input swipe $G $O 270
sleep 1; dump; assert_editor 'go'
echo 'PASS: actual EN gesture inserts'
tap '123'
tap 'Дополнительные символы'
dump; pos '₽'; pos '€'; pos '—'; pos '\'
echo 'PASS: second symbol page'
ad exec-out screencap -p > "$ROOT/out/android-symbols-preview.png"
tap 'Буквы или цифры и символы'
dump; SHIFT=$(pos 'Shift.')
ad shell "input tap $SHIFT; sleep 0.1; input tap $SHIFT"
dump; pos 'Caps Lock включён'; G=$(pos 'G')
ad shell input tap $G
ad shell input tap $SHIFT
dump; pos 'Shift.'; G=$(pos 'g')
ad shell input tap $G
dump; assert_editor 'Gg'
echo 'PASS: double Shift locks and single Shift returns to lowercase'
