"""Public TRAIN-only data filter. No validation/test member opened.
Manual transliteration only; COMI original natural romanized text, never
normalization as an obligatory autocorrect target. No raw rows printed.
"""
import pathlib as P,hashlib,json,zipfile,unicodedata,re,csv,collections,os
D=P.Path(__file__).resolve().parent;A=D.parent/'multilingual-open-public-train-source-acquisition-v2-exact-cdn-held/acquired';O=D/'actual-filtered'
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(A/'source-receipts.json')=='e77a2d54e95a9b9b280e01a0d2937043dfd3f8600e080238bfc113bf482ca3dc'
R=json.loads((A/'source-receipts.json').read_text());O.mkdir(mode=0o700)
def h(s):return hashlib.sha256(s.encode()).hexdigest()
def word(s):
 s=unicodedata.normalize('NFC',s).lower().replace('’',"'")
 return s if re.fullmatch("[a-z]+(?:'[a-z]+)?",s) and 2<=len(s.replace("'",""))<=32 else None
rows=set();stats=collections.defaultdict(collections.Counter);train_members=[]
for lang,zipname,start,end,member in [('hi','hin.zip',0x900,0x97f,'hin_train.json'),('pa','pan.zip',0xa00,0xa7f,'pan_train.json')]:
 p=A/zipname;assert p.stat().st_size==R[zipname]['bytes'] and sha(p)==R[zipname]['sha256'] and R[zipname]['train_member']==member
 with zipfile.ZipFile(p)as z:
  mi=z.getinfo(member);rawsha=hashlib.sha256();total=0
  with z.open(mi)as f:
   for raw in f:
    assert raw.endswith(b'\n') or raw # final line need not have newline
    rawsha.update(raw);total+=len(raw);d=json.loads(raw);s=stats[lang];s['rows']+=1
    tag=d['source'].strip().lower();s['tag:'+tag]+=1
    if tag not in ('ak-freq','ak-uni'):continue # explicit manual, no named entities
    x=word(d['english word']);native=unicodedata.normalize('NFC',d['native word'])
    if x is None or not native or any(not start<=ord(c)<=end for c in native):s['rejected_nonkeyboard_or_script']+=1;continue
    family=h('ak-family:'+lang+':'+native);rows.add((lang,x,family,tag));s['accepted_rows']+=1
  assert total==mi.file_size
  train_members.append(dict(lang=lang,member=member,uncompressed_bytes=total,uncompressed_sha256=rawsha.hexdigest()))
# COMI authentic public TN_train source only. Drop rows with handles, URL,
# phone/ID digits, non-Roman writing or excessive lengths. Store tokens only.
ctx=set();p=A/'TN_train.csv';assert p.stat().st_size==R[p.name]['bytes'] and sha(p)==R[p.name]['sha256']
with p.open(encoding='utf-8-sig',newline='')as f:
 reader=csv.DictReader(f);assert reader.fieldnames==['Sentences','Predicted Tags','Annotated by: Annotator 1','Annotated by: Annotator 2','Annotated by: Annotator 3']
 for r in reader:
  s=stats['hinglish'];s['rows']+=1;text=r['Sentences']
  if not text or len(text)>512 or re.search(r'[@\d]|https?:|www\.',text,re.I):s['rejected_privacy_or_length']+=1;continue
  x=unicodedata.normalize('NFC',text).lower().replace('’',"'")
  if not x.isascii():s['rejected_nonroman']+=1;continue
  tokens=[word(word0)for word0 in re.findall("[a-z]+(?:'[a-z]+)?",x)];tokens=[t for t in tokens if t]
  if not 2<=len(tokens)<=32:s['rejected_token_count']+=1;continue
  ctx.add(tuple(tokens));s['accepted_rows']+=1
  for t in tokens:rows.add(('hinglish',t,h('comi-word:'+t),'comi-tn-train'))
# Group identical physical strings + source family across languages; aliases
# never split across internal TRAIN and synthetic DEV selection sets.
parent={}
def find(x):
 parent.setdefault(x,x)
 while parent[x]!=x:
  parent[x]=parent[parent[x]];x=parent[x]
 return x
def union(a,b):
 a,b=find(a),find(b)
 if a!=b:parent[max(a,b)]=min(a,b)
for lang,w,family,tag in sorted(rows):union('W:'+w.replace("'",""),'F:'+family)
group=collections.defaultdict(list)
for lang,w,family,tag in sorted(rows):group[find('W:'+w.replace("'",""))].append((lang,w,family,tag))
def choose(shapes):return int(h('mykb-multilingual-shape-dev-v1:'+min(shapes))[:16],16)%10==0
train=[];dev=[]
for rr in group.values():
 shapes={w.replace("'","")for _,w,_,_ in rr}
 (dev if choose(shapes)else train).extend(rr)
assert train and dev and not {w.replace("'","")for _,w,_,_ in train}&{w.replace("'","")for _,w,_,_ in dev}
assert not {f for _,_,f,_ in train}&{f for _,_,f,_ in dev}
held={w.replace("'","")for _,w,_,_ in dev}
trainctx=[];devctx=[]
for rr in sorted(ctx):
 if any(w.replace("'","")in held for w in rr):devctx.append(rr)
 elif int(h('mykb-comi-context-v1:'+' '.join(rr))[:16],16)%10==0:devctx.append(rr)
 else:trainctx.append(rr)
assert not set(trainctx)&set(devctx) and not held&{w.replace("'","")for rr in trainctx for w in rr}
def write(n,lines):
 p=O/n
 with p.open('x')as f:
  for l in lines:f.write(l+'\n')
  f.flush();os.fsync(f.fileno())
 return sha(p)
files={}
for name,rr in [('train-words.tsv',train),('synthetic-dev-words.tsv',dev)]:
 files[name]=write(name,('\t'.join(r)for r in sorted(rr)))
for name,rr in [('train-context.txt',trainctx),('synthetic-dev-context.txt',devctx)]:
 files[name]=write(name,(' '.join(r)for r in rr))
attribution='''Aksharantar: AI4Bharat, Madhani et al. 2023, https://aclanthology.org/2023.findings-emnlp.4/
Manual subset AK-Freq/AK-Uni, CC BY 4.0, https://indicnlp.ai4bharat.org/aksharantar/#license ; exact source commit e418c1fc928d9f5393af33268472cf20c1891be8. Lowercased filtered Roman strings, family hashed; no mined/other/named-entity sources.
COMI-LINGUA: Lingo Research Group, IIT Gandhinagar, Sheth et al. 2025, https://aclanthology.org/2025.findings-emnlp.422/
Public TN_train.csv CC BY 4.0, https://huggingface.co/datasets/LingoIITGN/COMI-LINGUA ; exact commit 0214cb358e59e36da60e01d3d59ddd24df897749. Original Roman text tokenized/filtered; no obligatory normalization labels.
CC BY 4.0: https://creativecommons.org/licenses/by/4.0/'''
files['ATTRIBUTION.txt']=write('ATTRIBUTION.txt',attribution.splitlines())
counts={k:dict(collections.Counter(x[0]for x in v))for k,v in [('train',train),('synthetic_dev',dev)]}
receipt=dict(public_train_only=True,no_upstream_eval_member_opened=True,source_receipt_sha=sha(A/'source-receipts.json'),train_members=train_members,counts=counts,source_stats={k:dict(v)for k,v in stats.items()},context_train=len(trainctx),context_synthetic_dev=len(devctx),group_count=len(group),files=files,synthetic_only_not_real_swipes=True)
with (O/'receipt.json').open('x')as f:json.dump(receipt,f,sort_keys=True,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
print('MYKB_PUBLIC_MANUAL_TRAIN_FILTER',counts,'contexts',len(trainctx),len(devctx),'groups',len(group),flush=True)
