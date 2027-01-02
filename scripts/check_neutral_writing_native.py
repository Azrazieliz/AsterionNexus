#!/usr/bin/env python3
"""Exercise the actual production-composed neutral E07 source on the exact
freshly compiled host library. Requires explicit JUnit-exported source-only
test artifact. No APK, personal originals, device, model substitution or
standing credentials. Poor held-out predictions are reported, not laundered
into competence or a hidden success threshold.
"""
from __future__ import annotations
import argparse, hashlib, json, math, os, shutil, struct, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FILES = ROOT / "vendor/asterion-format"
sys.path.insert(0, str(FILES))
from asterion.native_host import NativeLibrary

def sha(raw): return hashlib.sha256(raw).hexdigest()
def load(path): return json.loads(path.read_bytes())
def need(condition, reason):
    if not condition: raise RuntimeError(reason)

def contrast_cases(source):
    return [{"family":r["family"]+"/"+c["label"],"input":{"brief":r["literal"],"argument":r["argument"],"statement":c["statement"]},"expected":c["label"]}
            for r in source["heldOut"] for c in r["contrasts"]]

def run(export, library, contrast=False, compare_contrast_holdout=False, retain_research=None):
    assets = ROOT / "app/src/main/assets/asterion"
    source_bytes = (assets / ("writing-neutral-contrast-v2.json" if contrast else "writing-neutral-originals-v1.json")).read_bytes()
    source = json.loads(source_bytes)
    exported_request = (export / "request.json").read_bytes()
    request = json.loads(exported_request)
    held = load(export / "held.json")
    plan = request["proposal"]["acquisition"]
    architecture = request["proposal"]["architecture"]
    originals = request["authority"]["originals"]
    maximum = request["authority"]["maximumStorageBytes"]
    need(request["schema"]=="asterion.initial-native-acquisition/2" and request["profile"]=="E07", "Wrong native course")
    need(request["authority"]["partition"]=="construction" and request["authority"]["learningAllowed"] is True and request["authority"]["sealedTruth"] is False, "Unexpected training scope")
    # Verify the exact production composer source and role bytes independently.
    widths = (2,3,3,3)
    if contrast:
        labels=["entailed","contradicted","unknown"]
        rows=[]
        for round_index in range(3):
            for index,row in enumerate(source["construction"]):
                label=labels[(round_index+index)%3]
                claims={c["label"]:c["statement"] for c in row["contrasts"]}
                need(set(claims)==set(labels) and len(set(claims.values()))==3,"Contrasts must be distinct claims under one premise")
                fields=list(row["aligned"]);fields[6]=claims[label];fields[7]=label;rows.append(fields)
    else:
        rows=[row["aligned"] for row in source["construction"]]
    documents = []
    offset = 0
    for width in widths:
        documents.append("\n".join(line for row in rows for line in row[offset:offset+width]))
        offset += width
    need(originals==[sha(text.encode()) for text in documents], "Source role identity changed")
    owned = architecture["source"]["ownedAssets"]["initialWriting"]
    need([owned["studies"][role] for role in ("language","narrative","continuity","revision")]==documents, "Source literals changed")
    need(held["sourceCourse"]==sha(source_bytes), "Held source identity changed")
    expected = contrast_cases(source) if contrast else [{"family":r["family"],"input":{"brief":r["literal"],"argument":r["argument"],"statement":r["statement"]},"expected":r["label"]} for r in source["heldOut"]]
    need(held["cases"]==expected and all(r["input"]["brief"].encode() not in exported_request for r in expected), "Heldout contamination or changed test")
    evaluation_source=held["sourceCourse"]
    if compare_contrast_holdout and not contrast:
        held_bytes=(assets/"writing-neutral-contrast-v2.json").read_bytes();evaluation_source=sha(held_bytes)
        fresh=json.loads(held_bytes);expected=contrast_cases(fresh)
        need(not ({r["author"] for r in source["construction"]}&{r["author"] for r in fresh["heldOut"]}),"Historical baseline comparison author contamination")
        need(all(c["input"]["brief"].encode() not in exported_request and c["input"]["statement"].encode() not in exported_request for c in expected),"Fresh held source leaked to historical baseline")
    need(len(request["samples"])==7*len(rows), "Incomplete role roster")
    steps, stride = plan["steps"],plan["checkpoint_every"]
    need(stride>0 and steps>0 and steps%stride==0, "Invalid native schedule")
    slices = steps//stride
    provider = NativeLibrary(library)
    for suffix in ("stored0", "genesis0"):
        symbol = f"Java_org_asterion_runtime_InitialAcquisition_{suffix}"
        need(hasattr(provider._lib,symbol),f"Exact host library does not expose {symbol}; no Android qualification inferred")
    with tempfile.TemporaryDirectory(prefix="nexus-neutral-writer-") as name:
        job = request["job"]
        import uuid
        need(str(uuid.UUID(job))==job,"Invalid private acquisition job identity")
        work = Path(name)/"nexus-creator-components"/job
        (work/"spans").mkdir(parents=True)
        # The production private journal requires this exact parent roster.
        # Pin JVM library resolution to the very ELF already opened above.
        libs=Path(name)/"lib";libs.mkdir()
        (libs/"libasterion_store.so").symlink_to(provider.path)
        (work/"request.json").write_bytes(exported_request)
        for record in request["samples"]:
            digest=record["sampleSha256"]
            need(len(digest)==64 and all(c in "0123456789abcdef" for c in digest),"Invalid sample digest")
            f=export/"spans"/f"sample-{digest}.json"
            literal=f.read_bytes()
            need(len(literal)==record["sampleBytes"] and sha(literal)==digest,"Sample bytes changed")
            row=json.loads(literal)
            need(row["stage"]==record["stage"] and row["evidence"]==record["evidence"],"Sample scope changed")
            (work/"spans"/f.name).write_bytes(literal)
        javac, java = shutil.which("javac"),shutil.which("java")
        need(javac and java,"Host JDK with javac required")
        classes=work/"classes";classes.mkdir()
        harness=work/"NeutralWritingAcquire.java"
        harness.write_bytes((ROOT/"scripts/neutral_writing_acquire.java.txt").read_bytes())
        subprocess.run([javac,"-d",str(classes),str(FILES/"native/android/src/org/asterion/runtime/InitialAcquisition.java"),str(harness)],check=True)
        for phase in ("first","resume"):
            subprocess.run([java,"-Xmx2g",f"-Djava.library.path={libs}","-cp",str(classes),"NeutralWritingAcquire",str(work),phase,str(slices),str(maximum)],check=True)
            print("Actual host JNI",phase,"complete",flush=True)
        previous=None;progress_observations=[]
        for index in range(1,slices+1):
            raw=(work/f"progress-{index}.json").read_bytes();row=json.loads(raw)
            need(row["profile"]=="E07" and row["requestSha256"]==sha(exported_request) and row["checkpoint"]["step"]==index*stride, "Native progress identity changed")
            need(row["complete"]==(index==slices) and row["previousSha256"]==previous,"Retained native cursor discontinuity")
            need(row["acquisitionPerformed"] and not row["qualityVerified"] and not row["accepted"],"Unexpected learning authority")
            previous=sha(raw)
            observed={"step":row["checkpoint"]["step"],"progressSha256":previous,"lastStage":row["last"]["stage"],
                "lastLoss":row["last"]["loss"],"lastGradientNorm":row["last"]["gradientNorm"],
                "work":row["work"],"bytesRead":row["bytesRead"],"bytesWritten":row["bytesWritten"],"peakBytes":row["peakBytes"]}
            need(all(isinstance(observed[k],int) and observed[k]>=0 for k in ("work","bytesRead","bytesWritten","peakBytes")) and
                all(math.isfinite(observed[k]) for k in ("lastLoss","lastGradientNorm")),"Incomplete numerical progress accounting")
            progress_observations.append(observed)
        registry=load(work/"registry.json")
        need(registry["productionSourceBound"] and registry["step"]==steps and registry["checkpointSha256"]==previous and row["gradientMovement"] and row["movedParameters"],"No complete acquired registry")
        catalog=registry["manifest"]["parameters"]
        parameters=sum(math.prod(desc["shape"]) for desc in catalog.values())
        need(len(catalog)==registry["parameterCount"] and parameters>0,"No actual acquired parameter descriptors")
        print("Actual signed acquired E07",registry["modelRevision"],"tensors",len(catalog),"values",parameters,flush=True)
        lowered=load(work/"plan.json")
        need(lowered["profile"]=="E07" and lowered["schema"]=="nexus.first-file-plan/1" and lowered["dependencies"]==[],"Lowered wrong independent specialist")
        pack=work/"chunks.bin";extent=pack.stat().st_size
        with pack.open("rb") as stream:
            cursor=0
            for desc in lowered["chunks"]:
                need(desc["kind"]==6 and desc["offset"]==cursor and desc["length"]>0,"Invalid native source descriptor")
                remaining=desc["length"];raw_sha=hashlib.sha256();typed=hashlib.sha256()
                domain=b"chunk/v1/\x06\x00"
                typed.update(b"ASTERION\x00SHA256\x00"+struct.pack("<Q",len(domain))+domain+struct.pack("<Q",remaining))
                while remaining:
                    block=stream.read(min(remaining,128<<10));need(block,"Incomplete source stream")
                    raw_sha.update(block);typed.update(block);remaining-=len(block);cursor+=len(block)
                need(raw_sha.hexdigest()==desc["expectedSha256"] and typed.hexdigest()==desc["expectedDigest"],"Lowered source digest changed")
            need(cursor==extent and not stream.read(1),"Unexpected source extent")
        # Private, independently signed package staging. Never publish or
        # produce an owner-approved release from this test-only credential.
        key=work/"temporary-test-ed25519";seed=os.urandom(32);key.write_bytes(seed);key.chmod(0o600)
        private=bytes.fromhex("302e020100300506032b657004220420")+seed
        public=subprocess.check_output(["openssl","pkey","-inform","DER","-pubout","-outform","DER"],input=private)[-32:].hex()
        trust={lowered["namespace"]:[public]}
        storage=min(shutil.disk_usage(work).free,maximum)
        memory=min(os.sysconf("SC_PHYS_PAGES")*os.sysconf("SC_PAGE_SIZE")//4,os.sysconf("SC_AVPHYS_PAGES")*os.sysconf("SC_PAGE_SIZE"))
        need(storage>extent and memory>0,"Host resources unavailable")
        budget={"work":storage*256,"read_bytes":storage*4,"output_bytes":min(storage,memory),"memory_bytes":memory,"depth":128,"branches":storage*256}
        package=work/"neutral.asterion"
        fields={key:lowered[key] for key in ("chunks","records","exports","ownedRoots","evidenceRoots","dependencies","discovery")}
        receipt=provider.stage_candidate({**fields,"construct":True,"edit":True,"namespace":lowered["namespace"],"profile":"E07",
            "authorityEpoch":lowered["authorityEpoch"],"path":str(work/"unpublished.asterion"),"stagingPath":str(package),
            "signingKeyFile":str(key),"trustedKeys":trust,"budget":budget,"maximumCandidateBytes":budget["output_bytes"],
            "sourcePack":{"path":str(pack),"bytes":extent}})
        need(receipt["nativeProfileValid"] and receipt["closureVerified"] and not receipt["published"],"Private signed edition invalid")
        need(receipt["candidateSha256"]==sha(package.read_bytes()),"Package bytes changed")
        revision=receipt["revision"]
        outcomes=[]
        stable_seed=[0]*32
        def digest_pin(value):
            return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value) and value!="0"*64
        def stable(row):
            # IEEE representations preserve even a signed-zero regression.
            return (row["family"],row["expected"],row["actual"],row["predictionDigest"],
                tuple(struct.pack("<d",value) for value in row["logits"]))
        for attempt in range(2):
            rows=[]
            with provider.open(package,trustedKeys=trust,compute=True,budget=budget) as reopened:
                need(reopened.request({"method":"derivativeValidate"})["state"]=="structurally-admissible","Signed edition did not reopen")
                for case in expected:
                    out=reopened.request({"method":"nativeRoutedEntailment","expected":revision,"case":case["input"],"seed":stable_seed})
                    need(out["revision"]==revision and out["seed"]==stable_seed and out["label"] in ("entailed","contradicted","unknown","ambiguous") and
                         len(out["logits"])==3 and all(math.isfinite(x) for x in out["logits"]) and
                         digest_pin(out["predictionDigest"]) and digest_pin(out["outputDigest"]),"Incomplete actual prediction")
                    row={"family":case["family"],"expected":case["expected"],"actual":out["label"],"logits":out["logits"],
                        "predictionDigest":out["predictionDigest"],"outputDigest":out["outputDigest"]}
                    rows.append(row)
                    print(json.dumps({"reopen":attempt,"signedRevision":revision,"modelRevision":registry["modelRevision"],
                        "sourceCourse":held["sourceCourse"],"evaluationSource":evaluation_source,"caseSha256":sha(json.dumps(case["input"],sort_keys=True).encode()),
                        "seed":stable_seed,"observation":row},sort_keys=True),flush=True)
            if attempt==0:outcomes=rows
            else:
                need([stable(row) for row in outcomes]==[stable(row) for row in rows],"Reopening changed actual independent predictions or their exact source binding")
                print(json.dumps({"reopeningPredictionIdentical":True,"fullOperationalReceiptIdentical":
                    [a["outputDigest"]==z["outputDigest"] for a,z in zip(outcomes,rows)]}),flush=True)
        correctness=sum(row["expected"]==row["actual"] for row in outcomes)
        ambiguous=sum(row["actual"]=="ambiguous" for row in outcomes)
        class_order=("entailed","contradicted","unknown")
        confusion={label:{actual:sum(row["expected"]==label and row["actual"]==actual for row in outcomes)
            for actual in (*class_order,"ambiguous")}for label in class_order}
        progress_summary={"actualOptimizerSteps":steps,"verifiedSlices":slices,
            "sumPerSliceWork":sum(x["work"] for x in progress_observations),"sumPerSliceReadBytes":sum(x["bytesRead"] for x in progress_observations),
            "sumPerSliceWriteBytes":sum(x["bytesWritten"] for x in progress_observations),"maxNativePeakBytes":max(x["peakBytes"] for x in progress_observations),
            "sliceEndpointObservations":progress_observations}
        summary={"scope":"public-domain literal entailment", "actualNative":True,"androidJNIQualified":False,
            "modelRevision":registry["modelRevision"],"signedRevision":revision,"candidateSha256":receipt["candidateSha256"],
            "sourceCourse":held["sourceCourse"],"evaluationSource":evaluation_source,"learnedValues":parameters,"correct":correctness,"ambiguous":ambiguous,"total":len(outcomes),"observations":outcomes,
            "confusion":confusion,"numericalAcquisition":progress_summary,"generalCompetenceQualified":False}
        if retain_research is not None:
            # Explicit, local research continuation only. Keep the signed
            # public-domain file and public trust root outside the checkout;
            # the disposable test-private seed remains in the temporary tree
            # and is never copied, committed, published or used for activation.
            destination=Path(retain_research).resolve()
            need(destination!=ROOT and ROOT not in destination.parents and not destination.exists(),"Use a new private research directory outside the source checkout")
            destination.mkdir(mode=0o700,parents=True)
            target=destination/"neutral-public-domain-research.asterion";shutil.copyfile(package,target)
            need(sha(target.read_bytes())==receipt["candidateSha256"],"Research copy differs from exact signed candidate")
            h=hashlib.sha256()
            with provider.path.open("rb") as binary:
                for block in iter(lambda:binary.read(1<<20),b""):h.update(block)
            (destination/"public-root.json").write_text(json.dumps({"trustedKeys":trust,"packageSha256":receipt["candidateSha256"],
                "signedRevision":revision,"modelRevision":registry["modelRevision"],"sourceCourse":held["sourceCourse"],
                "nativeLibrarySha256":h.hexdigest(),"researchOnly":True,"ownerAccepted":False,"published":False},sort_keys=True))
            (destination/"assessment.json").write_text(json.dumps(summary,sort_keys=True))
        print(json.dumps(summary,sort_keys=True),flush=True)

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--export",required=True,type=Path)
    parser.add_argument("--native-library",default=os.environ.get("ASTERION_NATIVE_LIBRARY"))
    parser.add_argument("--contrast",action="store_true",help="Evaluate the exact source-balanced contrast candidate export")
    parser.add_argument("--compare-contrast-holdout",action="store_true",help="Evaluate preserved v1 training on the separately pinned fresh contrast held cohort without tuning")
    parser.add_argument("--retain-research",type=Path,help="Explicit local unpublished public-domain research candidate and public trust root only, outside checkout; never retains test seed")
    args=parser.parse_args()
    need(args.native_library,"Exact native FFI library required")
    run(args.export.resolve(strict=True),args.native_library,args.contrast,args.compare_contrast_holdout,args.retain_research)
