"""Normal G02 held-out Character body/identity-source enrollment and instruments."""
from copy import deepcopy
from dataclasses import replace
import math
import re

from .conformance import NativeIndependentInstrument
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_g02_geometry_observation import fail
from .wp04_depth_observation import projection,vec

SCHEMA="asterion.wp04.g02-held-out-character-geometry/1"
OUTPUT="wp04-g02-native-character-geometry"
ROOT="/conventional/"+OUTPUT
OBSERVABLES=("held_out_identity","held_out_geometry","independent_plates","correspondence","orientation","provenance")
METRICS={key:"G02/K01/ordinary-multiview/"+key for key in OBSERVABLES}
_FRAME_OPERATIONS={"character.geometry","character.deform","character.correspondence"}
_PINS=("namespace","revision","signedManifestChunk","closureDigest")
_ID=re.compile("[a-zA-Z0-9._-]{1,120}")
_POLICY={
    "maximumBodyAnchorErrorMetres":.1,"maximumRayAgreementMetres":.05,"maximumReprojectionPixels":12.,
    "maximumSurfaceTraceMetres":.05,"minimumSquaredStereoSine":1.,"minimumOccludingClearanceMetres":.25,
    "minimumRivalDistanceMarginMetres":1.,"minimumMeasuredPoseTravelMetres":1.,
}


def _id(value):
    return isinstance(value,str) and _ID.fullmatch(value) is not None


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _identity(value,namespace):
    return isinstance(value,str) and value.startswith(namespace+":") and len(value)>len(namespace)+1


def _producer(role,operation,stage,inputs):
    return {"id":stage,"kind":"request","file":role,"request":{"method":"nativeInvoke","operation":operation,"inputs":inputs}}


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def _validate_binding(binding):
    if (not isinstance(binding,dict) or set(binding)!={"sources","poses","semantics","orientation","constructionEvidence","policy"}
            or not isinstance(binding["sources"],dict) or set(binding["sources"])!={"character","rival","original"}):
        fail("actual ordinary K01, independent same-contract rival and signed raw original cohort are required")
    sources=binding["sources"]
    semantics=binding["semantics"]
    if (not isinstance(semantics,dict) or not 4<=len(semantics)<=32
            or any(not _id(identity) or not isinstance(record,dict) or set(record)!={"role","side"} or
                   not isinstance(record["role"],str) or not record["role"] or record["side"] not in ("left","right","centre")
                   for identity,record in semantics.items())):
        fail("held-out actual body requires four separately selected signed anatomy features and exact semantic side")
    for role,record in sources.items():
        fields=set(_PINS)|({"mesh","profileObject","frame","features","operations","canonicalForm","maximumEvidenceScanRecords"} if role!="original" else set())
        if (not isinstance(record,dict) or set(record)!=fields or not isinstance(record["namespace"],str) or not record["namespace"]
                or not all(_sha(record[n]) for n in _PINS[1:])):
            fail("one required immutable signed source lacks exact enrolled file identity")
        if role=="original":
            continue
        if (not _identity(record["mesh"],record["namespace"]) or not _identity(record["profileObject"],record["namespace"]) or not isinstance(record["frame"],str) or not record["frame"]
                or not isinstance(record["canonicalForm"],str) or not record["canonicalForm"]
                or type(record["maximumEvidenceScanRecords"]) is not int or not 1<=record["maximumEvidenceScanRecords"]<100000
                or not isinstance(record["features"],dict) or set(record["features"])!=set(semantics)
                or len(set(record["features"].values()))!=len(semantics)
                or not isinstance(record["operations"],dict) or set(record["operations"])!=_FRAME_OPERATIONS
                or any(not _identity(v,record["namespace"]) for v in (*record["features"].values(),*record["operations"].values()))):
            fail("ordinary Character/rival need their actual compatible owned mechanisms, metric anatomy and exact feature roster")
    if len({s["namespace"] for s in sources.values()})!=len(sources) or sources["character"]["canonicalForm"]==sources["rival"]["canonicalForm"]:
        fail("held-out anatomy requires independently distinct candidate, rival and original authority")
    policy=binding["policy"]
    if (not isinstance(policy,dict) or set(policy)!=set(_POLICY) or any(type(policy[k]) not in (int,float) or not math.isfinite(policy[k])
            or not 0<policy[k]<=lim for k,lim in _POLICY.items())
            or policy["minimumRivalDistanceMarginMetres"]<=policy["maximumRayAgreementMetres"]):
        fail("predeclared independent optical/error scope must discriminate genuinely different body candidates")
    orientation=binding["orientation"]
    if not isinstance(orientation,list) or not orientation or len(orientation)>len(semantics):
        fail("source originality must be tested by separately measured signed side orientation")
    pairs=set()
    for rel in orientation:
        if (not isinstance(rel,dict) or set(rel)!={"negative","positive","axis","minimumMetres"}
                or rel["negative"] not in semantics or rel["positive"] not in semantics
                or semantics[rel["negative"]]["side"]!="left" or semantics[rel["positive"]]["side"]!="right"
                or type(rel["minimumMetres"]) not in (int,float) or not math.isfinite(rel["minimumMetres"])
                or not 0<rel["minimumMetres"]<=2.):
            fail("orientation witness must separate real independently enrolled left- and right-side roles")
        axis=vec(rel["axis"],3)
        if abs(math.sqrt(sum(float(x*x) for x in axis))-1)>1e-8:
            fail("independent canonical laterality requires a physical unit axis")
        pair=(rel["negative"],rel["positive"])
        if pair in pairs:
            fail("one left/right comparison cannot replace independently required orientations")
        pairs.add(pair)
    construction=binding["constructionEvidence"]
    if (not isinstance(construction,list) or not construction or any(not _sha(v) for v in construction)
            or len(set(construction))!=len(construction)):
        fail("proper held-out group cannot reuse pre-enrollment construction evidence")
    poses=binding["poses"]
    if not isinstance(poses,list) or not 2<=len(poses)<=8:
        fail("independent original photographs must expose multiple genuinely different held-out articulation states")
    raw_hashes=set()
    pose_ids=set()
    cameras=set()
    hidden=0
    for pose in poses:
        if (not isinstance(pose,dict) or set(pose)!={"id","transforms","views"} or not _id(pose["id"]) or pose["id"] in pose_ids
                or not isinstance(pose["transforms"],dict) or set(pose["transforms"])!={"character","rival"}
                or any(not isinstance(value,(dict,list)) or not value for value in pose["transforms"].values())
                or not isinstance(pose["views"],list) or not 3<=len(pose["views"])<=16):
            fail("each held-out pose needs independent native absolute source transforms and three calibrated raw views")
        pose_ids.add(pose["id"])
        held={key:0 for key in semantics}
        view_origins=set()
        for row in pose["views"]:
            if (not isinstance(row,dict) or set(row)!={"id","projection","markers","sha256","object","resource","maximumBytes","maximumPixels"}
                    or not _id(row["id"]) or (pose["id"],row["id"]) in cameras or not _sha(row["sha256"])
                    or row["sha256"] in raw_hashes or row["sha256"] in construction
                    or any(not _identity(row[k],sources["original"]["namespace"]) for k in ("object","resource"))
                    or not isinstance(row["markers"],dict) or set(row["markers"])!=set(semantics)
                    or any(type(row[k]) is not int or row[k]<=0 for k in ("maximumBytes","maximumPixels"))):
                fail("independent camera must reopen only a distinct signed held-out raw original and exact bounded marker plan")
            origin,_,_=projection(row["projection"])
            view_origins.add(origin)
            raw_hashes.add(row["sha256"])
            cameras.add((pose["id"],row["id"]))
            for name,marker in row["markers"].items():
                if (not isinstance(marker,dict) or set(marker)!={"visible","rectangle","rgba","minimumPixels","maximumPixels"}
                        or type(marker["visible"]) is not bool or not isinstance(marker["rectangle"],list) or len(marker["rectangle"])!=4
                        or any(type(v) is not int or v<0 for v in marker["rectangle"])
                        or not isinstance(marker["rgba"],list) or len(marker["rgba"])!=4
                        or any(not isinstance(span,list) or len(span)!=2 or
                               any(type(v) is not int or not 0<=v<=255 for v in span) or span[0]>span[1] for span in marker["rgba"])
                        or marker["rgba"][3][0]==0 or type(marker["minimumPixels"]) is not int or type(marker["maximumPixels"]) is not int
                        or not 0<marker["minimumPixels"]<=marker["maximumPixels"]):
                    fail("actual independent visible/hidden marker observations need exact bounded image neighborhoods")
                held[name]+=marker["visible"]
                hidden+=not marker["visible"]
        if len(view_origins)!=len(pose["views"]) or min(held.values())<2:
            fail("calibration must independently support two distinct visible source rays per selected semantic feature")
    if not hidden:
        fail("held-out geometry must deliberately include an actually occluded observed surface")
    return binding,len(raw_hashes)


def _native_request(binding):
    binding,count=_validate_binding(binding)
    sources=binding["sources"]
    stems=[]
    readers={}
    for role in ("character","rival"):
        source=sources[role]
        stems.append(_producer(role,"character.geometry","rest:"+role,{"mesh":source["mesh"]}))
        stems.append({"id":"identity:"+role,"kind":"request","file":role,"request":{"method":"nativeQuery",
            "kind":"objects","operation":"get","id":source["profileObject"],"limit":1}})
        stems.append({"id":"evidence:"+role,"kind":"request","file":role,"request":{"method":"nativeQuery",
            "kind":"objects","operation":"scan","limit":source["maximumEvidenceScanRecords"],
            "filter":{"op":"eq","left":{"path":"/type"},"right":{"literal":"evidence:source"}}}})
        for name,identity in sorted(source["features"].items()):
            stems.append(_producer(role,"character.correspondence","correspondence:"+role+":"+name,
                                    {"feature":identity,"representation":source["mesh"]}))
        for pose in binding["poses"]:
            stems.append(_producer(role,"character.deform","pose:"+role+":"+pose["id"],
                {"mesh":source["mesh"],"frame":source["frame"],"transforms":deepcopy(pose["transforms"][role])}))
    for pose in binding["poses"]:
        for camera in pose["views"]:
            stage="capture:"+pose["id"]+":"+camera["id"]
            stems.append({"id":stage,"kind":"request","file":"original","request":{
                "method":"nativeQuery","kind":"objects","operation":"get","id":camera["object"],"limit":1},
                "artifacts":[{"id":stage,"pointer":"/records/0/payload"}]})
            readers[stage]={"mediaTypes":["image/png"],"maximumFrames":1,"maximumPixels":camera["maximumPixels"],"maximumBytes":camera["maximumBytes"]}
    request={"wp04G02Geometry":deepcopy(binding),"wp04Qualification":SCHEMA,
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":sorted(sources),"steps":stems}},
        "outputObservations":{"candidate":readers}}
    return request,count


def compile_g02_geometry_qualification(*,binding,owner_policy,max_input_bytes):
    request,count=_native_request(binding)
    policy=binding["policy"]
    native_scope={role:{k:v[k] for k in _PINS} for role,v in binding["sources"].items()}
    admission={"scope":native_scope,"poses":len(binding["poses"]),"views":count,"roles":sorted(binding["semantics"]),
               "maximumError":policy["maximumBodyAnchorErrorMetres"],"minimumRival":policy["minimumRivalDistanceMarginMetres"],
               "constructionEvidence":sorted(binding["constructionEvidence"])}
    checks={
        "held_out_identity":[_assert("/actualMinimumRivalMarginMetres","greater-or-equal",truth="/minimumRival")],
        "held_out_geometry":[_assert("/actualMaximumAnchorErrorMetres","less-or-equal",truth="/maximumError"),
                             _assert("/actualPoseCount","equal",truth="/poses")],
        "independent_plates":[_assert("/actualIndependentlyDecodedCaptureCount","equal",truth="/views"),
                             _assert("/actualOccludedSourceTriangleRays","greater-or-equal",literal=1)],
        "correspondence":[_assert("/actualDistinctNativeRoles","equal",truth="/roles"),
                          _assert("/actualVisibleSourceTriangleRays","greater-or-equal",literal=8)],
        "orientation":[_assert("/actualOrientedPoseChecks","equal",truth="/poses")],
        "provenance":[_assert("/actualSignedScope","equal",truth="/scope"),
                      _assert("/actualConstructionEvidence","equal",truth="/constructionEvidence")],
    }
    independent=[]
    for key in OBSERVABLES:
        descriptor={"operation":"evaluation.measure/"+METRICS[key],"export_policy":deepcopy(owner_policy),
            "max_input_bytes":max_input_bytes,"specification":{
                "schema":"asterion.independent-measurement/1","metric":METRICS[key],"measure":"assertions","kind":"exact",
                "actual":ROOT,"truth":"/wp04G02GeometryAdmission","maximumElements":4096,"maximumChecks":len(checks[key]),
                "maximumLoss":0,"checks":checks[key],"observationScope":"Actual K01 signed poses and exact semantic source triangles compared to independently decoded physically calibrated held-out captures and a genuine conventional rival."}}
        compile_instrument(descriptor)
        independent.append(descriptor)
    return {"schema":SCHEMA,"independent_measurements":independent,"request":request,
            "truth":{"wp04G02GeometryTruth":deepcopy(binding),"wp04G02GeometryAdmission":admission}}


def validate_g02_geometry_request(request,frozen,truth):
    binding=request.get("wp04G02Geometry")
    if binding is None:
        if request.get("wp04Qualification")==SCHEMA or "wp04G02GeometryTruth" in truth:
            fail("claimed G02 held-out measurement has no frozen exact native proof")
        return None
    rebuilt,_=_native_request(binding)
    if (request.get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="K01" or frozen.get("gate")!="G02"
            or frozen.get("fixtures")!=[] or binding!=truth.get("wp04G02GeometryTruth")
            or any(rebuilt[name]!=request.get(name) for name in ("experiments","outputObservations"))):
        fail("frozen held-out trial has replaced or widened its actual ordinary K01 scope")
    return binding


def seal_g02_geometry_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(value,str) and value for value in (identity,independent_group,stratum)) or set(instruments)!=set(METRICS.values())):
        fail("every actual independent signed K01 cohort instrument and its protected source grouping must enroll")
    assignments={}
    for key,name in METRICS.items():
        entry=instruments[name]
        if not isinstance(entry,NativeIndependentInstrument) or entry.metric!=name:
            fail("exact native cohort evaluator is not enrolled with the owning measured result")
        assignments[key]={"identity":name,"owner":entry.owner,"revision":entry.revision,"kind":"exact"}
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"K01",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G02",fixtures=[],observables=list(OBSERVABLES),instruments=assignments,annexClauses=list(annex_clauses),
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def g02_geometry_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="K01" or frozen.get("gate")!="G02"
            or frozen.get("fixtures")!=[] or set(frozen.get("observables",()))!=set(OBSERVABLES)
            or any(frozen["instruments"].get(key,{}).get("identity")!=value for key,value in METRICS.items())
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        fail("metric bindings cannot turn one actual held-out body cohort into unrelated artist/interface acceptance")
    source=observed.conventional.get(OUTPUT)
    if not isinstance(source,dict):
        fail("actual independently decoded source character body cohort is missing")
    context={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]},
             "truth":{"wp04G02GeometryAdmission":task["truth"]["wp04G02GeometryAdmission"]}}
    return context,replace(observed,native_state={"files":observed.native_state["files"],
        "receiversBefore":observed.native_state["receiversBefore"],"receiversAfter":observed.native_state["receiversAfter"]},
        receipts=[],conventional={OUTPUT:source})
