"""Host checks for the preinstalled Python packages and Android lxml libraries."""
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "toolchain/src/main/assets"
NATIVE = ROOT / "toolchain/src/main/jniLibs/arm64-v8a"
ZIP = ASSETS / "python-packages.zip"
TOOLCHAIN = ROOT / "app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt"


class PythonPackagesTest(unittest.TestCase):
    def test_zip_is_deterministic_and_has_no_native_libraries(self):
        with zipfile.ZipFile(ZIP) as archive:
            self.assertIsNone(archive.testzip())
            names = archive.namelist()
            info = archive.infolist()
            self.assertEqual(len(names), len(set(names)))
            self.assertEqual(names, sorted(names))
            for entry in info:
                self.assertTrue(entry.filename.startswith("lib/python3.12/site-packages/"), entry.filename)
                self.assertEqual((1980, 1, 1, 0, 0, 0), entry.date_time)
                self.assertFalse(entry.filename.endswith(".so"), entry.filename)
                self.assertNotIn("..", Path(entry.filename).parts)
            for module in ("pypdf", "requests", "bs4", "markdown", "lxml", "urllib3",
                           "charset_normalizer", "idna", "certifi", "soupsieve"):
                self.assertIn(f"lib/python3.12/site-packages/{module}/__init__.py", names, module)

    def test_bundled_pure_packages_import_and_work_without_site(self):
        with tempfile.TemporaryDirectory() as tmp:
            with zipfile.ZipFile(ZIP) as archive:
                archive.extractall(tmp)
            site = str(Path(tmp) / "lib/python3.12/site-packages")
            body = """
import io
import sys
sys.path.insert(0, sys.argv[1])
import pypdf
import requests
import bs4
import markdown
import soupsieve
import urllib3
import charset_normalizer
import idna
import certifi
import typing_extensions

assert pypdf.__version__ == "7.4.2", pypdf.__version__
writer = pypdf.PdfWriter()
writer.add_blank_page(width=72, height=72)
data = io.BytesIO()
writer.write(data)
reader = pypdf.PdfReader(io.BytesIO(data.getvalue()))
assert len(reader.pages) == 1
assert requests.__version__ == "2.34.2", requests.__version__
assert requests.Request("GET", "https://example.invalid/").prepare().url == "https://example.invalid/"
soup = bs4.BeautifulSoup("<p>Hello <b>world</b></p>", "html.parser")
assert soup.get_text() == "Hello world"
assert markdown.markdown("# Title").strip() == "<h1>Title</h1>"
assert soupsieve.match("p", soup.p)
assert urllib3.__version__ and charset_normalizer.__version__ and idna.__version__
assert certifi.where()
assert typing_extensions.__file__
print("packages ok")
"""
            result = subprocess.run([sys.executable, "-S", "-c", body, site],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn("packages ok", result.stdout)

    def test_android_lxml_native_libraries_are_arm64_with_origin_rpath(self):
        toolchain = TOOLCHAIN.read_text()
        links = dict(re.findall(
            r'"lib/python3\.12/site-packages/lxml/([^"]+\.so)" to "([^"]+\.so)"', toolchain))
        expected_links = {
            "etree.so": "libpyext_lxml_etree.so",
            "objectify.so": "libpyext_lxml_objectify.so",
            "sax.so": "libpyext_lxml_sax.so",
            "html/diff.so": "libpyext_lxml_html_diff.so",
            "_elementpath.so": "libpyext_lxml__elementpath.so",
            "builder.so": "libpyext_lxml_builder.so",
        }
        self.assertEqual(expected_links, links)
        native_lxml = {path.name for path in NATIVE.glob("libpyext_lxml_*.so")}
        self.assertEqual(set(links.values()), native_lxml)
        for name in ("libxml2.so", "libxslt.so", "libexslt.so"):
            self.assertTrue((NATIVE / name).is_file(), name)
        for path in sorted(NATIVE.glob("libpyext_lxml_*.so")) + [
            NATIVE / "libxml2.so", NATIVE / "libxslt.so", NATIVE / "libexslt.so",
        ]:
            header = path.read_bytes()[:20]
            self.assertEqual(b"\x7fELF", header[:4], path.name)
            self.assertEqual(183, int.from_bytes(header[18:20], "little"), path.name)
        readelf = shutil.which("readelf")
        if not readelf:
            self.skipTest("readelf is unavailable")
        for path in sorted(NATIVE.glob("libpyext_lxml_*.so")) + [
            NATIVE / "libxslt.so", NATIVE / "libexslt.so",
        ]:
            dynamic = subprocess.check_output([readelf, "-d", str(path)], text=True)
            self.assertIn("RUNPATH", dynamic, path.name)
            self.assertIn("$ORIGIN", dynamic, path.name)
        etree = subprocess.check_output([readelf, "-d", str(NATIVE / "libpyext_lxml_etree.so")], text=True)
        for needed in ("libxslt.so", "libexslt.so", "libxml2.so", "libpython3.12.so"):
            self.assertIn(f"[{needed}]", etree, needed)

    def test_lock_file_pins_every_bundled_source(self):
        lock = (ROOT / "toolchain/python-packages.lock").read_text()
        for name in ("pypdf", "requests", "charset-normalizer", "idna", "urllib3", "certifi",
                     "beautifulsoup4", "soupsieve", "typing-extensions", "Markdown",
                     "lxml", "chaquopy-libxml2", "chaquopy-libxslt"):
            self.assertRegex(lock, rf"(?m)^{re.escape(name)}==", name)
        digests = re.findall(r"(?m)^\S+==\S+\s+\S+\s+([0-9a-f]{64})\s+https://", lock)
        self.assertEqual(13, len(digests))


if __name__ == "__main__":
    unittest.main()
