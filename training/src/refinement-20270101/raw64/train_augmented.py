"""Two extra full public TRAIN epochs: untouched real + mutated same real +
diverse sentence-aligned/lexical synthetic, 42+42+42<=126 actual batch.
All previous frozen gesture/non-gesture state and TRAIN exclusions preserved.
Twelve independently resumable phases; no DEV selection during training.
"""
import pathlib,hashlib,json,os,sys,collections,math,struct,time,concurrent.futures
if sys.flags.optimize:raise RuntimeError('optimized Python forbidden')
P=pathlib.Path(os.environ['MYKB_CTC_RAW_ROOT']);O=pathlib.Path(os.environ['MYKB_CTC_RESULT']);B=pathlib.Path(os.environ['MYKB_CTC_BINDING'])
assert P.resolve()==P and O.resolve()==O and B.resolve()==B and P.name=='raw64' and P.parent.parent.parent==O.parent==B.parent
sys.path.insert(0,str(P))
import numpy as np,torch
from torch.nn import functional as F
import large_pilot as lp,compositional_ctc as E
from rich_trajectory import physical,bucket,make
from mutation import mutate
from confusable import select as confusable_select
from native_margin import witness as native_margin
from sentence_stream import contexts,excluded
m=lp.m;ROOT=P.parent.parent;BASE='82fadf667c5e72d884f4d7ac8781e17d3f2d19be53b70d3f040a2d616dcbc523'
SEED=20270121;EPOCHS=2;PHASES_PER_EPOCH=6;PHASES=EPOCHS*PHASES_PER_EPOCH;BATCH=42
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
 phase=int(sys.argv[1]);assert sys.argv[1:]==[str(phase)] and 0<=phase<PHASES;epoch=phase//PHASES_PER_EPOCH;local=phase%PHASES_PER_EPOCH
 torch.set_num_threads(1);torch.set_num_interop_threads(1);torch.manual_seed(SEED);torch.cuda.manual_seed(SEED)
 assert torch.cuda.is_available();torch.use_deterministic_algorithms(True,warn_only=True);torch.backends.cuda.matmul.allow_tf32=False;torch.backends.cudnn.allow_tf32=False;torch.backends.cudnn.deterministic=True;torch.backends.cudnn.benchmark=False
 dev=torch.device('cuda:0');cap=1792*1024**2;free,_=torch.cuda.mem_get_info(dev);assert free>=cap+512*1024**2;torch.cuda.set_per_process_memory_fraction(cap/torch.cuda.get_device_properties(dev).total_memory,dev);torch.cuda.reset_peak_memory_stats(dev)
 prior=json.loads((P/'E-ctc-full/final.json').read_text());assert prior['complete'] and prior['sha256']==BASE and prior['counts']['primary']==1042728
 source=P/'E-ctc-full/final.pt';assert sha(source)==BASE;snap=torch.load(source,map_location='cpu',weights_only=True);assert snap['complete'] and (snap['width'],snap['depth'],snap['mixtures'])==(160,6,3)
 net=E.GestureCTC(160,6,3);net.load_state_dict(snap['model'],strict=True);del snap
 active=('blocks.4.','blocks.5.','out.','spatial.','direct.','gate.');chosen=lambda n:any(n.startswith(p)for p in active)
 frozen={n:digest(t)for n,t in net.state_dict().items()if not chosen(n)}
 bind=json.loads((B/'phase-binding.json').read_text());assert bind['phase']==phase and bind['phases']==PHASES and bind['ancestor']==BASE
 pilot=bool(bind.get('pilot_only',False));aux_weight=float(bind['aux_weight']);assert aux_weight in (0.,.05) and (not pilot or (phase==0 and bind['pilot_steps']==384))
 corpus=ROOT/'multilingual';r=json.loads((corpus/'receipt.json').read_text());assert r['no_upstream_eval_member_opened'] and r['synthetic_only']
 for f in ('train-words.tsv','held-shape-hashes.txt','ATTRIBUTION.txt'):assert sha(corpus/f)==r['files'][f]
 corpus_sha=sha(corpus/'receipt.json');assert corpus_sha==bind['corpus_receipt_sha']
 profile=json.loads((B/'train-geometry-profile.json').read_text());profile_sha=sha(B/'train-geometry-profile.json');assert profile_sha==bind['geometry_profile_sha']
 held=set((corpus/'held-shape-hashes.txt').read_text().splitlines())
 allowed=lambda w:h('mykb-held-shape:'+physical(w))not in held and E.eligible(w)
 shards=[lp.HighShard(i['file'].removesuffix('-x64.bin'),'train')for i in prior['identities']]
 assert [s.identity for s in shards]==prior['identities'] and sum(s.count for s in shards)==1042728

 # Preserve exact eligible identities but independently seed each epoch's
 # traversal. Every eligible real record appears once unchanged and once
 # mutated in each epoch. No prior DEV or synthetic held shape allowed.
 rosters=[];orders=[];batches=[];eligibility=[]
 for si,sh in enumerate(shards):
  ok=np.asarray([allowed(w)for w in sh.names],dtype=bool);ix=np.flatnonzero(ok[sh.old.data['label']])
  assert len(ix)==len(np.unique(ix));eligibility.append(dict(shard=sh.identity['file'],available=sh.count,eligible=len(ix),sorted_sha=hashlib.sha256(ix.astype('<u8').tobytes()).hexdigest()))
  rng=np.random.default_rng(np.random.SeedSequence([SEED,epoch,si]));rng.shuffle(ix);orders.append(ix)
  rosters.append(dict(shard=sh.identity['file'],available=sh.count,eligible=len(ix),indices_sha=hashlib.sha256(ix.astype('<u8').tobytes()).hexdigest()))
  batches.extend((si,off)for off in range(0,len(ix),BATCH))
 rng_batches=np.random.default_rng(np.random.SeedSequence([SEED,epoch,0xB47C]));rng_batches.shuffle(batches);batch_order_sha=hashlib.sha256(np.asarray(batches,dtype='<u8').tobytes()).hexdigest()
 total=sum(len(ix)for ix in orders);assert total==997135 and 1042728-total==45593
 bounds=[len(batches)*i//PHASES_PER_EPOCH for i in range(PHASES_PER_EPOCH+1)];begin,end=bounds[local:local+2];assert end>begin
 if pilot:assert begin==0 and end>=384;end=384
 roster_sha=h(json.dumps(rosters,sort_keys=True,separators=(',',':')));eligible_sha=h(json.dumps(eligibility,sort_keys=True,separators=(',',':')))
 prev=None;used=set();ancestry=set()
 p=B/'ctc-checkpoint.pt';assert sha(p)==bind['checkpoint_sha'];snap=torch.load(p,map_location='cpu',weights_only=True);assert snap['complete']and snap['ancestor']==BASE and snap['frozen_sha256']==frozen
 if phase==0:
  assert bind['start_kind']=='full-frozen' and snap['format']=='mykb.open-ctc-full.v1' and snap['phase']==3 and snap['end']==15587 and snap['global_roster_sha']=='c645e579df695498bcfa606475b1500ccb5668c7f2388b9143476a01e3a89702'
  r0=json.loads((B/'full-train-receipt.json').read_text());assert r0['full_complete']and r0['cumulative_real']==r0['cumulative_synthetic']==997135 and r0['checkpoint_sha256']==bind['checkpoint_sha']and r0['corpus_receipt_sha']==corpus_sha
  assert len(bind['full_shape_hashes'])==4
  for i,d in enumerate(bind['full_shape_hashes']):
   q=B/f'full-phase{i}-shape-hashes.txt';assert sha(q)==d;ancestry.update(q.read_text().splitlines())
 else:
  assert bind['start_kind']=='augmented-checkpoint' and snap['format']=='mykb.open-ctc-augmented-multiepoch.v1' and not snap['pilot_only'] and snap['aux_weight']==aux_weight and snap['phase']==phase-1 and snap['eligibility_sha']==eligible_sha and snap['corpus_receipt_sha']==corpus_sha
  assert snap['cumulative_real']==bind['previous_real']==bind['previous_mutated']==bind['previous_synthetic']
  if local:assert snap['epoch']==epoch and snap['end']==begin and snap['epoch_roster_sha']==roster_sha and snap['batch_order_sha']==batch_order_sha
  else:assert snap['epoch']==epoch-1 and snap['end']==len(batches) and begin==0
  q=B/'trained-shape-hashes.txt';assert sha(q)==bind['previous_shapes_sha'];ancestry.update(q.read_text().splitlines())
 assert not ancestry&held
 prev=snap['optimizer'];state=net.state_dict();assert set(snap['active'])=={n for n in state if chosen(n)}
 net.load_state_dict({n:snap['active'].get(n,t)for n,t in state.items()},strict=True);del snap
 net.to(dev);net.eval()
 for n,t in net.named_parameters():t.requires_grad_(chosen(n))
 for z in(net.blocks[4],net.blocks[5],net.out,net.spatial,net.direct,net.gate):z.train()
 params=[p for p in net.parameters()if p.requires_grad];lr=(2.5e-5,1.5e-5)[epoch];opt=torch.optim.AdamW(params,lr=lr,weight_decay=.01,foreach=False);opt.load_state_dict(prev);del prev
 for group in opt.param_groups:group['lr']=lr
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
  p=sorted(banks[lang]);g=np.random.default_rng(np.random.SeedSequence([SEED,99,epoch,li]));g.shuffle(p)
  long=[w for w in p if len(w)>=9];repeat=[w for w in p if bucket(w)[1]];assert long and repeat
  lexical[lang]=(p,long,repeat)

 # Sentence target stream from genuine prepartitioned TRAIN only. English
 # half synthetic arm uses real sentence-selected words (no context fed
 # into this geometry-only E stage). For multilingual lexical arm blend
 # exact genuine mixed-context target positions once where available.
 sentence_stats=collections.Counter();sent=contexts(ROOT/'intact-train.txt',held,sentence_stats,per_sentence=4,seed=SEED+epoch)
 sent_hash=hashlib.sha256();mixed_hash=hashlib.sha256();mixed=[]
 for line in (corpus/'train-context.txt').read_text().splitlines():
  sid=hashlib.sha256(('mixed-train:'+line).encode()).digest();ws=line.split()
  if int.from_bytes(sid[10:18],'little')%PHASES_PER_EPOCH!=local:continue
  for i,w in enumerate(ws):
   if allowed(w)and 2<=len(physical(w))<=32:mixed.append((sid,i,physical(w)))
 rng0=np.random.default_rng(np.random.SeedSequence([SEED,epoch,local,91]));rng0.shuffle(mixed);mpos=0;sent_keys=set()
 queues={k:collections.deque(maxlen=8192)for k in ('broad','long','repeat')};queue_drop=collections.Counter()
 def sentence_word(kind):
  assert kind in queues
  while not queues[kind]:
   sid,i,hist,w=next(sent)
   if int.from_bytes(sid[10:18],'little')%PHASES_PER_EPOCH!=local:continue
   key=sid+struct.pack('<I',i);p=physical(w);assert allowed(w)
   part=int.from_bytes(hashlib.sha256(key+b'augmented-sentence-cohort').digest()[:8],'little')%4
   if part==0:
    if len(p)<9:continue
    group='long'
   elif part==1:
    if not bucket(p)[1]:continue
    group='repeat'
   else:group='broad'
   if len(queues[group])==queues[group].maxlen:queue_drop[group]+=1;continue
   queues[group].append((key,p))
  key,p=queues[kind].popleft();assert key not in sent_keys;sent_keys.add(key);sent_hash.update(key);return p
 def mixed_word():
  nonlocal mpos
  if mpos>=len(mixed):return None
  sid,i,w=mixed[mpos];mpos+=1;mixed_hash.update(sid+struct.pack('<I',i));return w
 # prepare owns serial source cursor; exact prefetch witness must not
 # consume that cursor twice. Per-batch trajectory mutation is pure RNG
 # keyed by epoch, shard and row; synthetic sentence targets selected once
 # inside producer. Fixture parity for mutation and pure rich base RNG below.
 default=net.default_centers.detach().cpu().numpy().copy()
 assert default.shape==(26,2)
 def prepare(step):
  si,off=batches[step];ix=orders[si][off:off+BATCH];rw,rx,_=shards[si].batch(ix,64);n=len(rw)
  assert n and all(allowed(w)for w in rw)
  # Actual untouched real rows AND original canonical center array.
  rc=np.broadcast_to(default,(n,26,2)).copy();mx=[];mc=[];flags=collections.Counter()
  for row,v,w in zip(ix,rx,rw):
   rng=np.random.default_rng(np.random.SeedSequence([SEED,epoch,si,int(row),17]));a,b,d=mutate(v,default,rng,repeat=bucket(w)[1],long=len(physical(w))>=9);mx.append(a);mc.append(b);flags.update(d)
  sw=[];sx=[];sc=[];c=collections.Counter(flags);rng=np.random.default_rng(np.random.SeedSequence([SEED,epoch,step,7]))
  for li,(lang,nl)in enumerate(zip(langs,proportions(n))):
   broad,long,repeat=lexical[lang];pool=broad if step%4!=3 else (long if(step//4)%2==0 else repeat);slot=step if step%4!=3 else step//8;stride=(32,12,12,8)[li]
   for j in range(nl):
    w=None;sentence=False
    if lang=='en':
     kind='broad'if step%4!=3 else('long'if(step//4)%2==0 else'repeat');w=sentence_word(kind);sentence=True;c['sentence_aligned_en']+=1;c['sentence_challenge_'+kind]+=1
    elif lang=='hinglish':
     w=mixed_word()
     if w is not None:sentence=True;c['sentence_aligned_mixed']+=1
    if w is None:w=pool[(slot*stride+j)%len(pool)]
    for attempt in range(32):
     label,trace,centers,f=make(w,m.KEYS,profile,rng)
     if allowed(label)and(not sentence or label==physical(w)):break
    else:raise RuntimeError('synthetic target unavailable without held/partial contamination')
    sw.append(label);sx.append(trace);sc.append(centers);c['synthetic:'+lang]+=1
    for k,v in f.items():c[k]+=int(v)
    c['synthetic_repeat']+=int(bucket(label)[1]);c['synthetic_long']+=len(label)>=9
  assert len(sw)==n
  inp=np.concatenate((rx,np.stack(mx),np.stack(sx)));assert np.array_equal(inp[:n],rx)
  return rw,sw,inp,np.concatenate((rc,np.stack(mc),np.stack(sc))),c
 assert bind.get('prefetch') and os.sched_getaffinity(0)=={8,9}
 # Exact pure mutation parity before starting optimizer; real row from
 # this actual phase with the same seed. No source cursor touched.
 si,off=batches[begin];ix=orders[si][off:off+BATCH];g0,sample,_=shards[si].batch(ix[:1],64)
 def prep_witness():
  a,b,c=mutate(sample[0],default,np.random.default_rng(np.random.SeedSequence([SEED,epoch,si,int(ix[0]),17])),repeat=bucket(g0[0])[1],long=len(physical(g0[0]))>=9);return a,b,c
 first=prep_witness()
 with concurrent.futures.ThreadPoolExecutor(max_workers=1)as pool:second=pool.submit(prep_witness).result()
 assert np.array_equal(first[0],second[0])and np.array_equal(first[1],second[1])and first[2]==second[2]
 prep_parity=hashlib.sha256(first[0].tobytes()+first[1].tobytes()).hexdigest()
 def prepared():
  with concurrent.futures.ThreadPoolExecutor(max_workers=1)as pool:
   pending=pool.submit(prepare,begin)
   for step in range(begin,end):
    batch=pending.result();pending=pool.submit(prepare,step+1)if step+1<end else None;yield step,batch
 stats=collections.Counter();start=time.monotonic();losses=[];batch_hash=hashlib.sha256();raw_hash=hashlib.sha256();native_witnesses=[]
 for step,(rw,sw,inp,centers,c)in prepared():
  words=rw+rw+sw;assert len(words)==len(inp)==len(centers)<=126;used.update(h('mykb-held-shape:'+physical(w))for w in words);assert not used&held
  raw_hash.update(struct.pack('<QQ',epoch,step));raw_hash.update(inp[:len(rw)].astype('<f4',copy=False).tobytes())
  batch_hash.update(struct.pack('<QQQ',epoch,step,len(words)));batch_hash.update(inp.astype('<f4',copy=False).tobytes());batch_hash.update(centers.astype('<f4',copy=False).tobytes());batch_hash.update(('\0'.join(words)+'\0').encode())
  targets,length=E.batch_targets(words);opt.zero_grad(set_to_none=True);logits=net(torch.from_numpy(inp).to(dev),torch.from_numpy(centers).to(dev)).transpose(0,1).contiguous();lens=torch.full((len(words),),64,dtype=torch.int32)
  # Explicit equal per-branch loss (same row count); retain authentic
  # untouched real, mutated real, rich synthetic all independently reported.
  raw_nll=F.ctc_loss(logits,targets.to(dev),lens.to(dev),length.to(dev),blank=0,reduction='none',zero_infinity=False);lv=raw_nll/length.to(dev).clamp_min(1)
  n=len(rw);parts=lv.reshape(3,n).mean(1)
  negatives=confusable_select(words,n,epoch,step,held);aux=parts.new_tensor(0.)
  if negatives:
   ni=[i for i,_,_ in negatives];nt,nl=E.batch_targets([w for _,_,w in negatives]);ixn=torch.tensor(ni,device=dev);ng=F.ctc_loss(logits.index_select(1,ixn).contiguous(),nt.to(dev),torch.full((len(ni),),64,dtype=torch.int32,device=dev),nl.to(dev),blank=0,reduction='none',zero_infinity=False)
   assert bool(torch.isfinite(ng).all())
   positive=raw_nll.index_select(0,ixn);aux=F.softplus((positive-ng+.5)/2.).mean()
   if step in (begin,end-1):native_witnesses.append(native_margin(P/'ctc_trie_v2.so',logits,words,negatives,raw_nll,ng))
   c['contrastive_pairs']+=len(negatives);c['contrastive_gold_margin_wins']+=int((ng>positive+.5).sum())
   for _,kind,_ in negatives:c['contrastive:'+kind]+=1
  loss=parts.mean()+aux_weight*aux;assert bool(torch.isfinite(loss));loss.backward();torch.nn.utils.clip_grad_norm_(params,5.,error_if_nonfinite=True);opt.step()
  losses.append(torch.cat((parts,aux.view(1))).detach());stats.update(c);stats['untouched_real']+=n;stats['mutated_real']+=n
  if(step-begin+1)%100==0:print(json.dumps(dict(phase=phase,epoch=epoch,step=step+1,phase_steps=step-begin+1,real=stats['untouched_real'],mutated=stats['mutated_real'],loss=float(loss.detach()),elapsed=time.monotonic()-start)),flush=True)
 count=sum(min(BATCH,len(orders[si])-off)for si,off in batches[begin:end]);assert stats['untouched_real']==stats['mutated_real']==sum(stats[k]for k in stats if k.startswith('synthetic:'))==count and stats['sentence_aligned_en']==len(sent_keys) and (pilot or mpos==len(mixed))
 assert len(native_witnesses)==2 and all(v['pairs']>0 for v in native_witnesses)
 final=net.state_dict();assert frozen=={n:digest(t)for n,t in final.items()if not chosen(n)};after={n:digest(t)for n,t in final.items()if chosen(n)};assert after!=before and not used&held
 cumulative=bind.get('previous_real',0)+count
 assert cumulative==epoch*total+sum(min(BATCH,len(orders[si])-off)for si,off in batches[:end])
 if local==PHASES_PER_EPOCH-1 and not pilot:assert cumulative==(epoch+1)*total
 if phase==PHASES-1 and not pilot:assert cumulative==EPOCHS*total
 ck=dict(format='mykb.open-ctc-augmented-multiepoch.v1',ancestor=BASE,architecture=[160,6,3],frozen_sha256=frozen,active={n:t.detach().cpu()for n,t in final.items()if chosen(n)},optimizer=opt.state_dict(),phase=phase,epoch=epoch,end=end,epoch_roster_sha=roster_sha,batch_order_sha=batch_order_sha,eligibility_sha=eligible_sha,corpus_receipt_sha=corpus_sha,cumulative_real=cumulative,complete=True,pilot_only=pilot,aux_weight=aux_weight)
 with (O/'ctc-checkpoint.pt').open('xb')as f:torch.save(ck,f);f.flush();os.fsync(f.fileno())
 with (O/'trained-shape-hashes.txt').open('x')as f:f.write(''.join(v+'\n'for v in sorted(used)));f.flush();os.fsync(f.fileno())
 lv=torch.stack(losses).cpu().numpy();assert len(lv)==end-begin and lv.shape[1]==4
 put(O/'train-receipt.json',dict(complete=True,full_complete=phase==PHASES-1 and not pilot,epoch_complete=local==PHASES_PER_EPOCH-1 and not pilot,pilot_only=pilot,pilot_steps=384 if pilot else None,phase=phase,phases=PHASES,epoch=epoch,epochs=EPOCHS,begin=begin,end=end,epoch_steps=len(batches),eligible_total=total,available=1042728,excluded_held_or_ineligible=45593,epoch_rosters=rosters,eligibility=eligibility,epoch_roster_sha=roster_sha,batch_order_sha=batch_order_sha,eligibility_sha=eligible_sha,batch_sha=batch_hash.hexdigest(),untouched_real_input_sha=raw_hash.hexdigest(),cumulative_real=cumulative,cumulative_mutated=cumulative,cumulative_synthetic=cumulative,phase_real=count,phase_mutated=count,phase_synthetic=count,cohorts=dict(stats),sentence_source_stats=dict(sentence_stats),sentence_queue_drop=dict(queue_drop),contrastive_weight=aux_weight,native_margin_witnesses=native_witnesses,loss_columns=['untouched_real','mutated_real','synthetic','raw_ctc_contrastive'],sentence_roster_sha=sent_hash.hexdigest(),mixed_roster_sha=mixed_hash.hexdigest(),mixed_available=len(mixed),mixed_consumed=mpos,corpus_receipt_sha=corpus_sha,geometry_profile_sha=profile_sha,ancestor=BASE,start_kind=bind['start_kind'],previous_checkpoint_sha=bind['checkpoint_sha'],checkpoint_sha256=sha(O/'ctc-checkpoint.pt'),trained_shapes_sha=sha(O/'trained-shape-hashes.txt'),frozen_bit_exact=True,frozen_count=len(frozen),active_changed=sum(after[n]!=before[n]for n in before),learning_rate=lr,elapsed=time.monotonic()-start,loss_first50=lv[:50].mean(0).tolist(),loss_last50=lv[-50:].mean(0).tolist(),cuda_peak_allocated=torch.cuda.max_memory_allocated(dev),cuda_peak_reserved=torch.cuda.max_memory_reserved(dev),allocator_cap=cap,prefetch=True,prep_parity_sha=prep_parity,train_only=True,no_validation_or_final_or_user=True,not_installed=True,ctc_deterministic_warn_only=True))
if __name__=='__main__':main()
