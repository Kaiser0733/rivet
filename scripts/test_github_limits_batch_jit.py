"""Regression checks for the GitHub limits batch and logo assets (parent-red)."""
from pathlib import Path
import re
import struct
import unittest
import xml.etree.ElementTree as ET
import zlib

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app"
BROWSER = ROOT / "rivet-browser"


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


def decode_rgba_png(path):
    data = path.read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"not a PNG: {path}"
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
    assert ihdr is not None, f"missing IHDR: {path}"
    width, height, depth, color_type, _, _, interlace = ihdr
    assert depth == 8 and color_type == 6 and interlace == 0, (
        f"unexpected PNG format in {path}: {ihdr}")
    raw = zlib.decompress(bytes(idat))
    stride = width * 4
    pixels = bytearray(height * stride)
    previous = bytearray(stride)
    offset = 0
    for y in range(height):
        kind = raw[offset]
        offset += 1
        row = bytearray(raw[offset:offset + stride])
        offset += stride
        if kind == 1:
            for i in range(4, stride):
                row[i] = (row[i] + row[i - 4]) & 0xFF
        elif kind == 2:
            for i in range(stride):
                row[i] = (row[i] + previous[i]) & 0xFF
        elif kind == 3:
            for i in range(stride):
                left = row[i - 4] if i >= 4 else 0
                row[i] = (row[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif kind == 4:
            for i in range(stride):
                left = row[i - 4] if i >= 4 else 0
                up = previous[i]
                upper_left = previous[i - 4] if i >= 4 else 0
                estimate = left + up - upper_left
                da = abs(estimate - left)
                db = abs(estimate - up)
                dc = abs(estimate - upper_left)
                predictor = left if da <= db and da <= dc else (up if db <= dc else upper_left)
                row[i] = (row[i] + predictor) & 0xFF
        elif kind != 0:
            raise ValueError(f"unsupported PNG filter {kind}")
        pixels[y * stride:(y + 1) * stride] = row
        previous = row
    return width, height, pixels


def assert_safe_zone_art(test, path, max_radius=0.3065):
    width, height, pixels = decode_rgba_png(path)
    test.assertGreaterEqual(width, 432, f"{path} is low resolution: {width}x{height}")
    test.assertGreaterEqual(height, 432, f"{path} is low resolution: {width}x{height}")
    cx, cy = (width - 1) / 2.0, (height - 1) / 2.0
    visible = opaque = white = red = 0
    max_distance = 0.0
    for y in range(height):
        row = y * width * 4
        for x in range(width):
            i = row + x * 4
            if pixels[i + 3] <= 8:
                continue
            visible += 1
            max_distance = max(max_distance, ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5)
            if pixels[i + 3] <= 200:
                continue
            opaque += 1
            r, g, b = pixels[i], pixels[i + 1], pixels[i + 2]
            if r > 230 and g > 230 and b > 230:
                white += 1
            if r - g > 60 and r > 90:
                red += 1
    test.assertGreaterEqual(visible, 1, f"{path} has no visible pixels")
    test.assertGreaterEqual(max_distance / width, 0.28, f"{path} underfills the adaptive safe circle")
    test.assertLessEqual(max_distance / width, max_radius,
                         f"{path} escapes the adaptive safe circle: {max_distance / width}")
    test.assertEqual(white, 0, f"{path} still contains old white line art")
    test.assertEqual(red, 0, f"{path} still contains old red earring art")
    test.assertGreaterEqual(opaque, visible * 0.5, f"{path} silhouette too transparent")


class CheckpointDegradeTest(unittest.TestCase):
    def test_limits_degrade_undo_instead_of_blocking_tools(self):
        gate = read("app/src/main/java/com/kaiser/rivet/runtime/RunCheckpointGate.kt")
        self.assertIn("undoDegraded", gate)
        self.assertIn("bypassedCalls", gate)
        self.assertNotIn('"checkpoint_unavailable"', gate)
        self.assertNotIn('"undo_conflict"', gate)
        self.assertIn("degradeUndo", gate)
        self.assertIn('".rivetignore"', gate)
        self.assertRegex(gate, r"undoDegraded\s*=\s*true")
        self.assertIn("undoDegraded", gate[gate.index("finishTurnCheckpoint"):])
        self.assertIn("undoDegraded", gate[gate.index("detachTurnSeal"):])

    def test_read_only_commands_skip_checkpoint_and_errors_explain_degrade(self):
        loop = read("app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt")
        self.assertIn("readOnlyCommand", loop)
        self.assertIn("BasicAutonomyRisk.Routine", loop)
        error = read("app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt")
        self.assertIn('"invalid_cwd" to', error)
        self.assertIn("The action still ran", error)
        runtime = read("app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt")
        self.assertIn("undoWarning", runtime)
        executor = read("app/src/main/java/com/kaiser/rivet/agent/AgentToolExecutor.kt")
        self.assertIn('"undo_warning"', executor)


class ProcessAndDeadlineTest(unittest.TestCase):
    def test_child_processes_and_deadlines_finish_cleanup_before_returning(self):
        process = read("app/src/main/java/com/kaiser/rivet/runtime/CommandProcess.kt")
        self.assertIn("withTimeoutOrNull(3_000) { exited.await() }", process)
        deadline = read("app/src/main/java/com/kaiser/rivet/runtime/ProjectDeadline.kt")
        self.assertIn("task.join()", deadline)
        self.assertIn("task.cancel()", deadline)
        self.assertIn("NonCancellable", deadline)
        tool_deadline = read("app/src/main/java/com/kaiser/rivet/agent/ProjectToolDeadline.kt")
        self.assertIn('"termux_command"', tool_deadline)
        self.assertIn("20_000L", tool_deadline)

    def test_local_jobs_and_termux_commands_are_visible(self):
        snapshot = read("app/src/main/java/com/kaiser/rivet/agent/RuntimeSnapshot.kt")
        self.assertIn(".take(6)", snapshot)
        bridge = read("app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt")
        self.assertIn("registerCommand", bridge)
        self.assertIn("killTermuxRun", bridge)

    def test_stale_tool_lifecycle_cannot_keep_the_status_running(self):
        status = read("app/src/main/java/com/kaiser/rivet/chat/LiveStatus.kt")
        self.assertIn("activeToolOperations", status)
        self.assertIn("mergeToolLifecycle", status)
        screen = read("app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt")
        self.assertIn("activeToolOperations", screen)
        view_model = read("app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt")
        self.assertIn("mergeToolLifecycle", view_model)


class TmpdirTest(unittest.TestCase):
    def test_tmpdir_is_always_a_writable_directory(self):
        runtime = read("app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt")
        self.assertIn("runtime-tmp", runtime)
        self.assertIn("canWrite()", runtime[runtime.index("private fun environment("):])
        toolchain = read("app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt")
        self.assertIn("canWrite()", toolchain[toolchain.index("fun commandEnvironment("):])
        shizuku = read("app/src/main/java/com/kaiser/rivet/shizuku/ShizukuShellService.kt")
        self.assertIn("TMPDIR", shizuku)
        termux = read("app/src/main/java/com/kaiser/rivet/runtime/TermuxCommand.kt")
        self.assertIn("export TMPDIR", termux)


class TermuxBridgeTest(unittest.TestCase):
    def test_wrappers_detach_children_and_keep_a_killable_run_directory(self):
        command = read("app/src/main/java/com/kaiser/rivet/runtime/TermuxCommand.kt")
        self.assertIn("< /dev/null", command)
        self.assertIn(".rivet-runs/", command)
        self.assertIn("child.pid", command)
        self.assertIn("outer.pid", command)
        self.assertIn("TMPDIR", command)
        self.assertIn("bridgeWrapper", command)
        private = read("app/src/main/java/com/kaiser/rivet/runtime/TermuxPrivateCwd.kt")
        self.assertIn("bridgeWrapper", private)
        self.assertIn("runToken", private)
        bridge = read("app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt")
        self.assertIn("bridgeWrapper", bridge)


class DotPathTest(unittest.TestCase):
    def test_dot_means_project_root_consistently(self):
        executor = read("app/src/main/java/com/kaiser/rivet/agent/AgentToolExecutor.kt")
        self.assertIn('(value == "." || value == "./")', executor)
        self.assertIn('args.cwd == "."', executor)


class CacheCaptureTest(unittest.TestCase):
    def test_usage_parses_every_known_cache_shape(self):
        usage = read("app/src/main/java/com/kaiser/rivet/provider/Usage.kt")
        for marker in ("cache_read_input_tokens", "input_tokens_details", "cache_creation",
                       "prompt_cache_hit_tokens", 'root["message"]'):
            self.assertIn(marker, usage)
        self.assertNotRegex(usage, r"prompt_cache_hit_tokens[^\n]*deepseek")
        self.assertIn("ProviderType.OpenAiCompatible ->", usage)

    def test_stream_usage_merges_and_stream_options_fall_back(self):
        client = read("app/src/main/java/com/kaiser/rivet/provider/OpenAiCompatibleClient.kt")
        for marker in ("mergeUsage", "streamOptionsRejected", "canRetryWithoutUsage",
                       "reuseClaim", "include_usage"):
            self.assertIn(marker, client)
        history = read("app/src/main/java/com/kaiser/rivet/storage/ChatUsageHistory.kt")
        self.assertIn("rows.count(6) ?: historicalCacheInput", history)
        self.assertIn("context != null && total == null", history)
        self.assertIn("reasoning == null || reasoning == 0L", history)


class LogosTest(unittest.TestCase):
    def test_adaptive_foregrounds_stay_inside_the_safe_zone(self):
        main = APP / "src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png"
        browser = BROWSER / "app/src/main/res/drawable-nodpi/browser_launcher_foreground.png"
        for path in (main, browser):
            self.assertTrue(path.is_file(), f"missing {path}")
            assert_safe_zone_art(self, path)

    def test_adaptive_xml_wiring_opts_out_of_one_ui_grey_theming(self):
        for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
            main_xml = read(f"app/src/main/res/mipmap-anydpi-v26/{name}")
            self.assertIn('@drawable/ic_launcher_adaptive_foreground', main_xml)
            self.assertIn('@drawable/ic_launcher_background', main_xml)
            self.assertNotIn('<monochrome', main_xml)
        self.assertFalse((APP / "src/main/res/drawable/ic_launcher_monochrome.xml").exists())
        self.assertFalse((APP / "src/main/res/drawable-nodpi/ic_launcher_monochrome.png").exists())
        for name in ("browser_launcher.xml", "browser_launcher_round.xml"):
            browser_xml = read(f"rivet-browser/app/src/main/res/mipmap-anydpi-v26/{name}")
            for marker in ('@drawable/browser_background', '@drawable/browser_launcher_foreground'):
                self.assertIn(marker, browser_xml)
            self.assertNotIn('@drawable/browser_monochrome', browser_xml)
            self.assertNotIn('<monochrome', browser_xml)
        self.assertFalse((BROWSER / "app/src/main/res/drawable/browser_monochrome.xml").exists())
        self.assertFalse((BROWSER / "app/src/main/res/drawable/browser_badge.xml").exists())
        self.assertFalse((BROWSER / "app/src/main/res/drawable-nodpi/browser_monochrome.png").exists())
        self.assertFalse((BROWSER / "app/src/main/res/drawable-nodpi/browser_portrait.png").exists())
        self.assertTrue((BROWSER / "app/src/main/res/drawable-nodpi/browser_notification.png").is_file())
        self.assertTrue((BROWSER / "app/src/main/res/drawable-nodpi/browser_logo.png").is_file())
        self.assertIn("R.drawable.browser_notification",
                      read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserWarmService.kt"))
        self.assertIn("R.drawable.browser_logo",
                      read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserStyle.kt"))
        self.assertIn("R.drawable.rivet_logo",
                      read("app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt"))
        self.assertFalse((APP / "src/main/res/drawable-nodpi/ic_launcher_foreground.png").exists())
        background = read("rivet-browser/app/src/main/res/drawable/browser_background.xml")
        self.assertIn("#005968", background)
        self.assertNotIn("#FFFFFF", background)
        service = read("app/src/main/java/com/kaiser/rivet/runtime/PersistentProcessService.kt")
        self.assertIn("R.drawable.ic_rivet_notification", service)
        self.assertNotIn("setSmallIcon(R.drawable.ic_processes)", service)

    def test_legacy_launcher_assets_stay_high_resolution_and_hash_pinned(self):
        sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
        for density, size in sizes.items():
            for name in ("ic_launcher.png", "ic_launcher_round.png"):
                path = APP / f"src/main/res/mipmap-{density}/{name}"
                self.assertTrue(path.is_file(), f"missing {path}")
                with path.open("rb") as handle:
                    header = handle.read(24)
                width, height = struct.unpack(">II", header[16:24])
                self.assertEqual((size, size), (width, height), str(path))
            for name in ("browser_launcher.png", "browser_launcher_round.png"):
                path = BROWSER / f"app/src/main/res/mipmap-{density}/{name}"
                self.assertTrue(path.is_file(), f"missing {path}")
                with path.open("rb") as handle:
                    header = handle.read(24)
                width, height = struct.unpack(">II", header[16:24])
                self.assertEqual((size, size), (width, height), str(path))
        logo = APP.parent / "docs/logo.png"
        self.assertTrue(logo.is_file(), "docs/logo.png missing")
        with logo.open("rb") as handle:
            width, height = struct.unpack(">II", handle.read(24)[16:24])
        self.assertGreaterEqual(width, 2048)
        self.assertEqual(width, height)

        import hashlib
        verify = read("rivet-browser/qa/verify-pair.py")
        artwork = dict(re.findall(r'"([^"]+)":\s*"([0-9a-f]{64})"', verify))
        res = BROWSER / "app/src/main/res"
        required = {
            "mipmap-anydpi-v26/browser_launcher.xml",
            "mipmap-anydpi-v26/browser_launcher_round.xml",
            "drawable/browser_background.xml",
            "drawable-nodpi-v4/browser_notification.png",
            "drawable-nodpi-v4/browser_logo.png",
            "drawable-nodpi-v4/browser_launcher_foreground.png",
        }
        self.assertTrue(required <= set(artwork), f"pinned art missing: {required - set(artwork)}")
        for key in required:
            source = key.replace("drawable-nodpi-v4/", "drawable-nodpi/", 1)
            digest = hashlib.sha256((res / source).read_bytes()).hexdigest()
            self.assertEqual(artwork[key], digest, f"stale hash for {key}")


class CompanionControlTest(unittest.TestCase):
    def test_control_handoff_removed_from_companion(self):
        control = read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/control/BrowserControl.kt")
        for marker in ("Owner", "HandBack", "revoke", "startAgent", "fullSnapshot"):
            self.assertNotIn(marker, control)
        self.assertFalse((BROWSER / "app/src/main/java/com/kaiser/rivet/browser/companion/control/BrowserLease.kt").exists())
        chrome = read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserChrome.kt")
        self.assertNotIn('R.string.take', chrome)
        self.assertNotIn('R.string.hand_back', chrome)
        test = read("rivet-browser/app/src/test/java/com/kaiser/rivet/browser/companion/CompanionAgentDriveJiTTest.kt")
        self.assertIn("userCanNavigateWhileAnAgentCommandIsRunning", test)
        self.assertIn("statusHasNoOwnershipOrPauseFields", test)

    def test_companion_stays_warm_with_a_foreground_service(self):
        service = read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserWarmService.kt")
        self.assertIn("startForeground", service)
        self.assertIn("setOngoing(true)", service)
        self.assertIn("SPECIAL_USE", service)
        activity = read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserActivity.kt")
        self.assertIn("BrowserWarm.start(this)", activity)
        process = read("rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserProcess.kt")
        self.assertIn("BrowserWarm.stop(", process)
        manifest = read("rivet-browser/app/src/qualified/AndroidManifest.xml")
        self.assertIn("android.permission.FOREGROUND_SERVICE", manifest)
        self.assertIn("android.permission.FOREGROUND_SERVICE_SPECIAL_USE", manifest)
        self.assertIn("com.kaiser.rivet.browser.companion.BrowserWarmService", manifest)
        self.assertIn("foregroundServiceType=\"specialUse\"", manifest)

    def test_firefox_relay_replaces_the_archived_companion_bridge(self):
        self.assertFalse((APP / "src/main/java/com/kaiser/rivet/browser/CompanionBrowserClient.kt").exists())
        self.assertFalse((APP / "src/main/java/com/kaiser/rivet/browser/CompanionDrivingLink.kt").exists())
        self.assertFalse((APP / "src/main/java/com/kaiser/rivet/browser/CompanionBrowserRunner.kt").exists())
        server = read("app/src/main/java/com/kaiser/rivet/browser/FirefoxRelayServer.kt")
        for marker in ("127.0.0.1", "Sec-WebSocket-Accept", "browser_firefox_not_paired",
                       "browser_firefox_disconnected", "pairedProof", "readyProof"):
            self.assertIn(marker, server)
        self.assertNotIn("history", server.lower())
        protocol = read("app/src/main/java/com/kaiser/rivet/browser/FirefoxRelayProtocol.kt")
        self.assertIn("rivet-firefox-pairing-v1", protocol)
        self.assertIn("CROCKFORD", protocol)
        extension = read("firefox-extension/background.js")
        for marker in ("127.0.0.1", "captureVisibleTab", "tabs.list", "tabs.open", "tabs.close", "world: \"MAIN\""):
            self.assertIn(marker, extension)
        self.assertIn("rivet-firefox-pairing-v1", read("firefox-extension/protocol.js"))
        self.assertIn("popup.html", read("firefox-extension/manifest.json"))
        self.assertTrue((ROOT / "firefox-extension/popup.html").is_file())
        settings = read("app/src/main/java/com/kaiser/rivet/ui/provider/BrowserSettings.kt")
        self.assertIn('"Use Firefox"', settings)
        self.assertIn("FirefoxRelayManager", settings)
        self.assertNotIn("Use Rivet Browser", settings)
        tests = read("app/src/test/java/com/kaiser/rivet/browser/FirefoxRelayServerTest.kt")
        self.assertIn("pairAuthenticateRequestAndRevoke", tests)
        self.assertIn("healthEndpointAndOriginChecksKeepTheRelayLoopbackOnly", tests)


class ShizukuPowerTest(unittest.TestCase):
    def test_bound_service_exposes_direct_file_operations(self):
        aidl = read("app/src/main/aidl/com/kaiser/rivet/shizuku/IShizukuShellService.aidl")
        for method in ("fileList", "fileStat", "fileRead", "fileWrite", "fileMkdir",
                       "fileCopy", "fileMove", "fileDelete"):
            self.assertIn(method, aidl)
        service = read("app/src/main/java/com/kaiser/rivet/shizuku/ShizukuShellService.kt")
        for method in ("override fun fileList", "override fun fileRead", "override fun fileWrite",
                       "override fun fileCopy", "override fun fileMove", "override fun fileDelete"):
            self.assertIn(method, service)
        self.assertIn("protected_path", service)
        self.assertNotIn("ProcessBuilder(\"/system/bin/rm", service)

    def test_shizuku_allows_root_and_full_approval_gated_shell(self):
        state = read("app/src/main/java/com/kaiser/rivet/shizuku/ShizukuState.kt")
        self.assertIn("SHIZUKU_ROOT_UID", state)
        self.assertIn("root", state.lower())
        self.assertNotIn("not root", state.lower())
        controller = read("app/src/main/java/com/kaiser/rivet/shizuku/ShizukuController.kt")
        self.assertIn("SHIZUKU_ROOT_UID", controller)
        self.assertIn("suspend fun fileList", controller)
        executor = read("app/src/main/java/com/kaiser/rivet/agent/AgentToolExecutor.kt")
        self.assertIn('"shizuku_file"', executor)
        self.assertIn("shizukuFile", executor)
        self.assertIn("spawnShellUserProcess", executor)
        self.assertIn("if (shellUser) null else ApprovalPolicy.blockedCommandReason", executor)
        errors = read("app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt")
        self.assertIn("shizuku_file_failed", errors)
        self.assertIn("device_file_permission_denied", errors)
        view_model = read("app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt")
        self.assertIn("shizukuFile =", view_model)
        self.assertIn("spawnShellUserProcess =", view_model)
        runtime = read("app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt")
        self.assertIn("spawnShellUserProcess", runtime)


if __name__ == "__main__":
    unittest.main()
