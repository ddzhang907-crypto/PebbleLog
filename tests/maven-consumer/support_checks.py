"""Offline customer handoff checks. Only public keys enter the Android fixture."""
import hashlib
import json
import os
import subprocess
from zipfile import ZipFile


def cli(root, env, args, success=True):
    program = root / "tools/support-cli/build/install/support-cli/bin" / ("support-cli.bat" if os.name == "nt" else "support-cli")
    result = subprocess.run([str(program), *map(str, args)], env=env, capture_output=True, timeout=60)
    if (result.returncode == 0) != success:
        raise RuntimeError(result.stderr.decode(errors="replace") or "Unexpected desktop result")


def keys(root, host, temp, env):
    assets = host / "src/main/assets"
    assets.mkdir(parents=True, exist_ok=True)
    for name in ("current", "next"):
        cli(root, env, ["keygen", assets/(name+".public"), temp/(name+".private")])


def verify(root, temp, report, env):
    primary, secondary = temp/"current.private", temp/"next.private"
    source, rotated = temp/"current.pbse", temp/"next.pbse"
    sealed = source.read_bytes()
    assert sealed[:5] == b"PBSE\x01" and len(sealed) > 2*1024*1024
    assert b"case-73/" not in sealed and b"coverage.json" not in sealed
    output = temp/"verified.zip"
    cli(root, env, ["decrypt", primary, source, output])
    with ZipFile(output) as success:
        manifest = json.loads(success.read("coverage.json"))
        rows = [json.loads(line) for line in success.read("logs.jsonl").splitlines()]
        assert manifest["status"] == "COMPLETE" and manifest["records"] == len(rows) == 74
        assert [r["message"].split("/",1)[0] for r in rows] == ["case-"+str(i) for i in range(74)]
    digest = hashlib.sha256(output.read_bytes()).digest()
    cli(root, env, ["decrypt", primary, source, output], False)
    assert hashlib.sha256(output.read_bytes()).digest() == digest
    output.unlink()
    cli(root, env, ["decrypt", secondary, rotated, output])
    with ZipFile(output) as changed:
        assert json.loads(changed.read("coverage.json"))["records"] == 0
    output.unlink()
    for key, file in ((secondary, source), (primary, rotated)):
        cli(root, env, ["decrypt", key, file, output], False)
        assert not output.exists()

    stream = 39 + int.from_bytes(sealed[37:39], "big")
    split = 1024*1024
    def flip(pos):
        value = bytearray(sealed)
        value[pos] ^= 1
        return value
    swapped = sealed[:stream]+sealed[stream+split:stream+2*split]+sealed[stream:stream+split]+sealed[stream+2*split:]
    mutations = {"header":flip(4), "recipient":flip(6), "wrapped":flip(44), "body":flip(stream+64),
                 "truncated":sealed[:-1], "segmentBoundary":sealed[:stream+split], "trailing":sealed+b"x", "reordered":swapped}
    for data in mutations.values():
        damaged = temp/"altered.pbse"
        damaged.write_bytes(data)
        cli(root, env, ["decrypt", primary, damaged, output], False)
        assert not output.exists()
    result = {"uninstalledBeforeDecrypt":True,"records":74,"encryptedBytes":len(sealed),"rotated":True,
              "wrongKeyRejected":True,"rejectedMutations":list(mutations),"ciphertextSha256":hashlib.sha256(sealed).hexdigest()}
    (report/"handoff.json").write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
