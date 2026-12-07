#!/bin/sh
# Explicit opt-in; production library, Drive and credentials are never accessed.
set -u
case "${CATALOGUE_VOLUME:-}" in
  100|1000|10000|50000|160000|200000) ;;
  *) echo 'Invalid CATALOGUE_VOLUME' >&2; exit 2 ;;
esac
out=app/build/qa-catalogue-stress
mkdir -p "$out" || exit 1
# connectedAndroidTest may uninstall the QA package before returning. The test
# emits its complete final JSON to BiaCatalogueStress; isolate this execution
# before running it, and verify both that report and the instrumented XML.
adb logcat -c || exit 1
result=0
sh ./gradlew :app:connectedDebugAndroidTest -PBIBLIOTECA_QA=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.javierrb35.bibliotecaia.backup.CatalogueStressDeviceTest \
  "-Pandroid.testInstrumentationRunnerArguments.catalogueVolume=$CATALOGUE_VOLUME" \
  --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8' \
  -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.vfs.watch=false || result=$?
adb logcat -d -s BiaCatalogueStress:I '*:S' > "$out/logcat.txt" 2>&1 || result=1
git rev-parse HEAD > "$out/commit.txt" || result=1
python3 - <<'PY' || result=1
import json
import os
import xml.etree.ElementTree as ET
from pathlib import Path

out = Path('app/build/qa-catalogue-stress')
volume = int(os.environ['CATALOGUE_VOLUME'])
reports = []
for line in (out / 'logcat.txt').read_text(encoding='utf-8').splitlines():
    if 'BiaCatalogueStress' not in line or '{' not in line:
        continue
    try:
        candidate = json.loads(line[line.index('{'):])
    except json.JSONDecodeError:
        continue
    if isinstance(candidate, dict) and candidate.get('volume') == volume:
        reports.append(candidate)
assert len(reports) == 1, f'Expected one complete final report; found {len(reports)}'
report = reports[0]
(out / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
assert report['status'] == 'passed', report
assert report['manifestVersion'] == 4, report
assert report['sectionRows']['books'] == volume, report
assert report['sectionRows']['originals'] == volume, report
assert report['memorySamples'] > 0, report
for phase in ('seed', 'export', 'stage', 'receiptIndex', 'receiptLookup', 'restore', 'verify', 'repeat', 'verifyRepeat'):
    assert isinstance(report[phase + 'Ms'], int) and report[phase + 'Ms'] >= 0, phase
cases = []
for xml in Path('app/build/outputs/androidTest-results/connected').rglob('TEST-*.xml'):
    for case in ET.parse(xml).iter('testcase'):
        if (case.get('classname') == 'com.javierrb35.bibliotecaia.backup.CatalogueStressDeviceTest'
                and case.get('name') == 'realRoomRoundTripPreservesAllPagedMetadataAtSelectedVolume'):
            cases.append(case)
assert len(cases) == 1, f'Expected exactly one instrumented benchmark result; found {len(cases)}'
assert all(cases[0].find(tag) is None for tag in ('failure', 'error', 'skipped')), 'Instrumented benchmark did not pass'
print(json.dumps(report, ensure_ascii=False, indent=2))
PY
exit "$result"
