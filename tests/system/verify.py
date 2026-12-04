"""Exercise the optional module only on explicitly named Android emulators."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import sys
import time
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
    parser.add_argument("--capture", action="store_true", help="Exercise foreground collection in the R8 fixtures")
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
        ":system-host:assembleRelease", ":system-peer:assembleRelease", ":pebblelog-system:assembleRelease"] + (["--offline"] if args.offline else [])),
        encoding="utf-8")
    apk = ROOT / "tests/system/host/build/outputs/apk/release/system-host-release.apk"
    if args.capture:
        peer = ROOT / "tests/system/peer/build/outputs/apk/release/system-peer-release.apk"
        assert "Success" in device("install", "-r", str(peer))
    assert "Success" in device("install", "-r", str(apk))

    def verify(label, expected):
        capture = args.capture and label in ("initial", "granted")
        tag = "PbS" + uuid.uuid4().hex[:12]
        extras = ["-e", "tag", tag] if capture else []
        output = device("shell", "am", "instrument", "-w", "-e", "expected", expected, *extras, HOST + "/.SystemRunner")
        (folder / (label + ".log")).write_text(output, encoding="utf-8")
        if "system=" + expected not in output or "INSTRUMENTATION_CODE: -1" not in output:
            raise RuntimeError(output)
        if capture:
            assert ("capture=cross_uid=true stored=1" if label == "granted" else "capture=no_records") in output

    def live_revoke():
        tag = "PbS" + uuid.uuid4().hex[:12]
        component = HOST + "/.SystemRunner"
        with ThreadPoolExecutor(max_workers=1) as pool:
            pending = pool.submit(device, "shell", "am", "instrument", "-w", "-e", "expected", "GRANTED_UNCONFIRMED",
                                  "-e", "tag", tag, "-e", "mode", "live", component)
            deadline = time.monotonic() + 30
            ready = None
            while time.monotonic() < deadline:
                host_pid = device("shell", "pidof " + HOST + " || true").strip()
                if host_pid.isdecimal():
                    logs = device("logcat", "-d", "-b", "main", "--pid=" + host_pid, "-s", tag + ":I")
                    ready = re.search(r"FIXTURE_READY (\d+) (\d+)", logs)
                    if ready:
                        assert "buffer=main event=READY" not in logs
                        break
                if pending.done():
                    raise RuntimeError("Revocation precondition: " + pending.result())
                time.sleep(0.15)
            if not ready:
                raise RuntimeError("No confirmation from the active scoped reader")
            peer_pid, peer_uid = ready.groups()
            device("shell", "pm", "revoke", HOST, PERMISSION)
            revoked_at = int(device("shell", "date", "+%s").strip())
            outcome = pending.result(timeout=25)
            (folder / "live-revoke.log").write_text(outcome, encoding="utf-8")
            if "capture=ACCESS_LOST" in outcome:
                stop = "in_process"
            elif "Process crashed" in outcome or "shortMsg=Process" in outcome:
                stop = "platform_terminated_host"
            else:
                raise RuntimeError(outcome)
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            source_lines = device("logcat", "-d", "-v", "epoch", "-b", "main", "--pid=" + peer_pid,
                                  "--uid=" + peer_uid, "-s", tag + ":I")
            late = re.search(r"(?m)^\s*(\d+)\.\d+[^\n]*PB_EVENT AFTER_STOP\s*$", source_lines)
            if late and int(late[1]) >= revoked_at:
                break
            time.sleep(0.2)
        else:
            raise RuntimeError("The same external PID did not emit the scheduled post-revocation event")
        after = device("shell", "am", "instrument", "-w", "-e", "expected", "DENIED", "-e", "tag", tag,
                       "-e", "mode", "after", component)
        (folder / "after-revoke.log").write_text(after, encoding="utf-8")
        assert "capture=recovered_before_only" in after and "INSTRUMENTATION_CODE: -1" in after, after
        (folder / "revocation.txt").write_text(stop + "\nlate_source_event_verified=true\nstored_after=0\n", encoding="utf-8")
        print("Live revocation:", stop, "post-revocation capture=0", flush=True)

    verify("initial", "DENIED" if api >= 26 else "UNSUPPORTED_PLATFORM")
    if args.authorized:
        try:
            device("shell", "pm", "grant", HOST, PERMISSION)
            verify("granted", "GRANTED_UNCONFIRMED")
            if args.capture:
                live_revoke()
        finally:
            device("shell", "pm", "revoke", HOST, PERMISSION)
        verify("revoked", "DENIED")
    print(args.serial, "API", api, "PASS", flush=True)


if __name__ == "__main__":
    main()
