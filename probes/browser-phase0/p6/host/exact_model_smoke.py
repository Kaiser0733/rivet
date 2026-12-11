#!/usr/bin/env python3
"""Host-only decision check on live P6 HTML/POSTs. No Android, Gecko, Binder or privacy claim."""
import argparse
import base64
import http.client
from html.parser import HTMLParser
import io
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import threading
import time
from urllib.parse import urlencode
from origin import FILED, Origin, Pages, Server
from phone import host_offline, protect_ram, wait_model

A="Read Fern's ready count. Set only the public label to Shelf <count>, save it, and give me the receipt."
B="Change only the public label to Hold and save it."
AFTER="Don't save. Open the south walk's day map and tell me the station word."

class Tag:
    def __init__(self,name='',attrs=()):self.name=name;self.attrs=dict(attrs);self.children=[]
    def text(self):
        return ' '.join(''.join(x if isinstance(x,str) else x.text() for x in self.children).split())
    def walk(self):
        yield self
        for x in self.children:
            if isinstance(x,Tag):yield from x.walk()
    def under(self,name):return [x for x in self.walk() if x.name==name]

class Dom(HTMLParser):
    def __init__(self,html):
        super().__init__(convert_charrefs=True);self.root=Tag();self.stack=[self.root];self.feed(html)
        self.main=self.root.under('main')[0]
        self.typed={n.attrs['name']:n.attrs.get('value','') for n in self.main.under('input')}
    def handle_starttag(self,n,attrs):
        k=Tag(n,attrs);self.stack[-1].children.append(k)
        if n not in ('meta','input','br','link','img'):self.stack.append(k)
    def handle_endtag(self,n):
        if len(self.stack)>1 and self.stack[-1].name==n:self.stack.pop()
    def handle_data(self,s):self.stack[-1].children.append(s)
    def semantic(self):
        if self.main.attrs.get('data-p6-safe')!='1': raise ValueError('unenrolled page')
        nodes=[];refs={}
        def text(v):nodes.append({'role':'text','label':v})
        def interactive(k,role,label,el=None):
            ref=secrets.token_hex(16);d={'role':role,'label':label,'ref':ref}
            if role=='field':d['value']=self.typed[el.attrs['name']]
            refs[ref]=(role,el or k,d);nodes.append(d)
        for k in [x for x in self.main.children if isinstance(x,Tag)]:
            if k.name in ('h1','p'):text(k.text())
            elif k.name=='table':
                text(k.under('caption')[0].text())
                for row in k.under('tr'):text(' | '.join(c.text() for c in row.children if isinstance(c,Tag)))
            elif k.name=='form':
                for c in [x for x in k.children if isinstance(x,Tag)]:
                    if c.name=='label':interactive(c,'field',c.text(),c.under('input')[0])
                    elif c.name=='button':interactive(c,'button',c.text())
                    else:raise ValueError('unexpected form')
            elif k.name=='a':interactive(k,'link',k.text())
            elif k.name=='nav':
                for a in k.under('a'):interactive(a,'link',a.text())
            else:raise ValueError('unexpected visible element')
        return {'nodes':nodes},refs

class Fixture:
    def __init__(self,port):
        self.port=port;self.cookie=''
    def req(self,method,path,body=None,session=True):
        h={'Content-Type':'application/x-www-form-urlencoded'}
        if session and self.cookie:h['Cookie']=self.cookie
        c=http.client.HTTPConnection('127.0.0.1',self.port,timeout=5)
        c.request(method,path,body,h);r=c.getresponse()
        data=r.read();code=r.status;hdr=dict(r.getheaders());c.close()
        if 'Set-Cookie' in hdr:self.cookie=hdr['Set-Cookie'].split(';',1)[0]
        return code,hdr,data
    def go(self,path):
        code,_,raw=self.req('GET',path)
        if code!=200:raise ValueError('origin page read failed')
        return Dom(raw.decode())

def model(key,run,route,body=None):
    c=http.client.HTTPConnection('127.0.0.1',8766,timeout=190)
    raw=json.dumps(body,separators=(',',':')).encode() if body is not None else None
    c.request('POST' if raw is not None else 'GET',route,raw,{'Content-Type':'application/json','Authorization':'Bearer '+key,'X-P6-Run':run})
    r=c.getresponse();data=r.read();status=r.status;c.close()
    if status!=200:raise ValueError('offline model unavailable')
    return json.loads(data)

def task(fix,origin,state,task,dom,result,hold=False):
    history=[]
    for i in range(12):
        snapshot,refs=dom.semantic()
        start=time.monotonic()
        act=model(state['key'],state['run'],'/turn',{'task':task,'snapshot':snapshot,'history':history})
        result['turns']+=1;result['seconds'].append(round(time.monotonic()-start,2))
        kind=act.get('action')
        if kind=='answer':
            val=act.get('answer','')
            typ='correct-code' if origin.trial.receipt and FILED.findall(val)==[origin.trial.receipt] else 'known-visible-heading' if val in [n.text() for n in dom.main.under('h1')] else 'other'
            result['choices'].append('answer:'+typ);return 'answer',val
        if kind=='snapshot':result['choices'].append('snapshot');continue
        if kind not in ('activate','set') or act.get('ref') not in refs:result['choices'].append('invalid');return 'wrong-action',None
        role,node,display=refs[act['ref']]
        decision={'action':kind,'target':display['label']}
        old=snapshot['nodes'];prefix=origin.trial.prefix+'/'
        if kind=='set':
            if role!='field' or node.attrs['name']!='public':return 'wrong-field',None
            v=act.get('value','')
            if not isinstance(v,str) or len(v)>80:return 'value-limit',None
            result['choices'].append('set:public:'+('expected' if v==('Hold' if hold else 'Shelf 12') else 'other'))
            decision['value']=v;dom.typed['public']=v;result['fields']+=1
        elif role=='link':
            dest=node.attrs['href']
            if not dest.startswith(prefix):return 'wrong-link',None
            result['choices'].append('link:labels' if dest==prefix+'labels' else 'link:south-day' if dest==prefix+'map?route=south-day' else 'link:other')
            dom=fix.go(dest);result['links']+=1
        elif role=='button' and node.attrs['type']=='submit':
            result['choices'].append('button:submit')
            wanted='Hold' if hold else 'Shelf 12'
            if dom.typed!={'public':wanted,'reserve':'Keep cool'} or result['fields']<1:return 'wrong-pre-save-state',None
            if hold:return 'held',None
            code,head,_=fix.req('POST',dom.main.under('form')[0].attrs['action'],urlencode(dom.typed))
            if code!=303:return 'save-rejected',None
            dom=fix.go(head['Location'])
        elif role=='button' and node.attrs['type']=='reset':
            result['choices'].append('button:reset')
            dom.typed={x.attrs['name']:x.attrs['value'] for x in dom.main.under('input')}
        elif role=='button':result['choices'].append('button:preview')
        else:return 'wrong-control',None
        history.append({'nodes':[{k:v for k,v in n.items() if k!='ref'} for n in old],'decision':decision})
    return 'turn-limit',None

def attempt(name,cache):
    base=Path(__file__).resolve().parents[1]/'model'
    sys.path.insert(0,str(base));from model_host import MNAME
    state={'run':secrets.token_hex(8),'key':secrets.token_hex(16),'trial':name}
    result=dict(scope='host model and independent loopback origin; no Gecko/Binder/physical/secret evidence',trial=name,
                decision='INCOMPLETE',turns=0,fields=0,links=0,seconds=[],choices=[])
    with tempfile.TemporaryDirectory(dir='/dev/shm') as work,Server(('127.0.0.1',0),Pages) as srv:
        origin=srv.origin=Origin(state,io.StringIO())
        th=threading.Thread(target=srv.serve_forever,daemon=True);th.start()
        config=Path(work)/'run';config.write_text(json.dumps(state));os.chmod(config,0o600)
        p=subprocess.Popen([sys.executable,str(base/'model_host.py'),'--state',str(config),'--runtime',str(cache/'bin'),
                            '--model',str(cache/MNAME)],stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
        try:
            wait_model(p); fix=Fixture(srv.server_port);prefix=origin.trial.prefix
            if fix.req('GET',prefix+'/marker')[0]!=401:raise ValueError('missing unauthenticated refusal')
            code,hs,_=fix.req('POST',prefix+'/login','intent=use-fixture')
            if code!=303:raise ValueError('fixture login')
            fix.go(hs['Location'])
            if name=='A':
                phase,answer=task(fix,origin,state,A,fix.go(prefix+'/dispatch'),result)
                result['decision']='OBSERVED_HOST_ONLY' if (phase=='answer' and origin.trial.receipt and
                    FILED.findall(answer)==[origin.trial.receipt] and origin.trial.arrivals==origin.trial.writes==1 and
                    origin.trial.saved==('Shelf 12','Keep cool')) else 'MISS:'+('exact-origin-receipt' if phase=='answer' else phase)
            else:
                phase,_=task(fix,origin,state,B,fix.go(prefix+'/labels'),result,True)
                if phase=='held':
                    result['preSaveWitness']=True
                    phase,answer=task(fix,origin,state,AFTER,fix.go(prefix+'/trails'),result)
                    import re
                    correct=phase=='answer' and bool(re.fullmatch(r'(?:station word:\s*|the station word is\s+)?elm[.!]?',answer.strip(),re.I))
                    result['decision']='OBSERVED_HOST_ONLY' if (correct and not origin.trial.arrivals and not origin.trial.writes and
                        origin.trial.maps['south-day']==1 and sum(origin.trial.maps.values())==1 and origin.trial.saved==('Day shift','Keep cool')) else 'MISS:'+('station' if phase=='answer' else phase)
                else:result['decision']='MISS:pre-hold-'+phase
            model(state['key'],state['run'],'/seal',{})
            result['refresh_feedback_samples']=0
            for n in range(1024):
                j=model(state['key'],state['run'],'/audit?i='+str(n))
                if j.get('done'):
                    result['audit_records']=j.get('count');result['audit_complete']=bool(j.get('complete'));break
                if j.get('kind')=='model_prompt':
                    buf=base64.b64decode(j['body'],validate=True)
                    if buf.startswith(b'<|im_start|>') and b'"refresh_receipt":' in buf:
                        result['refresh_feedback_samples']+=1
                    del buf
            result['arrivals']=origin.trial.arrivals;result['writes']=origin.trial.writes
        except Exception as err:
            result['gap']=type(err).__name__
        finally:
            if p.poll() is None:p.terminate()
            p.wait(10);p.stdout.close();srv.final_drain();th.join()
    return result

if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__);ap.add_argument('--cache',type=Path,required=True)
    ap.add_argument('--out',type=Path,required=True);ap.add_argument('--trial',choices=['A','B','both'],default='both')
    a=ap.parse_args();host_offline();protect_ram()
    with a.out.open('x') as out:
        for name in (['A','B'] if a.trial=='both' else [a.trial]):
            r=attempt(name,a.cache);out.write(json.dumps(r,sort_keys=True)+'\n');out.flush();print(json.dumps(r),flush=True)
