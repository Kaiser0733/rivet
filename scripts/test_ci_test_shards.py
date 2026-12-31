"""Parallel CI test shards cover every unit test exactly once."""
from pathlib import Path
import sys
import unittest
import yaml

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import ci_test_shards as shards  # noqa: E402

WORKFLOW = ROOT / ".github/workflows/android-build.yml"


class CiTestShardsTest(unittest.TestCase):
    def setUp(self):
        self.classes = shards.discover_test_classes()
        self.assertTrue(self.classes)
        workflow = yaml.safe_load(WORKFLOW.read_text())
        matrix = workflow["jobs"]["unit-tests"]["strategy"]["matrix"]["shard"]
        self.assertEqual(matrix, [1, 2, 3, 4])
        self.total = len(matrix)
        self.patterns = {
            shard: shards.shard_patterns(shard, self.total)
            for shard in matrix
        }

    def test_every_shard_is_non_empty_and_disjoint(self):
        seen = set()
        for shard, patterns in self.patterns.items():
            self.assertTrue(patterns, f"shard {shard} is empty")
            for pattern in patterns:
                self.assertNotIn(pattern, seen)
                seen.add(pattern)

    def test_every_test_class_is_assigned_exactly_once(self):
        classes_in_shards = set()
        method_patterns = []
        for patterns in self.patterns.values():
            for pattern in patterns:
                if pattern in self.classes:
                    classes_in_shards.add(pattern)
                else:
                    method_patterns.append(pattern)
        self.assertEqual(classes_in_shards | {
            pattern.rsplit(".", 1)[0] for pattern in method_patterns
        }, set(self.classes))

    def test_split_class_covers_every_test_method_once(self):
        for name in shards.METHOD_SPLIT_CLASSES:
            if name not in self.classes:
                continue
            test_class = self.classes[name]
            assigned = [
                pattern.rsplit(".", 1)[1]
                for patterns in self.patterns.values()
                for pattern in patterns
                if pattern.startswith(name + ".")
            ]
            if test_class.methods:
                self.assertEqual(sorted(assigned), sorted(test_class.methods))
            else:
                # Parser fallback keeps the whole class in one shard.
                whole = [
                    pattern
                    for patterns in self.patterns.values()
                    for pattern in patterns
                    if pattern == name
                ]
                self.assertEqual(whole, [name])

    def test_discovery_matches_source_packages(self):
        packages = set()
        for source in (ROOT / "app/src/test").rglob("*.kt"):
            text = source.read_text(encoding="utf-8")
            if "@Test" not in text:
                continue
            for line in text.splitlines():
                if line.startswith("package "):
                    packages.add(line.split(None, 1)[1].strip())
                    break
        discovered_packages = {".".join(name.split(".")[:-1]) for name in self.classes}
        self.assertEqual(discovered_packages, packages)


if __name__ == "__main__":
    unittest.main()
