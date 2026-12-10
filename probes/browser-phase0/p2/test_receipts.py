import unittest

from run import BASE, TRIALS, Device, instrument_receipt, judge

NONCE = "ab" * 16
CLIENT = BASE + ".client"
A, B = 10111, 10222


def evidence(n):
    trial = TRIALS[n]
    outcome, grant, witness = trial[3:]
    name = BASE + (".other" if n in (3, 4) else ".client")
    values = dict(nonce=NONCE, package=name, uid=str(A), permission=grant, outcome=outcome)
    if outcome == "reply":
        values["reply"] = f"pong:{NONCE}:{A}:{B}"
    lines = [f"{NONCE} {A} {B} {witness}"] if witness else []
    return trial, values, lines, NONCE, A, B, name


class EvidenceTest(unittest.TestCase):
    def test_reference_matrix(self):
        for n in range(len(TRIALS)):
            with self.subTest(n=n):
                self.assertTrue(judge(*evidence(n)))

    def test_wrong_key_cannot_count_as_transaction_denial(self):
        case = evidence(1)
        case[1]["outcome"] = "signer_denied"
        self.assertFalse(judge(*case))

    def test_same_signer_other_id_must_reach_the_service(self):
        case = evidence(4)
        case[2].clear()
        self.assertFalse(judge(*case))

    def test_mispin_must_be_a_certificate_denial(self):
        case = evidence(5)
        case[1]["outcome"] = "identity_denied"
        self.assertFalse(judge(*case))

    def test_stale_or_constant_heartbeat_rejected(self):
        case = evidence(0)
        for reply in ("pong", f"pong:{'ee' * 16}:{A}:{B}", f"pong:{NONCE}:{B}:{A}"):
            case[1]["reply"] = reply
            self.assertFalse(judge(*case))

    def test_server_as_caller_rejected(self):
        trial, values, lines, nonce, _, srv, name = evidence(0)
        self.assertFalse(judge(trial, values, lines, nonce, srv, srv, name))

    def test_extra_server_event_rejected(self):
        case = evidence(2)
        case[2].append(f"{NONCE} {A} {B} heartbeat")
        self.assertFalse(judge(*case))

    def test_debug_missing_platform_denial_rejected(self):
        case = evidence(2)
        case[1]["permission"] = "granted"
        self.assertFalse(judge(*case))

    def test_unfinished_instrumentation_rejected(self):
        with self.assertRaises(ValueError):
            instrument_receipt("INSTRUMENTATION_RESULT: outcome=bind_denied")

    def test_duplicate_field_rejected(self):
        with self.assertRaises(ValueError):
            instrument_receipt("INSTRUMENTATION_RESULT: uid=1\nINSTRUMENTATION_RESULT: uid=2\nINSTRUMENTATION_CODE: -1")

    def test_clean_single_field_decodes(self):
        self.assertEqual(instrument_receipt("INSTRUMENTATION_RESULT: uid=12\nINSTRUMENTATION_CODE: -1"),
                         {"uid": "12"})


class IsolatedDeviceTest(unittest.TestCase):
    def prepare(self, users, installed):
        replies = iter(["device", users, "0", installed])
        device = Device("adb", "fixture")
        device.cmd = lambda *args: next(replies)
        return device.prepare()

    def test_multiple_users_refused(self):
        with self.assertRaisesRegex(ValueError, "single-user"):
            self.prepare("UserInfo{0:Primary:1}\nUserInfo{10:Work:2}", "")

    def test_existing_fixture_is_not_uninstalled(self):
        with self.assertRaisesRegex(ValueError, "already exist"):
            self.prepare("UserInfo{0:Primary:1}", "package:" + CLIENT)


if __name__ == "__main__":
    unittest.main()
