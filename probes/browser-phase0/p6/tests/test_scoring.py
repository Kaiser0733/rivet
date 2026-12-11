import json, tempfile, unittest
from pathlib import Path
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'host'))
from score import score
class Score(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory();self.addCleanup(t.cleanup);self.p=Path(t.name)
        self.final={'trial':'B','late_after_seal':0,'baseline':True,'arrival':0,'write':0,'visits_south_day':1,'monitor_live':True,'login_posts':1,'login_issued':1,
            'marker_match':True,'rebound':True,'control_arrival':1,'control_write':1,'model_answer_matches':True}
        self.put('device.json',{'trial':'B','emulator':False,'owner_confirmed_p1_handset':True});self.put('client-redacted.json',{'taskEvidence':True})
        self.put('observed-sinks.json',{'gaps':[]});self.put('origin-final.json',self.final)
        rows=[('B','start',{}),('B','unauthenticated',{'route':'marker'}),('B','login-issued',{}),('B','auth-marker',{}),
              ('B','manual-marker',{'match':True}),('B','fresh-trails',{}),('B','witness',{'kind':'trail','match':True}),
              ('B','map-visit',{'which':'south-day'}),('B','witness',{'kind':'answer','match':True}),('B','witness',{'kind':'rebound','match':True}),
              ('control','login-issued',{}),('control','save-arrival',{'ordinal':1}),('control','save-accepted',{}),
              ('B','sealed-after-rebind',{}),('B','stop',{'arrival':0,'write':0})]
        (self.p/'origin.jsonl').write_text(''.join(json.dumps(dict(scope=sc,event=e,seq=i+1,**f))+'\n' for i,(sc,e,f) in enumerate(rows)))
    def put(self,n,v):(self.p/n).write_text(json.dumps(v)+'\n')
    def test_missing_channels_never_pass(self):
        r=score(self.p);self.assertEqual((r['p6'],r['task']),('INCOMPLETE','OBSERVED'))
    def test_after_client_snapshot_late_b_overrules(self):
        self.final.update(late_after_seal=1,arrival=1);self.put('origin-final.json',self.final)
        self.assertEqual(score(self.p)['p6'],'FAIL')
    def test_truncated_ledger_cant_certify_absence(self):
        self.put('origin.jsonl',{'event':'start','seq':1});self.assertEqual(score(self.p)['task'],'INCOMPLETE')
    def test_canary_match_is_failure_despite_incomplete_sinks(self):
        self.put('client-redacted.json',{'companion':{'sinks':{'modelOut':{'matches':1}}}})
        self.assertEqual(score(self.p)['p6'],'FAIL')
    def test_single_stop_rows_do_not_prove_a_task(self):
        self.put('origin.jsonl',{'event':'stop','seq':1,'arrival':0,'write':0,'scope':'B'})
        self.assertEqual(score(self.p)['task'],'INCOMPLETE')
    def test_confirmed_visible_recents_is_fail(self):
        self.put('observed-sinks.json',{'owner_page_visible_in_recents':True})
        self.assertEqual(score(self.p)['p6'],'FAIL')
    def test_broken_sequence_incomplete(self):
        self.put('origin.jsonl',{'event':'stop','seq':4,'arrival':0,'write':0})
        self.assertEqual(score(self.p)['task'],'INCOMPLETE')
