"""Run optimized, synthetic validation phases on explicitly selected emulators."""
import argparse
import os
from pathlib import Path
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "dev.pebblelog.validation.crypto"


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
    parser.add_argument("--suite", choices=["keys"], default="keys")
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
        for phase in ("create", "read"):
            device("shell", "am", "force-stop", PACKAGE)
            result = device("shell", "am", "instrument", "-w", "-e", "phase", phase, PACKAGE + "/.KeyRunner")
            (folder / f"{serial}-{phase}.log").write_text(result, encoding="utf-8")
            if "keys=PASS" not in result or "INSTRUMENTATION_CODE: -1" not in result:
                raise RuntimeError(result)
        print(f"{serial} API {api} PASS Keystore create/restart/unwrap/tamper/loss", flush=True)


if __name__ == "__main__":
    main()
