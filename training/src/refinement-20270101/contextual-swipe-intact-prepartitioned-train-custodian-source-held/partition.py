"""One separate public corpus custodial pass; no raw held output.
Trainer receives only this exact TRAIN projection, never the source archive.
"""
import bz2,hashlib,re,collections,pathlib as P,sys,os,json
if sys.flags.optimize:raise RuntimeError('optimized interpreter forbidden')
SOURCE='97eeb4cdb9ea60c4c90501fbf50b39896e2effa99bf44690da876e5b74f83ebf'
RX=re.compile(r"[a-z]+(?:'[a-z]+)*")
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def main():
 src=P.Path(os.environ['MYKB_PUBLIC_SENTENCE_SOURCE']);out=P.Path(os.environ['MYKB_TRAIN_PROJECTION_OUT']);assert sha(src)==SOURCE
 seen=set();stats=collections.Counter();manifest=hashlib.sha256()
 with bz2.open(src,'rt',encoding='utf-8',errors='strict')as f,(out/'intact-train.txt').open('x')as d:
  for line in f:
   col=line.rstrip('\n').split('\t',2)
   if len(col)<3 or col[1]not in ('eng','en'):continue
   words=RX.findall(col[2].lower().replace('’',"'"))
   if len(words)<2:continue
   text=' '.join(words);digest=hashlib.sha256(text.encode()).digest();split=int.from_bytes(digest[:2],'little')%100
   if split in(0,1):stats['excluded_'+str(split)]+=1;continue
   if digest in seen:stats['duplicate_train']+=1;continue
   seen.add(digest);stats['train_sentences']+=1;stats['sentence_quarter_'+str(int.from_bytes(digest[2:10],'little')%4)]+=1;manifest.update(digest);d.write(text+'\n')
  d.flush();os.fsync(d.fileno())
 assert stats['train_sentences']==len(seen) and stats['excluded_0'] and stats['excluded_1']
 with (out/'receipt.json').open('x')as f:json.dump(dict(source_sha256=SOURCE,projection_sha256=sha(out/'intact-train.txt'),sentence_roster_sha256=manifest.hexdigest(),stats=dict(stats),train_only=True,original_split_excluded=[0,1],no_held_text_or_ids_written=True),f,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
if __name__=='__main__':main()
