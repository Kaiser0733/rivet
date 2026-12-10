import json
import os
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

from sampling import PACKAGES

HERE = Path(__file__).parent
FAKE_ADB = r'''#!/usr/bin/env python3
import sys,time
r,c='com.kaiser.rivet','online.vastraalabs.rivet.probe.p1'
a=sys.argv[3:]; assert sys.argv[1:3]==['-s','fake']
if a[0]=='logcat':
 for n,pid in [(r,10),(c,20)]: print(f'{time.time()} 200 300 I am_proc_start: [0,{pid},1234,{n},activity,none]',flush=True)
 time.sleep(20); raise SystemExit
assert a.pop(0)=='shell'
if a[0]=='getprop': print({'ro.product.model':'TEST FIXTURE','ro.build.fingerprint':'fixture','ro.build.version.sdk':'35','ro.product.cpu.abi':'arm64-v8a'}.get(a[1],''))
elif a[0]=='cat': print('MemTotal:       400000 kB')
elif a[0]=='pm': print('package:/data/app/'+a[2]+'/base.apk')
elif a[0]=='stat': print(42)
elif a[0]=='sha256sum': print('a'*64+'  base.apk')
elif a[:2]==['dumpsys','package']: print('  pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]')
elif a[0]=='date': print(time.time())
elif a[0].startswith('dumpsys activity activities |'): print('topResumedActivity=ActivityRecord{abc u0 com.example.other/.Main t3}')
elif a[0]=='ps': print(f'PID PPID NAME\n10 1 {r}\n11 10 python3\n20 1 {c}\n21 1 {c}:isolatedTab_disable_art_image_0')
elif a[1:3]==['activity','services']: print('ACTIVITY MANAGER SERVICES')
elif a[1]=='meminfo':
 rows={r:[(10,r,40)],c:[(20,c,50),(21,c+':isolatedTab_disable_art_image_0',60)],'11':[(11,'python3',10)]}[a[-1]]
 for pid,name,size in rows: print(f'** MEMINFO in pid {pid} [{name}] **\n    TOTAL PSS: {size}   TOTAL RSS: 99999')
else: raise SystemExit('Unknown mock command '+str(a))
'''


class CaptureCli(unittest.TestCase):
    def test_fixture_adb_exercises_public_plan_record_and_summary(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d); adb = root/'adb'; adb.write_text(FAKE_ADB); adb.chmod(0o755)
            env=dict(os.environ, PATH=str(root)+os.pathsep+os.environ['PATH'])
            capture=[sys.executable,str(HERE/'capture.py')]; evidence=root/'evidence'
            plan=capture+['plan',str(evidence),'--serial','fake','--target','synthetic','--limit-kib','UNSET']
            subprocess.run(plan,env=env,capture_output=True,check=True)
            self.assertNotEqual(subprocess.run(plan,env=env,capture_output=True).returncode,0)
            self.assertIsNone(json.loads((evidence/'plan.json').read_text())['limit_kib'])
            process=subprocess.Popen(capture+['record',str(evidence),'1','--serial','fake'],env=env,
                                     stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
            try:
                path=evidence/'run-1.jsonl'; stop=time.monotonic()+12
                while (not path.exists() or '"kind":"sample"' not in path.read_text()) and time.monotonic()<stop:
                    time.sleep(.05)
                process.send_signal(signal.SIGINT); out=process.communicate(timeout=5)[0]
                self.assertEqual(process.returncode,0,out)
                rows=[json.loads(line) for line in path.read_text().splitlines()]
                self.assertEqual(rows[-1]['kind'],'end'); self.assertFalse(any(r['kind']=='error' for r in rows))
                self.assertEqual(next(r['combined_kib'] for r in rows if r['kind']=='sample'),160)
                self.assertEqual({r['name'] for r in rows if r['kind']=='lifecycle'},set(PACKAGES))
            finally:
                if process.poll() is None: process.kill(); process.communicate()
            (evidence/'fixture.jsonl').touch()
            result=subprocess.check_output([sys.executable,str(HERE/'summarize.py'),str(evidence)],text=True)
            self.assertIn('no predeclared ceiling',result); self.assertIn('No automatic PASS',result)
            self.assertIn('missing, incomplete',result)
