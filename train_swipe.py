"""Run with a folder containing the first 20,000,001 bytes of train.jsonl and test.jsonl
from https://huggingface.co/datasets/futo-org/swipe.futo.org, revision d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566.
"""
import sys, json, re
from pathlib import Path
from collections import Counter
import numpy as np
from sklearn.linear_model import LogisticRegression

assets = Path('app/src/main/assets')
keys = {c:(i+(10-len(row))/2,j) for j,row in enumerate(('qwertyuiop','asdfghjkl','zxcvbnm')) for i,c in enumerate(row)}
counts=Counter()
for line in (assets/'counts.tsv').read_text().splitlines():
    ctx,w,n=line.split('\t')
    if ctx=='*': counts[w]+=int(n)
for line in (assets/'spoken.txt').read_text().splitlines():
    w,n=line.split()
    counts[w]+=int(n)
def sample(xy):
    d=np.r_[0,np.linalg.norm(np.diff(xy,axis=0),axis=1).cumsum()]
    return np.array([np.interp(np.linspace(0,d[-1],16),d,v) for v in xy.T]).T
words=[w for w in counts if re.fullmatch('[a-z]{2,18}',w) and len(set(w))>1]
ids={w:i for i,w in enumerate(words)}
shapes=np.array([sample(np.array([keys[c] for c in w])) for w in words])
freq=np.log1p([counts[w] for w in words])
def features(gesture):
    d=((shapes[:,[0,-1]]-gesture[[0,-1]])**2).sum((1,2))
    idx=np.where(d<6)[0]
    delta=shapes[idx]-gesture
    err=(delta**2).sum(2)
    diff=(np.diff(delta,axis=1)**2).sum(2)
    return idx,np.array([np.sqrt(err[:,0]),np.sqrt(err[:,-1]),np.sqrt(err.mean(1)),np.sqrt(err.max(1)),np.sqrt(diff.mean(1)),freq[idx]]).T
def rows(split):
    for line in (Path(sys.argv[1])/(split+'.jsonl')).open():
        if not line.endswith('\n'): continue
        item=json.loads(line)
        w=item['word'].lower()
        if not re.fullmatch('[a-z]{2,18}',w) or len(item['data'])<3: continue
        points=np.array([(p['x']*10-.5,p['y']*3-.5) for p in item['data']])
        yield w,sample(points)
def train():
    examples=[]
    for w,g in rows('train'):
        if w not in ids: continue
        idx,x=features(g)
        if ids[w] not in idx: continue
        true=x[idx==ids[w]]
        if true[0,2]>2: continue
        neg=x[idx!=ids[w]]
        examples.extend(true-neg[neg[:,2].argsort()[:8]])
    x=np.array(examples)
    m=LogisticRegression(fit_intercept=False).fit(np.vstack([x,-x]),np.repeat([1,0],len(x)))
    return m.coef_[0],len(x)
coef,n=train()
(assets/'swipe.tsv').write_text(' '.join('%.8g'%v for v in coef)+'\n')
print('Pair comparisons:',n,'weights:',coef,flush=True)
total=in_vocab=hit=first=base=0
for w,g in rows('test'):
    total+=1
    if w not in ids: continue
    in_vocab+=1
    idx,x=features(g)
    if not len(idx):continue
    top=idx[np.argsort(-x@coef)[:3]]
    first+=int(top[0]==ids[w])
    base+=int(idx[x[:,2].argmin()]==ids[w])
    hit+=int(ids[w] in top)
print(dict(total=total,in_vocab=in_vocab,top1=first,top3=hit,nearest=base))
