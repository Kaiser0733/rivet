from pathlib import Path
import struct
import unittest
import xml.etree.ElementTree as ET
import zlib


ROOT = Path(__file__).resolve().parents[1]
APP_RES = ROOT / "app/src/main/res"
BR_RES = ROOT / "rivet-browser/app/src/main/res"
TEAL = "#005968"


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


def art_stats(path, safe_zone=False):
    w, h, pixels = decode_rgba_png(path)
    total = w * h
    stride = w * 4
    opaque = teal = black = white = red = 0
    max_r2 = 0.0
    cx, cy = (w - 1) / 2.0, (h - 1) / 2.0
    for y in range(h):
        row = y * stride
        if safe_zone:
            dy = y - cy
            dy2 = dy * dy
        for x in range(w):
            i = row + x * 4
            r, g, b, a = pixels[i], pixels[i + 1], pixels[i + 2], pixels[i + 3]
            if a <= 8:
                continue
            if safe_zone:
                dx = x - cx
                r2 = dx * dx + dy2
                if r2 > max_r2:
                    max_r2 = r2
            if a <= 200:
                continue
            opaque += 1
            if r < 20 and g < 20 and b < 20:
                black += 1
            if r < 20 and 70 <= g <= 115 and 80 <= b <= 130:
                teal += 1
            if r > 230 and g > 230 and b > 230:
                white += 1
            if r - g > 60 and r > 90:
                red += 1
    corners = [
        pixels[3], pixels[(w - 1) * 4 + 3],
        pixels[(h - 1) * stride + 3], pixels[(h - 1) * stride + (w - 1) * 4 + 3],
    ]
    return {
        "width": w, "height": h, "total": total, "opaque": opaque,
        "teal": teal, "black": black, "white": white, "red": red,
        "corners": corners,
        "max_r": (max_r2 ** 0.5) / w if safe_zone else None,
    }


def assert_launcher_foreground(test, path):
    test.assertTrue(path.is_file(), path)
    stats = art_stats(path, safe_zone=True)
    test.assertGreaterEqual(stats["width"], 1024)
    test.assertEqual(stats["width"], stats["height"])
    test.assertGreaterEqual(stats["max_r"], 0.29, f"{path} underfills the safe circle")
    test.assertLessEqual(stats["max_r"], 0.306, f"{path} escapes the adaptive safe circle")
    test.assertEqual(stats["white"], 0, f"{path} still contains old white line art")
    test.assertEqual(stats["red"], 0, f"{path} still contains old red earring art")
    test.assertEqual(stats["teal"], 0, f"{path} foreground must be the black r on transparency")
    coverage = stats["opaque"] / stats["total"]
    test.assertGreaterEqual(coverage, 0.06, f"{path} script r too thin: {coverage:.4f}")
    test.assertLessEqual(coverage, 0.13, f"{path} script r too heavy: {coverage:.4f}")
    test.assertEqual(stats["black"], stats["opaque"], f"{path} should be pure black ink")
    test.assertEqual(stats["corners"], [0, 0, 0, 0], f"{path} must have a transparent field")


def assert_logo_tile(test, path, min_size=48, circle=False):
    test.assertTrue(path.is_file(), path)
    stats = art_stats(path)
    test.assertGreaterEqual(stats["width"], min_size)
    test.assertEqual(stats["width"], stats["height"])
    test.assertEqual(stats["white"], 0, f"{path} still contains old white girl art")
    test.assertEqual(stats["red"], 0, f"{path} still contains old red earring art")
    teal_ratio = stats["teal"] / stats["total"]
    black_ratio = stats["black"] / stats["total"]
    test.assertGreaterEqual(teal_ratio, 0.35, f"{path} lost the deep teal tile: {teal_ratio:.3f}")
    test.assertGreaterEqual(black_ratio, 0.03, f"{path} missing the script r: {black_ratio:.3f}")
    test.assertEqual(stats["corners"], [0, 0, 0, 0], f"{path} corners must be transparent")
    visible = stats["opaque"] / stats["total"]
    if circle:
        test.assertLessEqual(visible, 0.85, f"{path} should be circular")
        test.assertGreaterEqual(visible, 0.55, f"{path} has too little visible mark")
    else:
        test.assertGreaterEqual(visible, 0.85, f"{path} should be the rounded teal tile")


def assert_notification_icon(test, path):
    test.assertTrue(path.is_file(), path)
    stats = art_stats(path)
    test.assertGreaterEqual(stats["width"], 512)
    test.assertEqual(stats["width"], stats["height"])
    test.assertEqual(stats["black"], 0)
    test.assertEqual(stats["teal"], 0)
    test.assertEqual(stats["red"], 0)
    test.assertEqual(stats["corners"], [0, 0, 0, 0])
    opaque = stats["opaque"] / stats["total"]
    test.assertGreaterEqual(opaque, 0.05)
    test.assertLessEqual(opaque, 0.20)
    test.assertEqual(stats["white"], stats["opaque"], f"{path} must be a white silhouette")


class LogoAssetsTest(unittest.TestCase):
    def assert_no_monochrome_layer(self, xml_path, foreground, background):
        text = xml_path.read_text()
        self.assertNotIn("<monochrome", text, xml_path)
        self.assertIn(f"@drawable/{foreground}", text, xml_path)
        self.assertIn(f"@drawable/{background}", text, xml_path)

    def test_docs_logo_is_hq_logo_tile(self):
        logo = ROOT / "docs/logo.png"
        self.assertTrue(logo.is_file())
        w, h = png_size(logo)
        self.assertGreaterEqual(w, 2048)
        self.assertEqual(w, h)
        assert_logo_tile(self, logo, min_size=2048)

    def test_main_adaptive_layers_and_in_app_logo(self):
        bg = APP_RES / "drawable/ic_launcher_background.xml"
        root = ET.parse(bg).getroot()
        fills = [el.attrib.get("{http://schemas.android.com/apk/res/android}fillColor") for el in root.iter()]
        self.assertIn(TEAL, fills)
        self.assertNotIn("#000000", fills)
        for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
            self.assert_no_monochrome_layer(
                APP_RES / "mipmap-anydpi-v26" / name,
                "ic_launcher_adaptive_foreground",
                "ic_launcher_background",
            )
        self.assertFalse((APP_RES / "drawable/ic_launcher_monochrome.xml").exists())
        self.assertFalse((APP_RES / "drawable-nodpi/ic_launcher_monochrome.png").exists())
        self.assertFalse((APP_RES / "drawable-nodpi/ic_launcher_foreground.png").exists())
        assert_launcher_foreground(self, APP_RES / "drawable-nodpi/ic_launcher_adaptive_foreground.png")
        assert_logo_tile(self, APP_RES / "drawable-nodpi/rivet_logo.png", min_size=1024)
        notification = APP_RES / "drawable/ic_rivet_notification.xml"
        text = notification.read_text()
        self.assertIn("Rivet script r notification small icon silhouette.", text)
        self.assertNotIn("portrait", text.lower())
        self.assertLess(len(text), 12000)

    def test_browser_adaptive_layers_and_in_app_logo(self):
        background = BR_RES / "drawable/browser_background.xml"
        self.assertIn(TEAL, background.read_text())
        self.assertNotIn("#FFFFFF", background.read_text())
        self.assertFalse((BR_RES / "drawable/browser_monochrome.xml").exists())
        self.assertFalse((BR_RES / "drawable/browser_badge.xml").exists())
        self.assertFalse((BR_RES / "drawable-nodpi/browser_portrait.png").exists())
        self.assertFalse((BR_RES / "drawable-nodpi/browser_monochrome.png").exists())
        for name in ("browser_launcher.xml", "browser_launcher_round.xml"):
            self.assert_no_monochrome_layer(
                BR_RES / "mipmap-anydpi-v26" / name,
                "browser_launcher_foreground",
                "browser_background",
            )
        assert_launcher_foreground(self, BR_RES / "drawable-nodpi/browser_launcher_foreground.png")
        assert_logo_tile(self, BR_RES / "drawable-nodpi/browser_logo.png", min_size=1024)
        assert_notification_icon(self, BR_RES / "drawable-nodpi/browser_notification.png")

    def test_old_girl_art_files_are_gone_from_the_tree(self):
        for path in (
            "app/src/main/res/drawable-nodpi/ic_launcher_foreground.png",
            "rivet-browser/app/src/main/res/drawable-nodpi/browser_portrait.png",
            "rivet-browser/app/src/main/res/drawable-nodpi/browser_monochrome.png",
            "rivet-browser/app/src/main/res/drawable/browser_badge.xml",
            "docs/icon-fix/before-after.png",
            "docs/icon-fix/launcher-sizes.png",
        ):
            self.assertFalse((ROOT / path).exists(), f"old girl art still tracked: {path}")

    def test_all_mipmap_and_sidebar_densities_match(self):
        for density, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
            for base, name, circle in (
                (APP_RES, "ic_launcher.png", False),
                (APP_RES, "ic_launcher_round.png", True),
                (BR_RES, "browser_launcher.png", False),
                (BR_RES, "browser_launcher_round.png", True),
            ):
                with self.subTest(density=density, name=name):
                    path = base / f"mipmap-{density}" / name
                    self.assertTrue(path.is_file(), path)
                    self.assertEqual((px, px), png_size(path))
                    assert_logo_tile(self, path, min_size=px, circle=circle)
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
                assert_logo_tile(self, path, min_size=px, circle=True)
