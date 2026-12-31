"""android-build.yml shards tests, caches build state, and stays checks-only."""
from pathlib import Path
import unittest
import yaml

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/android-build.yml"


def _job_commands(job):
    return [step.get("run", "") for step in job["steps"]]


class CiOptimisationTest(unittest.TestCase):
    def setUp(self):
        self.workflow = yaml.safe_load(WORKFLOW.read_text())
        self.jobs = self.workflow["jobs"]

    def test_checks_only_dispatch_is_default_and_gates_apk_steps(self):
        dispatch = self.workflow[True]["workflow_dispatch"]
        checks_only = dispatch["inputs"]["checks_only"]
        self.assertEqual(checks_only["type"], "boolean")
        self.assertEqual(checks_only["default"], True)
        for name in ("python-checks", "browser-checks", "unit-tests", "checks"):
            commands = "\n".join(_job_commands(self.jobs[name]))
            self.assertNotIn("assembleDebug", commands)
            self.assertNotIn("stage_apk.py", commands)
        apk = self.jobs["debug-apk"]
        self.assertIn("workflow_dispatch", apk["if"])
        self.assertIn("checks_only", apk["if"])
        self.assertIn("'false'", apk["if"])
        apk_commands = "\n".join(_job_commands(apk))
        for needle in (
            "assembleDebug",
            "verify_network_security.py",
            "verify_runtime_manifest.py",
            "verify_apk.py",
            "stage_apk.py debug",
        ):
            self.assertIn(needle, apk_commands)
        self.assertIn("Upload debug APK", [step.get("name") for step in apk["steps"]])
        self.assertIn("rivet-debug-apk", str(apk["steps"][-1]))

    def test_unit_tests_are_split_across_parallel_matrix_jobs(self):
        unit = self.jobs["unit-tests"]
        strategy = unit["strategy"]
        self.assertEqual(strategy["fail-fast"], False)
        self.assertEqual(strategy["matrix"]["shard"], [1, 2, 3, 4])
        commands = "\n".join(_job_commands(unit))
        self.assertIn("scripts/ci_test_shards.py --shard", commands)
        self.assertIn("--total 4", commands)
        self.assertIn("--tests", commands)
        self.assertIn("testDebugUnitTest", commands)
        uploads = [step for step in unit["steps"]
                   if step.get("uses", "").startswith("actions/upload-artifact@")]
        self.assertEqual(len(uploads), 1)
        self.assertEqual(uploads[0]["if"], "always()")
        self.assertIn("rivet-test-results-shard-${{ matrix.shard }}", uploads[0]["with"]["name"])

    def test_gradle_and_robolectric_caches_are_wired(self):
        cache_steps = []
        for name in ("unit-tests", "browser-checks"):
            for step in self.jobs[name]["steps"]:
                if step.get("uses", "").startswith("gradle/actions/setup-gradle@"):
                    self.assertIn("workflow_dispatch", step.get("with", {}).get("cache-read-only", ""))
                if step.get("uses") == "actions/cache@v6" and \
                        "~/.m2/repository/org/robolectric" in step.get("with", {}).get("path", ""):
                    cache_steps.append(step)
        self.assertEqual(len(cache_steps), 2)
        for step in cache_steps:
            self.assertIn("robolectric-4.14.1", step["with"]["key"])
            self.assertIn("robolectric-4.14.1-", step["with"]["restore-keys"])

    def test_checks_job_combines_lint_and_manifest_builds(self):
        checks = self.jobs["checks"]
        commands = "\n".join(_job_commands(checks))
        for task in (
            "lintDebug",
            ":terminal-emulator:testDebugUnitTest",
            ":app:processReleaseMainManifest",
            ":app:mergeReleaseResources",
            ":app:processDebugMainManifest",
            ":app:packageDebugResources",
            ":app:packageReleaseResources",
        ):
            self.assertIn(task, commands)
        uploads = [step for step in checks["steps"]
                   if step.get("uses", "").startswith("actions/upload-artifact@")]
        self.assertTrue(any("rivet-verify-reports" in str(step)
                            and step.get("if") == "always()" for step in uploads))

    def test_browser_job_compiles_tests_and_checks_inert_policy(self):
        browser = self.jobs["browser-checks"]
        steps = [step for step in browser["steps"]
                 if step.get("working-directory") == "rivet-browser"]
        self.assertEqual(len(steps), 1)
        command = steps[0]["run"]
        for needle in (
            ":app:compileDebugKotlin",
            ":app:compileReleaseKotlin",
            ":app:compileDebugUnitTestKotlin",
            ":app:compileReleaseUnitTestKotlin",
            ":app:processDebugMainManifest",
            ":app:processReleaseMainManifest",
            ":app:packageDebugResources",
            ":app:packageReleaseResources",
            "python3 -m unittest discover -s qa -p 'test_*.py'",
            "python3 qa/verify-pair.py inert",
        ):
            self.assertIn(needle, command)


if __name__ == "__main__":
    unittest.main()
