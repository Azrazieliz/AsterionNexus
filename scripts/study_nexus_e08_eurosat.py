#!/usr/bin/env python3
"""Neutral EuroSAT, TorchGeo geographic splits; offline research only.

Usage: study_nexus_e08_eurosat.py INPUT_DIRECTORY OUTPUT_DIRECTORY
Inputs: caller-provided torchgeo.zip, train.txt, val.txt, test.txt. No download,
private original, source sample, learned prototype or parameter is shipped.

EuroSAT: Patrick Helber, Benjamin Bischke, Andreas Dengel, Damian Borth,
MIT dataset license (also Copernicus Sentinel Data Terms),
https://github.com/phelber/EuroSAT . Distribution and geographic longitude
split pinned to https://huggingface.co/datasets/torchgeo/eurosat/tree/1c11c73a87b40b0485d103231a97829991b8e22f
(archive EuroSAT.zip, split eurosat-spatial-{train,val,test}.txt).

The angular quantization, source-wise prototype, Wilson study cutoff and
held conservative-lift equations are extracted from native_ordinary_motifs.rs,
not the complete production inference pipeline. The coarse 8x8 RGB baseline
is a pixel proxy, NOT the unavailable acquired E08 encoder. A learned model
is evaluated on independent geographic samples, not licensed owner material,
professional illustrations, region masks, or Android device execution.
"""
import os
for k in ('OPENBLAS_NUM_THREADS','MKL_NUM_THREADS','OMP_NUM_THREADS'):os.environ[k]='2'
import argparse,hashlib,json,zipfile,collections,time,io
from pathlib import Path
import numpy as np
from PIL import Image
from sklearn.cluster import MiniBatchKMeans
from sklearn.decomposition import PCA
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("inputs",type=Path);parser.add_argument("output",type=Path)
args=parser.parse_args();r=args.inputs.resolve();outdir=args.output.resolve()
repo=Path(__file__).resolve().parents[1]
if outdir.is_relative_to(repo) or (outdir.exists() and any(outdir.iterdir())):
 parser.error("a fresh disposable output directory outside the repository is required")
outdir.mkdir(parents=True,exist_ok=True)
rng=np.random.default_rng(20270102)
sha=lambda x:hashlib.sha256(x).hexdigest()
expected={"torchgeo.zip":"8ebea626349354c5328b142b96d0430e647051f26efc2dc974c843f25ecf70bd",
 "train.txt":"2db7d455afb8dcbca898ea19a00f1f90c091734efdbba89e22aaf24056da243f",
 "val.txt":"6c758477604b7057a0fd990d7f6327b63b99a6725aac11a6a9d0174a7fdd8f0b",
 "test.txt":"de22dec83d350cac3b3e4ca8e285cb6733c81ab94bf5bcf9213a567993402452"}
for name,digest in expected.items():
 if sha((r/name).read_bytes())!=digest:parser.error(f"exact pinned research input changed: {name}")
known=['AnnualCrop','Forest','HerbaceousVegetation','Pasture','PermanentCrop','Residential','River','SeaLake']
unknown=['Highway','Industrial']
limits={'train':350,'val':200,'test':300}
roles=[];labels=[];pins=[];pixels=[];exact=[]
z=zipfile.ZipFile(r/'torchgeo.zip');members={Path(v).name:v for v in z.namelist() if v.endswith('.jpg')}
assert len(members)==27000
all_splits={k:(r/(k+'.txt')).read_text().splitlines() for k in limits}
assert len(set(sum(all_splits.values(),[])))==27000
# Use only geographically disjoint author-published split membership and
# immutable filename hashes for sample selection, never model performance.
for role in limits:
 for concept in known+(unknown if role=='test' else []):
  names=sorted([v for v in all_splits[role] if v.startswith(concept+'_')],key=lambda v:sha(('frozen-eurosat-neutral/1:'+v).encode()))[:limits[role]]
  for name in names:
   data=z.read(members[name]);p=np.asarray(Image.open(io.BytesIO(data)).convert('RGB'),np.uint8)
   assert p.shape==(64,64,3)
   roles.append(role);labels.append(concept);pins.append(name);pixels.append(p);exact.append(sha(data))
A=np.asarray(pixels);roles=np.array(roles);labels=np.array(labels)
# Exact/near-raster transitive family quarantine across all selected roles.
parent=np.arange(len(A));buckets=collections.defaultdict(list);exact_index={}
def find(i):
 while parent[i]!=i:parent[i]=parent[parent[i]];i=int(parent[i])
 return i
def union(a,b):
 a,b=find(a),find(b)
 if a!=b:parent[max(a,b)]=min(a,b)
for i,img in enumerate(A):
 for key in ('jpeg:'+exact[i],'raster:'+sha(img.tobytes())):
  if key in exact_index:union(i,exact_index[key])
  else:exact_index[key]=i
 grey=np.asarray(Image.fromarray(img).convert('L').resize((9,8),Image.Resampling.BOX))
 dh=int.from_bytes(np.packbits((grey[:,1:]>grey[:,:-1]).reshape(-1)).tobytes(),'big');buckets[dh].append(i)
# Actual decoded pixels must also be very close; hash alone is not equivalence.
flips=[1<<i for i in range(64)];masks=[0]+flips+[a|b for i,a in enumerate(flips) for b in flips[i+1:]]
comparisons=0
for h,ids in buckets.items():
 for mask in masks:
  other=h^mask
  if other<h or other not in buckets:continue
  for i in ids:
   for j in buckets[other]:
    if (other==h and j<=i) or find(i)==find(j):continue
    comparisons+=1
    if np.mean(np.abs(A[i].astype(np.int16)-A[j].astype(np.int16)))<=.035*255:union(i,j)
groups=collections.defaultdict(list)
for i in range(len(A)):groups[find(i)].append(i)
keep=[];quarantine=0;collapsed=0
for vals in groups.values():
 if len({roles[i] for i in vals})>1 or len({labels[i] for i in vals})>1:quarantine+=len(vals);continue
 keep.append(min(vals,key=lambda i:exact[i]));collapsed+=len(vals)-1
keep=np.array(sorted(keep));A=A[keep];roles=roles[keep];labels=labels[keep];pins=[pins[i] for i in keep];exact=[exact[i] for i in keep]
fit=roles=='train';val=roles=='val';test=roles=='test'
print('source roster',len(A),collections.Counter(roles),quarantine,collapsed,flush=True)
# Baseline actual RGB coarse field, mean-centered via fit only; exact
# quantized angular projection for both representations.
def norm(x):return x/np.maximum(np.linalg.norm(x,axis=-1,keepdims=True),1e-12)
def quant(x):
 v=x/np.maximum(np.max(np.abs(x),axis=-1,keepdims=True),1e-12)*127
 return norm(np.sign(v)*np.floor(np.abs(v)+.5))
base=A.astype(np.float32).reshape(len(A),8,8,8,8,3).mean((2,4)).reshape(len(A),-1)/255
base=quant(base-base[fit].mean(0)).astype(np.float32)
# Learned transferable local representation: actual RGB/structure patches,
# PCA whitening + unsupervised visual vocabulary, fit pixels only. No class
# labels in encoder or spatial metadata. Keep all patches at serving time.
def patches(x):
 # 8x8 cells with 4x4 pooled local colors and horizontal/vertical gradients.
 p=x.astype(np.float32).reshape(len(x),8,8,8,8,3).transpose(0,1,3,2,4,5).reshape(-1,8,8,3)/255
 low=p.reshape(-1,4,2,4,2,3).mean((2,4)).reshape(len(p),48)
 gx=np.diff(p,axis=2);gy=np.diff(p,axis=1)
 grad=np.stack([gx.mean((1,2,3)),gy.mean((1,2,3)),np.abs(gx).mean((1,2,3)),np.abs(gy).mean((1,2,3)),p.std((1,2,3))],1)
 return np.concatenate([low,grad],1)
train_idx=np.flatnonzero(fit);p=patches(A[train_idx]).reshape(len(train_idx),64,-1)
sampled=np.concatenate([row[rng.choice(64,8,replace=False)] for row in p],0);del p
pca=PCA(n_components=24,whiten=True,random_state=83).fit(sampled)
P=pca.transform(sampled).astype(np.float32)
model=MiniBatchKMeans(n_clusters=64,batch_size=1024,random_state=83,n_init=3,max_iter=80).fit(P)
print('learned vocabulary',len(P),'inertia',float(model.inertia_),flush=True)
features=[]
for first in range(0,len(A),128):
 batch=A[first:first+128];v=pca.transform(patches(batch)).astype(np.float32)
 codes=model.predict(v).reshape(-1,8,8)
 for code in codes:
  # Whole image and four coarse quadrants; soft spatial distribution is
  # retained while no exact fixed object position is assumed by a class.
  hist=[np.bincount(code.ravel(),minlength=64)/64]
  hist.extend(np.bincount(code[y:y+4,x:x+4].ravel(),minlength=64)/16 for y in (0,4) for x in (0,4))
  features.append(np.sqrt(np.concatenate(hist)))
feat=np.asarray(features,np.float32);feat=quant(feat-feat[fit].mean(0)).astype(np.float32)
# Actual production angular prototype and fixed held qualification math for
# image-scope single-observation sources; full Android/native encoder not run.
def interval(k,n):
 if not n:return (0.,1.)
 z=1.6448536269514722;p=np.asarray(k)/n;denom=1+z*z/n;mid=(p+z*z/(2*n))/denom;half=z*np.sqrt(p*(1-p)/n+z*z/(4*n*n))/denom
 return np.maximum(0,mid-half),np.minimum(1,mid+half)
def rates(hits,y):
 return int(y.sum()),int((hits&y).sum()),int((~y).sum()),int((hits&~y).sum())
def lift(v):p,tp,u,fp=v;return tp/max(p,1)-fp/max(u,1)
def conservative(v):p,tp,u,fp=v;return float(interval(tp,p)[0]-interval(fp,u)[1])
def cutoff(scores,y):
 order=np.argsort(-scores,kind='stable');s=scores[order];yy=y[order];pp=np.cumsum(yy);uu=np.cumsum(~yy)
 end=np.r_[s[1:]!=s[:-1],True]&(s>0);indices=np.flatnonzero(end)
 if not len(indices):return None
 p=int(y.sum());u=len(y)-p;pc=pp[indices];uc=uu[indices];l=pc/p-uc/u
 co=interval(pc,p)[0]-interval(uc,u)[1];ok=(pc>=2)&(l>0)
 if not ok.any():return None
 candidates=np.flatnonzero(ok);best=max(candidates,key=lambda i:(co[i],l[i]));i=indices[best]
 previous=max(0,float(s[i+1])) if i+1<len(s) else 0.
 return previous+(float(s[i])-previous)/2,float(l[best]),float(co[best])
def direction_key(d):return np.round(d/np.max(np.abs(d))*127).astype(np.int8).tobytes()
def bank(X,concept):
 xx=X[fit];yy=labels[fit]==concept;pos=xx[yy];others=xx[~yy]
 # Same group centroid iteration: each independently positive whole-image
 # direction participates once only when angular support is positive.
 centers=pos.copy()
 for _ in range(8):
  selected=(centers@pos.T)>0;new=norm(selected.astype(np.float32)@pos)
  if np.all(np.sum(new*centers,1)>1-1e-8):centers=new;break
  centers=new
 candidates={}
 def evaluate(center):
  center=quant(center[None,:])[0].astype(np.float32);key=direction_key(center)
  if key in candidates:return candidates[key]
  scores=np.clip(xx@center,-1,1);out=cutoff(scores,yy)
  if out is None:return None
  threshold,l,c=out;hit=scores>=threshold;covered=np.flatnonzero(hit&yy)
  row=(center,threshold,l,c,key,covered)
  candidates[key]=row;return row
 for center in centers:
  old=evaluate(center)
  threshold=old[1] if old else 0
  matched=others[(others@center>=threshold)&(others@center>0)]
  if len(matched):
   control=norm(matched.mean(0)[None,:])[0];shared=float(center@control)
   if shared>0:
    for factor in (.5,1.):evaluate(center-factor*shared*control)
 if not candidates:return []
 ranked=sorted(candidates.values(),key=lambda z:(-z[3],-z[2],z[4]));covered=set();selected=[]
 for row in ranked:
  new=set(row[5])-covered
  if row[3]>0 and new: selected.append(row);covered.update(row[5])
  elif not selected:selected.append(row)
 # Qualification uses held geography only, no held cutoff/ranking or fit.
 qualified=[];n=len(selected);log=np.log(40.*max(n,1));vy=labels[val]==concept
 def adjusted(r):p,tp,u,fp=r;return lift(r)-np.sqrt(log/(2*p))-np.sqrt(log/(2*u))
 for row in selected:
  hv=X[val]@row[0]>=row[1];rr=rates(hv,vy)
  if row[3]>0 and adjusted(rr)>0:qualified.append(row)
 if len(qualified)>1:
  union=np.any(np.stack([X[val]@row[0]>=row[1] for row in qualified],1),1)
  if adjusted(rates(union,vy))<=0:qualified=qualified[:1]
 return qualified
def predict(X,banks,mask):
 return np.stack([np.any(np.stack([X[mask]@v[0]>=v[1] for v in banks[c]],1),1) if banks[c] else np.zeros(mask.sum(),bool) for c in known],1)
banks={}
for name,X in [('pixel',base),('learned',feat)]:
 banks[name]={}
 for c in known:
  banks[name][c]=bank(X,c);print('bank',name,c,len(banks[name][c]),flush=True)
def metrics(pred,truth):
 hit=(pred&truth);fp=(pred&~truth);fn=(~pred&truth)
 t=int(hit.sum());f=int(fp.sum());n=int(fn.sum());per={}
 for i,c in enumerate(known):
  n_,t_,u_,f_=rates(pred[:,i],truth[:,i]);per[c]={'TP':t_,'FP':f_,'FN':n_-t_,'precision':t_/max(t_+f_,1),'recall':t_/max(n_,1)}
 return {'TP':t,'FP':f,'FN':n,'precision':t/max(t+f,1),'recall':t/max(t+n,1),'unknownFalseAcceptance':int(np.sum(pred[~truth.any(1)].any(1))),'perConcept':per}
report={}
for role,mask in [('geographicQualification',val),('independentGeographicTest',test)]:
 truth=(labels[mask,None]==np.array(known)[None,:]);old=predict(base,banks['pixel'],mask);new=predict(feat,banks['learned'],mask);ext=old|new
 report[role]={'known':int(truth.any(1).sum()),'unknown':int((~truth.any(1)).sum()),'pixel':metrics(old,truth),'learned':metrics(new,truth),'extension':metrics(ext,truth),
 'newTP':int((new&~old&truth).sum()),'newFP':int((new&~old&~truth).sum()),'incumbentCorrectLost':int((old&truth&~ext).sum()),'conceptPrecisionLosses':sum(metrics(ext,truth)['perConcept'][k]['precision']+1e-12<metrics(old,truth)['perConcept'][k]['precision'] for k in known)}
report.update({'archiveSHA256':sha((r/'torchgeo.zip').read_bytes()),'splitSHA256':{k:sha((r/(k+'.txt')).read_bytes())for k in limits},'partitionDigest':sha(json.dumps(dict(zip(pins,roles.tolist())),sort_keys=True).encode()),'images':len(A),'crossRoleAliasesQuarantined':quarantine,'withinRoleAliasesCollapsed':collapsed,'nearComparisons':comparisons,'studyPatches':len(P),'dictionaryComponents':64,'pcaDimensions':24,'metadataInModel':False,'geographicSplitPinned':'1c11c73a87b40b0485d103231a97829991b8e22f','actualAcquiredE08Encoder':False,'known':known,'externalUnknownNeverFitOrQualified':unknown})
report['strictResearchAdmitted']=all(report[k]['newTP']>0 and report[k]['newFP']==0 and report[k]['incumbentCorrectLost']==0 for k in ['geographicQualification','independentGeographicTest'])
(outdir/'results.json').write_text(json.dumps(report,indent=2));print(json.dumps(report,indent=2),flush=True)
