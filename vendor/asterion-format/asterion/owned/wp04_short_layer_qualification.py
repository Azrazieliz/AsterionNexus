"""Independent G05 admission for ordinary acquired 2D E04 rest-material playback."""
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import replace
from hashlib import sha256
from pathlib import Path

from .conformance import NativeIndependentInstrument, rational, reserved
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator

SCHEMA="asterion.wp04.g05-short-learned-rest-material/1"
BIND="wp04ShortRestMaterial"
ADMISSION="wp04ShortRestAdmission"
OUTPUT="wp04-g05-short-rest-material"
LIVE="short-native-apng"
PLATE="ordinary-source-png"
ROLES={"animation","motion","plate","heldout","conformance"}
MOTION_OPERATIONS=("motion.sample-fields","motion.verify-cycle")
PINS=("namespace","revision","signedManifestChunk","closureDigest")
OBSERVABLES=("native_2d","independent_decode")


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","G05 ordinary short layer material: "+message)


def _token(v): return isinstance(v,str) and 0<len(v)<=4096
def _sha(v): return isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v)
def _limit(v): return type(v) is int and 0<v<=2**31
def _metric(key): return "G05/E04/short-layer-material/"+key
def _ref(step,key): return {"observedStep":step,"pointer":"/"+key}


def recipe(b):
    fields={"sources","operation","inputs","motionClip","plateClip","motionObject","plateObject","sourceImage",
            "calibrationSha256","heldout","maximumBytes","maximumPixels","maximumFrames","modelPins"}
    if (not isinstance(b,dict) or set(b)!=fields or not all(_limit(b[k]) for k in ("maximumBytes","maximumPixels","maximumFrames"))
            or b["maximumFrames"]<3 or not _sha(b["calibrationSha256"])):
        fail("admit exact bounded signed artwork, model calibration, K06 and independent reveal captures")
    sources=b["sources"]
    if (not isinstance(sources,dict) or set(sources)!=ROLES or any(not isinstance(p,dict) or set(p)!=set(PINS)
            or not _token(p["namespace"]) or not all(_sha(p[k]) for k in PINS[1:]) for p in sources.values())
            or len({p["namespace"] for p in sources.values()})!=len(ROLES)
            or len({p["revision"] for p in sources.values()})!=len(ROLES)):
        fail("each output mechanism, clipped Motion, input plate and evaluation archive needs distinct signed authority")
    producer=sources["animation"]
    operation=b["operation"]
    inputs=b["inputs"]
    forbidden={"motionSources","nativeInputs","outputFormat","playback","revision","nativeScene","nativeCharacterScene","nativeDynamics"}
    if (not _token(operation) or not operation.startswith("produce/") or
            operation.startswith(("produce/planar-animation-task/","produce/vector-","produce/spatial","produce/finite-spatial"))
            or not isinstance(inputs,dict) or set(inputs)&forbidden or not isinstance(inputs.get("nativeArtwork"),dict)):
        fail("use the actual short ordinary artwork-native raster producer, not spatial or an alternate source graph")
    protected=inputs.get("nativeProtection")
    if (not isinstance(protected,dict) or set(protected)!={"shape","values"} or
            not isinstance(protected["shape"],list) or len(protected["shape"])!=2 or not all(map(_limit,protected["shape"]))
            or protected["shape"][0]*protected["shape"][1]>b["maximumPixels"] or not isinstance(protected["values"],list)
            or len(protected["values"])!=protected["shape"][0]*protected["shape"][1]
            or any(type(v) is not bool for v in protected["values"]) or not any(protected["values"])):
        fail("ordinary renderer needs the actual bounded nonempty protected original raster mask")
    steps=[]
    handles={}
    for role in ("motion","plate"):
        pin=sources[role]
        attachment=b[role+"Clip"]
        target=b[role+"Object"]
        if (not _token(target) or not target.startswith(pin["namespace"]+":") or not isinstance(attachment,dict)
                or set(attachment)!={"method","namespace","revision","manifestChunk","policy"} or attachment["method"]!="clipAttach"
                or any(attachment[k]!=pin[k] for k in ("namespace","revision")) or attachment["manifestChunk"]!=pin["signedManifestChunk"]
                or not isinstance(attachment["policy"],dict) or not attachment["policy"].get("activeLease")):
            fail("ordinary production must obtain its exact live Motion and original artwork leases")
        stage="attach-"+role
        steps.append({"id":stage,"file":"animation","request":deepcopy(attachment)})
        handles[role]={key:_ref(stage,key) for key in ("namespace","revision","lease","lease_epoch","generation")}
    if any(not _binding_evaluator(b["motionClip"],op,sources["conformance"]) for op in MOTION_OPERATIONS):
        fail("Motion sampling and phase verification must pin the separately signed conformance file")
    sample,verify=MOTION_OPERATIONS
    motion={**handles["motion"],"object":b["motionObject"],"operation":sample,
            "verification":{**handles["motion"],"operation":verify}}
    args={**inputs,"revision":producer["revision"],"motionSources":[motion],
          "nativeInputs":{"source":[{**handles["plate"],"object":b["plateObject"]}]},"playback":"once","outputFormat":"apng"}
    steps.append({"id":"produce","file":"animation","request":{"method":"nativeInvoke","namespace":producer["namespace"],
        "revision":producer["revision"],"operation":operation,"inputs":args},"artifacts":[{"id":LIVE,
        "pointer":"/result/artifacts/0","kind":"inline-codec","mediaTypes":["image/apng"],"maximumBytes":b["maximumBytes"]}]})
    models=b["modelPins"]
    if (not isinstance(models,list) or len(models)!=3 or any(not isinstance(p,dict) or set(p)!={"operation","modelRevision"}
            or not _token(p["operation"]) or not p["operation"].startswith(producer["namespace"]+":") or not _sha(p["modelRevision"])
            for p in models) or len({p["operation"] for p in models})!=3):
        fail("the exact ordinary E04 learned model, source codec and output codec pins must be frozen")
    for i,pin in enumerate(models):
        steps.append({"id":f"model-{i}","file":"animation","request":{"method":"nativeQuery","kind":"mechanisms",
            "operation":"get","id":pin["operation"],"pointer":"/payload/nativeModelRevision","limit":1}})
    readers={LIVE:{"mediaTypes":["image/apng"],"maximumFrames":b["maximumFrames"],"maximumBytes":b["maximumBytes"],
                   "maximumPixels":b["maximumPixels"]}}
    def raw(role,name,row):
        pin=sources[role]
        if (not _token(row["object"]) or not _token(row["resource"]) or not row["object"].startswith(pin["namespace"]+":")
                or not row["resource"].startswith(pin["namespace"]+":") or not _sha(row["sha256"]) or not _limit(row["maximumBytes"])
                or row["maximumBytes"]>b["maximumBytes"]):
            fail("protected measurement must select the actual bounded raw PNG in the signed original archive")
        readers[name]={"mediaTypes":["image/png"],"maximumFrames":1,"maximumBytes":row["maximumBytes"],"maximumPixels":b["maximumPixels"]}
        steps.append({"id":name,"file":role,"request":{"method":"nativeQuery","kind":"objects","operation":"get","id":row["object"],"limit":1},
                      "artifacts":[{"id":name,"pointer":"/records/0/payload"}]})
    plate=b["sourceImage"]
    if (not isinstance(plate,dict) or set(plate)!={"object","resource","sha256","maximumBytes"}
            or plate["object"]!=b["plateObject"] or plate["sha256"]==b["calibrationSha256"]):
        fail("untouched signed original source PNG must be the exact plate passed to native E04")
    raw("plate",PLATE,plate)
    cohort=b["heldout"]
    if not isinstance(cohort,list) or not 2<=len(cohort)<=16:
        fail("multiple independent original reveal observations are needed")
    used={plate["sha256"],b["calibrationSha256"]};regions=set();addresses=set();reveal_count=0;hide_count=0
    last=-1
    for i,row in enumerate(cohort):
        if (not isinstance(row,dict) or set(row)!={"object","resource","sha256","maximumBytes","frame","clock","lineage","probes"}
                or not _sha(row["sha256"]) or row["sha256"] in used or type(row["frame"]) is not int or not last<row["frame"]<b["maximumFrames"]
                or rational(row["clock"])<0 or not isinstance(row["lineage"],dict)
                or set(row["lineage"])!={"root","sourceWork","captureLineage"}
                or not _sha(row["lineage"]["root"]) or not _token(row["lineage"]["sourceWork"])
                or not isinstance(row["lineage"]["captureLineage"],list) or not row["lineage"]["captureLineage"]
                or not all(map(_token,row["lineage"]["captureLineage"]))
                or not isinstance(row["probes"],list) or not 1<=len(row["probes"])<=16):
            fail("one protected original must retain disjoint exact byte, capture, and chronological playback evidence")
        for probe in row["probes"]:
            if (not isinstance(probe,dict) or set(probe)!={"region","occluder","pixelIndex","visible","maxRgbaError"}
                    or not _token(probe["region"]) or not _token(probe["occluder"]) or probe["region"]==probe["occluder"]
                    or type(probe["pixelIndex"]) is not int or not 0<=probe["pixelIndex"]<len(protected["values"])
                    or protected["values"][probe["pixelIndex"]] or (row["frame"],probe["pixelIndex"]) in addresses
                    or type(probe["visible"]) is not bool or type(probe["maxRgbaError"]) is not int or not 0<=probe["maxRgbaError"]<=32):
                fail("each actual revealed or occluded material sample needs a unique unprotected raster address")
            addresses.add((row["frame"],probe["pixelIndex"]))
            if probe["visible"]:regions.add(probe["region"]);reveal_count+=1
            else:hide_count+=1
        used.add(row["sha256"]);last=row["frame"]
        raw("heldout",f"protected-original-{i}",row)
    if len(regions)<2 or not reveal_count or not hide_count:
        fail("original cohort must distinguish at least two physically revealed regions and an actually occluded control")
    return {"wp04Qualification":SCHEMA,BIND:deepcopy(b),"experiments":{"candidate":{"schema":"asterion.native-experiment/1",
            "immutableReceivers":sorted(sources),"steps":steps}},"outputObservations":{"candidate":readers}},{
                "originalHashes":sorted(row["sha256"] for row in cohort),"reveals":reveal_count,"occlusions":hide_count,
                "regions":sorted(regions),"zero":0}


def validate_host(session,b):
    if (session.primary!="animation" or set(session.files)!=ROLES or session.files["animation"].profile!="E04"
            or session.files["motion"].profile!="K06"):
        fail("only the ordinary E04 product and actual independent K06 source can produce this native 2D result")
    paths={role:file.path.resolve(strict=True) for role,file in session.files.items()}
    if len(set(paths.values()))!=len(paths):
        fail("protected evaluated originals may not alias acquisition sources or the renderer")
    for role,file in session.files.items():
        pin=b["sources"][role];options=session.options[role]
        if ((file.namespace,file.revision)!=(pin["namespace"],pin["revision"]) or file.operation_capabilities
                or any(options.get(k) for k in ("construct","signingKeyFile","taskRuntime","publication"))
                or (role!="animation" and (file.allowed_effects or options.get("edit") or options.get("dependencies")))):
            fail("only exact immutable input and original evidence packages may be mounted")
    deps=session.options["animation"].get("dependencies")
    if (session.files["animation"].allowed_effects!=frozenset({"clipAttach"}) or not isinstance(deps,list) or len(deps)!=3
            or any(not isinstance(dep,dict) or not _token(dep.get("path")) for dep in deps)
            or {(Path(dep["path"]).resolve(strict=True),dep.get("revision")) for dep in deps}
            !={(paths[role],session.files[role].revision) for role in ("plate","motion","conformance")}):
        fail("the renderer may only mount the original plate, K06 and exact conformance, not the held-out archive")


def frame_projection(b,budget):
    mask=b["inputs"]["nativeProtection"]
    height,width=mask["shape"]
    probe={row["frame"]:{p["pixelIndex"] for p in row["probes"]} for row in b["heldout"]}
    originals={f"protected-original-{i}":probe[row["frame"]] for i,row in enumerate(b["heldout"])}
    all_probes=set().union(*probe.values())
    @contextmanager
    def open_projection(identity):
        with reserved(budget,4096+512*len(all_probes)):
            def capture(index,frame):
                if (frame["width"],frame["height"])!=(width,height) or len(frame["rgba"])!=width*height*4:
                    fail("actual ordinary output PNG and original photos must retain the registered 2D viewport")
                pixels=memoryview(frame["rgba"]);keep={}
                if identity in (LIVE,PLATE):
                    protected=sha256()
                    budget.charge(work=12*len(mask["values"]))
                    for i,value in enumerate(mask["values"]):
                        if value:protected.update(pixels[4*i:4*i+4])
                    keep["protected"]=protected.hexdigest()
                wanted=all_probes if identity==PLATE else probe.get(index,()) if identity==LIVE else originals[identity]
                budget.charge(work=32*len(wanted))
                keep["rgba"]={str(i):list(pixels[4*i:4*i+4]) for i in wanted}
                return {"width":width,"height":height,"shortLayerObservation":keep}
            yield capture
    return lambda identity,_:open_projection(identity)


def observe(native,records,b,budget):
    sources=b["sources"];before=native["receiversBefore"]
    if (set(before)!=ROLES or before!=native["receiversAfter"] or any(before[role]["authority"]!="authorized-for-observation"
            or before[role]["materialized"] is not True or any(before[role][k]!=pin[k] for k in PINS) for role,pin in sources.items())):
        fail("the actual native owner, original plate, Motion and held-out authority must stay unchanged")
    steps=native["steps"];invoke=steps["produce"];envelope=invoke["result"];actual=envelope["result"]
    dispatch=invoke["observation"];producer=sources["animation"]
    if (dispatch.get("actualNativeDispatch") is not True or dispatch.get("expectedFailureObserved") is True
            or dispatch.get("nativeRequestMethod")!="nativeInvoke" or dispatch.get("operation")!="nativeInvoke"
            or dispatch.get("nativeOperation")!=b["operation"]
            or (dispatch.get("sourceNamespace"),dispatch.get("sourceRevision"))!=(producer["namespace"],producer["revision"])
            or any(envelope.get(k)!=producer[k] for k in ("namespace","revision"))):
        fail("independent scene must come from the actual ordinary native E04 dispatch")
    if not any(row.get("operation")=="motion.sample-fields" and row.get("namespace")==sources["motion"]["namespace"]
            and row.get("revision")==sources["motion"]["revision"] for row in envelope.get("dependencies",())):
        fail("actual short playback did not use the separately signed K06 motion field")
    construction,=(row["payload"] for row in actual["objects"] if row["type"]=="owned:E04-construction" and row["id"]==actual["construction"])
    product=construction["nativeRaster"]
    retained=construction["animationSourceState"]["learnedLayerCompletionSource"]
    accepted=retained["contract"]
    if (retained["canonicalObservation"] is not False or not _sha(retained["bankDigest"])
            or accepted["owner"]!=sources["animation"]["namespace"] or accepted["pins"]!=b["modelPins"]
            or accepted["sourceSha256"]!=b["sourceImage"]["sha256"] or product["sourceSha256"]!=accepted["sourceSha256"]
            or accepted["independentCalibration"]["mediaSha256"]!=b["calibrationSha256"]):
        fail("native learned operation must retain calibrated task-local regional paint and exact source/model authority")
    for i,pin in enumerate(b["modelPins"]):
        reply=steps[f"model-{i}"]["result"]
        rec,=reply["records"]
        if (reply["namespace"]!=sources["animation"]["namespace"] or reply["revision"]!=sources["animation"]["revision"]
                or reply["complete"] is not True or rec["id"]!=pin["operation"] or rec["present"] is not True
                or rec["pointer"]!="/payload/nativeModelRevision" or rec["value"]!=pin["modelRevision"]):
            fail("actual signed model mechanism differs from the native rest-material receipt")
    def original(name,role,row):
        rec,=steps[name]["result"]["records"]
        actual=records[name];pin=sources[role]
        if (rec["id"]!=row["object"] or rec["payload"]["resource"]!=row["resource"] or actual["sha256"]!=row["sha256"]
                or any(actual[k]!=pin[k] for k in ("namespace","revision"))):
            fail("actual independently decoded original byte source does not match the signed media pin")
        image,=actual["decoded"]["frames"]
        return rec["payload"],image["shortLayerObservation"]
    source_meta,source=original(PLATE,"plate",b["sourceImage"])
    source_capture=source_meta.get("captureAuthority")
    if not isinstance(source_capture,dict) or not isinstance(source_capture.get("captureLineage"),list):
        fail("the actual registered source plate needs its signed capture lineage")
    source_ids={source_capture.get("sourceWork"),*source_capture["captureLineage"]}
    standard=records[LIVE]["decoded"]
    frames=standard["frames"]
    provenance=product["frameProvenance"]
    delay=rational(accepted["delay"])
    if (standard["envelope"]["plays"]!=1 or len(frames)!=len(provenance) or len(frames)!=accepted["frames"] or delay<=0
            or actual["artifacts"][0]["sha256"]!=records[LIVE]["sha256"]):
        fail("independently reopened actual APNG must preserve the complete ordinary once-only frame schedule")
    for frame in frames:
        budget.charge(work=64)
        if rational(frame["duration"])!=delay or frame["shortLayerObservation"]["protected"]!=source["protected"]:
            fail("actual APNG altered protected original paint or the exact native clock")
    reveal=occluded=0;regions=set();hashes=[]
    for i,w in enumerate(b["heldout"]):
        payload,reference=original(f"protected-original-{i}","heldout",w)
        capture={"partition":"heldout","clock":w["clock"],"mediaSha256":w["sha256"],**w["lineage"]}
        if (payload.get("captureAuthority")!=capture or source_ids.intersection([capture["sourceWork"],*capture["captureLineage"]])
                or not 0<=w["frame"]<len(frames) or rational(w["clock"])!=w["frame"]*delay):
            fail("actual independent reveal did not reopen its exact original capture lineage and phase")
        index=w["frame"];frame=frames[index]["shortLayerObservation"]
        held=reference["rgba"];base=source["rgba"];pixels=frame["rgba"]
        observed=provenance[index]
        if observed["completionIsCanonicalObservation"] is not False:
            fail("task-local inferred paint cannot be promoted to canonical original material")
        for probe in w["probes"]:
            budget.charge(work=128)
            pixel=probe["pixelIndex"];p=str(pixel);tol=probe["maxRgbaError"]
            matches=[r for r in observed["revealedMaterialWitnesses"] if r["pixelIndex"]==pixel]
            if max(abs(a-z) for a,z in zip(held[p],pixels[p],strict=True))>tol:
                fail("actual reopened protected evaluation reveals a different sampled material color")
            if probe["visible"]:
                if (len(matches)!=1 or matches[0]["region"]!=probe["region"] or matches[0]["originalOccluder"]!=probe["occluder"]
                        or matches[0]["completionWasGenerated"] is not True or matches[0]["separatelyConditionedLayerCandidate"] is not True
                        or matches[0]["sourceChartMaterialHypothesis"] is not False
                        or max(abs(a-z) for a,z in zip(held[p],base[p],strict=True))<=tol):
                    fail("actual separately conditioned reveal does not distinguish new paint from the original occluder")
                reveal+=1;regions.add(probe["region"])
            else:
                if matches:
                    fail("still-occluded source locations must not become generated material observations")
                occluded+=1
        hashes.append(w["sha256"])
    return {"actualReveals":reveal,"actualOcclusions":occluded,"actualRegions":sorted(regions),
            "actualOriginalHashes":sorted(hashes),"actualProtectedDifferences":0}


def compile_short_layer(*,binding,owner_policy,max_input_bytes):
    request,truth=recipe(binding)
    checks={
        "native_2d":[{"actual":"/actualReveals","truth":"/reveals","relation":"equal"},
            {"actual":"/actualOcclusions","truth":"/occlusions","relation":"equal"},
            {"actual":"/actualRegions","truth":"/regions","relation":"exact-set"}],
        "independent_decode":[{"actual":"/actualOriginalHashes","truth":"/originalHashes","relation":"exact-set"},
            {"actual":"/actualProtectedDifferences","truth":"/zero","relation":"equal"}],
    }
    measures=[]
    for key in OBSERVABLES:
        metric=_metric(key)
        instrument={"operation":"evaluation.measure/"+metric,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":metric,"measure":"assertions","kind":"exact",
                "actual":"/conventional/"+OUTPUT,"truth":"/"+ADMISSION,"maximumElements":4096,"maximumChecks":len(checks[key]),
                "maximumLoss":0,"checks":checks[key],"observationScope":"Actual ordinary short 2D recovered rest material and protected raw original/APNG playback."}}
        compile_instrument(instrument);measures.append(instrument)
    return {"schema":SCHEMA,"request":request,"truth":{BIND:deepcopy(binding),ADMISSION:truth},"independent_measurements":measures}


def _scope(frozen):
    return (frozen.get("profile")=="E04" and frozen.get("gate")=="G05" and frozen.get("fixtures")==[]
            and frozen.get("observables")==list(OBSERVABLES) and set(frozen.get("instruments",{}))==set(OBSERVABLES)
            and all(frozen["instruments"][key].get("identity")==_metric(key) and frozen["instruments"][key].get("kind")=="exact"
                    for key in OBSERVABLES))


def validate_request(request,frozen,truth):
    b=request.get(BIND)
    if b is None:
        if request.get("wp04Qualification")==SCHEMA or BIND in truth:
            fail("the signed held-out rest-material scope cannot be omitted")
        return None
    expected,admission=recipe(b)
    if not _scope(frozen) or b!=truth.get(BIND) or admission!=truth.get(ADMISSION) or any(request.get(k)!=v for k,v in expected.items()):
        fail("actual readback must preserve the exact frozen learned model, independent raw media and approval")
    return b


def seal(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    if (compiled["schema"]!=SCHEMA or set(instruments)!={_metric(k) for k in OBSERVABLES}
            or any(not isinstance(i,NativeIndependentInstrument) or k!=i.metric for k,i in instruments.items())
            or not all(map(_token,(identity,evidence,independent_group,stratum)))):
        fail("each native evaluator must reopen its exact independent signed implementation")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E04",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G05",fixtures=[],observables=list(OBSERVABLES),annexClauses=list(annex_clauses),
               instruments={key:{"identity":i.metric,"owner":i.owner,"revision":i.revision,"kind":"exact"}
                            for key,i in ((k,instruments[_metric(k)]) for k in OBSERVABLES)},
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def measurement_input(task,frozen,observed):
    item=observed.conventional.get(OUTPUT)
    if task["request"].get("wp04Qualification")!=SCHEMA or not _scope(frozen) or not isinstance(item,dict):
        fail("bounded short native 2D rest-material qualification is not the whole architecture or D24")
    return {**task,"truth":{ADMISSION:task["truth"][ADMISSION]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}}, replace(
        observed,native_state={k:observed.native_state[k] for k in ("files","receiversBefore","receiversAfter")},
        receipts=[],conventional={OUTPUT:item})
