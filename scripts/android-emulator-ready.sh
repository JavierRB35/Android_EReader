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
# Hosted runners differ: public repositories get 4 vCPU, private ones 2 vCPU/7 GB.
# On 2 vCPU the API36 image's own boot-time processes (Launcher3, System UI,
# Phone, system_server's input dispatcher shown as "system") can raise an ANR minutes after boot_completed, and its dialog keeps
# the focus away from every test window. Recover only those system ANRs, each
# package at most once, and only before any test runs. Any other ANR (this app
# included) or a recurrence stays a failure.
stable_needed=20
max_attempts=120
attempt=0
stable=0
recovered=""
while [ "$attempt" -lt "$max_attempts" ]; do
  attempt=$((attempt + 1))
  adb -s "$serial" shell dumpsys window displays > "$diagnostics/preflight-windows.txt"
  focus="$(grep 'mCurrentFocus=' "$diagnostics/preflight-windows.txt" || true)"
  printf '%s %s\n' "$attempt" "$focus" >> "$diagnostics/preflight-focus.txt"
  anr="$(printf '%s\n' "$focus" | sed -n 's/.*Application Not Responding: \([A-Za-z0-9_.]*\)}.*/\1/p' | head -n 1)"
  if [ -n "$anr" ]; then
    case "$anr" in
      com.android.launcher3|com.android.systemui|com.android.phone|system) ;;
      *)
        echo "Unexpected ANR: preserving failure without dismissing it."
        printf '%s\n' "$focus"
        adb -s "$serial" logcat -d -t 4000 > "$diagnostics/preflight-unexpected-anr-logcat.txt" || true
        grep -E 'ANR in|Reason:' "$diagnostics/preflight-unexpected-anr-logcat.txt" | tail -20 || true
        exit 1 ;;
    esac
    case " $recovered " in
      *" $anr "*) echo "System ANR of $anr recurred before tests"; printf '%s\n' "$focus"; exit 1 ;;
    esac
    cp "$diagnostics/preflight-windows.txt" "$diagnostics/preflight-anr-$anr.txt"
    adb -s "$serial" logcat -d -t 1000 > "$diagnostics/preflight-anr-$anr-logcat.txt"
    grep -E 'ANR in|Reason:' "$diagnostics/preflight-anr-$anr-logcat.txt" | tail -6 || true
    echo "Recovering the evidenced pre-test system ANR of $anr once."
    if [ "$anr" = "com.android.launcher3" ]; then
      adb -s "$serial" shell am force-stop com.android.launcher3
      adb -s "$serial" shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
    else
      # Close the system ANR dialog ("wait"); the system process is left running.
      adb -s "$serial" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS
    fi
    recovered="$recovered $anr"
    stable=0
  elif printf '%s\n' "$focus" | grep -q 'com\.android\.launcher3/'; then
    stable=$((stable + 1))
    # Observe well beyond the input and broadcast timeouts instead of treating
    # boot_completed as UI readiness.
    [ "$stable" -lt "$stable_needed" ] || { echo "Launcher focus stable; starting the unchanged test suite."; exit 0; }
  else
    stable=0
  fi
  sleep 1
done
echo "Emulator never reached stable launcher focus; tests were not started."
tail -n 5 "$diagnostics/preflight-focus.txt" || true
exit 1
