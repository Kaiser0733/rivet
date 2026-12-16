#!/usr/bin/env python3
"""Replay just the Batch B test overlay in two disposable, source-pinned trees."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--inputs-only', action='store_true', help='Check trees and stage source overlays without running Gradle.')
args = parser.parse_args()
HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
INDEX = json.loads((HERE / 'ledger.json').read_text())
JAVA = 'app/src/test/java/com/kaiser/rivet/'
EXTRA = 'scripts/batch_b_jit/overlay/'


def expected(group):
    return {
        INDEX['classesRelativeTo'] + cls + '#' + method
        for cls, methods in INDEX[group].items() for method in methods
    }


def git(*args):
    return subprocess.check_output(['git', *args], cwd=REPO)


def check(ok, message):
    if not ok:
        raise SystemExit(message)


reds = expected('parentAssertionFailures')
greens = expected('parentPasses')
names = reds | greens
check(not reds & greens and len(names) == INDEX['candidateExpectedPasses'], 'Invalid ledger')
selectors = [arg for cls in sorted({n.split('#')[0] for n in names}) for arg in ('--tests', cls)]
check(git('rev-parse', INDEX['candidate'] + ':app/src/test').decode().strip() == INDEX['candidateTestsTree'],
      'Unexpected candidate test tree')
sources = {}
for path, digest in INDEX['sha256'].items():
    if path.startswith(JAVA):
        data = git('show', INDEX['candidate'] + ':' + path)
        relative = path[len(JAVA):]
    else:
        check(path.startswith(EXTRA), 'Unexpected path: ' + path)
        data = (REPO / path).read_bytes()
        relative = path[len(EXTRA):]
    check(hashlib.sha256(data).hexdigest() == digest, 'Test source mismatch: ' + path)
    sources[relative] = data

for side in ('parent', 'candidate'):
    sha = INDEX[side]
    check(git('rev-parse', sha + ':app/src/main').decode().strip() == INDEX[side + 'MainTree'],
          'Unexpected production tree: ' + side)
    with tempfile.TemporaryDirectory(prefix='batch-b-') as tmp:
        folder = Path(tmp)
        subprocess.run(['tar', '-xf', '-', '-C', tmp], check=True, input=git('archive', sha))
        for relative, data in sources.items():
            target = folder / JAVA / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        if args.inputs_only:
            print(side, 'staged', len(sources), 'verified sources;', len(names), 'scheduled methods (not run)')
            continue
        cmd = [os.environ.get('RIVET_GRADLE', './gradlew'), '--offline', '--no-daemon', '--max-workers=1']
        if os.environ.get('RIVET_INIT_SCRIPT'):
            cmd += ['-I', str(Path(os.environ['RIVET_INIT_SCRIPT']).resolve())]
        cmd += [':app:testDebugUnitTest', *selectors]
        run = subprocess.run(cmd, cwd=folder)
        seen, failures = set(), set()
        for xml in (folder / 'app/build/test-results/testDebugUnitTest').glob('TEST-*.xml'):
            for t in ET.parse(xml).iter('testcase'):
                name = t.attrib['classname'] + '#' + t.attrib['name']
                check(name not in seen, 'Duplicate: ' + name)
                seen.add(name)
                check(t.find('error') is None and t.find('skipped') is None, 'Error/skip: ' + name)
                for failure in t.findall('failure'):
                    check(failure.attrib.get('type') in ('java.lang.AssertionError', 'org.junit.ComparisonFailure'),
                          'Not an assertion failure: ' + name)
                    witness = INDEX['parentFailureFrames'].get(name)
                    check(witness and witness in (failure.text or ''), 'Unexpected failure site: ' + name)
                    failures.add(name)
        check(seen == names, 'Unexpected test selection: ' + str(seen ^ names))
        wanted = reds if side == 'parent' else set()
        check(failures == wanted, 'Wrong outcomes: ' + str(failures ^ wanted))
        check(run.returncode == (1 if wanted else 0), 'Unexpected Gradle exit: ' + side)
        print(side, len(seen - failures), 'passed,', len(failures), 'expected assertion failures')
