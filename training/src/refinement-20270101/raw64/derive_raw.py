"""Reconstruct EXACT previous compact32 accepted trace/label order before
writing genuine 64-point public FUTO trajectories and left context only.
No audit session labels admitted; no raw sentences/identifiers retained."""
import argparse,collections,hashlib,json,os,struct,time
from pathlib import Path
import numpy as np
import pyarrow.parquet as pq

def sha(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def normalize(w):
    return w.lower().replace("’","'").replace("‘","'")
def boundary(w):
    return normalize(w).strip(".,!?:;\"'“”‘’()[]{}")
def context_ids(path):
    with path.open('rb')as f:
        n,k=struct.unpack('<II',f.read(8));words=f.read(k).decode().splitlines()
    assert len(words)==n and words[:2]==["^","?"]
    return {w:i for i,w in enumerate(words)}
def trace(points,samples):
    t=np.asarray([p['t']for p in points],dtype=np.float64)
    if len(t)<2:return None
    t-=t[0]
    if not np.isfinite(t).all() or t[-1]<=0 or t[-1]>60000 or (np.diff(t)<0).any():return None
    x=np.asarray([p['x']for p in points],dtype=np.float64);y=np.asarray([p['y']for p in points],dtype=np.float64)
    if not np.isfinite(x).all() or not np.isfinite(y).all():return None
    u=np.linspace(0,t[-1],samples)
    return np.r_[np.interp(u,t,x)*10-.5,np.interp(u,t,y)*3-.5,t[-1]/1000].astype('<f4')

class Target:
    def __init__(self,base,high_path,samples):
        self.base=base;self.metadata=json.loads(base.with_suffix('.json').read_text())
        self.names=self.metadata['labels'];self.rows=np.memmap(base.with_suffix('.bin'),mode='r',dtype=[('label','<u4'),('trace','<f4',(65,))])
        assert len(self.rows)==self.metadata['accepted']
        self.out=high_path;self.f=high_path.with_suffix('.pending').open('xb')
        self.index=0;self.aligned=0;self.long=0;self.repeated=0;self.samples=samples;self.context=0
        self.near_miss=0;self.max_error=0.
    def matches(self,w,v):
        if self.index>=len(self.rows):return False
        row=self.rows[self.index]
        if self.names[int(row['label'])]!=w:return False
        err=float(np.max(abs(row['trace']-v)))
        if err>0:
            self.near_miss+=1
            self.max_error=max(self.max_error,err)
            return False
        return True
    def append(self,v,ctx,aligned):
        row=self.rows[self.index];w=self.names[int(row['label'])]
        self.f.write(struct.pack('<I',int(row['label']))+v.tobytes()+struct.pack('<HHH',*ctx))
        self.index+=1;self.aligned+=1
        self.context+=int(aligned);self.long+=int(len(w.replace("'",""))>=13);self.repeated+=int(any(a==b for a,b in zip(w,w[1:])))
    def finish(self):
        self.f.flush();os.fsync(self.f.fileno());self.f.close()
        if self.index!=len(self.rows):
            raise RuntimeError(f"incomplete exact 32 parity {self.base.name}: {self.index}/{len(self.rows)}, near_miss={self.near_miss}, max_error={self.max_error}")
        pending=self.out.with_suffix('.pending')
        assert pending.stat().st_size==self.index*(4+4*(2*self.samples+1)+6)
        os.replace(pending,self.out)
        return dict(source32_sha=sha(self.base.with_suffix('.bin')),source32_metadata_sha=sha(self.base.with_suffix('.json')),
            rows=self.index,exact32_label_float_parity=self.aligned,context_aligned=self.context,long13=self.long,repeated=self.repeated,
            bytes=self.out.stat().st_size,sha256=sha(self.out),file=self.out.name)

def main():
    p=argparse.ArgumentParser();p.add_argument('raw',type=Path);p.add_argument('name');p.add_argument('--samples',type=int,choices=[64,96],default=64)
    a=p.parse_args();base=Path(__file__).resolve().parents[2]/'public-compact-v1';out=Path(__file__).resolve().parent
    md=json.loads((base/(a.name+'.json')).read_text())
    assert sha(a.raw)==md['source_sha256'] and a.raw.stat().st_size==md['source_bytes']
    assert a.name.startswith('swipe-1-') and ('train' in a.name or 'validation' in a.name)
    validation='validation' in a.name
    ctx=context_ids(Path(__file__).resolve().parents[2]/'weights-v1/context.bin')
    pf=pq.ParquetFile(a.raw)
    assert pf.metadata.num_rows==md['rows']
    if validation:
        sessions=collections.Counter()
        for batch in pf.iter_batches(batch_size=4096,use_threads=False,columns=['session']):
            sessions.update(batch.column(0).to_pylist())
        counts={end:sum(n for s,n in sessions.items()if int.from_bytes(hashlib.sha256(('mykb-public-audit-v1:'+s).encode()).digest()[:8],end)%10==0)for end in ('little','big')}
        matching=[end for end,n in counts.items()if n==md['counts']['audit_held']]
        assert len(matching)==1,(counts,md['counts']['audit_held'])
        endian=matching[0]
    else:endian=None
    targets=[Target(base/a.name,out/f'{a.name}-x{a.samples}.bin',a.samples),Target(base/(a.name+'-boundary'),out/f'{a.name}-boundary-x{a.samples}.bin',a.samples)]
    started=time.monotonic();seen=0;audit_skips=0
    for batch in pf.iter_batches(batch_size=512,use_threads=False,columns=['session','word','canvas_width','canvas_height','data','sentence','word_idx','potentially_invalid_sentence']):
        for r in batch.to_pylist():
            seen+=1
            if validation and int.from_bytes(hashlib.sha256(('mykb-public-audit-v1:'+r['session']).encode()).digest()[:8],endian)%10==0:
                audit_skips+=1;continue
            if r['potentially_invalid_sentence'] or not r['word'] or not r['data'] or not r['canvas_width'] or not r['canvas_height']:continue
            w=normalize(r['word']);b=boundary(w)
            v32=trace(r['data'],32)
            if v32 is None:continue
            matches=[t for t,x in zip(targets,(w,b))if t.matches(x,v32)]
            if not matches:continue
            assert len(matches)==1,"ambiguous previously accepted trace label"
            v=trace(r['data'],a.samples);assert v is not None
            sent=(r['sentence'] or '').split();at=r['word_idx']
            aligned=at is not None and 0<=at<len(sent) and boundary(sent[at])==b
            hist=[ctx.get(boundary(x),1)for x in sent[max(0,at-3):at]]if aligned else []
            ids=([0]*3+hist)[-3:]
            matches[0].append(v,ids,aligned)
        if seen%16384==0:print(json.dumps({'rows_read':seen,'accepted':[t.index for t in targets]}),flush=True)
    manifest=dict(format=f"u32 local label + float32[{2*a.samples+1}] genuine resampling + uint16[3] left context LE",source_sha256=md['source_sha256'],source_bytes=md['source_bytes'],
        rows_read=seen,audit_skips=audit_skips,audit_hash_endian=endian,artifacts=[t.finish()for t in targets],elapsed=time.monotonic()-started)
    dest=out/f'{a.name}-x{a.samples}-manifest.json'
    with dest.open('x')as f:json.dump(manifest,f,sort_keys=True);f.write('\n')
    print(json.dumps(manifest,sort_keys=True),flush=True)
if __name__=='__main__':main()
