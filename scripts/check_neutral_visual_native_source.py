#!/usr/bin/env python3
"""Private host diagnostic of the actual source-only E01/E02 seed.

Uses a caller-supplied exact previously verified native library and disposable
host signer. Does not train the enormous graph, publish a candidate, read
owner files, infer device qualification or demonstrate creative competence.
Reports the real initial declared topology separately from learned state.
"""
from __future__ import annotations
import argparse
import ctypes
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'vendor/asterion-format'))
from asterion.native_host import NativeLibrary
from asterion.store import Fault

def need(ok,reason):
    if not ok: raise RuntimeError(reason)

def sha(path):
    with path.open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()

def actual_headroom():
    page=os.sysconf('SC_PAGE_SIZE');total=os.sysconf('SC_PHYS_PAGES')*page;available=os.sysconf('SC_AVPHYS_PAGES')*page
    # Linux MemAvailable includes safely reclaimable clean cache; no swap
    # or unverified promised RAM is counted. Leave most headroom for other
    # actual concurrent source diagnostics.
    try:
        observed=next(int(line.split()[1])*1024 for line in Path('/proc/meminfo').read_text().splitlines() if line.startswith('MemAvailable:'))
        available=max(available,min(total,observed))
    except (OSError,ValueError,StopIteration):pass
    memory=min(total//4,available//3)
    for cap,current in (('/sys/fs/cgroup/memory.max','/sys/fs/cgroup/memory.current'),('/sys/fs/cgroup/memory/memory.limit_in_bytes','/sys/fs/cgroup/memory/memory.usage_in_bytes')):
        try:
            limit=Path(cap).read_text().strip();used=int(Path(current).read_text())
            if limit!='max':memory=min(memory,max(0,int(limit)-used)//4)
        except (OSError,ValueError):pass
    return memory

def parameter_tables(node):
    if isinstance(node,dict):
        table=node.get('parameters')
        if isinstance(table,dict) and table and all(isinstance(d,dict) and isinstance(d.get('shape'),list) and 'dtype' in d for d in table.values()):
            yield table
        else:
            for value in node.values():yield from parameter_tables(value)
    elif isinstance(node,list):
        for value in node:yield from parameter_tables(value)

def source_gate(provider, package, trust, budget, revision):
    """The actual Create consumer must reject an untrained source rather
    than producing a misleading random or procedural successful artwork."""
    modes={}
    with provider.open(package,trustedKeys=trust,compute=True,edit=False,budget=budget) as session:
        for mode in ("inspect","layout"):
            q={"method":"nativeCanvas","expected":revision,"artworkStudio":True,"mode":mode,
               "maximumWireBytes":4<<20,"artworkTarget":[128,128]} if mode=="inspect" else {
                   "method":"nativeCanvas","expected":revision,"artworkStudio":True,"mode":mode,
                   "maximumWireBytes":4<<20,"width":128,"height":128,"x":0,"y":0,"seed":"0"*64,
                   "artworkCompositor":"coverage-native/2",
                   "artworkPhase":"foundation","instruction":"An original neutral still life.","knowledge":[]}
            try:
                session.request(q)
            except Fault as exc:
                need(exc.code=="E_UNAVAILABLE" and "missing acquired regional flow" in str(exc),
                     f"Unexpected native source gate: {mode}: {exc}")
                modes[mode]={"code":exc.code,"reason":str(exc)}
            else:
                raise RuntimeError("Untrained image seed returned a successful native artwork operation")
    return modes

def native_preparation(provider,package,trust,budget,revision,operation,source,source_path,profile,source_extent,prepared_output=None):
    """Exercise the actual signed original teacher (not a learned producer)
    with independent licensed original bytes. Compare native detail pixels
    to the independent source decoder; do not train on held evidence."""
    from PIL import Image,ImageOps
    raw=source_path.read_bytes()
    need(hashlib.sha256(raw).hexdigest()==source["sha256"],"Exact public source digest changed")
    with Image.open(source_path) as image:
        decoded=ImageOps.exif_transpose(image).convert("RGBA")
    with provider.open(package,trustedKeys=trust,compute=True,edit=False,budget=budget) as session:
        imported=session.request({"method":"nativeImport","path":str(source_path),"mime":"image/png",
              "filename":source["file"],"purpose":"Independent public source-only teacher qualification",
              "expectedSha256":source["sha256"],"expectedBytes":len(raw),"maximumBytes":len(raw)})
        need(imported["state"]=="observed_input" and imported["receiverUnchanged"] is True and imported["sha256"]==source["sha256"],"Native original changed")
        handle={k:imported[k] for k in ("namespace","revision","object","lease","lease_epoch","generation","selector")}
        results=[]
        try:
            for scale in ("detail","overview"):
                started=time.monotonic()
                # Codec/media stage of the exact signed teacher. This arm
                # intentionally does not request the optional texture target,
                # optimize any model or imply a learned renderer exists.
                selection={"artworkScale":scale,"artworkVisitSeed":0,"window":0,"artworkTextureRequired":False}
                reply=session.request({"method":"nativeInvoke","operation":operation,"revision":revision,
                                       "inputs":{"resource":handle,"selection":selection,"revision":revision}})
                actual=reply["result"];fields=actual["fields"]
                need(actual["canonicalWrite"] is False and actual["empiricalTruthNotInvented"] is True and
                     actual["sourceRevision"]==revision and actual["source"]["resource"]==handle and reply.get("receipt") is not None,
                     "Actual signed native teacher source/authority mismatch")
                c,h,w=map(int,source_extent);need(c==4,"Unexpected source channels")
                need(fields["originalShape"]==[1,4,decoded.height,decoded.width],"Original orientation/dimension mismatch")
                _,vy,vx=fields["windowValidExtent"];_,sy,sx=fields["windowStart"]
                need(0<vx<=w and 0<vy<=h and fields["media"]["shape"]==[1,4,h,w],"Native teacher valid extent mismatch")
                values=fields["media"]["values"];area=w*h
                need(len(values)==4*area and all(math.isfinite(v) and -1<=v<=1 for v in values),"Invalid prepared pixel extent")
                mask=fields["valid"]["values"]
                need(len(mask) in (area,4*area) and all(v in (0,1) for v in mask),"Invalid teacher validity mask")
                need(sum(mask)==vx*vy*(len(mask)//area),"Prepared padded sample became valid evidence")
                for channel in range(len(mask)//area):
                    for y in range(h):
                        row=mask[channel*area+y*w:channel*area+(y+1)*w]
                        need(sum(row)==(vx if y<vy else 0) and all(v==1 for v in row[:vx] if y<vy),
                             "Teacher mask does not cover exactly its valid aperture")
                out=bytearray(vx*vy*4)
                for y in range(vy):
                    for x in range(vx):
                        for k in range(4):out[(y*vx+x)*4+k]=max(0,min(255,math.floor((values[k*area+y*w+x]+1)*127.5+.5)))
                metric={"scope":"actual-native-source-teacher-not-learned-creation","profile":profile,
                        "sourceSha256":source["sha256"],"author":source["authority"],"sourcePage":source["page"],"license":source["license"],
                        "scale":scale,"sourceExtent":fields["originalShape"],"validExtent":fields["windowValidExtent"],
                        "windowStart":fields["windowStart"],"preparedRgbaSha256":hashlib.sha256(out).hexdigest(),
                        "validMaskSamples":int(sum(mask)),"hostSeconds":time.monotonic()-started,"professionalCompetenceEstablished":False}
                if scale=="detail":
                    need(sx+vx<=decoded.width and sy+vy<=decoded.height,"Native crop outside original")
                    ref=decoded.crop((sx,sy,sx+vx,sy+vy)).tobytes()
                    alpha=max(abs(ref[i+3]-out[i+3]) for i in range(0,len(ref),4))
                    visible=sum(ref[i+3]>0 for i in range(0,len(ref),4))
                    error=sum(abs(ref[i+k]-out[i+k])*ref[i+3]/255 for i in range(0,len(ref),4) for k in range(3))
                    metric.update(exactIndependentAlphaMaximumCodeError=alpha,visiblePixels=visible,
                                  alphaWeightedRgbAbsoluteError=error,alphaWeightedRgbMeanCodeError=error/max(1,visible*3))
                    need(alpha<=1 and error/max(1,visible*3)<=1,"Actual native original detail did not preserve source pixels")
                else:
                    need((sx,sy)==(0,0),"Whole original overview did not begin at original origin")
                    need(abs(vx/vy-decoded.width/decoded.height)<=max(1/vy, vx/(vy*vy))+1e-8,
                         "Native whole-original overview did not preserve aspect")
                if prepared_output is not None:
                    prepared_output.mkdir(parents=True,exist_ok=True)
                    path=prepared_output/(profile+"-"+scale+".rgba")
                    # Disposable caller-designated local diagnostic path,
                    # never overwrite an existing retained original.
                    with path.open("xb") as f:f.write(out)
                    metric["localPreparedDerivative"]=path.name
                print(json.dumps(metric,sort_keys=True),flush=True);results.append(metric)
                del values,mask,fields,reply,actual,out
        finally:
            released=session.request({"method":"nativeReleaseInput","namespace":handle["namespace"],"revision":handle["revision"]})
            need(released["released"] is True,"Temporary local original not released")
        return results

def run(path,expected_hash,source_revision,profiles,workspace,process_mib,operation_mib,probe_render=False,public_visual_root=None,prepared_output=None):
    need(sha(path)==expected_hash,'Native library SHA differs from exact requested artifact')
    memory=min(actual_headroom(),process_mib*(1<<20))
    need(memory>=(256<<20)+4096,'Actual shared host headroom cannot admit even the source-only seed safely')
    # Real operation cap is never expanded beyond the independently observed
    # host process envelope. Reserve the remaining admitted workspace for
    # host wire/handle overhead, not a second model or numerical optimizer.
    grant=min(operation_mib*(1<<20),memory-4096)
    need(grant>=256<<20,'Actual public source-only operation budget unavailable')
    provider=NativeLibrary(path)
    configure=provider._lib.ast_configure_process_memory;configure.argtypes=[ctypes.c_uint64];configure.restype=ctypes.c_int
    need(configure(memory)==0,'Actual host admission rejected the source-only memory budget')
    print(json.dumps({'actualHostHeadroomBytes':actual_headroom(),'processGrantBytes':memory,'operationGrantBytes':grant}),flush=True)
    with tempfile.TemporaryDirectory(prefix='nexus-public-visual-seed-',dir=workspace) as name:
        base=Path(name);need(shutil.disk_usage(base).free>=128<<20,'Insufficient temporary storage for private source descriptor')
        key=base/'temporary-signer';seed=os.urandom(32);key.write_bytes(seed);key.chmod(0o600)
        private=bytes.fromhex('302e020100300506032b657004220420')+seed
        public=subprocess.check_output(['openssl','pkey','-inform','DER','-pubout','-outform','DER'],input=private)[-32:].hex()
        for profile in profiles:
            namespace=str(uuid.uuid4());trust={namespace:[public]};store=1<<30
            budget={'work':store*256,'read_bytes':store*4,'output_bytes':64<<20,'memory_bytes':grant,'depth':128,'branches':store*256}
            output=base/(profile+'-learning-source.asterion');started=time.monotonic()
            receipt=provider.stage_candidate({'construct':True,'edit':True,'namespace':namespace,'profile':profile,'standaloneImageTrainingSeed':True,
                'authorityEpoch':1,'maximumCandidateBytes':64<<20,'budget':budget,'trustedKeys':trust,'signingKeyFile':str(key),
                'path':str(base/(profile+'-unused.asterion')),'stagingPath':str(output)})
            need(receipt['nativeProfileValid'] and receipt['closureVerified'] and not receipt['published'] and not receipt['empiricalReleaseVerified'],'Source seed was falsely published or qualified')
            with provider.open(output,trustedKeys=trust,compute=False,edit=False,budget=budget) as session:
                caps=session.request({'method':'capabilities'});revision=caps['revision'];need(caps['profile']==profile and caps['namespace']==namespace and caps['authority']=='Authorized' and revision==receipt['revision'],'Signed source identity changed')
                closure=session.request({'method':'verifyClosure','semanticTables':True});need(closure['complete'] and closure['report']['physicalBytes']==output.stat().st_size,'Private source closure changed')
                def query(operation,**fields):return session.request({'method':'nativeQuery','operation':operation,'namespace':namespace,'revision':revision,**fields})
                def payload(kind,object_id):
                    rows=query('get',kind=kind,id=object_id,limit=1)['records'];need(len(rows)==1 and rows[0]['id']==object_id,'Missing exact native source operation');return rows[0]['payload']
                exports=query('manifestMetadata',manifestChunk=closure['report']['signedManifestChunk'])['exports']
                data=payload('objects',exports['asterion.profile']['object'])['data']
                marker=data['standaloneImageSeed'];need(data['ownedModelState']=='untrained-source' and marker['profile']==profile and marker.get('tier','historic')=='historic','Source-only image profile unexpectedly changed')
                architecture_op=data['architectureProviderOperations'][profile][0];desc=data['artworkCorpusTrainingProfiles'][architecture_op]
                mechanism=payload('mechanisms',exports[architecture_op]['object']);program=payload('objects',mechanism['program'])
                tables=list(parameter_tables(program));need(len(tables)==1,'Signed architecture is missing the exact declared parameter table')
                table=tables[0];parameters=sum(math.prod(d['shape']) for d in table.values());need(parameters>0,'Missing declared numerical topology')
                result={'scope':'actual private historic source-only seed; no learned state','sourceRevision':source_revision,'nativeLibrarySha256':expected_hash,
                    'profile':profile,'namespace':namespace,'revision':revision,'signedBytes':output.stat().st_size,'signedSha256':sha(output),
                    'declaredTensors':len(table),'declaredScalars':parameters,'nominalFloat32Bytes':parameters*4,'learnedScalarsEstablished':0,
                    'signedSourceExtent':desc['sourceExtent'],'sourceOperations':sorted(exports),'learningRequired':True,'professionalCompetenceEstablished':False,
                    'androidQualified':False,'hostSourceConstructionSeconds':time.monotonic()-started}
                print(json.dumps(result,sort_keys=True),flush=True)
                preparation=desc["preparations"]["artwork-texture"]
                source_extent=desc["sourceExtent"]
            if probe_render:
                gate=source_gate(provider,output,trust,budget,revision)
                need(sha(output)==result["signedSha256"],"Read-only native gate changed signed source bytes")
                print(json.dumps({"profile":profile,"nativeCreateSourceGate":gate,"signedSha256Unchanged":True,
                                  "sourceRevision":source_revision,"nativeLibrarySha256":expected_hash}),flush=True)
            if public_visual_root is not None:
                from study_nexus_artwork_coherence import SOURCES
                source=next(r for r in SOURCES if r["file"]==("cells.png" if profile=="E01" else "glove.png"))
                native_preparation(provider,output,trust,budget,revision,preparation,source,public_visual_root/source["file"],profile,source_extent,prepared_output)
                need(sha(output)==result["signedSha256"],"Read-only native teacher changed signed source bytes")

if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__);cli.add_argument('--native-library',required=True,type=Path);cli.add_argument('--expected-elf-sha256',required=True);cli.add_argument('--source-revision',required=True);cli.add_argument('--profile',action='append',choices=('E01','E02'))
    cli.add_argument('--workspace',required=True,type=Path);cli.add_argument('--process-memory-mib',type=int,default=768);cli.add_argument('--operation-memory-mib',type=int,default=256)
    cli.add_argument('--probe-render',action='store_true',help='Exercise actual nativeCanvas gate on the signed untrained source')
    cli.add_argument('--public-visual-root',type=Path,help='Exact independently licensed CC0 originals, for actual signed teacher preparation')
    cli.add_argument('--prepared-output',type=Path,help='Optional fresh disposable local output directory for derived public RGBA studies')
    args=cli.parse_args();need(0<args.operation_memory_mib<args.process_memory_mib,'Explicit actual operation/process envelopes required')
    need(args.prepared_output is None or args.public_visual_root is not None,'Prepared output requires verified public originals')
    run(args.native_library.resolve(strict=True),args.expected_elf_sha256,args.source_revision,args.profile or ('E01','E02'),args.workspace.resolve(strict=True),args.process_memory_mib,args.operation_memory_mib,args.probe_render,args.public_visual_root,args.prepared_output)
