"""Preregister normal full E03/E04 learned production for the WP04 part of G13.

This measures held-out task realization, exact loaded ownership and compatible
Motion reuse; it does not confer artistic quality, broader D26, or release.
"""
from copy import deepcopy
from dataclasses import replace
import math
from pathlib import Path
import re

from .conformance import NativeIndependentInstrument, rational
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator
from .wp04_g13_learned_observation import PINS
from .wp04_g13_learned_closure import _digest, fail


SCHEMA="asterion.wp04.g13-learned-domain-production/1"
OUTPUT="wp04-g13-learned-production"
_COMMON=("owned_programs","actual_parameters","authorized_lineage","portable_inference","receiver_unchanged","breadth")
def _observables(binding):
    return (*_COMMON,"new_compatible_knowledge" if "motion" in binding["sources"] else "all_unclipped_domains")
ROLE_MAP={"E03":{"structure"},"E04":{"spatial_scene","spatial_plan"}}
ID=re.compile(r"[a-zA-Z0-9._-]{1,120}")


def _identity(value,namespace):
    return isinstance(value,str) and value.startswith(namespace+":") and ID.fullmatch(value[len(namespace)+1:]) is not None


def _positive(value,limit=2**31):
    return type(value) is int and 0<value<=limit


def _metric(binding,key):
    style="compatible-motion" if "motion" in binding["sources"] else "unclipped"
    return f"G13/{binding['profile']}/ordinary-learned-domain/{style}/{key}"


def _reference(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _request(binding):
    if not isinstance(binding,dict) or set(binding)!={"profile","sources","learned","inputs","policy","codec","attachment","maximumInputBytes"}:
        fail("one exact protected ordinary E03 or E04 cohort definition is required")
    profile=binding["profile"]
    sources,learned,inputs,policy,codec=(binding[k] for k in ("sources","learned","inputs","policy","codec"))
    if (profile not in ROLE_MAP or not isinstance(sources,dict)
            or set(sources) not in ([{"producer","original"}] if profile=="E03" else
                                   [{"producer","original"},{"producer","original","motion","conformance"}])):
        fail("producer, original and any independently authored E04 Motion must have separate native owners")
    for role,source in sources.items():
        fields=set(PINS)|({"operation","mechanism"} if role=="producer" else {"captures"} if role=="original" else
            {"object","lease","operation","mechanism","drivers","verificationOperation","verificationMechanism"}
            if role=="motion" else set())
        if (not isinstance(source,dict) or set(source)!=fields or not isinstance(source["namespace"],str)
                or not source["namespace"] or any(not _digest(source[k]) for k in PINS[1:])):
            fail("exact immutable signed source identity is required")
    if any(len({s[k] for s in sources.values()})!=len(sources) for k in ("namespace","revision")):
        fail("production, independent original and unfamiliar Motion cannot share mutable authority")
    producer=sources["producer"]
    prefix="produce/" if profile=="E03" else "produce/spatial/"
    operation=producer["operation"]
    if (not isinstance(operation,str) or not operation.startswith(prefix) or not ID.fullmatch(operation[len(prefix):])
            or not _identity(producer["mechanism"],producer["namespace"]) or not isinstance(learned,dict)
            or set(learned)!=ROLE_MAP[profile] or len(set(learned.values()))!=len(learned)
            or any(not _identity(x,producer["namespace"]) for x in learned.values())):
        fail("qualification must use the ordinary producer and all of its actual owned learned branches")
    maxima=binding["maximumInputBytes"]
    if not isinstance(maxima,dict) or set(maxima)!={"producer",*learned} or any(not _positive(value) for value in maxima.values()):
        fail("exact native dispatcher input bounds are required for every operative model")
    if (not isinstance(inputs,dict) or not {"seed","instruction"}<=inputs.keys()<={"seed","instruction","view","deterministic"}
            or not isinstance(inputs["instruction"],str) or not inputs["instruction"].strip()
            or "view" in inputs and (profile!="E04" or not isinstance(inputs["view"],dict))):
        fail("native source cannot insert ready geometry, a temporal plan, or target evidence into ordinary generation")
    limits={"maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels"} if profile=="E03" else {"maximumBytes","maximumPixels"}
    if not isinstance(codec,dict) or set(codec)!=limits or any(not _positive(v) for v in codec.values()):
        fail("conventional independent decoding requires exact finite limits")
    common={"heldOutEvidenceRoots","minimumParameterBytes","maximumCalibratedError"}
    specific={"components","frame","minimumTriangles","maximumRayTests","trainingSourceGroups","novelEdit"} if profile=="E03" else {"minimumFrames","maximumFrames","minimumTravelPixels","phases"}
    if (not isinstance(policy,dict) or set(policy)!=common|specific or not _positive(policy["minimumParameterBytes"],2**45)
            or type(policy["maximumCalibratedError"]) not in (int,float) or not math.isfinite(policy["maximumCalibratedError"])
            or not 0<policy["maximumCalibratedError"]<=12 or not isinstance(policy["heldOutEvidenceRoots"],list)
            or not policy["heldOutEvidenceRoots"] or any(not _digest(v) for v in policy["heldOutEvidenceRoots"])
            or len(policy["heldOutEvidenceRoots"])!=len(set(policy["heldOutEvidenceRoots"]))):
        fail("independent accuracy, originality strata and learned parameter budget must be frozen")
    if profile=="E03":
        components=policy["components"]
        groups=policy["trainingSourceGroups"]
        if (not isinstance(components,list) or not 2<=len(components)<=64 or any(not isinstance(n,str) or not n for n in components)
                or len(set(components))!=len(components) or not _positive(policy["minimumTriangles"],codec["maximumTriangles"])
                or policy["minimumTriangles"]<len(components)*4 or not _positive(policy["maximumRayTests"])
                or not isinstance(policy["frame"],str) or not policy["frame"] or not isinstance(groups,list) or not groups
                or any(not isinstance(group,str) or not group for group in groups) or len(set(groups))!=len(groups)):
            fail("E03 needs preregistered editable component breadth and disjoint calibrated depth capture strata")
        edit=policy["novelEdit"]
        if (not isinstance(edit,dict) or set(edit)!={"component","node","translation","minimumChangeMetres"}
                or edit.get("component") not in components or type(edit["node"]) is not int or not 0<=edit["node"]<codec["maximumNodes"]
                or not isinstance(edit["translation"],list) or len(edit["translation"])!=3
                or any(type(v) not in (int,float) or not math.isfinite(v) for v in edit["translation"])
                or type(edit["minimumChangeMetres"]) not in (int,float) or not 0<edit["minimumChangeMetres"]<=10):
            fail("independent conventional observation must re-open and actually operate one distinct native part")
        media="model/gltf-binary"
        reader={**codec,"mediaTypes":[media],"poses":[{},{"overrides":{str(edit["node"]):{"translation":edit["translation"]}}}],
                "maximumPoses":2,"includeGeometry":True}
        original_media="application/json"
    else:
        if (not _positive(policy["maximumFrames"]) or not _positive(policy["minimumFrames"],policy["maximumFrames"])
                or policy["minimumFrames"]<4 or not _positive(policy["minimumTravelPixels"],1024)
                or not isinstance(policy["phases"],list) or not 4<=len(policy["phases"])<=policy["minimumFrames"]):
            fail("E04 needs multiple preregistered complete sequence phases")
        clocks=[]
        marker_count=None
        for row in policy["phases"]:
            if not isinstance(row,dict) or set(row)!={"time","markers"} or not isinstance(row["markers"],list) or not 2<=len(row["markers"])<=16:
                fail("an independently measured phase needs actual multi-body optical targets")
            clocks.append(rational(row["time"]))
            marker_count=len(row["markers"]) if marker_count is None else marker_count
            if len(row["markers"])!=marker_count:
                fail("distinct measured body tracks must keep their whole time correspondence")
            for marker in row["markers"]:
                if (not isinstance(marker,dict) or set(marker)!={"rectangle","rgba","minimumPixels","maximumPixels"}
                        or not isinstance(marker["rectangle"],list) or len(marker["rectangle"])!=4
                        or any(type(v) is not int or v<0 for v in marker["rectangle"])
                        or not isinstance(marker["rgba"],list) or len(marker["rgba"])!=4
                        or any(not isinstance(pair,list) or len(pair)!=2 or any(type(v) is not int for v in pair)
                               or not 0<=pair[0]<=pair[1]<=255 for pair in marker["rgba"])
                        or marker["rgba"][3][0]==0 or not _positive(marker["maximumPixels"],codec["maximumPixels"])
                        or not _positive(marker["minimumPixels"],marker["maximumPixels"])):
                    fail("actual color segmentation and marker sample count require bounded signed parameters")
        if clocks[0]!=0 or clocks!=sorted(set(clocks)):
            fail("held-out motion phases must be an exact ordered common clock")
        media="image/apng"
        original_media=media
        reader={**codec,"mediaTypes":[media],"maximumFrames":policy["maximumFrames"]}
    captures=sources["original"]["captures"]
    if not isinstance(captures,dict) or not (2 if profile=="E03" else 1)<=len(captures)<=8:
        fail("independently pinned original capture cohort is absent")
    seen=set()
    steps=[]
    readers={"producer-output":reader}
    actual=deepcopy(inputs)
    actual["revision"]=producer["revision"]
    if "motion" in sources:
        motion=sources["motion"]
        attach=binding["attachment"]
        if (not isinstance(attach,dict) or set(attach)!={"method","namespace","revision","manifestChunk","policy"}
                or attach["method"]!="clipAttach" or any(attach[k]!=motion[k] for k in PINS[:2])
                or attach["manifestChunk"]!=motion["signedManifestChunk"] or not isinstance(attach["policy"],dict)
                or attach["policy"].get("activeLease")!=motion["lease"] or not isinstance(motion["lease"],str) or not motion["lease"]
                or not all(isinstance(motion[k],str) and motion[k].startswith(prefix) for k,prefix in
                           (("operation","motion."),("verificationOperation","motion.verify-cycle")))
                or any(not _identity(motion[k],motion["namespace"]) for k in ("object","mechanism","verificationMechanism"))
                or not isinstance(motion["drivers"],list) or not motion["drivers"]
                or any(not isinstance(v,str) or not v for v in motion["drivers"]) or len(set(motion["drivers"]))!=len(motion["drivers"])):
            fail("E04 must use the actual separately signed unfamiliar live Motion scope and exact operational contract")
        if any(not _binding_evaluator(attach,motion[key],sources["conformance"])
               for key in ("operation","verificationOperation")):
            fail("unfamiliar Motion sampling and phase verification must pin independent signed conformance")
        steps += [{"id":"attach-motion","kind":"request","file":"producer","request":attach},
                  {"id":"motion-object","kind":"request","file":"motion","request":{"method":"nativeQuery",
                   "kind":"objects","operation":"get","id":motion["object"],"limit":1}}]
        pin={k:_reference("attach-motion","/"+k) for k in ("namespace","revision","lease","lease_epoch","generation")}
        actual.update(outputFormat="apng",playback="once",motionSources=[{**pin,"operation":motion["operation"],"drivers":motion["drivers"],
            "object":_reference("motion-object","/records/0/id"),"verification":{**pin,"operation":motion["verificationOperation"]}}])
    elif binding["attachment"] is not None:
        fail("unclipped acceptance cannot attach uploaded production inputs or target truth")
    elif profile=="E04":
        actual.update(outputFormat="apng",playback="once")
    for identity,item in sorted(captures.items()):
        extra={"rays"} if profile=="E03" else {"provenance"}
        if (not isinstance(identity,str) or not identity.startswith("original-") or not ID.fullmatch(identity)
                or not isinstance(item,dict) or set(item)!={"object","resource","sha256","maximumBytes","maximumPixels"}|extra
                or not _digest(item["sha256"]) or item["sha256"] in seen or any(not _positive(item[k]) for k in ("maximumBytes","maximumPixels"))
                or any(not _identity(item[k],sources["original"]["namespace"]) for k in ("object","resource"))):
            fail("each original conventional resource needs an exact distinct authenticated record and extent")
        seen.add(item["sha256"])
        if profile=="E03":
            if not isinstance(item["rays"],list) or not 4<=len(item["rays"])<=policy["maximumRayTests"]:
                fail("each independent camera requires multiple calibrated surface rays")
            pixels=set()
            for probe in item["rays"]:
                if (not isinstance(probe,dict) or set(probe)!={"pixel","component"} or probe["component"] not in components
                        or not isinstance(probe["pixel"],list) or len(probe["pixel"])!=2 or any(type(v) is not int or v<0 for v in probe["pixel"])
                        or tuple(probe["pixel"]) in pixels):
                    fail("held-out camera witnesses must address independently assigned actual surface roles")
                pixels.add(tuple(probe["pixel"]))
        else:
            sidecar=item["provenance"]
            if (not isinstance(sidecar,dict) or set(sidecar)!={"object","resource","sha256","maximumBytes"}
                    or not _digest(sidecar["sha256"]) or sidecar["sha256"] in seen or not _positive(sidecar["maximumBytes"],1<<20)
                    or any(not _identity(sidecar[k],sources["original"]["namespace"]) for k in ("object","resource"))):
                fail("held-out APNG needs its independently owned measured original capture partition, not a crop borrowed from training")
            seen.add(sidecar["sha256"])
            id_sidecar="evidence:"+identity
            steps.append({"id":id_sidecar,"kind":"request","file":"original","request":{"method":"nativeQuery",
                "kind":"objects","operation":"get","id":sidecar["object"],"limit":1},
                "artifacts":[{"id":id_sidecar,"pointer":"/records/0/payload"}]})
            readers[id_sidecar]={"mediaTypes":["application/json"],"maximumBytes":sidecar["maximumBytes"]}
        steps.append({"id":identity,"kind":"request","file":"original","request":{"method":"nativeQuery",
            "kind":"objects","operation":"get","id":item["object"],"limit":1},
            "artifacts":[{"id":identity,"pointer":"/records/0/payload"}]})
        readers[identity]={"mediaTypes":[original_media],"maximumBytes":item["maximumBytes"],"maximumPixels":item["maximumPixels"]}
        if profile=="E04":
            readers[identity]["maximumFrames"]=policy["maximumFrames"]
    invoke={"method":"nativeInvoke","operation":operation,"inputs":actual}
    audit={"kind":"g13LearnedClosure","file":"producer","operation":operation,"bindings":learned,"source":producer,"maximumInputBytes":maxima}
    steps.extend([{**audit,"id":"learned-before"},
        {"id":"produce","kind":"request","file":"producer","request":invoke,"artifacts":[{"id":"producer-output",
            "kind":"inline-codec","pointer":"/result/artifacts/0","mediaTypes":[media],"maximumBytes":codec["maximumBytes"]}]},
        {**audit,"id":"learned-after"}])
    return {"wp04Qualification":SCHEMA,"wp04G13Learned":deepcopy(binding),
            "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":sorted(sources),"steps":steps}},
            "outputObservations":{"candidate":readers}},invoke


def validate_g13_learned_host(session,binding):
    sources=binding["sources"]
    files=session.files
    clipped="motion" in sources
    if (session.primary!="producer" or set(files)!=set(sources)
            or files["producer"].profile!=binding["profile"]
            or (clipped and files["motion"].profile!="K06")):
        fail("exact producer, independent original and any unfamiliar Motion/conformance are required")
    paths={role:file.path.resolve(strict=True) for role,file in files.items()}
    if len(set(paths.values()))!=len(paths):
        fail("distinct signed learning qualification roles cannot share one physical file")
    for role,file in files.items():
        pin=sources[role]
        options=session.options[role]
        if ((file.namespace,file.revision)!=(pin["namespace"],pin["revision"])
                or file.operation_capabilities or any(options.get(k) for k in ("construct","signingKeyFile","taskRuntime","publication"))
                or (role!="producer" and (file.allowed_effects or options.get("edit") or options.get("dependencies")))):
            fail("learning qualification is limited to the exact immutable input and evidence owners")
    options=session.options["producer"]
    deps=options.get("dependencies",[])
    required={(paths[k],files[k].revision) for k in ("motion","conformance")} if clipped else set()
    if (files["producer"].allowed_effects!=(frozenset({"clipAttach"}) if clipped else frozenset())
            or bool(options.get("edit"))!=clipped or not isinstance(deps,list) or len(deps)!=len(required)
            or any(not isinstance(dep,dict) or not isinstance(dep.get("path"),str) for dep in deps)
            or {(Path(dep["path"]).resolve(strict=True),dep.get("revision")) for dep in deps}!=required):
        fail("ordinary producer may mount only the signed unfamiliar Motion and conformance, never held-out originals")


def compile_g13_learned_qualification(*,binding,owner_policy,max_input_bytes):
    request,_=_request(binding)
    profile=binding["profile"]
    policy=binding["policy"]
    admission={"scope":{role:{k:v[k] for k in PINS} for role,v in binding["sources"].items()},
               "minimumParameterBytes":policy["minimumParameterBytes"],"maximumError":policy["maximumCalibratedError"],
               "minimumComplexity":policy["minimumTriangles"] if profile=="E03" else policy["minimumFrames"]}
    def check(actual,relation,*,truth=None,literal=None):
        return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}
    admission["learnedRoles"]=sorted(binding["learned"])
    admission["captureCount"]=len(binding["sources"]["original"]["captures"])
    tests={
        "owned_programs":[check("/actualLearnerRoles","equal",truth="/learnedRoles")],
        "actual_parameters":[check("/actualParameterBytes","greater-or-equal",truth="/minimumParameterBytes")],
        "authorized_lineage":[check("/actualIndependentCaptureCount","equal",truth="/captureCount"),
                              check("/actualTotalDistinctAcquisitionEvidence","greater-or-equal",literal=1)],
        "portable_inference":[check("/actualWorstCalibratedError","less-or-equal",truth="/maximumError"),
                              check("/actualHeldOutObservations","greater-or-equal",literal=8)],
        "receiver_unchanged":[check("/actualImmutableScope","equal",truth="/scope")],
        "breadth":[check("/actualCandidateComplexity","greater-or-equal",truth="/minimumComplexity")],
    }
    if profile=="E03":
        tests["all_unclipped_domains"]=[check("/actualEditableGeometryObserved","equal",literal=True),
                                        check("/actualWorstCalibratedError","less-or-equal",truth="/maximumError")]
    elif "motion" in binding["sources"]:
        admission["unfamiliarMotionRevision"]=binding["sources"]["motion"]["revision"]
        tests["new_compatible_knowledge"]=[check("/actualUnfamiliarMotionRevision","equal",truth="/unfamiliarMotionRevision"),
                                            check("/actualWorstCalibratedError","less-or-equal",truth="/maximumError")]
    else:
        tests["all_unclipped_domains"]=[check("/actualUnclippedTimeline","equal",literal=True),
                                        check("/actualWorstCalibratedError","less-or-equal",truth="/maximumError")]
    instruments=[]
    for key in _observables(binding):
        metric=_metric(binding,key)
        descriptor={"operation":"evaluation.measure/"+metric,"export_policy":deepcopy(owner_policy),
                    "max_input_bytes":max_input_bytes,"specification":{
                        "schema":"asterion.independent-measurement/1","metric":metric,"measure":"assertions","kind":"exact",
                        "actual":"/conventional/"+OUTPUT,"truth":"/wp04G13LearnedAdmission","maximumElements":4096,
                        "maximumChecks":len(tests[key]),"maximumLoss":0,"checks":tests[key],
                        "observationScope":"Independent calibrated original held-out geometry or trajectory, actual conventional production and exact learned ownership; not aesthetic judgments."}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    return {"schema":SCHEMA,"independent_measurements":instruments,"request":request,
            "truth":{"wp04G13LearnedTruth":deepcopy(binding),"wp04G13LearnedAdmission":admission}}


def validate_g13_learned_request(request,frozen,truth):
    binding=request.get("wp04G13Learned")
    if binding is None:
        if request.get("wp04Qualification")==SCHEMA or "wp04G13LearnedTruth" in truth:
            fail("G13 learned production claim has no signed protected held-out sequence")
        return None
    rebuilt,actual=_request(binding)
    if (request.get("wp04Qualification")!=SCHEMA or frozen.get("profile")!=binding["profile"] or frozen.get("gate")!="G13"
            or frozen.get("fixtures")!=[] or binding!=truth.get("wp04G13LearnedTruth")
            or any(request.get(k)!=rebuilt[k] for k in ("experiments","outputObservations"))):
        fail("actual held-out recipe differs from the signed normal production observation")
    return {**binding,"actualRequest":actual}


def seal_g13_learned_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    binding=compiled["request"]["wp04G13Learned"]
    profile=binding["profile"]
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(v,str) and v for v in (identity,independent_group,stratum))
            or set(instruments)!={_metric(binding,key) for key in _observables(binding)}):
        fail("exact independently signed G13 instruments and frozen source cohort are required")
    assignments={}
    for key in _observables(binding):
        name=_metric(binding,key)
        entry=instruments[name]
        if not isinstance(entry,NativeIndependentInstrument) or entry.metric!=name:
            fail("ordinary G13 independent metric belongs to another operative authority")
        assignments[key]={"identity":name,"owner":entry.owner,"revision":entry.revision,"kind":"exact"}
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":profile,
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G13",fixtures=[],observables=list(_observables(binding)),instruments=assignments,annexClauses=list(annex_clauses),
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def g13_learned_measurement_input(task,frozen,observed):
    profile=task["profile"]
    binding=task["request"]["wp04G13Learned"]
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!=profile or frozen.get("gate")!="G13"
            or frozen.get("fixtures")!=[] or set(frozen.get("observables",()))!=set(_observables(binding))
            or any(frozen["instruments"].get(key,{}).get("identity")!=_metric(binding,key) for key in _observables(binding))
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        fail("limited G13 operative observations are not complete G13 or D26 acceptance")
    source=observed.conventional.get(OUTPUT)
    if not isinstance(source,dict):
        fail("actual independent learned output observation is missing")
    # Keep whole verified weights/provenance in the qualification evidence; the
    # actual independent native predicate needs only its projected observables.
    small={key:value for key,value in source.items() if key not in {"actualLearnedPrograms"}}
    return {**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
            "fullTruthDigest":frozen["truthDigest"]},"truth":{"wp04G13LearnedAdmission":task["truth"]["wp04G13LearnedAdmission"]}},replace(
                observed,native_state={"files":observed.native_state["files"],
                "receiversBefore":observed.native_state["receiversBefore"],"receiversAfter":observed.native_state["receiversAfter"]},
                receipts=[],conventional={OUTPUT:small})
