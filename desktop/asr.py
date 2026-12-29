"""Offline ONNX speech backend. The installer is the only network path."""
import hashlib
import json
import os
from pathlib import Path
import select
import subprocess
import sys
from urllib.request import urlopen

project = Path(__file__).resolve().parents[1]
root = Path(os.environ.get("MYKB_RUNTIME_ROOT", project / ".tmp")) / "asr"
runtime = root / "env/bin/python"
catalog = {m["id"]: m for m in json.loads((Path(os.environ.get("MYKB_ASSETS", project / "app/src/main/assets")) / "speech.json").read_text())}

catalog["small"] = dict(url="https://huggingface.co/Systran/faster-whisper-small/resolve/536b0662742c02347bc0e980a01041f333bce120/",files=[
    (name,name,digest) for name,digest in {
        "model.bin":"3e305921506d8872816023e4c273e75d2419fb89b24da97b4fe7bce14170d671",
        "config.json":"b55496ac7940a7ae47d2c01eab40edfd8701feec1229d9cce3b40014383fb828",
        "tokenizer.json":"fb7b63191e9bb045082c79fd742a3106a12c99513ab30df4a0d47fa6cb6fd0ab",
        "vocabulary.txt":"34ce3fe1c5041027b3f8d42912270993f986dbc4bb34cf27f951e34a1e453913"
    }.items()])

def configure(key):
    if key=="small":
        libs=sorted((root/"env/lib").glob("python*/site-packages/nvidia/*/lib"))
        os.environ["LD_LIBRARY_PATH"]=os.pathsep.join(map(str,libs))

def install(key):
    model = catalog[key]
    folder = root/key
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    env = dict(os.environ, UV_CACHE_DIR=str(root/"cache"))
    if not runtime.exists():
        subprocess.run(["uv","venv","--python","3.13",root/"env"],env=env,check=True)
    subprocess.run(["uv","pip","install","--python",runtime,"sherpa-onnx==1.12.31","numpy==2.5.5"],env=env,check=True)
    if key=="small":
        subprocess.run(["uv","pip","install","--python",runtime,"faster-whisper==1.2.1","ctranslate2==4.9.5",
                        "nvidia-cublas-cu12==12.9.3.13","nvidia-cudnn-cu12==9.29.0.40"],env=env,check=True)
        configure(key)
    for name,role,digest in model["files"]:
        dest=folder/role
        temp=folder/(role+".part")
        def valid(path):
            if not path.is_file():return False
            with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()==digest
        if valid(dest):continue
        with urlopen(model["url"]+name,timeout=60) as r,temp.open("wb") as f:
            while chunk:=r.read(65536):
                if f.tell()+len(chunk)>700000000:raise ValueError("Model too large")
                f.write(chunk)
        if not valid(temp):raise ValueError("Model checksum mismatch")
        temp.replace(dest)
    subprocess.run([runtime,__file__,key,"check"],check=True)

def run(key,source):
    import numpy as np
    import sherpa_onnx as s
    folder=root/key
    args={role:str(folder/role) for _,role,_ in catalog[key]["files"]}
    batch=key in ("base","small","para","conformer","fast")
    if key=="small":
        from faster_whisper import WhisperModel
        rec=WhisperModel(str(folder),device="cuda",compute_type="float16",local_files_only=True)
    elif key=="conformer":
        rec=s.OfflineRecognizer.from_nemo_ctc(**args,num_threads=2)
    elif key in ("para","fast"):
        rec=s.OfflineRecognizer.from_transducer(**args,model_type="nemo_transducer",num_threads=2)
    elif batch:
        rec=s.OfflineRecognizer.from_whisper(**args,language="",tail_paddings=1000,num_threads=2)
    else:
        rec=s.OnlineRecognizer.from_transducer(**args,model_type="zipformer2" if key in ("live","india") else "zipformer",num_threads=2)
    if source=="check":return
    if not batch:stream=rec.create_stream()
    mic=None
    if source=="listen":
        mic=subprocess.Popen(["pw-record","--raw","--rate","16000","--channels","1","--format","s16","-"],stdout=subprocess.PIPE,bufsize=0)
        data=mic.stdout
    elif source=="hold":data=sys.stdin.buffer
    else:
        import wave
        data=wave.open(source)
        assert data.getframerate()==16000 and data.getnchannels()==1 and data.getsampwidth()==2
    # Keep decoding while the shortcut is held. Only stdout at EOF inserts text.
    parts=[]
    chunks=[]
    def decode(samples):
        if not len(samples) or np.max(np.abs(samples))<.0055:return
        if key=="small":
            segments,_=rec.transcribe(samples,beam_size=1)
            text="".join(segment.text for segment in segments)
        else:
            segment=rec.create_stream()
            segment.accept_waveform(16000,samples)
            rec.decode_stream(segment)
            text=segment.result.text
        if text.strip():parts.append(text.strip())
    total=quiet=0
    last=""
    try:
        while not mic or total<16000*120:
            if mic and sys.stdin in select.select([data,sys.stdin],[],[])[0]:break
            buf=data.read(3200) if mic or source=="hold" else data.readframes(1600)
            if not buf:break
            x=np.frombuffer(buf,dtype="<i2").astype(np.float32)/32768
            total+=len(x)
            quiet=quiet+len(x) if abs(x).mean()<.0055 else 0
            if batch:
                chunks.append(x)
                if len(chunks)>=200:
                    # Choose the quietest 100 ms boundary in the last five seconds.
                    cut=min(range(150,200),key=lambda i:float(np.mean(np.abs(chunks[i]))))
                    decode(np.concatenate(chunks[:cut]))
                    del chunks[:cut]
            else:
                stream.accept_waveform(16000,x)
                while rec.is_ready(stream):rec.decode_stream(stream)
                part=rec.get_result(stream)
                if part and part!=last:
                    print("partial "+part.lower(),file=sys.stderr,flush=True)
                    last=part
            if mic and quiet>=(80000 if quiet==total else 14400):break
    finally:
        if mic:
            mic.terminate()
            mic.wait()
        elif source!="hold":data.close()
    if batch:
        if chunks:decode(np.concatenate(chunks))
        print(" ".join(parts))
    elif total!=quiet:
        stream.accept_waveform(16000,np.zeros(9600,dtype=np.float32))
        stream.input_finished()
        while rec.is_ready(stream):rec.decode_stream(stream)
        print(rec.get_result(stream).strip().lower())

if __name__=="__main__":run(*sys.argv[1:])
