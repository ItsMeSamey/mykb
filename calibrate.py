"""Estimate probability that overwriting a token is safe, including novel words."""
from export_model import *
def run():
    words,vocab,lm,table,k,q,freq=load()
    ids={w:i for i,w in enumerate(words)}
    novel=sorted(set(np.load(root/'train.npz')['w'].tolist())-set(words))
    unknown=tensor([tokens(w) for w in novel])
    rng=np.random.default_rng(72)
    data=np.load(root/'train.npy',mmap_mode='r')
    lang=tensor([ids.get(w,0) for w in vocab])
    k=(k*127).round()/127
    B=128
    fusion=tensor(np.fromfile(assets/'fusion.bin',dtype='f')[:6])
    rows=[]
    pairs=[s.split() for s in (assets/"typos.txt").read_text().splitlines()]
    mistakes=tensor([tokens(a) for a,w in pairs if w in ids])
    targets=tensor([ids[w] for a,w in pairs if w in ids])
    with torch.no_grad():
        for step in range(200):
            d=tensor(data[rng.integers(len(data),size=B)]).long()
            y=lang[d[:,3]]
            y[:48]=torch.randint(len(k),(48,),device=device)
            x=noisy(table[y])
            x[:24]=unknown[torch.randint(len(unknown),(24,),device=device)]
            y[:24]=-1
            select=torch.randint(len(targets),(12,),device=device)
            x[24:36]=mistakes[select];y[24:36]=targets[select]
            if step%3==0:d[:,:3]=0
            lp=torch.full((B,len(k)),-13.,device=device)
            lp[:,lang[2:]]=lm(d[:,:3]).log_softmax(1)[:,2:].clamp(min=-15)
            z=q(features(x,[0,1]))@k.T
            score=z*fusion[0]+fusion[2]*(lp+10)/5+fusion[3]*freq/3
            keep=[]
            for j,r in enumerate(x.tolist()):
                w=''.join(alpha[i-1] for i in r if i)
                score[j,bisect_left(words,w):bisect_left(words,w+'~')]+=fusion[4]
                keep.append(w not in ids and len(w)>=3)
            v,i=score.topk(2)
            row=torch.stack((v[:,0]-v[:,1],z.gather(1,i)[:,0],freq[i[:,0]]/3,torch.ones_like(y),(i[:,0]==y).float()),1)
            rows.append(row[tensor(keep)])
    r=torch.cat(rows)
    w=nn.Parameter(tensor([1.,1.,1.,0.]))
    opt=torch.optim.LBFGS([w],max_iter=60,line_search_fn='strong_wolfe')
    def loss():
        opt.zero_grad()
        l=F.binary_cross_entropy_with_logits(r[:,:4]@w,r[:,4])
        l.backward()
        return l
    opt.step(loss)
    print(len(r),w.tolist(),loss().item())
    with (assets/'fusion.bin').open('r+b') as f:f.seek(48);emit(f,w)
if __name__=='__main__':run()
