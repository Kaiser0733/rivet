"""Run only in the detached, pinned staging checkout, before and after both builds."""
from pathlib import Path
import re
import subprocess
import sys


EMPTY = b'<resources>\n    <string name="test_build_id" translatable="false"></string>\n</resources>\n'
PATHS = (Path("app/src/main/res/values/build_id.xml"),
         Path("rivet-browser/app/src/main/res/values/build_id.xml"))


APP_VERSIONS = {"com.kaiser.rivet": "rivet", "com.kaiser.rivet.browser": "browser"}
TEST_CODE = 46


def test_version_names(tip):
    if not re.fullmatch("[0-9a-f]{40}", tip):
        raise ValueError("Expected the full verified source commit.")
    return {package: f"2.2.0-h.{tip[:12]}-{role}" for package, role in APP_VERSIONS.items()}


def require_source(root, tip):
    test_version_names(tip)
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip() != tip:
        raise ValueError("Staging source does not match the pinned commit.")


def owner_manifest_gradle(root, tip):
    require_source(root, tip)
    names = ", ".join(f"'{package}': '{name}'" for package, name in test_version_names(tip).items())
    return f"""gradle.beforeProject {{ project ->
    project.pluginManager.withPlugin('com.android.application') {{
        def versions = [{names}]
        def components = project.extensions.getByName('androidComponents')
        components.onVariants(components.selector().withBuildType('release')) {{ variant ->
            def name = versions[variant.applicationId.get()]
            if (name == null || variant.outputs.size() != 1) {{
                throw new GradleException('Expected one reviewed owner-test output')
            }}
            variant.outputs.each {{ output ->
                output.versionCode.set({TEST_CODE})
                output.versionName.set(name)
            }}
        }}
    }}
}}
"""


def verify_test_badging(info, package, tip):
    name = test_version_names(tip).get(package)
    rows = re.findall(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", info, re.M)
    if name is None or rows != [(package, str(TEST_CODE), name)]:
        raise ValueError("Wrong package, build code or exact H test version.")


def label_pair(root, operation, tip):
    if operation not in ("apply", "restore"):
        raise ValueError("Expected apply or restore.")
    require_source(root, tip)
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
    operation, tip = sys.argv[1:]
    root = Path.cwd().resolve()
    if operation == "manifest-gradle":
        print(owner_manifest_gradle(root, tip), end="")
    else:
        print(label_pair(root, operation, tip))
