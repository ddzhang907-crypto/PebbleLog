"""Measure continuous synthetic writers and verify every checkpoint on two explicit emulators."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import threading
import uuid

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "dev.pebblelog.soak"


def checked(args, timeout):
    run = subprocess.run([str(value) for value in args], cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                         timeout=timeout, encoding="utf-8", errors="replace")
    if run.returncode:
        raise RuntimeError(run.stdout[-3000:])
    return run.stdout


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--default", required=True)
    p.add_argument("--encrypted", required=True)
    p.add_argument("--seconds", type=int, default=3600,
                   help="active writer seconds per profile (default: 3600, formal release: 86400)")
    p.add_argument("--window", type=int, default=1800)
    p.add_argument("--restart-windows", action="store_true", help="Restart after every window instead of after the final checkpoint")
    p.add_argument("--offline", action="store_true")
    args = p.parse_args()
    if not 10 <= args.window <= 1800 or args.seconds < 10 or (0 < args.seconds % args.window < 10):
        p.error("Use windows of 10..1800 seconds and at least 10 seconds in any final window")
    if args.default == args.encrypted or any(not re.fullmatch(r"emulator-\d+", s) for s in (args.default, args.encrypted)):
        p.error("Select two distinct emulators")
    run_id = uuid.uuid4().hex[:12]
    report = ROOT / "artifacts/test-runs"/("soak-"+run_id)
    report.mkdir(parents=True)
    print("Evidence",report,flush=True)
    wrapper = ROOT/("gradlew.bat" if os.name == "nt" else "gradlew")
    (report/"build.log").write_text(checked([wrapper,"-PpebblelogSoak",":soak:assembleRelease",":pebblelog-android:bundleReleaseAar"]
                                            + (["--offline"] if args.offline else []),600),encoding="utf-8")
    sdk = Path(os.environ["ANDROID_HOME"])
    adb = sdk/"platform-tools"/("adb.exe" if os.name == "nt" else "adb")
    apk = ROOT/"tests/soak/build/outputs/apk/release/soak-release.apk"
    core = ROOT/"pebblelog-android/build/outputs/aar/pebblelog-android-release.aar"
    stamp = {"base":checked(["git","rev-parse","HEAD"],15).strip(),"apkSha256":hashlib.sha256(apk.read_bytes()).hexdigest(),
             "aarSha256":hashlib.sha256(core.read_bytes()).hexdigest(),"secondsPerProfile":args.seconds,"window":args.window,
             "startedUTC":datetime.now(timezone.utc).isoformat(),"harnessSha256":hashlib.sha256(Path(__file__).read_bytes()).hexdigest()}
    (report/"candidate.json").write_text(json.dumps(stamp,indent=2),encoding="utf-8")

    def measure(profile,serial):
        def device(*cmd,timeout=120):
            return checked([adb,"-s",serial,*cmd],timeout)
        assert device("shell","getprop","ro.kernel.qemu").strip() == "1"
        assert "Success" in device("install","-r",apk)
        active = total = window = 0
        if not args.restart_windows:
            device("shell","am","force-stop",PACKAGE)
            command = [adb,"-s",serial,"shell","am","instrument","-w","-e","phase","continuous","-e","token",run_id+"-0",
                       "-e","profile",profile,"-e","seconds",str(args.seconds),"-e","window",str(args.window),PACKAGE+"/.SoakRunner"]
            last_count = 0
            with subprocess.Popen(command,cwd=ROOT,encoding="utf-8",errors="replace",stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT) as proc, (report/(profile+"-continuous.log")).open("w",encoding="utf-8") as log:
                deadline = threading.Timer(args.seconds*2+300, proc.kill)
                deadline.start()
                finished = False
                try:
                    for line in proc.stdout:
                        log.write(line)
                        log.flush()
                        if line.startswith("INSTRUMENTATION_STATUS: checkpoint="):
                            row = json.loads(line.split("=",1)[1])
                            writing, reading = row["write"],row["read"]
                            assert writing["accepted"] == reading["decoded"] and writing["calls"] == writing["accepted"]+writing["full"]
                            assert writing["activeMillis"] >= (row["activeSeconds"]-active)*1000 and row["window"]==window
                            last_count = reading["decoded"]
                            active, total, window = row["activeSeconds"], total+last_count, window+1
                            with (report/(profile+".jsonl")).open("a",encoding="utf-8") as trace:
                                trace.write(json.dumps(row)+"\n")
                            print(profile,"checkpoint",window,"activeSeconds",active,"decoded",total,flush=True)
                        if line.strip()=="INSTRUMENTATION_CODE: -1":
                            finished = True
                finally:
                    deadline.cancel()
                if proc.wait()!=0 or not finished or active!=args.seconds:
                    raise RuntimeError("Continuous run failed, see "+str(log.name))
            device("shell","am","force-stop",PACKAGE)
            recovery = device("shell","am","instrument","-w","-e","phase","continuous-recovery","-e","token",run_id+"-0",
                              "-e","profile",profile,PACKAGE+"/.SoakRunner",timeout=240)
            (report/(profile+"-final-recovery.log")).write_text(recovery,encoding="utf-8")
            match = re.search(r"^INSTRUMENTATION_RESULT: measurement=(\{.+\})\s*$",recovery,re.M)
            assert "INSTRUMENTATION_CODE: -1" in recovery and match and json.loads(match[1])["decoded"]==last_count
            return {"windows":window,"activeSeconds":active,"decoded":total,"recoveredFinal":last_count}
        while active < args.seconds:
            seconds = min(args.window,args.seconds-active)
            marker = run_id+"-"+str(window)
            values = {}
            for phase in ("write","recover"):
                device("shell","am","force-stop",PACKAGE)
                output = device("shell","am","instrument","-w","-e","phase",phase,"-e","token",marker,
                                "-e","profile",profile,"-e","seconds",str(seconds),PACKAGE+"/.SoakRunner",
                                timeout=seconds+240 if phase=="write" else 240)
                (report/f"{profile}-{window}-{phase}.log").write_text(output,encoding="utf-8")
                match = re.search(r"^INSTRUMENTATION_RESULT: measurement=(\{.+\})\s*$",output,re.M)
                if not match or "INSTRUMENTATION_CODE: -1" not in output:
                    raise RuntimeError(output[-2600:])
                values[phase] = json.loads(match[1])
            write = values["write"]
            assert write["activeMillis"] >= seconds*1000 and write["accepted"]==values["recover"]["decoded"]
            assert write["calls"]==write["accepted"]+write["full"]
            active += seconds
            total += write["accepted"]
            values.update(profile=profile,serial=serial,window=window,activeSeconds=active,totalDecoded=total)
            with (report/(profile+".jsonl")).open("a",encoding="utf-8") as log:
                log.write(json.dumps(values)+"\n")
            print(profile,"checkpoint",window,"activeSeconds",active,"recovered",total,flush=True)
            window += 1
        return {"windows":window,"activeSeconds":active,"decoded":total}
    if os.name == "nt":
        import ctypes
        ctypes.windll.kernel32.SetThreadExecutionState(0x80000001)
    try:
        with ThreadPoolExecutor(2) as pool:
            tasks = {key:pool.submit(measure,key,serial) for key,serial in (("default",args.default),("encrypted",args.encrypted))}
            result = {key:f.result() for key,f in tasks.items()}
    finally:
        if os.name == "nt":
            ctypes.windll.kernel32.SetThreadExecutionState(0x80000000)
    (report/"complete.json").write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
    print("PASS",result,flush=True)


if __name__ == "__main__":
    main()
