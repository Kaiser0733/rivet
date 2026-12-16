"""Run only in the detached, pinned staging checkout, before and after both builds."""
from pathlib import Path
import re
import subprocess
import sys


EMPTY = b'<resources>\n    <string name="test_build_id" translatable="false"></string>\n</resources>\n'
PATHS = (Path("app/src/main/res/values/build_id.xml"),
         Path("rivet-browser/app/src/main/res/values/build_id.xml"))


def label_pair(root, operation, tip):
    if operation not in ("apply", "restore") or not re.fullmatch("[0-9a-f]{40}", tip):
        raise ValueError("Expected apply or restore and the full verified commit ID.")
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip() != tip:
        raise ValueError("Staging source does not match the pinned commit.")
    label = f"H test · {tip[:12]}"
    populated = EMPTY.replace(b"></string>", b">" + label.encode() + b"</string>")
    before, after = (EMPTY, populated) if operation == "apply" else (populated, EMPTY)
    files = [root / path for path in PATHS]
    for path in files:
        if path.resolve(strict=True) != path or not path.is_file() or path.read_bytes() != before:
            raise ValueError("Missing or unexpected test ID resource.")
    for path in files:
        path.write_bytes(after)
        if path.read_bytes() != after:
            raise ValueError("Test ID write did not verify.")
    return label


if __name__ == "__main__":
    print(label_pair(Path.cwd().resolve(), *sys.argv[1:]))
