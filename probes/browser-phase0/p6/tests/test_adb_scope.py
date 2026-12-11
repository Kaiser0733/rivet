import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'host'))
from phone import Device,CLIENT,COMP
class ADB(unittest.TestCase):
    def dev(self):
        d=Device.__new__(Device);d.args=['adb','-s','test'];return d
    def test_absent_old_pm(self):
        d=self.dev()
        with patch('subprocess.run',return_value=subprocess.CompletedProcess([],1,b'',b'')):
            self.assertEqual(d.package_path(CLIENT),'')
    def test_transport_error_is_not_absence(self):
        d=self.dev()
        with patch('subprocess.run',return_value=subprocess.CompletedProcess([],1,b'',b'error: disconnected')):
            with self.assertRaises(ValueError):d.package_path(COMP)
    def test_refuses_nonprobe_package_without_adb(self):
        d=self.dev()
        with patch('subprocess.run') as run:
            with self.assertRaises(ValueError):d.package_path('online.vastraalabs.rivet')
            run.assert_not_called()
    def test_no_package_is_changed_if_second_hash_mismatches(self):
        from phone import sha
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp);d=self.dev()
            for n in ('client','companion'):(path/(n+'.apk')).write_bytes(n.encode())
            (path/'build.json').write_text(json.dumps(dict(abi='arm64-v8a',apks={n:{'sha256':sha(path/(n+'.apk'))} for n in ('companion','client')})))
            d.package_path=lambda pkg:'/data/app/hash/base.apk' if pkg==CLIENT else ''
            d.shell=lambda *args:'arm64-v8a' if args[0]=='getprop' else 'differenthash  /data/app/hash/base.apk'
            with patch.object(d,'call') as cb:
                with self.assertRaises(ValueError):d.pair(path,True,path)
                cb.assert_not_called()
