#!/bin/bash
# Sleep mode on a real Android, as root: timer, fade, volume, doze, tile and broadcast.
pkg=app.offbeat; bad=0
a() { timeout 40 adb "$@"; }
vol() { a shell dumpsys audio | tr -d '\r' | sed -n '/^- STREAM_MUSIC/,/^- STREAM_ALARM/p' | grep -oE 'streamVolume:[0-9]+' | head -1 | cut -d: -f2; }
svc() { a shell dumpsys activity services $pkg | grep -c "SleepService.*"; }
no() { echo "PROBLEM: $1"; bad=1; }
adb root; sleep 4; adb wait-for-device
a shell am force-stop $pkg; a shell pm grant $pkg android.permission.BLUETOOTH_CONNECT; a shell pm grant $pkg android.permission.POST_NOTIFICATIONS
own=$(a shell stat -c %u:%g /data/data/$pkg | tr -d '\r')
a shell "mkdir -p /data/data/$pkg/shared_prefs; echo '<map><string name=\"sound\">rain</string><int name=\"soundVolume\" value=\"40\" /></map>' > /data/data/$pkg/shared_prefs/offbeat.xml; chown -R $own /data/data/$pkg/shared_prefs; restorecon -R /data/data/$pkg"
a logcat -c
a shell "cmd media_session volume --stream 3 --set 10" >/dev/null 2>&1; echo "volume before: $(vol)"; v0=$(vol)
a shell am start -n $pkg/.MainActivity >/dev/null; sleep 4
t0=$(date +%s)
a shell am start-foreground-service -n $pkg/.SleepService --ei minutes 2
sleep 4
a shell dumpsys activity services $pkg | grep -E "isForeground|foregroundId" | head -2
a shell dumpsys power | grep -i "offbeat" | head -2
a shell dumpsys audio | grep -iE "player piid.*|AudioPlaybackConfiguration.*" | grep -i started | head -3
a shell input keyevent POWER; a shell dumpsys battery unplug; a shell dumpsys deviceidle force-idle
at() { while [ $(( $(date +%s) - t0 )) -lt $1 ]; do sleep 1; done; }
at 50; m=$(vol); echo "at 50 s: $m"; [ "$m" = "$v0" ] || no "volume changed too early"
at 95; m=$(vol); echo "at 95 s: $m"; [ "$m" -lt "$v0" ] || no "no fade"
at 116; echo "at 116 s: $(vol)"
at 135; m=$(vol); echo "at 135 s: $m, services $(svc)"; [ "$m" = "$v0" ] || no "volume not back"
a shell dumpsys activity services $pkg | grep -q "ServiceRecord.*SleepService" && no "service still there"
a shell dumpsys deviceidle unforce >/dev/null; a shell dumpsys battery reset; a shell input keyevent WAKEUP; a shell wm dismiss-keyguard
a shell input keyevent HOME; sleep 12
a shell cmd statusbar add-tile $pkg/$pkg.SleepTile; sleep 3; a shell cmd statusbar expand-settings; sleep 3; a shell cmd statusbar click-tile $pkg/$pkg.SleepTile; sleep 5
a shell dumpsys activity services $pkg | grep -q "ServiceRecord.*SleepService" && echo "tile started sleep" || no "tile did nothing"
a shell cmd statusbar collapse
a shell pm enable $pkg/.DoReceiver >/dev/null; a shell am broadcast -a app.offbeat.DO -n $pkg/.DoReceiver --es do stop; sleep 4
a shell dumpsys activity services $pkg | grep -q "ServiceRecord.*SleepService" && no "broadcast did not stop it" || echo "broadcast stopped it"
a shell am broadcast -a app.offbeat.DO -n $pkg/.DoReceiver --es do ambient; sleep 6
a logcat -d -b main,crash,system | grep -E "AndroidRuntime|FATAL|Offbeat *:|ForegroundService.*offbeat|$pkg.*(died|crash|ANR)" | grep -v "VM exiting" | cut -c1-230 | head -40
a logcat -d -b crash | grep -q "$pkg" && no "crashed"
echo "sleep bad=$bad"; exit $bad
