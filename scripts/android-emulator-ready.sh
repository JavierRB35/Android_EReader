#!/bin/sh
# CI-only readiness gate. Never dismiss an app ANR or retry test assertions.
set -eu
[ "${GITHUB_ACTIONS:-}" = "true" ] || { echo "This recovery gate is only for hosted CI."; exit 1; }
serial="$(adb -e get-serialno)"
case "$serial" in emulator-[0-9]*) ;; *) echo "Refusing a non-emulator target"; exit 1 ;; esac
api="$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
[ "$api" = "36" ] || exit 0
qemu="$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')"
[ "$qemu" = "1" ] || { echo "Target is not a verified emulator"; exit 1; }
diagnostics=app/build/outputs/androidTest-results/connected/diagnostics
mkdir -p "$diagnostics"
attempt=0
stable=0
recovered=0
while [ "$attempt" -lt 30 ]; do
  attempt=$((attempt + 1))
  adb -s "$serial" shell dumpsys window displays > "$diagnostics/preflight-windows.txt"
  focus="$(grep 'mCurrentFocus=' "$diagnostics/preflight-windows.txt" || true)"
  printf '%s %s\n' "$attempt" "$focus" >> "$diagnostics/preflight-focus.txt"
  if printf '%s\n' "$focus" | grep -q 'Application Not Responding: com\.android\.launcher3}'; then
    [ "$recovered" -eq 0 ] || { echo "Launcher ANR recurred before tests"; exit 1; }
    cp "$diagnostics/preflight-windows.txt" "$diagnostics/preflight-launcher-anr.txt"
    adb -s "$serial" logcat -d -t 1000 > "$diagnostics/preflight-launcher-logcat.txt"
    echo "Recovering the evidenced pre-test Launcher3 ANR once."
    adb -s "$serial" shell am force-stop com.android.launcher3
    adb -s "$serial" shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
    recovered=1
    stable=0
  elif printf '%s\n' "$focus" | grep -q 'Application Not Responding'; then
    echo "Unexpected ANR: preserving failure without dismissing it."
    printf '%s\n' "$focus"
    adb -s "$serial" logcat -d -t 4000 > "$diagnostics/preflight-unexpected-anr-logcat.txt" || true
    grep -E 'ANR in|Reason:|Load:|CPU usage|TOTAL' "$diagnostics/preflight-unexpected-anr-logcat.txt" | head -40 || true
    exit 1
  elif printf '%s\n' "$focus" | grep -q 'com\.android\.launcher3/'; then
    stable=$((stable + 1))
    # Observe beyond the input timeout instead of treating boot_completed as UI readiness.
    [ "$stable" -lt 7 ] || { echo "Launcher focus stable; starting the unchanged test suite."; exit 0; }
  else
    stable=0
  fi
  sleep 1
done
echo "Emulator never reached stable launcher focus; tests were not started."
exit 1
