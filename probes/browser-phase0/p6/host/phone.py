#!/usr/bin/env python3
"""One isolated handset attempt. Produces only redacted evidence, never a P6 PASS."""
import argparse
import ctypes
import getpass
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import resource
import secrets
import selectors
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from observer import CLIENT, COMP, Observer
from origin import Origin, Pages, Server, marker_witness
from score import score

PORTS=(8765,8766,8767)

def sha(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for part in iter(lambda:f.read(1<<20),b''):h.update(part)
    return h.hexdigest()

def fixed_result(d):
    return {k:v for k,v in d.items() if isinstance(k,str)}

class Device:
    def __init__(self,exe,serial):
        pairs=subprocess.check_output([exe,'devices'],text=True).strip().splitlines()[1:]
        devices=[x.split()[0] for x in pairs if len(x.split())==2 and x.split()[1]=='device']
        if serial is None and len(devices)!=1:raise ValueError('Use --serial to choose one authorized USB device.')
        selected=serial or devices[0]
        if selected not in devices or ':' in selected or selected.endswith('._adb-tls-connect._tcp'):
            raise ValueError('Use an authorized physical USB connection, not wireless ADB.')
        self.args=[exe,'-s',selected]
        self.emulator=selected.startswith('emulator-')
    def call(self,*args):
        p=subprocess.run(self.args+list(args),stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=75)
        if p.returncode:raise ValueError('An ADB command failed; nothing was retried.')
        return p.stdout.decode('utf-8','replace')
    def shell(self,*args):return self.call('shell',*args)
    def package_path(self,pkg):
        if pkg not in (CLIENT,COMP):raise ValueError('out of scope')
        proc=subprocess.run(self.args+['shell','pm','path',pkg],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
        output=proc.stdout.decode('utf-8','replace').strip()
        if proc.returncode and not output and not proc.stderr.strip():return ''
        if proc.returncode:raise ValueError('Android package lookup failed.')
        paths=[x[8:] for x in output.splitlines() if x.startswith('package:')]
        if not paths:return ''
        if len(paths)!=1:raise ValueError('Unexpected preinstalled split P6 package; stop.')
        return paths[0]
    def focus(self,pkg):
        state=self.shell("dumpsys window | grep -m1 -E 'mCurrentFocus=|mFocusedWindow='")
        return bool(re.search(r'\b'+re.escape(pkg)+r'/',state))
    def launch(self,pkg,activity,*args):
        if pkg not in (CLIENT,COMP):raise ValueError('out of scope')
        text=self.shell('am','start','-n',pkg+'/.'+activity,*args)
        if 'Error' in text or 'Exception' in text:raise ValueError('Android did not start the probe activity.')
    def receipt(self):
        s=self.shell('content','query','--uri','content://'+CLIENT+'.receipt/report')
        if 'receipt=' not in s:return {}
        try:return json.loads(s.split('receipt=',1)[1].strip())
        except (ValueError,TypeError):return {}
    def pair(self,folder,reset,archive):
        manifest=json.loads((folder/'build.json').read_text())
        if manifest['abi'] not in self.shell('getprop','ro.product.cpu.abilist').strip().split(','):
            raise ValueError('This APK pair is for a different ABI.')
        installed={}
        for mod,pkg in [('companion',COMP),('client',CLIENT)]:
            file=folder/(mod+'.apk'); found=self.package_path(pkg); expected=manifest['apks'][mod]['sha256']
            if sha(file)!=expected:raise ValueError('APK hash mismatch; install nothing.')
            installed[mod]=bool(found)
            if found:
                if not re.fullmatch(r'/data/app/[A-Za-z0-9_./~=+:-]+/base\.apk',found):raise ValueError('Unexpected package path.')
                digest=self.shell('sha256sum',found).split()[0]
                if digest!=expected:raise ValueError('A different P6 probe is already installed. No app was removed or changed.')
        if any(installed.values()) and not reset:raise ValueError('Use --reset-p6 to archive the previous receipt and clear only the two matching P6 test apps.')
        if installed['client']:
            (archive/'prior-p6-receipt.json').write_text(json.dumps(self.receipt(),indent=2)+'\n')
        for mod,pkg in [('companion',COMP),('client',CLIENT)]:
            if installed[mod]:
                if 'Success' not in self.shell('pm','clear',pkg):raise ValueError('Could not start a fresh P6 profile.')
            else:
                if 'Success' not in self.call('install',str(folder/(mod+'.apk'))):raise ValueError('Install refused. Do not uninstall Rivet or P1.')
        return manifest

def host_offline():
    if platform.system()!='Linux' or platform.machine()!='x86_64':raise ValueError('Use a Linux x86-64 host for the offline model.')
    if Path('/proc/swaps').read_text().strip().count('\n'):raise ValueError('Use a test host with swap off.')
    for line in Path('/proc/net/dev').read_text().splitlines()[2:]:
        name=line.rsplit(':',1)[0].strip()
        if name!='lo' and int((Path('/sys/class/net')/name/'flags').read_text().strip(),16)&1:
            raise ValueError('Isolate the host: no active network interface except loopback.')

def protect_ram():
    os.umask(0o077);resource.setrlimit(resource.RLIMIT_CORE,(0,0))
    if ctypes.CDLL(None).prctl(4,0,0,0,0)!=0:raise ValueError('Host memory safeguards unavailable.')

def wait_model(proc):
    with selectors.DefaultSelector() as sel:
        sel.register(proc.stdout,selectors.EVENT_READ)
        if not sel.select(120) or not proc.stdout.readline().startswith(b'P6 local model ready'):
            raise ValueError('Model did not start. Verify weight/runtime hashes, Linux, offline state and no swap.')

def write(path,value):
    path.write_text(json.dumps(value,indent=2,sort_keys=True)+'\n')

def run(a):
    os.umask(0o077)
    host_offline(); protect_ram()
    dev=Device(a.adb,a.serial)
    if not dev.emulator and not a.p1_handset:
        raise ValueError('P6 requires the same physical P1 handset. Add --p1-handset only after checking it is that phone.')
    if dev.emulator and not a.emulator_diagnostic:
        raise ValueError('This is an emulator. --emulator-diagnostic is wiring evidence only.')
    if a.out.exists():raise ValueError('Use a new evidence folder; old attempts are never overwritten.')
    a.out.mkdir(parents=True)
    state=dict(run=secrets.token_hex(8),key=secrets.token_hex(16),trial=a.trial)
    tmpdir=Path('/dev/shm')
    if not tmpdir.is_dir():raise ValueError('Need Linux RAM-backed /dev/shm.')
    with tempfile.TemporaryDirectory(dir=tmpdir,prefix='rivet-p6-') as work, (a.out/'origin.jsonl').open('x') as ledger:
        private=Path(work)/'state.json';write(private,state)
        obs=None; model=None; server=None; origin=None; reverse=[]; started=False; th=None; receipt={}
        try:
            host_offline()
            obs=Observer(dev,state)
            if not obs.check_phone():raise ValueError('Turn on airplane mode and turn Wi-Fi off. Disable USB tethering and any non-loopback default route.')
            live=dev.call('reverse','--list')
            if any('tcp:'+str(port)+' ' in live for port in PORTS):raise ValueError('A required P6 USB port is in use. Existing mappings were not changed.')
            args=[sys.executable,str(a.model_host),'--state',str(private),'--model',str(a.model),'--runtime',str(a.runtime)]
            model=subprocess.Popen(args,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
            wait_model(model)
            write(a.out/'model.json',{'model':'Qwen2.5-7B-Instruct Q3_K_M','source_commit':'bb5d59e06d9551d752d08b292a50eb208b07ab1f',
                'gguf_sha256':sha(a.model),'llama_commit':'74d4f5b041ad837153b0e90fc864b8290e01d8d5',
                'inference_entry_sha256':sha(a.runtime/'p6-infer'),'model_adapter_sha256':sha(a.model_host)})
            manifest=dev.pair(a.apks,a.reset_p6,a.out)
            write(a.out/'build.json',manifest)
            obs.start_logs()
            if a.crash_control:
                dev.launch(CLIENT,'CrashControl')
                print('Safe calibration process only: if Android shows a crash dialog, close it. No trial data exists yet.')
                time.sleep(2)
            dev.launch(CLIENT,'CalibrationActivity')
            time.sleep(1)
            if obs.pixels('control')!='CONTROL_VISIBLE':print('The OS capture control did not calibrate. Record a capture gap.')
            server=Server(('127.0.0.1',8765),Pages);origin=server.origin=Origin(state,ledger)
            th=threading.Thread(target=server.serve_forever,daemon=True);th.start()
            for port in PORTS:
                dev.call('reverse','--no-rebind',f'tcp:{port}',f'tcp:{port}');reverse.append(port)
            boot=subprocess.run(dev.args+['shell','content','write','--uri','content://'+CLIENT+'.receipt/bootstrap'],
                                input=json.dumps(state,separators=(',',':')).encode(),stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE,timeout=10)
            if boot.returncode or b'Error' in boot.stdout+boot.stderr or b'Exception' in boot.stdout+boot.stderr:
                raise ValueError('Android refused private client bootstrap.')
            dev.launch(CLIENT,'SetupActivity')
            time.sleep(1)
            dev.launch(COMP,'ProbeActivity','--es','fixture_run',state['run'],'--es','trial',a.trial)
            started=True
            print('P6 '+a.trial+' ready. Follow PHONE-KIT.md. Commands: status, private-pixels, marker, normal-pixels, recents-ok, recents-visible, control, seal, finish, stop.')
            poll_stop=threading.Event()
            def monitor():
                while not poll_stop.wait(10):
                    try:
                        host_offline()
                        if not obs.check_phone():raise ValueError()
                    except Exception:
                        obs.gap('isolation lost during attempt')
                        if model.poll() is None:model.terminate()
                        return
            guard=threading.Thread(target=monitor,daemon=True);guard.start()
            try:
                for data in sys.stdin:
                    cmd=data.strip()
                    if cmd=='status':
                        receipt=dev.receipt(); print('Client:',receipt.get('stage','not ready'))
                        print('Origin:',json.dumps(origin.proof(),sort_keys=True))
                    elif cmd=='private-pixels':print('Private capture:',obs.pixels('login'))
                    elif cmd=='normal-pixels':print('Task capture:',obs.pixels('normal'))
                    elif cmd=='recents-visible':
                        obs.recents_visible=True
                        obs.gap('operator saw P6 page content in recents')
                        obs.sample('capture',b'operator: P6 page visible in recents')
                        print('Confirmed visible P6 page content recorded. Stopping this attempt.')
                        break
                    elif cmd=='recents-ok':
                        obs.recents=True;obs.sample('capture',b'operator:blank P6 recents card (not an OS storage test)')
                        print('Recorded the operator’s visual check of the P6 card only.')
                    elif cmd=='marker':
                        acc=getpass.getpass('Synthetic on-screen account: ');nonce=getpass.getpass('Fresh on-screen marker: ')
                        with origin.lock:print('Matched:',marker_witness(origin,acc.strip(),nonce.strip()))
                    elif cmd=='control':
                        if not origin.trial.rebound:print('Wait until client shows Rebound.')
                        else:print('Separate positive control:',origin.control_save(8765))
                    elif cmd=='seal':
                        with origin.lock:
                            if not origin.trial.rebound or origin.control.writes!=1:print('Need rebind and separate positive control first.')
                            elif origin.trial.sealed:print('Already sealed.')
                            else:origin.trial.sealed=True;origin.event(origin.trial,'sealed-after-rebind');print('Origin boundary sealed. Keep USB connected.')
                    elif cmd=='finish':
                        receipt=dev.receipt();stage=receipt.get('stage','')
                        if stage.startswith(('TASK EVIDENCE','FAIL:','INCOMPLETE:')):break
                        print('Still working. To retain an interrupted attempt, use stop.')
                    elif cmd=='stop':break
                    else:print('Unknown command.')
                    sys.stdout.flush()
            finally:poll_stop.set();guard.join(2)
        finally:
            if started:
                try:receipt=dev.receipt()
                except Exception:pass
            if model is not None:
                if model.poll() is None:model.terminate()
                try:model.wait(4)
                except subprocess.TimeoutExpired:model.kill();model.wait()
                model.stdout.close()
            if started:
                for pkg in [CLIENT,COMP]:
                    try:dev.shell('am','force-stop',pkg)
                    except Exception: pass
            if server:
                server.final_drain();th.join()
                with origin.lock:
                    origin.event(origin.trial,'stop',**origin.proof())
                    write(a.out/'origin-final.json',origin.proof())
            if obs:
                obs.close();write(a.out/'observed-sinks.json',obs.flags())
            for port in reverse:
                try:dev.call('reverse','--remove',f'tcp:{port}')
                except Exception:pass
            write(a.out/'client-redacted.json',receipt)
            write(a.out/'device.json',{'emulator':dev.emulator,'owner_confirmed_p1_handset':bool(not dev.emulator and a.p1_handset),'trial':a.trial,'physical_pass':False,
                'device_model':dev.shell('getprop','ro.product.model').strip(),
                'android_api':dev.shell('getprop','ro.build.version.sdk').strip(),
                'scope':'Task and bounded observer evidence only; unverified native/OS sinks prevent a privacy PASS.'})
    result=score(a.out)
    write(a.out/'decision.json',result)
    print(json.dumps(result,indent=2))

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--trial',choices=['A','B'],required=True)
    p.add_argument('--apks',type=Path,required=True,help='dir containing companion.apk client.apk build.json')
    p.add_argument('--model',type=Path,required=True);p.add_argument('--runtime',type=Path,required=True)
    p.add_argument('--model-host',type=Path,default=Path(__file__).resolve().parents[1]/'model/model_host.py')
    p.add_argument('--out',type=Path,required=True);p.add_argument('--adb',default='adb');p.add_argument('--serial')
    p.add_argument('--reset-p6',action='store_true',help='archive previous redacted receipt; clear matching disposable P6 apps only')
    p.add_argument('--crash-control',action='store_true',help='before login, intentionally crash a separate empty P6 process for a harmless log witness')
    p.add_argument('--p1-handset',action='store_true',help='confirm this is the same owner-tested physical P1 phone')
    p.add_argument('--emulator-diagnostic',action='store_true')
    a=p.parse_args()
    try:run(a)
    except (ValueError, OSError, subprocess.SubprocessError, KeyboardInterrupt) as e:
        if isinstance(e,ValueError):print(str(e),file=sys.stderr)
        else:print('Probe stopped. Keep the incomplete attempt.',file=sys.stderr)
        return 1
    return 0
if __name__=='__main__':sys.exit(main())
