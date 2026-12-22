#!/bin/sh
# Install the QA build shrunk with exactly the published R8 rules and confirm
# that it starts and stays alive. No instrumentation keeps are applied here.
set -eu
package=com.javierrb35.bibliotecaia.qa
apk=app/build/outputs/apk/debug/app-debug.apk
test -s "$apk"
adb uninstall "$package" >/dev/null 2>&1 || true
adb install "$apk"
adb logcat -c
adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1
sleep 20
adb logcat -d > app/build/optimized-launch-logcat.txt
if grep -F "FATAL EXCEPTION" app/build/optimized-launch-logcat.txt; then
  grep -F -A 30 "FATAL EXCEPTION" app/build/optimized-launch-logcat.txt
  echo "The R8-shrunk app crashed on launch" >&2
  exit 1
fi
adb shell pidof "$package" || { echo "The R8-shrunk app is not running after launch" >&2; exit 1; }
adb shell dumpsys activity activities | grep -F "ResumedActivity" | grep -F "$package" ||
  { echo "The R8-shrunk app has no resumed activity" >&2; exit 1; }
echo "R8-shrunk app launched and stayed in the foreground"
