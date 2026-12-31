#!/usr/bin/env bash
# Installs the app on the running emulator, runs the failover test, and collects screenshots.
set -uo pipefail
nproc
app=com.iveyc905.understudy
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

# FeaturesTest leaves "Open when the device starts" on. Restart the device and see whether it does.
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
