#!/bin/sh
# Prepare the exact QA APKs before the emulator starts.
# Retry only Maven throttling during the build (never retry assertions here).
if [ "${1:-}" = "--prepare" ]; then
  attempt=1
  log="$(mktemp)"
  trap 'rm -f "$log"' EXIT HUP INT TERM
  while :; do
    if sh ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PBIBLIOTECA_QA=true --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8' -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.vfs.watch=false > "$log" 2>&1; then
      cat "$log"
      exit 0
    else
      result=$?
      cat "$log"
      if [ "$attempt" -ge 3 ] || ! grep -q 'Received status code 429' "$log"; then
        exit "$result"
      fi
      echo "Dependency server throttled the prebuild (HTTP 429); retry $attempt/2."
      sleep "$((attempt * 30))"
      attempt=$((attempt + 1))
    fi
  done
fi

# The API36 launcher may leave its own ANR dialog above every app at boot.
# Repair only that evidenced CI condition before instrumentation, never an app failure.
if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
  sh scripts/android-emulator-ready.sh || exit "$?"
fi

# CI-only focus trace: record every change of the focused window while the
# unchanged suite runs, so a window that steals focus is named in the job log.
focus_trace=""
if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
  mkdir -p app/build/outputs/androidTest-results/connected/diagnostics
  focus_trace=app/build/outputs/androidTest-results/connected/diagnostics/focus-trace.txt
  : > "$focus_trace"
  (
    last=""
    while :; do
      now="$(adb shell dumpsys window displays 2>/dev/null | grep -E 'mCurrentFocus=' | head -1 | tr -d '\r')"
      if [ "$now" != "$last" ]; then
        printf '%s %s\n' "$(date -u +%H:%M:%S)" "$now" >> "$focus_trace"
        last="$now"
      fi
      sleep 1
    done
  ) &
  focus_pid=$!
  trap 'kill "$focus_pid" 2>/dev/null || true' EXIT
fi

# Isolated QA app: no live updater or system notification during UI assertions.
# Preserve the full instrumentation class list and original test exit status.
diag_print() {
  echo "::group::Diagnostics: focused window over time"
  [ -z "$focus_trace" ] || cat "$focus_trace"
  echo "::endgroup::"
}
echo "Host: nproc=$(nproc)"; free -m || true
if sh ./gradlew :app:connectedDebugAndroidTest -PBIBLIOTECA_QA=true "-Pandroid.testInstrumentationRunnerArguments.class=$1" --no-daemon --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx${BIA_TEST_GRADLE_XMX:-3g} -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8" -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.vfs.watch=false; then
  diag_print
  exit 0
else
  result=$?
  mkdir -p app/build/outputs/androidTest-results/connected/diagnostics
  adb shell dumpsys window > app/build/outputs/androidTest-results/connected/diagnostics/windows.txt || true
  adb shell dumpsys activity activities > app/build/outputs/androidTest-results/connected/diagnostics/activities.txt || true
  adb shell dumpsys power > app/build/outputs/androidTest-results/connected/diagnostics/power.txt || true
  adb logcat -d -t 2000 > app/build/outputs/androidTest-results/connected/diagnostics/logcat.txt || true
  # Artifacts are not always reachable: repeat the decisive evidence in the log.
  echo "::group::Diagnostics: focused window over time"
  [ -z "$focus_trace" ] || cat "$focus_trace"
  echo "::endgroup::"
  echo "::group::Diagnostics: windows and ANR evidence"
  grep -E 'mCurrentFocus=|mFocusedApp=|mFocusedWindow=' app/build/outputs/androidTest-results/connected/diagnostics/windows.txt || true
  adb logcat -d -b events -t 4000 | grep -E 'am_anr|am_crash|wm_on_top_resumed|input_focus' | tail -80 || true
  adb logcat -d -t 20000 | grep -E 'ANR in|Application Not Responding|FATAL EXCEPTION|Input dispatching timed out|InputDispatcher.*focus|Waiting because no window has focus' | tail -60 || true
  echo "::endgroup::"
  exit "$result"
fi
