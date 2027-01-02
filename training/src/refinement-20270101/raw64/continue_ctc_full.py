#!/usr/bin/env python3
"""Warm continuation of E CTC on all verified genuine public train64 shards.
Train-only hard lexical negatives, targeted authentic repeated/long replay,
public synthetic coverage and atomic per-shard checkpoints."""
import argparse,collections,json,math,os,time
from pathlib import Path
import numpy as np
import torch
from torch.nn import functional as F
import large_pilot as lp
import compositional_ctc as E
m=lp.m;P=lp.P
BASE_SHA='e7d1412fa06aadc0d4aafa0c07d30328c0427710428950c86bb2dabb83986e45'
NEAR={c:[k for k,q in m.KEYS.items()if k!=c and math.dist(p,q)<=1.7]for c,p in m.KEYS.items()}
def ctc(logits,words,dev):
 target,length=E.batch_targets(words)
 n=logits.shape[0]
 lens=torch.full((len(words),),n,dtype=torch.int32,device=dev)
 l=F.ctc_loss(logits,target.to(dev),lens,length.to(dev),blank=0,reduction='none',zero_infinity=False)
 return l,length.to(dev,dtype=torch.float32)
def negative(w,known,rng):
 physical=''.join(c for c in w if c in m.KEYS)
 # Candidate words are independently known training/lexicon spellings only.
 # Distinct physical paths exclude apostrophe aliases from contradictory penalties.
 for _ in range(10):
  i=int(rng.integers(len(physical)));mode=int(rng.integers(4))
  if mode==0:
   near=NEAR[physical[i]]
   c=near[int(rng.integers(len(near)))];v=physical[:i]+c+physical[i+1:]
  elif mode==1:v=physical[:i]+physical[i+1:]
  elif mode==2:v=physical[:i]+physical[i]+physical[i:]
  else:
   if i+1>=len(physical):continue
   v=physical[:i]+physical[i+1]+physical[i]+physical[i+2:]
  if v!=physical and v in known and E.eligible(v):return v
 return None
def run(args):
 dev=lp.setup();torch.use_deterministic_algorithms(True,warn_only=True);torch.backends.cudnn.deterministic=True
 v,_=lp.vocab_context()
 source=P/'E-ctc-pilot/real.pt';rec=json.loads((source.parent/'real.json').read_text());assert m.sha(source)==BASE_SHA==rec['sha256']
 old=torch.load(source,map_location=dev,weights_only=True);assert old['vocab']==v.fingerprint and old['complete']
 net=E.GestureCTC(old['width'],old['depth'],old['mixtures']).to(dev);net.load_state_dict(old['model'])
 opt=torch.optim.AdamW(net.parameters(),lr=args.lr,weight_decay=.01,foreach=False);opt.load_state_dict(old['optimizer'])
 for p in opt.param_groups:p['lr']=args.lr
 del old
 assert args.lr>0 and args.batch>0
 allnames=[]
 for mf in sorted(P.glob('swipe-*-train-*-x64-manifest.json')):
  md=json.loads(mf.read_text())
  for a in md['artifacts']:allnames.append(a['file'].removesuffix('-x64.bin'))
 assert len(allnames)==len(set(allnames)) and all(n.startswith('swipe-')and '-train-'in n for n in allnames)
 shards=[lp.HighShard(n,'train')for n in allnames]
 # Exact actual public row count; never silently omit a failed shard.
 expected=sum(s.count for s in shards);assert expected==args.expected
 known=set(v.words)
 actual_real=set()
 pools=[]
 for s in shards:
  actual_real.update(s.names);eligible=np.asarray([E.eligible(w)for w in s.names])
  long=np.asarray([len(E.physical(w))>=13 for w in s.names])
  repeated=np.asarray([any(a==b for a,b in zip(E.physical(w),E.physical(w)[1:]))for w in s.names])
  labels=s.data['label'];pools.append((np.flatnonzero(eligible[labels]&long[labels]),np.flatnonzero(eligible[labels]&repeated[labels])))
 known.update(actual_real)
 selected=np.asarray([i for i,w in enumerate(v.words)if E.eligible(w)],dtype='int64')
 slong=np.asarray([i for i in selected if len(E.physical(v.words[i]))>=13],dtype='int64')
 novel=np.asarray([i for i in selected if v.words[i]not in actual_real],dtype='int64')
 assert len(slong)and len(novel)
 rng=np.random.default_rng(59);out=P/'E-ctc-full';start=time.monotonic()
 counts=dict(primary=0,primary_ineligible=0,synthetic=0,authentic_replay=0,hard_pairs=0,steps=0)
 first=0;first_offset=0
 if args.resume:
  src=out/(args.resume+'.pt'); receipt=json.loads((out/(args.resume+'.json')).read_text());assert m.sha(src)==receipt['sha256']
  snap=torch.load(src,map_location=dev,weights_only=True);assert snap['ancestor']==BASE_SHA and snap['trainer_sha']==m.sha(__file__) and snap['vocab']==v.fingerprint and snap['identities']==[s.identity for s in shards] and not snap['complete'] and snap['config']==dict(batch=args.batch,lr=args.lr,expected=args.expected)
  net.load_state_dict(snap['model']);opt.load_state_dict(snap['optimizer']);rng.bit_generator.state=snap['rng'];counts.update(snap['counts']);first=snap['next_shard'];first_offset=snap['next_offset'];del snap
  assert 0<=first<=len(shards) and first_offset>=0
 else:out.mkdir(exist_ok=False)
 def save(tag,complete,next_shard,next_offset=0):
  receipt=dict(format='mykb.compositional-ctc.full.v1',ancestor=BASE_SHA,trainer_sha=m.sha(__file__),architecture='E spatial mixture + fixed residual CTC',width=net.h,depth=net.depth,mixtures=net.mixtures,vocab=v.fingerprint,counts=dict(counts),complete=complete,next_shard=next_shard,next_offset=next_offset,config=dict(batch=args.batch,lr=args.lr,expected=args.expected),identities=[s.identity for s in shards])
  snap=dict(**receipt,model=net.state_dict(),optimizer=opt.state_dict(),rng=rng.bit_generator.state)
  dest=out/(tag+'.pt')
  with (out/(tag+'.pending')).open('xb')as f:torch.save(snap,f);f.flush();os.fsync(f.fileno())
  os.replace(out/(tag+'.pending'),dest)
  receipt.update(sha256=m.sha(dest),elapsed=time.monotonic()-start,peak_alloc=torch.cuda.max_memory_allocated(dev));m.json_write(out/(tag+'.json'),receipt);print(json.dumps(receipt),flush=True)
 for shard_i,s in enumerate(shards):
  if shard_i<first:continue
  perm=np.random.default_rng(np.random.SeedSequence([59,shard_i])).permutation(s.count)
  for off in range(first_offset if shard_i==first else 0,s.count,args.batch):
   ids=perm[off:off+args.batch];words,stroke,_=s.batch(ids,64)
   valid=np.asarray([E.eligible(w)for w in words]);counts['primary_ineligible']+=int((~valid).sum())
   words=[w for w,v in zip(words,valid)if v];stroke=stroke[valid];n=len(words)
   if not n:continue
   # Authentic rare-path replay: uniform shard choices from train-only lists.
   real_r=max(1,n//8);rv=[];rx=[]
   for j in range(real_r):
    prefer=j%2;choices=[i for i,p in enumerate(pools)if len(p[prefer])]
    si=choices[int(rng.integers(len(choices)))];source=shards[si];row=int(rng.choice(pools[si][prefer]))
    w,x,_=source.batch(np.array([row]),64);rv.extend(w);rx.append(x[0])
   synth=max(1,n//4);ln=synth//3;un=synth//3
   ri=np.r_[rng.choice(selected,synth-ln-un),rng.choice(slong,ln),rng.choice(novel,un)];rng.shuffle(ri)
   rw=v.word_array[ri].tolist();words+=rv+rw
   stroke=np.concatenate((stroke,np.stack(rx),np.stack([lp.procedural64(w,rng)for w in rw])))
   inputs,centers=E.augment(stroke,rng);opt.zero_grad(set_to_none=True)
   logits=net(torch.from_numpy(inputs).to(dev),torch.from_numpy(centers).to(dev)).transpose(0,1).contiguous()
   pos,targetlen=ctc(logits,words,dev)
   weights=torch.as_tensor([1+.4*(len(E.physical(w))>=13)+.2*any(a==b for a,b in zip(E.physical(w),E.physical(w)[1:]))for w in words],device=dev)
   loss=(pos/targetlen*weights).sum()/weights.sum()
   # Train-only contrastive wrong spelling, not FUTO model predictions.
   pair_idx=[];negative_words=[]
   for i,w in enumerate(words[:n]):
    if rng.random()<.5:
     z=negative(w,known,rng)
     if z is not None:pair_idx.append(i);negative_words.append(z)
   if pair_idx:
    idx=torch.as_tensor(pair_idx,device=dev)
    neg,nlen=ctc(logits[:,idx].contiguous(),negative_words,dev)
    margin=F.softplus(1.0+pos[idx]/targetlen[idx].pow(.2)-neg/nlen.pow(.2)).mean()
    loss+=.15*margin
   assert bool(torch.isfinite(loss));loss.backward();torch.nn.utils.clip_grad_norm_(net.parameters(),5.,error_if_nonfinite=True);opt.step()
   counts['primary']+=n;counts['authentic_replay']+=real_r;counts['synthetic']+=synth;counts['hard_pairs']+=len(pair_idx);counts['steps']+=1
   if counts['steps']%100==0:print(json.dumps(dict(shard=shard_i,counts=counts,loss=float(loss.detach()),elapsed=time.monotonic()-start)),flush=True)
   pause=(out/'pause-after-checkpoint').exists()
   if counts['steps']==1 or counts['steps']%500==0 or pause:
    tag=f'step-{counts["steps"]:06}'
    save(tag,False,shard_i,off+len(ids))
    if counts['steps']==1:
     ck=torch.load(out/(tag+'.pt'),map_location='cpu',weights_only=True);assert ck['next_offset']==off+len(ids) and ck['counts']==counts and ck['rng']==rng.bit_generator.state;del ck
    if pause:print(json.dumps(dict(paused_after_step=counts['steps'],next_shard=shard_i,next_offset=off+len(ids))),flush=True);return
  save(f'hard-{shard_i:02}',False,shard_i+1,0)
 assert counts['primary']+counts['primary_ineligible']==expected
 save('final',True,len(shards))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--resume');p.add_argument('--expected',required=True,type=int);p.add_argument('--batch',type=int,default=128);p.add_argument('--lr',type=float,default=2.5e-4);run(p.parse_args())
