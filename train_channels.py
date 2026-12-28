"""Train typed and timed-touch queries against a shared, open word encoder."""
from train_language import *
import sys
V=27
D=20
N=2*D*V+V*V+V+D+2
alpha="abcdefghijklmnopqrstuvwxyz'"
def chars(w):
    return [alpha.index(c)+1 for c in w if c in alpha][:D]
def tokens(w):
    c=chars(w)
    return c+[0]*(D-len(c))

class Tower(nn.Module):
    def __init__(self,n):
        super().__init__()
        self.blocks=nn.Sequential(nn.Linear(n,256),nn.ReLU(),nn.Linear(256,192),nn.ReLU(),nn.Linear(192,64))
    def forward(self,x):return F.normalize(self.blocks(x).float(),dim=1)

def features(X,mode=0):
    b=len(X)
    x=X.long()
    y=torch.zeros((b,N),device=device)
    n=(x!=0).sum(1,keepdim=True)
    i=torch.arange(D,device=device)
    def add(k,valid):
        y.scatter_add_(1,k.clamp(0,N-1),valid.float())
    add(i*V+x-1,x>0)
    add((D+n-i-1)*V+x-1,x>0)
    add(2*D*V+x-1,x>0)
    add((2*D+1)*V+(x[:,:-1]-1)*V+x[:,1:]-1,x[:,1:]>0)
    add((2*D+1)*V+V*V+n-1,n>0)
    y[:,-2:]=torch.as_tensor(mode,device=device)
    return y

def noisy(x):
    b=len(x)
    i=torch.arange(D,device=device)
    for p in [.63,.23,.075]:
        n=(x!=0).sum(1,keepdim=True)
        j=(torch.rand((b,1),device=device)*(n-1).clamp(min=1)).long()
        op=torch.randint(0,5,(b,1),device=device)
        idx=i+((op==0)&(i>=j)).long()-(((op==1)|(op==4))&(i>j)).long()+((op==2)&(i==j)).long()-((op==2)&(i==j+1)).long()
        r=x.gather(1,idx.clamp(max=D-1))
        r=torch.where(((op==1)|(op==3))&(i==j),torch.randint(1,27,(b,1),device=device),r)
        x=torch.where((torch.rand((b,1),device=device)<p)&(n>=3),r,x)
    return x

def train_keys():
    lex=set((root/'vocab').read_text().splitlines()[2:])
    lex.update(line.split()[0] for line in (assets/'spoken.txt').read_text().splitlines())
    for f in ['mixed.txt','chat.txt']:lex.update((assets/f).read_text().lower().split())
    words=sorted(w for w in lex if chars(w))
    (root/'bank').write_text('\n'.join(words))
    bank=torch.tensor([tokens(w) for w in words],device=device)
    target=Tower(N).to(device)
    query=Tower(N).to(device)
    query.load_state_dict(target.state_dict())
    opt=torch.optim.AdamW([*query.parameters(),*target.parameters()],lr=.002,fused=True)
    B=1024
    eye=torch.arange(B,device=device)
    wrong=[s.split() for s in (assets/'typos.txt').read_text().splitlines()]
    pairs=torch.tensor([[tokens(a),tokens(b)] for a,b in wrong],device=device)
    for step in range(7001):
        clean=bank[torch.randint(0,len(bank),(B,),device=device)]
        b=noisy(clean)
        mode=torch.rand((B,1),device=device)<.32
        n=(clean>0).sum(1,keepdim=True)
        lim=(torch.rand((B,1),device=device)*n).long()+1
        b=torch.where(mode,torch.where(torch.arange(D,device=device)<lim,clean,0),b)
        if step%2==0:
            pair=pairs[torch.randint(0,len(pairs),(24,),device=device)]
            clean[:24]=pair[:,1];b[:24]=pair[:,0];mode[:24]=False
        with torch.autocast('cuda',dtype=torch.bfloat16):
            k=target(features(clean))
            q=query(features(b,torch.cat([mode,~mode],1)))
            score=(q@k.T).float()*34
            loss=F.cross_entropy(score,eye)
        opt.zero_grad();loss.backward();opt.step()
        if step%500==0:
            print(step,loss.item(),(score.argmax(1)==eye).float().mean().item(),flush=True)
            torch.save((target.state_dict(),query.state_dict()),root/'channels.pt')
            with (assets/'letters.bin').open('wb') as f:
                for m in [target,query]:
                    for t in m.parameters():emit(f,t)
        if step in (4200,5900):opt.param_groups[0]['lr']*=.35

def stroke(x):
    a=x[:,:32]/5-.9;b=x[:,32:64]-1
    return torch.cat([a,b,x[:,64:],a[:,1:]-a[:,:-1],b[:,1:]-b[:,:-1]],1)
def train_swipe():
    key=Tower(N).to(device)
    key.load_state_dict(torch.load(root/'channels.pt',map_location=device)[0])
    m=Tower(127)
    if 'wide' in sys.argv:
        m.blocks=nn.Sequential(nn.Linear(127,512),nn.ReLU(),nn.Linear(512,384),nn.ReLU(),nn.Linear(384,256),nn.ReLU(),nn.Linear(256,64))
    m=m.to(device)
    opt=torch.optim.AdamW(m.parameters(),lr=.002,fused=True)
    def read(name):
        z=np.load(root/(name+'.npz'))
        return z['x'],z['w'].tolist()
    chunks=[read(name) for name in ('train','swipe2','swipe3','swipe4','swipe5')]
    x=torch.tensor(np.concatenate([x for x,_ in chunks]),device=device)
    words=[w for _,ws in chunks for w in ws]
    layout={c:(i+(10-len(row))/2,j) for j,row in enumerate(['qwertyuiop','asdfghjkl','zxcvbnm']) for i,c in enumerate(row)}
    artificial=[]; extra=[]
    for w in (root/'bank').read_text().splitlines():
        pts=[layout[c] for c in w if c in layout]
        if len(pts)<2:continue
        extra.append(w)
        a=np.linspace(0,len(pts)-1,32)
        artificial.append(np.r_[*[np.interp(a,np.arange(len(pts)),v) for v in zip(*pts)],.08*(len(pts)-1)])
    ideal=torch.tensor(np.array(artificial),device=device,dtype=torch.float)
    valid,vw=read('dev')
    names=sorted(set(words+vw+extra))
    index={w:i for i,w in enumerate(names)}
    y=torch.tensor([index[w] for w in words],device=device)
    with torch.no_grad():
        k=torch.cat([key(features(b)) for b in torch.tensor([tokens(w) for w in names],device=device).split(1024)])
    print(len(x),len(names),flush=True)
    y2=torch.tensor([index[w] for w in extra],device=device)
    def test():
        with torch.no_grad():
            hit=0
            for i in range(0,4096,512):
                q=m(stroke(torch.tensor(valid[i:i+512],device=device)))
                hit+=((q@k.T).argmax(1)==torch.tensor([index[w] for w in vw[i:i+512]],device=device)).sum().item()
            return hit/4096
    best=0
    for epoch in range(32):
        for batch in torch.randperm(len(x),device=device).split(1024):
            a=x[batch].clone()
            a[:,:64]+=torch.randn_like(a[:,:64])*.035
            a[:,:3]+=torch.randn_like(a[:,:3])*.28
            z=y[batch]
            u=torch.randint(len(y2),(256,),device=device)
            sim=ideal[u].clone()
            sim[:,:64]+=torch.randn_like(sim[:,:64])*.05
            sim[:,64]*=torch.rand_like(sim[:,64])+.5
            a=torch.cat([a,sim]);z=torch.cat([z,y2[u]])
            # Repeated targets share the positive class.
            labels,inv=z.unique(return_inverse=True)
            q=m(stroke(a))
            logits=(q@k[labels].T)*40
            loss=F.cross_entropy(logits,inv)
            opt.zero_grad();loss.backward();opt.step()
        rate=test()
        print(epoch,loss.item(),rate,flush=True)
        if rate>best:
            best=rate
            torch.save(m.state_dict(),root/('wide.pt' if 'wide' in sys.argv else 'swipe.pt'))
            with ((root/'wide.bin' if 'wide' in sys.argv else assets/'trace.bin')).open('wb') as f:
                for t in m.parameters():emit(f,t)
        if epoch in (21,27):opt.param_groups[0]['lr']*=.35

if __name__=='__main__':
    if 'swipe' in sys.argv:train_swipe()
    else:train_keys()
