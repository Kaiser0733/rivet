"""JiT gate for connection-lost recovery: all turns hosted, credential-free resume, no dup."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class ConnectionLostRecoveryTest(unittest.TestCase):
    def test_branch_hosts_all_turns_and_has_credential_free_recovery(self):
        recovery = ROOT / 'app/src/main/java/com/kaiser/rivet/provider/ConnectionLostRecovery.kt'
        self.assertTrue(recovery.is_file(), 'parent has no credential-free connection-lost recovery')
        text = recovery.read_text(encoding='utf-8')
        self.assertIn('canRecoverWithoutResend', text)
        self.assertIn('pre_dispatch_lost', text)
        loop = (ROOT / 'app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt').read_text(encoding='utf-8')
        self.assertIn('canRecoverWithoutResend(messages, error)', loop)
        chat = (ROOT / 'app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt').read_text(encoding='utf-8')
        self.assertIn('allowRequestRetry = true', chat)
        self.assertIn('retryPreDispatchNetwork = true', chat)
        self.assertNotIn('managedProcesses.startTurn(null, owner.sessionDisplayName,', chat)
        jit = ROOT / 'app/src/test/java/com/kaiser/rivet/provider/ConnectionLostRecoveryJiTTest.kt'
        self.assertTrue(jit.is_file())


if __name__ == '__main__':
    unittest.main()
