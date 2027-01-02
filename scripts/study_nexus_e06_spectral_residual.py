#!/usr/bin/env python3
"""Optional source-only actual speech spectral reconstruction study.

Uses the exact twelve already bundled, verified CC0/CC BY neutral Japanese
recordings and original contributor/source provenance in their manifest. No
fetch, speaker imitation, source export, generated speech or learned weight
publication. Four fal originals fit generic residual damping, four different
Fukujinzuke originals calibrate it; four recordings of two disjoint public
contributors remain sealed until selection completes. Each original is
measured under twelve controlled broad EQ distortions (including high/low
band attenuation and temporal changes); unchanged original is the actual
reference. The whole clips provide no independent phoneme-region labels.

This isolated NumPy implementation mirrors current native broad spectral
measurement, log gain, phase-preserving overlap-add, exact clock, peak and
level guards. It is not a native Android run or perceptual evaluation.
No waveform is written; output contains only aggregate reconstruction errors.
"""
import json,pathlib,subprocess,hashlib,numpy as np,collections
P=pathlib.Path(__file__).resolve().parents[1]/'app/src/main/assets/asterion/neutral-voice';RATE=48000;N=1024;H=N//2;EDGES=np.array([250.,500.,900.,1500.,2500.,4000.,8000.]);CENTERS=np.array([125.,353.553390593,670.82039325,1161.89500386,1936.4916731,3162.27766017,5656.85424949,11313.70849898]);W=np.hanning(N+1)[:-1];F=np.arange(N//2+1)*RATE/N
assert hashlib.sha256((P/'manifest.json').read_bytes()).hexdigest()=='3ffa1ee26f51dba5c4aa17dfa05efa42737ef7ab0cde003ed61448d709f2fda5'

def measure(x):
 out=np.full((4,8),np.nan)
 for part in range(4):
  a=len(x)*part//4;z=len(x)*(part+1)//4;n=z-a
  if n<256:continue
  size=2**int(np.floor(np.log2(min(n,1024))));step=size//2;last=z-size;at=a;power=np.zeros(8);sup=np.zeros(8,bool);band=np.searchsorted(EDGES,np.arange(1,size//2+1)*RATE/size,side='right');w=np.hanning(size+1)[:-1]
  while True:
   v=abs(np.fft.rfft(x[at:at+size]*w))[1:]**2;np.add.at(power,band,v);sup[band]=True
   if at==last:break
   at=min(last,at+step)
  if power.sum()>1e-20:out[part,sup]=np.sqrt(power[sup]/power.sum())
 return out

def anchors(a,z):
 out=np.zeros_like(a)
 for i,(x,y) in enumerate(zip(a,z)):
  m=np.isfinite(x)&np.isfinite(y);u=np.where(m,x,0);v=np.where(m,y,0);un=np.linalg.norm(u);vn=np.linalg.norm(v)
  if m.sum()<2 or min(un,vn)<=1e-10:continue
  support=m&(u>1e-4);out[i,support]=np.clip(np.log(np.maximum(v[support]/vn,1e-4)/(u[support]/un)),-np.log(2),np.log(2))
 return out

def render(x,log):
 total=len(x);points=np.array([(total*q//4+total*(q+1)//4-1)*.5 for q in range(4)]);out=np.zeros(total);norm=np.zeros(total);center=0
 while True:
  at=min(center,total-1);idx=np.searchsorted(points,at,side='left')
  if idx==0:g=log[0]
  elif idx==len(points):g=log[-1]
  else:
   t=np.clip((at-points[idx-1])/max(points[idx]-points[idx-1],1e-12),0,1);t=t*t*(3-2*t);g=log[idx-1]*(1-t)+log[idx]*t
  origin=center-H;a=max(0,origin);z=min(total,origin+N);lo=a-origin;hi=z-origin;wave=np.zeros(N);wave[lo:hi]=x[a:z];fft=np.fft.rfft(wave*W);weights=np.exp(np.interp(np.log(np.maximum(F,1)),np.log(CENTERS),g));weights[0]=1;before=np.sum(abs(fft)**2*np.r_[1,np.full(N//2-1,2),1]);f=fft*weights;after=np.sum(abs(f)**2*np.r_[1,np.full(N//2-1,2),1]);q=np.sqrt(before/after) if min(before,after)>1e-20 else 1
  out[a:z]+=np.fft.irfft(f)[lo:hi]*W[lo:hi]*q;norm[a:z]+=W[lo:hi]**2
  if center>=total-1:break
  center+=H
 return out/norm

def error(a,z):return np.nanmean(abs(a-z))
def accept(x,y,target):
 a=measure(x);b=measure(y);return np.isfinite(b).sum()==np.isfinite(a).sum() and error(b,target)+1e-8/max(1,np.isfinite(a).sum())<error(a,target) and np.max(np.abs(y))<=max(1.,np.max(np.abs(x))) and abs(np.sqrt(np.mean(y*y))/max(np.sqrt(np.mean(x*x)),1e-12)-1)<=.15

def distortion(n):
 base=[np.linspace(-.65,.65,8),np.linspace(.65,-.65,8),np.array([.4,.4,-.69,-.69,.2,.2,.4,.4]),np.array([.2,.2,.2,.2,.2,.2,-.69,-.69]),np.array([-.69,-.69,.2,.2,.2,.2,.2,.2]),np.array([-.6,.45,-.6,.45,-.6,.45,-.6,.45])][n%6]
 return np.stack([base*(-1 if n>=6 and j%2 else 1) for j in range(4)])

def cases(rows):
 for r in rows:
  raw=(P/r['file']).read_bytes();assert hashlib.sha256(raw).hexdigest()==r['sha256'];pcm=subprocess.check_output(['ffmpeg','-v','error','-i','pipe:0','-ac','1','-ar',str(RATE),'-f','f32le','pipe:1'],input=raw);x=np.frombuffer(pcm,'<f4').astype(float);assert np.isfinite(x).all() and np.max(np.abs(x))>0
  # Actual decoded original remains unchanged; no invented phone intervals.
  for n in range(12):
   y=render(x,distortion(n));target=measure(x);base_gain=anchors(measure(y),target);base=render(y,base_gain);base=base if accept(y,base,target) else y
   delta=anchors(measure(base),target)
   yield r['file'],n,x,y,target,base_gain,base,delta

def score(rows,alphas):
 ops={a:collections.defaultdict(list) for a in alphas};clean={}
 for file,n,x,y,t,g,b,d in cases(rows):
  eb=error(measure(b),t);wb=np.mean(np.abs(x-b))
  for a in alphas:
   new=render(y,np.clip(g+a*d,-np.log(2),np.log(2)));new=new if accept(y,new,t) and error(measure(new),t)<eb else b
   en=error(measure(new),t);wn=np.mean(np.abs(x-new));ops[a][file].append((eb,en,wb,wn,n))
 return ops
r=json.load(open(P/'manifest.json'))['files'];fit=[x for x in r if x['speakerCredit']=='fal'];cal=[x for x in r if x['speakerCredit']=='Fukujinzuke'];held=[x for x in r if x['role']=='sealed'];alphas=[.25,.5,.75,1,1.25,1.5];
# Distinct speakers and source roots are established before any measurement.
assert len(fit)==len(cal)==len(held)==4
assert not ({x['speakerCredit'] for x in fit}&{x['speakerCredit'] for x in cal}|{x['speakerCredit'] for x in fit+cal}&{x['speakerCredit'] for x in held})
assert len({x['sha256'] for x in fit+cal+held})==12

def summarize(data):
 return np.array([v[:4] for vs in data.values() for v in vs]).mean(0)

fit_metrics=score(fit,alphas);cal_metrics=score(cal,alphas)
# Select only parameters with nonregressing waveform error on every
# construction/calibration original, then choose joint spectral improvement.
valid=[]
for a in alphas:
 if all(np.array(v)[:,3].sum()<=np.array(v)[:,2].sum()+1e-10 for d in (fit_metrics[a],cal_metrics[a]) for v in d.values()):
  valid.append(a)
 assert all(np.isfinite(summarize(d[a])).all() for d in (fit_metrics,cal_metrics))
selected=min(valid,key=lambda a:summarize(fit_metrics[a])[1]+summarize(cal_metrics[a])[1]);assert selected==1.5
print('frozen fit/calibration damping',selected,'fit',summarize(fit_metrics[selected]),'calibration',summarize(cal_metrics[selected]))
# Do not choose or tune any parameter after opening the sealed originals.
ops=score(held,[selected])[selected];all_rows=[]
for f,v in ops.items():
 x=np.array(v);all_rows.extend(v);print('sealed source',f,'mean',x[:,:4].mean(0))
a=np.array(all_rows)
assert len(a)==48 and np.all(a[:,1]<=a[:,0]+1e-10) and np.all(a[:,3]<=a[:,2]+1e-10)
assert np.sum(a[:,1]<a[:,0]-1e-10)==48
print('sealed mean spectral-before/after and waveform-before/after',a[:,:4].mean(0),'cases',len(a), 'spectral regressions',np.sum(a[:,1]>a[:,0]+1e-10),'waveform regressions',np.sum(a[:,3]>a[:,2]+1e-10))
for j in range(12):
 z=a[a[:,4]==j];m=z[:,:4].mean(0);assert m[1]<m[0] and m[3]<m[2];print('distortion family',j,m)
for row in held:
 raw=(P/row['file']).read_bytes();x=np.frombuffer(subprocess.check_output(['ffmpeg','-v','error','-i','pipe:0','-ac','1','-ar',str(RATE),'-f','f32le','pipe:1'],input=raw),'<f4').astype(float)
 assert np.all(anchors(measure(x),measure(x))==0)
print('all four exact no-target-change cases preserve identity gain; no phoneme ground truth, voice identity, synthesis, or phone competence claimed')
