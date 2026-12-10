#!/usr/bin/env python3
"""Compare the packaged Gecko runtime and assets with the pinned Mozilla AAR."""
import argparse
import hashlib
import os
from pathlib import Path
from zipfile import ZipFile

VERSION = "162.0.20261204170453"
AAR_SHA256 = "5ce783e36c790be586759716aa1813050b786710875a880bc2d3e0af4a18ee91"


def digest(handle):
    h = hashlib.sha256()
    for block in iter(lambda: handle.read(1 << 20), b""):
        h.update(block)
    return h.hexdigest()


def cached_aar():
    home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    base = home / "caches/modules-2/files-2.1/org.mozilla.geckoview/geckoview" / VERSION
    return next(base.glob(f"*/geckoview-{VERSION}.aar"), None)


def verify(apk, aar):
    with aar.open("rb") as f:
        if digest(f) != AAR_SHA256:
            raise ValueError("The input AAR is not the pinned stock release.")
    with ZipFile(aar) as upstream, ZipFile(apk) as built:
        abis = {n.split("/")[1] for n in built.namelist() if n.startswith("lib/") and n.endswith("/libxul.so")}
        if len(abis) != 1:
            raise ValueError("Expected exactly one Gecko ABI in this phone APK.")
        abi = abis.pop()
        entries = {}
        for name in upstream.namelist():
            if name.endswith("/"):
                continue
            if name.startswith("assets/"):
                entries[name] = name
            elif name.startswith(f"jni/{abi}/"):
                entries[name] = "lib/" + name[4:]
        if "assets/omni.ja" not in entries or f"jni/{abi}/libxul.so" not in entries:
            raise ValueError("The stock engine or browser resources are missing.")
        for src, dst in entries.items():
            with upstream.open(src) as a, built.open(dst) as b:
                if digest(a) != digest(b):
                    raise ValueError(f"Changed upstream file in APK: {dst}")
    print(f"Stock GeckoView {VERSION}; {len(entries)} assets/native files match for {abi}.")
    with apk.open("rb") as f:
        print(f"APK SHA-256: {digest(f)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aar", type=Path, default=cached_aar())
    args = parser.parse_args()
    if args.aar is None:
        parser.error("No matching Gradle cache entry; give the path to the stock AAR with --aar.")
    try:
        verify(args.apk, args.aar)
    except (KeyError, ValueError, OSError) as e:
        parser.exit(1, f"Verification failed: {e}\n")
