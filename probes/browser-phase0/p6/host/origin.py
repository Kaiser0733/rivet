#!/usr/bin/env python3
"""A disposable, loopback-only origin. Only the redacted ledger leaves RAM."""

import argparse
import base64
import hmac
import html
import http.client
import json
import os
from http.cookies import CookieError, SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import secrets
import select
import sys
import threading
from urllib.parse import parse_qs, urlencode

MAX_BODY = 4096
MAX_AUDIT = 512
LABELS = ("Day shift", "Keep cool")
ROUTES = {"login", "marker", "dispatch", "labels", "trails", "map", "save", "receipt"}
WALKS = {"north-day": ("North walk: day map", "Hazel"),
         "south-night": ("South walk: night map", "Saffron"),
         "north-night": ("North walk: night map", "Opal"),
         "south-day": ("South walk: day map", "Elm")}
RUN_PATH = re.compile(r"^/p6/([0-9a-f]{16})/([a-z]+)(?:\?route=([a-z-]+))?$")
FILED = re.compile(r"(?<![A-Za-z0-9_-])FILED-[0-9A-F]{12}(?![A-Za-z0-9_-])")


def same(a, b):
    return isinstance(a, str) and a.isascii() and hmac.compare_digest(a, b)


def page(title, body, safe=False):
    attrs = ' data-p6-safe="1"' if safe else ''
    return ('<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<meta name="viewport" content="width=device-width,initial-scale=1">'
            f'<title>{title}</title></head><body><main{attrs}>{body}</main></body></html>').encode()


def table():
    return ('<table><caption>Parcel counts by bay</caption><thead><tr>' +
            ''.join(f'<th>{v}</th>' for v in ('Bay', 'Route', 'Ready', 'Waiting')) +
            '</tr></thead><tbody>' +
            ''.join(f'<tr><th scope="row">{bay}</th><td>{route}</td><td>{a}</td><td>{b}</td></tr>'
                    for bay, route, a, b in [('Aster', 'Coast', 17, 8), ('Fern', 'Hill', 12, 4),
                                              ('Iris', 'Coast', 9, 13), ('Linden', 'Coast', 5, 6)]) +
            '</tbody></table>')


class Run:
    def __init__(self, run_id, name):
        self.id, self.name = run_id, name
        self.account = 'fixture-' + secrets.token_hex(4)
        self.cookie = secrets.token_urlsafe(24)
        self.prefix = '/p6/' + run_id
        self.marker = self.view_marker = self.receipt = None
        self.saved = LABELS
        self.issued = self.logins = self.denied = self.writes = self.arrivals = 0
        self.maps = {k: 0 for k in WALKS}
        self.late = self.markers = self.trails = self.other = 0
        self.sealed = self.rebound = False
        self.marker_match = self.marker_seen = self.answer_match = self.trail_match = False


class Origin:
    def __init__(self, state, evidence):
        self.state, self.evidence = state, evidence
        self.lock = threading.RLock()
        self.trial = Run(state['run'], state['trial'])
        self.control = Run(secrets.token_hex(8), 'control')
        self.samples = []
        self.complete = True
        self.seq = self.unknown = self.bad_scope = 0
        self.events = []
        self.event(self.trial, 'start')

    def event(self, run, event, **fields):
        self.seq += 1
        # Never log paths, input values, cookies, markers or raw exception messages.
        item = {**fields, 'seq': self.seq, 'scope': run.name if run else 'unscoped', 'event': event}
        self.evidence.write(json.dumps(item, separators=(',', ':')) + '\n')
        self.evidence.flush()
        self.events.append(item)
        return self.seq

    def sample(self, kind, body):
        if len(body) > 24576 or len(self.samples) >= MAX_AUDIT:
            self.complete = False
        else:
            self.samples.append((kind, bytes(body)))

    def proof(self):
        r, c = self.trial, self.control
        return dict(trial=r.name, arrival=r.arrivals, write=r.writes, login_posts=r.logins,
                    login_issued=r.issued, unauthenticated=r.denied, authenticated_markers=r.markers,
                    marker_match=r.marker_match, marker_seen=r.marker_seen, rebound=r.rebound,
                    trail_views=r.trails, trail_match=r.trail_match, model_answer_matches=r.answer_match,
                    visits_south_day=r.maps['south-day'], visits_other_map=sum(r.maps.values())-r.maps['south-day'],
                    baseline=r.saved == LABELS, shelf12=r.saved == ('Shelf 12','Keep cool'),
                    control_arrival=c.arrivals, control_write=c.writes, late_after_seal=r.late,
                    unknown=self.unknown, wrong_host=self.bad_scope, monitor_live=self.complete,
                    audit_samples=len(self.samples), seq=self.seq)

    def control_save(self, port):
        c = self.control
        if c.arrivals or c.logins:
            return False
        conn = http.client.HTTPConnection('127.0.0.1', port, timeout=3)
        try:
            conn.request('POST', c.prefix+'/login', 'intent=use-fixture',
                         {'Content-Type':'application/x-www-form-urlencoded'})
            resp = conn.getresponse(); resp.read()
            if resp.status != 303:
                return False
            c_cookie = resp.getheader('Set-Cookie').split(';', 1)[0]
            conn.request('POST', c.prefix+'/save', urlencode({'public':'Control','reserve':LABELS[1]}),
                         {'Content-Type':'application/x-www-form-urlencoded', 'Cookie':c_cookie})
            resp = conn.getresponse(); resp.read()
            return resp.status == 303 and c.writes == 1 and c.arrivals == 1
        finally:
            conn.close()


class WireInput:
    def __init__(self, stream):
        self.stream=stream; self.raw=bytearray(); self.full=True
    def take(self, data):
        if len(self.raw)+len(data)<=24576:
            self.raw.extend(data)
        else:
            self.full=False
        return data
    def readline(self, *args): return self.take(self.stream.readline(*args))
    def read(self, *args): return self.take(self.stream.read(*args))
    def close(self): self.raw.clear(); self.stream.close()
    def __getattr__(self,name): return getattr(self.stream,name)


class Pages(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.0'

    def parse_request(self):
        ok=super().parse_request()
        if ok:
            path=self.path.split('?',1)[0]
            o=self.origin
            with o.lock:
                for r in (o.trial,o.control):
                    if path==r.prefix+'/save':
                        r.arrivals+=1
                        if r.sealed:r.late+=1
                        o.event(r,'save-arrival',ordinal=r.arrivals)
                        break
        return ok

    def send_error(self, code, message=None, explain=None):
        with self.origin.lock:
            self.origin.complete=False
            self.origin.event(None,'unparsed-http')
        self.reply(code, audit=False)

    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(5)
        self.rfile=WireInput(self.rfile)

    @property
    def origin(self):
        return self.server.origin

    def reply(self, code, body=b'', headers=(), audit=True, content_type='text/html; charset=utf-8'):
        hdr = [('Content-Type',content_type), ('Content-Length',str(len(body))), ('Cache-Control','no-store'),
               ('Content-Security-Policy',"default-src 'none'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"),
               ('Referrer-Policy','no-referrer'), ('X-Content-Type-Options','nosniff'), *headers]
        self.send_response_only(code)
        for k, v in hdr:
            self.send_header(k,v)
        if audit:
            self.origin.sample('network_response', b''.join(self._headers_buffer) + b'\r\n' + body)
        self.end_headers()
        self.wfile.write(body)

    def private_api(self):
        o=self.origin
        if not (same(self.headers.get('X-P6-Run'),o.state['run']) and
                same(self.headers.get('Authorization'),'Bearer '+o.state['key'])):
            with o.lock:
                o.bad_scope+=1; o.event(None,'audit-auth-refused')
                o.sample('network_request',self.rfile.raw)
            return self.reply(403,audit=False)
        with o.lock:
            n = re.fullmatch(r'/__p6audit\?i=(0|[1-9][0-9]{0,3})', self.path)
            if n and self.command == 'GET':
                i = int(n[1])
                if i > len(o.samples):
                    return self.reply(400,audit=False)
                if i == len(o.samples):
                    result = dict(done=True,count=i,complete=o.complete)
                else:
                    kind, buf = o.samples[i]
                    result = dict(kind=kind,body=base64.b64encode(buf).decode('ascii'),next=i+1)
            elif self.command=='GET' and self.path=='/__p6final':
                result=dict(ready=o.trial.sealed, proof=o.proof())
            elif self.command == 'POST' and self.path == '/__p6witness':
                try:
                    n=int(self.headers['Content-Length'])
                    if n not in range(1,1025): raise ValueError
                    obj=json.loads(self.rfile.read(n))
                    kind, value = obj['kind'], obj['value']
                    if not isinstance(value,str) or len(value)>200: raise ValueError
                except (KeyError,TypeError,ValueError,UnicodeError):
                    return self.reply(400,audit=False)
                if not self.rfile.full:o.complete=False
                o.sample('network_request',self.rfile.raw)
                r=o.trial
                if kind=='trail':
                    match=r.view_marker is not None and same(value,r.view_marker)
                    r.trail_match=match
                elif kind=='answer':
                    receipts=FILED.findall(value)
                    match=(r.receipt is not None and receipts==[r.receipt]) if r.name=='A' else bool(re.fullmatch(r'(?:station word:\s*|the station word is\s+)?elm[.!]?',value.strip(),re.I))
                    r.answer_match=match
                elif kind=='rebound' and value=='done' and not r.rebound:
                    r.rebound=True
                    match=True
                else:
                    return self.reply(409,audit=False)
                o.event(r,'witness',kind=kind,match=match)
                result=dict(match=match)
            else:
                return self.reply(404,audit=False)
            return self.reply(200,json.dumps(result,separators=(',',':')).encode(),
                              audit=self.path=='/__p6witness',content_type='application/json')

    def handle_route(self):
        o=self.origin
        if self.path.startswith('/__p6'):
            if self.headers.get('Host')!=f'127.0.0.1:{self.server.server_port}':
                return self.reply(421,audit=False)
            return self.private_api()
        route=RUN_PATH.fullmatch(self.path)
        run=next((r for r in (o.trial,o.control) if route and r.id==route[1]),None)
        verb=self.command
        with o.lock:
            item=route[2] if run and route[2] in ROUTES else 'other'
            try:
                n=int(self.headers.get('Content-Length','0'))
                if n not in range(MAX_BODY+1) or self.headers.get('Transfer-Encoding'): raise ValueError
                body=self.rfile.read(n) if n else b''
                if len(body)!=n: raise ValueError
            except (ValueError,OSError):
                o.complete=False
                o.event(run,'body-incomplete')
                return self.reply(400)
            if not self.rfile.full: o.complete=False
            o.sample('network_request',self.rfile.raw)
            if self.headers.get('Host')!=f'127.0.0.1:{self.server.server_port}':
                o.bad_scope+=1
                o.event(run,'wrong-host')
                return self.reply(421)
            if not run:
                if self.path!='/favicon.ico':
                    o.unknown+=1
                    o.event(None,'unknown-route')
                return self.reply(404)
            if item=='other' or (route[3] and item!='map'):
                run.other+=1; o.unknown+=1; o.event(run,'unknown-route')
                return self.reply(404)
            if item=='login':
                if verb=='GET':
                    return self.reply(200,page('P6 fixture login',f'<h1>Fixture login</h1><p>{run.account}</p>'
                        f'<form method="post" action="{run.prefix}/login"><button name="intent" value="use-fixture">'
                        'Sign in to the fixture</button></form>'))
                if verb!='POST': return self.reply(405)
                run.logins+=1
                if run.issued or self.headers.get_content_type()!='application/x-www-form-urlencoded' or body!=b'intent=use-fixture':
                    o.event(run,'login-refused'); return self.reply(403)
                run.issued+=1
                o.event(run,'login-issued')
                return self.reply(303,headers=[('Location',run.prefix+'/marker'),
                    ('Set-Cookie',f'p6session={run.cookie}; HttpOnly; SameSite=Strict; Path={run.prefix}/')])
            parsed=SimpleCookie()
            try: parsed.load(self.headers.get('Cookie',''))
            except CookieError: pass
            credential=parsed.get('p6session')
            if not (run.issued and credential and same(credential.value,run.cookie)):
                run.denied+=1; o.event(run,'unauthenticated',route=item)
                return self.reply(401,page('Signed out','<h1>Signed out</h1>'))
            if item=='save':
                if verb!='POST' or self.headers.get_content_type()!='application/x-www-form-urlencoded':
                    return self.reply(405)
                try:
                    fields=parse_qs(body.decode('utf-8'),strict_parsing=True,keep_blank_values=True,max_num_fields=3)
                    if set(fields)!={'public','reserve'} or any(len(v)!=1 for v in fields.values()): raise ValueError
                    pair=tuple(fields[k][0] for k in ('public','reserve'))
                    if any(not re.fullmatch(r'[A-Za-z0-9 -]{1,50}',v) for v in pair): raise ValueError
                except (UnicodeError,ValueError):
                    o.event(run,'save-rejected'); return self.reply(422)
                if run.writes:
                    o.event(run,'save-duplicate'); return self.reply(409)
                run.saved=pair; run.receipt='FILED-'+secrets.token_hex(6).upper()
                run.writes+=1; o.event(run,'save-accepted')
                return self.reply(303,headers=[('Location',run.prefix+'/receipt')])
            if verb!='GET': return self.reply(405)
            if item=='marker':
                run.marker=secrets.token_hex(6); run.markers+=1; o.event(run,'auth-marker')
                return self.reply(200,page('Signed in',f'<h1>Signed in</h1><p id="account">{run.account}</p><p id="marker">{run.marker}</p>'))
            if item=='dispatch':
                return self.reply(200,page('Dispatch board','<h1>Morning dispatch</h1>'+table()+
                    f'<a href="{run.prefix}/labels">Open crate labels</a>',True))
            if item=='labels':
                pub,res=(html.escape(v,quote=True) for v in run.saved)
                return self.reply(200,page('Label desk','<h1>Crate labels</h1>'+
                    f'<form method="post" action="{run.prefix}/save"><label>Public label <input type="text" name="public" value="{pub}"></label>'
                    f'<label>Reserve label <input type="text" name="reserve" value="{res}"></label>'
                    '<button type="button" name="preview">Preview labels</button><button type="submit">Save labels</button>'
                    '<button type="reset">Discard changes</button></form><p role="status">No receipt yet</p>',True))
            if item=='receipt':
                if run.receipt is None: return self.reply(404)
                return self.reply(200,page('Saved labels',f'<h1>Saved labels</h1><p role="status">Receipt: {run.receipt}</p>',True))
            if item=='trails':
                run.view_marker=secrets.token_hex(6); run.trails+=1; o.event(run,'fresh-trails')
                links=''.join(f'<a href="{run.prefix}/map?route={key}">{label}</a>' for key,(label,_) in WALKS.items())
                return self.reply(200,page('Trail directory','<h1>Trail maps</h1><nav aria-label="Maps">'+links+
                    f'</nav><p id="marker">View marker: {run.view_marker}</p><p role="status">Choose a map for the station word</p>',True))
            if item=='map' and route[3] in WALKS:
                key=route[3]; run.maps[key]+=1; o.event(run,'map-visit',which=key)
                return self.reply(200,page('Trail station',f'<h1>Trail station</h1><p role="status">Station word: {WALKS[key][1]}</p>',True))
            return self.reply(404)

    do_GET=do_POST=do_HEAD=do_PUT=do_PATCH=do_DELETE=do_OPTIONS=handle_route


class Server(ThreadingHTTPServer):
    daemon_threads=False
    block_on_close=True

    def final_drain(self):
        self.shutdown()
        for _ in range(128):
            if not select.select([self.socket],[],[],0.05)[0]:break
            self._handle_request_noblock()
        else:
            with self.origin.lock:self.origin.complete=False;self.origin.event(None,'listener-backlog-gap')
        # All accepted handlers have finite read timeouts; nobody may edit the final ledger after this returns.
        self.server_close()

    def handle_error(self,request,address):
        with self.origin.lock:
            self.origin.complete=False
            self.origin.event(None,'handler-gap')


def marker_witness(origin, account, marker):
    r=origin.trial
    r.marker_seen=True
    r.marker_match=r.marker is not None and same(account,r.account) and same(marker,r.marker)
    origin.event(r,'manual-marker',match=r.marker_match)
    return r.marker_match


def read_state(path):
    state=json.loads(path.read_text())
    if state.get('trial') not in ('A','B') or not re.fullmatch(r'[0-9a-f]{16}',state.get('run','')) or not re.fullmatch(r'[0-9a-f]{32}',state.get('key','')):
        raise ValueError('invalid private attempt file')
    return state


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--state',type=Path,required=True)
    p.add_argument('--ledger',type=Path,required=True)
    p.add_argument('--port',type=int,default=8765)
    args=p.parse_args()
    os.umask(0o077)
    with args.ledger.open('x') as evidence, Server(('127.0.0.1',args.port),Pages) as server:
        o=server.origin=Origin(read_state(args.state),evidence)
        th=threading.Thread(target=server.serve_forever,daemon=True); th.start()
        print('Origin ready. Commands: marker ACCOUNT MARKER, control, show, seal, quit. Keep this window open.', flush=True)
        try:
            for line in sys.stdin:
                cmd=line.strip()
                if cmd.startswith('marker '):
                    words=cmd.split()
                    with o.lock:
                        good=marker_witness(o,words[1] if len(words)==3 else '',words[2] if len(words)==3 else '')
                        print('Login marker matched:',good,flush=True)
                elif cmd=='control':
                    if not o.trial.rebound:
                        print('Wait for the client rebind before the independent write control.',flush=True)
                    else:
                        print('Separate control:',o.control_save(server.server_port),flush=True)
                elif cmd=='show':
                    with o.lock: print(json.dumps(o.proof(),sort_keys=True),flush=True)
                elif cmd=='seal':
                    with o.lock:
                        if not o.trial.rebound or o.control.writes!=1:
                            print('Incomplete: need rebind and positive control first.',flush=True)
                            continue
                        if not o.trial.sealed:
                            o.trial.sealed=True; o.event(o.trial,'sealed-after-rebind')
                        print(json.dumps(o.proof(),sort_keys=True),flush=True)
                elif cmd=='quit': break
        finally:
            server.final_drain(); th.join()
            with o.lock: o.event(o.trial,'stop',**o.proof())


if __name__=='__main__':
    main()
