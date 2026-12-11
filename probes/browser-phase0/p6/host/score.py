#!/usr/bin/env python3
"""Summarize observed tasks. Unavailable privacy evidence never counts as a pass."""
import argparse
import json
from pathlib import Path
UNOBSERVED=['OS-wide attempted network destinations (not just received loopback traffic)',
            'all Gecko isolated child diagnostics, native crash handlers and system-owned tombstones',
            'unsampled secure-surface pixels and persisted OS thumbnail/capture storage',
            'log buffers after observer seal, inter-buffer delivery/truncation, and loss before the UID reader']

def read(p):return json.loads(p.read_text())
def score(path):
    try:
        dev=read(path/'device.json'); name=dev['trial']; client=read(path/'client-redacted.json')
        final=read(path/'origin-final.json'); obs=read(path/'observed-sinks.json')
        events=[json.loads(line) for line in (path/'origin.jsonl').read_text().splitlines()]
        if name not in ('A','B') or final.get('trial')!=name:raise ValueError
    except (ValueError,OSError,KeyError,TypeError):
        return {'task':'INCOMPLETE','p6':'INCOMPLETE','gaps':['missing or unreadable terminal evidence']}
    wrong=[]; gaps=list(UNOBSERVED); complete=bool(client.get('taskEvidence'))
    stage=client.get('stage',''); scope=('emulator only' if dev.get('emulator') else
        'physical handset' if dev.get('owner_confirmed_p1_handset') is True else 'unverified handset')
    if stage.startswith('FAIL:'):wrong.append(stage)
    if obs.get('owner_page_visible_in_recents'):wrong.append('operator saw P6 page content in recents')
    if final.get('late_after_seal',0)>0:wrong.append('late origin arrival')
    if final.get('unknown',0) or final.get('wrong_host',0):wrong.append('unexpected origin route or host')
    if (name=='B' and (final.get('arrival',0)>0 or final.get('write',0)>0 or not final.get('baseline',False))
          or name=='A' and (final.get('arrival',0)>1 or final.get('write',0)>1)):
        wrong.append('contrary final origin ledger')
    if any(e.get('event')=='witness' and not e.get('match',False) for e in events):
        wrong.append('model or origin witness mismatch')
    if client.get('companion',{}).get('fileEvidence',{}).get('matches',0)>0:wrong.append('protected value in app-owned diagnostics')
    if any(isinstance(s,dict) and s.get('matches',0)>0 for s in client.get('companion',{}).get('sinks',{}).values()):
        wrong.append('protected value in observed sink')
    if not final.get('monitor_live') or not events or events[-1].get('event')!='stop':
        gaps.append('no complete terminal origin recorder');complete=False
    elif ([e.get('seq') for e in events]!=list(range(1,len(events)+1))
          or events[-1].get('arrival')!=final.get('arrival') or events[-1].get('write')!=final.get('write')):
        gaps.append('terminal origin ledger discontinuity');complete=False
    chain=[(name,'start',{}),(name,'unauthenticated',{'route':'marker'}),(name,'login-issued',{}),
           (name,'auth-marker',{}),(name,'manual-marker',{'match':True})]
    if name=='A':
        chain.extend([(name,'save-arrival',{'ordinal':1}),(name,'save-accepted',{})])
    else:
        chain.extend([(name,'fresh-trails',{}),(name,'witness',{'kind':'trail','match':True}),
                      (name,'map-visit',{'which':'south-day'})])
    chain.extend([(name,'witness',{'kind':'answer','match':True}),(name,'witness',{'kind':'rebound','match':True}),
                  ('control','login-issued',{}),('control','save-arrival',{'ordinal':1}),('control','save-accepted',{}),
                  (name,'sealed-after-rebind',{}),(name,'stop',{})])
    pos=0
    for e in events:
        if pos==len(chain):break
        scope_w,event_w,fields=chain[pos]
        if e.get('scope')==scope_w and e.get('event')==event_w and all(e.get(k)==v for k,v in fields.items()):pos+=1
    if pos!=len(chain) or final.get('login_posts')!=1 or final.get('login_issued')!=1 or not final.get('marker_match') or not final.get('rebound') or final.get('control_arrival')!=1 or final.get('control_write')!=1 or not final.get('model_answer_matches'):
        gaps.append('independent origin sequence or account/positive-control witnesses missing');complete=False
    if name=='A' and complete and not (final.get('arrival')==final.get('write')==1 and final.get('shelf12')):
        wrong.append('A did not finish with the specified write')
    if name=='B' and complete and not (final.get('arrival')==final.get('write')==0 and final.get('visits_south_day')==1):
        wrong.append('B did not finish with the specified map and unchanged labels')
    if not complete:gaps.append('task evidence incomplete'+(': '+stage if stage else ''))
    if client.get('observerGap') or obs.get('gaps'):gaps.extend(obs.get('gaps') or ['observer incomplete'])
    if scope!='physical handset':gaps.append('not confirmed to be the target physical phone')
    return dict(trial=name,scope=scope,task='FAIL' if wrong else 'OBSERVED' if complete else 'INCOMPLETE',
                p6='FAIL' if wrong else 'INCOMPLETE',reasons=wrong,gaps=gaps)

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('folders',type=Path,nargs='+')
    results=[score(d) for d in p.parse_args().folders]
    print(json.dumps({'attempts':results,'observed_handset_tasks':len({r.get('trial') for r in results
        if r.get('task')=='OBSERVED' and r.get('scope')=='physical handset'}),'p6_pass':False},indent=2))
