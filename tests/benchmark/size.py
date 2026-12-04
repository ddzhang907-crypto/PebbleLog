"""Measure signed R8 APK deltas for a minimal Java caller, without a device or comparison SDKs."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import uuid
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
ABIS = ("arm64-v8a","armeabi-v7a","x86_64")


def main():
    report=ROOT/"artifacts/test-runs"/("size-"+uuid.uuid4().hex[:12])
    report.mkdir(parents=True)
    print("Evidence",report,flush=True)
    wrapper=ROOT/("gradlew.bat" if os.name=="nt" else "gradlew")
    apk=ROOT/"tests/benchmark/build/outputs/apk/release/benchmark-release.apk"
    rows={}
    for abi in ("universal",*ABIS):
        sizes={}
        for mode in ("plain","sdk"):
            cmd=[wrapper,"--offline","-PpebblelogBenchmark","-PbenchMode="+mode,":benchmark:assembleRelease"]
            if abi!="universal":
                cmd.append("-PpebblelogSizeAbi="+abi)
            with (report/(abi+"-"+mode+".log")).open("wb") as log:
                subprocess.run(cmd,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,check=True,timeout=360)
            with ZipFile(apk) as archive:
                libs={p.filename.split("/")[1]:p.file_size for p in archive.infolist() if p.filename.endswith("/libpebblelog.so")}
                assert set(libs)==(set() if mode=="plain" else (set(ABIS) if abi=="universal" else {abi}))
            sizes[mode]={"apkBytes":apk.stat().st_size,"apkSha256":hashlib.sha256(apk.read_bytes()).hexdigest(),"nativeBytes":libs}
        sizes["deltaBytes"]=sizes["sdk"]["apkBytes"]-sizes["plain"]["apkBytes"]
        rows[abi]=sizes
        print(abi,sizes["deltaBytes"],flush=True)
    (report/"size.json").write_text(json.dumps(rows,indent=2)+"\n",encoding="utf-8")


if __name__=="__main__":
    main()
