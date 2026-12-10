from copy import deepcopy
from datetime import datetime, timezone
import unittest

import score
from test_fixture import Origin


def receipt(event, **data):
    return dict(event=event, utc=datetime.now(timezone.utc).isoformat(), **data)


class PairingTest(unittest.TestCase):
    def pair(self, number=1, early=False):
        origin = Origin(self, number)
        origin.cut()
        device = [receipt("before", run=origin.ready["run"], trial=number,
                          mode="am-kill" if number == 2 else "force-stop", old_main_pid=10,
                          package_processes=2), receipt("killed", remaining_package_processes=0)]
        origin.cmd("background")
        device += [receipt("background-start", new_main_pid=11, restore_calls=2,
                           slot=1 if number == 2 else 2),
                   receipt("background-observed", new_main_pid=11, gecko_ack=2,
                           seconds=30, home_samples=14)]
        origin.cmd("foreground")
        if early:
            observed = origin.seen()
        device.append(receipt("foreground-open", new_main_pid=11))
        if not early:
            observed = origin.seen()
        self.assertEqual(origin.cmd("finish " + observed)["fixture"], "FIXTURE_MATCH")
        return origin.events(), device

    def test_independent_ledgers_join_on_run_and_post_ui_marker(self):
        for n in (1, 2, 3):
            with self.subTest(trial=n):
                origin, device = self.pair(n)
                self.assertEqual(score.check(n, origin, device), origin[0]["run"])

    def test_fresh_after_phase_change_but_before_real_ui_is_not_enough(self):
        with self.assertRaisesRegex(ValueError, "served after UI reopened"):
            score.check(1, *self.pair(early=True))

    def test_foreign_or_incomplete_adb_ledger_cannot_score(self):
        origin, saved = self.pair()
        for index, key, wrong in ((0, "run", "wrong"), (1, "remaining_package_processes", 1),
                                 (2, "restore_calls", 1), (3, "gecko_ack", 1),
                                 (4, "new_main_pid", 10)):
            with self.subTest(field=key):
                device = deepcopy(saved)
                device[index][key] = wrong
                with self.assertRaises(ValueError):
                    score.check(1, origin, device)
        with self.assertRaisesRegex(ValueError, "incomplete handset cycle"):
            score.check(1, origin, [])


if __name__ == "__main__":
    unittest.main()
