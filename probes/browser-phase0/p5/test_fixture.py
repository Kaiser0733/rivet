import http.cookiejar
import json
import re
import subprocess
import sys
import tempfile
import unittest
import urllib.error
import urllib.request
from pathlib import Path


class Origin:
    def __init__(self, case, trial=1):
        temp = tempfile.TemporaryDirectory()
        case.addCleanup(temp.cleanup)
        self.file = Path(temp.name) / "run.jsonl"
        self.proc = subprocess.Popen(
            [sys.executable, str(Path(__file__).with_name("fixture.py")), "--trial", str(trial),
             "--out", str(self.file), "--port", "0"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        case.addCleanup(self.close)
        self.ready = json.loads(self.proc.stdout.readline())
        self.jar = http.cookiejar.MozillaCookieJar(str(Path(temp.name) / "cookies"))
        self.browser = self.client(self.jar)

    @staticmethod
    def client(jar):
        return urllib.request.build_opener(urllib.request.ProxyHandler({}),
                                          urllib.request.HTTPCookieProcessor(jar))

    def close(self):
        if self.proc.poll() is None:
            self.proc.stdin.close()
            self.proc.wait(timeout=5)
        if not self.proc.stdin.closed:
            self.proc.stdin.close()
        self.proc.stdout.close()

    def cmd(self, line):
        self.proc.stdin.write(line + "\n")
        self.proc.stdin.flush()
        return json.loads(self.proc.stdout.readline())

    def events(self):
        return [json.loads(row) for row in self.file.read_text().splitlines()]

    def get(self, name, **kwargs):
        req = urllib.request.Request(self.ready[name], **kwargs)
        with self.browser.open(req, timeout=3) as response:
            return response.headers, response.read().decode()

    def sign_in(self):
        _, form = self.get("login")
        button = re.search(r"<button name=([^ ]+) value=([^>]+)>", form)
        self.get("login", data="=".join(button.groups()).encode("ascii"))

    def seen(self):
        viewed = []
        active = self.ready["expected_active"]
        for tab in (active, "B" if active == "A" else "A"):
            headers, html = self.get("tab_" + tab)
            if headers["Cache-Control"] != "no-store" or f"Tab {tab}</h1>" not in html:
                raise ValueError("unexpected returned page")
            viewed.append(re.search(r"<b>([0-9a-f]+)</b>", html)[1])
            account = re.search(r"Account: ([^<]+)", html)[1]
        return f"2 {active} {viewed[0]} {viewed[1]} {account}"

    def cut(self):
        self.sign_in()
        observed = self.seen()
        if self.cmd("cut " + observed) != {"phase": "kill"}:
            raise ValueError("fixture rejected the setup")
        return observed

    def boundaries(self):
        for phase in ("background", "foreground"):
            if self.cmd(phase) != {"phase": phase}:
                raise ValueError("fixture rejected " + phase)


class FixtureTest(unittest.TestCase):
    def test_fresh_cookie_jar_cannot_read_account(self):
        o = Origin(self)
        o.get("login")
        self.assertEqual(list(o.jar), [])
        for headers in ({}, {"Cookie": "p5=wrong"}):
            with self.assertRaises(urllib.error.HTTPError) as error:
                o.get("tab_A", headers=headers)
            self.assertEqual(error.exception.code, 401)

    def test_cookie_scope_and_redacted_ledger(self):
        o = Origin(self)
        o.sign_in()
        cookie, = o.jar
        self.assertFalse(cookie.discard)
        self.assertTrue(cookie.has_nonstandard_attr("HttpOnly"))
        self.assertEqual(cookie.path, "/p5/" + o.ready["run"] + "/")
        self.assertNotIn(cookie.value, o.file.read_text())
        self.assertEqual([e["event"] for e in o.events()].count("login-issued"), 1)

    def test_wrong_origin_or_form_fails_closed(self):
        o = Origin(self)
        with self.assertRaises(urllib.error.HTTPError) as error:
            o.get("login", headers={"Host": "outside.invalid"})
        self.assertEqual(error.exception.code, 421)
        with self.assertRaises(urllib.error.HTTPError) as error:
            o.get("login", data=b"unexpected")
        self.assertEqual(error.exception.code, 400)
        self.assertEqual(list(o.jar), [])

    def test_out_of_order_and_incomplete_boundaries(self):
        o = Origin(self)
        self.assertIn("error", o.cmd("foreground"))
        self.assertIn("error", o.cmd("cut 2 B a b fixture"))
        self.assertEqual(o.cmd("quit")["fixture"], "INCOMPLETE")
        self.assertEqual(o.proc.wait(timeout=5), 1)

    def test_new_client_with_persistent_cookie_all_three_trial_plans(self):
        for number in range(1, 4):
            with self.subTest(number=number):
                o = Origin(self, number)
                before = o.cut()
                o.jar.save()
                next_jar = http.cookiejar.MozillaCookieJar(o.jar.filename)
                next_jar.load()
                o.browser = o.client(next_jar)
                o.boundaries()
                after = o.seen()
                self.assertNotEqual(before, after)
                outcome = o.cmd("finish " + after)
                self.assertEqual(outcome["fixture"], "FIXTURE_MATCH")
                self.assertEqual(outcome["device_verdict"], "NOT_DETERMINED_BY_FIXTURE")
                self.assertEqual(o.proc.wait(timeout=5), 0)

    def test_stale_and_background_markers_do_not_count(self):
        for phase in ("setup", "background"):
            with self.subTest(phase=phase):
                o = Origin(self)
                before = o.cut()
                o.cmd("background")
                if phase == "background":
                    before = o.seen()
                o.cmd("foreground")
                o.seen()
                self.assertEqual(o.cmd("finish " + before)["fixture"], "FIXTURE_MISMATCH")

    def test_silent_login_and_lost_cookie_invalidate_even_good_final_markers(self):
        for action in ("login-screen", "login-post", "unauthenticated"):
            with self.subTest(action=action):
                o = Origin(self)
                o.cut()
                o.cmd("background")
                if action == "login-screen":
                    o.get("login")
                elif action == "login-post":
                    o.get("login", data=b"intent=use-fixture")
                else:
                    anonymous = o.client(http.cookiejar.CookieJar())
                    with self.assertRaises(urllib.error.HTTPError):
                        anonymous.open(o.ready["tab_B"], timeout=3)
                o.cmd("foreground")
                self.assertEqual(o.cmd("finish " + o.seen())["fixture"], "FIXTURE_MISMATCH")

    def test_wrong_count_selection_marker_pair_or_account_fails(self):
        for change in ("count", "selection", "markers", "account"):
            with self.subTest(change=change):
                o = Origin(self)
                o.cut()
                o.boundaries()
                args = o.seen().split()
                if change == "count":
                    args[0] = "1"
                if change == "selection":
                    args[1] = "A"
                if change == "markers":
                    args[2], args[3] = args[3], args[2]
                if change == "account":
                    args[4] = "fixture-wrong"
                self.assertEqual(o.cmd("finish " + " ".join(args))["fixture"], "FIXTURE_MISMATCH")

    def test_multiple_initial_signins_do_not_qualify(self):
        o = Origin(self)
        o.sign_in()
        o.sign_in()
        self.assertIn("error", o.cmd("cut " + o.seen()))


if __name__ == "__main__":
    unittest.main()
