"""Build and measure the isolated Android Release host. All inputs are synthetic."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from urllib.request import urlopen
from uuid import uuid4
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
DEPS = {
    "com/tencent/mars/mars-xlog/1.2.5/mars-xlog-1.2.5.aar": "b88f37cbe2f0611d2ba8626373cd6ba97586f35742eb96e13d5425f4fe24abac",
    "com/dianping/android/sdk/logan/1.2.4/logan-1.2.4.aar": "adf2ac44dc00b667504b46c8f701b7debf1dbfd103e4cb549bb5b4832871fce4",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--abi", choices=["x86_64", "arm64-v8a", "armeabi-v7a"], required=True)
    parser.add_argument("--sustain", action="store_true")
    parser.add_argument("--compare", action="store_true")
    parser.add_argument("--size", action="store_true")
    args = parser.parse_args()
    run = ROOT / "artifacts/test-runs" / ("bench-" + uuid4().hex[:12])
    run.mkdir(parents=True)
    print("Evidence", run, flush=True)
    deps = ROOT / "artifacts/benchmark-deps"
    deps.mkdir(exist_ok=True)
    for relative, checksum in DEPS.items():
        artifact = deps / Path(relative).name
        if not artifact.is_file():
            with urlopen("https://maven.aliyun.com/repository/jcenter/" + relative, timeout=60) as source:
                content = source.read()
            if hashlib.sha256(content).hexdigest() != checksum:
                raise ValueError("Unrecognized upstream artifact")
            artifact.write_bytes(content)
        with artifact.open("rb") as file:
            if hashlib.sha256(file.read()).hexdigest() != checksum:
                raise ValueError("Incorrect local artifact: " + artifact.name)
    gradle = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    built = ROOT / "tests/benchmark/build/outputs/apk/release/benchmark-release.apk"

    def build(mode):
        with (run / (mode + "-build.log")).open("wb") as log:
            subprocess.run([gradle, "--offline", "--console=plain", "-PpebblelogBenchmark", "-PbenchMode=" + mode,
                            ":benchmark:assembleRelease"], stdout=log, stderr=subprocess.STDOUT, check=True, cwd=ROOT)
        return Path(shutil.copyfile(built, run / (mode + ".apk")))

    if args.size:
        sizes = {}
        for mode in ["plain", "sdk"]:
            apk = build(mode)
            with ZipFile(apk) as archive:
                sizes[mode] = {"apk": apk.stat().st_size, "native": {i.filename: i.file_size for i in archive.infolist()
                                if i.filename.startswith("lib/") and i.filename.endswith(".so")}}
        (run / "size.json").write_text(json.dumps(sizes, indent=2))
    apk = build("measure")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")

    def device(*command):
        result = subprocess.run([adb, "-s", args.serial, *command], capture_output=True, check=True)
        return result.stdout.decode(errors="replace")

    available = device("shell", "getprop", "ro.product.cpu.abilist").strip().split(",")
    if args.abi not in available:
        raise ValueError("ABI unavailable on selected device")
    device("install", "-r", "-t", "--abi", args.abi, apk)
    plan = [(name, threads, 0) for name in (["pebble", "logcat", "xlog", "logan"] if args.compare else ["pebble"])
            for threads in (1, 4)]
    if args.sustain:
        plan.append(("pebble", 4, 300))
    for backend, threads, seconds in plan:
        label = f"{backend}-{threads}-{seconds}"
        result = device("shell", "am", "instrument", "-w", "--abi", args.abi, "-e", "backend", backend,
                        "-e", "threads", str(threads), "-e", "seconds", str(seconds),
                        "dev.pebblelog.benchmark/.BenchRunner")
        (run / (label + ".log")).write_text(result, encoding="utf-8")
        match = re.search(r"^INSTRUMENTATION_RESULT: measurement=(\{.+\})\s*$", result, re.M)
        if not match or "INSTRUMENTATION_CODE: -1" not in result:
            raise RuntimeError(result)
        row = json.loads(match[1])
        if row["abi"] != "C++17/" + args.abi or (seconds and row["elapsedMs"] < (seconds-1)*1000):
            raise ValueError("Unexpected measurement context")
        (run / (label + ".json")).write_text(json.dumps(row, indent=2))
        print(label, json.dumps(row), flush=True)


if __name__ == "__main__":
    main()
