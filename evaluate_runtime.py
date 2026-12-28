"""Exercise the deployed C++ engine through engine/probe.cpp with public data only."""
import subprocess,random
from evaluate import *
rng=random.Random(927)
def probe(rows):
    r=subprocess.run(['.tmp/probe'],input=''.join(w+'\n' for w in rows),text=True,stdout=subprocess.PIPE,check=True)
    out=[line.split('\t')[1].split() for line in r.stdout.splitlines()]
    assert len(out)==len(rows)
    return out
def assess(label,queries):
    choices=probe([x for x,y in queries])
    hits=np.zeros((len(choices),3),bool)
    for arr,row,(_,y) in zip(hits,choices,queries):
        for i,w in enumerate(row[::2]):arr[i]=w==y
    report(label,hits)
    return choices
vocab=(root/'vocab').read_text().splitlines()
bank=set((root/'bank').read_text().splitlines())
ix={w:i for i,w in enumerate(vocab)}
special=set()
for name in ['chat.txt','mixed.txt']:
    for phrase in (assets/name).read_text().splitlines():
        s=[0]*3+[ix.get(w,1) for w in phrase.lower().split()]
        special.update(tuple(s[i:i+4]) for i in range(len(s)-3))
windows=[row for row in np.load(root/'test.npy').tolist() if tuple(row) not in special and len(vocab[row[-1]])>3]
def text(i):return vocab[i] if i!=1 else 'unknownword'
assess('held-out 3-letter in-context', [('0 '+vocab[row[-1]][:3]+' '+' '.join(text(i) for i in row[:-1] if i),vocab[row[-1]]) for row in rng.sample(windows,5000)])
errors=rng.sample(spell(),6000)
assess('Norvig displayed', [('0 '+a,w) for a,w in errors])
filtered=[(a,w) for a,w in errors if len(a)>=3 and a not in bank]
r=assess('Norvig eligible', [('1 '+a,w) for a,w in filtered])
apply=[x[0]==w for x,(_,w) in zip(r,filtered) if x and float(x[1])>=.98]
print('applied/correct/precision',len(apply),sum(apply),np.mean(apply),flush=True)
novel=sorted(w for w in set(np.load(root/'test.npz')['w'].tolist())-bank if len(w)>=3)
z=probe(['1 '+w for w in novel])
print('novel tokens with unintended overwrite',sum(1 for x in z if x and float(x[1])>=.98),len(z))
