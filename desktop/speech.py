"""Offline dictation. Only an explicit install command contacts the network."""
import ctypes as c
import fcntl
import shutil
import hashlib
import json
import os
from pathlib import Path
import select
import subprocess
import sys
import tempfile
from urllib.request import urlopen
from zipfile import ZipFile

runtime_root = Path(os.environ.get("MYKB_RUNTIME_ROOT", Path(__file__).resolve().parent.parent / ".tmp"))
root = runtime_root / "speech"
models = {
    "US": ("vosk-model-small-en-us-0.15", "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"),
    "India": ("vosk-model-small-en-in-0.4", "20663dcac4d5cb783a579c54d98339344a688e4ec6e1b4a4b059fd1235454cc7"),
}
wheel = "https://files.pythonhosted.org/packages/fc/ca/83398cfcd557360a3d7b2d732aee1c5f6999f68618d1645f38d53e14c9ff/vosk-0.3.45-py3-none-manylinux_2_12_x86_64.manylinux2010_x86_64.whl"
lib = root / "libvosk.so"

def fetch(url, digest, dest):
    with urlopen(url) as r:
        data = r.read(64000000)
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Unexpected download")
    dest.write_bytes(data)
    return ZipFile(dest)

def install(name, digest):
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        tmp = Path(tmp)
        if not lib.exists():
            with fetch(wheel, "25e025093c4399d7278f543568ed8cc5460ac3a4bf48c23673ace1e25d26619f",tmp/"wheel") as z:
                z.extract("vosk/libvosk.so",tmp)
                for member in z.namelist():
                    if member.endswith("LICENSE"):
                        (root/"LICENSE").write_bytes(z.read(member))
                (tmp/"vosk/libvosk.so").replace(lib)
        if not (root/name).exists():
            with fetch("https://alphacephei.com/vosk/models/"+name+".zip",digest,tmp/"model") as z:
                z.extractall(tmp)
                (tmp/name).rename(root/name)
        (tmp/"active").write_text(name)
        (tmp/"active").replace(root/"active")

def recognize(stream=None):
    name = (root/"active").read_text()
    if name not in [m[0] for m in models.values()]:
        raise ValueError("Missing model")
    api=c.CDLL(str(lib))
    ptr=c.c_void_p
    def function(name, result, *args):
        fn=getattr(api, "vosk_"+name)
        fn.argtypes,fn.restype=args,result
        return fn
    function("set_log_level",None,c.c_int)(-1)
    model=function("model_new",ptr,c.c_char_p)(os.fsencode(root/name))
    if not model: raise ValueError("Model load failed")
    rec=function("recognizer_new",ptr,ptr,c.c_float)(model,16000)
    if not rec: raise ValueError("Recognizer unavailable")
    feed=function("recognizer_accept_waveform",c.c_int,ptr,c.c_char_p,c.c_int)
    final=function("recognizer_final_result",c.c_char_p,ptr)
    mic=None
    if stream is None:
        mic=subprocess.Popen(["pw-record","--raw","--rate","16000","--channels","1","--format","s16","-"],stdout=subprocess.PIPE)
        stream=mic.stdout
    try:
        while True:
            if mic and sys.stdin in select.select([stream,sys.stdin],[],[])[0]: break
            buf=stream.read(3200)
            if not buf or feed(rec,buf,len(buf))>0: break
        print(json.loads(final(rec))["text"],flush=True)
    finally:
        if mic:
            mic.terminate()
            mic.wait()
        function("recognizer_free",None,ptr)(rec)
        function("model_free",None,ptr)(model)

if __name__=="__main__":
    import asr
    root.mkdir(mode=0o700,parents=True,exist_ok=True)
    lock=(root/"models.lock").open("a")
    writing=sys.argv[1] in ("install","remove")
    try:
        fcntl.flock(lock, (fcntl.LOCK_EX if writing else fcntl.LOCK_SH) | fcntl.LOCK_NB)
    except BlockingIOError:
        sys.exit(2)
    os.set_inheritable(lock.fileno(),True)  # Keep the read lock across the decoder exec.
    if sys.argv[1]=="remove":
        key=sys.argv[2]
        if key in asr.catalog:
            folder=asr.root/key
        elif key in models:
            folder=root/models[key][0]
        else:
            sys.exit(1)
        if not folder.is_dir() or folder.is_symlink():
            sys.exit(1)
        active=root/"active"
        if active.is_file() and active.read_text().strip()==folder.name:
            active.unlink()
        shutil.rmtree(folder)
    elif sys.argv[1]=="install":
        key=sys.argv[2]
        if key not in asr.catalog:install(*models[key])
        else:
            asr.install(key)
            root.mkdir(mode=0o700,parents=True,exist_ok=True)
            (root/"next").write_text(key)
            (root/"next").replace(root/"active")
    elif (root/"active").read_text() in asr.catalog:
        key=(root/"active").read_text()
        asr.configure(key)
        source=sys.argv[1] if sys.argv[1] in ("hold","listen") else "check"
        os.execv(asr.runtime,[str(asr.runtime),asr.__file__,key,source])
    elif sys.argv[1]=="hold":recognize(sys.stdin.buffer)
    elif sys.argv[1]=="listen": recognize()
    elif sys.argv[1]=="test":
        import io
        recognize(io.BytesIO(bytes(16000)))
