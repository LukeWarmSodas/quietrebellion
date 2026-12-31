#!/bin/bash
# Installs an APK on a fresh emulator and opens it. Fails if the app dies.
set -u
apk=$1; pkg=app.offbeat
adb wait-for-device
for i in $(seq 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
adb shell getprop ro.build.version.release
adb install -g "$apk" || exit 2
adb shell pm revoke $pkg android.permission.BLUETOOTH_CONNECT || true
bad=0
step() {
  adb logcat -c; echo "== $1"; shift; "$@"; sleep 8
  adb logcat -d -b main,crash,system | grep -E "AndroidRuntime|FATAL|Offbeat|VerifyError|app.offbeat.*(died|crash)|rejecting" | head -60
  if [ -z "$(adb shell pidof $pkg)" ]; then echo "APP IS NOT RUNNING"; bad=1; fi
}
step "open without permission" adb shell am start -W -n $pkg/.MainActivity
adb shell am force-stop $pkg
adb shell pm grant $pkg android.permission.BLUETOOTH_CONNECT
step "open with permission" adb shell am start -W -n $pkg/.MainActivity
adb exec-out screencap -p > shot.png; ls -la shot.png
step "home and back" adb shell "input keyevent HOME; sleep 2; am start -W -n $pkg/.MainActivity"
step "landscape" adb shell "settings put system accelerometer_rotation 0; settings put system user_rotation 1"
adb shell dumpsys activity activities | grep -m3 -i "resumed"
exit $bad
