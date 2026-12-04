"""Run optimized, synthetic validation phases on explicitly selected emulators."""
import argparse
import base64
import json
import re
import os
from pathlib import Path
import subprocess
import uuid
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "dev.pebblelog.validation.crypto"
SUITES = {
    "hook-conflict": ("HookRunner", "hook", ("conflict",)),
    "hook-translation": ("HookRunner", "hook", ("translated",)),
    "hook-stats": ("HookRunner", "hook", ("metrics",)),
    "hook": ("HookRunner", "hook", ("capture",)),
    "system-access": ("SystemAccessRunner", "access", ("inspect",)),
    "keys": ("KeyRunner", "keys", ("create", "read")),
    "frames": ("CryptoRunner", "frames", ("create", "read")),
    "compat": ("CryptoRunner", "frames", ("create", "read", "compat")),
    "security": ("CryptoRunner", "frames", ("create", "read", "security")),
    "bench": ("CryptoRunner", "frames", ("bench",)),
    "budget": ("CryptoRunner", "frames", ("budget",)),
    "crash": ("DiagnosticRunner", "diagnostics", ("crash",)),
    "watchdog": ("DiagnosticRunner", "diagnostics", ("watchdog",)),
    "history": ("DiagnosticRunner", "diagnostics", ("history",)),
    "trace": ("DiagnosticRunner", "diagnostics", ("trace",)),
    "system-anr": ("DiagnosticRunner", "diagnostics", ("system-anr",)),
    "diag-export": ("DiagnosticRunner", "diagnostics", ("diag-export",)),
}


def command(args, **kwargs):
    process = subprocess.run(args, cwd=ROOT, text=True, encoding="utf-8", errors="replace",
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, **kwargs)
    if process.returncode:
        raise RuntimeError(process.stdout[-6000:])
    return process.stdout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", action="append", required=True)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--suite", choices=SUITES, default="keys")
    parser.add_argument("--cli", type=Path, help="Also check encrypted originals with the desktop CLI")
    args = parser.parse_args()
    if any(not s.startswith("emulator-") or not s[9:].isdigit() for s in args.serial):
        parser.error("Each target must be an explicit emulator serial")
    folder = ROOT / "artifacts/test-runs" / ("validation-" + uuid.uuid4().hex[:12])
    folder.mkdir(parents=True)
    print("Evidence", folder, flush=True)
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    (folder / "build.log").write_text(command([str(wrapper), "-PpebblelogValidation",
        ":validation:assembleRelease"] + (["--offline"] if args.offline else [])), encoding="utf-8")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    apk = ROOT / "tests/validation/build/outputs/apk/release/validation-release.apk"
    for serial in args.serial:
        def device(*cmd):
            return command([str(adb), "-s", serial, *cmd], timeout=120)
        assert device("shell", "getprop", "ro.kernel.qemu").strip() == "1"
        api = device("shell", "getprop", "ro.build.version.sdk").strip()
        assert "Success" in device("install", "-r", str(apk))
        runner, label, phases = SUITES[args.suite]
        for phase in phases:
            device("shell", "am", "force-stop", PACKAGE)
            result = device("shell", "am", "instrument", "-w", "-e", "phase", phase,
                            "-e", "run", folder.name, PACKAGE + "/." + runner)
            (folder / f"{serial}-{phase}.log").write_text(result, encoding="utf-8")
            if label + "=PASS" not in result or "INSTRUMENTATION_CODE: -1" not in result:
                raise RuntimeError(result)
            sample = re.search(r"INSTRUMENTATION_RESULT: sample=([A-Za-z0-9+/=]+)", result)
            if sample:
                original = folder / f"{serial}-encrypted.pblog"
                original.write_bytes(base64.b64decode(sample[1], validate=True))
                if args.cli:
                    check = subprocess.run([args.cli.resolve(), "--jsonl", original], capture_output=True)
                    assert check.returncode == 2 and not check.stdout and b"diagnostic=key_required" in check.stderr
                    (folder / f"{serial}-cli.log").write_bytes(check.stderr)
            support = re.search(r"^INSTRUMENTATION_RESULT: supportZip=([A-Za-z0-9+/=]+)$", result, re.M)
            if phase == "diag-export":
                assert support
                product = folder / (serial + "-support.zip")
                product.write_bytes(base64.b64decode(support[1], validate=True))
                with ZipFile(product) as archive:
                    manifest = json.loads(archive.read("coverage.json"))
                    events = [json.loads(s) for s in archive.read("diagnostics.jsonl").splitlines()]
                    rows = [json.loads(s) for s in archive.read("logs.jsonl").splitlines()]
                    assert manifest["status"] == "PARTIAL" and manifest["records"] == len(rows) == 2
                    assert manifest["events"] == len(events) == 1 and events[0]["kind"] == "JAVA_CRASH"
                    assert "unreadable_diagnostic" in [x["reason"] for x in manifest["diagnosticIssues"]]
                    assert not manifest["includeTraceData"] and "dataBase64" not in events[0]
                    assert sorted(x["message"] for x in rows) == [folder.name + "/earlier", folder.name + "/encrypted"]
                    times = [row["wallMillis"] for row in rows]
                    assert manifest["fromTime"] <= min(times) == manifest["earliestLogMillis"]
                    assert manifest["toTime"] >= max(times) == manifest["latestLogMillis"]
            trace = re.search(r"INSTRUMENTATION_RESULT: trace=(\w+ bytes=\d+)", result)
            if trace:
                print(serial, trace[1], flush=True)
            metrics = re.search(r"INSTRUMENTATION_RESULT: metrics=(\[.*\])", result)
            if metrics:
                rows = json.loads(metrics[1])
                assert len(rows) == 4 and all(row["records"] == 12000 for row in rows)
                (folder / f"{serial}-metrics.json").write_text(json.dumps(rows, indent=2), encoding="utf-8")
        if args.suite == "hook-stats":
            lines = device("logcat", "-d", "-s", "PebbleHook:I")
            for index in range(12):
                marker = folder.name + "/pressure/" + str(index)
                assert sum(line.endswith(marker) for line in lines.splitlines()) == 1, marker
        if args.suite == "hook":
            lines = device("logcat", "-d", "-s", "PebbleHook:I")
            for marker in ("/off", "/java-", "/ndk", "/sdk", "/c", "/disabled"):
                assert sum(folder.name + marker in line for line in lines.splitlines()) == 1, marker
        if label == "frames" and args.suite not in ("bench", "budget"):
            lines = device("logcat", "-d", "-s", "PebbleSec:I")
            assert folder.name + "/control" in lines and folder.name + "/private/" not in lines
        print(f"{serial} API {api} PASS {args.suite}", flush=True)


if __name__ == "__main__":
    main()
