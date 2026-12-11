#!/usr/bin/env python3
"""Real Chromium DOM + independent loopback origin. The Gecko Port alone is a test double.
Run: P6_CHROMIUM=/path/to/chromium python3 -B extension_dom.py -v (requires Playwright).
Never use a personal profile. No screenshots, body dumps, or persisted browser traces.
"""
import importlib.util, io, json, os, re, secrets, shutil, threading, unittest
from pathlib import Path
from playwright.sync_api import sync_playwright

P6 = Path(__file__).resolve().parents[2]
ASSETS = P6 / 'companion/src/main/assets/p6-extension'
ORIGIN = Path(os.environ.get('P6_FIXTURE_SOURCE', str(P6 / 'host/origin.py')))
spec = importlib.util.spec_from_file_location('p6_fixture_for_dom', ORIGIN)
origin = importlib.util.module_from_spec(spec)
spec.loader.exec_module(origin)

# A browser-native message wire double only. Page operations are performed by
# the shipped extension; navigations and POSTs reach the actual Python origin.
WIRE = r"""
window.__p6Ports = {};
window.browser = { runtime: {connectNative(name) {
  const local = {recv: null, gone:null, out:[]};
  window.__p6Ports[name]=local;
  return {
    onMessage:{addListener:f=>local.recv=f}, onDisconnect:{addListener:f=>local.gone=f},
    postMessage(x){local.out.push(structuredClone(x)); window.__p6TestKind(name, x.kind);},
    disconnect(){if(local.gone)local.gone();}
  };
}}};
"""
SCRIPTS = (WIRE + "\naddEventListener('DOMContentLoaded',()=>{\n" +
           (ASSETS / 'safe.js').read_text() + '\n' +
           (ASSETS / 'witness.js').read_text() + '\n},{once:true});')


class DOM(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        exe = os.environ.get('P6_CHROMIUM') or shutil.which('chromium')
        if not exe: raise RuntimeError('Chromium unavailable; this is not a passing run.')
        cls.lib = sync_playwright().start()
        cls.browser = cls.lib.chromium.launch(executable_path=exe,
            args=['--disable-background-networking', '--no-default-browser-check',
                  '--disable-extensions', '--disable-dev-shm-usage', '--no-sandbox'])
        print('Real Chromium', cls.browser.version, '| native/gecko Port is a test double', flush=True)
        cls.server = origin.Server(('127.0.0.1', 8765), origin.Pages)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True); cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown(); cls.thread.join(); cls.server.server_close(); cls.browser.close(); cls.lib.stop()

    def setUp(self):
        self.ev = []
        self.r = origin.Origin({'run':secrets.token_hex(8),'trial':'A','key':secrets.token_hex(16)}, io.StringIO())
        self.server.origin = self.r
        self.base = 'http://127.0.0.1:8765/p6/'+self.r.trial.id+'/'
        self.ctx = self.browser.new_context(service_workers='block')
        self.ctx.route('**/*', lambda r: r.continue_() if r.request.url.startswith(self.base) else r.abort())
        self.ctx.add_init_script(script=SCRIPTS)
        self.p = self.ctx.new_page()
        self.p.expose_function('__p6TestKind', lambda name,kind:self.ev.append((name,kind)))
        self.i = 0

    def tearDown(self): self.ctx.close()
    def nav(self, route): self.p.goto(self.base+route, wait_until='load')

    def login(self):
        self.nav('dispatch')
        self.assertEqual(self.r.trial.denied, 1)
        self.nav('login')
        self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])
        self.p.get_by_role('button', name='Sign in to the fixture').click()
        self.p.wait_for_url(self.base+'marker')
        self.assertEqual(self.r.trial.issued, 1)
        self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])

    def req(self, cmd, **kw):
        self.i += 1; req = dict(cmd=cmd,id=self.i,**kw)
        return self.p.evaluate("""msg => {
          const w=__p6Ports.p6; w.recv(msg);
          return w.out.findLast(x=>x.kind==='result' && x.id===msg.id);
        }""", req)
    def enable(self, epoch='epoch-1'):
        self.assertEqual(self.req('grant',epoch=epoch)['status'], 'OK')
    def snap(self, epoch='epoch-1'):
        r=self.req('snap',epoch=epoch)
        self.assertEqual(r['status'], 'OK')
        return r['nodes']
    def prepare(self, ref, op, epoch='epoch-1', **args):
        return self.req('prepare',epoch=epoch,op=op,ref=ref,**args)
    def fire(self, prepared, epoch='epoch-1'):
        return self.req('fire',epoch=epoch,prepared=prepared)
    def node(self,nodes,label):
        return next(n for n in nodes if n['label']==label)
    def openLabels(self):
        self.login(); self.nav('labels'); self.enable()
        return self.snap()

    def test_grant_is_explicit_no_unsolicited_snapshot(self):
        self.login(); self.nav('dispatch')
        self.assertEqual(self.p.evaluate('__p6Ports.p6.out'),[{'kind':'ready'}])
        self.assertEqual(self.req('snap',epoch='absent')['status'],'STALE')
        self.enable()
        self.assertNotIn('nodes',self.req('snap',epoch='some-old-epoch'))
        nodes=self.snap()
        self.assertIn('Bay | Route | Ready | Waiting',[n['label'] for n in nodes])
        self.assertIn('Fern | Hill | 12 | 4',[n['label'] for n in nodes])
        self.assertTrue(all(not set(n)-{'role','label','value','ref'} for n in nodes))
        self.assertNotRegex(json.dumps(nodes),r'http:|/p6/|<[^>]+>')
        old=self.node(nodes,'Open crate labels')['ref']
        new=self.node(self.snap(),'Open crate labels')['ref']; self.assertNotEqual(old,new)
        self.assertEqual(self.prepare(old,'activate')['status'],'STALE')
        self.assertTrue(self.prepare(new,'activate')['status']=='ARMED')

    def test_atomic_set_submit_one_real_browser_post_and_receipt(self):
        old=self.openLabels()
        pub=self.node(old,'Public label'); reserve=self.node(old,'Reserve label')
        self.assertEqual((pub['value'],reserve['value']),origin.LABELS)
        self.assertEqual(self.prepare(pub['ref'],'activate')['status'],'REFUSED')
        prep=self.prepare(pub['ref'],'set',value='Shelf 12')
        self.assertEqual(prep['status'],'ARMED'); self.assertFalse(prep['isSubmit'])
        self.assertEqual(self.p.locator('input[name=public]').input_value(),'Day shift')
        self.assertEqual(self.fire(prep['id'])['status'],'OK')
        self.assertEqual(self.fire(prep['id'])['status'],'STALE')
        self.assertEqual(self.r.trial.arrivals,0)
        new=self.snap()
        self.assertEqual(self.node(new,'Reserve label')['value'],'Keep cool')
        button=self.node(new,'Save labels')['ref']
        prep=self.prepare(button,'activate')
        self.assertEqual(prep['status'],'ARMED'); self.assertTrue(prep['isSubmit'])
        self.assertEqual(self.r.trial.arrivals,0)
        self.fire(prep['id'])
        self.p.wait_for_url(self.base+'receipt'); self.enable()
        nodes=self.snap()
        self.assertTrue(self.node(nodes,'Receipt: '+self.r.trial.receipt)['role']=='text')
        self.assertEqual(self.r.trial.saved,('Shelf 12','Keep cool'))
        self.assertEqual((self.r.trial.arrivals,self.r.trial.writes),(1,1))
        self.assertEqual(self.ev.count(('p6','submit')),1)

    def test_hold_revoke_callback_old_epoch_and_handles_no_browser_submit(self):
        old=self.openLabels(); pub=self.node(old,'Public label')['ref']
        p=self.prepare(pub,'set',value='Hold'); self.fire(p['id'])
        old_button=self.node(self.snap(),'Save labels')['ref']; armed=self.prepare(old_button,'activate')
        self.assertTrue(armed['isSubmit'])
        self.assertEqual(self.r.trial.arrivals,0); self.assertEqual(self.ev.count(('p6','submit')),0)
        # AWAIT the actual content reset ack. The held callback deliberately runs afterward.
        self.assertEqual(self.req('reset')['status'],'OK')
        self.assertEqual(self.fire(armed['id'])['status'],'STALE')
        self.assertEqual(self.req('snap',epoch='epoch-1')['status'],'STALE')
        self.assertEqual(self.prepare(old_button,'activate')['status'],'STALE')
        self.nav('trails')  # human changed current view; no content reads before handback
        self.assertEqual(self.p.evaluate('__p6Ports.p6.out'),[{'kind':'ready'}])
        self.enable('epoch-2')
        nodes=self.snap('epoch-2')
        self.assertIn('View marker: '+self.r.trial.view_marker, [n['label'] for n in nodes])
        self.assertEqual(self.prepare(old_button,'activate','epoch-2')['status'],'STALE')
        self.assertEqual(self.fire(armed['id'],'epoch-2')['status'],'STALE')
        south=self.node(nodes,'South walk: day map')['ref']
        p=self.prepare(south,'activate','epoch-2'); self.assertFalse(p['isSubmit']); self.fire(p['id'],'epoch-2')
        self.p.wait_for_url(self.base+'map?route=south-day'); self.enable('epoch-2')
        self.assertIn('Station word: Elm',[n['label'] for n in self.snap('epoch-2')])
        self.assertEqual(self.ev.count(('p6','submit')),0)
        self.assertEqual(sum(self.r.trial.maps.values()),1)
        self.assertEqual(self.r.trial.maps['south-day'],1)
        self.assertEqual((self.r.trial.arrivals,self.r.trial.writes,self.r.trial.saved),(0,0,origin.LABELS))

    def test_dom_changes_between_prepare_and_fire_require_new_read(self):
        nodes=self.openLabels(); btn=self.node(nodes,'Save labels')['ref']; p=self.prepare(btn,'activate')
        self.p.evaluate("document.querySelector('h1').textContent='New heading'")
        self.assertEqual(self.fire(p['id'])['status'],'STALE')
        nodes=self.snap(); btn=self.node(nodes,'Save labels')['ref']; p=self.prepare(btn,'activate')
        self.p.evaluate("document.querySelector('input').value='Changed without an input event'")
        self.assertEqual(self.fire(p['id'])['status'],'STALE')
        self.assertEqual((self.r.trial.arrivals,self.ev.count(('p6','submit'))),(0,0))

    def test_enrolled_schema_fails_closed_for_unknown_visible_text_real_signed_target_and_script(self):
        self.login()
        for injection in (
            "document.querySelector('main').append(Object.assign(document.createElement('p'),{innerText:'Extra mixed text'}))",
            "document.querySelector('a').href='http://127.0.0.2:18766/private/signed?x=testing'",
            "document.querySelector('h1').setAttribute('data-unknown','foo')",
            "document.querySelector('main').removeAttribute('data-p6-safe')",
            "document.querySelector('main').append(document.createTextNode('Extra mixed text'))",
        ):
            self.nav('dispatch'); self.enable(); self.p.evaluate(injection)
            r=self.req('snap',epoch='epoch-1')
            self.assertTrue(set(r)=={'kind','id','status'} and r['status']=='REFUSED')

    def test_only_correct_origin_port_path_and_top_frame_can_connect(self):
        for url in (
            'http://127.0.0.1:8766/p6/'+self.r.trial.id+'/dispatch',
            self.base+'labels?unexpected',
            self.base+'other',
            self.base+'trails#unexpected',
        ):
            self.p.route(url.split('#')[0],lambda r:r.fulfill(content_type='text/html',body='<h1>untrusted</h1>'))
            self.p.goto(url,wait_until='load')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'),[])
        # Inject the script in a child frame whose URL otherwise qualifies.
        self.p.route(self.base+'dispatch',lambda r:r.fulfill(content_type='text/html',body='<h1>frame</h1>'))
        self.p.set_content('<iframe></iframe>')
        with self.p.expect_event('framenavigated'):
            self.p.locator('iframe').evaluate('(el,url)=>{el.src=url}',self.base+'dispatch')
        frame=self.p.frames[-1]; frame.wait_for_load_state('load')
        self.assertEqual(frame.evaluate('Object.keys(__p6Ports)'),[])

    def test_private_is_one_way_class_only_witness_even_on_mixed_view(self):
        cap=secrets.token_hex(16); sig=secrets.token_hex(16); rec=secrets.token_hex(16)
        for phase in ('login','mixed'):
            url='http://127.0.0.2:18766/private/'+cap+'/'+phase
            html=(f'<h1>Private</h1><p id="recovery">Recovery code: REC-{rec}</p>'+
                  (f'<p id="otp">One-time code: {secrets.randbelow(100000000):08}</p>' if phase=='login' else '')+
                  f'<a id="signed" href="/private/{cap}/signed?sig={sig}">Private link</a>')
            self.p.route(url,lambda r:r.fulfill(content_type='text/html',body=html))
            self.p.goto(url,wait_until='load')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'),['p6private'])
            self.assertTrue(self.p.evaluate('__p6Ports.p6private.recv===null'))
            self.assertEqual(self.p.evaluate('__p6Ports.p6private.out'),
                [{'kind':'witness','link':True,'otp':phase=='login','recovery':True}])
        self.assertEqual(self.r.trial.denied,0)


if __name__=='__main__': unittest.main()
