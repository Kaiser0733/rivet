"""Host controls only. No Android, Firefox, internet, credentials or PASS receipt."""
import base64
import hashlib
import io
from pathlib import Path
import struct
import tempfile
import threading
import unittest
from zipfile import ZipFile

import engine_intake as gate
import gecko_log_gate as lab


class IntakeTests(unittest.TestCase):
    def test_source_patch_and_pre_post_inventory(self):
        changes = gate.files()
        self.assertEqual(len(changes), 14)
        self.assertEqual(sum(p.endswith(".java") for p in changes), 9)
        self.assertEqual(sum(p.endswith(".mjs") for p in changes), 4)
        self.assertTrue(all(item["before"] != item["after"] for item in changes.values()))
        self.assertEqual(gate.sha(gate.BASE / "redact-android-uri-logs.patch"),
                         "899f8742f72cdbc4de2467f5b71623289e88ab4594944da88fa6c543096a0afc")

    def test_untrusted_workflow_never_runs(self):
        for mode in (None, Path("artifact")):
            with self.assertRaisesRegex(ValueError, "recipe-pin"):
                gate.recipe(b"this should never execute", mode)

    def test_pref_reenabling_is_a_hold(self):
        lines = [f'pref("{k}", {v});' for k, v in gate.PREFS.items()]
        gate.prefs("\n".join(lines))
        for line in lines:
            with self.assertRaises(ValueError):
                gate.prefs("\n".join(lines + [line.replace("false", "true")]))
            with self.assertRaises(ValueError):
                gate.prefs("\n".join(x for x in lines if x != line))

    def test_stock_and_three_line_reference_are_not_accepted(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "candidate.aar"
            path.write_bytes(b"fixture")
            for sha in gate.REJECTED:
                with self.assertRaisesRegex(ValueError, "rejected"):
                    gate.verify(path, sha)

    def test_matching_declared_pin_and_receipt_are_not_sufficient(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "candidate.aar"
            with ZipFile(path, "w") as z:
                z.writestr("jni/arm64-v8a/libxul.so", b"not a library")
            digest = gate.sha(path)
            with self.assertRaises(FileNotFoundError):
                gate.verify(path, digest)
            (path.parent / "build.json").write_text(gate.json.dumps(gate.receipt(digest), sort_keys=True) + "\n")
            with self.assertRaisesRegex(ValueError, "native-pin"):
                gate.verify(path, digest)
            with self.assertRaises(ValueError):
                gate.verify(path, "7" * 64)

    def test_foreign_abi_fails_before_module_intake(self):
        memory = io.BytesIO()
        with ZipFile(memory, "w") as z:
            z.writestr("jni/x86_64/libxul.so", b"not a library")
        with self.assertRaisesRegex(ValueError, "abi"):
            gate.packed(memory)


class OperatorTests(unittest.TestCase):
    def test_all_cases_require_correct_navigation_order(self):
        for step in (*lab.STEPS, "stock-first", "stock-last"):
            page = lab.Page(step)
            self.assertEqual(page.route(page.done)[0], 404)
            self.assertFalse(page.finished.is_set())
            self.assertEqual(page.route("/")[:2], (302, page.location))
            code, _, data = page.route(page.path)
            self.assertEqual(code, 404 if step == "http-failure" else 200)
            self.assertIn(page.location.encode(), data)
            self.assertEqual(b"PublicKeyCredential" in data, not step.startswith("stock-"))
            if step == "resource-failure":
                self.assertEqual(page.route(page.done)[0], 404)
                self.assertFalse(page.finished.is_set())
                self.assertEqual(page.route(page.fault)[0], 404)
            self.assertEqual(page.route(page.done)[0], 200)
            self.assertTrue(page.finished.is_set())
            self.assertEqual(page.route(page.done)[0], 404)

    def test_stale_completion_cannot_advance_fresh_case(self):
        old, fresh = lab.Page("app-restart"), lab.Page("app-restart")
        fresh.route("/")
        fresh.route(fresh.path)
        self.assertEqual(fresh.route(old.done)[0], 404)
        self.assertFalse(fresh.finished.is_set())

    def test_process_identity_and_coverage(self):
        observed = lab.processes(f"""PID ARGS
1 {lab.APP}
2 {lab.APP}:isolatedTab_disable_art_image_0
3 {lab.APP}:sandboxed_tab_disable_art_image_1
4 {lab.APP}:gpu_disable_art_image_
5 {lab.APP}.clone:isolatedTab_disable_art_image_2
6 other.package {lab.APP}""")
        self.assertEqual(observed, ({1}, {2, 3}))
        lab.turnover("child-restart", observed, ({1}, {6}), True)
        lab.turnover("app-restart", observed, ({5}, {6}), True)
        for step, after, absent in [
            ("child-restart", ({1}, {3, 6}), True),
            ("child-restart", ({1}, {6}), False),
            ("child-restart", ({7}, {6}), True),
            ("app-restart", ({1}, {6}), True),
            ("app-restart", ({7}, {3}), True),
            ("app-restart", ({7}, {6}), False),
            ("redirect-console", ({1}, set()), False),
        ]:
            with self.assertRaises(lab.Hold):
                lab.turnover(step, observed, after, absent)


class StreamTests(unittest.TestCase):
    def setUp(self):
        self.pages = [lab.Page(s) for s in lab.STEPS]

    def armed(self, pages=None):
        detector = lab.Detector(pages or self.pages)
        detector.markers[b"proof"] = threading.Event()
        detector.feed(1, 1, 0, b"\x04RivetLabSeal\0proof\0")
        self.assertTrue(detector.markers[b"proof"].is_set())
        self.assertEqual(detector.hits, 0)
        return detector

    def test_scans_non_app_process_and_every_buffer(self):
        for buffer in range(8):
            scan = self.armed()
            scan.feed(9898, 6, buffer, b"\x06Platform\0" + lab.HOST.upper().encode())
            self.assertEqual(scan.hits, 1)

    def test_all_path_query_fragment_and_failure_tokens(self):
        for page in self.pages:
            for token in page.tokens:
                scan = self.armed()
                scan.feed(99, 12, 1, b"\x04Other\0" + token.encode())
                self.assertEqual(scan.hits, 1)

    def test_percent_unicode_json_base64_and_split(self):
        token = self.pages[0].tokens[0]
        escaped = "".join("%%%02X" % ord(c) for c in token)
        for fixture in [escaped.encode(), escaped.replace("%", "%25").encode(),
                        token.encode("utf-16le"), token.upper().encode(),
                        "".join("\\u00%02x" % ord(c) for c in token).encode(),
                        *(base64.b64encode(b"x" * i + token.encode() + b"x") for i in (0, 1, 2))]:
            scan = self.armed()
            scan.feed(17, 14, 0, b"\x04Other\0" + fixture)
            self.assertGreater(scan.hits, 0)
        scan = self.armed()
        scan.feed(17, 14, 0, b"\x04Other\0" + token[:15].encode())
        scan.feed(17, 14, 0, b"\x04Other\0" + token[15:].encode())
        self.assertEqual(scan.hits, 1)

    def test_stock_positive_requires_real_tag_path_and_control_pid(self):
        page = self.pages[0]
        detector = self.armed([page])
        line = b"handleMessage GeckoView:PageStart uri=https://" + lab.HOST.encode() + page.path.encode()
        detector.feed(5, 1, 0, b"\x04Unrelated\0" + line)
        detector.feed(6, 1, 0, b"\x04GeckoSession\0" + line[:-3])
        detector.feed(7, 1, 0, b"\x04GeckoSession\0" + line)
        self.assertEqual(detector.positive, {7})

    def test_gap_and_duplicate_marker_do_not_pass(self):
        scan = self.armed()
        scan.feed(10, 1, 0, b"\x04chatty\0suppressed")
        scan.feed(1, 1, 0, b"\x04RivetLabSeal\0proof\0")
        self.assertEqual(scan.gaps, 2)

    def test_binary_framing_refuses_short_or_unknown_header(self):
        line = b"\x06System\0notice\0"
        for size in (24, 28):
            raw = struct.pack("<HHiiIII", len(line), size, 4, 8, 1, 0, 3) + b"\0" * (size - 24) + line
            self.assertEqual(lab.packet(io.BytesIO(raw)), (4, 8, 3, line))
            for invalid in (raw[:2], raw[:-1], raw[:2] + b"\x20\0" + raw[4:]):
                with self.assertRaises(lab.Hold):
                    lab.packet(io.BytesIO(invalid))


class ReceiptTests(unittest.TestCase):
    def test_invalid_zero_boolean_mismatch_or_extra_private_content(self):
        pins = {k: hashlib.sha256(k.encode()).hexdigest() for k in lab.PIN_FIELDS}
        data = lab.receipt(pins, "a" * 64)
        lab.verify(data, pins)
        for field, value in {
            "candidate_matches": 1, "collector_gaps": 1, "child_turnover": True,
            "pre_positive": 0, "post_positive": 4, "stock_positive": 1,
            "app_turnover": 0, "matrix_sha256": "b" * 64, "source": "emulator",
            "completed": 3, "required": 3, "browser_sha256": "c" * 64,
            "run_id_sha256": "0" * 64, "unexpected_personal_field": "reject",
        }.items():
            with self.assertRaises(lab.Hold):
                lab.verify(dict(data, **{field: value}), pins)

    def test_stock_and_candidate_must_be_distinct(self):
        with self.assertRaises(lab.Hold):
            lab.pins_ok({k: "4" * 64 for k in lab.PIN_FIELDS})


if __name__ == "__main__":
    unittest.main()
