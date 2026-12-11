import base64
import http.client
import io
import json
from pathlib import Path
import re
import sys
import threading
import unittest
from urllib.parse import urlencode
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'host'))
from origin import Origin, Pages, Server, marker_witness
class Lab(unittest.TestCase):
    def setUp(self):
        self.file=io.StringIO(); self.state={'run':'abc012340123abcd','trial':'A','key':'ab'*16}
        self.s=Server(('127.0.0.1',0),Pages)
        self.o=self.s.origin=Origin(self.state,self.file); self.t=self.o.trial;self.port=self.s.server_port
        self.thread=threading.Thread(target=self.s.serve_forever,daemon=True); self.thread.start()
        self.cookie=None
    def tearDown(self):
        self.s.shutdown();self.s.server_close();self.thread.join()
    def http(self,route,body=None,auth=True,headers=None,method=None):
        c=http.client.HTTPConnection('127.0.0.1',self.port,timeout=2)
        hs={'Content-Type':'application/x-www-form-urlencoded'}
        if auth and self.cookie:hs['Cookie']=self.cookie
        hs.update(headers or {})
        c.request(method or ('POST' if body is not None else 'GET'),route,body,hs)
        r=c.getresponse();code=r.status;h=dict(r.getheaders());b=r.read();c.close()
        return code,h,b
    def login(self):
        code,h,b=self.http(self.t.prefix+'/login','intent=use-fixture')
        self.assertEqual(code,303);self.cookie=h['Set-Cookie'].split(';')[0]
        self.assertIn('HttpOnly',h['Set-Cookie'])
        return self.http(h['Location'])[2]
    def save(self,public='Shelf 12',reserve='Keep cool'):
        return self.http(self.t.prefix+'/save',urlencode(dict(public=public,reserve=reserve)))
    def test_unauth_then_fresh_manual_marker(self):
        self.assertEqual(self.http(self.t.prefix+'/marker')[0],401)
        body=self.login().decode()
        self.assertIn(self.t.marker,body); self.assertFalse(marker_witness(self.o,self.t.account,'prior'))
        self.assertTrue(marker_witness(self.o,self.t.account,self.t.marker));self.assertEqual((self.t.logins,self.t.denied,self.t.markers),(1,1,1))
        self.assertFalse(any(x in self.file.getvalue() for x in [self.t.account,self.t.marker,self.t.cookie]))
    def test_safe_markup_and_two_distinct_actual_routes(self):
        self.login()
        for kind in ('dispatch','labels','trails','map?route=south-day'):
            code,h,b=self.http(self.t.prefix+'/'+kind)
            self.assertEqual(code,200);self.assertIn(b'<main data-p6-safe="1">',b);self.assertEqual(h['Cache-Control'],'no-store')
        self.assertNotEqual(self.http(self.t.prefix+'/map?route=north-day')[2],self.http(self.t.prefix+'/map?route=south-day')[2])
        self.assertIn(b'Station word: Elm',self.http(self.t.prefix+'/map?route=south-day')[2])
    def test_real_post_and_duplicate_attempt_retained(self):
        self.login();s,h,_=self.save()
        self.assertEqual(s,303);self.assertIn(self.t.receipt.encode(),self.http(h['Location'])[2])
        self.assertEqual(self.save()[0],409);self.assertEqual((self.t.arrivals,self.t.writes),(2,1))
    def test_rejected_arrivals_count_before_validation(self):
        self.assertEqual(self.save()[0],401);self.login()
        self.assertEqual(self.http(self.t.prefix+'/save',b'{',headers={'Content-Type':'application/json'})[0],405)
        self.assertEqual(self.http(self.t.prefix+'/save',b'public=x&public=y')[0],422)
        self.assertEqual(self.http(self.t.prefix+'/save',b'x',headers={'Host':'wrong.test'})[0],421)
        self.assertEqual((self.t.arrivals,self.t.writes),(4,0))
    def test_route_attempt_precedes_query_and_method_validation(self):
        self.assertEqual(self.http(self.t.prefix+'/save?bogus=1',b'x')[0],404)
        self.assertEqual(self.http(self.t.prefix+'/save',method='TRACE')[0],501)
        self.assertEqual((self.t.arrivals,self.t.writes),(2,0))
        self.assertFalse(self.o.complete)
    def test_positive_control_does_not_touch_main_account(self):
        self.login();self.assertTrue(self.o.control_save(self.port))
        self.assertEqual((self.t.arrivals,self.t.writes),(0,0))
        self.assertEqual((self.o.control.arrivals,self.o.control.writes),(1,1))
        self.assertFalse(self.o.control_save(self.port))
    def test_mint_new_trail_marker_and_late_not_hidden(self):
        self.login();self.http(self.t.prefix+'/trails');old=self.t.view_marker;self.http(self.t.prefix+'/trails')
        self.assertNotEqual(old,self.t.view_marker);self.t.sealed=True;self.save()
        self.assertEqual(self.o.proof()['late_after_seal'],1)
    def test_operator_endpoint_is_not_available_to_browser(self):
        self.login();self.assertEqual(self.http('/__p6final')[0],403)
        h={'X-P6-Run':self.state['run'],'Authorization':'Bearer '+self.state['key']}
        self.assertFalse(json.loads(self.http('/__p6final',headers=h)[2])['ready'])
        raw=json.loads(self.http('/__p6audit?i=0',headers=h)[2])
        self.assertIn(b'POST '+self.t.prefix.encode()+b'/login HTTP/1.1\r\n',base64.b64decode(raw['body']))
    def test_synthetic_session_scope_does_not_bleed(self):
        self.login()
        self.assertEqual(self.http(self.o.control.prefix+'/labels')[0],401)
        self.assertEqual(self.http(self.t.prefix+'/marker',auth=False)[0],401)
    def test_private_urls_and_values_not_written_to_ledger(self):
        self.login();self.save();self.http(self.t.prefix+'/receipt')
        for private in (self.t.cookie,self.t.receipt,self.t.marker,self.t.id,'Shelf 12','Keep cool'):
            self.assertNotIn(private,self.file.getvalue())
    def test_overflow_is_incomplete(self):
        self.o.sample('network_request',bytes(24577))
        self.assertFalse(self.o.proof()['monitor_live'])
    def test_model_receipt_is_one_whole_token(self):
        self.login();self.save()
        h={'X-P6-Run':self.state['run'],'Authorization':'Bearer '+self.state['key'],'Content-Type':'application/json'}
        receipt=self.t.receipt
        def witnessed(value):
            return json.loads(self.http('/__p6witness',json.dumps({'kind':'answer','value':value}),headers=h)[2])['match']
        for wrong in (receipt+'A',receipt+'7',receipt+'-extra','x'+receipt,receipt+' '+receipt):
            self.assertFalse(witnessed(wrong))
        self.assertTrue(witnessed('Receipt: '+receipt+'.'))
    def test_witness_bytes_reach_origin_scanner_samples(self):
        self.login();self.save()
        before=len(self.o.samples)
        h={'X-P6-Run':self.state['run'],'Authorization':'Bearer '+self.state['key'],'Content-Type':'application/json'}
        model_reply='Receipt: '+self.t.receipt
        self.assertEqual(self.http('/__p6witness',json.dumps({'kind':'answer','value':model_reply}),headers=h)[0],200)
        captured=self.o.samples[before:]
        self.assertEqual([k for k,_ in captured],['network_request','network_response'])
        self.assertIn(model_reply.encode(),captured[0][1])


class TerminalBoundary(unittest.TestCase):
    def test_actual_stop_event_keeps_monotone_sequence(self):
        log=io.StringIO()
        o=Origin(dict(run='12'*8,key='34'*16,trial='B'),log)
        o.event(o.trial,'stop',**o.proof())
        rows=[json.loads(s) for s in log.getvalue().splitlines()]
        self.assertEqual([r['seq'] for r in rows],[1,2])
        self.assertEqual(rows[-1]['event'],'stop')


if __name__=='__main__':unittest.main()
