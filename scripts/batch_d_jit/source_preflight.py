"""Inventory D's inherited distribution inputs. No build, signing or network."""
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
BASE = "fdffb6b96d6524fda8e231925765ac0dbea1f86a"
LIBS = "toolchain/src/main/jniLibs/arm64-v8a/"
ASSETS = "toolchain/src/main/assets/"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def data(path):
    return git("show", "HEAD:" + path)


def digest(blob):
    return hashlib.sha256(blob).hexdigest()


def git_binary(name):
    binary = data(LIBS + name)
    dynamic = subprocess.check_output(["readelf", "-dW", ROOT / LIBS / name], text=True)
    if binary != (ROOT / LIBS / name).read_bytes():
        raise SystemExit("Modified Git binary: " + name)
    return {
        "sha256": digest(binary),
        "versionsPresent": [version for version in ("2.56.0", "OpenSSL 3.3.2") if version.encode() in binary],
        "needed": sorted(re.findall(r"Shared library: \[(.*?)\]", dynamic)),
    }


def pip_inventory():
    with ZipFile(BytesIO(data(ASSETS + "python-stdlib.zip"))) as stdlib:
        wheel = stdlib.read("lib/python3.12/ensurepip/_bundled/pip-24.0-py3-none-any.whl")
    with ZipFile(BytesIO(wheel)) as pip:
        vendor = pip.read("pip/_vendor/vendor.txt").decode()
        return {
            "wheelSha256": digest(wheel),
            "vendors": re.findall(r"([\w-]+==[\w.]+)", vendor),
            "licenseFilenames": [name for name in pip.namelist() if re.search(r"(?:license|lgpl|copying)", name, re.I)],
            "chardetLesserHeader": b"GNU Lesser" in pip.read("pip/_vendor/chardet/__init__.py"),
            "certifiSha256": digest(pip.read("pip/_vendor/certifi/cacert.pem")),
            "externalPemSha256": digest(data(ASSETS + "ca-certificates.pem")),
        }


def inventory():
    files = git("ls-tree", "-r", "--name-only", "HEAD").decode().splitlines()
    patterns = ["*.so", "*.a", "*.aar", "*.jar", "*.zip", "*.pem", "*.gradle*", "*.toml",
                "gradle/", "toolchain/", "terminal-emulator/", "licenses/", "LICENSE",
                "THIRD_PARTY_NOTICES.md", "scripts/bundle_toolchain_sources.sh", ".github/workflows/"]
    changed = git("diff", "--name-only", BASE, "HEAD", "--", *patterns).decode().splitlines()
    workflow = data(".github/workflows/release.yml").decode()
    packaging = data("scripts/bundle_toolchain_sources.sh").decode()
    source = data("toolchain/source-archives.txt").decode().splitlines()
    return {
        "sourceOnly": True,
        "parent": BASE,
        "nativeCount": sum(name.startswith(LIBS) for name in files),
        "reviewedPathsChanged": changed,
        "git": {name: git_binary(name) for name in ("libgit.so", "libgit-remote-https.so")},
        "pip": pip_inventory(),
        "noticeSha256": {name: digest(data(name)) for name in
                         ("LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/GPL-2.0.txt", "licenses/PSF.txt")},
        "sourceArchiveNames": [line.split()[0] for line in source if line.strip()],
        "archiveListHasHashes": bool(source) and all(re.search(r"\b[0-9a-f]{64}\b", line) for line in source),
        "releaseArtifactBeforeBundle": workflow.index("Upload signed release APK") <
                                      workflow.index("bash scripts/bundle_toolchain_sources.sh"),
        "tagGatesSourceBundle": "if: inputs.release_tag != ''" in workflow[
            workflow.index("Bundle the corresponding toolchain source"):workflow.index("bash scripts/bundle_toolchain_sources.sh")],
        "launcherInSourceRecipe": "toolchain/fetch/" in packaging,
        "reviewRequired": [
            "Resolve Git and static TLS linkage before distribution.",
            "Tie each binary to verified matching source, build/install inputs, and notices on every channel.",
            "Review vendored Python packages, CA files, emulator edits and native notices.",
            "Separately verify the actual artifact, production signer, upgrade code and permissions.",
        ],
    }


if __name__ == "__main__":
    print(json.dumps(inventory(), indent=2))
