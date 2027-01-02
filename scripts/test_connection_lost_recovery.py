"""Gate ensuring uncertain post-dispatch connection drops never auto-resend."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class ConnectionLostRecoveryTest(unittest.TestCase):
    def test_branch_only_retries_proven_pre_dispatch_failures(self):
        recovery = ROOT / 'app/src/main/java/com/kaiser/rivet/provider/ConnectionLostRecovery.kt'
        self.assertTrue(recovery.is_file())
        text = recovery.read_text(encoding='utf-8')
        self.assertIn('canRecoverWithoutResend(error: ProviderError): Boolean = false', text)
        http = (ROOT / 'app/src/main/java/com/kaiser/rivet/provider/Http.kt').read_text(encoding='utf-8')
        self.assertNotIn('ProviderError.Network("connection_lost")', http)
        loop = (ROOT / 'app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt').read_text(encoding='utf-8')
        self.assertIn('retryPreDispatchNetwork && error.isPreDispatchNetwork()', loop)
        self.assertNotIn('canRecoverWithoutResend(error)', loop)
        chat = (ROOT / 'app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt').read_text(encoding='utf-8')
        self.assertIn('allowRequestRetry = alarm == null', chat)
        self.assertIn('retryPreDispatchNetwork = alarm != null', chat)
        jit = ROOT / 'app/src/test/java/com/kaiser/rivet/provider/ConnectionLostRecoveryJiTTest.kt'
        self.assertTrue(jit.is_file())


if __name__ == '__main__':
    unittest.main()
