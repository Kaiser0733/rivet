import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import handset as h


class AdbDouble:
    def __init__(self, trial):
        self.trial = trial
        self.run = "fedcfedcfedcfedc"
        self.phase = "kill"
        self.focus = h.PKG
        self.pid = 101
        self.restart = 202
        self.calls = []
        self.dies = True
        self.ack = 2
        self.ui_from_background = False
        self.clock = 0
        self.records = []

    def cmd(self, *args):
        self.calls.append(args)
        if args == ("get-state",):
            return "device"
        _, *cmd = args
        if cmd[0] == "getprop":
            return "0"
        if cmd[0] == "cmd":
            return "home.test/.Launcher"
        if cmd[0] == "dumpsys":
            return f"mCurrentFocus=Window{{77e u0 {self.focus}/.Visible}}"
        if cmd[0] == "ps":
            return ("PID NAME\n123 unrelated\n444 kworker/0:0 events" +
                    (f"\n{self.pid} {h.PKG}\n{self.pid + 1} {h.PKG}:tab0" if self.pid else ""))
        if cmd[0] == "input":
            self.focus = "home.test"
            return ""
        if cmd[:2] in (["am", "force-stop"], ["am", "kill"]):
            if self.dies:
                self.pid = 0
            return ""
        if cmd[:2] == ["am", "broadcast"]:
            cold = cmd[-1].endswith(".COLD_RESTORE")
            if cold:
                self.pid = self.restart
                if self.ui_from_background:
                    self.focus = h.PKG
            slot = 1 if self.trial == 2 else 2
            return (f'Broadcast completed: result=-1, data="cold={str(cold).lower()} pid={self.pid} '
                    f'run={self.run} restore_calls=2 gecko_ack={self.ack} selected_slot={slot}"')
        if cmd[:2] == ["am", "start"]:
            self.focus = h.PKG
            return "Status: ok"
        raise AssertionError(args)

    def go(self):
        def stage(_, phase):
            if self.phase != phase:
                raise AssertionError(phase)
            return dict(run=self.run, trial=self.trial, expected_active="A" if self.trial == 2 else "B")

        def reply(_):
            self.phase = "background" if self.phase == "kill" else "foreground"

        def sleep(n):
            self.clock += n

        with (patch.object(h, "adb", self.cmd), patch.object(h, "stage", stage),
              patch("builtins.input", reply), patch("builtins.print"),
              patch.object(h.time, "monotonic", lambda: self.clock), patch.object(h.time, "sleep", sleep)):
            h.cycle(None, lambda event, **fields: self.records.append((event, fields)))


class HandsetControlTest(unittest.TestCase):
    def test_both_kill_modes_and_unstopped_broadcast_only_where_needed(self):
        for trial in (1, 2, 3):
            with self.subTest(trial=trial):
                device = AdbDouble(trial)
                device.go()
                self.assertIn(("shell", "am", "kill" if trial == 2 else "force-stop",
                               "--user", "current", h.PKG), device.calls)
                cold = [c for c in device.calls if c[-1].endswith(".COLD_RESTORE")]
                self.assertEqual(len(cold), 1)
                self.assertEqual("--include-stopped-packages" in cold[0], trial != 2)
                self.assertEqual([e for e, _ in device.records],
                                 ["before", "killed", "background-start", "background-observed",
                                  "foreground-open"])
                self.assertGreaterEqual(device.records[3][1]["seconds"], 30)

    def test_noop_kill_is_not_evidence(self):
        device = AdbDouble(2)
        device.dies = False
        with self.assertRaisesRegex(RuntimeError, "survived"):
            device.go()
        self.assertFalse(any(c[-1].endswith(".COLD_RESTORE") for c in device.calls))

    def test_old_pid_cannot_stand_in_for_a_cold_restart(self):
        device = AdbDouble(1)
        device.restart = device.pid
        with self.assertRaisesRegex(RuntimeError, "Cold background receipt"):
            device.go()

    def test_background_activity_cannot_count_as_headless(self):
        device = AdbDouble(3)
        device.ui_from_background = True
        with self.assertRaisesRegex(RuntimeError, "Home lost focus"):
            device.go()

    def test_queued_restores_without_two_engine_acks_do_not_pass(self):
        device = AdbDouble(1)
        device.ack = 1
        with self.assertRaisesRegex(RuntimeError, "acknowledgments"):
            device.go()

    def test_phase_and_ledger_must_be_current(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "origin.jsonl"
            rows = [{"event": "ready", "trial": 1}, {"event": "operator-boundary", "phase": "kill"}]
            path.write_text("".join(json.dumps(r) + "\n" for r in rows))
            self.assertEqual(h.stage(path, "kill"), rows[0])
            with self.assertRaisesRegex(RuntimeError, "must be in"):
                h.stage(path, "foreground")
            with path.open("a") as file:
                file.write('{"event":"incomplete"}\n')
            with self.assertRaisesRegex(RuntimeError, "closed"):
                h.stage(path, "kill")


if __name__ == "__main__":
    unittest.main()
