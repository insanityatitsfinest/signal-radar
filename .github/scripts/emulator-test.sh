#!/usr/bin/env bash
# Runs on the emulator: on-device UI tests, then a smoke run of the real app with screenshots.
set -u
mkdir -p out
PKG=com.signalradar.app

bash .github/scripts/fake-hackrf.sh standard; HACKRF=$(cat out/hackrf)
adb shell cmd location set-location-enabled true || true
adb shell svc bluetooth enable || true
# The emulator's own home screen often stalls. Keep its warning from covering the app.
adb shell settings put global hide_error_dialogs 1 || true
# A pretend Bluetooth gadget on the emulator's simulated radio, for the tests that connect for real.
python3 .github/scripts/fake_gadget.py > out/gadget.log 2>&1 &
GADGET_PID=$!
GADGET=false
for i in $(seq 15); do sleep 2; grep -q "GADGET ready" out/gadget.log && GADGET=true && break; done
echo "pretend gadget running: $GADGET"; [ $GADGET = false ] && tail -5 out/gadget.log

adb logcat -G 16M
# A test that hangs is stopped and named, instead of taking the whole run with it.
timeout 1200 ./gradlew connectedStandardDebugAndroidTest --stacktrace -Pandroid.testInstrumentationRunnerArguments.gadget=$GADGET -Pandroid.testInstrumentationRunnerArguments.hackrf=$HACKRF -Pandroid.testInstrumentationRunnerArguments.timeout_msec=240000 > out/connected-tests.log 2>&1
TESTS=$?
[ $TESTS -eq 0 ] || adb logcat -d -s TestRunner | grep -E 'started|finished|failed' | tail -12
echo "connectedStandardDebugAndroidTest exit: $TESTS" | tee out/summary.txt
grep -E "Tests on|tests completed|FAILED|Finished|BUILD" out/connected-tests.log | tail -15
cp -r app/build/reports/androidTests/connected out/test-report 2>/dev/null || true
kill $GADGET_PID 2>/dev/null; grep GADGET out/gadget.log | sort | uniq -c
# What the connection tests did, from the emulator's own log.
adb logcat -d -s System.out | grep -E 'REALGATT|HACKRFTEST|WIFITEST' | cut -c1-1500
adb shell cat /data/local/tmp/fake-hackrf.log | tail -150
# Which test failed and why, readable straight from the log.
[ $TESTS -ne 0 ] && grep -E "^e: " out/connected-tests.log | head
[ $TESTS -ne 0 ] && python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
for f in glob.glob("app/build/outputs/androidTest-results/connected/**/*.xml", recursive=True):
    for c in ET.parse(f).getroot().iter("testcase"):
        for bad in c.findall("failure"):
            lines = (bad.text or "").splitlines()
            print("FAILED", c.get("name"), "\n ", "\n  ".join(l[:700] for i, l in enumerate(lines) if i < 3 or "com.signalradar" in l or "Caused by" in l))
PY

picture() { # small JPEG copy of $1 in the log under the name $2, so it can be checked without the artifact
  python3 -c "
from PIL import Image; import base64, io
im = Image.open('$1').convert('RGB'); im.thumbnail((540, 1200))
b = io.BytesIO(); im.save(b, 'JPEG', quality=70); print('SHOT-BEGIN $2'); print(base64.b64encode(b.getvalue()).decode()); print('SHOT-END $2')
" 2>/dev/null || echo "no picture for $2"
}
find app/build/outputs/connected_android_test_additional_output -name '*.png' 2>/dev/null | sort | while read -r f; do
  cp "$f" out/; picture "$f" "test-$(basename "$f" .png)"
done

adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION BLUETOOTH_SCAN BLUETOOTH_CONNECT NEARBY_WIFI_DEVICES; do
  adb shell pm grant $PKG android.permission.$p || true
done
adb shell cmd location set-location-enabled true || true
adb shell svc wifi enable || true
adb logcat -c
# A slow emulator often shows "Pixel Launcher isn't responding"; press Wait until it's gone.
for i in 1 2 3 4 5 6; do
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml out/ui.xml >/dev/null 2>&1
  if grep -q "isn't responding" out/ui.xml 2>/dev/null; then
    XY=$(python3 -c "import re;m=re.search(r'text=\"Wait\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',open('out/ui.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else ''")
    [ -n "$XY" ] && adb shell input tap $XY
    sleep 10
  else
    break
  fi
done
adb shell am start -n $PKG/.ui.MainActivity
sleep 45

tap() { # tap the centre of the first node whose text is $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml out/ui.xml >/dev/null
  python3 - "$1" <<'PY'
import re, sys
xml = open("out/ui.xml", encoding="utf-8").read()
m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), xml)
if m:
    x1, y1, x2, y2 = map(int, m.groups())
    print((x1 + x2) // 2, (y1 + y2) // 2)
PY
}

shot() {
  # Dismiss a system "isn't responding" dialog if one is covering the app.
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml out/ui.xml >/dev/null
  if grep -q "isn't responding" out/ui.xml; then XY=$(tap Wait); [ -n "$XY" ] && adb shell input tap $XY && sleep 5; fi
  adb exec-out screencap -p > "out/$1.png"
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml "out/$1.xml" >/dev/null
  picture "out/$1.png" "$1"
}

shot radar
# The radar never stops moving, so its buttons can't be looked up by name. Tap the Devices tab by position.
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
adb shell input tap $((${SIZE%x*} * 3 / 10)) $((${SIZE#*x} * 95 / 100)); sleep 5
XY=$(tap Name); [ -n "$XY" ] && adb shell input tap $XY && sleep 2
shot devices
XY=$(tap AndroidWifi); [ -n "$XY" ] && adb shell input tap $XY && sleep 4
shot detail
adb shell input keyevent KEYCODE_BACK; sleep 3
shot back

adb logcat -d > out/logcat.txt
if grep -q "FATAL EXCEPTION" out/logcat.txt; then echo "app crashed" | tee -a out/summary.txt; CRASH=1; else echo "no crash" | tee -a out/summary.txt; CRASH=0; fi
grep -o 'text="[^"]*"' out/devices.xml | sed 's/text=//' | tr '\n' ' ' > out/devices-text.txt
echo; echo "Devices screen text:"; cat out/devices-text.txt; echo
echo "Radar screen text:"; grep -o 'text="[^"]*"' out/radar.xml | sed 's/text=//' | tr '\n' ' '; echo

[ $TESTS -eq 0 ] && [ $CRASH -eq 0 ]
