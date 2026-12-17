#!/usr/bin/env python3
"""Collect upstream notice texts for the exact dependencies selected by the build."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys

NOTICE = re.compile(r"^(license|licence|copying|copyright|notice|unlicense)(?:[._-].*)?$", re.I)


def selected_go(path):
    text = path.read_text()
    decoder = json.JSONDecoder()
    entries = {}
    while text := text.lstrip():
        package, end = decoder.raw_decode(text)
        text = text[end:]
        module = package.get("Module", {})
        if module.get("Main") or not module.get("Path"):
            continue
        resolved = module.get("Replace") or module
        if not resolved.get("Version") or not resolved.get("Dir"):
            raise ValueError(f"No pinned source for {module['Path']}")
        entries[(resolved["Path"], resolved["Version"])] = Path(resolved["Dir"])
    return entries


def selected_cargo(path):
    metadata = json.loads(path.read_text())
    selected = {node["id"] for node in metadata["resolve"]["nodes"]}
    return {
        (package["name"], package["version"]): Path(package["manifest_path"]).parent
        for package in metadata["packages"]
        if package["id"] in selected and package["source"] is not None
    }


def collect(selections, output):
    output.mkdir(parents=True, exist_ok=False)
    rows = []
    for (name, version), module in sorted(selections.items()):
        visible = re.sub(r"[^a-zA-Z0-9._-]", "_", name)
        digest = hashlib.sha256(f"{name}@{version}".encode()).hexdigest()[:12]
        dest = output / f"{visible}-{version}-{digest}"
        dest.mkdir()
        files = sorted(p for p in module.iterdir() if p.is_file() and NOTICE.fullmatch(p.name))
        # Do not silently redistribute a crate/module without a captured notice.
        # If upstream keeps legal terms under another filename, add and review
        # that exact notice before treating the toolchain artifact as shippable.
        if not files:
            raise ValueError(f"Missing upstream notice for {name}@{version}")
        for p in files:
            shutil.copyfile(p, dest / p.name)
        rows.append(f"{name}\t{version}\t{dest.name}\n")
    (output / "DEPENDENCIES.tsv").write_text("".join(rows))


if __name__ == "__main__":
    kind, input_file, output = sys.argv[1:]
    source = {"go": selected_go, "cargo": selected_cargo}[kind]
    collect(source(Path(input_file)), Path(output))
