"""Full one epoch public FUTO real + equal rich synthetic, four resumable phases.
Every eligible real row appears exactly once in frozen global roster.
No final labels; old C entirely untouched. Store active E+optimizer only.
"""
import pathlib,hashlib,json,os,sys,collections,math,struct,time,concurrent.futures
P=pathlib.Path(os.environ['MYKB_CTC_RAW_ROOT']);O=pathlib.Path(os.environ['MYKB_CTC_RESULT']);B=pathlib.Path(os.environ['MYKB_CTC_BINDING'])
assert P.resolve()==P and O.resolve()==O and B.resolve()==B and P.name=='raw64' and P.parent.parent.parent==O.parent==B.parent
sys.path.insert(0,str(P))
import numpy as np,torch
from torch.nn import functional as F
import large_pilot as lp,compositional_ctc as E
from rich_trajectory import physical,bucket,make
m=lp.m;ROOT=P.parent.parent;BASE='82fadf667c5e72d884f4d7ac8781e17d3f2d19be53b70d3f040a2d616dcbc523'
SEED=20270105;PHASES=4;BATCH=64
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def h(s):return hashlib.sha256(s.encode()).hexdigest()
def digest(t):return hashlib.sha256(t.detach().cpu().contiguous().numpy().tobytes()).hexdigest()
def put(p,r):
 with p.open('x')as f:json.dump(r,f,sort_keys=True,allow_nan=False);f.write('\n');f.flush();os.fsync(f.fileno())
def proportions(n):
 weights=(32,12,12,8);raw=[n*w//64 for w in weights]
 for i in sorted(range(4),key=lambda i:(-(n*weights[i]%64),i))[:n-sum(raw)]:raw[i]+=1
 assert sum(raw)==n;return raw
def main():
 phase=int(sys.argv[1]);assert sys.argv[1:]==[str(phase)] and 0<=phase<PHASES
 torch.set_num_threads(1);torch.set_num_interop_threads(1);torch.manual_seed(SEED);torch.cuda.manual_seed(SEED)
 assert torch.cuda.is_available();torch.use_deterministic_algorithms(True,warn_only=True);torch.backends.cuda.matmul.allow_tf32=False;torch.backends.cudnn.allow_tf32=False;torch.backends.cudnn.deterministic=True;torch.backends.cudnn.benchmark=False
 dev=torch.device('cuda:0');cap=1792*1024**2;free,_=torch.cuda.mem_get_info(dev);assert free>=cap+512*1024**2;torch.cuda.set_per_process_memory_fraction(cap/torch.cuda.get_device_properties(dev).total_memory,dev);torch.cuda.reset_peak_memory_stats(dev)
 prior=json.loads((P/'E-ctc-full/final.json').read_text());assert prior['complete'] and prior['sha256']==BASE and prior['counts']['primary']==1042728
 source=P/'E-ctc-full/final.pt';assert sha(source)==BASE;snap=torch.load(source,map_location='cpu',weights_only=True);assert snap['complete'] and (snap['width'],snap['depth'],snap['mixtures'])==(160,6,3)
 net=E.GestureCTC(160,6,3);net.load_state_dict(snap['model'],strict=True);del snap
 active=('blocks.4.','blocks.5.','out.','spatial.','direct.','gate.');chosen=lambda n:any(n.startswith(p)for p in active)
 frozen={n:digest(t)for n,t in net.state_dict().items()if not chosen(n)}
 bind=json.loads((B/'phase-binding.json').read_text());assert bind['phase']==phase and bind['phases']==PHASES and bind['ancestor']==BASE
 corpus=ROOT/'multilingual';r=json.loads((corpus/'receipt.json').read_text());assert r['no_upstream_eval_member_opened'] and r['synthetic_only']
 for f in ('train-words.tsv','held-shape-hashes.txt','ATTRIBUTION.txt'):assert sha(corpus/f)==r['files'][f]
 corpus_sha=sha(corpus/'receipt.json');assert corpus_sha==bind['corpus_receipt_sha']
 profile=json.loads((B/'train-geometry-profile.json').read_text());profile_sha=sha(B/'train-geometry-profile.json');assert profile_sha==bind['geometry_profile_sha']
 held=set((corpus/'held-shape-hashes.txt').read_text().splitlines())
 allowed=lambda w:h('mykb-held-shape:'+physical(w))not in held and E.eligible(w)
 shards=[lp.HighShard(i['file'].removesuffix('-x64.bin'),'train')for i in prior['identities']]
 assert [s.identity for s in shards]==prior['identities'] and sum(s.count for s in shards)==1042728
 rosters=[];orders=[];batches=[]
 for si,sh in enumerate(shards):
  ok=np.asarray([allowed(w)for w in sh.names],dtype=bool);ix=np.flatnonzero(ok[sh.old.data['label']])
  rng=np.random.default_rng(np.random.SeedSequence([SEED,si]));rng.shuffle(ix)
  assert len(ix)==len(np.unique(ix));orders.append(ix)
  rosters.append(dict(shard=sh.identity['file'],available=sh.count,eligible=len(ix),indices_sha=hashlib.sha256(ix.astype('<u8').tobytes()).hexdigest()))
  batches.extend((si,off)for off in range(0,len(ix),BATCH))
 total=sum(len(ix)for ix in orders);assert 0<total<=1042728
 bounds=[len(batches)*i//PHASES for i in range(1,PHASES)];bounds=[0,*bounds,len(batches)]
 begin,end=bounds[phase:phase+2];assert end>begin
 roster_sha=h(json.dumps(rosters,sort_keys=True,separators=(',',':')))
 if phase>0:assert bind['global_roster_sha']==roster_sha and bind['previous_end']==begin and bind['eligible_total']==total
 # Actual continuation state uses only independently complete prior phase,
 # or approved old E / actual pilot as starting weight for phase0.
 prev=None;used=set();ancestry=set()
 if bind['start_kind']!='old-e':
  p=B/bind['checkpoint_name'];assert sha(p)==bind['checkpoint_sha']
  snap=torch.load(p,map_location='cpu',weights_only=True);assert snap['complete'] and snap['ancestor']==BASE and snap['frozen_sha256']==frozen
  if phase==0:
   assert bind['start_kind']=='pilot' and snap['format']=='mykb.open-ctc-warm-pilot.v1'
   pr=B/'pilot-train-receipt.json';assert sha(pr)==bind['pilot_receipt_sha']
   receipt=json.loads(pr.read_text());assert receipt['complete'] and receipt['train_only'] and receipt['no_validation_or_final_or_user'] and receipt['delta_sha256']==bind['checkpoint_sha'] and receipt['trained_shapes_sha']==bind['pilot_shapes_sha']
   p=B/'pilot-trained-shape-hashes.txt';assert sha(p)==bind['pilot_shapes_sha'];ancestry=set(p.read_text().splitlines())
   assert not used&held
  else:
   assert bind['start_kind']=='full-checkpoint' and snap['format']=='mykb.open-ctc-full.v1' and snap['phase']==phase-1 and snap['end']==begin and snap['global_roster_sha']==roster_sha and snap['corpus_receipt_sha']==corpus_sha and snap['pilot_shapes_sha']==bind.get('pilot_shapes_sha')
   p=B/'trained-shape-hashes.txt';assert sha(p)==bind['previous_shapes_sha'];ancestry=set(p.read_text().splitlines());prev=snap['optimizer']
  state=net.state_dict();assert set(snap['active'])=={n for n in state if chosen(n)}
  net.load_state_dict({n:snap['active'].get(n,t)for n,t in state.items()},strict=True);del snap
 else:assert phase==0 and bind.get('pilot_shapes_sha') is None
 assert not ancestry&held
 net.to(dev);net.eval()
 for n,t in net.named_parameters():t.requires_grad_(chosen(n))
 for z in (net.blocks[4],net.blocks[5],net.out,net.spatial,net.direct,net.gate):z.train()
 params=[p for p in net.parameters()if p.requires_grad];opt=torch.optim.AdamW(params,lr=5e-5,weight_decay=.01,foreach=False)
 if prev is not None:opt.load_state_dict(prev);del prev
 before={n:digest(t)for n,t in net.state_dict().items()if chosen(n)}
 # Complete public TRAIN lexical pools; deterministic cyclic broad coverage
 # with 25% challenge batches, no arbitrary dictionary constraint at inference.
 words=set()
 with (ROOT/'weights-v1/words.bin').open('rb')as f:n,k=struct.unpack('<II',f.read(8));v=f.read(k).decode().splitlines();assert len(v)==n;words.update(v)
 words.update((ROOT/'esdb/large-extra.txt').read_text().splitlines());words.update((P/'futo-baseline/public-train-labels.txt').read_text().splitlines())
 banks={'en':{physical(w)for w in words if allowed(w)and 2<=len(physical(w))<=32}}
 for line in (corpus/'train-words.tsv').read_text().splitlines():
  lang,w,fam,tag=line.split('\t')
  # Additional CC0 Wikidata aliases/CC BY COMI text stay in known lane names.
  assert lang in ('hi','hinglish','pa-mixed')
  if allowed(w)and 2<=len(physical(w))<=32:banks.setdefault(lang,set()).add(physical(w))
 langs=('en','hi','hinglish','pa-mixed');assert set(banks)==set(langs) and all(banks.values())
 lexical={}
 for li,lang in enumerate(langs):
  p=sorted(banks[lang]);g=np.random.default_rng(np.random.SeedSequence([SEED,99,li]));g.shuffle(p)
  long=[w for w in p if len(w)>=9];repeat=[w for w in p if bucket(w)[1]];assert long and repeat
  lexical[lang]=(p,long,repeat)
 # Pure per-global-batch RNG means a phase resume never changes future data.
 def prepare(step):
  si,off=batches[step];ix=orders[si][off:off+BATCH];rw,rx,_=shards[si].batch(ix,64);n=len(rw)
  assert n and all(allowed(w)for w in rw)
  rng=np.random.default_rng(np.random.SeedSequence([SEED,7,step]));rx,rc=E.augment(rx,rng)
  sw=[];sx=[];sc=[];c=collections.Counter()
  for li,(lang,nl)in enumerate(zip(langs,proportions(n))):
   broad,long,repeat=lexical[lang]
   # Three broad batches per four, remaining alternates long/repeat subgroups.
   if step%4!=3:pool=broad;slot=(step-step//4)
   else:pool=long if (step//4)%2==0 else repeat;slot=step//8
   stride=(32,12,12,8)[li]
   for j in range(nl):
    w=pool[(slot*stride+j)%len(pool)]
    label,trace,centers,flags=make(w,m.KEYS,profile,rng)
    for attempt in range(12):
     if allowed(label):break
     label,trace,centers,flags=make(w,m.KEYS,profile,rng)
    assert allowed(label);sw.append(label);sx.append(trace);sc.append(centers);c['synthetic:'+lang]+=1
    for k,v in flags.items():c[k]+=int(v)
    c['synthetic_repeat']+=int(bucket(label)[1]);c['synthetic_long']+=len(label)>=9
  assert len(sw)==n
  return rw,sw,np.concatenate((rx,np.stack(sx))),np.concatenate((rc,np.stack(sc))),c
 # Source supports one-bound future producer only if root approved 2-CPU
 # profile; ordinary 1-CPU actual runs serial without any extra worker.
 prefetch=bind.get('prefetch',False);assert os.sched_getaffinity(0)==({8,9}if prefetch else{8})
 # Real paired preparation parity witness (same deterministic per-batch
 # source, no optimizer or GPU output duplicated).
 prep_parity=None
 if prefetch:
  first=prepare(begin)
  with concurrent.futures.ThreadPoolExecutor(max_workers=1)as pool:second=pool.submit(prepare,begin).result()
  assert first[:2]==second[:2] and first[4]==second[4] and np.array_equal(first[2],second[2]) and np.array_equal(first[3],second[3])
  prep_parity=hashlib.sha256(first[2].tobytes()+first[3].tobytes()).hexdigest()
  del first,second
 def prepared():
  if not prefetch:
   for step in range(begin,end):yield step,prepare(step)
  else:
   with concurrent.futures.ThreadPoolExecutor(max_workers=1)as pool:
    pending=pool.submit(prepare,begin)
    for step in range(begin,end):
     batch=pending.result();pending=pool.submit(prepare,step+1)if step+1<end else None
     yield step,batch
 stats=collections.Counter();start=time.monotonic();losses=[];batch_hash=hashlib.sha256()
 for step,(rw,sw,inp,centers,c)in prepared():
  words=rw+sw;used.update(h('mykb-held-shape:'+physical(w))for w in words);assert not used&held
  batch_hash.update(struct.pack('<QQ',step,len(words)));batch_hash.update(inp.astype('<f4',copy=False).tobytes());batch_hash.update(centers.astype('<f4',copy=False).tobytes());batch_hash.update(('\0'.join(words)+'\0').encode())
  targets,length=E.batch_targets(words);opt.zero_grad(set_to_none=True)
  logits=net(torch.from_numpy(inp).to(dev),torch.from_numpy(centers).to(dev)).transpose(0,1).contiguous()
  lens=torch.full((len(words),),64,dtype=torch.int32)
  loss=F.ctc_loss(logits,targets.to(dev),lens.to(dev),length.to(dev),blank=0,reduction='mean',zero_infinity=False)
  assert bool(torch.isfinite(loss));loss.backward();torch.nn.utils.clip_grad_norm_(params,5.,error_if_nonfinite=True);opt.step()
  losses.append(loss.detach());stats.update(c);stats['real']+=len(rw)
  if (step-begin+1)%100==0:print(json.dumps(dict(phase=phase,step=step+1,phase_steps=step-begin+1,real=stats['real'],loss=float(loss.detach()),elapsed=time.monotonic()-start)),flush=True)
 assert stats['real']==sum(min(BATCH,len(orders[si])-off)for si,off in batches[begin:end]) and stats['real']==sum(stats[k]for k in stats if k.startswith('synthetic:'))
 final=net.state_dict();assert frozen=={n:digest(t)for n,t in final.items()if not chosen(n)}
 after={n:digest(t)for n,t in final.items()if chosen(n)};assert after!=before and not used&held
 previous_real=bind.get('previous_real',0);previous_synthetic=bind.get('previous_synthetic',0)
 cumulative_real=previous_real+stats['real'];cumulative_synthetic=previous_synthetic+stats['real']
 assert cumulative_real==sum(min(BATCH,len(orders[si])-off)for si,off in batches[:end]) and cumulative_real==cumulative_synthetic
 if phase==PHASES-1:assert cumulative_real==total and end==len(batches)
 ck=dict(format='mykb.open-ctc-full.v1',ancestor=BASE,architecture=[160,6,3],frozen_sha256=frozen,active={n:t.detach().cpu()for n,t in final.items()if chosen(n)},optimizer=opt.state_dict(),phase=phase,end=end,global_roster_sha=roster_sha,corpus_receipt_sha=corpus_sha,pilot_shapes_sha=bind.get('pilot_shapes_sha'),complete=True)
 with (O/'ctc-checkpoint.pt').open('xb')as f:torch.save(ck,f);f.flush();os.fsync(f.fileno())
 with (O/'trained-shape-hashes.txt').open('x')as f:f.write(''.join(s+'\n'for s in sorted(used)));f.flush();os.fsync(f.fileno())
 lv=torch.stack(losses).cpu().numpy();assert len(lv)==end-begin
 put(O/'train-receipt.json',dict(complete=True,full_complete=phase==PHASES-1,phase=phase,phases=PHASES,begin=begin,end=end,total_steps=len(batches),eligible_total=total,available=1042728,excluded_held_or_ineligible=1042728-total,global_rosters=rosters,global_roster_sha=roster_sha,batch_sha=batch_hash.hexdigest(),cumulative_real=cumulative_real,cumulative_synthetic=cumulative_synthetic,phase_real=stats['real'],phase_synthetic=stats['real'],cohorts=stats,corpus_receipt_sha=corpus_sha,geometry_profile_sha=profile_sha,ancestor=BASE,start_kind=bind['start_kind'],previous_checkpoint_sha=bind.get('checkpoint_sha'),pilot_shapes_sha=bind.get('pilot_shapes_sha'),checkpoint_sha256=sha(O/'ctc-checkpoint.pt'),trained_shapes_sha=sha(O/'trained-shape-hashes.txt'),frozen_bit_exact=True,frozen_count=len(frozen),active_changed=sum(after[n]!=before[n]for n in before),elapsed=time.monotonic()-start,loss_first50=float(lv[:50].mean()),loss_last50=float(lv[-50:].mean()),cuda_peak_allocated=torch.cuda.max_memory_allocated(dev),cuda_peak_reserved=torch.cuda.max_memory_reserved(dev),allocator_cap=cap,prefetch=prefetch,prep_parity_sha=prep_parity,shape_hashes_incremental_phase_only=True,train_only=True,no_validation_or_final_or_user=True,not_installed=True,ctc_deterministic_warn_only=True))
if __name__=='__main__':main()
