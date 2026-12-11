"""Read only probe UIDs. Buffers go back to the companion scanner, never to files."""
import base64
import json
import re
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from origin import same

CLIENT='online.vastraalabs.rivet.probe.p6.client'
COMP='online.vastraalabs.rivet.probe.p6.companion'

class Observer:
    def __init__(self,adb,state,port=8767):
        self.adb,self.state=adb,state
        self.samples=[]; self.gaps=set(); self.proc=[]; self.threads=[]
        self.closed=False; self.lock=threading.RLock(); self.stop=threading.Event()
        self.control=self.crash_control=self.login_capture=self.normal_capture=self.recents=False
        self.client_marker=self.companion_marker=self.end_marker=False
        self.pixel_results={};self.recents_visible=False
        self.ram=0
        self.server=ThreadingHTTPServer(('127.0.0.1',port),Handler); self.server.owner=self
        self.server.handle_error=lambda request,address:self.gap('observer handler')
        threading.Thread(target=self.server.serve_forever,daemon=True).start()

    def gap(self,name):
        with self.lock:self.gaps.add(name)

    def sample(self,kind,buf,stream=""):
        if not buf:return
        with self.lock:
            if self.closed:return
            if len(self.samples)>=1500 or self.ram+len(buf)>3*1024*1024:
                self.gaps.add('observer RAM cap');return
            for start in range(0,len(buf),16000):
                part=buf[start:start+16000]
                self.samples.append((kind,stream,part));self.ram+=len(part)

    def uid(self,pkg):
        msg=self.adb.shell('cmd','package','list','packages','-U',pkg)
        matches=[m[1] for line in msg.splitlines() if (m:=re.fullmatch(r'package:'+re.escape(pkg)+r' uid:([0-9]{3,8})',line.strip()))]
        if len(matches)!=1:raise ValueError('probe UID unavailable')
        return matches[0]

    def start_logs(self):
        try:
            if '--uid' not in self.adb.shell('logcat','-h'):
                self.gap('Android lacks UID-restricted logcat');return
            ids=[(self.uid(CLIENT),'clientLog'),(self.uid(COMP),'companionLog')]
            if ids[0][0]==ids[1][0]:raise ValueError()
            for uid,kind in ids:
                for channel in ('main','crash','system'):
                    p=subprocess.Popen(self.adb.args+['logcat','--uid='+uid,'-b',channel,'-T','1','-v','brief'],
                                       stdout=subprocess.PIPE,stderr=subprocess.PIPE,bufsize=0)
                    self.proc.append(p)
                    thread=threading.Thread(target=self.collect,args=(p,kind,channel),daemon=True)
                    self.threads.append(thread);thread.start()
        except (OSError,ValueError,subprocess.SubprocessError):self.gap('UID log observer setup')

    def collect(self,p,kind,channel):
        tail=b''
        try:
            while not self.stop.is_set():
                data=p.stdout.read(4096)
                if not data:break
                # Separate collectors interleave. Include each source's own seam on every chunk.
                joined=tail+data
                self.sample('crash' if channel=='crash' else kind,joined,kind+channel)
                if channel=='crash' and b'p6-calibration-crash-before-login' in joined:self.crash_control=True
                if b'p6-client-monitor-start' in joined:self.client_marker=True
                if b'p6-before-observer-seal' in joined:self.end_marker=True
                if b'p6-live-' in joined and kind=='companionLog':self.companion_marker=True
                if kind=='companionLog' and (b'Gecko' in data or b'Gecko' in tail[-5:]+data[:5]):
                    self.sample('geckoLog',joined,kind+channel)
                tail=joined[-80:]
            if not self.stop.is_set():self.gap('UID log stream ended')
        finally:
            p.stdout.close();p.stderr.close()

    def pixels(self,phase):
        target=CLIENT if phase=='control' else COMP
        if phase in self.pixel_results:return 'ALREADY_RECORDED'
        if phase!='control':
            stage=self.adb.receipt().get('stage','')
            if not stage.startswith('Login checks done;' if phase=='login' else 'Safe view ready;'):
                return 'NOT_AT_PHASE'
        if not self.adb.focus(target):
            self.gap('capture target not in front');return 'NOT_FOREGROUND'
        path=self.adb.package_path(CLIENT)
        if not re.fullmatch(r'/data/app/[A-Za-z0-9_./~=+:-]+/base\.apk',path):
            self.gap('pixel checker unavailable');return 'NO_PROBE'
        # The diagnostic inspects only a central rectangle and returns a fixed label, never a picture.
        command='/system/bin/screencap -p | CLASSPATH='+path+' /system/bin/app_process /system/bin '+CLIENT+'.PixelProbe'
        verdict=self.adb.shell(command).strip()
        if verdict not in {'CONTROL_VISIBLE','BLACK_CENTER','OTHER_PIXELS','NO_IMAGE','CHECK_UNAVAILABLE'}:
            verdict='CHECK_UNAVAILABLE'
        self.pixel_results[phase]=verdict
        good=verdict==('CONTROL_VISIBLE' if phase=='control' else 'BLACK_CENTER')
        if not good:self.gap(phase+' OS capture failed')
        if phase=='control':self.control=good
        elif phase=='login':self.login_capture=good
        elif phase=='normal':self.normal_capture=good
        self.sample('capture',(phase+':'+verdict).encode())
        return verdict

    def check_phone(self):
        try:
            air=self.adb.shell('settings','get','global','airplane_mode_on').strip()
            wifi=self.adb.shell('settings','get','global','wifi_on').strip()
            route=self.adb.shell('ip','route','show','table','all')
            route6=self.adb.shell('ip','-6','route','show','table','all')
            forbidden=any(re.match(r'^(?:default|0\.0\.0\.0/0|::/0)\s',line) and not re.search(r' dev lo( |$)',line)
                          for line in (route+'\n'+route6).splitlines())
            if air!='1' or wifi not in ('0','null') or forbidden:
                self.gap('phone offline state lost');return False
            self.sample('net',b'phone-airplane-on:wireless-off:no-ordinary-default-route')
            return True
        except Exception:self.gap('phone-route evidence unavailable');return False

    def flags(self):
        return dict(pixel_control=self.control,login_black_center=self.login_capture,
                    task_black_center=self.normal_capture,owner_blank_recents=self.recents,owner_page_visible_in_recents=self.recents_visible,
                    log_client_marker=self.client_marker,log_companion_marker=self.companion_marker,
                    crash_marker=self.crash_control,gaps=sorted(self.gaps))

    def seal(self):
        if self.closed:return
        if self.proc:
            for _ in range(10):
                if self.end_marker:break
                time.sleep(.15)
            if not self.end_marker:self.gap('missing final client log fence')
        self.stop.set()
        for p in self.proc:
            if p.poll() is None:p.terminate()
        for t in self.threads:t.join(2)
        with self.lock:
            for value,found in [('safe pixel control',self.control),('private OS capture',self.login_capture),
                    ('normal OS capture',self.normal_capture),('owner recents check',self.recents),
                    ('client log marker',self.client_marker),('companion log marker',self.companion_marker),
                    ('crash-buffer calibration',self.crash_control)]:
                if not found:self.gaps.add(value)
            self.closed=True

    def close(self):
        self.seal()
        self.server.shutdown(); self.server.server_close()

class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def reply(self,event,code=200):
        b=json.dumps(event,separators=(',',':')).encode()
        self.send_response(code);self.send_header('Content-Type','application/json')
        self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(b)))
        self.end_headers();self.wfile.write(b)
    def handle_api(self):
        o=self.server.owner
        if not (self.headers.get('Host')==f'127.0.0.1:{self.server.server_port}'
             and same(self.headers.get('X-P6-Run'),o.state['run'])
             and same(self.headers.get('Authorization'),'Bearer '+o.state['key'])):return self.reply({},403)
        f=re.fullmatch(r'/phase\?name=(login|normal)',self.path)
        if self.command=='GET' and f:
            v=o.pixel_results.get(f[1])
            return self.reply(dict(attempted=v in ('BLACK_CENTER','NO_IMAGE','CHECK_UNAVAILABLE'),pixelsVisible=False))
        if self.command=='POST' and self.path=='/seal':
            n=self.headers.get('Content-Length')
            if n!='2' or self.rfile.read(2)!=b'{}':return self.reply({},400)
            o.seal();return self.reply({'sealed':True})
        n=re.fullmatch(r'/audit\?i=(0|[1-9][0-9]{0,3})',self.path)
        if not n or self.command!='GET':return self.reply({},404)
        with o.lock:
            i=int(n[1])
            if i>len(o.samples):return self.reply({},400)
            if i==len(o.samples):
                return self.reply(dict(done=True,count=i,complete=o.closed and not o.gaps,flags=o.flags()))
            kind,stream,raw=o.samples[i]
            self.reply(dict(kind=kind,stream=stream,body=base64.b64encode(raw).decode(),next=i+1))
    do_POST=do_GET=handle_api
