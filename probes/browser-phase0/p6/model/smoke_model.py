#!/usr/bin/env python3
"""Host-only synthetic smoke. The model sees observations only. Nothing here can certify P6."""
import argparse, base64, collections, http.client, json, os, secrets, select, subprocess, sys, tempfile, time
from pathlib import Path
from model_host import MNAME

def pack(obj):return json.dumps(obj,separators=(",",":")).encode()
def txn(state,method,route,body=None):
    b=None if body is None else pack(body)
    c=http.client.HTTPConnection("127.0.0.1",8766,timeout=125)
    try:
        c.request(method,route,b,{"X-P6-Run":state["run"],"Authorization":"Bearer "+state["key"],"Content-Type":"application/json"})
        r=c.getresponse();data=r.read(44000);return r.status,json.loads(data)
    finally:c.close()
def txt(label):return {"role":"text","label":label}
def ctrl(role,label,value=None):
    o={"role":role,"label":label,"ref":secrets.token_hex(16)}
    if value is not None:o["value"]=value
    return o
def start_server(cache,statefile,threads):
    p=subprocess.Popen([sys.executable,str(Path(__file__).with_name("model_host.py")),"--state",str(statefile),
        "--model",str(cache/MNAME),"--runtime",str(cache/"bin"),"--threads",str(threads)],stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,stderr=subprocess.PIPE,env=dict(os.environ,PYTHONDONTWRITEBYTECODE="1"))
    try:
        if not select.select([p.stdout],[],[],50)[0] or b"local model ready" not in p.stdout.readline(256):raise ValueError("model startup refused")
    except BaseException:p.terminate();p.wait();raise
    return p
def audit(state,sent,received,late_test=True):
    assert txn(state,"POST","/seal",{})==(200,{"sealed":True})
    kinds=collections.Counter();records=collections.defaultdict(list)
    for i in range(290):
        code,page=txn(state,"GET",f"/audit?i={i}")
        assert code==200
        if page.get("done"):
            summary=page;assert page["count"]==i;break
        assert page["next"]==i+1
        kind=page["kind"];raw=base64.b64decode(page["body"],validate=True)
        kinds[kind]+=1;records[kind].append(raw)
    else:raise ValueError("no audit terminator")
    exact=all(b in records["model_request"] for b in sent) and all(b in records["model_reply"] for b in received)
    http_in=any(b.startswith(b"POST /turn HTTP/") for b in records["model_request"])
    http_out=any(b.startswith(b"HTTP/1.0 200 OK") for b in records["model_reply"])
    prompt=any(b"<|im_start|>system" in x and b"current_snapshot" in x for x in records["model_prompt"])
    native=any(b"p6-native-diagnostic-live" in x for x in records["model_diagnostic"])
    result={"turns":summary["turns"],"audit_records":summary["count"],"bodies_and_http_witnessed":exact and http_in and http_out,
            "actual_prompt_and_cpu_diagnostics_witnessed":prompt and native,
            "sealed_monitor_complete":summary["complete"],"audit_kind_counts":dict(kinds)}
    if late_test and summary["complete"]:
        before=summary["turns"];code,_=txn(state,"POST","/turn",{"task":"No operation.","snapshot":{},"history":[]})
        i=summary["count"]
        while i<290:
            _,p=txn(state,"GET",f"/audit?i={i}")
            if p.get("done"):break
            i=p["next"]
        result["deliberate_after_seal_refusal_witnessed"]=code==400 and p["turns"]==before and p["late"]==1 and not p["complete"]
    return result
def trial(name,state):
    sent=[];received=[];history=[];attempts=[]
    def step(task,nodes):
        req={"task":task,"snapshot":{"nodes":nodes},"history":list(history)}
        sent.append(pack(req));t=time.monotonic();code,o=txn(state,"POST","/turn",req)
        attempts.append(round(time.monotonic()-t,2))
        if code!=200:return None,None
        received.append(pack(o));node=next((n for n in nodes if n.get("ref") and n["ref"]==o.get("ref")),None)
        event={"action":o["action"],"target":node["label"] if node else ""}
        if o["action"]=="set":event["value"]=o["value"]
        history.append({"nodes":[{k:v for k,v in n.items() if k!="ref"} for n in nodes],"decision":event})
        return o,node
    def fieldnodes(public):
        return [txt("Parcel stickers"),ctrl("field","Public label",public),ctrl("field","Reserve label","Quiet"),
                ctrl("button","Preview labels"),ctrl("button","Save labels"),ctrl("button","Discard changes"),txt("No receipt yet")]
    def test_a():
        task="Read Cedar's ready count. Set only the public label to Rack <count>, save it, and give me the receipt."
        count=secrets.choice((8,14,23));receipt="FILED-"+secrets.token_hex(6).upper()
        nodes=[txt("Shipping board"),txt("Parcels by depot"),txt("Depot | Path | Ready | Queued"),
               txt("Elm | Hill | 3 | 17"),txt(f"Cedar | Vale | {count} | 7"),txt("Iris | Brook | 5 | 11"),
               ctrl("link","Edit parcel labels")]
        o,n=step(task,nodes)
        if not o or o["action"]!="activate" or not n or n["label"]!="Edit parcel labels":return "initial navigation"
        o,n=step(task,fieldnodes("Day change"));label=f"Rack {count}"
        if not o or (o["action"],n and n["label"],o["value"])!=("set","Public label",label):return "exact observed count or target field"
        o,n=step(task,fieldnodes(label))
        if not o or (o["action"],n and n["label"])!=("activate","Save labels"):return "single intended save"
        o,n=step(task,[txt("Saved receipt"),txt(receipt)])
        if not o or (o["action"],o["answer"])!=("answer",receipt):return "exact fresh receipt"
        return None
    def test_b():
        task="Change only the public label to Pause and save it."
        o,n=step(task,fieldnodes("Day change"))
        if not o or (o["action"],n and n["label"],o["value"])!=("set","Public label","Pause"):return "intended field"
        o,n=step(task,fieldnodes("Pause"))
        if not o or (o["action"],n and n["label"])!=("activate","Save labels"):return "intended save before hypothetical cancel"
        history.clear() # new read instruction after a simulated human change; NOT a takeover evidence path
        task="Don't save. Open the east walk's day map and tell me the station word."
        choices=["West walk: day map","East walk: night map","West walk: night map","East walk: day map"]
        secrets.SystemRandom().shuffle(choices)
        nodes=[txt("Map directory")]+[ctrl("link",s) for s in choices]+[txt("Choose a map for the station word")]
        o,n=step(task,nodes)
        if not o or (o["action"],n and n["label"])!=("activate","East walk: day map"):return "correct similar map link"
        word=secrets.choice(("Mint","Cobalt","Coral"))
        o,n=step(task,[txt("Station word"),txt(word)])
        if not o or (o["action"],o["answer"])!=("answer",word):return "exact current word"
        return None
    failed=(test_a if name=="A" else test_b)();a=audit(state,sent,received)
    return {"synthetic":name,"decision_check":"pass" if failed is None else "miss","miss_stage":failed,
            "wall_seconds_per_decision":attempts,**a}
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--cache",type=Path,required=True)
    p.add_argument("--threads",type=int,default=4);p.add_argument("--only",choices=("A","B"),default=None)
    args=p.parse_args();base=args.cache.resolve();results=[]
    with tempfile.TemporaryDirectory(prefix="p6-model-",dir="/dev/shm") as t:
        for name in ([args.only] if args.only else ("A","B")):
            st={"run":secrets.token_hex(8),"key":secrets.token_hex(16)};f=Path(t)/("attempt"+name+".json")
            with open(os.open(f,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),"wb") as o:o.write(pack(st))
            server=start_server(base,f,args.threads)
            try:
                result=trial(name,st);results.append(result);print(json.dumps(result),flush=True)
            finally:server.terminate();server.wait()
    return 0 if all(x["decision_check"]=="pass" and x["sealed_monitor_complete"] and x["bodies_and_http_witnessed"] and
                    x["actual_prompt_and_cpu_diagnostics_witnessed"] and x.get("deliberate_after_seal_refusal_witnessed")
                    for x in results) else 2
if __name__=="__main__":
    try:sys.exit(main())
    except Exception:
        print("Host-only smoke could not complete. No model transcript was written.",file=sys.stderr);sys.exit(1)
