import json
import re
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

from fixture import STEPS, answer
from sampling import COMPANION as C, RIVET as R, event_line, meminfo, sample
from summarize import has_page_and_worker, review

HERE = Path(__file__).parent


def memory(pid, name, size, old=False):
    return f'** MEMINFO in pid {pid} [{name}] **\n App Summary\n  {"TOTAL" if old else "TOTAL PSS"}: {size}  TOTAL RSS: 99999\n'


class Shell:
    def __init__(self):
        self.ps = f'PID PPID NAME\n1 0 init\n10 1 {R}\n11 10 python3\n20 1 {C}\n21 1 isolated.content\n30 1 unrelated\n31 1 {R}extra\n'
        self.last = self.ps
        self.calls = []

    def __call__(self, *args):
        self.calls.append(args)
        if len(args) == 1 and args[0].startswith('dumpsys activity activities |'):
            return 'topResumedActivity=ActivityRecord{abc u0 '+C+'/.ProbeActivity t7}'
        if args[0] == 'ps':
            return self.ps if self.calls.count(args) == 1 else self.last
        if args[:3] == ('dumpsys', 'activity', 'services'):
            return 'ACTIVITY MANAGER SERVICES\n' + (' app=ProcessRecord{abc 21:isolated.content/u0i1}' if args[-1] == C else '')
        common = memory(20, C, 50)
        return {C: common, R: memory(10, R, 40, old=True) + common, '11': memory(11, 'python3', 10),
                '21': memory(21, 'isolated.content', 60)}[args[-1]]


class Samples(unittest.TestCase):
    def test_scope_union_adds_native_and_isolated_and_deduplicates_shared(self):
        row = sample(Shell())
        self.assertEqual(row['combined_kib'], 160)
        self.assertEqual([p['pid'] for p in row['processes']], [10, 11, 20, 21])
        self.assertEqual(row['issues'], [])

    def test_child_lost_mid_sample_is_not_a_lower_peak(self):
        shell = Shell(); shell.last = shell.ps.replace('11 10 python3\n', '')
        result = sample(shell)
        self.assertIsNone(result['combined_kib']); self.assertTrue(result['issues'])

    def test_meminfo_missing_zero_or_rss_alone_is_unknown(self):
        for out in ('permission denied', memory(1, 'x', 0), memory(1, 'x', 4).replace('TOTAL PSS:', 'RSS:')):
            with self.subTest(out=out), self.assertRaises(ValueError): meminfo(out)
        self.assertEqual(meminfo('No process found for: foo'), {})
        self.assertEqual(meminfo(memory(1, 'x', '1,024'))[1][1], 1024)

    def test_lifecycle_keeps_only_target_name_and_pid(self):
        start = f'100.50  200  300 I am_proc_start: [0,45,1234,{R},activity,private-data]'
        self.assertEqual(event_line(start)['name'], R)
        self.assertNotIn('private', json.dumps(event_line(start)))
        self.assertIsNone(event_line(start.replace(R, R + 'extra')))
        self.assertEqual(event_line(f'100.51 200 300 I am_proc_died: [0,45,{C}:tab0,100,0]')['event'], 'am_proc_died')

    def test_actual_pinned_gecko_service_names_and_native_worker(self):
        worker = dict(owners=[R], name='/data/test/libpython3.so')
        for suffix in ('sandboxed_tab_disable_art_image_3','isolatedTab_disable_art_image_0'):
            renderer = dict(owners=[C], name=C+':'+suffix)
            self.assertTrue(has_page_and_worker({'processes':[renderer,worker]}))
        self.assertFalse(has_page_and_worker({'processes':[dict(owners=[C],name=C+':media'),worker]}))

    def test_budget_is_strict_and_unset_never_approves(self):
        sample_row = sample(Shell())
        result = review(1, [], [sample_row], {'limit_kib': 160}, '')
        self.assertTrue(result['failure_evidence'])
        self.assertIn('no predeclared ceiling; no budget verdict', review(1, [], [], {'limit_kib': None}, '')['needs_review'])

    def test_summary_requires_full_evidence_and_cold_start(self):
        events = [dict(run=1,event=e,t=i,page='test',accepted=True) for i,e in enumerate(STEPS, 1)]
        rows = [dict(kind='begin',t=0,plan_sha256='x'),dict(kind='end',t=12)]
        result = review(1,events,rows,{'limit_kib':123},'x')
        self.assertIn('no complete two-app sample',result['needs_review'])
        self.assertTrue(any('cold start' in issue for issue in result['needs_review']))


class EntryPoints(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.events = Path(self.temp.name) / 'fixture.jsonl'
        self.server = subprocess.Popen([sys.executable, str(HERE/'fixture.py'), str(self.events), '--port', '0'],
                                       stdout=subprocess.PIPE, text=True)
        self.addCleanup(self.close_server)
        self.port = int(self.server.stdout.readline().strip().rsplit(':',1)[1]); self.base=f'http://127.0.0.1:{self.port}'
        self.http = build_opener(ProxyHandler({}))

    def close_server(self):
        self.server.terminate(); self.server.wait(timeout=3); self.server.stdout.close()

    def request(self,path,post=False,origin=None):
        q=Request(self.base+path, method='POST' if post else 'GET', headers={'Origin':origin} if origin else {})
        with self.http.open(q, timeout=2) as r: return r.read().decode()

    def trial(self,n):
        worker = subprocess.Popen([sys.executable,str(HERE/'rivet_work.py'),str(n),'--port',str(self.port)],
                                  stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        try:
            until=time.monotonic()+3
            while f'"run": {n}' not in self.events.read_text() and time.monotonic()<until: time.sleep(.015)
            page=self.request(f'/run/{n}'); key=re.search(r"page = '([a-f0-9]+)'",page)[1]
            for e in ('ready','start','done/'+answer(n)):
                self.assertEqual(self.request(f'/event/{n}/{key}/{e}',True),'OK')
            for foreground in ('rivet','companion'):
                self.assertEqual(self.request(f'/observe/{n}/{foreground}',True),'OK')
            self.assertEqual(self.request(f'/event/{n}/{key}/returned',True),'OK')
            out=worker.communicate(timeout=5)[0]
            self.assertEqual(worker.returncode,0,out); self.assertIn(f'RIVET P4 {n} complete:',out)
        finally:
            if worker.poll() is None: worker.kill(); worker.communicate()

    def test_cli_worker_and_server_three_runs(self):
        for n in (1,2,3): self.trial(n)
        rows=[json.loads(s) for s in self.events.read_text().splitlines()]
        steps=[r for r in rows if r.get('kind') != 'worker-progress']
        self.assertEqual([r['event'] for r in steps],list(STEPS)*3); self.assertTrue(all(r['accepted'] for r in steps))
        self.assertEqual(len({r['page'] for r in rows}),3)

    def test_second_document_load_is_recorded_and_rejected(self):
        self.request('/event/1/worker/worker-start',True); self.request('/run/1')
        with self.assertRaises(HTTPError) as e: self.request('/run/1')
        self.assertEqual(e.exception.code,409); self.assertEqual(self.request('/status/1'),'failed')
        self.assertFalse(json.loads(self.events.read_text().splitlines()[-1])['accepted'])

    def test_wrong_result_is_not_accepted(self):
        self.request('/event/1/worker/worker-start',True)
        key=re.search(r"page = '([a-f0-9]+)'",self.request('/run/1'))[1]
        for event in ('ready','start'): self.request(f'/event/1/{key}/{event}',True)
        with self.assertRaises(HTTPError) as e: self.request(f'/event/1/{key}/done/0-0',True)
        self.assertEqual(e.exception.code,409); self.assertEqual(self.request('/status/1'),'failed')

    def test_progress_requires_worker_start_real_checksum_and_increasing_pass(self):
        good='/work/1/1/16384-134209536'
        with self.assertRaises(HTTPError): self.request(good,True)
        self.request('/event/1/worker/worker-start',True)
        with self.assertRaises(HTTPError): self.request('/work/1/1/16384-0',True)
        self.assertEqual(self.request(good,True),'waiting')
        with self.assertRaises(HTTPError): self.request(good,True)
        self.assertIn('cannot prove Rivet advanced during the foreground companion work',
                      review(1,[],[],{'limit_kib':None},'')['needs_review'])

    def test_other_origin_and_wrong_page_rejected(self):
        with self.assertRaises(HTTPError): self.request('/event/1/worker/worker-start',True,'https://elsewhere.invalid')
        with self.assertRaises(HTTPError): self.request('/event/1/0123456789ab/ready',True)
        self.assertEqual(self.events.read_text(),'')
        with self.assertRaises(HTTPError): self.request('/event/1/0123456789ab/hidden', True)


if __name__ == '__main__': unittest.main()
