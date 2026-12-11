#!/usr/bin/env python3
"""ONLINE preparation only. Static public downloads; never run during a P6 task."""
import argparse, hashlib, json, os, platform, shutil, subprocess, sys, tarfile, urllib.request, zipfile
from pathlib import Path
from model_host import BINS, MNAME, MREV, MSHA, MSIZE, digest
CPP="74d4f5b041ad837153b0e90fc864b8290e01d8d5"
ZSHA="10195e6ccc8ef5908e6d5842f9ca34389a22338b0d6ab618cfa0f909b461a28e"
TSHA="8dd9fcc7c17f972673960ffdcc7521f52de5a9ec594aa6acebd9dfd8c17c0a5c"
ARCH="llama-b5046-bin-ubuntu-x64.zip"
SRC="llama-b5046-headers.tar.gz"
def fetch(url,target,sha,size=None):
    if target.is_file():
        if (size is None or target.stat().st_size==size) and digest(target)==sha:
            print("Verified",target.name,flush=True);return
        raise ValueError("existing file fails its pinned hash: "+target.name+"; move it aside first")
    tmp=target.with_suffix(target.suffix+".partial")
    start=tmp.stat().st_size if tmp.exists() else 0
    if size and start==size and digest(tmp)==sha:os.replace(tmp,target);return
    req=urllib.request.Request(url,headers=({"Range":f"bytes={start}-"} if start else {}))
    with urllib.request.urlopen(req,timeout=120) as res:
        if start and res.status==206:
            if not res.headers.get("Content-Range","").startswith(f"bytes {start}-"):raise ValueError("bad resume response")
            mode="ab"
        else: mode="wb";start=0
        print("Fetching",target.name,"from byte",start,flush=True)
        count=start
        with open(tmp,mode) as f:
            for chunk in iter(lambda:res.read(1<<20),b""):
                count+=len(chunk)
                if count>(size if size else 45_000_000):raise ValueError("download too large")
                f.write(chunk)
    if (size is not None and count!=size) or digest(tmp)!=sha:raise ValueError("pin mismatch for "+target.name)
    os.replace(tmp,target);print("Verified",target.name,flush=True)
def prepare(base):
    if platform.system()!="Linux" or platform.machine()!="x86_64":raise ValueError("Linux x86-64 is required")
    if not shutil.which("g++"):raise ValueError("a system C++17 compiler (g++) is required")
    base.mkdir(parents=True,exist_ok=True);d=base/"bin";d.mkdir(exist_ok=True)
    fetch(f"https://github.com/ggml-org/llama.cpp/releases/download/b5046/{ARCH}",base/ARCH,ZSHA,28537350)
    fetch(f"https://codeload.github.com/ggml-org/llama.cpp/tar.gz/{CPP}",base/SRC,TSHA)
    with zipfile.ZipFile(base/ARCH) as z:
        for name in list(BINS)+["LICENSE","LICENSE.linenoise.cpp"]:
            with z.open("build/bin/"+name) as r,(d/name).open("wb") as f:shutil.copyfileobj(r,f)
    ih=base/"include";ih.mkdir(exist_ok=True)
    with tarfile.open(base/SRC,"r:gz") as tar:
        prefix="llama.cpp-"+CPP+"/"
        hfiles=[m for m in tar if m.isfile() and any(m.name.startswith(prefix+x) for x in ("include/","ggml/include/"))
                and m.name.endswith(".h") and m.size<2_000_000 and "/" not in m.name.rsplit("/",1)[-1]]
        if not 4<len(hfiles)<128:raise ValueError("unexpected upstream header set")
        for m in hfiles:
            with tar.extractfile(m) as f,(ih/Path(m.name).name).open("wb") as o:shutil.copyfileobj(f,o)
    for name,sha in BINS.items():
        if digest(d/name)!=sha:raise ValueError("runtime pin mismatch")
    cpp=Path(__file__).with_name("infer.cpp")
    subprocess.run(["g++","-O2","-std=c++17","-I"+str(ih),str(cpp),"-L"+str(d),"-Wl,-rpath,$ORIGIN",
                    "-Wl,-rpath-link,"+str(d),"-lllama","-lggml","-lggml-base","-o",str(d/"p6-infer")],check=True)
    (d/"p6-infer.sha256").write_text(digest(d/"p6-infer")+"\n",encoding="ascii")
    fetch(f"https://huggingface.co/Qwen/Qwen2.5-7B-Instruct-GGUF/resolve/{MREV}/{MNAME}?download=true",
          base/MNAME,MSHA,MSIZE)
    print("Prepared. Disconnect host and phone networking before the probe.",flush=True)
if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--cache",type=Path,required=True);args=p.parse_args()
    try: prepare(args.cache.resolve())
    except Exception as e:print("Preparation failed:",str(e),file=sys.stderr);sys.exit(1)
