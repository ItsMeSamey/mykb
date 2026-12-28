from train_channels import *
from bisect import bisect_left
def tensor(a):return torch.as_tensor(a,device=device)
def load(checkpoint='refined.pt'):
    vocab=(root/'vocab').read_text().splitlines()
    words=(root/'bank').read_text().splitlines()
    freq={w:int(n) for w,n in (s.split() for s in (assets/'spoken.txt').read_text().splitlines())}
    lm=LM(len(vocab)).to(device).eval()
    lm.load_state_dict(torch.load(root/'context.pt',map_location=device))
    key,query=Tower(N).to(device),Tower(N).to(device)
    for m,p in zip((key,query),torch.load(root/checkpoint,map_location=device)):m.load_state_dict(p)
    with torch.no_grad():
        table=tensor([tokens(w) for w in words])
        bank=torch.cat([key(features(b)) for b in table.split(1024)])
    return words,vocab,lm,table,bank,query,tensor([np.log1p(freq.get(w,0)) for w in words]).float()

# Learn a log-linear fusion layer over neural logits on hard negatives.
def fit():
    words,vocab,lm,table,k,q,freq=load()
    ids={w:i for i,w in enumerate(words)}
    lut=tensor([ids.get(w,0) for w in vocab])
    data=np.load(root/'train.npy',mmap_mode='r')
    rng=np.random.default_rng(56)
    with (assets/'words.bin').open('wb') as f:
        lines=('\n'.join(words)+'\n').encode()
        f.write(struct.pack('<II',len(words),len(lines))+lines)
        emit(f,freq)
        f.write((k*127).round().char().cpu().numpy().tobytes())
    k=(k*127).round()/127
    B=128
    for complete in (False,True):
        rows=[]
        with torch.no_grad():
            for step in range(180):
                d=tensor(data[rng.integers(len(data),size=B)]).long()
                y=lut[d[:,3]]
                y[:32]=torch.randint(len(k),(32,),device=device)
                c=table[y]
                if complete:
                    lim=(torch.rand((B,1),device=device)*(c>0).sum(1,keepdim=True)).long()+1
                    x=torch.where(torch.arange(D,device=device)<lim,c,0)
                    x[::32]=noisy(c[::32])
                else:x=noisy(c)
                a=q(features(x,[0,1]))@k.T
                b=q(features(x,[1,0]))@k.T if complete else torch.zeros_like(a)
                logp=lm(d[:,:3]).log_softmax(1)
                lp=torch.full_like(a,-13.)
                lp[:,lut[2:]]=logp[:,2:].clamp(min=-15)
                lp[:32]=-13
                prefix=torch.zeros_like(a)
                exact=torch.zeros_like(a)
                for i,row in enumerate(x.tolist()):
                    w=''.join(alpha[j-1] for j in row if j)
                    prefix[i,bisect_left(words,w):bisect_left(words,w+'~')]=1
                    if w in ids:exact[i,ids[w]]=1
                top=(27*(b if complete else a)+freq+lp*.6+prefix*(20 if complete else 0)).topk(48).indices
                indices=torch.cat((y[:,None],top,(a*32+lp*.5).topk(24).indices,b.topk(12).indices,(lp+prefix*20).topk(16).indices,torch.randint(len(k),(B,32),device=device)),1)
                v=[z.gather(1,indices) for z in (a,b,lp,freq.expand_as(a),prefix,exact)]
                v[2]=(v[2]+10)/5;v[3]=v[3]/3
                rows.append((torch.stack(v,2),indices==y[:,None]))
        X,Y=[torch.cat(t) for t in zip(*rows)]
        weight=nn.Parameter(tensor([25.,0.,2.,1.,0.,0.]))
        opt=torch.optim.LBFGS([weight],max_iter=80,line_search_fn='strong_wolfe')
        def loss():
            opt.zero_grad()
            z=X@weight
            z[:,1:]=z[:,1:].masked_fill(Y[:,1:],-1000)
            l=-z.log_softmax(1)[:,0].mean()+.00002*weight.square().sum()+.25*weight[:4].clamp(max=0).square().sum()
            l.backward()
            return l
        opt.step(loss)
        print(complete,weight.tolist(),loss().item())
        with (assets/'fusion.bin').open('ab' if complete else 'wb') as f:emit(f,weight)
if __name__=='__main__':fit()
