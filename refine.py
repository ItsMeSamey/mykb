"""Refine noisy input head against hard negatives without moving the shared targets."""
from export_model import *
words,vocab,lm,table,k,q,freq=load('channels.pt')
ids={w:i for i,w in enumerate(words)}
wrong=[s.split() for s in (assets/'typos.txt').read_text().splitlines()]
wrong=[(a,w) for a,w in wrong if w in ids]
errors=tensor([tokens(a) for a,w in wrong])
correct=tensor([ids[w] for a,w in wrong])
opt=torch.optim.AdamW(q.parameters(),lr=.0005,fused=True)
for step in range(3200):
    y=torch.randint(len(k),(512,),device=device)
    c=table[y]
    x=noisy(c)
    x[:256]=noisy(x[:256])
    mode=torch.rand((len(x),1),device=device)<.15
    lim=(torch.rand((len(x),1),device=device)*(c>0).sum(1,keepdim=True)).long()+1
    x=torch.where(mode,torch.where(torch.arange(D,device=device)<lim,c,0),x)
    if step%2==0:
        a=torch.randint(len(errors),(16,),device=device)
        x[:16]=errors[a];y[:16]=correct[a];mode[:16]=False
    idx,inv=torch.cat((y,torch.randint(len(k),(16384,),device=device))).unique(return_inverse=True)
    with torch.autocast('cuda',dtype=torch.bfloat16):
        z=q(features(x,torch.cat([mode,~mode],1)))
        loss=F.cross_entropy((z@k[idx].T)*48,inv[:len(y)])
    opt.zero_grad();loss.backward();opt.step()
    if step in (2000,2700):opt.param_groups[0]['lr']*=.35
    if step%400==0:print(step,loss.item(),flush=True)
key=torch.load(root/'channels.pt',map_location=device)[0]
torch.save((key,q.state_dict()),root/'refined.pt')
with (root/'refined.bin').open('wb') as f:
    for t in list(key.values())+list(q.parameters()):emit(f,t)
