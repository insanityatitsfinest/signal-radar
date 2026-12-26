#!/usr/bin/env bash
# Plugs a pretend HackRF One into the emulator, so the app's real USB code can be tested. $1 is standard or rooted.
# A pretend Wi-Fi adapter (MT7612U) lies ready too. There's one port, so a test pulls one before it plugs in the other.
# The emulator's kernel can act as both ends of a USB cable; its Android only needs to be told that it has a USB port.
set -u
adb root >/dev/null; sleep 3; adb wait-for-device
adb shell setenforce 0
adb shell '
  P=/data/local/tmp/permissions; rm -rf $P; cp -r /vendor/etc/permissions $P
  echo "<permissions><feature name=\"android.hardware.usb.host\"/></permissions>" > $P/android.hardware.usb.host.xml
  chmod 755 $P; chmod 644 $P/*.xml 2>/dev/null; mount -o bind $P /vendor/etc/permissions
  setprop sys.boot_completed 0; stop; start'
for i in $(seq 90); do sleep 2; [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; done
sleep 5
echo "USB port feature: $(adb shell pm list features | grep usb.host)"

T="$(ls app/build/outputs/apk/androidTest/$1/debug/*.apk | head -1)"; A="$(ls app/build/outputs/apk/$1/debug/*.apk | head -1)"
adb push "$T" /data/local/tmp/fake-test.apk >/dev/null; adb push "$A" /data/local/tmp/fake-app.apk >/dev/null
adb shell '
  setprop debug.fakehackrf plug; setprop debug.fakewifi unplug
  G=/config/usb_gadget/hackrf; mkdir -p $G; cd $G
  echo 0x1d50 > idVendor; echo 0x6089 > idProduct; echo 0x0107 > bcdDevice; echo 0x0200 > bcdUSB; echo high-speed > max_speed
  mkdir -p strings/0x409 configs/c.1/strings/0x409 functions/ffs.hackrf
  echo "Great Scott Gadgets" > strings/0x409/manufacturer; echo "HackRF One" > strings/0x409/product; echo 0000000000000000 > strings/0x409/serialnumber
  echo 500 > configs/c.1/MaxPower; ln -s $G/functions/ffs.hackrf configs/c.1/
  mkdir -p /dev/usb-ffs/hackrf; mount -t functionfs hackrf /dev/usb-ffs/hackrf
  G=/config/usb_gadget/wifi; mkdir -p $G; cd $G
  echo 0x0e8d > idVendor; echo 0x7612 > idProduct; echo 0x0100 > bcdDevice; echo 0x0210 > bcdUSB; echo high-speed > max_speed
  mkdir -p strings/0x409 configs/c.1/strings/0x409 functions/ffs.wifi
  echo "MediaTek Inc." > strings/0x409/manufacturer; echo "Wireless" > strings/0x409/product; echo 000000000 > strings/0x409/serialnumber
  echo 500 > configs/c.1/MaxPower; ln -s $G/functions/ffs.wifi configs/c.1/
  mkdir -p /dev/usb-ffs/wifi; mount -t functionfs wifi /dev/usb-ffs/wifi'
# Ending the process is like pulling the cable: the kernel then takes the device away.
cat > out/cable.sh <<'C'
export CLASSPATH=/data/local/tmp/fake-app.apk:/data/local/tmp/fake-test.apk
H=; W=
while true; do
  if [ "$(getprop debug.fakehackrf)" = unplug ]; then [ -n "$H" ] && kill -9 $H && echo "FAKE HackRF pulled" && H=
  elif [ -z "$H" ]; then app_process /system/bin com.signalradar.app.sdr.FakeHackRfUsb & H=$!; fi
  if [ "$(getprop debug.fakewifi)" != plug ]; then [ -n "$W" ] && kill -9 $W && echo "FAKE adapter pulled" && W=
  elif [ -z "$W" ]; then app_process /system/bin com.signalradar.app.wifi.FakeWifiUsb & W=$!; fi
  sleep 1
done
C
adb push out/cable.sh /data/local/tmp/cable.sh >/dev/null
adb shell "nohup sh /data/local/tmp/cable.sh > /data/local/tmp/fake-hackrf.log 2>&1 &"
for i in $(seq 20); do sleep 1; adb shell grep -q 'plugged in' /data/local/tmp/fake-hackrf.log && break; done
sleep 3
adb shell head -20 /data/local/tmp/fake-hackrf.log
adb shell dumpsys usb | grep -i -E 'hackrf|vendor_id=7504|product_id=24713' | head -5
if adb shell dumpsys usb | grep -q -i 'HackRF One'; then echo true > out/hackrf; else echo false > out/hackrf; fi
echo "pretend HackRF plugged in: $(cat out/hackrf)"
