"""Independent genuine prior compiled native CTC exact score witness.
Compare actual full-training logits and PyTorch CTC sequence NLL, no new ABI.
"""
import ctypes as C,numpy as np,hashlib
def witness(lib,logits,words,negatives,pos_nll,neg_nll):
 with lib.open('rb')as f:assert hashlib.file_digest(f,'sha256').hexdigest()=='bde35a140eb8ce02af926e8d0ef2142065f711e6b91fc025c7ac98eb1b839d77'
 f=C.CDLL(str(lib)).ctc_exact_words;f.argtypes=[C.c_void_p,C.c_uint32,C.POINTER(C.c_char_p),C.c_uint32,C.c_void_p];f.restype=None
 # Actual logits already log-softmax; native consumes exp float32 exactly
 # as genuine real DEV evaluation. Compare score values, not model labels.
 p=logits.detach().exp().cpu().numpy().transpose(1,0,2);a=pos_nll.detach().cpu().numpy();b=neg_nll.detach().cpu().numpy();delta=[];pairs=[]
 for j,(i,kind,w)in enumerate(negatives):
  probs=np.ascontiguousarray(p[i],dtype='f4');names=(C.c_char_p*2)(words[i].encode(),w.encode());out=np.empty(2,'f4');f(probs.ctypes.data,len(probs),names,2,out.ctypes.data)
  assert np.isfinite(out).all()and np.isfinite([a[i],b[j]]).all()
  e=np.abs(out+np.array([a[i],b[j]],dtype='f4'));assert np.all(e<=.005+5e-5*np.abs(out)),(float(e.max()),float(abs(out).max()))
  dm=float((out[0]-out[1])-(b[j]-a[i]));delta.extend(map(float,e));pairs.append(abs(dm))
 assert delta and pairs
 return dict(pairs=len(pairs),max_abs_nll_error=max(delta),max_abs_margin_error=max(pairs))
