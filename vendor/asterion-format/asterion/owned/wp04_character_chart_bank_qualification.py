"""G06 independently reopened native/GLB geometry for observed K01 chart banks."""
from collections import Counter
from copy import deepcopy
from dataclasses import replace
import re
import struct
from pathlib import Path

from .character_reconstruction_native import METRIC_FROZEN_OPERATION
from .conformance import NativeIndependentInstrument,reserved
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer
from .wp04_depth_observation import (_free_depth,_free_segment_enters_triangle,_original_capture,_pixel,intersect,number,projection,vec)

SCHEMA="asterion.wp04.g06-character-chart-bank-interchange/1"
BIND="wp04CharacterChartBank"
OUTPUT="wp04-g06-character-chart-bank"
METRIC="G06/E03/complementary-K01-chart-bank/held_out_views"
GLB="character-chart-bank-glb"
ROLES={"character","producer","original","conformance"}
PINS=("namespace","revision","signedManifestChunk","closureDigest")


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","Independent G06 measured Character chart bank: "+message)


def _sha(v):
    return isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v)


def _bounded(v):
    return type(v) is int and 0<v<=2**31


def _ref(step,path):
    return {"observedStep":step,"pointer":path}


def _scope(f):
    return (f.get("profile")=="E03" and f.get("gate")=="G06" and f.get("fixtures")==[]
        and f.get("observables")==["held_out_views"] and f["instruments"]["held_out_views"].get("identity")==METRIC)


def recipe(b):
    fields={"sources","attachment","card","offerPath","operation","candidateDigest","component","frame",
            "constructionMedia","chartMedia","glb","maximumOriginalBytes","maximumOriginalPixels","maximumRayTests",
            "maximumRaysSigma","freeSpaceSigmaMargin","originalDepth","inputs"}
    if not isinstance(b,dict) or set(b)!=fields or set(b["sources"])!=ROLES:
        fail("actual K01 clip, E03, disjoint raw depth owner and signed conformance roles are required")
    roles=b["sources"]
    if (any(not isinstance(obj,dict) or set(obj)!=set(PINS) or not obj["namespace"] or not all(_sha(obj[k]) for k in PINS[1:]) for obj in roles.values())
            or len({obj["namespace"] for obj in roles.values()})!=len(ROLES)):
        fail("each actual distinct signed closure must be pinned")
    char,producer,original=(roles[key] for key in ("character","producer","original"))
    clip=b["attachment"]
    if (not isinstance(clip,dict) or set(clip)!={"method","namespace","revision","manifestChunk","policy"} or clip["method"]!="clipAttach"
            or (clip["namespace"],clip["revision"],clip["manifestChunk"])!=(char["namespace"],char["revision"],char["signedManifestChunk"])
            or not isinstance(clip["policy"],dict) or not clip["policy"].get("activeLease")):
        fail("actual ordinary frozen K01 offer requires its exact attached owner grant")
    grant=clip["policy"].get("bindings",{}).get(METRIC_FROZEN_OPERATION,{})
    if (grant.get("evaluatorNamespace")!=roles["conformance"]["namespace"] or
            grant.get("witness",{}).get("evaluator_revision")!=roles["conformance"]["revision"]):
        fail("ordinary frozen K01 source must have the exact signed independent compatibility binding")
    if (not isinstance(b["operation"],str) or not b["operation"].startswith("produce/from-character/")
            or not isinstance(b["offerPath"],str) or re.fullmatch(r"/actionPrompt/cooperationSlots/[0-9]{1,2}/offers/[0-9]{1,3}",b["offerPath"]) is None
            or not isinstance(b["card"],str) or not b["card"].startswith(producer["namespace"]+":") or not _sha(b["candidateDigest"])
            or not all(isinstance(b[k],str) and b[k] for k in ("component","frame"))
            or not isinstance(b["inputs"],dict) or "seed" not in b["inputs"] or set(b["inputs"])-{"seed","deterministic","instruction"}):
        fail("the actual ordinary from-Character control must not get proxy scenes or learning arguments")
    fit=b["constructionMedia"];charts=b["chartMedia"]
    if (not isinstance(fit,list) or not isinstance(charts,list) or not 2<=len(charts)<len(fit)
            or not all(map(_sha,fit+charts)) or len(set(fit))!=len(fit) or len(set(charts))!=len(charts) or not set(charts)<=set(fit)):
        fail("at least two actual complementary fit originals and their distinct internal validation sources are needed")
    glb=b["glb"]
    if not isinstance(glb,dict) or set(glb)!={"maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels"} or not all(map(_bounded,glb.values())):
        fail("actual standard GLB independent decoding must carry bounded native geometry")
    if (not all(_bounded(b[k]) for k in ("maximumOriginalBytes","maximumOriginalPixels","maximumRayTests"))
            or not 0<number(b["maximumRaysSigma"])<=5 or not 0<number(b["freeSpaceSigmaMargin"])<=10):
        fail("raw metric depth and certified free-space probes need measured finite bounds")
    live={k:_ref("attach","/"+k) for k in ("namespace","revision","lease","lease_epoch","generation")}
    choice={**live,**{k:_ref("prepare",b["offerPath"]+"/"+k) for k in ("operation","binding")}}
    args={**b["inputs"],"nativeEditableCharacterScene":choice,"revision":producer["revision"]}
    steps=[
        {"id":"k01-frozen","file":"character","request":{"method":"nativeInvoke","operation":METRIC_FROZEN_OPERATION,
            "inputs":{"request":{"candidateDigest":b["candidateDigest"]}}}},
        {"id":"attach","file":"producer","request":deepcopy(clip)},
        {"id":"prepare","file":"producer","request":{"method":"derivativeAction","operation":"prepare","object":b["card"],"action":"produce",
            "namespace":producer["namespace"],"revision":producer["revision"]}},
        {"id":"geometry","file":"producer","request":{"method":"nativeInvoke","operation":b["operation"],"inputs":args},
            "artifacts":[{"id":GLB,"pointer":"/result/artifacts/0","kind":"inline-codec","mediaTypes":["model/gltf-binary"],"maximumBytes":glb["maximumBytes"]}]},
    ]
    raw=b["originalDepth"]
    if not isinstance(raw,list) or not 2<=len(raw)<=16:fail("need at least two actual held-out calibrated metric original camera works")
    seen=set();declared=set()
    for i,row in enumerate(raw):
        if (not isinstance(row,dict) or set(row)!={"resource","sha256","bytes","surface","freeSpace"}
                or not isinstance(row["resource"],str) or not row["resource"].startswith(original["namespace"]+":")
                or not _sha(row["sha256"]) or row["sha256"] in seen or row["sha256"] in fit
                or not _bounded(row["bytes"]) or row["bytes"]>b["maximumOriginalBytes"]
                or not isinstance(row["surface"],list) or not row["surface"] or not isinstance(row["freeSpace"],list) or not row["freeSpace"]):
            fail("raw additional independent depth needs disjoint actual source bytes, positive surface rays and negative bridge rays")
        seen.add(row["sha256"]);pixels=set()
        for point,positive in [(p,True) for p in row["surface"]]+[(p,False) for p in row["freeSpace"]]:
            pixel=point.get("pixel") if positive and isinstance(point,dict) else point
            if (not isinstance(pixel,list) or len(pixel)!=2 or any(type(v) is not int or v<0 for v in pixel) or tuple(pixel) in pixels
                    or positive and (not isinstance(point,dict) or set(point)!={"pixel","chart"} or point["chart"] not in charts)):
                fail("each nominated raw pixel is unique and a positive observation names an actual selected fitting chart")
            pixels.add(tuple(pixel))
            if positive:declared.add(point["chart"])
        steps.append({"id":f"heldout-depth-{i}","file":"original","request":{"method":"nativeQuery","operation":"resourceInfo",
            "id":row["resource"],"namespace":original["namespace"],"revision":original["revision"]}})
    if declared!=set(charts):
        fail("the separately held-out originals must actually witness every complementary chart")
    request={"wp04Qualification":SCHEMA,BIND:deepcopy(b),"experiments":{"candidate":{"schema":"asterion.native-experiment/1",
        "immutableReceivers":sorted(ROLES),"steps":steps}},"outputObservations":{"candidate":{
        GLB:{**glb,"mediaTypes":["model/gltf-binary"],"maximumPoses":1,"poses":[{}],"includeGeometry":True}}}}
    return request,{"heldoutOriginals":sorted(seen),"chartOriginals":sorted(charts),"minimumRays":len(raw),"zero":0}


def _wire(triangle):
    # Conventional native-coordinate parity uses the actual float32 carrier
    # and cyclic ordering, not an unordered set of triangle vertices.
    corners=tuple(tuple(struct.unpack("<f",struct.pack("<f",float(v)))[0] for v in point) for point in triangle)
    return min(corners[i:]+corners[:i] for i in range(3))


def _faces(part):
    xyz=part["vertices"]
    return [tuple(vec(xyz[index],3) for index in face) for face in part["triangles"]]


def validate_host(session,b):
    files=session.files
    if (session.primary!="producer" or set(files)!=ROLES or files["producer"].profile!="E03" or files["character"].profile!="K01"
            or any(file.profile=="E09" for file in files.values()) or len({file.path.resolve() for file in files.values()})!=4):
        fail("actual ordinary E03 must be independent of Creator and separately held-out originals")
    for role,file in files.items():
        if ((file.namespace,file.revision)!=(b["sources"][role]["namespace"],b["sources"][role]["revision"])
                or file.operation_capabilities or any(session.options[role].get(k) for k in ("construct","signingKeyFile","publication","taskRuntime"))
                or role!="producer" and (file.allowed_effects or session.options[role].get("edit") or session.options[role].get("dependencies"))):
            fail("unrelated native input, learning, publication or mutable source scope is not admitted")
    mounts=session.options["producer"].get("dependencies")
    allowed={(files[key].path.resolve(),files[key].revision) for key in ("character","conformance")}
    if (files["producer"].allowed_effects!=frozenset({"clipAttach"}) or not isinstance(mounts,list) or len(mounts)!=2 or
            {(Path(dep["path"]).resolve(),dep["revision"]) for dep in mounts}!=allowed):
        fail("E03 can see only exact K01 and read-only conformance, never new held-out depth")


def observe_character_bank(outcome,records,b,budget):
    # The existing outcome holds raw wire/native arrays; charge separately
    # for independently decoded exact-rational rays, faces and incidence.
    size=b["glb"]["maximumTriangles"]*6144+b["glb"]["maximumVertices"]*512+65536
    with reserved(budget,size):
        return _observe_character_bank(outcome,records,b,budget)


def _observe_character_bank(outcome,records,b,budget):
    native=outcome.native_state;before=native["receiversBefore"];steps=native["steps"]
    if (before!=native["receiversAfter"] or any(before[r]["authority"]!="authorized-for-observation" or not before[r]["materialized"]
            or any(before[r][k]!=p[k] for k in PINS) for r,p in b["sources"].items())):
        fail("exact actually reopened signed role bytes must remain unchanged")
    frozen=steps["k01-frozen"]["result"]["result"]
    source=frozen["asset"]
    shelf=source["retainedGeometryCoverage"]
    coverage=shelf["observedSubset"]
    report=coverage["selectedFittingCharts"]
    if (frozen["source"]["candidateDigest"]!=b["candidateDigest"] or not shelf["observedOpenPatchOnly"]
            or shelf["wholeCharacterCoverageCertified"] is not False or shelf["omittedGeometryState"]!="not-constructed"
            or coverage["unobservedBridgeConstructed"] is not False
            or sorted(r["originalSha256"] for r in report)!=sorted(b["chartMedia"])
            or sorted(r["sha256"] for r in frozen["inferenceAndEvidence"]["originals"])!=sorted(b["constructionMedia"])):
        fail("actual K01 complementary measured geometry and original evidence do not match the signed retained bank")
    dispatch=steps["geometry"]["result"]
    actual=dispatch["result"]
    attached=steps["attach"]["result"]
    character=b["sources"]["character"]
    producer=b["sources"]["producer"]
    clipped=[receipt for receipt in dispatch["dependencies"] if receipt.get("namespace")==character["namespace"]
             and receipt.get("revision")==character["revision"] and receipt.get("caller")==producer["namespace"]
             and receipt.get("lease")==attached["lease"] and receipt.get("operation")==METRIC_FROZEN_OPERATION]
    if not clipped or attached["receiverUnchanged"] is not True:
        fail("actual ordinary E03 dispatch did not invoke its exact attached retained K01 provider")
    chosen=exact_pointer(steps["prepare"]["result"],b["offerPath"])
    if (chosen["operation"]!=METRIC_FROZEN_OPERATION or chosen["profile"]!="K01" or chosen["revision"]!=b["sources"]["character"]["revision"]
            or len(actual["artifacts"])!=1 or actual["artifacts"][0]["sha256"]!=records[GLB]["sha256"]):
        fail("actual E03 candidate/export did not use the exact clipped frozen-K01 control")
    construct,=(row["payload"] for row in actual["objects"] if row["id"]==actual["construction"])
    result=construct["asset"]
    if (construct["receiverTrainingRequired"] is not False or construct["learnedProposalUsed"] is not False
            or construct["exportVerification"]["state"]!="verified-structure" or result["joints"]
            or construct["surfaceSourceAsset"]["components"]!=source["components"]):
        fail("ordinary editable interchange cannot relearn or silently close an observed-only K01 body")
    source_part,=[row for row in source["components"] if row["id"]==b["component"]]
    native_part,=[row for row in result["components"] if row["id"]==b["component"]]
    original_faces=_faces(source_part);native_faces=_faces(native_part)
    oriented=lambda face:min(face[i:]+face[:i] for i in range(3))
    if Counter(map(oriented,original_faces))!=Counter(map(oriented,native_faces)):
        fail("actual editable native body does not preserve the oriented complementary original faces")
    bank=coverage["retainedOriginalFaceSources"]
    if len(bank)!=len(original_faces) or not 0<len(bank)<=b["glb"]["maximumTriangles"]:
        fail("actual signed original face correspondence census is incomplete")
    charts={}
    for face,indices,rows in zip(original_faces,source_part["triangles"],bank,strict=True):
        budget.charge(work=160)
        if not rows or _wire(face) in charts or any(
            r["orderedWorldVertexIds"]!=indices or r["originalSha256"] not in b["chartMedia"] or len(r["originalOrderedVertexPixels"])!=3 for r in rows):
            fail("actual oriented source face provenance is ambiguous or an independent chart face was replaced")
        charts[_wire(face)]={r["originalSha256"] for r in rows}
    decoded=records[GLB]["decoded"]
    pose,=decoded["poses"]
    glb_faces=[]
    for part in pose["primitives"]:
        if (part["mode"]!=4 or part["skinJoints"] or part["morphTargets"]
                or decoded["document"]["nodes"][part["node"]].get("name")!=b["component"]):
            fail("reopened GLB substitutes an unrelated active, deformed or noneditable surface")
        ids=part["actualIndices"];positions=part["actualPositions"]
        for i in range(0,len(ids),3):
            budget.charge(work=64);glb_faces.append(tuple(vec(positions[k],3) for k in ids[i:i+3]))
    if Counter(map(_wire,glb_faces))!=Counter(charts.keys()):
        fail("reopened actual standard GLB adds a bridge or loses an original observed face")
    source_records=frozen["inferenceAndEvidence"]["originals"]
    used=set()
    for report in source_records:
        scope=report.get("independentCaptureScope") or {}
        for key in ("sourceGroup","sourceWork"):
            if report.get(key):used.add(report[key])
            if scope.get(key):used.add(scope[key])
        used.update(scope.get("captureLineage",[]))
    observed_charts=set();centers=set();held=[];rays=free=work=0
    for i,truth in enumerate(b["originalDepth"]):
        item={"step":f"heldout-depth-{i}","pointer":"/info","sha256":truth["sha256"],"originalResource":truth["resource"],"originalBytes":truth["bytes"]}
        with _original_capture(native,item,b["maximumOriginalBytes"],budget,outcome.sources) as original:
            part=original["independentPartition"]
            lineage={original["sourceGroup"],part["sourceWork"],*part["captureLineage"]}
            if (original["schema"]!="asterion.depth-observations/1" or original["frame"]!=b["frame"]
                    or original["imageOrigin"]!="top-left-pixel-centers" or original["depthConvention"]!="projective-denominator"
                    or original["lengthUnit"]!="m" or original["measurementState"]!="source-asserted-measured"
                    or part["role"]!="heldout" or not original["calibration"] or not part["captureLineage"] or lineage&used):
                fail("actual held-out raw metric camera was reused or lacks separately calibrated depth")
            used.update(lineage)
            origin,inverse,_=projection(original["projection"])
            if origin in centers:fail("held-out raw views reused the same actual camera origin")
            centers.add(origin);held.append(truth["sha256"])
            meshes=(native_faces,glb_faces)
            for sample in truth["surface"]:
                pixel=sample["pixel"];depth,sigma=_pixel(original,pixel,b["maximumOriginalPixels"])
                heading=inverse((*pixel,1))
                for mesh in meshes:
                    work+=len(mesh)
                    if work>b["maximumRayTests"]:fail("actual independently reopened geometry ray extent exceeded")
                    nearest=None;owners=set()
                    for face in mesh:
                        budget.charge(work=512)
                        hit=intersect(origin,heading,face)
                        if hit is None:continue
                        if nearest is None or hit<nearest:nearest=hit;owners=charts[_wire(face)].copy()
                        elif hit==nearest:owners.update(charts[_wire(face)])
                    if nearest is None or abs(nearest-depth)>number(b["maximumRaysSigma"])*sigma or sample["chart"] not in owners:
                        fail("actual native or conventional first hit differs from its disjoint raw depth or chart provenance")
                rays+=1;observed_charts.add(sample["chart"])
            for pixel in truth["freeSpace"]:
                stop=_free_depth(original,pixel,b["maximumOriginalPixels"],number(b["freeSpaceSigmaMargin"]))
                heading=inverse((*pixel,1))
                for mesh in meshes:
                    work+=len(mesh)
                    if work>b["maximumRayTests"]:fail("actual independently reopened free-space ray extent exceeded")
                    for face in mesh:
                        budget.charge(work=512)
                        if _free_segment_enters_triangle(origin,heading,stop,face):
                            fail("native or standard GLB inserted geometry across independently observed empty original space")
                free+=1
    return {"heldoutOriginals":sorted(held),"chartOriginals":sorted(observed_charts),"actualSurfaceRays":rays,
            "actualFreeSpaceRays":free,"unexplainedOrientedFaces":0}


def compile_character_bank(*,binding,owner_policy,max_input_bytes):
    request,truth=recipe(binding)
    fields=[{"actual":"/"+key,"truth":"/"+key,"relation":"exact-set"} for key in ("heldoutOriginals","chartOriginals")]
    fields+=[{"actual":"/"+key,"truth":"/minimumRays","relation":"greater-or-equal"} for key in ("actualSurfaceRays","actualFreeSpaceRays")]
    fields.append({"actual":"/unexplainedOrientedFaces","truth":"/zero","relation":"equal"})
    metric={"operation":"evaluation.measure/"+METRIC,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":METRIC,"measure":"assertions","kind":"exact",
            "actual":"/conventional/"+OUTPUT,"truth":"/wp04CharacterBankAdmission","maximumElements":4096,"maximumChecks":len(fields),
            "maximumLoss":0,"checks":fields,"observationScope":"Actual editable E03 and standard GLB faces against distinct signed Character chart originals and untouched metric/free-space depth."}}
    compile_instrument(metric)
    return {"schema":SCHEMA,"request":request,"truth":{BIND:deepcopy(binding),"wp04CharacterBankAdmission":truth},"independent_measurements":[metric]}


def validate_character_bank(request,frozen,truth):
    b=request.get(BIND)
    if b is None:
        if request.get("wp04Qualification")==SCHEMA or BIND in truth:
            fail("missing actual complementary observed Character bank scope")
        return None
    expected,admission=recipe(b)
    if not _scope(frozen) or b!=truth.get(BIND) or admission!=truth.get("wp04CharacterBankAdmission") or any(request.get(k)!=v for k,v in expected.items()):
        fail("ordinary Character-bank operations differ from exact pre-feedback signed independent scope")
    return b


def seal_character_bank(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    instrument=instruments.get(METRIC)
    if (compiled["schema"]!=SCHEMA or set(instruments)!={METRIC} or not isinstance(instrument,NativeIndependentInstrument)
            or instrument.metric!=METRIC or not all(isinstance(v,str) and v for v in (identity,evidence,independent_group,stratum))):
        fail("actual separate signed evaluated metric and owner-bounded cohort are required")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E03",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=[],observables=["held_out_views"],annexClauses=list(annex_clauses),
        instruments={"held_out_views":{"identity":METRIC,"owner":instrument.owner,"revision":instrument.revision,"kind":"exact"}},
        requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def character_bank_measurement_input(task,frozen,observed):
    value=observed.conventional.get(OUTPUT)
    if not _scope(frozen) or task["request"].get("wp04Qualification")!=SCHEMA or not isinstance(value,dict):
        fail("this observed geometry cohort cannot represent the full release gate")
    return {**task,"truth":{"wp04CharacterBankAdmission":task["truth"]["wp04CharacterBankAdmission"]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}},replace(
        observed,native_state={key:observed.native_state[key] for key in ("files","receiversBefore","receiversAfter")},receipts=[],
        conventional={OUTPUT:value})
