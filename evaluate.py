"""Independent keyboard tests. Run after export_model.py and training the wide tower."""
from export_model import *
import collections
def spell():
    pairs=set()
    for line in (root/'spell-errors.txt').read_text().splitlines():
        w,typos=line.lower().split(':',1)
        for a in typos.split(','):
            a=a.split('*')[0].strip()
            if a!=w and re.fullmatch('[a-z]+',a) and re.fullmatch('[a-z]+',w):pairs.add((a,w))
    return sorted(pairs-{tuple(line.split()) for line in (assets/'typos.txt').read_text().splitlines()})
def report(name,ok):
    print(name,len(ok),np.mean(ok[:,0]),np.mean(ok.any(1)),flush=True)

@torch.no_grad()
def evaluate():
    words,vocab,lm,table,k,q,freq=load()
    k=(k*127).round()/127
    ids={w:i for i,w in enumerate(words)}
    def target(ws):return tensor([ids.get(w,-1) for w in ws])[:,None]
    lang=tensor([ids.get(w,0) for w in vocab])
    held=np.load(root/'test.npy')
    special=set()
    ix={w:i for i,w in enumerate(vocab)}
    for name in ['chat.txt','mixed.txt']:
        for phrase in (assets/name).read_text().splitlines():
            s=[0]*3+[ix.get(w,1) for w in phrase.lower().split()]
            special.update(tuple(s[i:i+4]) for i in range(len(s)-3))
    held=[row for row in held.tolist() if tuple(row) not in special]
    hits=[]
    for x in tensor(held).split(512):
        hits.append(lm(x[:,:3]).topk(3).indices.eq(x[:,3:]).cpu().numpy())
    report('context, in-vocabulary excluding seed windows',np.concatenate(hits))
    s=nn.Sequential(nn.Linear(127,512),nn.ReLU(),nn.Linear(512,384),nn.ReLU(),nn.Linear(384,256),nn.ReLU(),nn.Linear(256,64)).to(device)
    s.load_state_dict({a.removeprefix('blocks.'):b for a,b in torch.load(root/'wide.pt',map_location=device).items()})
    test=np.load(root/'test.npz')
    hits=[]
    for i,x in enumerate(tensor(test['x']).split(128)):
        z=F.normalize(s(stroke(x)),dim=1)
        y=target(test['w'][i*128:i*128+len(x)].tolist())
        hits.append((40*(z@k.T)+freq).topk(3).indices.eq(y).cpu().numpy())
    report('FUTO all eligible including OOV',np.concatenate(hits))
    fusion=tensor(np.fromfile(assets/'fusion.bin',dtype='f')[:12].reshape(2,6))
    lp=torch.full_like(freq,-13.)
    lp[lang[2:]]=lm(tensor([[0,0,0]])).log_softmax(1)[0,2:].clamp(min=-15)
    for mode in (0,1):
        pairs=spell() if not mode else [(w[:3],w) for w in words if len(w)>4][::5]
        hits=[]
        for i in range(0,len(pairs),128):
            a,y=zip(*pairs[i:i+128])
            x=tensor([tokens(w) for w in a])
            u,v,l,f,p,e=fusion[mode]
            score=(u*q(features(x,[0,1]))+v*q(features(x,[1,0])))@k.T+l*(lp+10)/5+f*freq/3
            for j,w in enumerate(a):
                score[j,bisect_left(words,w):bisect_left(words,w+'~')]+=p
                if w in ids:score[j,ids[w]]+=e
            hits.append(score.topk(3).indices.eq(target(y)).cpu().numpy())
        report(['Norvig raw typo retrieval, including OOV','3-letter completion, uniform types'][mode],np.concatenate(hits))
        if not mode:
            mask=np.array([w in ids and a not in ids for a,w in pairs])
            report('Norvig target known and typo unknown',np.concatenate(hits)[mask])
if __name__=='__main__':evaluate()
