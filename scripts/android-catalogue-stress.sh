#!/bin/sh
# Explicit opt-in; production library, Drive and credentials are never accessed.
set -u
case "${CATALOGUE_VOLUME:-}" in
  100|1000|10000|50000|160000|200000) ;;
  *) echo 'Invalid CATALOGUE_VOLUME' >&2; exit 2 ;;
esac
result=0
sh ./gradlew :app:connectedDebugAndroidTest -PBIBLIOTECA_QA=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.javierrb35.bibliotecaia.backup.CatalogueStressDeviceTest \
  "-Pandroid.testInstrumentationRunnerArguments.catalogueVolume=$CATALOGUE_VOLUME" \
  --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8' \
  -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.vfs.watch=false || result=$?
mkdir -p app/build/qa-catalogue-stress
adb exec-out run-as com.javierrb35.bibliotecaia.qa cat files/catalogue-stress.json > app/build/qa-catalogue-stress/result.json || result=1
adb shell dumpsys meminfo com.javierrb35.bibliotecaia.qa > app/build/qa-catalogue-stress/meminfo-after.txt 2>&1 || true
adb logcat -d -s BiaCatalogueStress > app/build/qa-catalogue-stress/logcat.txt 2>&1 || true
git rev-parse HEAD > app/build/qa-catalogue-stress/commit.txt || result=1
python3 - <<'PY' || result=1
import json, os
from pathlib import Path
report = json.loads(Path('app/build/qa-catalogue-stress/result.json').read_text())
assert report['volume'] == int(os.environ['CATALOGUE_VOLUME'])
assert report['status'] == 'passed', report
print(json.dumps(report, ensure_ascii=False, indent=2))
PY
exit "$result"
