"""Verify or recreate the exact *projected* public TRAIN experiment inputs.
No downloads or evaluation, no source mutation, no automatic deployment.
"""
import argparse,hashlib,json,os,pathlib,shutil,stat,subprocess,sys
HERE=pathlib.Path(__file__).resolve().parent
if sys.flags.optimize:raise RuntimeError("assertions required")
def digest(p):
 h=hashlib.sha256()
 with p.open('rb') as f:
  for v in iter(lambda:f.read(1024*1024),b''):h.update(v)
 return h.hexdigest()
def checked(base,name):
 n=pathlib.Path(name)
 if n.is_absolute()or '..'in n.parts:raise ValueError(name)
 p=base/n
 if not p.resolve().is_relative_to(base.resolve()):raise ValueError(name)
 return p
def verify(p,r):
 if p.is_symlink()or not p.is_file()or p.stat().st_size!=r['bytes']or digest(p)!=r['sha256']:raise RuntimeError(f'exact input missing or mismatch: {p}')
def main():
 a=argparse.ArgumentParser();a.add_argument('mode',choices=('verify','stage-sources','run-augmented'));a.add_argument('projection',type=pathlib.Path);a.add_argument('--binding',type=pathlib.Path);a.add_argument('--output',type=pathlib.Path);a.add_argument('--phase',type=int,default=0);a.add_argument('--previous',type=pathlib.Path);v=a.parse_args()
 root=v.projection.resolve();root.mkdir(parents=True,exist_ok=True);rows=json.loads((HERE/'train-inputs.json').read_text())['rows']
 assert len(rows)==66 and len({r['target']for r in rows})==66
 if v.mode=='stage-sources':
  for r in rows:
   if 'source'not in r:continue
   s=checked(HERE,r['source']);verify(s,r);p=checked(root,r['target']);p.parent.mkdir(parents=True,exist_ok=True)
   if not p.exists():
    with s.open('rb')as i,p.open('xb')as o:shutil.copyfileobj(i,o)
   verify(p,r)
  print('Source staged. Provide remaining authenticated public inputs, then verify.');return
 for r in rows:verify(checked(root,r['target']),r)
 print(f'Verified {len(rows)} input files')
 if v.mode=='verify':return
 if v.binding is None or v.output is None:a.error('run requires --binding and --output')
 b=v.binding.resolve();out=v.output.resolve();phase=v.phase
 if not 0<=phase<12 or out.exists()or root.parent!=b.parent or root.parent!=out.parent:raise RuntimeError('require phase0..11 and projection/binding/output as siblings under the same work directory')
 recipe=json.loads((HERE/'phase0-binding.json').read_text())
 if phase==0:
  if v.previous is not None or not b.is_dir()or b.name!='binding-phase0':raise RuntimeError('phase0 requires existing exact ancestral binding')
  actual=json.loads((b/'phase-binding.json').read_text())
  if 'files'in actual:
   for r in actual['files'].values():r.pop('path',None)
  if recipe!=actual:raise RuntimeError('exact phase0 binding mismatch')
  for n,r in recipe['files'].items():verify(checked(b,n),r)
 else:
  if v.previous is None or b.exists():raise RuntimeError('continuation requires previous phase directory and fresh binding')
  prev=v.previous.resolve()
  if prev.parent!=root.parent or not prev.is_dir():raise RuntimeError('previous phase must be owned sibling')
  r=json.loads((prev/'train-receipt.json').read_text())
  if not (r['complete']and not r['pilot_only']and r['phase']==phase-1 and r['frozen_bit_exact']and r['contrastive_weight']==recipe['aux_weight']and r['corpus_receipt_sha']==recipe['corpus_receipt_sha']and r['geometry_profile_sha']==recipe['geometry_profile_sha']and r['cumulative_real']==r['cumulative_mutated']==r['cumulative_synthetic']):raise RuntimeError('unqualified predecessor')
  c=prev/'ctc-checkpoint.pt';q=prev/'trained-shape-hashes.txt';assert digest(c)==r['checkpoint_sha256'] and digest(q)==r['trained_shapes_sha']
  geom=root.parent/'binding-phase0'/'train-geometry-profile.json';assert digest(geom)==recipe['geometry_profile_sha']
  b.mkdir(mode=0o700)
  for src in (c,q,geom):
   dst=b/src.name
   with src.open('rb')as i,dst.open('xb')as o:shutil.copyfileobj(i,o)
   assert digest(dst)==digest(src)
  new={k:v for k,v in recipe.items()if k not in ('full_shape_hashes','files')}
  new.update(phase=phase,start_kind='augmented-checkpoint',checkpoint_sha=r['checkpoint_sha256'],previous_shapes_sha=r['trained_shapes_sha'],previous_real=r['cumulative_real'],previous_mutated=r['cumulative_mutated'],previous_synthetic=r['cumulative_synthetic'])
  with (b/'phase-binding.json').open('x')as f:json.dump(new,f,sort_keys=True,indent=2)
 if os.sched_getaffinity(0)!={8,9}:raise RuntimeError('historical experiment pins CPU affinity to 8-9; run with taskset -c 8-9')
 out.mkdir(mode=0o700)
 p=root/'refinement-20270101/raw64'
 env={'PATH':'/usr/bin:/bin','LANG':'C.UTF-8','HOME':str(out),'TMPDIR':str(out),'PYTHONNOUSERSITE':'1','PYTHONDONTWRITEBYTECODE':'1','CUBLAS_WORKSPACE_CONFIG':':4096:8','OMP_NUM_THREADS':'1','MKL_NUM_THREADS':'1','OPENBLAS_NUM_THREADS':'1','MYKB_CTC_RAW_ROOT':str(p),'MYKB_CTC_BINDING':str(b),'MYKB_CTC_RESULT':str(out)}
 # This is a direct explicit local experiment, not the shared admission guardian.
 subprocess.run([sys.executable,'-B',str(p/'train_augmented.py'),str(phase)],cwd=out,env=env,check=True)
 for r in rows:verify(checked(root,r['target']),r)
if __name__=='__main__':main()
