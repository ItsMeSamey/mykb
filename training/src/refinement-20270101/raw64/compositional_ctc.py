#!/usr/bin/env python3
"""Independent gesture CTC experiment: spatial key likelihood and explicit blank,
genuine public trajectories, no personal data, no final held-out access."""
from __future__ import annotations
import argparse,json,math,os,time
from pathlib import Path
import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
import large_pilot as lp
m=lp.m;P=lp.P
KEYS=np.asarray([m.KEYS[c] for c in m.ALPHABET[:26]],dtype=np.float32)
KEYS[:,0]=KEYS[:,0]/5-.9;KEYS[:,1]-=1
class Residual(nn.Module):
 def __init__(self,h,d):
  super().__init__()
  self.depth=nn.Conv1d(h,h,5,padding=2*d,dilation=d,groups=h)
  self.norm=nn.BatchNorm1d(h)
  self.proj=nn.Sequential(nn.Conv1d(h,h*2,1),nn.SiLU(),nn.Conv1d(h*2,h,1))
 def forward(self,x):return x+self.proj(self.norm(self.depth(x)))
class GestureCTC(nn.Module):
 def __init__(self,h=160,depth=6,mixtures=3):
  super().__init__();self.h=h;self.depth=depth;self.mixtures=mixtures
  self.stem=nn.Sequential(nn.Conv1d(6,h,5,padding=2),nn.BatchNorm1d(h),nn.SiLU())
  self.blocks=nn.Sequential(*(Residual(h,(1,2,4,8,1,2)[i%6])for i in range(depth)))
  self.out=nn.Sequential(nn.BatchNorm1d(h),nn.SiLU())
  self.spatial=nn.Conv1d(h,mixtures*5,1)
  self.direct=nn.Conv1d(h,26,1)
  self.gate=nn.Conv1d(h,1,1)
  self.register_buffer('default_centers',torch.tensor(KEYS))
 def forward(self,x,centers=None):
  n=(x.shape[1]-1)//2
  a=x[:,:n]/5-.9;b=x[:,n:2*n]-1
  dx=F.pad(a[:,1:]-a[:,:-1],(1,0));dy=F.pad(b[:,1:]-b[:,:-1],(1,0))
  t=torch.linspace(0,1,n,device=x.device,dtype=x.dtype).expand_as(a)
  duration=torch.log1p(x[:,2*n:]).expand_as(a)
  y=self.out(self.blocks(self.stem(torch.stack((a,b,dx,dy,t,duration),1))))
  h=self.spatial(y).transpose(1,2).reshape(len(x),n,self.mixtures,5)
  xy=torch.stack((a,b),-1)
  mean=xy[:,:,None,:]+torch.tanh(h[...,:2])*x.new_tensor([.45,1.1])
  sigma=F.softplus(h[...,2:4])*x.new_tensor([.13,.4])+x.new_tensor([.025,.045])
  if centers is None:centers=self.default_centers[None].expand(len(x),-1,-1)
  z=(centers[:,None,None,:,:]-mean[:,:,:,None,:])/sigma[:,:,:,None,:]
  spatial=torch.logsumexp(-.5*z.square().sum(-1)-sigma.log().sum(-1)[...,None]+F.log_softmax(h[...,4],2)[...,None],dim=2)
  # A small layout-specific residual, not the only decoder: explicit
  # coordinate likelihood remains valid with adjusted target centers.
  chars=F.log_softmax(spatial+.35*self.direct(y).transpose(1,2),-1)
  gate=self.gate(y).transpose(1,2)
  return torch.cat((F.logsigmoid(-gate),F.logsigmoid(gate)+chars),-1)
def physical(w):
 return [ord(c)-96 for c in w if 'a'<=c<='z']
def eligible(w):
 x=physical(w);return 0<len(x) and len(x)+sum(a==b for a,b in zip(x,x[1:]))<=64
def batch_targets(words):
 chunks=[physical(w)for w in words];assert all(eligible(w)for w in words)
 return torch.tensor([i for c in chunks for i in c],dtype=torch.int32),torch.tensor([len(c)for c in chunks],dtype=torch.int32)
def augment(x,rng):
 # A coordinated scale/translation affects the actual gesture and all
 # runtime key centers. No gold target is supplied to the spatial head.
 b=len(x);x=x.copy()
 scale=rng.uniform(.9,1.1,size=(b,2)).astype('f4')
 off=rng.normal(0,.035,size=(b,2)).astype('f4')
 a=x[:,:64]/5-.9;y=x[:,64:128]-1
 x[:,:64]=(a*scale[:,0,None]+off[:,0,None]+.9)*5
 x[:,64:128]=y*scale[:,1,None]+off[:,1,None]+1
 c=KEYS[None]*scale[:,None,:]+off[:,None,:]
 return x,c
def run(args):
 dev=lp.setup()
 # CuDNN CTC may choose an implementation that is not bitwise deterministic.
 # Log that exception rather than hiding failed training or claiming exact seed replay.
 torch.use_deterministic_algorithms(True,warn_only=True)
 torch.backends.cudnn.deterministic=True
 v,_=lp.vocab_context();model=GestureCTC(args.width,args.depth).to(dev)
 opt=torch.optim.AdamW(model.parameters(),lr=1e-3,weight_decay=.01,foreach=False)
 rng=np.random.default_rng(53)
 selected=np.asarray([i for i,w in enumerate(v.words)if eligible(w)],dtype=np.int64)
 long=np.asarray([i for i in selected if len(physical(v.words[i]))>=13],dtype=np.int64)
 # Only train-observed labels from already admitted exact public C-hard checkpoint.
 source=lp.W/'C-real-hard/checkpoint.pt';assert m.sha(source)==lp.ANCESTOR
 ancestor=torch.load(source,map_location='cpu',weights_only=True)
 known=set(ancestor['train_public_real_labels']);del ancestor
 novel=np.asarray([i for i in selected if v.words[i]not in known],dtype=np.int64)
 shards=[lp.HighShard('swipe-1-train-0000'+suffix,'train') for suffix in ('','-boundary')]
 out=P/'E-ctc-pilot';out.mkdir(exist_ok=False)
 counts=dict(synthetic=0,real=0,real_ineligible=0,replay=0,steps=0)
 start=time.monotonic();print(json.dumps(dict(event='ctc_start',parameters=sum(p.numel()for p in model.parameters()),eligible=len(selected),excluded=len(v.words)-len(selected),width=args.width,depth=args.depth)),flush=True)
 def step(words,x,stage):
  nonlocal model,opt
  inp,centers=augment(x,rng)
  targets,length=batch_targets(words)
  opt.zero_grad(set_to_none=True)
  logits=model(torch.from_numpy(inp).to(dev),torch.from_numpy(centers).to(dev)).transpose(0,1).contiguous()
  # Explicit input lengths, no silent zero_infinity dropping impossible samples.
  input_len=torch.full((len(words),),64,dtype=torch.int32)
  loss=F.ctc_loss(logits,targets.to(dev),input_len.to(dev),length.to(dev),blank=0,reduction='mean',zero_infinity=False)
  assert bool(torch.isfinite(loss)),float(loss)
  loss.backward();torch.nn.utils.clip_grad_norm_(model.parameters(),5.,error_if_nonfinite=True);opt.step()
  counts['steps']+=1
  if counts['steps']%100==0:print(json.dumps(dict(stage=stage,counts=counts,loss=float(loss.detach()),elapsed=time.monotonic()-start)),flush=True)
 for off in range(0,len(selected),args.batch):
  if off==0:perm=rng.permutation(selected)
  ids=perm[off:off+args.batch];words=v.word_array[ids].tolist()
  x=np.stack([lp.procedural64(w,rng)for w in words])
  step(words,x,'procedural');counts['synthetic']+=len(ids)
 assert counts['synthetic']==len(selected)
 def save(tag,complete):
  rec=dict(format='mykb.compositional-ctc.pilot.v1',width=args.width,depth=args.depth,mixtures=model.mixtures,vocab=v.fingerprint,
           source=m.sha(__file__),public_train_ancestor=lp.ANCESTOR,counts=dict(counts),complete=complete,architecture='independent spatial mixture + fixed residual CTC blank',identities=[s.identity for s in shards])
  snap=dict(**rec,model=model.state_dict(),optimizer=opt.state_dict())
  dest=out/(tag+'.pt');tmp=out/(tag+'.pending')
  with tmp.open('xb')as f:torch.save(snap,f);f.flush();os.fsync(f.fileno())
  os.replace(tmp,dest);rec.update(sha256=m.sha(dest),elapsed=time.monotonic()-start,peak_alloc=torch.cuda.max_memory_allocated(dev));m.json_write(out/(tag+'.json'),rec);print(json.dumps(rec),flush=True)
 save('synthetic',False)
 for group in opt.param_groups:group['lr']=5e-4
 for shard in shards:
  perm=rng.permutation(shard.count)
  for off in range(0,shard.count,args.batch):
   ids=perm[off:off+args.batch];words,x,_=shard.batch(ids,64)
   ok=np.asarray([eligible(w)for w in words],dtype=bool);counts['real_ineligible']+=int((~ok).sum())
   words=[w for w,k in zip(words,ok)if k];x=x[ok];n=len(words)
   if not n:continue
   r=(n+1)//2;ln=r//3;un=r//3
   ri=np.r_[rng.choice(selected,r-ln-un),rng.choice(long,ln),rng.choice(novel,un)];rng.shuffle(ri)
   rw=v.word_array[ri].tolist();x=np.concatenate((x,np.stack([lp.procedural64(w,rng)for w in rw])));words+=rw
   step(words,x,'real');counts['real']+=n;counts['replay']+=r
 assert counts['real']+counts['real_ineligible']==225295
 save('real',True)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--width',type=int,default=160);p.add_argument('--depth',type=int,default=6);p.add_argument('--batch',type=int,default=128)
 run(p.parse_args())
