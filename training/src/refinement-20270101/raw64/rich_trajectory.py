"""Continuous synthetic gesture generator; actual real TRAIN statistics
calibrate duration/end offsets/path ratio. Other sensor/layout perturbations
are predeclared simulation, not falsely asserted as measured writer behavior.
"""
import collections, math, numpy as np
def physical(w):return ''.join(x for x in w.lower()if 'a'<=x<='z')
def bucket(w):
 n=len(w);return ('2-4' if n<=4 else '5-8' if n<=8 else '9-12' if n<=12 else '13+',any(a==b for a,b in zip(w,w[1:])))
def summarize(real_batches,keys):
 groups=collections.defaultdict(list)
 for words,x in real_batches:
  assert x.shape==(len(words),129)
  for w,v in zip(words,x):
   w=physical(w);p=np.column_stack((v[:64],v[64:128]));k=np.asarray([keys[c]for c in w],float)
   ideal=max(1.,float(np.linalg.norm(np.diff(k,axis=0),axis=1).sum()))
   length=float(np.linalg.norm(np.diff(p,axis=0),axis=1).sum())
   row=(float(v[-1])/ideal,float(np.linalg.norm(p[0]-k[0])),float(np.linalg.norm(p[-1]-k[-1])),length/ideal)
   assert all(math.isfinite(t)and t>=0 for t in row)
   groups[bucket(w)].append(row)
 allrows=[x for g in groups.values()for x in g]
 assert len(allrows)>=1024
 return {'all':np.percentile(allrows,[10,25,50,75,90],axis=0).tolist(),**{str(k):np.percentile(v,[10,25,50,75,90],axis=0).tolist()for k,v in groups.items()if len(v)>=20}}
def sample_quantile(x,rng,col,lo,hi):
 return float(np.clip(np.interp(rng.uniform(.1,.9),[.1,.25,.5,.75,.9],np.asarray(x)[:,col]),lo,hi))
def make(word,keys,profile,rng):
 w=physical(word);assert 2<=len(w)<=32 and len(w)+sum(a==b for a,b in zip(w,w[1:]))<=64
 # A deliberately interrupted gesture targets only the actual observed prefix.
 partial=len(w)>=5 and rng.random()<.09
 if partial:w=w[:int(rng.integers(2,len(w)))]
 k=np.asarray([keys[c]for c in w],float);ideal=max(1.,float(np.linalg.norm(np.diff(k,axis=0),axis=1).sum()))
 q=profile.get(str(bucket(w)),profile['all'])
 duration=min(60.,max(.04,sample_quantile(q,rng,0,.008,.25)*ideal*rng.lognormal(0,.12)))
 start_err=sample_quantile(q,rng,1,.015,.65);end_err=sample_quantile(q,rng,2,.015,.65)
 ratio=sample_quantile(q,rng,3,.55,2.)
 # Writer latent bias, spatially correlated key error and one near-key shift.
 hand=rng.normal(0,.09,2);drift=rng.normal(0,.12,2);base=k.copy()
 base+=hand+np.linspace(0,1,len(w))[:,None]*drift+rng.normal(0,.07,(len(w),2))
 def radial_error(mag):
  a=rng.uniform(0,2*math.pi);return mag*np.array([math.cos(a),math.sin(a)])
 base[0]+=radial_error(start_err);base[-1]+=radial_error(end_err)
 confused=False;missed=False
 if len(w)>=3 and rng.random()<.18:
  i=int(rng.integers(1,len(w)-1));near=sorted((float(np.linalg.norm(np.asarray(v)-k[i])),ch)for ch,v in keys.items()if ch!=w[i])
  ch=near[int(rng.integers(0,min(3,len(near))))][1];base[i]+=(np.asarray(keys[ch])-k[i])*rng.uniform(.2,.55);confused=True
 if len(w)>=4 and rng.random()<.11:
  # Missing an observed key visit is a local shortcut, not arbitrary truncation
  # and not a gold insertion. Intended full word retained for difficult sample.
  i=int(rng.integers(1,len(w)-1));base[i]=.25*base[i]+.75*(base[i-1]+base[i+1])/2;missed=True
 points=[base[0]];times=[0.];t=0.;repeat_dwell=0
 for i,(a,b) in enumerate(zip(base,base[1:])):
  delta=b-a;dist=float(np.linalg.norm(delta));repeated=w[i]==w[i+1]
  seg=(.05+.05*dist)*float(rng.lognormal(0,.55))
  if repeated:seg=max(seg,.05)
  normal=np.array([-delta[1],delta[0]])/(dist+1e-5)
  bend=float(rng.normal(0,.10+.18*min(1.,abs(ratio-1.))))
  c1=a+delta*.28+normal*bend+rng.normal(0,.025,2)
  c2=a+delta*.76-normal*bend*.6+rng.normal(0,.025,2)
  # Variable speed through smoothly curved control points.
  for u in (.15,.30,.45,.6,.75,.90):
   z=(1-u)**3*a+3*(1-u)**2*u*c1+3*(1-u)*u*u*c2+u**3*b
   points.append(z);times.append(t+seg*u)
  points.append(b);times.append(t+seg);t+=seg
  if repeated:
   repeat_dwell+=1;t+=float(rng.uniform(.015,.12));points.append(b+rng.normal(0,.025,2));times.append(t)
  elif rng.random()<.17:t+=float(rng.uniform(.008,.07));points.append(b+rng.normal(0,.015,2));times.append(t)
 assert t>0;times=np.asarray(times)/t*duration;points=np.asarray(points)
 # Irregular sensor sampling/dropout, then ordinary fixed-time resample; rate
 # and dropout are synthetic stressors, not estimated from resampled public data.
 rate=float(rng.uniform(35,180));n=max(8,min(1000,int(duration*rate)+2))
 sensor=np.sort(np.clip(np.linspace(0,duration,n)+rng.normal(0,1/(rate*5),n),0,duration))
 sensor[0]=0.;sensor[-1]=duration
 keep=rng.random(n)>.12;keep[0]=keep[-1]=True;sensor=np.unique(sensor[keep])
 path=np.column_stack([np.interp(sensor,times,points[:,i])for i in range(2)])
 noise=np.zeros_like(path)
 for i in range(1,len(noise)):noise[i]=.72*noise[i-1]+rng.normal(0,.025,2)
 path+=noise
 grid=np.linspace(0,duration,64);path=np.column_stack([np.interp(grid,sensor,path[:,i])for i in range(2)])
 # Actual affine transform supplied to the spatial model's target centers.
 theta=float(rng.normal(0,.025));s=rng.uniform(.90,1.10,2)
 mat=np.array([[math.cos(theta)*s[0],-math.sin(theta)*s[1]],[math.sin(theta)*s[0],math.cos(theta)*s[1]]])
 offset=rng.normal(0,.08,2);path=path@mat.T+offset
 centers=np.asarray([keys[c]for c in 'abcdefghijklmnopqrstuvwxyz'])@mat.T+offset
 centers[:,0]=centers[:,0]/5-.9;centers[:,1]-=1
 x=np.r_[path[:,0],path[:,1],duration].astype('f4')
 assert x.shape==(129,) and np.isfinite(x).all() and 0<x[-1]<=60
 return w,x,centers.astype('f4'),dict(partial=partial,shortcut=missed,near_key=confused,repeated_dwell=repeat_dwell)
