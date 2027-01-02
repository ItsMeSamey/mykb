"""Export exact active-only CTC checkpoint merged with authentic frozen E state.
Model export candidate, not training, test data or deployment.
"""
import argparse,hashlib,json,os,pathlib,struct,sys
if sys.flags.optimize:raise RuntimeError('assertions required')
def sha(p):
 with p.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
def main():
 a=argparse.ArgumentParser();a.add_argument('--projected-source',type=pathlib.Path,required=True);a.add_argument('--base',type=pathlib.Path,required=True);a.add_argument('--base-sha',required=True);a.add_argument('--checkpoint',type=pathlib.Path,required=True);a.add_argument('--checkpoint-sha',required=True);a.add_argument('--output',type=pathlib.Path,required=True);v=a.parse_args()
 base=v.base.resolve();ck=v.checkpoint.resolve();src=v.projected_source.resolve()
 for p,d in [(base,v.base_sha),(ck,v.checkpoint_sha),(src/'compositional_ctc.py','829f8fc6255eceb58e6d56f0bbc0c949cc3c17bac3ade0d57b99702d316b0e25'),(src/'large_pilot.py','9defea0eb02de64d635c4a951f89622d33e75173a7732f44a62c61fb3e47ccc4'),(src.parent/'shared_candidate_hard.py','797e67ec1803a36a6d7d0b666686c823ffc2daeb154efbd49b218b9b70b092fe')]:assert p.is_file() and not p.is_symlink()and sha(p)==d
 assert v.base_sha=='82fadf667c5e72d884f4d7ac8781e17d3f2d19be53b70d3f040a2d616dcbc523'
 sys.path.insert(0,str(src));import torch,numpy as np
 import compositional_ctc as E
 torch.set_num_threads(1);torch.set_num_interop_threads(1)
 original=torch.load(base,map_location='cpu',weights_only=True);snap=torch.load(ck,map_location='cpu',weights_only=True)
 assert original['complete']and(original['width'],original['depth'],original['mixtures'])==(160,6,3)
 assert snap['complete']and snap['ancestor']==v.base_sha and snap['architecture']==[160,6,3]
 if snap['format']=='mykb.open-ctc-full.v1':assert snap['phase']==3 and snap['end']==15587 and 'pilot_only' not in snap
 else:assert snap['format']=='mykb.open-ctc-augmented-multiepoch.v1' and snap['pilot_only'] is False
 net=E.GestureCTC(160,6,3);net.load_state_dict(original['model']);state=net.state_dict()
 chosen=lambda n:any(n.startswith(p)for p in ('blocks.4.','blocks.5.','out.','spatial.','direct.','gate.'))
 frozen={n:hashlib.sha256(t.detach().cpu().contiguous().numpy().tobytes()).hexdigest()for n,t in state.items()if not chosen(n)}
 assert frozen==snap['frozen_sha256']and set(snap['active'])=={n for n in state if chosen(n)}
 assert all(state[n].shape==t.shape and state[n].dtype==t.dtype for n,t in snap['active'].items())
 net.load_state_dict({n:snap['active'].get(n,t)for n,t in state.items()},strict=True);net.eval();del original,snap,state
 out=v.output.resolve();out.mkdir(mode=0o700)
 t=np.linspace(0,1,64,dtype='f4');a=np.r_[6*t,1+.2*np.sin(6*t),.8].astype('f4');c=net.default_centers.detach().numpy().copy().astype('f4')
 model=out/'gesture.fp32.onnx';torch.onnx.export(net,(torch.from_numpy(a[None]),torch.from_numpy(c[None])),model,input_names=['stroke','centers'],output_names=['logp'],opset_version=17,dynamo=False,external_data=False)
 import onnx
 exported=onnx.load(str(model),load_external_data=False);onnx.checker.check_model(exported,full_check=True)
 assert all(t.data_location!=onnx.TensorProto.EXTERNAL for t in exported.graph.initializer)
 # Synthetic parity only, no labels or private traces. Native actual fixture
 # expects one exact fixed-shape row with reference CPU log probabilities.
 rng=np.random.default_rng(20270131)
 with (out/'inference-fixture.bin').open('xb')as f,torch.inference_mode():
  f.write(b'MYKBNATIVEv1'+struct.pack('<I',512))
  for i in range(512):
   v=rng.uniform(-.2,.2,6);x=np.r_[6*t+v[0]+v[1]*np.sin((i%7+1)*t),1+v[2]+v[3]*np.cos((i%9+1)*t),rng.uniform(.08,5.)].astype('<f4');centers=(c*np.float32(rng.uniform(.96,1.04))+rng.uniform(-.04,.04,(1,2))).astype('<f4')
   p=net(torch.from_numpy(x[None]),torch.from_numpy(centers[None]))[0].numpy().astype('<f4');assert p.shape==(64,27)and np.isfinite(p).all()
   f.write(x.tobytes()+centers.tobytes()+p.tobytes())
  f.flush();os.fsync(f.fileno())
 receipt=dict(format='mykb.open-ctc-native-export.v1',base_sha=v.base_sha,checkpoint_sha=v.checkpoint_sha,model_sha256=sha(model),model_bytes=model.stat().st_size,fixture_sha256=sha(out/'inference-fixture.bin'),fixture_rows=512,torch=torch.__version__,numpy=np.__version__,onnx=onnx.__version__,opset=17,fp32=True,quantization='none',frozen_count=len(frozen),actual_native_parity_pending=True,never_deployed=True)
 assert sha(base)==v.base_sha and sha(ck)==v.checkpoint_sha
 (out/'export-receipt.json').write_text(json.dumps(receipt,sort_keys=True,indent=2)+'\n')
 print(json.dumps(receipt,sort_keys=True))
if __name__=='__main__':main()
