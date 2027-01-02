"""Rich label-preserving mutation from each genuine normalized TRAIN gesture.
No target key coordinates enter the mutation; retains actual path identity.
"""
import numpy as np,math
def mutate(x,centers,rng,repeat=False,long=False):
 assert x.shape==(129,) and centers.shape==(26,2) and np.isfinite(x).all()and np.isfinite(centers).all()and x[-1]>=0
 p=np.column_stack((x[:64],x[64:128])).astype(np.float64);t=np.linspace(0.,1.,64)
 # Positive local timing warp: monotone, same endpoints. Emphasize or
 # compress observed slower segments (including real repeats/dwells).
 speed=np.linalg.norm(np.diff(p,axis=0),axis=1);local=np.convolve(rng.normal(0,.26,63),[.15,.25,.20,.25,.15],'same')
 q=np.quantile(speed,.25);low=speed<=q;dwell=bool(rng.random()<(.72 if repeat else .45))
 dt=np.exp(np.clip(local+((.42 if repeat else .32)*low if dwell else 0),-.55,.55));u=np.r_[0.,np.cumsum(dt)];u/=u[-1];u[-1]=1.
 assert np.all(np.diff(u)>0)and u[0]==0 and u[-1]==1
 base=np.column_stack([np.interp(t,u,p[:,j])for j in range(2)])
 # Local overshoot/undershoot follows actual tangent/normal, not label.
 mid=int(rng.integers(8,56));slope=base[mid+3]-base[mid-3];mag=float(np.linalg.norm(slope));unit=slope/max(mag,1e-8);normal=np.array([-unit[1],unit[0]])
 pulse=np.exp(-.5*((np.arange(64)-mid)/rng.uniform(2.5,6.5))**2);pulse[0]=pulse[-1]=0.
 overshoot=rng.uniform(-.18,.18)*unit+rng.uniform(-.12,.12)*normal
 delta=pulse[:,None]*overshoot
 # Smooth near-key shortcut along observed curve, not gold target.
 shortcut=bool(rng.random()<(.30 if long else .22))
 if shortcut:
  m=int(rng.integers(4,60));d=(base[m-3]+base[m+3])/2-base[m];norm=float(np.linalg.norm(d));d*=min(1.,.18/max(norm,1e-8));g=np.exp(-.5*((np.arange(64)-m)/3.)**2);g[0]=g[-1]=0.;delta+=g[:,None]*d
 # Correlated sensor noise plus hand offset/drift (synthetic assumptions).
 noise=np.zeros((64,2),dtype=np.float64)
 for i in range(1,64):noise[i]=.72*noise[i-1]+rng.normal(0,.018,2)
 noise=np.clip(noise,-.06,.06)
 hand=np.clip(rng.normal(0,.07,2),-.14,.14);drift=np.clip(rng.normal(0,.055,2),-.12,.12)
 delta+=noise+hand+t[:,None]*drift
 # Absolute perturbation bounded to .35 actual key-coordinate units.
 norm=np.linalg.norm(delta,axis=1);delta*=np.minimum(1.,.35/np.maximum(norm,1e-12))[:,None]
 assert np.max(np.linalg.norm(delta,axis=1))<=.3500001
 v=base+delta
 # Irregular observed sampling and dropout then fixed-time resample:
 # preserve endpoints; no pretending original sensor timestamps known.
 rate=int(rng.integers(40,97));st=np.sort(np.clip(np.linspace(0,1,rate)+rng.normal(0,.002,rate),0,1));st[0]=0.;st[-1]=1.;keep=rng.random(rate)>.08;keep[0]=keep[-1]=True;st=np.unique(st[keep]);assert len(st)>=2
 z=np.column_stack([np.interp(t,st,np.interp(st,t,v[:,j]))for j in range(2)])
 # Coordinate/layout augmentation same genuine center convention as E.
 scale=rng.uniform(.94,1.06,2);off=np.clip(rng.normal(0,.025,2),-.06,.06)
 c=centers.astype(np.float64)*scale[None]+off[None]
 z[:,0]=( (z[:,0]/5-.9)*scale[0]+off[0]+.9)*5
 z[:,1]=( (z[:,1]-1)*scale[1]+off[1]+1)
 duration=float(np.clip(float(x[-1])*rng.lognormal(0,.14),.04,60.))
 out=np.r_[z[:,0],z[:,1],duration].astype('f4');cc=c.astype('f4')
 assert out.shape==x.shape and cc.shape==centers.shape and np.isfinite(out).all()and np.isfinite(cc).all()
 return out,cc,dict(warped=1,observed_low_speed_emphasis=int(dwell),local_shortcut=int(shortcut),irregular_resampled=1,coordinated_layout=1)
def fixture():
 # no real input, synthetic genuine XY continuous path with repeated dwell.
 t=np.linspace(0,1,64);x=np.r_[4*t,1+.4*np.sin(t*9),.8].astype('f4');c=np.c_[np.linspace(-.9,.9,26),np.linspace(-1,1,26)].astype('f4')
 for i in (0,1,999):
  a,b,m=mutate(x,c,np.random.default_rng(i));z,d,n=mutate(x,c,np.random.default_rng(i));assert np.array_equal(a,z)and np.array_equal(b,d)and m==n and not np.array_equal(x,a) and 0<a[-1]<=60
 assert not np.array_equal(mutate(x,c,np.random.default_rng(0))[0],mutate(x,c,np.random.default_rng(1))[0])
if __name__=='__main__':fixture();print('MYKB_REAL_MUTATION_SOURCE_FIXTURE_PASS')
