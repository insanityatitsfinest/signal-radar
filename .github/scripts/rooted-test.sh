#!/usr/bin/env bash
# Tests the rooted app on an emulator where a small stand-in plays the part of Magisk: a "su" the app may run,
# which passes its command to a root shell. The phone's own chips can't be tested here.
set -u
mkdir -p out
PKG=com.signalradar.app.rooted

bash .github/scripts/fake-hackrf.sh rooted; HACKRF=$(cat out/hackrf)
adb root; sleep 3; adb wait-for-device
adb shell setenforce 0            # the stand-in needs it; Magisk brings its own rules on a real phone
cat > out/su <<'SU'
#!/system/bin/sh
[ "$1" = "-v" ] && { echo "Test stand-in"; exit 0; }
[ "$1" = "-c" ] || exit 1
{ printf '%s; exit\n' "$2"; exec cat; } | exec toybox nc 127.0.0.1 5599
SU
adb push out/su /data/local/tmp/su >/dev/null; adb shell chmod 755 /data/local/tmp/su
adb shell "nohup toybox nc -s 127.0.0.1 -p 5599 -L /system/bin/sh >/dev/null 2>/data/local/tmp/nc.log &"
sleep 1
echo "stand-in answers: $(adb shell "/data/local/tmp/su -c 'id -u' </dev/null")"

adb shell cmd location set-location-enabled true || true
adb shell svc bluetooth enable || true
adb shell svc wifi enable || true
adb shell settings put global hide_error_dialogs 1 || true
python3 .github/scripts/fake_gadget.py > out/gadget.log 2>&1 &
GADGET_PID=$!
for i in $(seq 15); do sleep 2; grep -q "GADGET ready" out/gadget.log && break; done
adb logcat -c

adb logcat -G 16M
# A test that hangs is stopped and named, instead of taking the whole run with it.
timeout 1200 ./gradlew connectedRootedDebugAndroidTest --stacktrace -Pandroid.testInstrumentationRunnerArguments.package=com.signalradar.app.root,com.signalradar.app.sdr,com.signalradar.app.wifi \
  -Pandroid.testInstrumentationRunnerArguments.hackrf=$HACKRF -Pandroid.testInstrumentationRunnerArguments.timeout_msec=240000 \
  -Pandroid.testInstrumentationRunnerArguments.su=/data/local/tmp/su > out/connected-tests.log 2>&1
TESTS=$?
[ $TESTS -eq 0 ] || adb logcat -d -s TestRunner | grep -E 'started|finished|failed' | tail -12
echo "connectedRootedDebugAndroidTest exit: $TESTS" | tee out/summary.txt
grep -E "Tests on|tests completed|FAILED|Finished|BUILD|^e: " out/connected-tests.log | tail -20
cp -r app/build/reports/androidTests/connected out/test-report 2>/dev/null || true
adb logcat -d -s System.out | grep -E 'ROOTTEST|HACKRFTEST|WIFITEST' | cut -c1-1500
adb logcat -d > out/logcat.txt
adb shell cat /data/local/tmp/fake-hackrf.log | tail -150
adb shell cat /data/local/tmp/nc.log | tail -5
python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
for f in glob.glob("app/build/outputs/androidTest-results/connected/**/*.xml", recursive=True):
    for c in ET.parse(f).getroot().iter("testcase"):
        bad = c.findall("failure"); skip = c.findall("skipped")
        print("SKIPPED" if skip else "FAILED" if bad else "passed", c.get("name"), c.get("time"))
        for b in bad:
            lines = (b.text or "").splitlines()
            print("  ", "\n   ".join(l[:700] for i, l in enumerate(lines) if i < 3 or "com.signalradar" in l or "Caused by" in l))
PY
grep -A25 "FATAL EXCEPTION" out/logcat.txt | head -60
kill $GADGET_PID 2>/dev/null

find app/build/outputs/connected_android_test_additional_output -name '*.png' 2>/dev/null | sort | while read -r f; do
  python3 -c "
from PIL import Image; import base64, io
im = Image.open('$f').convert('RGB'); im.thumbnail((540, 1200))
b = io.BytesIO(); im.save(b, 'JPEG', quality=70); print('SHOT-BEGIN $(basename "$f" .png)'); print(base64.b64encode(b.getvalue()).decode()); print('SHOT-END')
" 2>/dev/null
done
# Nothing the tools changed may be left behind.
echo "log setting now: '$(adb shell getprop persist.bluetooth.btsnooplogmode)'  battery list: $(adb shell cmd deviceidle whitelist | grep -c rooted)  listening port: $(adb shell ls /sys/class/net | grep -c srlisten)"
[ $TESTS -eq 0 ] && ! grep -q "FATAL EXCEPTION" out/logcat.txt
