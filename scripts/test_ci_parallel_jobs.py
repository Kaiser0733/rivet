"""Python identity and network checks run in their own CI job, parallel to build."""
from pathlib import Path
import unittest
import yaml

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / '.github/workflows/android-build.yml'
PYTHON_COMMAND = "python3 -m unittest discover -s scripts -p 'test_*.py'"


class CiParallelJobsTest(unittest.TestCase):
    def setUp(self):
        self.workflow = yaml.safe_load(WORKFLOW.read_text())

    def test_python_checks_have_an_independent_job(self):
        jobs = self.workflow['jobs']
        self.assertIn('python-checks', jobs)
        python_job = jobs['python-checks']
        self.assertEqual(python_job['runs-on'], 'ubuntu-latest')
        checkout = [step for step in python_job['steps']
                    if step.get('uses', '').startswith('actions/checkout@')]
        self.assertTrue(checkout)
        commands = [step.get('run') for step in python_job['steps']]
        self.assertIn(PYTHON_COMMAND, commands)
        self.assertEqual(set(python_job), {'runs-on', 'steps'})

    def test_build_job_no_longer_runs_python_checks(self):
        build = self.workflow['jobs']['build']
        commands = [step.get('run') for step in build['steps']]
        self.assertNotIn(PYTHON_COMMAND, commands)
        for command in commands:
            if command:
                self.assertNotIn('unittest discover', command)

    def test_concurrency_and_isolation_are_preserved(self):
        self.assertIn('concurrency', self.workflow)
        self.assertEqual(self.workflow['concurrency']['cancel-in-progress'], True)
        build = self.workflow['jobs']['build']
        commands = [step.get('run', '') for step in build['steps']]
        self.assertTrue(any('verify_release_runtime_manifest' in command
                            and 'verify_release_network_exclusion' in command
                            for command in commands))
        self.assertTrue(any('Stage verified debug APK' in step.get('name', '')
                            for step in build['steps']))


if __name__ == '__main__':
    unittest.main()
