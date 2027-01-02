#!/usr/bin/env python3
"""Exact compact32 alignment of alternate public FUTO train shards; genuine64."""
import hashlib,json,os,struct,sys,time
from pathlib import Path
import numpy as np
import pyarrow.parquet as pq
import derive_raw as a
P=Path(__file__).resolve().parent;D=P.parent.parent/'public-compact-v1'
raw=Path(sys.argv[1]);name=sys.argv[2]
assert name.startswith(('swipe-2-train-','swipe-3-train-','swipe-4-train-','swipe-5-train-'))
md=json.loads((D/(name+'.json')).read_text());assert a.sha(raw)==md['source_sha256'] and raw.stat().st_size==md['source_bytes']
ctx=a.context_ids(P.parent.parent/'weights-v1/context.bin')
target=a.Target(D/name,P/(name+'-x64.bin'),64)
pf=pq.ParquetFile(raw);assert pf.metadata.num_rows==md['rows']
columns=pf.schema_arrow.names
needed=['word','data'];assert all(x in columns for x in needed)
needed+= [x for x in ('sentence','word_idx','potentially_invalid_sentence','canvas_width','canvas_height','layout','language')if x in columns]
started=time.monotonic();seen=0
for batch in pf.iter_batches(batch_size=512,use_threads=False,columns=needed):
 for r in batch.to_pylist():
  seen+=1
  if isinstance(r.get('data'),str):r['data']=json.loads(r['data'])
  if not isinstance(r.get('word'),str) or not isinstance(r.get('data'),list) or not r['data']:continue
  if not isinstance(r['data'][0],dict) or not all(k in r['data'][0]for k in ('x','y','t')):continue
  try:v32=a.trace(r['data'],32)
  except (KeyError,TypeError,ValueError):continue
  if v32 is None:continue
  w=a.normalize(r['word'])
  if not target.matches(w,v32):continue
  v=a.trace(r['data'],64);assert v is not None
  sent=(r.get('sentence')or '').split();at=r.get('word_idx')
  aligned=at is not None and 0<=at<len(sent) and a.boundary(sent[at])==a.boundary(w)
  hist=[ctx.get(a.boundary(x),1)for x in sent[max(0,at-3):at]]if aligned else []
  target.append(v,([0]*3+hist)[-3:],aligned)
 if seen%16384==0:print(json.dumps(dict(rows_read=seen,accepted=target.index)),flush=True)
manifest=dict(format='u32 local label + float32[129] genuine resampling + uint16[3] left context LE',source_sha256=md['source_sha256'],source_bytes=md['source_bytes'],rows_read=seen,audit_skips=0,artifacts=[target.finish()],elapsed=time.monotonic()-started)
with (P/(name+'-x64-manifest.json')).open('x')as f:json.dump(manifest,f,sort_keys=True);f.write('\n')
print(json.dumps(manifest),flush=True)
