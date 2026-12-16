"""Self-test the ledger's admission rules; not product/JiT cases."""
import unittest

from run import PACKAGE, evaluate


class VerdictTest(unittest.TestCase):
    name = "chat.Fixture.unchangedRequest"

    def verdict(self, p, c=None, marker="request bytes changed"):
        out, extra = evaluate([("EXAMPLE", self.name, marker)], {PACKAGE + self.name: p},
                              {PACKAGE + self.name: {"outcome": "pass"} if c is None else c})
        self.assertEqual([], extra)
        return out[0]["verdict"]

    def test_only_named_behavioral_assertion_counts(self):
        assertion = {"outcome": "failure", "type": "java.lang.AssertionError",
                     "message": "request bytes changed", "test_frame": "Fixture.unchangedRequest(F.kt:10)",
                     "method_on_stack": True}
        self.assertEqual("red-to-green", self.verdict(assertion))
        for change in ({"outcome": "error"}, {"type": "java.lang.IllegalStateException"},
                       {"message": "setup timeout"}, {"test_frame": "Fixture.setup(F.kt:3)"},
                       {"method_on_stack": False}):
            self.assertEqual("unmatched-parent", self.verdict(assertion | change))
        for state in ("skipped", "pass", "missing"):
            self.assertEqual("unmatched-parent", self.verdict({"outcome": state}))
        for state in ("skipped", "error", "failure", "missing"):
            self.assertEqual("candidate-not-green", self.verdict(assertion, {"outcome": state}))

    def test_later_ownership_control_cannot_be_the_first_claim_witness(self):
        name = "chat.SessionRunRegistryTest.sameSessionReentryCannotReplaceLiveClaim"
        key = PACKAGE + name
        parent = {"outcome": "failure", "type": "java.lang.AssertionError",
                  "message": "expected same:<x> was not:<y>", "method_on_stack": True}
        for line, expected in [(25, "red-to-green"), (29, "unmatched-parent")]:
            frame = f"{name}(SessionRunRegistryTest.kt:{line})"
            results, _ = evaluate([("J01", name, "expected same:")], {key: parent | {"test_frame": frame}},
                                  {key: {"outcome": "pass"}})
            self.assertEqual(expected, results[0]["verdict"])

    def test_control_requires_two_passes(self):
        self.assertEqual("control", self.verdict({"outcome": "pass"}, marker="PASS"))
        self.assertEqual("unmatched-parent", self.verdict({"outcome": "skipped"}, marker="PASS"))


if __name__ == "__main__":
    unittest.main()
