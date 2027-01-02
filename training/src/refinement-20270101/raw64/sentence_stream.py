"""Stream genuine intact public Tatoeba TRAIN sentences, exact original split.
Hash split decision before target derivation, never store or inspect held rows
in output. Only preceding context, no future token ever supplied to model.
"""
import bz2,hashlib,re,collections,pathlib as P,random,struct
SOURCE='97eeb4cdb9ea60c4c90501fbf50b39896e2effa99bf44690da876e5b74f83ebf'
RX=re.compile(r"[a-z]+(?:'[a-z]+)*")
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def h(s):return hashlib.sha256(s.encode()).hexdigest()
def physical(w):return w.replace("'",'')
def excluded(w,held):return h('mykb-held-shape:'+physical(w))in held

def train_sentences(path,stats):
 import json
 receipt=json.loads((path.parent/'intact-train-receipt.json').read_text())
 assert receipt['train_only'] and receipt['original_split_excluded']==[0,1] and receipt['source_sha256']==SOURCE and receipt['projection_sha256']==sha(path)
 seen=set();order=hashlib.sha256()
 with path.open('rt',encoding='utf-8',errors='strict')as f:
  for line in f:
   txt=line.rstrip('\n');words=txt.split(' ');digest=hashlib.sha256(txt.encode()).digest();split=int.from_bytes(digest[:2],'little')%100
   assert split not in(0,1) and words==RX.findall(txt) and len(words)>=2 and digest not in seen
   seen.add(digest);order.update(digest);stats['train_sentences']+=1;yield digest,words
 assert len(seen)==receipt['stats']['train_sentences'] and order.hexdigest()==receipt['sentence_roster_sha256']

def contexts(path,held,stats,per_sentence=4,seed=20270111):
 # Deterministically sample up to four actual target positions per intact
 # sentence, no word-position gold in geometry input. Keep original sentence
 # partition and mask any existing synthetic held word from preceding history.
 for sid,words in train_sentences(path,stats):
  choices=[i for i,w in enumerate(words)if 2<=len(physical(w))<=32 and len(physical(w))+sum(a==b for a,b in zip(physical(w),physical(w)[1:]))<=64 and not excluded(w,held)]
  rng=random.Random(int.from_bytes(sid[:8],'little')^seed);rng.shuffle(choices)
  for i in sorted(choices[:per_sentence]):
   history=[w if not excluded(w,held)and len(w)<=32 else '' for w in words[max(0,i-8):i]]
   assert len(history)<=8 and not any(w and excluded(w,held)for w in history)
   stats['contexts']+=1;stats['prior_'+str(len(history))]+=1;yield sid,i,history,words[i]

def synthetic_rows(path,held,keys,profile,stats,make,per_sentence=4,seed=20270111):
 import numpy as np
 for sid,i,hist,w in contexts(path,held,stats,per_sentence,seed):
  rng=np.random.default_rng(np.random.SeedSequence([seed,*struct.unpack('<4Q',sid),i]));
  for _ in range(32):
   label,x,c,flags=make(w,keys,profile,rng)
   if label==physical(w)and not excluded(label,held):break
  else:raise RuntimeError('unable to retain full target without held exposure')
  # Context synthetic full target only; independent pure partial path
  # generator remains in geometry curriculum, not mislabeled full word.
  yield sid,i,hist,w,x,c,flags
