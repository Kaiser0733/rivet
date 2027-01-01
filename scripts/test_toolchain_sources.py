import io
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
ARCHIVES = {
    'busybox-1.36.1.tar.bz2', 'git-2.56.0.tar.xz', 'openssl-3.3.2.tar.gz',
    'curl-8.23.0.tar.xz', 'expat-2.10.0.tar.bz2', 'pcre2-10.49.tar.bz2',
}


class ToolchainSourcesTest(unittest.TestCase):
    def test_release_attaches_corresponding_source_with_the_apk(self):
        workflow = (ROOT / '.github/workflows/release.yml').read_text()
        stage = workflow.find('bash scripts/bundle_toolchain_sources.sh')
        release = workflow.index('gh release create')
        self.assertGreater(stage, workflow.index('Verify APK identity and release signature'))
        self.assertLess(stage, release)
        self.assertIn('"$STAGED_APK" "$SOURCE_BUNDLE"', workflow[release:])

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        with tarfile.open(self.directory / 'fixture.tar', 'w') as archive:
            data = b'fixture source'
            item = tarfile.TarInfo('upstream-source/README')
            item.size = len(data)
            archive.addfile(item, io.BytesIO(data))
        curl = self.directory / 'curl'
        curl.write_text(
            '#!/usr/bin/env python3\n'
            'import os, shutil, sys\n'
            'if sys.argv[-1].endswith(os.environ["MISSING_ARCHIVE"]):\n'
            '    sys.exit(22)\n'
            'shutil.copyfile(os.environ["SOURCE_FIXTURE"], sys.argv[sys.argv.index("-o") + 1])\n'
        )
        curl.chmod(0o755)

    def bundle(self, missing='no archive'):
        output = self.directory / 'bundle.tar.gz'
        result = subprocess.run(
            ['bash', 'scripts/bundle_toolchain_sources.sh', output], cwd=ROOT,
            env={**os.environ, 'PATH': f'{self.directory}:{os.environ["PATH"]}',
                 'SOURCE_FIXTURE': str(self.directory / 'fixture.tar'), 'MISSING_ARCHIVE': missing},
            capture_output=True, text=True,
        )
        return output, result

    def test_bundle_contains_every_pinned_archive_and_build_inputs(self):
        output, result = self.bundle()
        self.assertEqual(0, result.returncode, result.stderr)
        with tarfile.open(output) as archive:
            names = {name.removeprefix('rivet-toolchain-source/') for name in archive.getnames()}
        self.assertEqual(ARCHIVES, {Path(name).name for name in names if name.startswith('upstream/')})
        self.assertIn('toolchain/busybox.config', names)
        self.assertIn('toolchain/git/build.sh', names)
        self.assertIn('toolchain/python-packages.lock', names)
        self.assertIn('toolchain/git/patches/01-git-android-bionic.patch', names)
        self.assertIn('toolchain/git/git-recipe.md', names)
        self.assertIn('.github/workflows/toolchain.yml', names)
        self.assertFalse(any(name.endswith('.so') for name in names))

    def test_a_failed_download_leaves_no_publishable_bundle(self):
        output, result = self.bundle(missing='git-2.56.0.tar.xz')
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(output.exists())


if __name__ == '__main__':
    unittest.main()
