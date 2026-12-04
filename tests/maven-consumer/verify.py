"""Build a separate Release consumer from published Maven metadata or a standalone AAR."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import uuid
import support_checks
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).resolve().parent


def call(args, env, report, timeout=420):
    with report.open("wb") as out:
        result = subprocess.run([str(a) for a in args], stdout=out, stderr=subprocess.STDOUT,
                                env=env, timeout=timeout)
    text = report.read_text(encoding="utf-8", errors="replace")
    if result.returncode:
        raise RuntimeError(text[-2200:])
    return text


def check_symbols(aar, sdk, temp):
    executable = "llvm-readelf.exe" if os.name == "nt" else "llvm-readelf"
    readelf = next((sdk/"ndk/29.0.14206865/toolchains/llvm/prebuilt").glob("*/bin/"+executable))
    symbol_zip = aar.with_name(aar.stem+"-native-symbols.zip")
    with ZipFile(aar) as archive, ZipFile(symbol_zip) as symbols:
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
            names = ("jni/"+abi+"/libpebblelog.so", "prefab/modules/pebblelog/libs/android."+abi+"/libpebblelog.so")
            images = [archive.read(name) for name in names] + [symbols.read(abi+"/libpebblelog.so")]
            ids = []
            for i, data in enumerate(images):
                assert (b".debug_info" in data) == (i == 2)
                binary = temp/("elf-"+str(i))
                binary.write_bytes(data)
                notes = subprocess.check_output([str(readelf), "-n", str(binary)], text=True)
                ids.append(re.search(r"Build ID: ([a-f0-9]+)", notes)[1])
            assert len(set(ids)) == 1, abi


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--gradle", type=Path, required=True)
    parser.add_argument("--jdk", type=Path, required=True)
    parser.add_argument("--agp", choices=("8.6.1", "9.4.1"), required=True)
    parser.add_argument("--kind", choices=("java", "mixed", "support", "measure", "aar"), required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("An explicit emulator is required")
    env = dict(os.environ, JAVA_HOME=str(args.jdk.resolve()))
    sdk = Path(env["ANDROID_HOME"])
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    report = ROOT / "artifacts/test-runs" / ("maven-" + uuid.uuid4().hex[:12])
    report.mkdir(parents=True)
    print("Evidence", report, flush=True)
    version = re.search(r"^pebblelogVersion=(.+)$", (ROOT/"gradle.properties").read_text(), re.M)[1]
    repository = ROOT / "build/verification-maven"
    aar = repository / "local/pebblelog/verification/pebblelog-android" / version / ("pebblelog-android-"+version+".aar")
    def device(*cmd):
        return subprocess.check_output([str(adb), "-s", args.serial, *map(str, cmd)],
                                       text=True, encoding="utf-8", errors="replace", timeout=95).strip()
    assert device("shell", "getprop", "ro.kernel.qemu") == "1"
    package = "dev.pebblelog.external.p" + uuid.uuid4().hex[:10]
    with tempfile.TemporaryDirectory(prefix="pebblelog-consumer-") as temp:
        host = Path(temp)/"host"
        shutil.copytree(FIXTURE, host, ignore=shutil.ignore_patterns("*.py", "__pycache__", "build", ".gradle", ".cxx"))
        properties = "android.useAndroidX=true\norg.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8\n"
        cmd = [args.gradle.resolve(), "-p", host, "--console=plain",
               "-PhostAgp="+args.agp, "-PsdkVersion="+version, "-PhostId="+package]
        if args.kind == "aar":
            shutil.copyfile(aar, host/"pebblelog-android.aar")
            properties += "kotlin.stdlib.default.dependency=false\n"
            cmd.append("-PstandaloneAar")
        else:
            cmd.append("-PpebbleRepository="+str(repository))
        (host/"gradle.properties").write_text(properties)
        if args.kind == "measure":
            cmd.append("-PmeasureField")
        if args.kind == "support":
            cmd.append("-Psupport")
            support_checks.keys(ROOT, host, Path(temp), env)
        if args.offline:
            cmd.append("--offline")
        if args.kind == "mixed":
            cmd.append("-Pmixed")
            if args.agp == "8.6.1":
                cmd.append("-PlegacyKotlin")
        call(cmd + ["assembleRelease"], env, report/"build.log")
        apk = next((host/"build/outputs/apk/release").glob("*.apk"))
        if args.kind == "aar":
            deps = call(cmd + ["dependencies", "--configuration", "releaseRuntimeClasspath"], env, report/"dependencies.txt")
            assert "local.pebblelog.verification" not in deps
            assert any(line.rstrip().endswith("org.jetbrains.kotlin:kotlin-stdlib:1.9.25") for line in deps.splitlines())
        check_symbols(aar, sdk, Path(temp))
        with ZipFile(aar) as archive, ZipFile(apk) as product:
            assert "minCompileSdk=35" in archive.read("META-INF/com/android/build/gradle/aar-metadata.properties").decode()
            notice = "assets/pebblelog/notices/LZ4.txt"
            assert archive.read(notice) == product.read(notice) == (ROOT/"third_party/lz4/LICENSE").read_bytes()
        assert "Success" in device("install", apk)
        try:
            runner = {"support":"SupportRunner","measure":"FieldRunner"}.get(args.kind,"Runner")
            result = device("shell", "am", "instrument", "-w", package+"/dev.pebblelog.external."+runner)
            (report/"device.txt").write_text(result, encoding="utf-8")
            assert "external=PASS "+version in result and "INSTRUMENTATION_CODE: -1" in result, result
            if args.kind == "measure":
                field = json.loads(re.search(r"^INSTRUMENTATION_RESULT: field=(\{.+\})\s*$",result,re.M)[1])
                assert field["records"] == 1024 and field["pairs"] == 4 and len(field["diagnosticMs"]) == 3
                (report/"field.json").write_text(json.dumps(field,indent=2)+"\n",encoding="utf-8")
            if args.kind == "support":
                for name in ("current.pbse", "next.pbse"):
                    device("pull", "/sdcard/Android/data/"+package+"/files/"+name, Path(temp)/name)
        finally:
            removed = subprocess.run([str(adb), "-s", args.serial, "uninstall", package],
                                     capture_output=True, text=True, timeout=45)
            installed = device("shell", "pm", "list", "packages", package).splitlines()
            if "package:"+package in installed:
                raise RuntimeError("Temporary consumer uninstall failed: "+removed.stdout)
        if args.kind == "support":
            support_checks.verify(ROOT, Path(temp), report, env)
        metrics = {"agp":args.agp, "compileSdk":35, "kind":args.kind, "runtimeApi":device("shell","getprop","ro.build.version.sdk"),
                   "aarBytes":aar.stat().st_size, "aarSha256":hashlib.sha256(aar.read_bytes()).hexdigest(),
                   "apkBytes":apk.stat().st_size}
        (report/"result.json").write_text(json.dumps(metrics, indent=2)+"\n",encoding="utf-8")
        print(result, metrics, flush=True)


if __name__ == "__main__":
    main()
