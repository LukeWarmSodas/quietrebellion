#!/bin/bash
# Installs an APK on a fresh emulator, opens it with and without the Bluetooth permission, and fails
# if it isn't still running afterwards. Usage: open-on-emulator.sh app.apk 36
set -u
apk=$1; api=$2; pkg=app.offbeat; bad=0
export PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools
export ANDROID_AVD_HOME=$HOME/avd
img="system-images;android-$api;google_apis;x86_64"
mkdir -p "$ANDROID_AVD_HOME"
yes 2>/dev/null | sdkmanager --install emulator platform-tools "$img" > /dev/null
echo no | avdmanager create avd -n t -k "$img" --force > /dev/null
emulator -avd t -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot > emulator.log 2>&1 &

a() { timeout 60 adb "$@"; }
for _ in $(seq 120); do
  [ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && up=1 && break
  sleep 2
done
[ "${up:-0}" = 1 ] || { tail -20 emulator.log; exit 3; }

open() {
  echo "== open $1"
  a logcat -c
  a shell am start -S -W -n $pkg/.MainActivity
  sleep 8
  a logcat -d -b main,crash | grep -E "AndroidRuntime|Offbeat" | head -60
  if [ -z "$(a shell pidof $pkg)" ]; then echo "::error::Offbeat closed when opened $1"; bad=1; fi
  a shell am force-stop $pkg
  sleep 3 # or the next start lands on the one that is still closing
}
a install "$apk" || exit 2
open "without the permission"
a shell pm grant $pkg android.permission.BLUETOOTH_CONNECT
open "with the permission"
exit $bad
