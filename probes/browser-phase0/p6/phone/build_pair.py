#!/usr/bin/env python3
"""Build the two debug probes with one fresh key. The private key is not shipped."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import zipfile

BASE=Path(__file__).resolve().parent
GECKO="162.0.20261204170453"

def run(cmd,**opts):
    return subprocess.run([str(v) for v in cmd],check=True,**opts)

def build(args):
    args.out.mkdir(parents=True,exist_ok=True)
    if any(args.out.iterdir()): raise ValueError('output directory must be empty')
    sdk=Path(os.environ['ANDROID_HOME'])
    bt=sdk/'build-tools/36.0.0'
    with tempfile.TemporaryDirectory(prefix='p6-pair-') as temp:
        ks=Path(temp)/'probe.p12'
        penv=dict(os.environ,P6_SIGN_PASS=secrets.token_urlsafe(24),P6_SIGN_STORE=str(ks))
        keytool=Path(os.environ['JAVA_HOME'])/'bin/keytool'
        opts=['-keystore',ks,'-storepass:env','P6_SIGN_PASS','-alias','probe']
        run([keytool,'-genkeypair',*opts,'-keyalg','RSA','-keysize','2048','-storetype','PKCS12',
             '-validity','45','-dname','CN=Disposable phone-only P6 probe'],env=penv)
        cert=run([keytool,'-exportcert',*opts],env=penv,stdout=subprocess.PIPE).stdout
        pin=penv['P6_CERT_SHA256']=hashlib.sha256(cert).hexdigest()
        cmd=[args.gradle,'-p',BASE,'-PprobeAbi='+args.abi]
        if args.mozilla_repo: cmd.append('-Pp6MozillaRepo='+args.mozilla_repo)
        if args.offline: cmd.append('--offline')
        run(cmd+[':client:assembleDebug',':companion:assembleDebug'],env=penv)
        manifest={'kind':'one-tap offline synthetic bridge test','cert_sha256':pin,'abi':args.abi,'gecko':GECKO,'apks':{}}
        for module in ['companion','client']:
            files=list((BASE/module/'build/outputs/apk/debug').glob('*.apk'))
            if len(files)!=1: raise ValueError('ambiguous build output')
            src=files[0]; output=args.out/(module+'.apk')
            verified=run([bt/'apksigner','verify','--verbose','--print-certs',src],capture_output=True,text=True).stdout
            if re.findall(r'certificate SHA-256 digest: ([0-9a-f]+)',verified)!=[pin]: raise ValueError('wrong signer')
            if 'Verified using v2 scheme (APK Signature Scheme v2): true' not in verified: raise ValueError('missing v2')
            info=run([bt/'aapt2','dump','badging',src],capture_output=True,text=True).stdout
            if f"package: name='online.vastraalabs.rivet.probe.p6.phone.quick.{module}'" not in info or "application-debuggable" in info: raise ValueError('wrong package flags')
            with zipfile.ZipFile(src) as apk:
                if module=='companion' and not any(n.startswith('lib/'+args.abi+'/') and n.endswith('libxul.so') for n in apk.namelist()):
                    raise ValueError('missing pinned browser native library')
            shutil.copyfile(src,output)
            manifest['apks'][module]={'sha256':hashlib.sha256(output.read_bytes()).hexdigest(),'bytes':output.stat().st_size}
        (args.out/'build.json').write_text(json.dumps(manifest,indent=2)+'\n')
        print(json.dumps(manifest,indent=2))
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--out',type=Path,required=True)
    p.add_argument('--gradle',default='gradle')
    p.add_argument('--abi',choices=['arm64-v8a','armeabi-v7a','x86_64'],default='arm64-v8a')
    p.add_argument('--mozilla-repo'); p.add_argument('--offline',action='store_true')
    build(p.parse_args())
