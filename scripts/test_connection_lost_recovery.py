"""JiT gate for credential-free connection-lost recovery without duplicating progress."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class ConnectionLostRecoveryTest(unittest.TestCase):
    def test_branch_has_credential_free_recovery_and_progress_guard(self):
        recovery = ROOT / 'app/src/main/java/com/kaiser/rivet/provider/ConnectionLostRecovery.kt'
        self.assertTrue(recovery.is_file(), 'parent has no credential-free connection-lost recovery')
        text = recovery.read_text(encoding='utf-8')
        self.assertIn('canRecoverWithoutResend', text)
        self.assertIn('connection_lost', text)
        http = (ROOT / 'app/src/main/java/com/kaiser/rivet/provider/Http.kt').read_text(encoding='utf-8')
        self.assertIn('deliveredAnyPayload', http)
        self.assertIn('isConnectionLost()', http)
        loop = (ROOT / 'app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt').read_text(encoding='utf-8')
        self.assertIn('canRecoverWithoutResend(messages, error)', loop)
        chat = (ROOT / 'app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt').read_text(encoding='utf-8')
        self.assertIn('allowRequestRetry = alarm == null', chat)
        self.assertIn('retryPreDispatchNetwork = alarm != null', chat)
        jit = ROOT / 'app/src/test/java/com/kaiser/rivet/provider/ConnectionLostRecoveryJiTTest.kt'
        self.assertTrue(jit.is_file())


if __name__ == '__main__':
    unittest.main()
