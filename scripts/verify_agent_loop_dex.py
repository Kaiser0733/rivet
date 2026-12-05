#!/usr/bin/env python3
"""Check the register footprint of AgentLoop and its generated classes in DEX."""

import argparse
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


AGENT_LOOP = "Lcom/kaiser/rivet/agent/AgentLoop"
MAX_REGISTERS = 256  # The highest register index must fit in one byte.


def read_methods(dexdump, dex_path):
    with subprocess.Popen([dexdump, str(dex_path)], stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace") as process:
        descriptor = ""
        method = ""
        for line in process.stdout:
            label, _, value = line.strip().partition(":")
            label = label.rstrip()
            if label == "Class descriptor":
                descriptor = value.strip().strip("'")
            if descriptor != AGENT_LOOP + ";" and not descriptor.startswith(AGENT_LOOP + "$"):
                continue
            if label == "name":
                method = value.strip().strip("'")
            elif label == "registers":
                yield descriptor.removeprefix("L").removesuffix(";"), method, int(value)
        if process.wait():
            raise ValueError(f"dexdump failed for {dex_path.name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("artifact", type=Path, help="A DEX file or an APK containing AgentLoop")
    parser.add_argument("--dexdump", default="dexdump", help="Android SDK dexdump executable")
    args = parser.parse_args()

    try:
        if args.artifact.suffix == ".dex":
            methods = list(read_methods(args.dexdump, args.artifact))
        else:
            with tempfile.TemporaryDirectory() as directory, zipfile.ZipFile(args.artifact) as apk:
                methods = [
                    method
                    for name in apk.namelist() if re.fullmatch(r"classes(?:\d+)?\.dex", name)
                    for method in read_methods(args.dexdump, Path(apk.extract(name, directory)))
                ]
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"{error}\n")

    entry = next((count for cls, name, count in methods if cls == AGENT_LOOP[1:] and name == "run"), None)
    if entry is None:
        parser.exit(1, "AgentLoop.run was not found in the DEX.\n")
    cls, method, peak = max(methods, key=lambda item: item[2])
    print(f"AgentLoop.run: {entry} registers. Peak: {cls.rsplit('/', 1)[-1]}.{method} at {peak} registers.")
    if peak > MAX_REGISTERS:
        parser.exit(1, f"AgentLoop exceeds the {MAX_REGISTERS}-register limit.\n")


if __name__ == "__main__":
    main()
