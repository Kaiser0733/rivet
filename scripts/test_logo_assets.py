from pathlib import Path
import struct
import unittest
import xml.etree.ElementTree as ET
import zlib


ROOT = Path(__file__).resolve().parents[1]
APP_RES = ROOT / "app/src/main/res"
BR_RES = ROOT / "rivet-browser/app/src/main/res"


def png_size(path):
    raw = path.read_bytes()
    assert raw[:8] == b"\x89PNG\r\n\x1a\n", f"Not a PNG: {path}"
    return struct.unpack(">II", raw[16:24])


def decode_rgba_png(path):
    data = path.read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Not a PNG: {path}"
    pos = 8
    ihdr = None
    idat = bytearray()
    while pos < len(data):
        length = int.from_bytes(data[pos:pos + 4], "big")
        kind = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if kind == b"IHDR":
            ihdr = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            idat += body
        elif kind == b"IEND":
            break
    width, height, depth, color_type, _, _, interlace = ihdr
    assert depth == 8 and color_type == 6 and interlace == 0, (
        f"Expected 8-bit non-interlaced RGBA: {path} ({ihdr})"
    )
    raw = zlib.decompress(bytes(idat))
    stride = width * 4
    pixels = bytearray(height * stride)
    prev = bytearray(stride)
    off = 0
    for y in range(height):
        filt = raw[off]
        off += 1
        row = bytearray(raw[off:off + stride])
        off += stride
        if filt == 1:
            for i in range(4, stride):
                row[i] = (row[i] + row[i - 4]) & 0xFF
        elif filt == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif filt == 3:
            for i in range(stride):
                left = row[i - 4] if i >= 4 else 0
                row[i] = (row[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif filt == 4:
            for i in range(stride):
                a = row[i - 4] if i >= 4 else 0
                b = prev[i]
                c = prev[i - 4] if i >= 4 else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        pixels[y * stride:(y + 1) * stride] = row
        prev = row
    return width, height, pixels


def safe_zone_stats(path):
    w, h, pixels = decode_rgba_png(path)
    min_x, max_x = w, -1
    min_y, max_y = h, -1
    max_r2 = 0.0
    cx0, cy0 = (w - 1) / 2.0, (h - 1) / 2.0
    stride = w * 4
    for y in range(h):
        row = y * stride
        dy = y - cy0
        dy2 = dy * dy
        for x in range(w):
            if pixels[row + x * 4 + 3] <= 8:
                continue
            if x < min_x:
                min_x = x
            if x > max_x:
                max_x = x
            if y < min_y:
                min_y = y
            if y > max_y:
                max_y = y
            dx = x - cx0
            r2 = dx * dx + dy2
            if r2 > max_r2:
                max_r2 = r2
    assert max_x >= min_x, f"Empty alpha channel: {path}"
    return (max_r2 ** 0.5) / w, (min_x + max_x) / 2.0 - cx0, (min_y + max_y) / 2.0 - cy0


def ink_stats(path):
    w, h, pixels = decode_rgba_png(path)
    opaque = white = red = 0
    stride = w * 4
    for y in range(h):
        row = y * stride
        for x in range(w):
            i = row + x * 4
            r, g, b, a = pixels[i], pixels[i + 1], pixels[i + 2], pixels[i + 3]
            if a <= 200:
                continue
            opaque += 1
            if r > 220 and g > 220 and b > 220:
                white += 1
            if r - g > 60 and r > 90:
                red += 1
    assert opaque > 0, f"No opaque pixels: {path}"
    return white / opaque, red


class LogoAssetsTest(unittest.TestCase):
    def test_docs_logo_is_hq_master_resolution(self):
        logo = ROOT / "docs/logo.png"
        self.assertTrue(logo.is_file())
        w, h = png_size(logo)
        self.assertGreaterEqual(w, 2048)
        self.assertEqual(w, h)

    def assert_no_monochrome_layer(self, xml_path, foreground, background):
        text = xml_path.read_text()
        self.assertNotIn("<monochrome", text, xml_path)
        self.assertIn(f"@drawable/{foreground}", text, xml_path)
        self.assertIn(f"@drawable/{background}", text, xml_path)

    def assert_launcher_art(self, path, min_white, min_red):
        self.assertTrue(path.is_file(), path)
        w, h = png_size(path)
        self.assertGreaterEqual(w, 1024)
        self.assertEqual(w, h)
        max_r, dx, dy = safe_zone_stats(path)
        self.assertLessEqual(max_r, 0.306)
        self.assertGreaterEqual(max_r, 0.29)
        self.assertLessEqual(abs(dx), 1.5)
        self.assertLessEqual(abs(dy), 1.5)
        white, red = ink_stats(path)
        self.assertGreaterEqual(white, min_white, f"{path} linework too thin: {white:.4f}")
        self.assertGreaterEqual(red, min_red, f"{path} colour lost: {red} red pixels")

    def test_main_adaptive_layers_and_background(self):
        bg = APP_RES / "drawable/ic_launcher_background.xml"
        root = ET.parse(bg).getroot()
        fills = [el.attrib.get("{http://schemas.android.com/apk/res/android}fillColor") for el in root.iter()]
        self.assertIn("#000000", fills)
        for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
            self.assert_no_monochrome_layer(
                APP_RES / "mipmap-anydpi-v26" / name,
                "ic_launcher_adaptive_foreground",
                "ic_launcher_background",
            )
        self.assertFalse((APP_RES / "drawable/ic_launcher_monochrome.xml").exists())
        self.assertFalse((APP_RES / "drawable-nodpi/ic_launcher_monochrome.png").exists())
        for name in ("ic_launcher_adaptive_foreground.png", "ic_launcher_foreground.png"):
            with self.subTest(name=name):
                self.assert_launcher_art(APP_RES / "drawable-nodpi" / name, 0.255, 180)

    def test_browser_adaptive_layers_and_portrait_are_transparent_window(self):
        self.assertFalse((BR_RES / "drawable/browser_monochrome.xml").exists())
        self.assertFalse((BR_RES / "drawable/browser_frame.xml").exists())
        for name in ("browser_launcher.xml", "browser_launcher_round.xml"):
            self.assert_no_monochrome_layer(
                BR_RES / "mipmap-anydpi-v26" / name,
                "browser_launcher_foreground",
                "browser_background",
            )
        self.assert_launcher_art(BR_RES / "drawable-nodpi/browser_launcher_foreground.png", 0.16, 120)
        notification = BR_RES / "drawable-nodpi/browser_monochrome.png"
        self.assertTrue(notification.is_file())
        w, h = png_size(notification)
        self.assertGreaterEqual(w, 1024)
        self.assertEqual(w, h)
        portrait = BR_RES / "drawable-nodpi/browser_portrait.png"
        self.assertTrue(portrait.is_file())
        w, h, pixels = decode_rgba_png(portrait)
        self.assertGreaterEqual(w, 1024)
        self.assertEqual(w, h)
        self.assertEqual(pixels[3], 0)

    def test_all_mipmap_and_sidebar_densities_match(self):
        for density, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
            for base, name in (
                (APP_RES, "ic_launcher.png"),
                (APP_RES, "ic_launcher_round.png"),
                (BR_RES, "browser_launcher.png"),
                (BR_RES, "browser_launcher_round.png"),
            ):
                with self.subTest(density=density, name=name):
                    path = base / f"mipmap-{density}" / name
                    self.assertTrue(path.is_file(), path)
                    self.assertEqual((px, px), png_size(path))
        for density, px in [
            ("ldpi", 24),
            ("mdpi", 32),
            ("tvdpi", 43),
            ("hdpi", 48),
            ("xhdpi", 64),
            ("xxhdpi", 96),
            ("xxxhdpi", 128),
        ]:
            with self.subTest(density=density):
                path = APP_RES / f"drawable-{density}" / "sidebar_rivet_mark.png"
                self.assertTrue(path.is_file(), path)
                self.assertEqual((px, px), png_size(path))
