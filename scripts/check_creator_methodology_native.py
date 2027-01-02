#!/usr/bin/env python3
"""Optional first-detail E09 native acquisition/held-out numeric proof from
actual owner-provided compiled K02 controls and selection relationships.
No APK, phone, owner credentials or unsupported learned-competence claim.
Export is produced by NexusCreatorMethodologyIntelligenceTest using the exact
production course composer; the other seven roles are analytic exercises.
"""
from __future__ import annotations
import argparse, contextlib, gzip, hashlib, json, math, os, shutil, struct, subprocess, sys, tempfile, time, uuid
from pathlib import Path
from check_neutral_writing_native import NativeLibrary,ROOT,FILES,sha,load,need

def canonical(v):return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(",",":"))
def typed_proposal(tree):
    """Independent exact typed tree readback. A missing/duplicated/wrong
    scalar or detached node cannot count as a complete source projection."""
    need(tree.get("root")==0 and isinstance(tree.get("nodes"),list),"Unexpected typed root")
    rows=tree["nodes"];seen=set()
    def decode(i):
        need(type(i) is int and 0<=i<len(rows) and i not in seen,"Invalid or repeated native child")
        n=rows[i];need(n.get("id")==i,"Native node identity changed");seen.add(i);kind=n["kind"]
        if kind=="object":
            entries=n["entries"];keys=[r["key"] for r in entries]
            need(all(isinstance(k,str) for k in keys) and len(keys)==len(set(keys)),"Duplicate native key")
            need(all(type(r["value"]) is int and r["value"]>i for r in entries),"Invalid forward child")
            return {r["key"]:decode(r["value"]) for r in entries}
        if kind=="array":
            need(all(type(j) is int and j>i for j in n["items"]),"Invalid array child")
            return [decode(j) for j in n["items"]]
        if kind=="null":return None
        value=n["value"]
        need({"integer":type(value) is int,"number":type(value) is float and math.isfinite(value),
              "string":type(value) is str,"boolean":type(value) is bool}.get(kind,False),"Native typed scalar changed")
        return value
    value=decode(0);need(len(seen)==len(rows) and value.get("derivative")==tree.get("derivative"),"Incomplete native tree")
    return value

def probe_output(provider,work,identities,registry,maximum,memory,section_role,probe_role):
    """Use the already acquired model, never replay the optimizer. Numeric
    held-out loss and actual decoded source correspondence remain separate.
    A read-only source projection is not independent invention."""
    lowered=load(work/"plan.json");pack=work/"chunks.bin";extent=pack.stat().st_size
    need(lowered["profile"]=="E09" and lowered["schema"]=="nexus.first-file-plan/1" and lowered["dependencies"]==[],"Wrong standalone Creator plan")
    with pack.open("rb") as stream:
        cursor=0
        for desc in lowered["chunks"]:
            count=desc["length"]
            need(desc["kind"]==6 and desc["offset"]==cursor and count>0,"Invalid native source descriptor")
            raw=hashlib.sha256();typed=hashlib.sha256();domain=b"chunk/v1/\x06\x00"
            typed.update(b"ASTERION\x00SHA256\x00"+struct.pack("<Q",len(domain))+domain+struct.pack("<Q",count))
            while count:
                block=stream.read(min(count,128<<10));need(block,"Incomplete lowered span")
                raw.update(block);typed.update(block);cursor+=len(block);count-=len(block)
            need(raw.hexdigest()==desc["expectedSha256"] and typed.hexdigest()==desc["expectedDigest"],"Lowered source digest changed")
        need(cursor==extent and not stream.read(1),"Wrong lowered source extent")
    key=work/"temporary-probe-ed25519";seed=os.urandom(32)
    with key.open("xb") as out:out.write(seed)
    key.chmod(0o600)
    private=bytes.fromhex("302e020100300506032b657004220420")+seed
    public=subprocess.check_output(["openssl","pkey","-inform","DER","-pubout","-outform","DER"],input=private)[-32:].hex()
    trust={lowered["namespace"]:[public]};storage=min(shutil.disk_usage(work).free,maximum)
    need(storage>extent and memory>0,"Actual host grant insufficient")
    budget={"work":storage*256,"read_bytes":storage*4,"output_bytes":min(storage,memory),"memory_bytes":memory,"depth":128,"branches":storage*256}
    package=work/"private-probe.asterion"
    fields={k:lowered[k] for k in ("chunks","records","exports","ownedRoots","evidenceRoots","dependencies","discovery")}
    receipt=provider.stage_candidate({**fields,"construct":True,"edit":True,"namespace":lowered["namespace"],"profile":"E09",
        "authorityEpoch":lowered["authorityEpoch"],"path":str(work/"unpublished-probe.asterion"),"stagingPath":str(package),
        "signingKeyFile":str(key),"trustedKeys":trust,"budget":budget,"maximumCandidateBytes":budget["output_bytes"],
        "sourcePack":{"path":str(pack),"bytes":extent}})
    need(receipt["nativeProfileValid"] and receipt["closureVerified"] and not receipt["published"],"Private signed E09 edition invalid")
    need(receipt["candidateSha256"]==sha(package.read_bytes()),"Private candidate changed")
    revision=receipt["revision"]
    # Retain exact private staging receipt even if the later production
    # invocation fails. The writer receipt is not acceptance authority.
    (work/"probe-staging-receipt.json").write_text(json.dumps(receipt,sort_keys=True))
    held=json.loads(identities["heldPair"]);context=held["context"]
    expected=typed_proposal(held["tree"])["data"]["methodology"]
    need(section_role is None or section_role==probe_role,"Requested held role differs from acquired section scope")
    role=probe_role
    task=context["task"];row=task["evidence"][0]
    observations=row["observations"]
    if section_role is None:
        selected=[(i,x) for i,x in enumerate(observations) if x["observedRole"]==role]
        need(len(selected)==1,"Held source role missing or ambiguous")
        i,observation=selected[0]
        # Same exact original projection as native partition_structured. The
        # role/address and actual original are input, never a target tree.
        row["observations"]=[observation]
        task["structuredConstructionScope"]={"observedRole":role,"originalObservationIndex":i,"originalObservationCount":len(observations),
            "completeOriginalRetainedForGrounding":True,"mode":"exact-read-only-section-projection","canonicalWrite":False}
    need(role in expected and not task["objective"]["constraints"]["canonicalWrite"] and not task["objective"]["constraints"]["ownerWrite"],"Held objective scope changed")
    request={"method":"nativeInvoke","operation":"creator/decode-full/K02","namespace":lowered["namespace"],"revision":revision,
        "inputs":{"captured_context":context},"seed":[0]*32}
    # No held typed target or model-generated labels enter production input.
    need(set(request["inputs"])=={"captured_context"},"Independent target leaked")
    report={"schema":"nexus.test-e09-held-production/1","modelRevision":registry["modelRevision"],"revision":revision,
        "candidateSha256":receipt["candidateSha256"],"source":identities["held"],"role":role,"inputSha256":sha(canonical(context).encode()),
        "independentHeldSource":True,"generalCompetenceQualified":False,"published":False,"complete":False,
        "exactTypedSourceFidelity":False,"seed":[0]*32,"resourceGrant":budget}
    with provider.open(package,trustedKeys=trust,compute=True,edit=False,revision=revision,preservedBaselineSha256=receipt["candidateSha256"],budget=budget) as reopened:
        need(reopened.request({"method":"derivativeValidate"})["state"]=="structurally-admissible","Private E09 did not reopen")
        started=time.monotonic()
        try:out=reopened.request(request)
        except Exception as failure:
            report["failure"]=str(failure)
        else:
            need(out["namespace"]==lowered["namespace"] and out["revision"]==revision,"Actual signed producer changed")
            result=out["result"];report["complete"]=result.get("complete") is True
            report["boundedSearch"]=result.get("bounded_search");report["decodePolicy"]=result.get("decode_policy")
            report["executionReceipt"]=out.get("receipt");report["outputSha256"]=sha(canonical(result).encode())
            values=result.get("values",[]);report["candidateCount"]=len(values)
            if report["complete"] and len(values)==1:
                try:
                    actual=typed_proposal(values[0]["value"])
                    report["exactTypedSourceFidelity"]=canonical(actual.get("data"))==canonical({"methodology":{role:expected[role]}}) and actual.get("derivative")=="K02" and all(actual.get(k)==v for k,v in {"assertions":[],"mechanisms":[],"objects":[],"relations":[],"uncertainty":[],"content":{},"discovery":{},"exports":{},"operations":{}}.items()) and len(actual)==11
                    report["typedProposalSha256"]=sha(canonical(actual).encode())
                except (KeyError,ValueError,TypeError,RuntimeError,RecursionError) as failure:report["readbackFailure"]=str(failure)
        report["seconds"]=time.monotonic()-started
    # Closure and exact identity independently reopen in a second session;
    # do not execute another expensive decode merely to repeat the receipt.
    with provider.open(package,trustedKeys=trust,compute=False,edit=False,revision=revision,preservedBaselineSha256=receipt["candidateSha256"],budget=budget) as reopened:
        caps=reopened.request({"method":"capabilities"});need(caps["revision"]==revision and caps["authority"]=="Authorized","Private signed edition reopening changed")
        need(reopened.request({"method":"derivativeValidate"})["state"]=="structurally-admissible","Private E09 second reopening failed")
    report["secondExactClosureReopened"]=True
    (work/"held-production.json").write_text(json.dumps(report,ensure_ascii=False,sort_keys=True))
    print(json.dumps(report,ensure_ascii=False,sort_keys=True),flush=True)

def run(export,library,probe_role=None,workspace=None,jvm_loader=None,jvm_library_path=None,jvm_binary=None):
    identities=load(export/"source-identities.json")
    request_raw=(export/"request.json").read_bytes();request=json.loads(request_raw)
    hold_raw=(export/"held-creator.json").read_bytes();hold=json.loads(hold_raw)
    need(request["profile"]==hold["profile"]=="E09" and request["schema"]=="asterion.initial-native-acquisition/2", "Wrong exact Creator source")
    need(request["authority"]["partition"]=="construction" and request["authority"]["learningAllowed"] is True and not request["authority"]["sealedTruth"],"Wrong acquisition scope")
    need(hold["authority"]["partition"]=="sealed" and not hold["authority"]["learningAllowed"] and hold["authority"]["sealedTruth"],"Holdout must remain sealed")
    need(set(request["authority"]["originals"]).isdisjoint(hold["authority"]["originals"]),"Original overlap")
    base=ROOT/"app/src/main/assets/nexus-owner-methodologies"
    roster={r["namespace"]:r for r in load(base/"manifest.json")["packages"]}
    section_role=identities["construction"].get("sectionRole")
    need(section_role==identities["held"].get("sectionRole") and (section_role is None or section_role in ("controls","selectionPolicy","integration")),
         "Independent study and evaluation scope must match")
    original_roots=[];section_targets=[]
    for key in ("construction","held"):
        receipt=identities[key];namespace=receipt["namespace"]
        need(receipt["schema"]=="nexus.test-owner-compiled-methodology-source/1" and not receipt["ownerSignedCarrierClaim"] and not receipt["ownerWrite"],"Test source must not manufacture owner authority")
        need((sha(("creator-methodology-holdout/1:"+namespace).encode())[0] in "0123")== (key=="held"),"Held family partition changed")
        row=roster[namespace];raw=gzip.decompress(b"".join((base/c["asset"]).read_bytes() for c in row["chunks"]))
        need(sha(raw)==receipt["compiledSha256"]==row["sha256"],"Exact original source changed")
        compiled=json.loads(raw);root=compiled["records"]["objects"][compiled["exports"]["asterion.profile"]["object"]]["payload"]["data"]["methodology"]
        fields={s:root[s] for s in ((section_role,) if section_role is not None else ("controls","selectionPolicy","integration"))}
        pair=json.loads(identities[key+"Pair"]);tree=pair["tree"]
        def decode(i):
            n=tree["nodes"][i];need(n["id"]==i,"Invalid typed source tree")
            if n["kind"]=="object":return {r["key"]:decode(r["value"]) for r in n["entries"]}
            if n["kind"]=="array":return [decode(j) for j in n["items"]]
            return None if n["kind"]=="null" else n["value"]
        need(canonical(decode(tree["root"])["data"]["methodology"])==canonical(fields),"Projection modified authored data or numeric types")
        task=pair["context"]["task"];evidence=task["evidence"][0]
        need(canonical({r["observedRole"]:r["value"] for r in evidence["observations"]})==canonical(fields),"Actual source context changed")
        source=receipt["sourceSemanticSha256"]
        original=receipt.get("originalSourceSemanticSha256",source)
        need(evidence["sourceRoot"]==evidence["root"]==evidence["sha256"]==original,"Original source pin changed")
        original_roots.append(original)
        if section_role is not None:
            section_targets.append(canonical(fields))
            need(isinstance(receipt.get("targetSemanticSha256"),str) and len(receipt["targetSemanticSha256"])==64,"Missing exact section target identity")
            scope=task["structuredConstructionScope"]
            need(receipt["independentOriginal"] is False and source==sha(("creator-methodology-section-pair/1:"+original+":"+section_role).encode()),"Invalid original-family section pin")
            need(scope=={"observedRole":section_role,"originalObservationIndex":("controls","selectionPolicy","integration").index(section_role),
              "originalObservationCount":3,"completeOriginalRetainedForGrounding":True,"mode":"exact-read-only-section-projection","canonicalWrite":False},"Invalid original observation address")
        # The single-pair signed native lesson contains the complete exact
        # captured context and answer, not the outer logical course key. Bind
        # both to the source export rather than requiring a fabricated duplicate
        # section hash inside the learned context. Its original root and exact
        # section address deterministically establish that key.
        actual_request=request if key=="construction" else hold["sourceRequest"]
        actual_lesson=json.loads(actual_request["proposal"]["architecture"]["source"]["ownedAssets"]["initialCreator"]["lessons"]["native-construction"])
        need(canonical(json.loads(actual_lesson["brief"]))==canonical(pair["context"]) and
             canonical(json.loads(actual_lesson["answer"]))==canonical(tree),"Signed native construction lesson changed exact source or target")
        if key=="held":need(source.encode() not in request_raw and original.encode() not in request_raw,"Held original family leaked into acquisition")
        else:need(original.encode() in request_raw,"Exact original source absent from acquired request")
    need(len(set(original_roots))==2,"Original methodology source overlap")
    if section_role is not None:need(len(set(section_targets))==2,"Identical exact section target cannot be independent semantic qualification")
    plan=request["proposal"]["acquisition"];maximum=request["authority"]["maximumStorageBytes"]
    steps,stride=plan["steps"],plan["checkpoint_every"]
    need(steps>0 and stride>0 and steps%stride==0 and len(request["samples"])==len(hold["samples"])==8,"Incomplete eight-role acquisition")
    provider=NativeLibrary(library)
    for suffix in ("stored0","genesis0","laboratoryEvaluate0"):
        need(hasattr(provider._lib,"Java_org_asterion_runtime_InitialAcquisition_"+suffix),"Missing host native acquisition/holdout symbol")
    if workspace is not None:
        workspace=workspace.absolute()
        need(not workspace.exists() and workspace.parent.resolve(strict=True)==workspace.parent and not workspace.is_relative_to(ROOT),"New isolated private study workspace required")
        workspace.mkdir(mode=0o700)
    with (tempfile.TemporaryDirectory(prefix="nexus-real-k02-creator-") if workspace is None else contextlib.nullcontext(str(workspace))) as name:
        job=request["job"];need(str(uuid.UUID(job))==job,"Invalid job identity")
        work=Path(name)/"nexus-creator-components"/job;(work/"spans").mkdir(parents=True)
        libs=Path(name)/"lib";libs.mkdir();(libs/"libasterion_store.so").symlink_to(provider.path)
        (work/"request.json").write_bytes(request_raw);(work/"held-creator.json").write_bytes(hold_raw)
        for row in request["samples"]:
            digest=row["sampleSha256"];need(len(digest)==64 and all(c in "0123456789abcdef" for c in digest),"Invalid sample digest")
            f=export/"spans"/f"sample-{digest}.json";raw=f.read_bytes()
            need(sha(raw)==digest and len(raw)==row["sampleBytes"],"Acquired actual sample changed")
            need(json.loads(raw)["evidence"]==row["evidence"] and json.loads(raw)["stage"]==row["stage"],"Sample authority changed")
            (work/"spans"/f.name).write_bytes(raw)
        javac,java=shutil.which("javac"),shutil.which("java");need(javac and java,"Host JDK required")
        # Optional genuine alternate distribution loader is invoked directly,
        # not through a shell: the test grant's LD_PRELOAD must be loaded by
        # that compatible runtime, not by an incompatible system shell first.
        java_command=[java]
        if any(v is not None for v in (jvm_loader,jvm_library_path,jvm_binary)):
            need(all(v is not None for v in (jvm_loader,jvm_library_path,jvm_binary)),"Exact isolated JVM loader, library path and binary required together")
            loader=jvm_loader.resolve(strict=True);binary=jvm_binary.resolve(strict=True)
            need(loader.is_file() and binary.is_file() and os.access(loader,os.X_OK) and os.access(binary,os.X_OK),"Invalid isolated JVM runtime")
            need(all(Path(v).is_absolute() and Path(v).is_dir() for v in jvm_library_path.split(os.pathsep)),"Expected explicit absolute isolated runtime library directories")
            java_command=[str(loader),"--library-path",jvm_library_path,str(binary)]
        classes=work/"classes";classes.mkdir();source=work/"NeutralWritingAcquire.java"
        source.write_bytes((ROOT/"scripts/neutral_writing_acquire.java.txt").read_bytes())
        subprocess.run([javac,"-d",str(classes),str(FILES/"native/android/src/org/asterion/runtime/InitialAcquisition.java"),str(source)],check=True)
        # Android automatically establishes a process admission. The host
        # does not: unconfigured compatibility JNI is limited to 128 MiB.
        # Configure the actual supported C ABI inside each new JVM process
        # with a conservative real host grant, leaving memory for the JVM
        # and other work. No admission check is removed or spoofed.
        cc=shutil.which("cc");need(cc,"Host C compiler required for supported native memory admission")
        preload=work/"host-grant.so"
        subprocess.run([cc,"-shared","-fPIC","-O2",str(ROOT/"scripts/neutral_acquisition_host_grant.c"),"-ldl","-o",str(preload)],check=True)
        pages=os.sysconf("SC_PHYS_PAGES");available=os.sysconf("SC_AVPHYS_PAGES");page=os.sysconf("SC_PAGE_SIZE")
        memory=min(pages*page//4,available*page//2)
        # In a constrained CI cgroup the host sysconf view can overstate
        # process headroom. Honor the smaller actual visible resource.
        for limit,current in (("/sys/fs/cgroup/memory.max","/sys/fs/cgroup/memory.current"),("/sys/fs/cgroup/memory/memory.limit_in_bytes","/sys/fs/cgroup/memory/memory.usage_in_bytes")):
            try:
                cap=Path(limit).read_text().strip();used=int(Path(current).read_text())
                if cap!="max":memory=min(memory,max(0,int(cap)-used)//2)
            except (OSError,ValueError):pass
        need(memory>=16<<20,"No actual host resource grant available")
        env=dict(os.environ,NEXUS_TEST_NATIVE_ELF=str(provider.path),NEXUS_TEST_NATIVE_MEMORY=str(memory),
            LD_PRELOAD=str(preload)+(":"+os.environ["LD_PRELOAD"] if os.environ.get("LD_PRELOAD") else ""))
        elapsed=[]
        for phase in ("first","resume"):
            started=time.monotonic()
            subprocess.run(java_command+["-Xmx512m",f"-Djava.library.path={libs}","-cp",str(classes),"NeutralWritingAcquire",str(work),phase,str(steps//stride),str(maximum)],env=env,check=True)
            elapsed.append(time.monotonic()-started)
        previous=None;total_work=0
        for index in range(1,steps//stride+1):
            raw=(work/f"progress-{index}.json").read_bytes();progress=json.loads(raw)
            need(progress["checkpoint"]["step"]==index*stride and progress["previousSha256"]==previous and progress["requestSha256"]==sha(request_raw),"Numerical resume changed source")
            need(progress["complete"]==(index==steps//stride) and progress["acquisitionPerformed"] and not progress["accepted"] and not progress["qualityVerified"],"Incorrect acquisition authority")
            previous=sha(raw);total_work+=progress["work"]
        registry=load(work/"registry.json");parameters=sum(math.prod(d["shape"]) for d in registry["manifest"]["parameters"].values())
        need(registry["checkpointSha256"]==previous and registry["productionSourceBound"] and progress["movedParameters"] and progress["gradientMovement"],"No real acquired source-bound parameter movement")
        comparison=load(work/"comparison.json")
        need(comparison["schema"]=="asterion.local-laboratory-comparison/1" and comparison["requestSha256"]==sha(request_raw) and comparison["checkpointSha256"]==previous and comparison["holdoutSha256"]==sha(hold_raw),"Wrong independent observation")
        need(not comparison["heldoutConsumedByOptimizer"] and not comparison["canonicalWrite"],"Sealed source authority leak")
        before,after=comparison["before"],comparison["after"]
        need(len(before)==len(after)==len(hold["samples"]) and all(math.isfinite(x) for x in before+after),"Incomplete actual heldout loss roster")
        roles=[r["stage"] for r in hold["samples"]]
        print(json.dumps({"scope":"actual owner-compiled K02 "+(section_role+" source section" if section_role else "control/selection source")+" plus seven analytic roles","androidJNIQualified":False,
            "generalCompetenceQualified":False,"modelRevision":registry["modelRevision"],"constructionSource":identities["construction"],"heldSource":identities["held"],
            "acquiredValues":parameters,"rawFloat32Bytes":parameters*4,"tensorCount":registry["parameterCount"],"numericalSteps":steps,"totalObservedWork":total_work,
            "hostProcessAdmissionBytes":memory,"hostAcquisitionAndComparisonSeconds":sum(elapsed),"sourceWorkspaceBytes":sum(p.stat().st_size for p in (work/"spans").iterdir() if p.is_file()),
            "roles":[{"stage":r,"before":a,"after":z,"improved":z<a} for r,a,z in zip(roles,before,after)],"loweredPlanProfile":load(work/"plan.json")["profile"]},sort_keys=True),flush=True)
        if probe_role is not None:probe_output(provider,work,identities,registry,maximum,memory,section_role,probe_role)

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument("--export",required=True,type=Path);parser.add_argument("--native-library",default=os.environ.get("ASTERION_NATIVE_LIBRARY"))
    parser.add_argument("--probe-output",choices=("controls","selectionPolicy","integration"),help="Optional actual held source decoder probe after the same acquired course, no new optimizer replay")
    parser.add_argument("--workspace",type=Path,help="New private local directory outside the repository; retain test-only keys and signed research checkpoint for exact recovery, never publish or upload")
    parser.add_argument("--jvm-loader",type=Path,help="Optional genuine compatible ELF loader for the private host JVM subprocess")
    parser.add_argument("--jvm-library-path",help="Absolute isolated runtime library directories for that genuine loader")
    parser.add_argument("--jvm-binary",type=Path,help="Exact actual JVM binary, not a shell wrapper")
    args=parser.parse_args();need(args.native_library,"Fresh exact native host library required");run(args.export.resolve(strict=True),args.native_library,args.probe_output,args.workspace,args.jvm_loader,args.jvm_library_path,args.jvm_binary)
