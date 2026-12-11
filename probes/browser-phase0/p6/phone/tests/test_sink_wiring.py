#!/usr/bin/env python3
"""Same-branch wire check for literal producers, consumers and all names copied to the receipt."""
from os import environ
from pathlib import Path
import re
import unittest

ROOT=Path(environ.get('P6_PHONE_ROOT',Path(__file__).resolve().parents[1]))
COMP=ROOT/'companion/src/main/java/online/vastraalabs/rivet/probe/p6/phone/companion'
CLIENT=ROOT/'client/src/main/java/online/vastraalabs/rivet/probe/p6/phone/client'


def names(expr):
    return set(re.findall(r'"([a-zA-Z]+)"',expr))


class SinkWiring(unittest.TestCase):
    def setUp(self):
        self.v=(COMP/'Vault.java').read_text()
        self.registry=names(re.search(r'for \(String key : new String\[\]\{(.+?)\}\)\s*\{\s*sinks\.put',
                      self.v,flags=re.S)[1])
        self.assertTrue(self.registry)

    def test_each_companion_scan_has_live_bucket(self):
        seen=set()
        for path in COMP.glob('*.java'):
            seen.update(re.findall(r'\bv\.scan\("([A-Za-z]+)"',path.read_text()))
        self.assertIn('protectedPortOut',seen)
        self.assertGreaterEqual(len(seen),6)
        self.assertEqual(seen-self.registry,set())

    def test_imported_sinks_have_buckets(self):
        accepted=names(re.search(r'INBOUND = .*?Arrays\.asList\((.*?)\)\)\)',self.v,re.S)[1])
        self.assertGreaterEqual(len(accepted),4)
        self.assertEqual(accepted-self.registry,set())

    def test_client_required_audit_sinks_have_buckets_and_fixed_names(self):
        required=names(re.search(r'for\(String k:new String\[\]\{([^{}]+)\}\)\{\s*JSONObject w=names',
                                 (CLIENT/'PhoneTrial.java').read_text(),flags=re.S)[1])
        printable=names(re.search(r'SINKS\s*=\s*\{(.*?)\};',(CLIENT/'ReceiptLine.java').read_text(),re.S)[1])
        self.assertIn('protectedPortOut',required)
        self.assertEqual(required-self.registry,set())
        self.assertEqual(self.registry-printable,set())


if __name__=='__main__':
    unittest.main(verbosity=2)
