exec 2>/dev/null
[ "$(id -u)" = 0 ] || exit 1
printf 'PRO_ROOT_OK\n'
section() { printf '@%s\n' "$1"; }
row() { [ -n "$2" ] && printf '%s\t%s%s\n' "$1" "$2" "$3"; }
field() {
  [ -r "$2" ] || return
  value=
  IFS= read -r value < "$2"
  row "$1" "$value" "$3"
}
section "Device integrity"
row "Kernel" "$(uname -r)"
row "Architecture" "$(uname -m)"
row "SELinux" "$(getenforce)"
row "Verified boot" "$(getprop ro.boot.verifiedbootstate)"
row "Bootloader state" "$(getprop ro.boot.vbmeta.device_state)"
row "Android patch" "$(getprop ro.build.version.security_patch)"
row "Vendor patch" "$(getprop ro.vendor.build.security_patch)"
row "Encryption" "$(getprop ro.crypto.state)"
row "Magisk version" "$(magisk -v)"
field "Kernel taint flags" /proc/sys/kernel/tainted
field "Address randomization mode" /proc/sys/kernel/randomize_va_space
for n in /sys/class/net/*; do
  [ -d "$n" ] || continue
  name=$(basename "$n")
  [ "$name" != lo ] || continue
  [ -e "$n/device" ] || [ -d "$n/wireless" ] || [ -e "$n/phy80211" ] || continue
  section "Network · $name"
  row "Driver" "$(basename "$(readlink "$n/device/driver")")"
  row "Bus" "$(basename "$(readlink "$n/device/subsystem")")"
  field "Link state" "$n/operstate"
  field "Carrier flag" "$n/carrier"
  field "MTU" "$n/mtu" " bytes"
  field "Runtime power" "$n/device/power/runtime_status"
  for k in rx_bytes tx_bytes rx_packets tx_packets rx_errors tx_errors rx_dropped tx_dropped; do
    field "$k" "$n/statistics/$k"
  done
done
for u in /sys/bus/usb/devices/*; do
  [ -r "$u/idVendor" ] || continue
  [ "$(cat "$u/bDeviceClass")" != 09 ] || continue
  section "USB · $(basename "$u")"
  row "Vendor : product" "$(cat "$u/idVendor"):$(cat "$u/idProduct")"
  field "Bus speed" "$u/speed" " Mbps"
  field "Requested maximum" "$u/bMaxPower"
  field "Runtime power" "$u/power/runtime_status"
  field "Power policy" "$u/power/control"
  field "Autosuspend delay" "$u/power/autosuspend_delay_ms" " ms"
  for i in "$u":*; do
    [ -d "$i" ] || continue
    driver=$(basename "$(readlink "$i/driver")")
    [ -n "$driver" ] || driver="No driver shown"
    row "$(basename "$i")" "$driver"
    for net in "$i"/net/*; do
      [ -d "$net" ] && row "Network interface" "$(basename "$net")"
    done
  done
done
section "Established TCP · counts by app UID"
if [ -r /proc/net/tcp ]; then
    awk '$4=="01" && $8 ~ /^[0-9]+$/ {n[$8]++} END {for(uid in n) printf "UID %s\t%d\n",uid,n[uid]}' /proc/net/tcp /proc/net/tcp6
fi
section "Power"
b=/sys/class/power_supply/battery
field "Battery" "$b/capacity" "%"
field "Charging state" "$b/status"
field "Health" "$b/health"
field "Cycles" "$b/cycle_count"
field "Voltage" "$b/voltage_now" " µV"
field "Current" "$b/current_now" " µA"
field "Full capacity" "$b/charge_full" " µAh"
field "Design capacity" "$b/charge_full_design" " µAh"
field "USB supply" /sys/class/power_supply/usb/type
field "USB current limit" /sys/class/power_supply/usb/current_max " µA"
section "CPU and GPU"
field "Online CPU cores" /sys/devices/system/cpu/online
for p in /sys/devices/system/cpu/cpufreq/policy*; do
  [ -d "$p" ] || continue
  label=$(basename "$p")
  field "$label governor" "$p/scaling_governor"
  field "$label current" "$p/scaling_cur_freq" " kHz"
  field "$label ceiling" "$p/scaling_max_freq" " kHz"
done
field "GPU" /sys/class/kgsl/kgsl-3d0/gpu_model
field "GPU frequency" /sys/class/kgsl/kgsl-3d0/gpuclk " Hz"
section "Memory"
while read -r key val unit; do
  case "$key" in
    MemTotal:|MemAvailable:|SwapTotal:|SwapFree:|Cached:) row "$key" "$val" " $unit";;
  esac
done < /proc/meminfo
field "Swappiness" /proc/sys/vm/swappiness
field "ZRAM algorithm" /sys/block/zram0/comp_algorithm
section "Processor load · one second"
if [ -r /proc/stat ]; then
    { grep '^cpu' /proc/stat; sleep 1; grep '^cpu' /proc/stat; } | awk '
    { sum=0; for (i=2;i<=9;i++) sum+=$i; idle=$5+$6
      if ($1 in total && sum>total[$1])
        printf "%s\t%.1f%%\n",$1,100*(1-(idle-rest[$1])/(sum-total[$1]))
      total[$1]=sum; rest[$1]=idle }'
fi
field "GPU utilization" /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage
field "GPU busy and total ticks" /sys/class/kgsl/kgsl-3d0/gpubusy
section "Kernel options"
field "CPU policies" /sys/devices/system/cpu/cpufreq/policy0/scaling_available_governors
field "GPU policies" /sys/class/kgsl/kgsl-3d0/devfreq/available_governors
field "GPU clock choices" /sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies
field "ZRAM capacity bytes" /sys/block/zram0/disksize
field "Battery protection start" /sys/class/power_supply/battery/charge_control_start_threshold
section "Platform capabilities"
field "Charging threshold" /sys/class/power_supply/battery/charge_control_end_threshold " %"
field "Power supply input suspended" /sys/class/power_supply/battery/input_suspend
field "Battery charging enabled" /sys/class/power_supply/battery/charging_enabled
field "OTG switch" /sys/class/power_supply/usb/otg_switch
row "Wi-Fi firmware property" "$(getprop vendor.wlan.firmware.version)"
row "Bluetooth platform" "$(getprop ro.bluetooth.library_name)"
row "Baseband" "$(getprop gsm.version.baseband)"
row "Build" "$(getprop ro.build.display.id)"
section "Thermal sensors"
for z in /sys/class/thermal/thermal_zone*; do
  [ -r "$z/type" ] || continue
  IFS= read -r label < "$z/type"
  field "$label" "$z/temp" " raw"
done
section "System file fingerprints"
for file in /system/bin/app_process64 /system/bin/sh /system/bin/linker64 /system/framework/framework.jar /system/etc/hosts /vendor/build.prop; do
    if [ -f "$file" ]; then
        result=$(sha256sum "$file")
        row "$file" "$(printf '%s' "$result" | cut -d ' ' -f 1)"
    fi
done
section "Kernel modules"
if [ -r /proc/modules ]; then
  while read -r mod bytes uses rest; do
    row "$mod" "$bytes" " bytes"
  done < /proc/modules
fi
section "Magisk modules"
for mod in /data/adb/modules/*; do
  [ -d "$mod" ] || continue
  state="Installed"
  [ -e "$mod/disable" ] && state="Disabled"
  [ -e "$mod/remove" ] && state="Pending removal"
  row "$(basename "$mod")" "$state"
done
section "Storage wear indicators"
for f in /sys/class/block/mmcblk0/device/life_time /sys/class/block/mmcblk0/device/pre_eol_info /sys/bus/platform/drivers/ufshcd-qcom/*/health_descriptor/*; do
  [ -f "$f" ] && field "$(basename "$f")" "$f"
done
section "Wake sources · cumulative"
if [ -r /sys/kernel/debug/wakeup_sources ]; then
  while read -r source count events rest; do
    [ "$source" = name ] || row "$source" "$count" " activations"
  done < /sys/kernel/debug/wakeup_sources
fi
printf 'PRO_END\n'
exit 0