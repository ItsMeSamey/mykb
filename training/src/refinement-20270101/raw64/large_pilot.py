#!/usr/bin/env python3
"""Public FUTO genuine 64-point pilot, function-preserving warm morph of clean C-hard."""
import argparse,hashlib,json,math,os,sys,time
from pathlib import Path
import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
P=Path(__file__).resolve().parent;W=P.parent;D=W.parent
sys.path.insert(0,str(W))
import shared_candidate_hard as m
assert m.sha(W/'shared_candidate_hard.py')=='797e67ec1803a36a6d7d0b666686c823ffc2daeb154efbd49b218b9b70b092fe'
ANCESTOR='7c873e18009bd35ede0642915a603e68719490677bcb0829848565cfabd39769'
ROW64=np.dtype([('label','<u4'),('stroke','<f4',(129,)),('history','<u2',(3,))]);assert ROW64.itemsize==526
class Temporal64(nn.Module):
 def __init__(self,cfg):
  super().__init__();h=cfg['temporal_channels'];z=cfg['temporal_hidden']
  self.stem=nn.Conv1d(6,h,5,padding=2)
  self.blocks=nn.ModuleList(nn.Conv1d(h,h,3,padding=1) for _ in range(cfg['temporal_depth']))
  self.out=nn.Sequential(nn.Linear(4*h+1,z),nn.ReLU(),nn.Linear(z,64))
 def forward(self,x):
  n=(x.shape[1]-1)//2;assert n in (32,64)
  a=x[:,:n]/5-.9;b=x[:,n:2*n]-1
  factor=(n-1)/31
  dx=F.pad(a[:,1:]-a[:,:-1],(1,0))*factor;dy=F.pad(b[:,1:]-b[:,:-1],(1,0))*factor
  t=torch.linspace(0,1,n,device=x.device,dtype=x.dtype).expand_as(a)
  duration=torch.log1p(x[:,2*n:]);d=duration.expand_as(a)
  scale=n//32
  y=F.relu(F.conv1d(torch.stack([a,b,dx,dy,t,d],1),self.stem.weight,self.stem.bias,padding=2*scale,dilation=scale))
  for i,block in enumerate(self.blocks):
   dil=scale if i<5 else (1,2,4)[i-5]
   y=F.relu(y+F.conv1d(y,block.weight,block.bias,padding=dil,dilation=dil))
  return self.out(torch.cat([y.mean(2),y.amax(2),y[:,:,0],y[:,:,-1],duration],1))
class Large(m.SharedB):
 def __init__(self,n,cfg):
  super().__init__(n,cfg);self.gesture=Temporal64(cfg)
def morph(old,model):
 with torch.no_grad():
  for name,p in model.named_parameters():
   if not name.startswith('gesture.'):p.copy_(dict(old.named_parameters())[name])
  a=old.gesture;b=model.gesture;h=a.stem.out_channels;j=b.stem.out_channels;k=a.out[0].out_features
  b.stem.weight[:h].copy_(a.stem.weight);b.stem.bias[:h].copy_(a.stem.bias)
  for i,block in enumerate(b.blocks):
   if i<len(a.blocks):
    block.weight[:h].zero_();block.weight[:h,:h].copy_(a.blocks[i].weight);block.bias[:h].copy_(a.blocks[i].bias)
   else:block.weight.zero_();block.bias.zero_()
  b.out[0].weight[:k].zero_()
  for i in range(4):b.out[0].weight[:k,i*j:i*j+h].copy_(a.out[0].weight[:,i*h:(i+1)*h])
  b.out[0].weight[:k,-1].copy_(a.out[0].weight[:,-1]);b.out[0].bias[:k].copy_(a.out[0].bias)
  b.out[2].weight.zero_();b.out[2].weight[:,:k].copy_(a.out[2].weight);b.out[2].bias.copy_(a.out[2].bias)
def procedural64(word,rng):
 # Physical letters only; true synthetic trajectory from continuous knots, not compact32 interpolation.
 letters=word.replace("'","");centres=np.array([m.KEYS[c] for c in letters],float)
 centres+=rng.normal(0,float(rng.uniform(.05,.26)),centres.shape)+rng.normal(0,.08,2)
 points=[centres[0]];times=[0.];total=0.
 if len(centres)==1:
  total=float(rng.uniform(.045,.19));points.append(centres[0]+rng.normal(0,.03,2));times.append(total)
 for i,(a,b) in enumerate(zip(centres,centres[1:])):
  v=b-a;dist=float(np.linalg.norm(v));repeat=letters[i]==letters[i+1]
  travel=(.035+.018*dist)*float(rng.lognormal(0,.44))
  if repeat and rng.random()<.62:travel=max(travel,.055)
  normal=np.array([-v[1],v[0]])/(dist+1e-6)
  mid=(a+b)/2+normal*float(rng.normal(0,.15))+rng.normal(0,.04,2)
  if repeat:mid+=rng.normal(0,.16,2)
  for t in (.2,.4,.6,.8):
   points.append((1-t)**2*a+2*t*(1-t)*mid+t*t*b);times.append(total+travel*t)
  if dist>.4 and rng.random()<.24:
   points.append(b+v/dist*float(rng.uniform(.05,.25)));times.append(total+travel*.9)
  points.append(b);times.append(total+travel);total+=travel
  if (repeat and rng.random()<.6) or rng.random()<.22:
   total+=float(rng.uniform(.012,.10));points.append(b+rng.normal(0,.03,2));times.append(total)
 grid=np.linspace(0,total,64);points=np.asarray(points)
 path=np.column_stack([np.interp(grid,times,points[:,i]) for i in range(2)])
 path+=rng.normal(0,float(rng.choice([0.,.015,.035,.05])),path.shape)+np.linspace(0,1,64)[:,None]*rng.normal(0,.08,2)
 return np.r_[path[:,0],path[:,1],total].astype(np.float32)
def vocab_context():
 v=m.Vocabulary(D/'weights-v1/words.bin',D/'weights-v1/context.bin',D/'esdb/large-extra.txt','03df20297addc0fc59dfeee697df8d9fc7b3de51afeaaf6e104cafb6531dad87','https://github.com/en-wl/wordlist-diff/tree/fb126c0b3666c73ee6e2e76a0302c3725cca0ac7','ESDB/SCOWL permissive copyright notice, Kevin Atkinson 2000-2026; see Copyright',D/'esdb/large-proof.json','a671647c336075006866caaabe13c554e27e439450a467860eab5f977d54e572')
 ctx=m.ContextData(D/'eng_sentences.tsv.bz2','97eeb4cdb9ea60c4c90501fbf50b39896e2effa99bf44690da876e5b74f83ebf',v,250000,4096)
 return v,ctx
class HighShard:
 def __init__(self,name,split):
  self.old=m.Shard(D/'public-compact-v1'/f'{name}.bin',{split})
  root=name.removesuffix('-boundary')
  mf=json.loads((P/f'{root}-x64-manifest.json').read_text())
  md=next(x for x in mf['artifacts'] if x['file']==f'{name}-x64.bin')
  self.path=P/md['file'];self.count=md['rows'];self.names=self.old.names
  assert self.count==self.old.count==md['exact32_label_float_parity']==md['context_aligned']
  assert md['sha256']==m.sha(self.path) and md['source32_sha']==self.old.identity['compact_sha256']
  assert self.path.stat().st_size==self.count*ROW64.itemsize
  self.data=np.memmap(self.path,mode='r',dtype=ROW64,shape=(self.count,))
  self.identity=md
 def batch(self,ids,samples=64):
  rows=self.data[ids];old_labels=self.old.data[ids]['label'];assert np.array_equal(rows['label'],old_labels)
  labels=[self.names[int(i)]for i in old_labels]
  stroke=np.array(rows['stroke'] if samples==64 else self.old.data[ids]['stroke'],dtype=np.float32,copy=True)
  hist=rows['history'].copy()
  return labels,stroke,hist
def load_ancestor(v,device):
 path=W/'C-real-hard/checkpoint.pt';snap=m.checkpoint_load(path,ANCESTOR,v,device)
 assert snap['state']['complete'] and snap['config']['stage']=='real'
 old=m.SharedB(len(v.context),snap['architecture']).to(device);old.load_state_dict(snap['model'])
 cfg=dict(snap['architecture'],temporal_channels=320,temporal_hidden=512,temporal_depth=8)
 model=Large(len(v.context),cfg).to(device);morph(old,model)
 return old,model,snap
def setup():
 os.environ.setdefault('CUBLAS_WORKSPACE_CONFIG',':4096:8');torch.set_num_threads(2);torch.manual_seed(43)
 torch.use_deterministic_algorithms(True);torch.backends.cuda.matmul.allow_tf32=False;torch.backends.cudnn.allow_tf32=False
 dev=torch.device('cuda:0');torch.cuda.set_per_process_memory_fraction(1792*1024**2/torch.cuda.get_device_properties(dev).total_memory,dev)
 torch.cuda.manual_seed(43);return dev
def train(args):
 dev=setup();v,ctx=vocab_context();old,model,snap=load_ancestor(v,dev)
 train_shards=[HighShard('swipe-1-train-0000'+suffix,'train')for suffix in ('','-boundary')]
 _,x,_=train_shards[0].batch(np.arange(256),32);t=torch.from_numpy(x).to(dev)
 with torch.no_grad():
  a=old.gesture_query(t);b=model.gesture_query(t);delta=(a-b).abs().max().item()
  assert torch.allclose(a,b,rtol=1e-4,atol=2e-6),delta
  assert all(torch.equal(p,dict(model.named_parameters())[n])for n,p in old.named_parameters()if not n.startswith('gesture.'))
 print(json.dumps(dict(event='warm_morph',max_abs32=delta,old_params=sum(p.numel()for p in old.parameters()),new_params=sum(p.numel()for p in model.parameters()),old_gesture=sum(p.numel()for p in old.gesture.parameters()),new_gesture=sum(p.numel()for p in model.gesture.parameters()))),flush=True)
 old_opt=torch.optim.AdamW(old.parameters(),lr=7.5e-5,weight_decay=.01,foreach=False);old_opt.load_state_dict(snap['optimizer'])
 opt=torch.optim.AdamW([{'params':list(model.gesture.parameters()),'lr':1.5e-4},{'params':[p for n,p in model.named_parameters() if not n.startswith('gesture.')],'lr':2e-5}],weight_decay=.01,foreach=False)
 old_params=dict(old.named_parameters())
 for n,p in model.named_parameters():
  if not n.startswith('gesture.') and old_params[n] in old_opt.state:opt.state[p]=old_opt.state[old_params[n]]
 del old_opt,old,old_params
 known=set(snap['train_public_real_labels'])
 long=np.array([i for i,w in enumerate(v.words)if len(w.replace("'",""))>=13]);novel=np.array([i for i,w in enumerate(v.words)if w not in known])
 rng=np.random.default_rng(43);seen=0;replay=0;steps=0;losses={};start=time.monotonic();out=P/'D-large-pilot'
 out.mkdir(exist_ok=False)
 for s in train_shards:
  perm=rng.permutation(s.count)
  for off in range(0,s.count,args.batch):
   ids=perm[off:off+args.batch]
   # Real 32 on every eighth batch preserves native compact-input parity, without inventing high-resolution data.
   n=32 if steps%8==0 else 64
   words,x,hist=s.batch(ids,n)
   rn=(len(ids)+1)//2;ln=rn//3;un=rn//3
   rid=np.r_[rng.integers(len(v.words),size=rn-ln-un),rng.choice(long,ln),rng.choice(novel,un)];rng.shuffle(rid)
   rw=v.word_array[rid].tolist();proc=m.procedural if n==32 else procedural64
   x=np.concatenate((x,np.stack([proc(w,rng)for w in rw])));words+=rw
   opt.zero_grad(set_to_none=True)
   ls=m.retrieval_losses(model,v,words,x,rng,384,dev,384)
   ls['context']=m.context_loss(model,v,ctx,rng,96,384,dev)
   loss=(1.5*ls['prefix']+ls['correction']+2*ls['swipe']+ls['context'])/5.5
   assert bool(torch.isfinite(loss));loss.backward();torch.nn.utils.clip_grad_norm_(model.parameters(),1.,error_if_nonfinite=True);opt.step()
   seen+=len(ids);replay+=rn;steps+=1;losses={k:float(val.detach())for k,val in ls.items()}
   if steps%100==0:print(json.dumps(dict(steps=steps,real=seen,replay=replay,losses=losses,elapsed=time.monotonic()-start)),flush=True)
 assert seen==sum(s.count for s in train_shards)==225295
 result=dict(format='mykb.shared-large-pilot.v1',architecture=model.cfg,ancestor=ANCESTOR,trainer_sha=m.sha(__file__),vocab=v.fingerprint,model=model.state_dict(),optimizer=opt.state_dict(),train_labels=sorted(known),complete=True,real=seen,replay=replay,steps=steps,identities=[s.identity for s in train_shards])
 path=out/'checkpoint.pt'
 with (out/'checkpoint.pending').open('xb')as f:torch.save(result,f);f.flush();os.fsync(f.fileno())
 os.replace(out/'checkpoint.pending',path)
 receipt={k:v for k,v in result.items()if k not in ('model','optimizer','train_labels')};receipt.update(sha256=m.sha(path),elapsed=time.monotonic()-start,peak_alloc=torch.cuda.max_memory_allocated(dev));m.json_write(out/'receipt.json',receipt);print(json.dumps(receipt),flush=True)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--batch',type=int,default=96);train(p.parse_args())
