#!/usr/bin/env python3
"""Verify candidate binaries without running target code or building an APK."""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import re
import subprocess
import zlib

BINARIES = {
    "gh": "librivet_gh.so",
    "rivet-curl": "librivet_curl.so",
    "jq": "librivet_jq.so",
    "ssh": "librivet_ssh.so",
    "scp": "librivet_scp.so",
    "ssh-keygen": "librivet_ssh_keygen.so",
    "rg": "librivet_rg.so",
    "zip": "librivet_zip.so",
    "unzip": "librivet_unzip.so",
    "tar": "librivet_tar.so",
}
ANDROID_SYSTEM_LIBS = frozenset(("libc.so", "libdl.so", "libm.so", "libz.so", "liblog.so", "libandroid.so"))


def inspect(binary, output=None):
    if binary.is_symlink() or not binary.is_file() or not os.access(binary, os.X_OK):
        raise ValueError(f"Missing/non-executable native entry: {binary.name}")
    if output is None:
        output = subprocess.check_output(
            ["readelf", "-W", "-h", "-l", "-d", str(binary)], text=True,
            env=dict(os.environ, LC_ALL="C"),
        )
    if not re.search(r"^\s*Type:\s+DYN\b", output, re.M):
        raise ValueError(f"Not Android PIE: {binary.name}")
    if not re.search(r"^\s*Machine:\s+AArch64\b", output, re.M):
        raise ValueError(f"Not arm64: {binary.name}")
    if re.findall(r"\[Requesting program interpreter: (.+)]", output) != ["/system/bin/linker64"]:
        raise ValueError(f"Not a Bionic executable: {binary.name}")
    loads = [line.split() for line in output.splitlines() if line.lstrip().startswith("LOAD ")]
    if not loads or not any("E" in load[6:-1] for load in loads):
        raise ValueError(f"No executable LOAD: {binary.name}")
    if any(int(load[-1], 16) < 16_384 or (int(load[1], 16) - int(load[2], 16)) % 16_384
           for load in loads):
        raise ValueError(f"Not 16 KiB aligned: {binary.name}")
    if re.search(r"\((?:RUNPATH|RPATH)\)", output):
        raise ValueError(f"Unexpected runtime search path: {binary.name}")
    dependencies = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)]", output))
    if not dependencies or not dependencies <= ANDROID_SYSTEM_LIBS:
        raise ValueError(f"Non-system shared dependency in {binary.name}: {sorted(dependencies)}")
    contents = binary.read_bytes()
    if b"/data/data/com.termux/" in contents or b"/data/user/0/com.termux/" in contents:
        raise ValueError(f"Hardcoded Termux install prefix: {binary.name}")
    stream = zlib.compressobj(level=6, wbits=-zlib.MAX_WBITS)
    raw_deflated = len(stream.compress(contents)) + len(stream.flush())
    return len(contents), raw_deflated, sha256(contents).hexdigest()


def verify_directory(native, report, baseline=None):
    found = {entry.name for entry in native.iterdir()}
    if found != set(BINARIES.values()):
        raise ValueError(f"Unexpected native inventory: {sorted(found ^ set(BINARIES.values()))}")
    rows = ["command\tfile\tinstalled_bytes\tdeflate_estimate_bytes\tinstalled_delta\tdeflate_delta\n"]
    sums = []
    for command, filename in BINARIES.items():
        installed, deflated, digest = inspect(native / filename)
        previous = baseline / filename if baseline else None
        old_size, old_deflated = inspect(previous)[:2] if previous and previous.is_file() else (0, 0)
        rows.append(f"{command}\t{filename}\t{installed}\t{deflated}\t"
                    f"{installed - old_size}\t{deflated - old_deflated}\n")
        sums.append(f"{digest}  native/{filename}\n")
    (report / "SIZES.tsv").write_text("".join(rows))
    (report / "SHA256SUMS").write_text("".join(sums))
    print("".join(rows), end="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("native", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--baseline", type=Path)
    args = parser.parse_args()
    verify_directory(args.native, args.report, args.baseline)
