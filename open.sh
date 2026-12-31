#!/bin/bash
# Installs the APKs on a fresh emulator and opens them. Fails if the newest one dies.
set -u
pkg=app.offbeat; api=$1; bad=0
export PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools
export ANDROID_AVD_HOME=$HOME/avd; mkdir -p $ANDROID_AVD_HOME
img="system-images;android-$api;google_apis;x86_64"
yes | timeout 240 sdkmanager --install emulator platform-tools "$img" 2>&1 | tr '\r' '\n' | grep -v '%' | tail -5
echo no | avdmanager create avd -n t -k "$img" --force 2>&1 | tail -2
ls -l /dev/kvm; emulator -list-avds
emulator -avd t -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot -no-metrics > emu.log 2>&1 &
sleep 10; tail -5 emu.log
for i in $(seq 100); do [ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
echo "booted after $((i*2))s"; adb devices
[ $i = 100 ] && { tail -30 emu.log; exit 3; }
sleep 5
a() { timeout 40 adb "$@"; }
step() {
  a logcat -c; echo "== $1"; shift; "$@"; sleep 6
  a logcat -d -b main,crash,system | grep -E "AndroidRuntime|FATAL|Offbeat|VerifyError|ejecting|app.offbeat.*(died|crash)" | cut -c1-250 | head -50
  if [ -z "$(a shell pidof $pkg)" ]; then echo "APP IS NOT RUNNING"; bad=1; fi
}
for apk in old.apk new.apk; do
  bad=0; echo "######## $apk"
  a install -r "$apk"
  a shell pm revoke $pkg android.permission.BLUETOOTH_CONNECT
  step "open without permission" a shell am start -n $pkg/.MainActivity
  a shell am force-stop $pkg; a shell pm grant $pkg android.permission.BLUETOOTH_CONNECT
  step "open with permission" a shell am start -n $pkg/.MainActivity
  a shell dumpsys activity activities | grep -m2 -i "resumed"
  a shell input keyevent HOME; sleep 1
  step "home and back" a shell am start -n $pkg/.MainActivity
  echo "$apk bad=$bad"
done
bash sleep.sh || bad=1
exit $bad
