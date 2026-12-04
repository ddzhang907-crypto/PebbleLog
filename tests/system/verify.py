"""Exercise the optional module only on explicitly named Android emulators."""
import argparse
import os
from pathlib import Path
import re
import sys
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "validation"))
from run import ROOT, command

HOST = "dev.pebblelog.systemfixture.host"
PERMISSION = "android.permission.READ_LOGS"
DEDICATED = "PebbleLog_SystemSynthetic_API31"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--authorized", action="store_true", help="Exercise the platform grant on the dedicated synthetic AVD")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("An explicit emulator serial is required")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")

    def device(*parts):
        return command([str(adb), "-s", args.serial, *parts], timeout=120)

    assert device("shell", "getprop", "ro.kernel.qemu").strip() == "1"
    api = int(device("shell", "getprop", "ro.build.version.sdk").strip())
    if args.authorized:
        if device("emu", "avd", "name").splitlines()[0].strip() != DEDICATED or api != 31:
            raise RuntimeError("Positive grant requires the dedicated synthetic AOSP API 31 AVD")
    folder = ROOT / "artifacts/test-runs" / ("system-" + uuid.uuid4().hex[:12])
    folder.mkdir(parents=True)
    print("Evidence", folder, flush=True)
    gradle = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    (folder / "build.log").write_text(command([str(gradle), "-PpebblelogValidation",
        ":system-host:assembleRelease", ":pebblelog-system:assembleRelease"] + (["--offline"] if args.offline else [])),
        encoding="utf-8")
    apk = ROOT / "tests/system/host/build/outputs/apk/release/system-host-release.apk"
    assert "Success" in device("install", "-r", str(apk))

    def verify(label, expected):
        output = device("shell", "am", "instrument", "-w", "-e", "expected", expected, HOST + "/.SystemRunner")
        (folder / (label + ".log")).write_text(output, encoding="utf-8")
        if "system=" + expected not in output or "INSTRUMENTATION_CODE: -1" not in output:
            raise RuntimeError(output)

    verify("initial", "DENIED" if api >= 26 else "UNSUPPORTED_PLATFORM")
    if args.authorized:
        try:
            device("shell", "pm", "grant", HOST, PERMISSION)
            verify("granted", "GRANTED_UNCONFIRMED")
        finally:
            device("shell", "pm", "revoke", HOST, PERMISSION)
        verify("revoked", "DENIED")
    print(args.serial, "API", api, "PASS", flush=True)


if __name__ == "__main__":
    main()
