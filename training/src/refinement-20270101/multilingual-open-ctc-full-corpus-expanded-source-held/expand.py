"""Expand only licensed public TRAIN corpus; preserve pilot held groups and
exclude actual pilot-exposed shape hashes from newly held synthetic groups."""
import pathlib as P,hashlib,json,zipfile,re,unicodedata,csv,collections,os
D=P.Path(__file__).resolve().parent;W=D.parent
A=W/'multilingual-open-ctc-pilot-corpus-preparation-held/actual-corpus';R=json.loads((A/'receipt.json').read_text())
Z=W/'multilingual-open-public-train-source-acquisition-v2-exact-cdn-held/acquired';Zr=json.loads((Z/'source-receipts.json').read_text())
M=W/'multilingual-open-public-train-mt-acquisition-held';Mr=json.loads((M/'receipt.json').read_text())
PILOT=W/'multilingual-open-ctc-warm-pilot-ordinary-source-held/actual-pilot/output/work/result'
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def h(s):return hashlib.sha256(s.encode()).hexdigest()
assert sha(A/'receipt.json')=='03fe0068ead05737da6d468ec33da1e3c5f6a8923ae227d9314015fe19e9ed15' and all(sha(A/n)==v for n,v in R['files'].items())
assert sha(PILOT/'trained-shape-hashes.txt')=='0ee1ed7b2782a1db0526116e5b40eca1376239051c0a19d15dfecb40d2fd2e80'
pilot=set((PILOT/'trained-shape-hashes.txt').read_text().splitlines())
def read(n):
 return [tuple(['pa-mixed'if r[0]=='pa-procedural'else r[0],*r[1:]])for x in (A/n).read_text().splitlines()for r in [x.split('\t')]]
tr=read('train-words.tsv');dv=read('synthetic-dev-words.tsv')
def physical(w):return w.replace("'","")
def held_hash(w):return h('mykb-held-shape:'+physical(w))
train_shapes={physical(x[1])for x in tr};held_shapes={physical(x[1])for x in dv}
assert not train_shapes&held_shapes and not {held_hash(x)for x in held_shapes}&pilot
train_fam={x[2]for x in tr};held_fam={x[2]for x in dv};assert not train_fam&held_fam
def word(s):
 s=unicodedata.normalize('NFC',s).lower().replace('’',"'")
 return s if re.fullmatch("[a-z]+(?:'[a-z]+)?",s)and 2<=len(physical(s))<=32 else None
added=collections.defaultdict(set);stats=collections.Counter()
for lang,zn,lo,hi,member in [('hi','hin.zip',0x900,0x97f,'hin_train.json'),('pa-mixed','pan.zip',0xa00,0xa7f,'pan_train.json')]:
 p=Z/zn;assert sha(p)==Zr[zn]['sha256'] and Zr[zn]['train_member']==member
 with zipfile.ZipFile(p)as z,z.open(member)as f:
  for raw in f:
   d=json.loads(raw)
   if d['source'].strip().lower()!='wikidata':continue
   stats['wikidata:'+lang]+=1;w=word(d['english word']);native=unicodedata.normalize('NFC',d['native word'])
   if not w or not native or any(not lo<=ord(x)<=hi for x in native):continue
   family=h('ak-family:'+('pa'if lang=='pa-mixed'else'hi')+':'+native)
   added[family].add((lang,w,family,'wikidata-cc0'))
# Human-reviewed Romanized Hindi translations from public TRAIN only; use
# natural variants as alternative words, never force them as correction targets.
p=M/'MT_train.csv';assert sha(p)==Mr['sha256']=='9a9bf88ced2cd94925549cce0b3f361eb4ae1f70b1d4abf9fbeec22deae1a2cc'
ctx=collections.defaultdict(set)
with p.open(encoding='utf-8-sig',newline='')as f:
 reader=csv.DictReader(f)
 columns=('Annotator_1_RH_translation','annotator2_RH_translation','annotator3_RH_translation');assert set(columns)<=set(reader.fieldnames)
 for r in reader:
  stats['mt_rows']+=1;origin=h('comi-mt-source:'+r['Sentences'].strip())
  for c in columns:
   text=r[c]
   if not text or len(text)>512 or re.search(r'[@\d]|https?:|www\.',text,re.I):continue
   x=unicodedata.normalize('NFC',text).lower().replace('’',"'")
   if not x.isascii():continue
   tokens=tuple(w for t in re.findall("[a-z]+(?:'[a-z]+)?",x)if (w:=word(t)))
   if not 2<=len(tokens)<=32:continue
   ctx[origin].add(tokens);stats['mt_roman_variants']+=1
   for w in tokens:
    fam=h('comi-word:'+w);added[fam].add(('hinglish',w,fam,'comi-mt-train-annotated'))
# Connected components over new physical aliases AND native family; if a new
# component crosses old train+held, drop it instead of merging partitions.
parent={}
def find(x):
 parent.setdefault(x,x)
 while parent[x]!=x:parent[x]=parent[parent[x]];x=parent[x]
 return x
def union(a,b):
 a,b=find(a),find(b)
 if a!=b:parent[max(a,b)]=min(a,b)
for fam,rows in sorted(added.items()):
 for rr in rows:union('F:'+fam,'W:'+physical(rr[1]))
groups=collections.defaultdict(list)
for fam,rows in added.items():
 for rr in rows:groups[find('F:'+fam)].append(rr)
for rows in groups.values():
 shapes={physical(x[1])for x in rows};families={x[2]for x in rows}
 is_train=bool(shapes&train_shapes or families&train_fam or {held_hash(x)for x in shapes}&pilot)
 is_held=bool(shapes&held_shapes or families&held_fam)
 if is_train and is_held:stats['conflicting_components_skipped']+=1;continue
 held=is_held or(not is_train and int(h('mykb-full-shape-dev:'+min(shapes))[:16],16)%10==0)
 if held:
  dv.extend(rows);held_shapes.update(shapes);held_fam.update(families)
 else:
  tr.extend(rows);train_shapes.update(shapes);train_fam.update(families)
 stats['added_dev'if held else'added_train']+=len(rows)
assert not train_shapes&held_shapes and not train_fam&held_fam and not {held_hash(x)for x in held_shapes}&pilot
O=D/'actual-corpus';O.mkdir(mode=0o700)
def write(n,lines):
 with (O/n).open('x')as f:
  for l in lines:f.write(l+'\n')
  f.flush();os.fsync(f.fileno())
 return sha(O/n)
files={}
for n,v in [('train-words.tsv',tr),('synthetic-dev-words.tsv',dv)]:files[n]=write(n,('\t'.join(x)for x in sorted(set(v))))
files['held-shape-hashes.txt']=write('held-shape-hashes.txt',sorted(held_hash(x)for x in held_shapes))
files['ATTRIBUTION.txt']=write('ATTRIBUTION.txt',(A/'ATTRIBUTION.txt').read_text().splitlines()+['Aksharantar Wikidata structured public labels, CC0, https://www.wikidata.org/wiki/Wikidata:Licensing and https://indicnlp.ai4bharat.org/aksharantar/#license; exact upstream train-only archive commit retained.','COMI-LINGUA MT_train Romanized reviewer columns only, CC BY 4.0, Sheth et al. 2025, https://aclanthology.org/2025.findings-emnlp.422/; exact source commit 0214cb358e59e36da60e01d3d59ddd24df897749.'])
# Contexts are separate later autocorrect/nextword inputs; held target types
# removed and all variants of source sentence same context partition.
trainctx=set();devctx=set()
for origin,variants in ctx.items():
 isdev=int(h('ctx-full:'+origin)[:16],16)%10==0 or any(physical(w)in held_shapes for row in variants for w in row)
 (devctx if isdev else trainctx).update(variants)
trainctx-=devctx
assert not held_shapes&{physical(w)for row in trainctx for w in row}
files['train-context.txt']=write('train-context.txt',(' '.join(x)for x in sorted(trainctx)))
files['synthetic-dev-context.txt']=write('synthetic-dev-context.txt',(' '.join(x)for x in sorted(devctx)))
receipt=dict(no_upstream_eval_member_opened=True,synthetic_only=True,prior_corpus_sha=sha(A/'receipt.json'),pilot_shapes_sha=sha(PILOT/'trained-shape-hashes.txt'),wikidata_source_receipt=sha(Z/'source-receipts.json'),mt_source_receipt=sha(M/'receipt.json'),counts={k:dict(collections.Counter(x[0]for x in set(v)))for k,v in [('train',tr),('synthetic_dev',dv)]},stats=dict(stats),context_train=len(trainctx),context_synthetic_dev=len(devctx),files=files)
with (O/'receipt.json').open('x')as f:json.dump(receipt,f,sort_keys=True,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
print('MYKB_EXPANDED_PUBLIC_TRAIN_CORPUS',receipt['counts'],receipt['stats'],'contexts',len(trainctx),len(devctx))
