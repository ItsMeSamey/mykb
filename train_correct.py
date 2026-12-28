"""Train the shared one-edit verifier with deterministic synthetic errors."""
from pathlib import Path
import numpy as np
from sklearn.neural_network import MLPClassifier
from collections import Counter
import string, random, math
root=Path('app/src/main/assets')
rand=random.Random(8077)
words=Counter()
for line in (root/'counts.tsv').read_text().splitlines():
    k,w,n=line.split('\t')
    if k=='*': words[w]+=int(n)
for line in (root/'spoken.txt').read_text().splitlines():
    w,n=line.split()
    words[w]+=int(n)
for w in (root/'mixed.txt').read_text().split():words[w]+=1
keys={c:(i+(10-len(row))/2,j) for j,row in enumerate(('qwertyuiop','asdfghjkl','zxcvbnm')) for i,c in enumerate(row)}
def dist(a,b):
    return math.dist(keys[a],keys[b]) if a in keys and b in keys else 2
def candidates(s):
    out=set()
    for i in range(len(s)+1):
        a,b=s[:i],s[i:]
        out.add(a+b[1:])
        out.add(a+b[1::-1]+b[2:])
        for c in string.ascii_lowercase+"'":
            out.add(a+c+b)
            if b and (dist(c,b[0])<1.9 or c=="'"):out.add(a+c+b[1:])
    out.discard(s)
    return sorted(out.intersection(words),key=lambda w:(-words[w],w))[:3]
def features(s,w,other):
    i=next((j for j,(a,b) in enumerate(zip(s,w)) if a!=b),min(len(s),len(w)))
    same=len(s)==len(w)
    swap=same and i+1<len(s) and s[i]==w[i+1] and s[i+1]==w[i]
    return [math.log1p(words[w])/10,math.log1p(other)/10,min(1,len(s)/10),i/len(s),int(swap),int(len(s)<len(w)),int(len(s)>len(w)),dist(s[i],w[i])/8 if same and not swap else 0,int(i>0),int(s[-1]==w[-1]),int("'" in w),int(s in words)]
def samples(ws):
    for w in ws:
        i=rand.randrange(len(w)-1)
        a,b=w[:i],w[i:]
        s=rand.choice([a+b[1:],a+b[:2][::-1]+b[2:],a+b[0]+b,a+rand.choice([c for c in keys if .1<dist(c,b[0])<1.6])+b[1:]])
        if s==w:continue
        for typed in [s,w]:
            options=candidates(typed)
            for opt in options:
                yield features(typed,opt,max([words[o] for o in options if o!=opt] or [0])),int(opt==w and typed!=w)
vocab=[w for w in words if w.isascii() and w.isalpha() and 5<=len(w)<=12]
rand.shuffle(vocab)
x,y=zip(*samples(vocab[:12000]))
model=MLPClassifier(hidden_layer_sizes=(16,8),activation='relu',max_iter=120,random_state=75,early_stopping=True).fit(x,y)
test_x,test_y=map(np.array,zip(*samples(vocab[12000:15000])))
probs=model.predict_proba(test_x)[:,1]
print('Train',len(y),'held out',len(test_y))
for t in (.8,.9,.93,.95,.98):
    mask=probs>=t
    print(t,mask.sum(),test_y[mask].mean())
with (root/'correct.net').open('w') as f:
    for w,b in zip(model.coefs_,model.intercepts_):
        print(*[f'{n:.8g}' for n in np.r_[w.T.ravel(),b]],file=f)
