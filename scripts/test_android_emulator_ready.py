"""Exercise emulator preparation with a fake adb; never contact a real device."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("android-emulator-ready.sh").resolve()
LAUNCHER = "mCurrentFocus=Window{1 u0 com.android.launcher3/.QuickstepLauncher}"
ANR = "mCurrentFocus=Window{2 u0 Application Not Responding: com.android.launcher3}"
SYSTEMUI = "mCurrentFocus=Window{4 u0 Application Not Responding: com.android.systemui}"
PHONE = "mCurrentFocus=Window{6 u0 Application Not Responding: com.android.phone}"
SYSTEM = "mCurrentFocus=Window{7 u0 Application Not Responding: system}"

FAKE_ADB = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
root = pathlib.Path(os.environ["FAKE_ADB_ROOT"])
args = sys.argv[1:]
with (root / "calls").open("a") as out:
    out.write(" ".join(args) + "\n")
if args == ["-e", "get-serialno"]:
    print(os.environ.get("FAKE_SERIAL", "emulator-5554"))
elif "getprop" in args:
    print("36" if args[-1] == "ro.build.version.sdk" else "1")
elif "dumpsys" in args:
    path = root / "index"
    index = int(path.read_text()) if path.exists() else 0
    frames = json.loads(os.environ["FAKE_FOCUS"])
    print(frames[min(index, len(frames) - 1)])
    path.write_text(str(index + 1))
'''

@unittest.skipIf(os.name == "nt", "Hosted gate uses POSIX sh")
class EmulatorReadyTest(unittest.TestCase):
    def execute(self, frames, serial="emulator-5554"):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            adb = root / "adb"
            adb.write_text(FAKE_ADB)
            adb.chmod(0o755)
            pause = root / "sleep"
            pause.write_text("#!/bin/sh\nexit 0\n")
            pause.chmod(0o755)
            env = dict(os.environ, GITHUB_ACTIONS="true", FAKE_ADB_ROOT=folder,
                       FAKE_SERIAL=serial, FAKE_FOCUS=json.dumps(frames))
            env["PATH"] = folder + os.pathsep + env["PATH"]
            result = subprocess.run(["sh", str(SCRIPT)], cwd=root, env=env,
                                    capture_output=True, text=True, timeout=60)
            calls = (root / "calls").read_text()
            return result, calls

    def test_healthy_emulator_does_not_restart_launcher(self):
        result, calls = self.execute([LAUNCHER])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertNotIn("force-stop", calls)
        self.assertNotIn("CLOSE_SYSTEM_DIALOGS", calls)
        self.assertEqual(20, calls.count("dumpsys"))

    def test_pre_test_launcher_anr_recovers_once_then_requires_stability(self):
        result, calls = self.execute([ANR, LAUNCHER])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(1, calls.count("force-stop com.android.launcher3"))
        self.assertIn("am start -W", calls)
        self.assertEqual(21, calls.count("dumpsys"))

    def test_app_anr_is_never_dismissed(self):
        result, calls = self.execute(["mCurrentFocus=Window{3 u0 Application Not Responding: com.javierrb35.bibliotecaia}"])
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("force-stop", calls)
        self.assertNotIn("CLOSE_SYSTEM_DIALOGS", calls)

    def test_boot_time_system_ui_and_phone_anrs_close_once_each(self):
        result, calls = self.execute([SYSTEMUI, LAUNCHER, PHONE, LAUNCHER, SYSTEM, LAUNCHER])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(3, calls.count("CLOSE_SYSTEM_DIALOGS"))
        self.assertNotIn("force-stop", calls)
        # Stability restarts after every recovery: the full window follows the last one.
        self.assertEqual(5 + 20, calls.count("dumpsys"))

    def test_recurring_system_ui_anr_remains_failure(self):
        result, calls = self.execute([SYSTEMUI, LAUNCHER, SYSTEMUI])
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, calls.count("CLOSE_SYSTEM_DIALOGS"))

    def test_other_system_package_anr_is_not_dismissed(self):
        result, calls = self.execute(["mCurrentFocus=Window{5 u0 Application Not Responding: com.android.settings}"])
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("CLOSE_SYSTEM_DIALOGS", calls)
        self.assertNotIn("force-stop", calls)

    def test_recurring_launcher_failure_remains_failure(self):
        result, calls = self.execute([ANR, LAUNCHER, ANR])
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, calls.count("force-stop com.android.launcher3"))

    def test_never_targets_a_physical_device(self):
        result, calls = self.execute([ANR], serial="physical-device")
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("shell", calls)

    def test_missing_focus_times_out_without_running_or_suppressing_tests(self):
        result, calls = self.execute(["mCurrentFocus=null"])
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(120, calls.count("dumpsys"))
        self.assertNotIn("force-stop", calls)
