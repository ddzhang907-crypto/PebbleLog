"""Run instrumented SDK regressions and bounded parser property tests on named Android emulators."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[2]
TARGETS = ("format_test","format_robustness","writer_queue_test","policy_test","segment_store_test",
           "rotation_test","recovery_test","storage_budget_test")


def execute(args, log=None, timeout=300):
    p = subprocess.run([str(a) for a in args],cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                       timeout=timeout,encoding="utf-8",errors="replace")
    if log:
        log.write_text(p.stdout,encoding="utf-8")
    if p.returncode:
        raise RuntimeError(p.stdout[-2500:])
    return p.stdout


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--serial",action="append",required=True)
    args = ap.parse_args()
    assert all(re.fullmatch(r"emulator-\d+",x) for x in args.serial)
    run_id = uuid.uuid4().hex[:12]
    report = ROOT/"artifacts/test-runs"/("sanitize-"+run_id)
    report.mkdir(parents=True)
    print("Evidence",report,flush=True)
    sdk = Path(os.environ["ANDROID_HOME"])
    ndk = sdk/"ndk/29.0.14206865"
    suffix = ".exe" if os.name=="nt" else ""
    cmake = sdk/"cmake/3.22.1/bin"/("cmake"+suffix)
    adb = sdk/"platform-tools"/("adb"+suffix)
    results = []
    for serial in args.serial:
        def device(*cmd,**kw): return execute([adb,"-s",serial,*cmd],**kw)
        assert device("shell","getprop","ro.kernel.qemu").strip()=="1"
        abi = device("shell","getprop","ro.product.cpu.abi").strip()
        arch = {"x86_64":"x86_64","arm64-v8a":"aarch64","armeabi-v7a":"arm"}[abi]
        build = ROOT/"artifacts/native-build"/("sanitize-"+abi)
        execute([cmake,"-S",ROOT/"tests/native","-B",build,"-G","Ninja","-DPEBBLELOG_SANITIZERS=ON",
                 "-DCMAKE_BUILD_TYPE=RelWithDebInfo","-DCMAKE_MAKE_PROGRAM="+str(cmake.with_name("ninja"+suffix)),
                 "-DCMAKE_TOOLCHAIN_FILE="+str(ndk/"build/cmake/android.toolchain.cmake"),"-DANDROID_STL=c++_static",
                 "-DANDROID_ABI="+abi,"-DANDROID_PLATFORM=android-23"],report/(abi+"-configure.log"))
        execute([cmake,"--build",build,"--parallel","4","--target",*TARGETS],report/(abi+"-build.log"))
        remote="/data/local/tmp/pebblelog-sanitize-"+run_id
        runtime=next((ndk/"toolchains/llvm/prebuilt").glob("*/lib/clang/*/lib/linux/libclang_rt.asan-"+arch+"-android.so"))
        assets=[runtime,ROOT/"tests/fixtures/v1.pblog",*(build/t for t in TARGETS)]
        device("shell","mkdir",remote)
        try:
            for item in assets:
                device("push",item,remote+"/"+item.name)
            for target in TARGETS:
                path=remote+"/"+target
                device("shell","chmod","700",path)
                params=[remote+"/v1.pblog"] if target in ("format_test","format_robustness") else []
                text= device("shell","env","LD_LIBRARY_PATH="+remote,"ASAN_OPTIONS=halt_on_error=1",
                             "UBSAN_OPTIONS=halt_on_error=1",path,*params,log=report/(serial+"-"+target+".log"))
                if not re.search(r"^PASS\b",text,re.M) or "runtime error:" in text or "ERROR: AddressSanitizer" in text:
                    raise RuntimeError(text[-1500:])
                results.append({"serial":serial,"abi":abi,"target":target,"sha256":hashlib.sha256((build/target).read_bytes()).hexdigest()})
                print(serial,target,"PASS",flush=True)
        finally:
            for item in assets:
                device("shell","rm","-f",remote+"/"+item.name)
            device("shell","rmdir",remote)
    (report/"results.json").write_text(json.dumps(results,indent=2)+"\n",encoding="utf-8")


if __name__=="__main__":
    main()
