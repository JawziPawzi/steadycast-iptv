#!/usr/bin/env bash
# Installs the app on the running emulator, runs the failover test, and collects screenshots.
set -uo pipefail
app=com.iveyc905.understudy
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee shots/result.txt
adb pull "/sdcard/Android/data/$app/files/shots/." shots/
adb logcat -d -t 3000 > shots/logcat.txt
grep -q '^OK (' shots/result.txt
