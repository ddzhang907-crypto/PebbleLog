"""Compare a desktop CLI, Android export and crash recovery using identical synthetic files."""
import argparse
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "dev.pebblelog.sample"


def crc32c(data):
    value = 0xFFFFFFFF
    for byte in data:
        value ^= byte
        for _ in range(8):
            value = (value >> 1) ^ (0x82F63B78 if value & 1 else 0)
    return value ^ 0xFFFFFFFF


def corpus(out):
    golden = (ROOT / "tests/fixtures/v1.pblog").read_bytes()
    process = PACKAGE.encode()
    header = bytearray(golden[:64] + process)
    struct.pack_into("<H", header, 6, len(header) + 4)
    struct.pack_into("<H", header, 60, len(process))
    header += struct.pack("<I", crc32c(header))
    normal = header + golden[75:]
    first_end = len(header) + 165
    frame = bytearray(golden[240:280])
    record = bytearray(golden[280:337])
    message = b"x" * (128 * 1024)
    struct.pack_into("<I", record, 4, len(record) + len(message))
    struct.pack_into("<I", record, 44, len(message))
    record += message
    struct.pack_into("<II", frame, 28, len(record), len(record))
    large = normal[:first_end] + frame + record + struct.pack("<I", crc32c(frame + record)) + b"CMIT"
    unknown = normal.copy()
    unknown[4] = 99
    checksum = normal.copy()
    checksum[-9] ^= 1
    files = {"normal": (normal, "complete", len(normal), 3),
             "large": (large, "complete", len(large), 3),
             "unknown": (unknown, "unknown_version", 0, 0),
             "truncated": (normal[:-1], "truncated", first_end, 2),
             "checksum": (checksum, "bad_checksum", first_end, 2)}
    for name, (data, _, _, _) in files.items():
        (out / (name + ".bin")).write_bytes(data)
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cli", type=Path, required=True)
    parser.add_argument("--serial", action="append", required=True)
    args = parser.parse_args()
    cli = args.cli.resolve(strict=True)
    run = "pb-corpus-" + uuid.uuid4().hex[:12]
    out = ROOT / "artifacts/test-runs" / run
    out.mkdir(parents=True)
    print("Evidence", out, flush=True)
    files = corpus(out)
    expected = {}
    for name, (data, reason, verified, count) in files.items():
        for mode in ("jsonl", "text", "check"):
            result = subprocess.run([cli, "--" + mode, out / (name + ".bin")], capture_output=True)
            assert result.returncode == (0 if reason == "complete" else 2), result.stderr
            diagnostic = result.stderr.decode().strip()
            assert f"diagnostic={reason} " in diagnostic and f"verified={verified} size={len(data)} records={count}" in diagnostic, diagnostic
            (out / f"{name}.desktop-{mode}").write_bytes(result.stdout)
            if mode == "check":
                assert not result.stdout
            elif mode == "jsonl":
                rows = list(map(json.loads, result.stdout.splitlines()))
                assert len(rows) == count and [r["sequence"] for r in rows] == list(range(1, count + 1))
                expected[name] = rows
        (out / (name + ".desktop-report")).write_text(diagnostic, encoding="utf-8")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    for serial in args.serial:
        if not re.fullmatch(r"[a-zA-Z0-9_.:-]+", serial):
            raise ValueError("Invalid device serial")
        def device(*arguments):
            result = subprocess.run([adb, "-s", serial, *arguments], capture_output=True)
            if result.returncode:
                raise RuntimeError((result.stdout + result.stderr).decode(errors="replace"))
            return result.stdout
        device("install", "-r", "-t", ROOT / "pebblelog-sample/build/outputs/apk/debug/pebblelog-sample-debug.apk")
        remote = "/data/local/tmp/" + run
        private = "files/" + run
        device("shell", "mkdir", remote)
        device("shell", "run-as", PACKAGE, "mkdir", "-p", private)
        for name in files:
            filename = name + ".bin"
            device("push", out / filename, remote + "/" + filename)
            device("shell", f"run-as {PACKAGE} sh -c 'cat > {private}/{filename}' < {remote}/{filename}")
        result = device("shell", "am", "instrument", "-w", "-e", "run", run,
                        "dev.pebblelog.sample/.CorpusRunner")
        folder = out / serial.replace(":", "_")
        folder.mkdir()
        (folder / "instrumentation.txt").write_bytes(result)
        assert b"corpus=PASS" in result and b"INSTRUMENTATION_CODE: -1" in result, result
        for name, (data, reason, verified, count) in files.items():
            for ext in ("jsonl", "txt", "report"):
                content = device("exec-out", "run-as", PACKAGE, "cat", f"{private}/{name}.{ext}")
                (folder / f"{name}.{ext}").write_bytes(content)
                if ext == "jsonl":
                    assert list(map(json.loads, content.splitlines())) == expected[name]
                elif ext == "txt":
                    assert content == (out / (name + ".desktop-text")).read_bytes()
                else:
                    assert f"diagnostic={reason} verified={verified} size={len(data)} records={count}" in content.decode()
            device("shell", "rm", remote + "/" + name + ".bin")
            for suffix in ("bin", "jsonl", "txt", "report"):
                device("shell", "run-as", PACKAGE, "rm", f"{private}/{name}.{suffix}")
        for suffix in ("pblog", "jsonl"):
            name = "device-compressed." + suffix
            (folder / name).write_bytes(device("exec-out", "run-as", PACKAGE, "cat", f"{private}/{name}"))
            device("shell", "run-as", PACKAGE, "rm", f"{private}/{name}")
        encoded = subprocess.run([cli, "--jsonl", folder / "device-compressed.pblog"], capture_output=True, check=True)
        rows = list(map(json.loads, encoded.stdout.splitlines()))
        assert b"version=2" in encoded.stderr and rows == list(map(json.loads, (folder / "device-compressed.jsonl").read_bytes().splitlines()))
        assert len(rows) == 2 and rows[0]["message"] == "日志🪨" * 12000 and rows[1]["message"] == "after"
        device("shell", "rmdir", remote)
        device("shell", "run-as", PACKAGE, "rmdir", private)
        print(serial, "PASS five v1 cases and a device-produced v2 segment on CLI/export/recovery", flush=True)


if __name__ == "__main__":
    main()
