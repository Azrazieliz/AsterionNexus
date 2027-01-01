#!/usr/bin/env python3
"""Offline host study on real human Quick, Draw! raster samples.

Input: local original .npy files (or byte-range prefixes with a complete
header and complete rows) for foot, hand, shoe and sock. Data attributed to
Google, Inc., CC BY 4.0: https://github.com/googlecreativelab/quickdraw-dataset
No downloads, training images or user content are committed by this study.

Two independent sketches are placed side by side; the learner sees only the
actual pixel-derived region descriptors and image-level class associations.
The held test knows the synthetic placement, not an independently annotated
anatomical mask. This is regional association for actual human sketches on a
controlled composition, not professional illustration or phone qualification.
"""
import argparse
import hashlib
import json
from pathlib import Path
import tempfile
import shutil
import importlib.util
import numpy as np
from scipy.spatial.distance import cdist
from PIL import Image

ROOT=Path(__file__).resolve().parents[1]
LABELS=("foot","hand","shoe","sock")
def sha(data): return hashlib.sha256(data).hexdigest()

def load_prefix(path):
    with path.open("rb") as f:
        version=np.lib.format.read_magic(f)
        shape,fortran,dtype=(np.lib.format.read_array_header_1_0 if version==(1,0) else np.lib.format.read_array_header_2_0)(f)
        assert not fortran and tuple(shape[1:])==(784,) and dtype==np.dtype("uint8")
        raw=f.read()
    count=min(shape[0],len(raw)//784)
    assert count>20
    return np.frombuffer(raw[:count*784],dtype=np.uint8).reshape(count,28,28)

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs",type=Path)
    parser.add_argument("--out",type=Path)
    parser.add_argument("--baseline",help="exact repository revision to compare on the identical frozen source groups")
    parser.add_argument("--skip-rows",type=int,default=0,help="exclude these first rows per class and any related near-feature group")
    parser.add_argument("--limit-rows",type=int,help="fixed subsequent count per class")
    args=parser.parse_args()
    out=(args.out or Path(tempfile.mkdtemp(prefix="nexus-sketch-study-"))).resolve()
    if out.is_relative_to(ROOT) or (out.exists() and any(out.iterdir())):parser.error("fresh external study directory required")
    out.mkdir(parents=True,exist_ok=True)
    if args.skip_rows<0 or (args.limit_rows is not None and args.limit_rows<1):parser.error("valid fixed source bounds required")
    pixels=[];labels=[];forbidden=[];manifests={}
    for i,label in enumerate(LABELS):
        f=args.inputs/(label+".npy");provided=load_prefix(f)
        stop=len(provided) if args.limit_rows is None else min(len(provided),args.skip_rows+args.limit_rows)
        x=provided[:stop]
        if len(x)<=args.skip_rows:parser.error(f"no later source rows for {label}")
        pixels.extend(x);labels.extend([i]*len(x));forbidden.extend([j<args.skip_rows for j in range(len(x))])
        manifests[label]={"provided_bytes":f.stat().st_size,"provided_sha256":sha(f.read_bytes()),"complete_rows":len(provided),
            "excluded_prior_rows":args.skip_rows,"candidate_later_rows":len(x)-args.skip_rows}
    # Fixed pixel resampling; no labels, metadata or evaluation performance
    # choose the feature basis. Group exact and near raster directions first.
    features=np.stack([np.asarray(Image.fromarray(x).resize((8,8),Image.Resampling.BOX),dtype=np.float64).ravel() for x in pixels])
    features-=features.mean(axis=1,keepdims=True)
    valid=np.linalg.norm(features,axis=1)>0
    normalized=features/np.maximum(np.linalg.norm(features,axis=1,keepdims=True),1e-12)
    parent=list(range(len(pixels)))
    def root(i):
        while parent[i]!=i:parent[i]=parent[parent[i]];i=parent[i]
        return i
    # All source pairs remain covered, including earlier forbidden rows.
    # Use bounded temporary distance pages rather than allocating and
    # retaining the full quadratic matrix beside the exact native learner.
    # The threshold and deterministic representative are unchanged.
    block=max(1,min(len(normalized),(8<<20)//(8*max(1,len(normalized)))))
    for first in range(0,len(normalized),block):
        page=1-cdist(normalized[first:first+block],normalized,"cosine")
        for local,j in zip(*np.where(page>=.99)):
            i=first+int(local);j=int(j)
            if j<=i:continue
            a,b=root(i),root(j)
            if a!=b:parent[max(a,b)]=min(a,b)
        del page
    groups={}
    for i in range(len(pixels)):
        if valid[i]:groups.setdefault(root(i),[]).append(i)
    choices=[];excluded=0;prior_group_excluded=0
    for members in groups.values():
        if any(forbidden[i] for i in members):prior_group_excluded+=sum(not forbidden[i] for i in members);continue
        if len({labels[i] for i in members})!=1:excluded+=len(members);continue
        choice=min(members,key=lambda i:sha(pixels[i].tobytes()))
        choices.append(choice)
    choices.sort(key=lambda i:sha(b"independent-sketch-pair-v1:"+pixels[i].tobytes()))
    pool=choices[:];pairs=[]
    while len(pool)>1:
        a=pool.pop(0)
        z=next((k for k,i in enumerate(pool) if labels[i]!=labels[a]),None)
        if z is None:break
        b=pool.pop(z)
        composite=np.concatenate([pixels[a],pixels[b]],axis=1)
        pair_digest=sha(composite.tobytes())
        pairs.append({"labels":[labels[a],labels[b]],"source":pair_digest,
            "components":[sha(pixels[a].tobytes()),sha(pixels[b].tobytes())],
            "features":np.concatenate([features[a],features[b]]).tolist()})
    assert len({c for p in pairs for c in p["components"]})==2*len(pairs)
    inp=out/"sketch-study-data.json"
    inp.write_text(json.dumps(pairs,separators=(",",":")),encoding="utf-8")
    spec=importlib.util.spec_from_file_location("digit_harness",ROOT/"scripts/study_nexus_e08_digits.py")
    mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod)
    native=mod.make_harness(out,args.baseline)
    shutil.copyfile(ROOT/"scripts/study_nexus_e08_sketches_fixture.rs",out/"src/digits_study.rs")
    info={"classes":manifests,"original_rows":len(pixels),"near_feature_groups":len(groups),"mixed_label_group_rows_excluded":excluded,"later_rows_excluded_by_prior_near_family":prior_group_excluded,
          "pairs":len(pairs),"data_sha256":sha(inp.read_bytes()),"artist_identity_available":False,
          "source":"Google Quick, Draw! CC BY 4.0; supplied bitmap prefixes, unique component custody","production":native}
    # Override the digit harness's descriptive feature metadata, not its
    # exact production source hashes.
    native["features"]="fixed 8x8 mean-centered local grayscale from two real independent 28x28 sketches"
    native["split"]="component groups unique across composites; SHA256 sketch-independent-test/1 modulus 5; remaining native e08-weak-held/1 modulus 4"
    (out/"study-manifest.json").write_text(json.dumps(info,indent=2),encoding="utf-8")
    print("STUDY",json.dumps(info),flush=True)
    if args.baseline:
        mod.run_test(out,"exact_human_sketch_baseline_and_discriminative_comparison",baseline=True)
        result=out/"sketch-study-comparison.json"
    else:
        mod.run_test(out,"actual_human_sketch_region_association")
        result=out/"sketch-study-result.json"
    print("RESULT_SHA256",sha(result.read_bytes()),"workspace",out,flush=True)

if __name__=="__main__":main()
