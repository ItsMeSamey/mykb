import pathlib as P,hashlib,json,bz2,re,unicodedata,collections,os
D=P.Path(__file__).resolve().parent;W=D.parent
F=W/'multilingual-open-public-train-manual-filter-source-held/actual-filtered';T=W/'multilingual-punjabi-public-tatoeba-source-held'
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def h(s):return hashlib.sha256(s.encode()).hexdigest()
r=json.loads((F/'receipt.json').read_text());assert r['public_train_only'] and r['no_upstream_eval_member_opened'] and all(sha(F/n)==v for n,v in r['files'].items())
tr=[tuple(s.split('\t'))for s in (F/'train-words.tsv').read_text().splitlines()]
dv=[tuple(s.split('\t'))for s in (F/'synthetic-dev-words.tsv').read_text().splitlines()]
def physical(s):return s.replace("'","")
train_shapes={physical(x[1])for x in tr};held_shapes={physical(x[1])for x in dv};assert not train_shapes&held_shapes
cons={'ਕ':'k','ਖ':'kh','ਗ':'g','ਘ':'gh','ਙ':'ng','ਚ':'ch','ਛ':'chh','ਜ':'j','ਝ':'jh','ਞ':'ny','ਟ':'t','ਠ':'th','ਡ':'d','ਢ':'dh','ਣ':'n','ਤ':'t','ਥ':'th','ਦ':'d','ਧ':'dh','ਨ':'n','ਪ':'p','ਫ':'ph','ਬ':'b','ਭ':'bh','ਮ':'m','ਯ':'y','ਰ':'r','ਲ':'l','ਵ':'v','ੜ':'r','ਸ਼':'sh','ਖ਼':'kh','ਗ਼':'g','ਜ਼':'z','ਫ਼':'f','ਲ਼':'l'}
vowels={'ਅ':'a','ਆ':'aa','ਇ':'i','ਈ':'ee','ਉ':'u','ਊ':'oo','ਏ':'e','ਐ':'ai','ਓ':'o','ਔ':'au','ੳ':'u','ੲ':'i'}
matras={'ਾ':'aa','ਿ':'i','ੀ':'ee','ੁ':'u','ੂ':'oo','ੇ':'e','ੈ':'ai','ੋ':'o','ੌ':'au'}
def translit(native):
 n=unicodedata.normalize('NFC',native);parts=[];pending=False;double=False
 for c in n:
  if c in cons:
   if pending:parts.append('a')
   x=cons[c];parts.append(x[0]+x if double else x);pending=True;double=False
  elif c in vowels:
   if pending:parts.append('a')
   parts.append(vowels[c]);pending=False
  elif c in matras:
   if pending:parts.append(matras[c]);pending=False
   elif parts and parts[-1]in ('u','i','a'):parts[-1]=matras[c]
   else:return set()
  elif c in ('ਂ','ੰ'):
   if pending:parts.append('a');pending=False
   parts.append('n')
  elif c=='ੱ':double=True
  elif c=='੍':pending=False
  elif c=='਼':pass
  else:return set()
 base=''.join(parts);out={base,base.replace('v','w'),base.replace('aa','a').replace('ee','i').replace('oo','u')}
 if pending:out.add(base+'a')
 return {x for x in out if re.fullmatch('[a-z]{2,32}',x)}
p=T/'pan_sentences.tsv.bz2';receipt=json.loads((T/'receipt.json').read_text());assert sha(p)==receipt['sha256']
pa=collections.defaultdict(set);raw=bz2.decompress(p.read_bytes()).decode()
for row in raw.splitlines():
 i,lang,text=row.split('\t');assert i.isdigit() and lang=='pan'
 for native in re.findall('[\u0a00-\u0a7f]+',text):pa[h('tatoeba-native:'+native)].update(translit(native))
seed="main mai mein tu tusi tusin tuhanu tainu tenu menu mainu sanu assi asi sade saade tuhade thwade mera meri mere tera teri tere kiven kivein kiddan kidan kidaan kidaa ajj aj kal kall hun fer phir changa changi change vadiya vadhiya wadhiya sohni sohna sohne pyar pyaar gall gal karna karde karda kardi karange karunga karungi karega kariye jaanda janda jaandi jaana jana auna aauna aanda anda aundi khana khaana roti pani paani ghar pind shehar shahar kam kamm vehla vela thoda thodi thode zyada jiyada bahut bohat nahi nai haan han si ne nu ton toh te vich wich kol naal nal bina kyun kyon ki kehra kehri kaun kon kinna kinne kinnu kithe kithon kade kadon jadon jado kyonki par bas chalo chal das dass dasso sun suni vekh dekh le lao laao deyo dedo chhad chadd phone kita kitta kitaa kitaab kitaaban kitaabi school padh padhna parhna parh bol bolna bolde samajh samjh samajhna likh likhna likhde mil milna milde reh rehna rehnde lag lagda lagdi lagna ban banda bandi banana banaya chakk chak chukk chukna leya laya pehla pehle pehli agge pichhe piche utte heth thalle andron bahar bahron andar karke kolo val vall jithe othe ethe ithe uthe oh ehe eh jeda jehra jina jinna jinni unna unhna ena enna ohna onha rabb rab shukar shukriya dhanwaad dhanvad sat sri akaal satshriakal veer veere bhaji paaji baji bhain bhen puttar putt maape maa bapu bebe yaar yaara dost dosti changiyan vadiyan sohniyan galan gallan gallbaat galbaat kamkar kamkaar chinta fikar fikr fikraan soch sochna sochde sukhi khush khushi dukhi dukkh dukh dard dhol music gaana gana nach nachna khed khedna khedde kharid khareed bazaar dukaan dukan paise paisa rupaye rupaiya chah cha dudh doodh lassi mitthi mithi khatti tikhi mirch sabzi sabji dal daal rajma chawal chaaval paratha parontha makan makaan darwaza darvaza khidki rasta raah raasta gaddi gaadi bus rail safar mausam sard garm garmi sardi barsaat barish baarish meenh meeh hawa havva dhoop dhupp dhup sooraj suraj chann chan raat din savere saver sham shaam dupaher dupahar samaa sama samay waqt meeting office laptop computer homework class test exam assignment project message call reply email photo video update download internet online offline charger battery phone calendar reminder alarm lunch dinner breakfast snack coffee tea chai pakka paki theek thik bilkul jaroor zaroor shayad maybe ok okay please thanks sorry welcome hello hi bye goodnight goodmorning"
for x in seed.split():pa[h('authored-pa:'+x)].add(x)
counts=collections.Counter()
for fam,words in sorted(pa.items()):
 words={x for x in words if re.fullmatch('[a-z]{2,32}',x)}
 if not words:continue
 if words&train_shapes and words&held_shapes:counts['ambiguous_family_skipped']+=1;continue
 held=bool(words&held_shapes)or(not words&train_shapes and int(h('pa-internal-dev:'+fam)[:16],16)%10==0)
 for w in sorted(words):
  rr=('pa-procedural',w,fam,'native-tatoeba-or-authored-procedural')
  if held:dv.append(rr);held_shapes.add(w)
  else:tr.append(rr);train_shapes.add(w)
  counts['dev'if held else'train']+=1
assert not train_shapes&held_shapes
O=D/'actual-corpus';O.mkdir(mode=0o700)
def write(n,rows):
 p=O/n
 with p.open('x')as f:
  for row in rows:f.write(row+'\n')
  f.flush();os.fsync(f.fileno())
 return sha(p)
files={}
for name,rows in [('train-words.tsv',tr),('synthetic-dev-words.tsv',dv)]:files[name]=write(name,('\t'.join(x)for x in sorted(set(rows))))
files['held-shape-hashes.txt']=write('held-shape-hashes.txt',sorted(h('mykb-held-shape:'+x)for x in held_shapes))
files['ATTRIBUTION.txt']=write('ATTRIBUTION.txt',(F/'ATTRIBUTION.txt').read_text().splitlines()+['Tatoeba public Punjabi native text (CC BY 2.0 FR), https://tatoeba.org and https://creativecommons.org/licenses/by/2.0/fr/ ; procedural Romanization, not human annotations.', 'Original hand-authored common Roman word seed and spelling variants, not external text.'])
receipt=dict(source_filter_receipt=sha(F/'receipt.json'),tatoeba_receipt=sha(T/'receipt.json'),counts={k:dict(collections.Counter(x[0]for x in set(v)))for k,v in [('train',tr),('synthetic_dev',dv)]},punjabi_procedural_counts=dict(counts),synthetic_only=True,no_upstream_eval_member_opened=True,files=files)
with (O/'receipt.json').open('x')as f:json.dump(receipt,f,sort_keys=True,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
print('MYKB_OPEN_CTC_PUBLIC_TRAIN_CORPUS',receipt['counts'],receipt['punjabi_procedural_counts'])
