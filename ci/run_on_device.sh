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
adb logcat -G 16M
adb logcat -c
adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee shots/result.txt
adb pull "/sdcard/Android/data/$app/files/shots/." shots/
adb logcat -d > shots/logcat.txt
grep SteadycastTest shots/logcat.txt
grep -q '^OK (' shots/result.txt || exit 1

# FeaturesTest leaves "Open when the device starts" on. Pretend the device just started.
adb shell appops set "$app" SYSTEM_ALERT_WINDOW allow
adb shell input keyevent KEYCODE_HOME
adb root
adb wait-for-device
sleep 12 # Android lets an app open itself for 10 seconds after it was last on screen, which would hide a failure.
adb shell am broadcast -f 32 -a android.intent.action.BOOT_COMPLETED -p "$app"
sleep 8
adb shell dumpsys activity activities | grep -i resumedactivity | tee shots/boot.txt
grep -q "$app" shots/boot.txt
