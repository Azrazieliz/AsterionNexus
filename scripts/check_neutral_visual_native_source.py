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

def run(path,expected_hash,source_revision,profiles,workspace,process_mib,operation_mib):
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

if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__);cli.add_argument('--native-library',required=True,type=Path);cli.add_argument('--expected-elf-sha256',required=True);cli.add_argument('--source-revision',required=True);cli.add_argument('--profile',action='append',choices=('E01','E02'))
    cli.add_argument('--workspace',required=True,type=Path);cli.add_argument('--process-memory-mib',type=int,default=768);cli.add_argument('--operation-memory-mib',type=int,default=256)
    args=cli.parse_args();need(0<args.operation_memory_mib<args.process_memory_mib,'Explicit actual operation/process envelopes required');run(args.native_library.resolve(strict=True),args.expected_elf_sha256,args.source_revision,args.profile or ('E01','E02'),args.workspace.resolve(strict=True),args.process_memory_mib,args.operation_memory_mib)
