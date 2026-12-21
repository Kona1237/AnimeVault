"""Offline acceptance on a fresh synthetic Android repository."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

ANDROID = Path(__file__).resolve().parents[1]
CRATE = ANDROID.parent / "rust/animevault_core"
REPORT = ANDROID / ".verification/verify-animevault.json"
CASES = ("libraryRoundTrip", "privacyAndRotation", "boundedQueueAndShortSession", "storageFailureIsIsolated", "eventVocabularyAndFlush")


PRIVACY_CASES = ("privateFailureDetailsNeverEnterProductEvents",
                 "successfulSearchNeverLogsQueryOrMatchingEntryAcrossRotations")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--force-failure", action="store_true")
    args = parser.parse_args()
    checks = []
    os.umask(0o077)
    env = os.environ.copy()
    env.setdefault("JAVA_HOME", "/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home")
    env.setdefault("ANDROID_HOME", str(Path.home()/"Library/Android/sdk"))
    cargo = str(Path.home()/".cargo/bin/cargo")

    def run(argv, cwd):
        return subprocess.run(argv, cwd=cwd, env=env, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, timeout=360, text=True)

    def result(name, ok, details, duration=None):
        checks.append(dict(name=name, status="PASS" if ok else "FAIL",
                           duration_ms=round((time.monotonic()-start)*1000) if duration is None else duration,
                           details=details))

    start = time.monotonic()
    try:
        with tempfile.TemporaryDirectory(prefix="av-verify-") as tmp:
            env["AV_VERIFY_OUTPUT"] = tmp
            test = "pl.jankonkol.animevault.TelemetryTest"
            proc = run(["./gradlew", "--offline", "--max-workers=2", ":app:testDebugUnitTest",
                        "--tests", test, "--rerun"], ANDROID)
            cases = []
            if proc.returncode == 0:
                suite = ET.parse(ANDROID/f"app/build/test-results/testDebugUnitTest/TEST-{test}.xml")
                cases = suite.findall("testcase")
            privacy = sum(1 for name in PRIVACY_CASES
                          if [len(c) for c in cases if c.get("name") == name] == [0])
            result("android_jvm", proc.returncode == 0 and privacy == len(PRIVACY_CASES),
                   {"exit": proc.returncode, "privacy_cases": privacy})
            if proc.returncode == 0:
                for name in CASES:
                    found = [c for c in cases if c.get("name") == name]
                    result(name, len(found) == 1 and len(found[0]) == 0, {"executions": len(found)},
                           round(float(found[0].get("time"))*1000) if found else 0)
            start = time.monotonic()
            proc = run([cargo, "test", "--offline", "--locked", "--quiet"], CRATE)
            result("rust_schema_ffi", proc.returncode == 0, {"exit": proc.returncode})
            logs = Path(tmp)/"telemetry"
            for negative in ([True] if args.force_failure else [False, True]):
                start = time.monotonic()
                if negative:
                    path = logs/"events.jsonl"
                    lines = path.read_text().splitlines()
                    lines[0] = json.dumps(dict(json.loads(lines[0]), forbidden="TEST_FAKE_TOKEN_NOT_REAL"))
                    path.write_text("\n".join(lines)+"\n")
                proc = run([cargo, "run", "--offline", "--locked", "--quiet", "--", str(logs)], CRATE)
                info = json.loads(proc.stdout)
                if negative and not args.force_failure:
                    ok = proc.returncode != 0 and not info["ok"] and info["reason"] == "record"
                    name = "negative_unknown_field"
                else:
                    ok = proc.returncode == 0 and info["ok"]
                    name = "jsonl_coverage"
                result(name, ok, {"exit": proc.returncode, "counts": info["counts"]})
    except Exception as error:
        result("execution", False, {"kind": type(error).__name__})
    ok = all(c["status"] == "PASS" for c in checks) and len(checks) == len(CASES) + 4
    report = json.dumps({"status": "PASS" if ok else "FAIL", "checks": checks}, indent=2)
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=REPORT.parent, delete=False) as out:
        out.write(report+"\n")
    os.replace(out.name, REPORT)
    print(report)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
