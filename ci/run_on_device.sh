#!/usr/bin/env bash
# Installs the app on the running emulator, runs the failover test, and collects screenshots.
set -uo pipefail
nproc
app=app.steadycast.player
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Asked for on the first recording. The system's own question would cover the app.
adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
adb shell appops set "$app" REQUEST_INSTALL_PACKAGES allow
if [ "${DEVICE:-}" = phone ]; then
  # The emulator draws in software, and a full-size phone screen leaves nothing for the app.
  adb shell wm size 720x1600
  adb shell wm density 280
  adb shell settings put secure immersive_mode_confirmations confirmed
fi
# On a busy machine Android asks whether to close its own status bar, on top of the app. A frozen Steadycast still fails, as Android then closes it.
adb shell settings put global hide_error_dialogs 1
adb logcat -G 16M
adb logcat -c
adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee shots/result.txt
adb pull "/sdcard/Android/data/$app/files/shots/." shots/
adb logcat -d > shots/logcat.txt
grep SteadycastTest shots/logcat.txt
grep -q '^OK (' shots/result.txt || exit 1

# A recording has to carry on by itself if Android ends the app partway through it.
t=$(($(date +%s) * 1000))
cat > shots/recordings.json <<JSON
[{"id":"kill-test","sourceId":"s","channelKey":"s|field sports","channelName":"Field Sports","title":"Cut off","start":$((t - 1000)),"stop":$((t + 600000)),"state":"SCHEDULED","files":[],"bytes":0,"note":""}]
JSON
adb shell "run-as $app sh -c 'cat > files/recordings.json'" < shots/recordings.json
parts() { adb shell "run-as $app cat files/recordings.json" | grep -o 'Cut off kill-tes[^"]*' | wc -l; }
wait_for_parts() { for _ in $(seq 50); do [ "$(parts)" -ge "$1" ] && return 0; sleep 3; done; return 1; }
adb shell monkey -p "$app" 1 > /dev/null
wait_for_parts 1 || { echo "The recording didn't start"; adb logcat -d > shots/logcat-killed.txt; exit 1; }
adb shell input keyevent KEYCODE_HOME
sleep 5
old=$(adb shell pidof "$app")
adb shell "run-as $app kill -9 $old"
wait_for_parts 2 || { echo "The recording didn't carry on after the app was ended"; adb shell dumpsys alarm | grep -A8 "$app" > shots/alarms.txt; adb logcat -d > shots/logcat-killed.txt; exit 1; }
echo "The recording carried on after the app was ended: process $old, then $(adb shell pidof "$app")"
adb shell am force-stop "$app"
adb shell "run-as $app rm files/recordings.json"

# The last tests leave "Open when the device starts" on. Restart the device and see whether it does.
adb shell appops set "$app" SYSTEM_ALERT_WINDOW allow
# Ending a test force-stops the app, and Android tells a force-stopped app nothing until it's next opened.
adb shell monkey -p "$app" 1 > /dev/null
sleep 8
adb shell input keyevent KEYCODE_HOME
sleep 3
adb shell locksettings set-disabled true
before=$(adb shell cat /proc/sys/kernel/random/boot_id)
# Android saves permissions a while after they change, so ask for that now.
adb shell appops write-settings
adb shell svc power reboot
for _ in $(seq 60); do
  sleep 5
  now=$(timeout 10 adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null)
  [ -n "$now" ] && [ "$now" != "$before" ] || continue
  timeout 20 adb shell dumpsys activity activities | grep -i resumedactivity > shots/boot.txt
  if grep -q "$app" shots/boot.txt; then
    cat shots/boot.txt
    sleep 10 # It has only just opened.
    adb exec-out screencap -p > shots/13-after-restart.png
    exit 0
  fi
done
adb shell appops get "$app" SYSTEM_ALERT_WINDOW
echo "The app didn't open after a restart. On screen: $(cat shots/boot.txt)"
adb logcat -d > shots/logcat-restart.txt
exit 1
