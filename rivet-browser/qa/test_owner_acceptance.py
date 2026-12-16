import hashlib
import json
import unittest

import device_evidence as device
import owner_pair as pair


def identity(main):
    name = pair.MAIN if main else pair.BROWSER
    sdk = 26 if main else 28
    launcher = ".MainActivity" if main else ".companion.BrowserActivity"
    label = "Rivet" if main else "Rivet Browser"
    info = (
        f"package: name='{name}' versionCode='46' versionName='2.2.0'\n"
        f"minSdkVersion:'{sdk}'\ntargetSdkVersion:'35'\nnative-code: 'arm64-v8a'\n"
        f"launchable-activity: name='{name}{launcher}'\n"
        f"application: label='{label}' icon='res/logo.xml'\n"
    )
    manifest = (
        'A: android:allowBackup(0x01010280)=false\n'
        'A: android:usesCleartextTraffic(0x010104ec)=false\n'
        'A: android:name(0x01010003)="com.kaiser.rivet.ALARM_TRIAL"\n'
        'A: android:value(0x01010024)=true\n'
    )
    signing = (
        "Verified using v2 scheme (APK Signature Scheme v2): true\n"
        "Verified using v3 scheme (APK Signature Scheme v3): true\n"
        "Number of signers: 1\n"
        f"Signer #1 certificate SHA-256 digest: {pair.CERT}\n"
    )
    return name, info, manifest, signing


def live(case):
    row = dict(case=case, run=("a" if case == "A" else "b") * 32,
               arrivals=int(case == "A"), writes=int(case == "A"),
               control_arrivals=1, control_writes=1, unparsed=0, late=0, open_connections=0,
               producer_stopped=True, sealed=True, independent_origin=True, correct_receipt=True,
               same_tab=True, reserve_unchanged=True, real_model=True, human_login=True,
               fresh_lease=True, fresh_snapshot=True, rebound=True, restored=True, owner_quota_calls=0)
    for key in ("physical_take", "held_pre_dispatch", "different_next_action",
                "stale_blocked", "baseline_unchanged"):
        row[key] = case == "B"
    return row


def memory(case, number):
    count = {"idle": 151, "sustained": 31}.get(case, 3)
    samples = []
    for i in range(count):
        event = "before" if not i else "after" if i == count - 1 else "transition" if i == 1 else "tick"
        pid = 3 if case.endswith("-loss") and i else 2
        samples.append(dict(ms=i * 2000, span_ms=80, event=event, tree=[1, pid],
                            pss_kib={"1": 900_000, str(pid): 1_053_124}))
    return dict(case=case, run=format(number, "032x"), gaps=0, anrs=0, replays=0,
                reinitializations=0, fallbacks=0, progress=True, correct_tab=True,
                tree_complete=True, pid_changed=case.endswith("-loss"), samples=samples)


PIN = {key: hashlib.sha256(key.encode()).hexdigest() for key in device.DIGEST_FIELDS}


def receipt(mode):
    rows = [live("A"), live("B")] if mode == "live" else [
        memory(case, i * 3 + n) for i, case in enumerate(sorted(device.CASES)) for n in range(3)
    ]
    return dict(schema=f"rivet.e.{mode}.v1", source="physical", abi="arm64-v8a", runs=rows, **PIN)


class Identity(unittest.TestCase):
    def test_candidate_contract(self):
        for main in (True, False):
            self.assertEqual(pair.identity(*identity(main)), 46)
        pair.advance(46, 45, 45)
        pair.advance(1, 0, 0)

    def test_wrong_identity(self):
        for main, field, prior, new in (
            (True, 1, "com.kaiser.rivet", "com.kaiser.old"),
            (False, 1, "arm64-v8a", "x86_64"),
            (False, 1, "Rivet Browser", "P6 Quick"),
            (False, 1, "BrowserActivity", "ProbeActivity"),
            (True, 1, "Version:'26'", "Version:'29'"),
            (True, 1, "Version:'35'", "Version:'34'"),
            (False, 2, "allowBackup(0x01010280)=false", "allowBackup(0x01010280)=true"),
            (True, 2, "ALARM_TRIAL", "OTHER"),
            (True, 2, "A: android:name", "A: android:sharedUserId(1)=1"),
            (False, 2, "A: android:name", "A: android:debuggable(1)=true\nA: android:name"),
            (False, 2, "usesCleartextTraffic(0x010104ec)=false", "usesCleartextTraffic(0x010104ec)=true"),
            (False, 3, pair.CERT, "0" * 64),
            (True, 3, "signers: 1", "signers: 2"),
            (True, 3, "v3): true", "v3): false"),
        ):
            with self.subTest(prior=prior):
                args = list(identity(main))
                args[field] = args[field].replace(prior, new)
                with self.assertRaises(ValueError):
                    pair.identity(*args)

    def test_no_downgrade(self):
        for args in ((43, 45, 45), (45, 45, 45), (46, 44, 45), (45, 46, 0), (0, 0, 0)):
            with self.assertRaises(ValueError):
                pair.advance(*args)


class Device(unittest.TestCase):
    def test_counts_only(self):
        self.assertEqual(device.verify(receipt("live"), PIN), {"paired_trials": 2})
        self.assertEqual(device.verify(receipt("pss"), PIN),
                         {"peak_kib": 1_953_124, "memory_trials": 24})

    def test_takeover_cannot_be_replaced_by_a_zero(self):
        for case, key, value in (
            (0, "arrivals", 2), (1, "arrivals", 1), (1, "writes", 1),
            (1, "physical_take", False), (1, "held_pre_dispatch", False),
            (1, "different_next_action", False), (1, "baseline_unchanged", False),
            (1, "stale_blocked", False), (0, "control_arrivals", 0), (1, "control_writes", 0),
            (1, "late", 1), (0, "sealed", False), (1, "open_connections", 1),
            (0, "owner_quota_calls", 1), (1, "real_model", False),
            (0, "fresh_snapshot", False), (1, "rebound", False), (0, "writes", True),
            (1, "run", "a" * 32), (1, "raw_input", "unexpected"),
        ):
            with self.subTest(key=key):
                record = receipt("live")
                record["runs"][case][key] = value
                with self.assertRaises(ValueError):
                    device.verify(record, PIN)

    def test_device_is_bound(self):
        for key, value in (("source", "fixture"), ("abi", "x86_64"), ("engine_sha256", "1" * 64)):
            with self.assertRaises(ValueError):
                device.verify({**receipt("pss"), key: value}, PIN)
        with self.assertRaises(ValueError):
            json.loads('{"run":1,"run":2}', object_pairs_hook=device.unique)

    def test_all_memory_cases_and_repetitions_required(self):
        record = receipt("pss")
        record["runs"].pop()
        with self.assertRaises(ValueError):
            device.verify(record, PIN)
        for key, value in (("anrs", 1), ("gaps", 1), ("fallbacks", 1), ("pid_changed", False),
                           ("replays", 1), ("progress", False), ("tree_complete", False)):
            row = memory("host-loss", 1)
            with self.assertRaises(ValueError):
                device.memory_trial({**row, key: value})

    def test_bad_memory_sample(self):
        for key, value in (("pss_kib", {"1": 1_000_000, "3": 953_125}),
                           ("pss_kib", {"1": 1_000_000}), ("tree", [1, 3, 3]),
                           ("ms", 2001), ("event", "tick"), ("span_ms", 2001)):
            row = memory("renderer-loss", 1)
            row["samples"][1][key] = value
            with self.assertRaises(ValueError):
                device.memory_trial(row)
        row = memory("cold", 2)
        with self.assertRaises(ValueError):
            device.memory_trial({**row, "case": "idle"})


if __name__ == "__main__":
    unittest.main()
