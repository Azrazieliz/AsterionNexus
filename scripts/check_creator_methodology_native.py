#!/usr/bin/env python3
"""Optional first-detail E09 native acquisition/held-out numeric proof from
actual owner-provided compiled K02 controls and selection relationships.
No APK, phone, owner credentials or unsupported learned-competence claim.
Export is produced by NexusCreatorMethodologyIntelligenceTest using the exact
production course composer; the other seven roles are analytic exercises.
"""
from __future__ import annotations
import argparse, gzip, hashlib, json, math, os, shutil, struct, subprocess, sys, tempfile, time, uuid
from pathlib import Path
from check_neutral_writing_native import NativeLibrary,ROOT,FILES,sha,load,need

def canonical(v):return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(",",":"))
def run(export,library):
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
    with tempfile.TemporaryDirectory(prefix="nexus-real-k02-creator-") as name:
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
            subprocess.run([java,"-Xmx512m",f"-Djava.library.path={libs}","-cp",str(classes),"NeutralWritingAcquire",str(work),phase,str(steps//stride),str(maximum)],env=env,check=True)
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

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument("--export",required=True,type=Path);parser.add_argument("--native-library",default=os.environ.get("ASTERION_NATIVE_LIBRARY"))
    args=parser.parse_args();need(args.native_library,"Fresh exact native host library required");run(args.export.resolve(strict=True),args.native_library)
