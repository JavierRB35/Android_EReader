#!/bin/sh
# Focused C07 acceptance on a tablet-sized Android emulator, using the exact
# already-built isolated QA APKs. This does not substitute for physical tablets.
set -eu
out=app/build/qa-dashboard-tablet
mkdir -p "$out"
app=com.javierrb35.bibliotecaia.qa
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
target=com.javierrb35.bibliotecaia.analytics.ReadingDashboardDeviceTest
# Always restore the disposable emulator's display settings, including failures.
restore() {
  adb shell wm size reset || true
  adb shell wm density reset || true
}
trap restore EXIT
trap 'exit 1' HUP INT TERM
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell wm size 1200x1920
adb shell wm density 240
adb shell wm size > "$out/display.txt"
adb shell wm density >> "$out/display.txt"
adb shell am instrument -w -e class "$target#chartTableDrillDownAndSavedViewSurviveNewLaunch" \
  -e dashboardTablet true "$runner" > "$out/instrumentation.txt" 2>&1 || {
    cat "$out/instrumentation.txt"
    exit 1
  }
cat "$out/instrumentation.txt"
# am instrument may report failed assertions even when the adb command exits 0.
grep -F 'OK (1 test)' "$out/instrumentation.txt"
if grep -E 'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=' "$out/instrumentation.txt"; then
  exit 1
fi
for name in filters chart table; do
  adb exec-out run-as "$app" cat "files/qa-dashboard-$name.png" > "$out/$name.png"
done
python3 - "$out" <<'PY'
import hashlib, pathlib, struct, sys
root = pathlib.Path(sys.argv[1])
digests = {}
sizes = set()
for name in ("filters", "chart", "table"):
    data = (root / (name + ".png")).read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", name
    width, height = struct.unpack(">II", data[16:24])
    # PixelCopy captures the real Activity window, excluding system bars if inset.
    assert width == 1200 and 1680 <= height <= 1920, (name, width, height)
    sizes.add((width, height))
    digests[name] = hashlib.sha256(data).hexdigest()
    print(f"{name}: {width}x{height}, {len(data)} bytes, SHA256 {digests[name]}")
assert len(sizes) == 1, "Inconsistent Activity window sizes"
assert len(set(digests.values())) == 3, "Duplicate tablet screenshots are not visual evidence"
PY
