"""From the repo root run OPENBLAS_NUM_THREADS=1 python3 train_gesture.py DATA.
DATA contains FUTO train/test.jsonl, swipe2..5.jsonl and swipe-5/layouts/*.json (flat).
The test split is scored only. No session or contributor IDs are used.
"""
from pathlib import Path
import sys,re,orjson,math
from collections import Counter
import numpy as np
from scipy.spatial import cKDTree
from sklearn.neural_network import MLPClassifier

root=Path(sys.argv[1])
assets=Path('app/src/main/assets')
layouts={}
for file in root.glob('*.json'):
    obj=orjson.loads(file.read_bytes())
    if 'keys' in obj: layouts[file.stem]={p['letter']:(10*p['cx']-.5,3*p['cy']-.5) for p in obj['keys']}
counts=Counter()
for line in (assets/'counts.tsv').read_text().splitlines():
    k,w,n=line.split('\t')
    if k=='*':counts[w]+=int(n)
for line in (assets/'spoken.txt').read_text().splitlines():
    w,n=line.split()
    counts[w]+=int(n)
for w in (assets/'mixed.txt').read_text().split():counts[w]+=1
def sample(xy):
    xy=np.asarray(xy)
    x,y=xy.T
    d=np.empty(len(x))
    d[0]=0;d[1:]=np.hypot(np.diff(x),np.diff(y)).cumsum()
    a=grid*d[-1]
    return np.stack([np.interp(a,d,x),np.interp(a,d,y)],1)
grid=np.arange(16)/15
keys={c:(j+(10-len(row))*.5,i) for i,row in enumerate(('qwertyuiop','asdfghjkl','zxcvbnm')) for j,c in enumerate(row)}
words=[w for w in counts if re.fullmatch('[a-z]{2,18}',w) and len(set(w))>1]
ids={w:i for i,w in enumerate(words)}
bank=np.array([sample([keys[c] for c in w]) for w in words],dtype='f')
freq=np.log1p([counts[w] for w in words])
def coarse(x):return x[:,[0,4,8,12,15]].reshape(len(x),10)
tree=cKDTree(coarse(bank))
def features(a,b,f):
    d=a-b
    r=(d*d).sum(-1)
    diff=np.diff(d,axis=-2)
    return np.stack([r[...,0]**.5,r[...,-1]**.5,r.mean(-1)**.5,r.max(-1)**.5,
        ((diff*diff).sum(-1).mean(-1))**.5,f,
        r[...,2:6].mean(-1)**.5,r[...,6:10].mean(-1)**.5,r[...,10:14].mean(-1)**.5,
        np.abs(d[...,0,0]),np.abs(d[...,-1,0]),np.abs(d.mean(-2)[...,1])],-1).astype('f')
def read(file):
    g=[];y=[];labels=[];layoutStats=Counter()
    for i,line in enumerate(open(root/file,'rb')):
        r=orjson.loads(line)
        w=r['word'].lower()
        layout=r.get('layout','qwerty')
        if not isinstance(r['data'],list) or layout not in layouts or len(r['data'])<2 or len(set(w))<2:continue
        k=layouts[layout]
        if not all(c in k for c in w):continue
        xy=[(p['x']*10-.5,p['y']*3-.5) for p in r['data']]
        if file not in ('dev.jsonl','test.jsonl') and i%9==0:
            # Simulate a finger starting on a neighbouring key.
            x,z=xy[0];xy.insert(0,(x+(-1 if i%2 else 1),z))
        g.append(sample(xy));y.append(sample([k[c] for c in w]));labels.append(w);layoutStats[layout]+=1
    print(file,i+1,len(g),layoutStats,flush=True)
    return np.array(g,dtype='f'),np.array(y,dtype='f'),labels
def batches(file):
    g,y,w=read(file)
    rng=np.random.default_rng(12)
    for start in range(0,len(w),10000):
        s=slice(start,start+10000)
        a,b=g[s],y[s]
        idx=tree.query(coarse(a),k=24,workers=3)[1]
        label=np.array([ids.get(v,-1) for v in w[s]])
        others=np.where(idx!=label[:,None],((bank[idx]-a[:,None])**2).sum((2,3)),1e6)
        prior=np.array([-6.75,-2.76,1.45,-2.45,-1.25,1.19])
        cand=features(a[:,None],bank[idx],freq[idx])
        cost=-(cand[...,:6]@prior)
        cost[others>=1e6]=1e6
        top=np.argpartition(cost,3)[:,:3]
        neg=np.take_along_axis(idx,top,1)
        f=np.where(label>=0,freq[label],rng.choice(freq,len(a)))
        pos=features(a,b,f)
        bad=features(a[:,None],bank[neg],freq[neg])
        # Include distant negatives to avoid rewarding outliers.
        random=np.minimum(23,rng.integers(5,24,len(a)))
        far=np.where(others[np.arange(len(a)),random]>=1e6,(random+1)%24,random)
        bad[:,2]=cand[np.arange(len(a)),far]
        valid=(pos[:,2]<1.65)&np.isfinite(pos).all(1)
        yield np.concatenate([pos[:,None],bad],1)[valid]
if "--verify" in sys.argv:
    net=MLPClassifier()

    net.coefs_=[];net.intercepts_=[]
    for line,n in zip((assets/'gesture.net').read_text().splitlines(),[16,8,1]):
        v=np.array(line.split(),dtype='f').reshape(-1,n);net.coefs_.append(v[:-1]);net.intercepts_.append(v[-1])
    g,_,words_test=read('dev.jsonl')
    old=np.loadtxt(assets/'swipe.tsv')

    for distorted in [False,True]:
     stats=np.zeros(5,int)
     for start in range(0,len(g),8):
        a=g[start:start+8].copy()
        if distorted:
            a=np.array([sample(np.vstack([p[0]+[1.,0.],p])) for p in a])
        labels=np.array([ids.get(v,-1) for v in words_test[start:start+8]])
        d=((a[:,None,[0,-1]]-bank[None,:,[0,-1]])**2).sum((2,3))
        i,idx=np.where(d<=16)
        z=features(a[i],bank[idx],freq[idx])
        prior=z[:,:6]@old
        xx=z
        for u,v in zip(net.coefs_,net.intercepts_):xx=xx@u+v if u.shape[1]==1 else np.maximum(0,xx@u+v)
        scores=xx[:,0]+prior
        scores[z[:,2]>2]=-1e9
        prior[d[i,idx]>6]=-1e9
        stats[0]+=(labels>=0).sum()
        for j,score in enumerate([prior,scores]):
            matrix=np.full(d.shape,-1e10)
            matrix[i,idx]=score
            best=np.argsort(-matrix,axis=1)[:,:3]
            stats[1+j*2]+=(best[:,0]==labels).sum()
            stats[2+j*2]+=(best==labels[:,None]).any(1).sum()
     print(distorted,len(g),stats,flush=True)
    sys.exit()

net=MLPClassifier(hidden_layer_sizes=(16,8),batch_size=1024,random_state=12,learning_rate_init=.004)
data=[]
for file in ['swipe2.jsonl','swipe3.jsonl','swipe4.jsonl','swipe5.jsonl','train.jsonl']:
    data.extend(batches(file))
x=np.concatenate(data).reshape(-1,12)
y=np.tile([1,0,0,0],len(x)//4)
print('training',len(x),flush=True)
for i in range(7):
    net.partial_fit(x,y,classes=[0,1])
    print('epoch',i,net.loss_,flush=True)
with open(assets/'gesture.net','w') as out:
    for a,b in zip(net.coefs_,net.intercepts_):
        print(' '.join('%.8g'%v for v in np.r_[a.ravel(),b]),file=out)
g,_,words_test=read('test.jsonl')
old=np.loadtxt(assets/'swipe.tsv')
stats=np.zeros(5,int)
for start in range(0,len(g),500):
    a=g[start:start+500]
    idx=tree.query(coarse(a),k=192,workers=3)[1]
    labels=np.array([ids.get(v,-1) for v in words_test[start:start+500]])
    z=features(a[:,None],bank[idx],freq[idx])
    first=z[...,:6]@old
    first[z[...,0]**2+z[...,1]**2>6]=-1e9
    xx=z
    for u,v in zip(net.coefs_,net.intercepts_):xx=xx@u+v if u.shape[1]==1 else np.maximum(0,xx@u+v)
    scores=xx[...,0]+z[...,:6]@old
    scores[(z[...,0]**2+z[...,1]**2>16)|(z[...,2]>2)]=-1e9
    stats[0]+=(labels>=0).sum()
    for j,score in enumerate([first,scores]):
        best=np.take_along_axis(idx,np.argsort(-score)[:,:3],1)
        stats[1+j*2]+=(best[:,0]==labels).sum()
        stats[2+j*2]+=(best==labels[:,None]).any(1).sum()
print(len(g),stats)
