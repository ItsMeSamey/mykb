"""Small TRAIN-only contrastive raw CTC objective, no inference gold.
Hard spellings are mechanically derived from actual public TRAIN target,
never retrieved from held labels, and opaque held shape exclusion applied.
"""
import hashlib,collections,numpy as np
def physical(w):return ''.join(c for c in w if'a'<=c<='z')
def allowed(w,held):return bool(w)and len(w)+sum(a==b for a,b in zip(w,w[1:]))<=64 and hashlib.sha256(('mykb-held-shape:'+w).encode()).hexdigest()not in held
def options(w,held):
 p=physical(w);out=[]
 # Repeated gold: force genuine collapsed competitor; non-repeat: protect
 # against over-inserting loops/doubles. Long path: internal omission or
 # adjacent order confusion. No lexicon restriction for these alternatives.
 for i in range(1,len(p)):
  if p[i]==p[i-1]:out.append(('repeat_collapse',p[:i]+p[i+1:]))
 if not any(k=='repeat_collapse'for k,_ in out) and len(p)>=2:
  for i in range(1,len(p)-1):out.append(('repeat_expand',p[:i]+p[i]+p[i:]))
  if not out:out.append(('repeat_expand',p[0]+p))
 if len(p)>=9:
  for i in range(1,len(p)-1):
   out.append(('long_delete',p[:i]+p[i+1:]))
   if p[i]!=p[i+1]:out.append(('long_swap',p[:i]+p[i+1]+p[i]+p[i+2:]))
 return sorted(set((k,s)for k,s in out if s!=p and allowed(s,held)))
def select(words,n,epoch,step,held):
 assert len(words)==3*n and n>0
 out=[]
 for branch in range(3):
  rng=np.random.default_rng(np.random.SeedSequence([20270123,epoch,step,branch]))
  repeated=[];long=[];control=[]
  for i in range(branch*n,(branch+1)*n):
   p=physical(words[i]);opts=options(words[i],held)
   if not opts:continue
   if any(a==b for a,b in zip(p,p[1:])):
    o=[x for x in opts if x[0]=='repeat_collapse'];repeated.append((i,o or opts))
   elif len(p)>=9:
    o=[x for x in opts if x[0].startswith('long_')];long.append((i,o or opts))
   else:control.append((i,opts))
  # Bounded equal branch selections; repeats/long prioritized and explicit
  # nonrepeat expansion controls. No oversampling actual primary records.
  for group,k in ((repeated,5),(long,5),(control,2)):
   rng.shuffle(group)
   for i,opts in group[:k]:
    kind,neg=opts[int(rng.integers(len(opts)))];out.append((i,kind,neg))
 assert len(out)<=36 and len({i for i,_,_ in out})==len(out)
 return out
def fixture():
 p=options('letter',set());assert ('repeat_collapse','leter')in p
 h={hashlib.sha256(b'mykb-held-shape:leter').hexdigest()};assert ('repeat_collapse','leter')not in options('letter',h)
 words=['letter','abcdefghijk','word']*3;a=select(words,3,0,0,set());assert a==select(words,3,0,0,set())and all(physical(words[i])!=v for i,k,v in a)
 assert {'repeat_collapse','repeat_expand'}<={k for i,k,v in a}and any(k.startswith('long_')for i,k,v in a)
if __name__=='__main__':fixture();print('MYKB_CONFUSABLE_TRAIN_SOURCE_FIXTURE_PASS')
