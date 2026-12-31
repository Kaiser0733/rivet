"""Gradle build state is reused, while every CI test still executes."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


class CiGradleConfigTest(unittest.TestCase):
    def test_gradle_properties_enable_parallel_caching_and_configuration_cache(self):
        properties = (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
        for key in (
            "org.gradle.parallel",
            "org.gradle.caching",
            "org.gradle.configuration-cache",
        ):
            self.assertIn(f"{key}=true", properties)

    def test_test_tasks_are_never_served_from_cache_or_marked_up_to_date(self):
        build = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        test_tasks = build.split(
            "tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {",
            1,
        )[1].split("\n}\n", 1)[0]
        self.assertIn("outputs.cacheIf { false }", test_tasks)
        self.assertIn("outputs.upToDateWhen { false }", test_tasks)
        self.assertIn("maxHeapSize = \"1400m\"", test_tasks)
        self.assertIn("forkEvery = 80", test_tasks)


if __name__ == "__main__":
    unittest.main()
