"""Ordinary K01 hidden reconstruction under independent G06 depth evidence.

Two enrolled scopes on the same immutable Character exercise ambiguous vs
informative selection. Neither may see the additional evaluation originals.
The resulting actual closed geometry is checked against those bytes, not a
fit score. A provisional first-hit study never becomes portable anatomy.
"""
from collections import Counter
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math
from pathlib import Path

from ..knowledge_character_metric_surface import HIDDEN_UNRESOLVED, METRIC_READY, RESULT_SCHEMA
from .conformance import NativeIndependentInstrument, reserved
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_depth_observation import (
    _free_depth, _free_segment_enters_triangle, _original_capture, _oriented_shells,
    _pixel, number, projection, vec,
)
from .wp04_g02_geometry_observation import _aabb, _first, _tree

SCHEMA="asterion.wp04.g06-occluded-native-character/1"
BIND="wp04OccludedCharacter"
ADMISSION="wp04OccludedCharacterAdmission"
OUTPUT="wp04-g06-occluded-native-character"
OP="character.surface.infer-metric-solid"
ROLES={"character","acquisition","original"}
PINS=("namespace","revision","signedManifestChunk","closureDigest")
OBSERVABLES=("occlusion_uncertainty","held_out_views")


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","G06 native hidden Character: "+message)


def _token(value):
    return isinstance(value,str) and 0<len(value)<=4096


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(v in "0123456789abcdef" for v in value)


def _bound(value):
    return type(value) is int and 0<value<=2**31


def _pixel_key(value):
    return isinstance(value,list) and len(value)==2 and all(type(v) is int and 0<=v<=2**31 for v in value)


def _metric(key):
    return "G06/K01/original-hidden-comparison/"+key


def recipe(b):
    fields={"sources","scope","ambiguous","selected","baseOriginals","fitFaceLimit","maximumOriginalBytes","maximumOriginalPixels",
            "maximumTriangles","maximumRayTests","sigmaLimit","freeSpaceSigmaMargin","withheld"}
    limits={"fitFaceLimit","maximumOriginalBytes","maximumOriginalPixels","maximumTriangles","maximumRayTests"}
    if (not isinstance(b,dict) or set(b)!=fields or not all(_bound(b[k]) for k in limits)
            or b["fitFaceLimit"]>b["maximumTriangles"] or any(
                type(b[k]) not in (int,float) or not 0<b[k]<=64 or not math.isfinite(b[k]) for k in ("sigmaLimit","freeSpaceSigmaMargin"))):
        fail("hold a separately frozen bounded physical cohort and exact independent source scope")
    sources=b["sources"]
    if (not isinstance(sources,dict) or set(sources)!=ROLES or any(not isinstance(p,dict) or set(p)!=set(PINS)
            or not _token(p["namespace"]) or not all(_sha(p[k]) for k in PINS[1:]) for p in sources.values())
            or len({p["namespace"] for p in sources.values()})!=len(ROLES)):
        fail("actual Character, construction archive and withheld evaluation must have distinct signed authorities")
    scope=b["scope"]
    required={"canonicalIdentity","canonicalForm","registeredPose","component","frame"}
    if (not isinstance(scope,dict) or not required<=set(scope)<=required|{"registeredConfigurationSha256"}
            or not all(_token(scope[k]) for k in required)
            or ("registeredConfigurationSha256" in scope and not _sha(scope["registeredConfigurationSha256"]))):
        fail("both acquisitions must address one identical independently selected identity, component and metric pose")
    base=b["baseOriginals"]
    if (not isinstance(base,list) or not 2<=len(base)<=32 or any(not isinstance(row,dict) or set(row)!={"sha256","role"}
            or not _sha(row["sha256"]) or row["role"] not in ("fit","heldout") for row in base)
            or {row["role"] for row in base}!={"fit","heldout"} or len({row["sha256"] for row in base})!=len(base)):
        fail("the exact shared base fit and independent original checks must be frozen")
    fit={row["sha256"] for row in base}
    steps=[]
    choices={}
    for role in ("ambiguous","selected"):
        row=b[role]
        if (not isinstance(row,dict) or set(row)!={"key","selectionDigests"} or not _token(row["key"])
                or not isinstance(row["selectionDigests"],list) or len(row["selectionDigests"])>32
                or not all(map(_sha,row["selectionDigests"])) or len(set(row["selectionDigests"]))!=len(row["selectionDigests"])
                or fit.intersection(row["selectionDigests"])):
            fail("both native operation scopes must use exact, separately enrolled original selection captures")
        choices[role]=set(row["selectionDigests"])
        steps.append({"id":role,"file":"character","request":{"method":"nativeInvoke","operation":OP,
            "namespace":sources["character"]["namespace"],"revision":sources["character"]["revision"],"inputs":{
                "request":{"scope":row["key"],"fitFaceStudyWindow":{"startFace":0,"endFaceExclusive":b["fitFaceLimit"]}}}}})
    if (not choices["selected"]-choices["ambiguous"] or choices["ambiguous"]-choices["selected"]
            or b["ambiguous"]["key"]==b["selected"]["key"]):
        fail("the second signed scope must add actual informative selection originals, not replace the first acquisition")
    protected=b["withheld"]
    if not isinstance(protected,list) or not 2<=len(protected)<=16:
        fail("independent hidden geometry needs multiple separately acquired calibrated evaluation views")
    hashes=set()
    used_resources=set()
    classes=set()
    samples=0
    for i,row in enumerate(protected):
        if (not isinstance(row,dict) or set(row)!={"resource","sha256","bytes","surface","freeSpace"}
                or not _token(row["resource"]) or not row["resource"].startswith(sources["original"]["namespace"]+":")
                or row["resource"] in used_resources or not _sha(row["sha256"]) or row["sha256"] in fit|choices["selected"]|hashes
                or not _bound(row["bytes"]) or row["bytes"]>b["maximumOriginalBytes"]
                or not isinstance(row["surface"],list) or not row["surface"] or not isinstance(row["freeSpace"],list) or not row["freeSpace"]):
            fail("competing fits must never see the additional protected metric rays and witnessed free space")
        hashes.add(row["sha256"]);used_resources.add(row["resource"])
        seen=set()
        for sample in row["surface"]:
            if (not isinstance(sample,dict) or set(sample)!={"pixel","region"} or not _pixel_key(sample["pixel"])
                    or sample["region"] not in ("first-hit-fit","inferred-completion") or tuple(sample["pixel"]) in seen):
                fail("independent actual depth pixels must nominate a real measured or originally hidden region")
            seen.add(tuple(sample["pixel"]));classes.add(sample["region"])
        for pixel in row["freeSpace"]:
            if not _pixel_key(pixel) or tuple(pixel) in seen:
                fail("separately nominated original free-space rays must be independently inspected")
            seen.add(tuple(pixel))
        samples+=len(seen)
        steps.append({"id":f"protected-depth-{i}","file":"original","request":{"method":"nativeQuery",
            "operation":"resourceInfo","id":row["resource"],"namespace":sources["original"]["namespace"],
            "revision":sources["original"]["revision"]}})
    if classes!={"first-hit-fit","inferred-completion"} or samples>b["maximumRayTests"]:
        fail("a real cohort must independently observe fitted geometry, previously occluded completion and negative clearance")
    request={"wp04Qualification":SCHEMA,BIND:deepcopy(b),"experiments":{"candidate":{
        "schema":"asterion.native-experiment/1","immutableReceivers":sorted(sources),"steps":steps}},
        "outputObservations":{"candidate":{}}}
    admission={"originalHashes":sorted(hashes),"captureCount":len(protected),"sampleCount":samples,"minimumAlternatives":2,
        "zero":0,"minimumUnobserved":1}
    return request,admission


def validate_host(session,b):
    files=session.files
    if session.primary!="character" or set(files)!=ROLES or files["character"].profile!="K01":
        fail("the signed ordinary K01 operation must be the actual primary host")
    paths={role:file.path.resolve(strict=True) for role,file in files.items()}
    if len(set(paths.values()))!=len(files) or any(file.profile=="E09" for file in files.values()):
        fail("acquisition and protected independent original archives cannot alias Character or Creator")
    for role,file in files.items():
        pin=b["sources"][role]
        options=session.options[role]
        if (file.namespace!=pin["namespace"] or file.revision!=pin["revision"] or file.allowed_effects or file.operation_capabilities
                or any(options.get(key) for key in ("construct","publication","signingKeyFile","taskRuntime","edit"))
                or (role!="character" and options.get("dependencies"))):
            fail("each role must be exact immutable native source without training, writes or a hidden dependency")
    dependencies=session.options["character"].get("dependencies")
    if (not isinstance(dependencies,list) or len(dependencies)!=1 or not isinstance(dependencies[0],dict)
            or not _token(dependencies[0].get("path"))
            or Path(dependencies[0]["path"]).resolve(strict=True)!=paths["acquisition"]
            or dependencies[0].get("revision")!=files["acquisition"].revision):
        fail("the Character may access its actual construction archive, not evaluation originals")


def _lineage(group,partition):
    if (not _token(group) or not isinstance(partition,dict) or not _token(partition.get("sourceWork"))
            or not isinstance(partition.get("captureLineage"),list) or not partition["captureLineage"]
            or not all(map(_token,partition["captureLineage"]))):
        fail("real source lineage must survive independently authenticated selection and evaluation")
    return {group,partition["sourceWork"],*partition["captureLineage"]}


def _fit_study(result,limit,fit_by_source,budget):
    page=result["originalFitFaceStudy"]
    if (page["schema"]!="asterion.character-metric-fit-face-study/1" or page["candidateDigest"]!=result["candidateDigest"]
            or not _sha(page["pageDigest"]) or page["scope"]!=result["scope"] or page["canonicalMutation"] is not False
            or page["startFace"]!=0 or page["endFaceExclusive"]!=limit or page["totalFaceCount"]<limit):
        fail("actual first-hit study pagination and authority must remain bound to the exact candidate")
    faces={}
    for row in page["fittedFaces"]:
        budget.charge(work=64)
        i=row["faceIndex"]
        if type(i) is not int or not 0<=i<limit or i in faces or len(row["verticesMetres"])!=3:
            fail("actual fitted-face study returns invalid or duplicated original oriented triangles")
        faces[i]=tuple(vec(v,3) for v in row["verticesMetres"])
    links=set()
    for hit in page["originalFitCorrespondences"]:
        budget.charge(work=64)
        if hit["face"] not in faces or hit["source"] not in fit_by_source or type(hit["pixel"]) is not int or hit["pixel"]<0:
            fail("unmeasured or selecting geometry cannot be relabelled as a fitting-original face")
        links.add(hit["face"])
    if not faces or links!=set(faces) or page["omittedUnobservedFaces"]!=limit-len(faces):
        fail("first-hit study lacks visible measured faces or conceals the observation omissions")
    return faces,page["omittedUnobservedFaces"]


def _result(native,role,b):
    reply=native["steps"][role]["result"]
    result=reply["result"]
    owner=b["sources"]["character"]
    if (reply["namespace"]!=owner["namespace"] or reply["revision"]!=owner["revision"]
            or result["schema"]!=RESULT_SCHEMA or result["scope"]!=b["scope"]
            or result["canonicalMutation"] is not False or result["empiricalAcceptance"]!="pending"
            or not _sha(result["candidateDigest"])):
        fail("actual nominal acquisition is not the exact immutable original Character scope")
    study=result["diagnostics"]["hiddenCompletion"]
    alternatives=study.get("candidateAlternatives",study.get("candidateOffsets"))
    if not isinstance(alternatives,list) or len(alternatives)<2 or study["canonicalFact"] is not False:
        fail("an arbitrary design guess is not a native comparison over actual competing alternatives")
    def key(row):
        return ("id",row["id"]) if "id" in row else ("offset",number(row["offsetMetres"]))
    indexed={key(row):row for row in alternatives}
    if len(indexed)!=len(alternatives) or study["compatibleCount"]!=sum(row["state"]=="compatible" for row in indexed.values()):
        fail("alternative census must identify each actual native competitor with its own status")
    return result,study,indexed


def observe(outcome,b,budget):
    native=outcome.native_state;before=native["receiversBefore"]
    if (set(before)!=ROLES or before!=native["receiversAfter"] or any(
            before[role]["authority"]!="authorized-for-observation" or before[role]["materialized"] is not True
            or any(before[role][k]!=pin[k] for k in PINS) for role,pin in b["sources"].items())):
        fail("signed source manifests and separately protected acquisition and observation archives must remain unchanged")
    a,ambiguous,first=_result(native,"ambiguous",b)
    z,completed,last=_result(native,"selected",b)
    selection_key=lambda row:row.get("selectedCandidate",row.get("selectedOffsetMetres"))
    def common(study):
        return {k:v for k,v in study["recipe"].items() if k!="selectionDepthSources"}
    if (a["state"]!=HIDDEN_UNRESOLVED or a["representation"] is not None or a["rigBindingGeometryDigest"] is not None
            or a["diagnostics"]["hiddenIdentityState"]!="unresolved-no-portable-hidden-geometry"
            or ambiguous["selectionAuthority"]!="unresolved" or selection_key(ambiguous) is not None
            or ambiguous["compatibleCount"]<2 or a["candidateDigest"]==z["candidateDigest"]
            or z["state"]!=METRIC_READY or not _sha(z["rigBindingGeometryDigest"])
            or z["diagnostics"]["hiddenIdentityState"]!="bounded-hypothesis-distinguished-by-originals"
            or completed["selectionAuthority"]!="bounded-original-selection-comparison" or completed["compatibleCount"]!=1
            or completed.get("unresolvedOriginalComparisons",0)!=0 or common(ambiguous)!=common(completed) or set(first)!=set(last)):
        fail("a genuinely ambiguous scope must abstain, and only the informative original cohort can distinguish the very same alternatives")
    winner,=tuple(key for key,row in last.items() if row["state"]=="compatible")
    if (selection_key(completed)!=winner[1] or first[winner]["state"]!="compatible" or not any(
            first[key]["state"]=="compatible" and row["state"]=="incompatible-selection-originals" for key,row in last.items())):
        fail("the claimed winner must survive the unchanged baseline and the new originals must rule out a real competitor")
    scoped_sources=b["sources"]["acquisition"]
    shared={(row["sha256"],row["role"]) for row in b["baseOriginals"]}
    used_lineage=set()
    fit_books=[]
    for role,result,study in (("ambiguous",a,ambiguous),("selected",z,completed)):
        seen={}
        for report in [*result["diagnostics"]["sources"],*study["selectionCaptures"]]:
            budget.charge(work=96)
            pin=report["resourcePin"]
            sha=report["sha256"]
            handle=report["handle"]
            observed_role=report["partition"]
            if (report.get("state")!="source-asserted-measured" or report["frame"]!=b["scope"]["frame"]
                    or not _sha(sha) or pin["sha256"]!=sha or any(handle[k]!=scoped_sources[k] for k in ("namespace","revision"))):
                fail("all construction/selection originals must reopen the actual separate acquisition archive")
            if sha in seen and seen[sha]!=report:
                fail("one actual captured original changed authority within the reconstruction scope")
            seen[sha]=report
            used_lineage.update(_lineage(report["sourceGroup"],report["independentCaptureScope"]))
        selectors=set(b[role]["selectionDigests"])
        if {row["sha256"] for row in study["selectionCaptures"]}!=selectors or {
                (sha,report["partition"]) for sha,report in seen.items() if sha not in selectors}!=shared:
            fail("actual fit/validation and selection resource scope diverged from the frozen original allocation")
        fit_books.append({r["source"]:r["sha256"] for r in seen.values() if r["partition"]=="fit"})
    if fit_books[0]!=fit_books[1] or not fit_books[0]:
        fail("disclosure of the new original cannot alter the base original fit roster")
    size=b["maximumTriangles"]*8192+65536
    with reserved(budget,size):
        before_faces,omitted=_fit_study(a,b["fitFaceLimit"],fit_books[0],budget)
        after_faces,_=_fit_study(z,b["fitFaceLimit"],fit_books[1],budget)
        oriented=lambda face:min(face[i:]+face[:i] for i in range(3))
        if not omitted or Counter(map(oriented,before_faces.values()))!=Counter(map(oriented,after_faces.values())):
            fail("actual candidate changed a protected measured face or assigned unobserved fit-only geometry")
        representation=z["representation"]
        if (representation["frame"]!=b["scope"]["frame"] or representation["units"]!="m" or representation["rig"] is not None
                or representation["appearance"] is not None):
            fail("bounded hidden geometry comparison does not certify canonical rig or appearance")
        xyz,indices=representation["vertices"],representation["triangles"]
        face_status=representation["reconstructionEvidence"]["faceState"]
        if not 0<len(indices)==len(face_status)<=b["maximumTriangles"] or not 0<len(xyz)<=3*b["maximumTriangles"]:
            fail("actual inferred editable geometry exceeds the bounded independent face roster")
        points=[vec(p,3) for p in xyz]
        triangles=[]
        for face in indices:
            budget.charge(work=64)
            if (not isinstance(face,list) or len(face)!=3 or len(set(face))!=3
                    or any(type(i) is not int or not 0<=i<len(points) for i in face)):
                fail("actual inferred editable mesh has invalid oriented incidence")
            triangles.append(tuple(points[i] for i in face))
        _,shells=_oriented_shells(list(enumerate(triangles)),budget)
        if len(shells)!=1 or next(iter(shells.values()))[0]!=1:
            fail("the enrolled independently observed closed body has changed its actual positive oriented shell topology")
        for i,face in after_faces.items():
            if i>=len(triangles) or face!=triangles[i] or face_status[i]!="measured-first-hit-fit":
                fail("first-hit label or native oriented face no longer matches the independently reopened study")
        if not set(face_status)<={"measured-first-hit-fit","constructed-completion"}:
            fail("exact native fitted and inferred geometry classifications must remain distinct")
        tree=_tree([(i,*_aabb(face)) for i,face in enumerate(triangles)],budget)
        protected=[];cam=set();withheld_samples=0;hidden_rays=0;trace_work=0
        for i,w in enumerate(b["withheld"]):
            item={"step":f"protected-depth-{i}","pointer":"/info","sha256":w["sha256"],"originalResource":w["resource"],"originalBytes":w["bytes"]}
            with _original_capture(native,item,b["maximumOriginalBytes"],budget,outcome.sources) as raw:
                part=raw["independentPartition"]
                lineage=_lineage(raw["sourceGroup"],part)
                origin,inverse,_=projection(raw["projection"])
                if (lineage&used_lineage or origin in cam or raw["schema"]!="asterion.depth-observations/1"
                        or raw["frame"]!=b["scope"]["frame"] or raw["lengthUnit"]!="m" or not raw["calibration"]
                        or raw["characterScope"]!=b["scope"] or raw["measurementState"]!="source-asserted-measured"
                        or raw["imageOrigin"]!="top-left-pixel-centers" or raw["depthConvention"]!="projective-denominator"
                        or part["role"]!="heldout"):
                    fail("actual additional calibrated depth has shared fitting lineage or cannot observe the exact Character scope")
                cam.add(origin);used_lineage.update(lineage);protected.append(w["sha256"])
                for sample in w["surface"]:
                    trace_work+=len(triangles)
                    if trace_work>b["maximumRayTests"]:
                        fail("independent first-hit and free-space checks exceed the predeclared ray/facet budget")
                    pixel=sample["pixel"]
                    depth,sigma=_pixel(raw,pixel,b["maximumOriginalPixels"])
                    hit,faces=_first(tree,origin,inverse((*pixel,1)),triangles,budget)
                    expected="constructed-completion" if sample["region"]=="inferred-completion" else "measured-first-hit-fit"
                    if hit is None or abs(hit-depth)>number(b["sigmaLimit"])*sigma or {face_status[i] for i in faces}!={expected}:
                        fail("actual first hit of the selected editable shape contradicts independent raw depth or its measured/inferred region")
                    hidden_rays+=expected=="constructed-completion";withheld_samples+=1
                for pixel in w["freeSpace"]:
                    trace_work+=2*len(triangles)
                    if trace_work>b["maximumRayTests"]:
                        fail("independent first-hit and free-space checks exceed the predeclared ray/facet budget")
                    stop=_free_depth(raw,pixel,b["maximumOriginalPixels"],number(b["freeSpaceSigmaMargin"]))
                    heading=inverse((*pixel,1))
                    hit,_=_first(tree,origin,heading,triangles,budget)
                    if hit is not None and hit<=stop:
                        fail("actual hidden completion inserts geometry inside independently observed free space")
                    # Nearest-hit can omit a ray coplanar to a triangle; check
                    # exclusion directly over the exact whole finite ray too.
                    for face in triangles:
                        budget.charge(work=192)
                        if _free_segment_enters_triangle(origin,heading,stop,face):
                            fail("actual hidden completion crosses independently observed finite free space")
                    withheld_samples+=1
        if not hidden_rays or withheld_samples>b["maximumRayTests"]:
            fail("no originally hidden positive depth was actually independently observed")
    return {"actualCompatibleWhenAmbiguous":ambiguous["compatibleCount"],"actualSelectedCandidates":completed["compatibleCount"],
            "actualUnobservedOmittedFromStudy":omitted,"actualConflatedMeasuredOrCanonicalFaces":0,
            "actualHiddenRays":hidden_rays,"actualCaptureCount":len(protected),"actualSampleCount":withheld_samples,
            "actualOriginalHashes":sorted(protected)}


def compile_occluded_character(*,binding,owner_policy,max_input_bytes):
    request,admission=recipe(binding)
    checks={
        "occlusion_uncertainty":[
            {"actual":"/actualCompatibleWhenAmbiguous","truth":"/minimumAlternatives","relation":"greater-or-equal"},
            {"actual":"/actualUnobservedOmittedFromStudy","truth":"/minimumUnobserved","relation":"greater-or-equal"},
            {"actual":"/actualSelectedCandidates","literal":1,"relation":"equal"},
            {"actual":"/actualConflatedMeasuredOrCanonicalFaces","truth":"/zero","relation":"equal"}],
        "held_out_views":[
            {"actual":"/actualOriginalHashes","truth":"/originalHashes","relation":"exact-set"},
            {"actual":"/actualCaptureCount","truth":"/captureCount","relation":"equal"},
            {"actual":"/actualSampleCount","truth":"/sampleCount","relation":"equal"},
            {"actual":"/actualHiddenRays","literal":1,"relation":"greater-or-equal"}]}
    measurements=[]
    for key in OBSERVABLES:
        metric=_metric(key)
        instrument={"operation":"evaluation.measure/"+metric,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":metric,"measure":"assertions","kind":"exact",
                "actual":"/conventional/"+OUTPUT,"truth":"/"+ADMISSION,"maximumElements":4096,"maximumChecks":len(checks[key]),
                "maximumLoss":0,"checks":checks[key],"observationScope":"Independent actual hidden-surface abstention and bounded original depth replay."}}
        compile_instrument(instrument);measurements.append(instrument)
    return {"schema":SCHEMA,"request":request,"truth":{BIND:deepcopy(binding),ADMISSION:admission},"independent_measurements":measurements}


def _scope(frozen):
    return (frozen.get("profile")=="K01" and frozen.get("gate")=="G06" and frozen.get("fixtures")==[]
            and frozen.get("observables")==list(OBSERVABLES) and set(frozen.get("instruments",{}))==set(OBSERVABLES)
            and all(frozen["instruments"][key].get("identity")==_metric(key) and frozen["instruments"][key].get("kind")=="exact"
                    for key in OBSERVABLES))


def validate_request(request,frozen,truth):
    b=request.get(BIND)
    if b is None:
        if request.get("wp04Qualification")==SCHEMA or BIND in truth:
            fail("the exact protected independent occlusion scope has been removed")
        return None
    expected,admission=recipe(b)
    if not _scope(frozen) or b!=truth.get(BIND) or admission!=truth.get(ADMISSION) or any(request.get(k)!=v for k,v in expected.items()):
        fail("signed native request or separate original depth authority changed after independent allocation")
    return b


def seal(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    if (compiled["schema"]!=SCHEMA or set(instruments)!={_metric(k) for k in OBSERVABLES}
            or any(not isinstance(i,NativeIndependentInstrument) or k!=i.metric for k,i in instruments.items())
            or not all(map(_token,(identity,evidence,independent_group,stratum)))):
        fail("all exact independent signed instruments must both be materially reopened")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"K01",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=[],observables=list(OBSERVABLES),annexClauses=list(annex_clauses),
               instruments={key:{"identity":i.metric,"owner":i.owner,"revision":i.revision,"kind":"exact"}
                            for key,i in ((k,instruments[_metric(k)]) for k in OBSERVABLES)},
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def measurement_input(task,frozen,observed):
    item=observed.conventional.get(OUTPUT)
    if task["request"].get("wp04Qualification")!=SCHEMA or not _scope(frozen) or not isinstance(item,dict):
        fail("bounded physical holdout is not general reconstructed anatomy or the whole of G06")
    return {**task,"truth":{ADMISSION:task["truth"][ADMISSION]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}}, replace(
        observed,native_state={k:observed.native_state[k] for k in ("files","receiversBefore","receiversAfter")},
        receipts=[],conventional={OUTPUT:item})
