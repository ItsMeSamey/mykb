"""FUTO swipe.futo.org JSONL, official train/dev/test partitions. Ignore identifiers."""
import sys,orjson,re
import numpy as np
from pathlib import Path
root=Path('.tmp/lm')
for filename in sys.argv[1:]:
    path=root/filename
    traces=[];words=[]
    for line in path.open('rb'):
        r=orjson.loads(line)
        w=r['word'].lower()
        points=r.get('data')
        if not re.fullmatch("[a-z]{2,20}",w) or not isinstance(points,list) or len(points)<2:continue
        if r.get('layout','qwerty') not in ('qwerty','lithuanian_qwerty','spanish'):continue
        x,y,t=np.asarray([(p['x'],p['y'],p['t']) for p in points],dtype=np.float64).T
        t=t-t[0]
        if not 0<t[-1]<8000 or (np.diff(t)<0).any():continue
        a=np.arange(32)*(t[-1]/31)
        traces.append(np.r_[np.interp(a,t,x)*10-.5,np.interp(a,t,y)*3-.5,t[-1]/1000])
        words.append(w)
    print(filename,len(words),flush=True)
    np.savez(path.with_suffix('.npz'),x=np.asarray(traces,dtype='f'),w=np.asarray(words))
