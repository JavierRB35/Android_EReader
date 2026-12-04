#!/bin/sh
# Full regression in the isolated QA package, just like startup/parity.
# No class filter: all instrumentation tests must run.
if sh ./gradlew :app:connectedDebugAndroidTest -PBIBLIOTECA_QA=true --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8' -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.vfs.watch=false; then
  exit 0
else
  result=$?
  diagnostics=app/build/outputs/androidTest-results/connected/diagnostics
  mkdir -p "$diagnostics"
  adb shell dumpsys window > "$diagnostics/window.txt" 2>&1 || true
  adb shell dumpsys activity activities > "$diagnostics/activities.txt" 2>&1 || true
  adb logcat -d -t 3000 > "$diagnostics/logcat.txt" 2>&1 || true
  exit "$result"
fi
