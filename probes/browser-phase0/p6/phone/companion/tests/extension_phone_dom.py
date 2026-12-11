#!/usr/bin/env python3
"""Phone P6 extension: rendered loopback fixtures, with a doubled native Gecko Port.

Run from p6/phone: P6_CHROMIUM=/path/to/chromium python3 -B companion/tests/extension_phone_dom.py -v.
Requires Playwright and a local Chromium; uses neither a model nor any real account.
"""
import hashlib
import importlib.util
import secrets
import unittest
from pathlib import Path

P6 = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('published_dom_fixture',
                                              P6 / 'companion/tests/extension_dom.py')
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)

# A shallow test subclass reuses the seven earlier tests but exercises the phone
# assets, not the old extension. Keep Chromium and the actual Python HTTP origin;
# mock only the native port furniture as in the earlier tests.
ASSETS = P6 / 'phone/companion/src/main/assets/p6-extension'
CONTENT = [ASSETS / name for name in ('safe.js', 'witness.js', 'login.js', 'operator_login.js')]
fixture.SCRIPTS = (fixture.WIRE + "\naddEventListener('DOMContentLoaded',()=>{\n" +
                   '\n'.join(path.read_text() for path in CONTENT) + '\n},{once:true});')
DOMAIN = b'p6-phone-marker/v1\n'


class PhoneDOM(fixture.DOM):
    def marker_wire(self):
        self.p.wait_for_function('__p6Ports.p6login?.out.length === 1')
        return self.p.evaluate('''() => ({
            names:Object.keys(__p6Ports),
            out:__p6Ports.p6login.out[0],
            receivesNativeCommands:!!__p6Ports.p6login.recv
        })''')

    def login(self):
        self.nav('dispatch')
        self.assertEqual(self.r.trial.denied, 1)
        self.nav('login')
        self.operator_login()
        self.p.wait_for_url(self.base+'marker')
        auth = self.marker_wire()
        self.assertEqual(self.r.trial.issued, 1)
        self.assertEqual(self.r.trial.logins, 1)
        self.assertEqual(auth['names'], ['p6login'])
        self.assertFalse(auth['receivesNativeCommands'])
        issued = self.r.trial
        self.assertTrue(issued.marker is not None)
        expected = hashlib.sha256(DOMAIN+b'\n'.join(field.encode('utf-8') for field in
                                   (issued.id, issued.account, issued.marker))).hexdigest()
        # Do not dump either the raw values or their proof in assertion output.
        self.assertTrue(auth['out'] ==
            {'kind':'auth','verified':True,'signedOut':False,'proof':expected})
        return auth['out']['proof']

    def operator_login(self):
        self.p.wait_for_function('__p6Ports.p6signin?.out.length === 1')
        self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), ['p6signin'])
        self.assertEqual(self.p.evaluate('__p6Ports.p6signin.out'), [{'kind':'ready'}])
        self.p.evaluate("""() => {
            const port = __p6Ports.p6signin; port.recv({kind:'press'}); port.recv({kind:'press'});
        }""")

    def test_fixture_operator_refuses_wrong_form_before_or_after_ready(self):
        endpoint = self.base+'login'
        self.nav('login')
        self.p.wait_for_function('__p6Ports.p6signin?.out.length === 1')
        self.p.evaluate("""() => {
            const real = document.querySelector('form');
            const port = __p6Ports.p6signin;
            const old = real.getAttribute('action');
            real.action = '/client-witness-denied';
            port.recv({kind:'press'});
            real.setAttribute('action', old);
            port.recv({kind:'press'});
        }""")
        self.assertEqual(self.p.evaluate('__p6Ports.p6signin.out'), [{'kind':'ready'},{'kind':'refused'}])
        self.assertEqual(self.r.trial.logins, 0)
        candidate = fixture.origin.page('P6 fixture login',
            '<h1>Fixture login</h1><p>fixture-01234567</p><form method="post" action="/wrong">'
            '<button name="intent" value="use-fixture">Sign in to the fixture</button></form>')
        self.p.route(endpoint, lambda r: r.fulfill(content_type='text/html', body=candidate))
        self.p.reload(wait_until='load')
        self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])
        self.assertEqual(self.r.trial.logins, 0)

    def test_fixture_operator_requires_current_page_and_typed_command(self):
        self.nav('login')
        self.p.wait_for_function('__p6Ports.p6signin?.out.length === 1')
        self.p.evaluate("""() => {
            const port = __p6Ports.p6signin;
            port.recv({kind:'press', action:'https://not-a-fixture.invalid/'});
            window.dispatchEvent(new PageTransitionEvent('pagehide'));
            port.recv({kind:'press'});
        }""")
        self.assertEqual(self.p.evaluate('__p6Ports.p6signin.out'), [{'kind':'ready'}])
        self.assertEqual(self.r.trial.logins, 0)
        self.p.goto('about:blank')
        self.nav('login#wrong')
        self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])

    def test_private_is_one_way_class_only_witness_even_on_mixed_view(self):
        sig,rec = secrets.token_hex(16),secrets.token_hex(16)
        for phase in ('login','mixed'):
            url = 'http://127.0.0.2:18766/private/'+phase
            html=(f'<h1>Private</h1><p id="recovery">Recovery code: REC-{rec}</p>'+
                  (f'<p id="otp">One-time code: {secrets.randbelow(100000000):08}</p>' if phase=='login' else '')+
                  f'<a id="signed" href="/private/signed?sig={sig}">Private link</a>')
            self.p.route(url,lambda r:r.fulfill(content_type='text/html',body=html))
            self.p.goto(url,wait_until='load')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'),['p6private'])
            self.assertTrue(self.p.evaluate('__p6Ports.p6private.recv===null'))
            self.assertEqual(self.p.evaluate('__p6Ports.p6private.out'),
                [{'kind':'witness','link':True,'otp':phase=='login','recovery':True}])
        self.assertEqual(self.r.trial.denied,0)

    def test_preflight_signed_out_and_fresh_authenticated_render_digest(self):
        response = self.p.goto(self.base+'marker', wait_until='load')
        self.assertEqual(response.status, 401)
        self.assertEqual(response.headers['cache-control'], 'no-store')
        denied = self.marker_wire()
        self.assertEqual(denied['names'], ['p6login'])
        self.assertFalse(denied['receivesNativeCommands'])
        self.assertTrue(denied['out'] == {'kind':'auth','signedOut':True,'verified':False})
        self.assertEqual(self.r.trial.markers, 0)
        self.assertEqual(self.r.trial.denied, 1)
        # Continue from the already checked marker denial rather than the inherited
        # helper's different protected route, to mirror the actual phone flow.
        self.nav('login')
        self.operator_login()
        self.p.wait_for_url(self.base+'marker')
        first = self.marker_wire()
        self.assertEqual(self.r.trial.issued, 1)
        self.assertEqual(self.r.trial.logins, 1)
        self.assertEqual(self.r.trial.markers, 1)
        self.nav('marker')
        second = self.marker_wire()
        self.assertEqual(self.r.trial.issued, 1)
        self.assertEqual(self.r.trial.logins, 1)
        self.assertEqual(self.r.trial.markers, 2)
        self.assertTrue(first['out']['proof'] != second['out']['proof'])
        issued = self.r.trial
        check = hashlib.sha256(DOMAIN+b'\n'.join(s.encode() for s in
                                (issued.id,issued.account,issued.marker))).hexdigest()
        self.assertTrue(second['out'] ==
            {'kind':'auth','signedOut':False,'verified':True,'proof':check})

    def test_unknown_marker_structure_values_and_invisible_markup_are_not_witnesses(self):
        account = 'fixture-'+secrets.token_hex(4)
        marker = secrets.token_hex(6)
        heading = '<h1>Signed in</h1>'
        a = f'<p id="account">{account}</p>'
        m = f'<p id="marker">{marker}</p>'
        clean = heading+a+m
        variants = [
            ('Signed in', clean, True),                    # even correctly shaped agent-enrolled main
            ('Signed in', clean+'<p>unexpected text</p>', False),
            ('Signed in', clean.replace(a, a.replace('id', 'hidden id')), False),
            ('Signed in', clean.replace(m, m.replace(marker, ' '+marker)), False),
            ('Signed in', clean.replace(m, m.replace(marker, marker.upper()+'ZZ')), False),
            ('Signed in', heading+m+a, False),            # known tags in wrong field order
            ('Signed out', clean, False),                 # title disagrees with signed-in page
            ('Signed out', '<h1>Signed out</h1>'+m, False),
        ]
        endpoint = self.base+'marker'
        # Give any digest that could be started a deterministic opportunity to settle;
        # we assert there is no p6login port, not merely that no value was returned.
        for title, body, enrollment in variants:
            payload = fixture.origin.page(title, body, enrollment)
            self.p.route(endpoint, lambda r: r.fulfill(content_type='text/html', body=payload))
            self.p.goto(endpoint, wait_until='load')
            self.p.evaluate('''() => new Promise(resolve => requestAnimationFrame(
                () => requestAnimationFrame(resolve)))''')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])
            self.p.unroute(endpoint)

    def test_login_witness_rechecks_dom_after_async_proof(self):
        url = self.base+'marker'
        account,marker = 'fixture-'+secrets.token_hex(4),secrets.token_hex(6)
        payload = fixture.origin.page('Signed in', '<h1>Signed in</h1>'+
            f'<p id="account">{account}</p><p id="marker">{marker}</p>')
        self.p.route(url, lambda r: r.fulfill(content_type='text/html', body=payload))
        self.ctx.add_init_script(r'''(() => {
          if (!crypto.subtle) return;
          const subtle=crypto.subtle, original=subtle.digest.bind(subtle);
          subtle.digest=async(...args)=>{
            await new Promise(resolve=>{ window.__p6Later = resolve; });
            const answer=await original(...args);
            window.__p6Finished=true;
            return answer;
          };
        })();''')
        for edit in [
            "document.getElementById('marker').innerText='000000000000'",
            "document.getElementById('account').hidden=true",
            "window.dispatchEvent(new PageTransitionEvent('pagehide'))",
        ]:
            self.p.goto(url, wait_until='load')
            self.p.wait_for_function('typeof window.__p6Later === "function"')
            self.p.evaluate(edit)
            self.p.evaluate('__p6Later()')
            self.p.wait_for_function('window.__p6Finished === true')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])

    def test_login_witness_never_connects_on_other_port_query_fragment_or_subframe(self):
        sample=fixture.origin.page('Signed out','<h1>Signed out</h1>')
        for loc in (
            self.base+'marker?q=unapproved',
            self.base+'marker#unapproved',
            self.base+'login',
            self.base.replace(':8765', ':8766')+'marker',
        ):
            self.p.route(loc.split('#')[0], lambda r: r.fulfill(content_type='text/html', body=sample))
            self.p.goto(loc, wait_until='load')
            self.assertEqual(self.p.evaluate('Object.keys(__p6Ports)'), [])
        url=self.base+'marker'
        self.p.route(url,lambda r:r.fulfill(content_type='text/html',body=sample))
        self.p.set_content('<iframe></iframe>')
        with self.p.expect_event('framenavigated'):
            self.p.locator('iframe').evaluate('(el,url)=>{el.src=url}',url)
        frame=self.p.frames[-1]; frame.wait_for_load_state('load')
        self.assertEqual(frame.evaluate('Object.keys(__p6Ports)'), [])


if __name__=='__main__': unittest.main()
