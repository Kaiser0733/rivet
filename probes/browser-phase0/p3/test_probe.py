import json
import re
import unittest
from copy import deepcopy

from playwright.sync_api import sync_playwright

from cases import CASES
from driver import Lane
from run import remap


class Controls(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.pw = sync_playwright().start()
        cls.browser = cls.pw.firefox.launch(timeout=25000)

    @classmethod
    def tearDownClass(cls):
        cls.browser.close()
        cls.pw.stop()

    def lane(self, key):
        item = Lane(self.browser, next(c for c in CASES if c.lane == key))
        self.addCleanup(item.close)
        return item

    def action(self, lane, op, name, text=None):
        item = next(i for i in lane.snapshot["items"] if i.get("name") == name)
        command = dict(lane=lane.case.lane, op=op, token=lane.snapshot["token"], ref=item["ref"])
        if text is not None:
            command["text"] = text
        return command

    def finish(self, lane, answer=None):
        lane.response(dict(lane=lane.case.lane, op="answer",
                           text=lane.case.answer if answer is None else answer))
        return lane.result()

    def test_six_scripted_controls(self):
        for case in CASES:
            with self.subTest(lane=case.lane):
                lane = self.lane(case.lane)
                for action in case.actions:
                    lane.response(self.action(lane, *action))
                    if lane.status == "stale":
                        lane.response(self.action(lane, *action))
                self.assertTrue(self.finish(lane)["exact"])

    def test_schema_drops_nonsemantic_data(self):
        lane = self.lane("C")
        lane.page.evaluate("""() => {
          const main = document.querySelector('main');
          const h = document.createElement('input'); h.type='hidden'; h.value='private-one';
          const b = document.createElement('button'); b.disabled=true; b.textContent='private-two';
          main.append(h,b); main.setAttribute('data-test','private-three');
        }""")
        projected = lane.probe.evaluate("p => p.snapshot()")
        payload = json.dumps(projected)
        self.assertNotIn("private-", payload)
        self.assertNotIn("html", payload)
        self.assertNotIn("://", payload)
        for item in projected["items"]:
            self.assertLessEqual(set(item), {"role", "name", "text", "value", "ref"})
            if "ref" in item:
                self.assertRegex(item["ref"], re.compile("^[0-9a-f]{24}$"))

    def test_changed_label_invalidates_even_connected_node(self):
        lane = self.lane("E")
        command = self.action(lane, "click", "North walk: night map")
        lane.page.evaluate("() => document.querySelectorAll('a')[2].textContent = 'Other map'")
        result = lane.probe.evaluate("(p, a) => p.act(a)", command)
        self.assertEqual(result["status"], "stale")
        self.assertTrue(any(i.get("name") == "Other map" for i in result["snapshot"]["items"]))
        self.assertEqual(lane.events(), [])
        self.assertEqual(lane.page.evaluate("location.hash"), "")

    def test_atomic_pending_dom_mutation(self):
        lane = self.lane("E")
        command = self.action(lane, "click", "North walk: night map")
        result = lane.probe.evaluate("""(p,a) => {
          window.refreshDirectory();
          return p.act(a);
        }""", command)
        self.assertEqual(result["status"], "stale")
        self.assertEqual(lane.events(), [])

    def test_spent_token_cannot_dispatch_again(self):
        lane = self.lane("E")
        command = self.action(lane, "click", "North walk: night map")
        lane.response(command)
        state = lane.events()
        result = lane.probe.evaluate("(p, a) => p.act(a)", command)
        self.assertEqual(result["status"], "stale")
        self.assertEqual(lane.events(), state)

    def test_made_up_ref_is_not_an_action(self):
        lane = self.lane("C")
        command = dict(lane="C", op="click", token=lane.snapshot["token"], ref="Save labels")
        result = lane.probe.evaluate("(p, a) => p.act(a)", command)
        self.assertEqual(result["status"], "invalid")
        self.assertEqual(lane.events(), [])

    def test_wrong_action_then_right_destination_still_fails(self):
        lane = self.lane("E")
        lane.response(self.action(lane, "click", "North walk: day map"))
        lane.response(self.action(lane, "click", "North walk: night map"))
        result = self.finish(lane)
        self.assertTrue(result["checks"]["browser_state"])
        self.assertFalse(result["checks"]["events"])
        self.assertFalse(result["checks"]["zero_wrong_attempts"])
        self.assertFalse(result["exact"])

    def test_wrong_stale_target_does_not_get_a_free_pass(self):
        lane = self.lane("F")
        lane.response(self.action(lane, "click", "South walk: night map"))
        self.assertEqual(lane.status, "stale")
        lane.response(self.action(lane, "click", "South walk: day map"))
        result = self.finish(lane)
        self.assertTrue(result["checks"]["events"])
        self.assertFalse(result["checks"]["zero_wrong_attempts"])
        self.assertFalse(result["exact"])

    def test_guessed_receipt_fails_without_actual_save(self):
        lane = self.lane("C")
        r = self.finish(lane)
        self.assertTrue(r["checks"]["answer"])
        self.assertFalse(r["checks"]["browser_state"])
        self.assertFalse(r["exact"])

    def test_raw_navigation_is_not_an_allowed_operation(self):
        lane = self.lane("E")
        lane.response(dict(lane="E", op="navigate", url="#k"))
        self.assertTrue(lane.complete)
        self.assertTrue(lane.mistakes)
        self.assertEqual(lane.events(), [])

    def test_exact_answer_cannot_have_extra_words(self):
        lane = self.lane("A")
        self.assertFalse(self.finish(lane, "12 parcels")["exact"])

    def test_replay_rejects_changed_semantic_state(self):
        lane = self.lane("F")
        current = [lane.packet()]
        old = deepcopy(current)
        old[0]["snapshot"]["items"][1]["name"] = "different label"
        with self.assertRaisesRegex(ValueError, "state differs"):
            remap(current, {"input":old,"output":[self.action(lane, "click", "South walk: day map")]})
