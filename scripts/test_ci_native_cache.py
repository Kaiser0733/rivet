"""android-build.yml caches the pinned llama.cpp JNI binary keyed by its inputs."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / '.github/workflows/android-build.yml'
SO = 'app/src/main/jniLibs/arm64-v8a/librivet_llama.so'


def _steps(workflow):
    steps = []
    current = None
    for line in workflow.splitlines():
        if re.match(r'^      - name: ', line):
            if current is not None:
                steps.append('\n'.join(current))
            current = [line]
        elif current is not None:
            current.append(line)
    if current is not None:
        steps.append('\n'.join(current))
    return steps


def _step(steps, needle):
    matches = [step for step in steps if needle in step]
    assert len(matches) == 1, f'expected one step with {needle!r}, found {len(matches)}'
    return matches[0]


class CiNativeCacheTest(unittest.TestCase):
    def setUp(self):
        self.workflow = WORKFLOW.read_text()
        self.steps = _steps(self.workflow)

    def _cache_step(self):
        matches = [step for step in self.steps
                   if 'uses: actions/cache@v6' in step and f'path: {SO}' in step]
        self.assertEqual(1, len(matches), 'expected one llama.cpp JNI cache step')
        return matches[0]

    def test_cache_step_restores_pinned_binary_with_input_key(self):
        cache = self._cache_step()
        self.assertIn(f'path: {SO}', cache)
        key = re.search(r'^\s+key:\s*(.+)$', cache, re.MULTILINE)
        self.assertIsNotNone(key)
        expression = key.group(1)
        self.assertIn('LLAMA_CPP_COMMIT', expression)
        self.assertIn('NDK_VERSION', expression)
        self.assertIn('hashFiles(', expression)
        self.assertIn('app/src/main/cpp/**', expression)
        self.assertIn('.github/workflows/android-build.yml', expression)
        self.assertNotIn('restore-keys', cache)

    def test_build_skips_on_cache_hit_and_verifies_restored_binary(self):
        cache = self._cache_step()
        ids = re.search(r'^\s+id:\s*(\S+)\s*$', cache, re.MULTILINE)
        self.assertIsNotNone(ids, 'cache step needs an id for cache-hit gating')
        hit = f'steps.{ids.group(1)}.outputs.cache-hit'

        build = _step(self.steps, 'cmake --build build/llama-android')
        self.assertIn(f"if: {hit} != 'true'", build)
        self.assertIn('LLAMA_CPP_COMMIT', build)
        self.assertIn('test "$(git -C .native/llama.cpp rev-parse HEAD)" = "${LLAMA_CPP_COMMIT}"', build)
        self.assertIn('-j"$(nproc)"', build)
        self.assertNotIn('-j2', build)

        verify = [step for step in self.steps if f"if: {hit} == 'true'" in step]
        self.assertEqual(1, len(verify), 'expected a cache-hit verification step')
        self.assertIn('test -s', verify[0])
        self.assertIn(SO, verify[0])
        self.assertIn('stat -c%s', verify[0])
        self.assertIn('file "$SO"', verify[0])

    def test_pinned_inputs_are_defined_once_at_job_level(self):
        self.assertEqual(1, self.workflow.count('LLAMA_CPP_COMMIT:'))
        self.assertEqual(1, self.workflow.count('NDK_VERSION:'))
        self.assertRegex(self.workflow, r'LLAMA_CPP_COMMIT:\s*[0-9a-f]{40}')
        self.assertRegex(self.workflow, r'NDK_VERSION:\s*\d+\.\d+\.\d+')


if __name__ == '__main__':
    unittest.main()
