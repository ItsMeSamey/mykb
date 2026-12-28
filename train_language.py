"""Run from project root with .tmp/lm/eng.bz2 (Tatoeba English export)."""
import bz2, collections, hashlib, json, re, struct
from pathlib import Path
import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
root=Path('.tmp/lm')
assets=Path('app/src/main/assets')
torch.manual_seed(413)
torch.set_num_threads(2)
torch.set_float32_matmul_precision('high')
device='cuda' if torch.cuda.is_available() else 'cpu'

def corpus():
    words=collections.Counter()
    special=[]
    for f in ['chat.txt','mixed.txt']:
        special.extend([s.lower().split() for s in (assets/f).read_text().splitlines()])
    for s in special:words.update(s*100)
    rows=[]
    for line in bz2.open(root/'eng.bz2','rt'):
        s=re.findall("[a-z]+(?:'[a-z]+)?",line.split('\t')[2].lower().replace('’',"'"))
        if len(s)<2:continue
        split=int.from_bytes(hashlib.sha256(' '.join(s).encode()).digest()[:2],'little')%100
        if split>=2:words.update(s)
        rows.append((split,s))
    vocab=['^','?']+[w for w,n in words.most_common(12286)]
    ids={w:i for i,w in enumerate(vocab)}
    train,dev,test=[],[],[]
    for split,s in rows+[(99,s) for s in special]*280:
        v=[0,0,0]+[ids.get(w,1) for w in s]
        dest=test if split==0 else dev if split==1 else train
        dest.extend([v[j-3:j+1] for j in range(3,len(v)) if v[j]!=1])
    (root/'vocab').write_text('\n'.join(vocab))
    for name,data in zip(('train','dev','test'),(train,dev,test)):
        print(name,len(data),flush=True)
        np.save(root/(name+'.npy'),np.array(data,dtype=np.int16))

def emit(f,t):
    x=t.detach().float().cpu().numpy()
    f.write(x.astype('<f4').tobytes())

class LM(nn.Module):
    def __init__(self,n):
        super().__init__()
        self.table=nn.Embedding(n,32)
        self.net=nn.Sequential(nn.Linear(96,192),nn.ReLU(),nn.Dropout(.13),nn.Linear(192,64),nn.Tanh())
        self.out=nn.Linear(64,n)
    def forward(self,x):
        return self.out(self.net(self.table(x).flatten(1)))

def run():
    corpus()
    vocab=(root/'vocab').read_text().splitlines()
    m=LM(len(vocab)).to(device)
    data,dev=[torch.as_tensor(np.load(root/(f+'.npy')),device=device,dtype=torch.long) for f in ('train','dev')]
    opt=torch.optim.AdamW(m.parameters(),lr=.006,fused=device=='cuda')
    best=1e9
    for epoch in range(8):
        m.train()
        for b in data[torch.randperm(len(data),device=device)].split(2048):
            x=b[:,:3].clone()
            x[(torch.rand(x.shape,device=device)<.055)&(x!=0)]=1
            opt.zero_grad(set_to_none=True)
            with torch.autocast('cuda',dtype=torch.bfloat16,enabled=device=='cuda'):
                loss=F.cross_entropy(m(x),b[:,3])
            loss.backward()
            opt.step()
        m.eval()
        with torch.no_grad():
            hit1=hit3=loss=0
            for b in dev.split(1024):
                y=m(b[:,:3])
                loss+=F.cross_entropy(y,b[:,3],reduction='sum').item()
                ok=y.topk(3).indices.eq(b[:,3:])
                hit1+=ok[:,0].sum().item();hit3+=ok.sum().item()
            print(epoch,loss/len(dev),hit1/len(dev),hit3/len(dev),flush=True)
            if loss<best:
                best=loss
                with (assets/'context.bin').open('wb') as f:
                    names=('\n'.join(vocab)+'\n').encode()
                    f.write(struct.pack('<II',len(vocab),len(names))+names)
                    for t in m.parameters():emit(f,t)
                torch.save(m.state_dict(),root/'context.pt')
            else:break
            if epoch>=3:opt.param_groups[0]['lr']*=.7
if __name__=='__main__':run()
