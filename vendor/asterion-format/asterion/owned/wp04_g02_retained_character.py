"""Signed G02 direct frozen-body and sparse observed garment reuse by ordinary E03/E04."""
from collections import Counter
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math
import re
from pathlib import Path

from .character_reconstruction_native import METRIC_FROZEN_OPERATION,METRIC_FROZEN_SCHEMA,METRIC_SCENE_OPERATION
from .conformance import NativeIndependentInstrument,rational,reserved
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_continuous_observation import _project,fail
from .wp04_k01_measured_reuse import PINS

SCHEMA="asterion.wp04.g02-retained-geometry-and-garment/1"
OUTPUT="wp04-g02-retained-geometry-and-garment"
METRICS={v:"G02/K01/ordinary-retained-geometry-and-garment/"+v for v in ("isolated_equipment","correspondence","provenance")}
ROLES={"character","geometry","animation","original","conformance"}
EXECUTION_SCOPE="asterion.wp04.g02-retained-k01-clean-signed-consumers/1"
ELEMENT="character.element.measured"


def _sha(v):
    return isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v)


def _bound(v):
    return type(v) is int and 0<v<=2**31


def _own(v,pin):
    return isinstance(v,str) and v.startswith(pin["namespace"]+":")


def _ref(step,path):
    return {"observedStep":step,"pointer":path}


def _invocation(role,name,operation,inputs,artifacts=()):
    return {"id":name,"file":role,"kind":"request","request":{"method":"nativeInvoke","operation":operation,"inputs":inputs},
        **({"artifacts":list(artifacts)} if artifacts else {})}


def _recipe(binding):
    keys={"sources","attachments","configs","character","observer"}
    if not isinstance(binding,dict) or set(binding)!=keys:
        fail("G02 paired frozen body and retained garment require exact signed ordinary file roles")
    sources,config,char,policy=(binding[k] for k in ("sources","configs","character","observer"))
    if not isinstance(sources,dict) or set(sources)!=ROLES:
        fail("Only Character, two ordinary recipients, independent conformance and withheld originals belong in this cohort")
    for name,pin in sources.items():
        extra={"operation","mechanism","lease","card"} if name in ("geometry","animation") else set()
        if (not isinstance(pin,dict) or set(pin)!=set(PINS)|extra or not isinstance(pin["namespace"],str) or not pin["namespace"]
                or not all(_sha(pin[k]) for k in PINS[1:])):
            fail("Each G02 retained operation needs its actual independently resolved source manifest and closure")
        if extra and (not isinstance(pin["operation"],str) or not pin["operation"].startswith(
                "produce/from-character/" if name=="geometry" else "produce/spatial/") or
                not _own(pin["mechanism"],pin) or not isinstance(pin["lease"],str) or not pin["lease"]):
            fail("A generic or substituted operation cannot stand in for ordinary spatial K01 reuse")
    if len({row["namespace"] for row in sources.values()})!=len(ROLES) or sources["geometry"]["lease"]==sources["animation"]["lease"]:
        fail("The two consumers must hold distinct leases to the separate sovereign Character")
    owner=sources["character"]
    if (not isinstance(char,dict) or set(char)!={"profileObject","element","component","frozenDigest","riggedDigest","constructionMediaSha256"}
            or not all(_own(char[k],owner) for k in ("profileObject","element"))
            or not isinstance(char["component"],str) or not 0<len(char["component"])<=256
            or not all(_sha(char[k]) for k in ("frozenDigest","riggedDigest"))
            or not isinstance(char["constructionMediaSha256"],list) or not char["constructionMediaSha256"]
            or not all(_sha(v) for v in char["constructionMediaSha256"])):
        fail("Actual signed full native garment and separate frozen/rigged exact Character candidates are required")
    if (not isinstance(config,dict) or set(config)!={"frozen-geometry","frozen-animation","garment-geometry","garment-animation"}
            or not isinstance(binding["attachments"],dict) or set(binding["attachments"])!={"geometry","animation"}):
        fail("All four genuine ordinary frozen/sparse spatial paths must be authored for G02")
    required={"glb","apng","captures","maximumWorldErrorMetres","maximumMaterialError","minimumMotionMetres","maximumPhysicsExpressions"}
    if (not isinstance(policy,dict) or set(policy)!=required or not _bound(policy["maximumPhysicsExpressions"])
            or any(type(policy[k]) not in (int,float) or not math.isfinite(policy[k]) or not 0<policy[k]<=1.
                for k in ("maximumWorldErrorMetres","maximumMaterialError","minimumMotionMetres"))):
        fail("Actual compatible world, material and mechanical proof must have finite independent tolerances")
    for name,keys in (("glb",{"maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels"}),
                      ("apng",{"maximumBytes","maximumFrames","maximumPixels"})):
        if not isinstance(policy[name],dict) or set(policy[name])!=keys or not all(_bound(v) for v in policy[name].values()):
            fail("G02 actual conventional recipient decoders need exact independent source/resource bounds")
    readers={}
    steps=[_invocation("character","source-frozen",METRIC_FROZEN_OPERATION,{"request":{"candidateDigest":char["frozenDigest"]}}),
        _invocation("character","source-rigged",METRIC_SCENE_OPERATION,{"request":{"candidateDigest":char["riggedDigest"]}}),
        _invocation("character","source-full-element",ELEMENT,{"element":char["element"],"dimension":"3d"}),
        _invocation("character","source-sparse-element",ELEMENT,{"element":char["element"],"dimension":"3d-articulated-observed"})]
    for role in ("geometry","animation"):
        pin=sources[role];clip=binding["attachments"][role]
        if (not isinstance(clip,dict) or set(clip)!={"method","namespace","revision","manifestChunk","policy"} or clip["method"]!="clipAttach"
                or any(clip[k]!=owner[k] for k in PINS[:2]) or clip["manifestChunk"]!=owner["signedManifestChunk"]
                or not isinstance(clip["policy"],dict) or clip["policy"].get("activeLease")!=pin["lease"]
                or not isinstance(clip["policy"].get("bindings"),dict) or not {METRIC_FROZEN_OPERATION,METRIC_SCENE_OPERATION,ELEMENT}<=set(clip["policy"]["bindings"])):
            fail("Actual owner-approved signed offers for frozen, rigged and measured element must be clipped before production")
        for name in (METRIC_FROZEN_OPERATION,METRIC_SCENE_OPERATION,ELEMENT):
            admitted=clip["policy"]["bindings"][name]
            if (not isinstance(admitted,dict) or admitted.get("evaluatorNamespace")!=sources["conformance"]["namespace"]
                    or not isinstance(admitted.get("witness"),dict) or
                    admitted["witness"].get("evaluator_revision")!=sources["conformance"]["revision"]):
                fail("Actual suitable frozen/rigged/element compatibility must have the separately signed admitted conformance source")
        attach="clip-"+role
        steps.append({"id":attach,"file":role,"kind":"request","request":clip})
        prepare="prepare-"+role
        steps.append({"id":prepare,"file":role,"kind":"request","request":{"method":"derivativeAction","operation":"prepare",
            "object":pin["card"],"action":"produce","namespace":pin["namespace"],"revision":pin["revision"]}})
        live={key:_ref(attach,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}
        for mode in ("frozen","garment"):
            name=mode+"-"+role
            actual=config[name]
            fields={"seed","deterministic","instruction","offerPath"}|({"nativeDynamics","view"} if role=="animation" else set())
            if (not isinstance(actual,dict) or not {"seed","offerPath"}<=set(actual)<=fields or
                    not isinstance(actual["offerPath"],str) or re.fullmatch(r"/actionPrompt/cooperationSlots/[0-9]{1,2}/offers/[0-9]{1,3}",actual["offerPath"]) is None):
                fail("An unrelated native scene, conventional proxy or receiver learning input cannot replace retained Character state")
            inputs={k:v for k,v in actual.items() if k!="offerPath"}
            inputs["revision"]=pin["revision"]
            live_offer={**live,"binding":_ref(prepare,actual["offerPath"]+"/binding"),
                "operation":_ref(prepare,actual["offerPath"]+"/operation")}
            if mode=="frozen":
                inputs["nativeEditableCharacterScene"]=live_offer
            else:
                inputs["nativeCharacterScene"]=live_offer
                inputs["nativeCharacterElements"]={"schema":"asterion.e04-k01-native-element-selection/1",
                    "handle":{**live,"object":char["profileObject"]},"element":char["element"],"providerOperation":ELEMENT,
                    "dimension":"3d-articulated-observed","componentId":char["component"],
                    "bindingGeometryDigest":_ref("source-rigged","/result/bindingGeometryDigest")}
            if role=="animation":
                dynamics=actual.get("nativeDynamics")
                if (not isinstance(dynamics,dict) or not isinstance(dynamics.get("bindings"),list)
                        or not any(v.get("kind")==("component" if mode=="frozen" else "joint") for v in dynamics["bindings"])):
                    fail("Positive E04 cases must produce actual ordinary coordinate/rig motion without receiver learning")
                inputs.update(outputFormat="apng",playback="once")
            medium="model/gltf-binary" if role=="geometry" else "image/apng"
            reader=policy["glb"] if role=="geometry" else policy["apng"]
            readers[name]={**reader,"mediaTypes":[medium],**({"maximumPoses":1,"poses":[{}],"includeGeometry":True} if role=="geometry" else {})}
            steps.append(_invocation(role,name,pin["operation"],inputs,[{"id":name,"pointer":"/result/artifacts/0","kind":"inline-codec",
                "mediaTypes":[medium],"maximumBytes":reader["maximumBytes"]}]))
    sightings=policy["captures"];used=set();frames=set()
    if not isinstance(sightings,list) or not 2<=len(sightings)<=16:
        fail("Actual original garment in motion needs at least two independently signed original frame witnesses")
    for i,row in enumerate(sightings):
        fields={"object","resource","sha256","evidenceRoot","originalFace","renderFrame","probe","originalPixel","maximumBytes","maximumPixels","pointMetres"}
        if (not isinstance(row,dict) or set(row)!=fields or not all(_own(row[k],sources["original"]) for k in ("object","resource"))
                or not _sha(row["sha256"]) or not isinstance(row["evidenceRoot"],str) or not 0<len(row["evidenceRoot"])<=4096 or row["sha256"] in used
                or row["sha256"] in char["constructionMediaSha256"] or row["renderFrame"] in frames
                or any(type(row[k]) is not int or row[k]<0 for k in ("originalFace","renderFrame")) or row["renderFrame"]>=policy["apng"]["maximumFrames"]
                or not isinstance(row["probe"],str) or not row["probe"] or not all(_bound(row[k]) for k in ("maximumBytes","maximumPixels"))
                or not isinstance(row["originalPixel"],list) or len(row["originalPixel"])!=2
                or any(type(v) is not int or v<0 for v in row["originalPixel"])
                or not isinstance(row["pointMetres"],list) or len(row["pointMetres"])!=3
                or any(type(v) not in (int,float) or not math.isfinite(v) for v in row["pointMetres"])):
            fail("Actual signed original garment witness must freeze distinct scope, physical surface point, original face and held-out pixel")
        used.add(row["sha256"]);frames.add(row["renderFrame"])
        name="original-pose-"+str(i)
        readers[name]={"mediaTypes":["image/png"],"maximumFrames":1,"maximumPixels":row["maximumPixels"],"maximumBytes":row["maximumBytes"]}
        steps.append({"file":"original","id":name,"kind":"request","request":{"method":"nativeQuery","operation":"get","kind":"objects",
            "id":row["object"],"limit":1},"artifacts":[{"id":name,"pointer":"/records/0/payload"}]})
    return {"wp04Qualification":SCHEMA,"wp04G02RetainedCharacter":deepcopy(binding),"experiments":{"candidate":{
        "schema":"asterion.native-experiment/1","immutableReceivers":sorted(ROLES),"executionScope":EXECUTION_SCOPE,"steps":steps}},
        "outputObservations":{"candidate":readers}}


def admit_retained_character_reuse(experiment,fixed):
    """Permit the readonly witness required for exact signed invocation, never withheld originals or training."""
    if set(experiment.files)!=ROLES or set(fixed)!=ROLES or experiment.primary!="character":
        fail("G02 signed read-only conformance and raw withheld captures require separate exact roles")
    profiles={"character":"K01","geometry":"E03","animation":"E04"}
    if len(set(experiment.paths.values()))!=len(ROLES):
        fail("An original/conformance file cannot alias the production or canonical Character path")
    consumers={"geometry","animation"}
    mounts={(experiment.paths[role],experiment.revisions[role]) for role in ("character","conformance")}
    for role,file in experiment.files.items():
        opening=experiment.options[role]
        experiment.budget.charge(work=len(opening)+len(file.allowed_effects))
        dependencies=opening.get("dependencies",[])
        if ((role in profiles and file.profile!=profiles[role]) or file.profile=="E09"
                or file.allowed_effects!=({"clipAttach"} if role in consumers else set()) or file.operation_capabilities
                or any(opening.get(k) for k in ("edit","construct","publication","taskRuntime","signingKeyFile","inspectUntrusted"))
                or not isinstance(dependencies,list)):
            fail("G02 actual normal recipient cannot train or mutate a signed retained Character scope")
        if role not in consumers:
            if dependencies:fail("G02 source, conformance and withheld archives must open with distinct standalone media authority")
            continue
        if (len(dependencies)!=2 or any(not isinstance(dep,dict) or set(dep)!={"path","revision"}
                                       for dep in dependencies) or
                {(Path(dep["path"]).resolve(),dep["revision"]) for dep in dependencies}!=mounts):
            fail("G02 ordinary recipients mount only exact K01 and its readonly conformance, never withheld originals or E09")
    return {"schema":EXECUTION_SCOPE,"actualMountedDependencyRoles":sorted(consumers),
        "actualReadonlyConformanceRevision":experiment.revisions["conformance"]}


def _oriented(row):
    a,b,c=row
    return min((a,b,c),(b,c,a),(c,a,b))


def _raster_pixel(image,pixel):
    x,y=pixel
    if not 0<=x<image["width"] or not 0<=y<image["height"]:
        fail("Actual original/rendered garment probe left its admitted raster")
    i=(y*image["width"]+x)*4
    return tuple(image["rgba"][i:i+4])


def _material(materials,component,face):
    slots=component.get("faceMaterials")
    m=slots[face] if slots is not None else component["material"]
    return m if isinstance(m,dict) else materials[m]


def _rgb(material):
    gltf=material.get("gltf",material)
    return tuple(gltf.get("pbrMetallicRoughness",{}).get("baseColorFactor",material.get("base_color",material.get("baseColor",[1.]*4))))


def _compare_pose(output,rest,materials,name,expected_color,policy,budget):
    decoded=output["decoded"];doc=decoded["document"];pose,=decoded["poses"]
    xyz=rest["vertices"];faces=rest["triangles"]
    active=[p for p in pose["primitives"] if doc["nodes"][p["node"]].get("name")==name]
    if not active:
        fail("Ordinary E03 independently reopened GLB omitted the retained Character component")
    # Quantized comparison is fixed independently and applies to all actual
    # oriented triangles, not the producer's selected face/summary.
    q=policy["maximumWorldErrorMetres"]/4
    positions=lambda p:tuple(round(v/q) for v in p)
    expected=Counter()
    observed=Counter()
    for f,ids in enumerate(faces):
        budget.charge(work=48)
        color=_rgb(_material(materials,rest,f)) if expected_color else ()
        expected[(_oriented(tuple(positions(xyz[i]) for i in ids)),tuple(round(v/policy["maximumMaterialError"]) for v in color))]+=1
    for p in active:
        if p["mode"]!=4 or len(p["actualIndices"])%3:
            fail("Ordinary conventional Character is no longer an editable triangle surface")
        if expected_color and not p["skinJoints"]:
            fail("Actual partially articulated isolated conventional garment lost its independently owned skin")
        if not expected_color and (p["skinJoints"] or p["morphTargets"]):
            fail("Actual geometry-only conventional output acquired a fictitious skin or deformation surface")
        color=_rgb(doc["materials"][p["material"]]) if expected_color else ()
        values=p["actualPositions"];indices=p["actualIndices"]
        for from_ in range(0,len(indices),3):
            budget.charge(work=48)
            observed[(_oriented(tuple(positions(values[i]) for i in indices[from_:from_+3])),
                      tuple(round(v/policy["maximumMaterialError"]) for v in color))]+=1
    if observed!=expected:
        fail("Actual independently reopened Character geometry/material incidence differs from the clipped retained source")
    return sum(observed.values())


def observe_retained_character(native,records,binding,budget):
    sources=binding["sources"];char=binding["character"];policy=binding["observer"];steps=native["steps"]
    before=native["receiversBefore"]
    if (set(before)!=ROLES or before!=native["receiversAfter"] or
            native["executionScope"]["schema"]!=EXECUTION_SCOPE or native["executionScope"]["actualMountedDependencyRoles"]!=["animation","geometry"]
            or native["executionScope"]["actualReadonlyConformanceRevision"]!=sources["conformance"]["revision"]
            or any(before[role].get("authority")!="authorized-for-observation" or before[role].get("materialized") is not True
                or any(before[role].get(k)!=src[k] for k in PINS) for role,src in sources.items())):
        fail("G02 physical clean E03/E04 sessions or signed Character independently held-out ownership changed")
    frozen=steps["source-frozen"]["result"]["result"]
    rigged=steps["source-rigged"]["result"]["result"]
    plain=frozen["asset"]
    if (frozen["spatialSceneSource"]["schema"]!=METRIC_FROZEN_SCHEMA or frozen["spatialSceneSource"]["candidateDigest"]!=char["frozenDigest"]
            or plain["joints"]!=[] or plain["geometryProvenance"]["appearanceAcquired"] is not False
            or frozen["appearanceCoverage"]["independentlySupportedFaces"]!=0 or rigged["spatialSceneSource"]["candidateDigest"]!=char["riggedDigest"]):
        fail("Ordinary frozen geometry-only Character may not invent measured appearance or borrow unrelated rig authority")
    full=steps["source-full-element"]["result"]["result"]["native"]
    item=steps["source-sparse-element"]["result"]["result"]
    partial=item["native"];proof=item["rigAcquisition"];link=partial["originalArticulationCorrespondence"]
    faces,vertices=link["originalFaces"],link["originalVertices"]
    if (proof["state"]!="independently-observed-partial-element-skin" or proof["observedSurfaceScope"]["qualifiedArticulationRegionOnly"] is not True
            or proof["observedSurfaceScope"]["rigidRegionalFit"]["heldoutUsedForJointSelection"] is not False
            or proof["observedSurfaceScope"]["rigidRegionalFit"]["profile"]!="sparse-original-observed-rigid-garment-regions/v1"
            or item["receiverTrainingRequired"] is not False or item["bodyRequired"] is not False or len(set(faces))!=len(faces)
            or not 0<len(faces)<len(full["faces"]) or len(faces)!=len(partial["faces"]) or len(vertices)!=len(partial["vertices"])):
        fail("Actual authorized sparse articulated subset must remain bounded, separately owned and less than a complete inductive garment")
    fit_sources=proof["originalElementPoseEvidence"]
    if (not isinstance(fit_sources,list) or not fit_sources or
            not {entry["partition"] for entry in fit_sources}>={"fit","heldout"} or
            any(not _sha(entry["sourceMediaSha256"]) or not isinstance(entry["evidenceRoot"],str) or not entry["evidenceRoot"] or
                not isinstance(entry["captureLineage"],list) or not entry["captureLineage"] or
                not isinstance(entry["sourceWork"],str) or not entry["sourceWork"] for entry in fit_sources)):
        fail("Sparse articulation did not retain actual original pose evidence for both of its acquisition partitions")
    acquired_media={r["sourceMediaSha256"] for r in fit_sources}
    acquired_roots={r["evidenceRoot"] for r in fit_sources}
    acquired_ancestry={line for r in fit_sources for line in r["captureLineage"]}
    acquired_works={r["sourceWork"] for r in fit_sources}
    if (not acquired_media<=set(char["constructionMediaSha256"]) or
            any(row["sha256"] in acquired_media or row["evidenceRoot"] in acquired_roots for row in policy["captures"])):
        fail("Independent receiving pose evaluation reused actual native garment acquisition captures")
    if partial.get("sourceVertexAuthorityDenominator")!=full.get("sourceVertexAuthorityDenominator"):
        fail("Actual retained sparse garment changed its original rational vertex denominator")
    for field,original_ordinals in (("sourceVertexWeights",vertices),("sourceFaceAuthority",faces)):
        whole=full.get(field)
        kept=partial.get(field)
        if whole is not None:
            budget.charge(work=64*len(original_ordinals))
            if not isinstance(whole,list) or not isinstance(kept,list):
                fail("Actual retained sparse garment refinement lacks an exact original authority roster")
            if (len(kept)!=(len(original_ordinals) if whole else 0) or
                    any(type(i) is not int or not 0<=i<len(whole) or actual!=whole[i]
                        for i,actual in zip(original_ordinals,kept))):
                fail("Actual retained sparse garment refinement no longer traces exact original authority")
        elif kept is not None:
            fail("Actual retained sparse garment invented original refinement authority")
    for i,original in enumerate(vertices):
        if full["vertices"][original]!=partial["vertices"][i]:
            fail("Actual retained sparse garment vertex no longer refers to its original full element")
    for local,original in enumerate(faces):
        budget.charge(work=96)
        if ([vertices[i] for i in partial["faces"][local]]!=full["faces"][original] or
                _rgb(_material(partial.get("materials",[]),partial,local))!=_rgb(_material(full.get("materials",[]),full,original))):
            fail("Actual sparse skin changed original oriented face ordinal or intrinsic material lane")
    actual={}
    for name in ("frozen-geometry","frozen-animation","garment-geometry","garment-animation"):
        mode,role=name.split("-");pin=sources[role];result=steps[name]["result"];clip=steps["clip-"+role]["result"]
        if (any(result[k]!=pin[k] for k in ("namespace","revision","mechanism")) or
                clip["receiverUnchanged"] is not True or clip["lease"]!=pin["lease"] or records[name]["sha256"]!=result["result"]["artifacts"][0]["sha256"]):
            fail("Actual ordinary artifact was not produced by the exact untouched E03 or E04 using its scoped K01 clip")
        offer=steps["prepare-"+role]["result"]
        from .native_experiments import exact_pointer
        authored=exact_pointer(offer,binding["configs"][name]["offerPath"])
        if (authored["operation"]!=(METRIC_FROZEN_OPERATION if mode=="frozen" else METRIC_SCENE_OPERATION)
                or authored["profile"]!="K01" or authored["revision"]!=sources["character"]["revision"]):
            fail("Actual ordinary recipient choice selected a different retained source profile")
        leases=[r for r in result["dependencies"] if r["namespace"]==sources["character"]["namespace"] and r["revision"]==sources["character"]["revision"]
            and r["caller"]==pin["namespace"] and r["lease"]==clip["lease"]]
        if not any(r["operation"]==(METRIC_FROZEN_OPERATION if mode=="frozen" else METRIC_SCENE_OPERATION) for r in leases):
            fail("The ordinary receiver did not actually invoke its exact clipped K01 body operation")
        construction=next(v["payload"] for v in result["result"]["objects"] if v["id"]==result["result"]["construction"])
        received=construction["surfaceSourceAsset"] if role=="geometry" else construction["spatialRevision"]["restScene"]
        bind=received["nativeCharacterSource"]
        if bind["receiverTrainingRequired"] is not False or bind["revision"]!=sources["character"]["revision"] or (bind.get("diagnosticGeometryOnly") is True)!=(mode=="frozen"):
            fail("Receiver substituted trained, diagnostic or differently owned Character state")
        if mode=="frozen":
            if received["joints"]!=[] or received["materials"]!=plain["materials"] or received["components"]!=plain["components"]:
                fail("Actual untrained receiver altered geometry-only source or misrepresented diagnostic material")
        else:
            selected,=(v for v in received["components"] if v["id"]==char["component"])
            if (selected["originalArticulationCorrespondence"]!=link or selected["triangles"]!=partial["faces"]
                    or selected["vertices"]!=partial["vertices"] or selected["weights"]!=partial["weights"]
                    or any(selected.get(field)!=partial.get(field) for field in
                           ("sourceVertexWeights","sourceFaceAuthority","sourceVertexAuthorityDenominator"))
                    or received["joints"]!=rigged["nativeMesh"]["joints"]
                    or not any(r["operation"]==ELEMENT or r.get("selector")=="/payload/operations/"+ELEMENT for r in leases)):
                fail("Ordinary clipped sparse garment was flattened, altered, rebound to another skeleton or changed original face ownership")
            # Compare genuine receiving global skin slot identity to the source local bank, not its integer slot numbers.
            local=partial.get("skeleton",partial.get("joints"))
            owned=partial.get("joint_indices",partial.get("joints"))
            for a,b in zip(selected["joint_indices"],owned,strict=True):
                budget.charge(work=16)
                if [received["joints"][i]["id"] for i in a]!=[local[i]["id"] for i in b]:
                    fail("An actual accepted garment skin influence names a different original Character joint")
            for i in range(len(faces)):
                if _rgb(_material(received["materials"],selected,i))!=_rgb(_material(partial.get("materials",[]),partial,i)):
                    fail("Actual receiver changed the independently retained garment material face")
        actual[name]=(construction,received)
    with reserved(budget,(len(faces)+sum(len(v["triangles"]) for v in plain["components"]))*4096+32768):
        frozen_faces=sum(_compare_pose(records["frozen-geometry"],component,plain["materials"],component["id"],False,policy,budget)
            for component in plain["components"])
        render_pose,garment=actual["garment-animation"];_,g=actual["garment-geometry"]
        selected=next(v for v in g["components"] if v["id"]==char["component"])
        gear_faces=_compare_pose(records["garment-geometry"],selected,g["materials"],char["component"],True,policy,budget)
        samples=render_pose["samples"];metadata=render_pose["renderMetadata"]
        timeline=render_pose["scene"]["timeline"]
        clock=[rational(v) for v in timeline["times"]]
        mech=render_pose["mechanicalResult"]["collisionGeometry"]
        coordinate_path=timeline["coordinatePath"]
        if mech["sourceBindings"]!=coordinate_path["bindings"] or mech["positionUnit"]!="m":
            fail("Native renderer and mechanical trajectory do not share exact owned metric garment bind")
        positions=[]
        animation=records["garment-animation"]["decoded"]["frames"]
        elapsed=Fraction(0)
        for displayed,time in zip(animation,samples,strict=True):
            if elapsed!=rational(time):
                fail("Actual conventional APNG and signed native sample clocks differ")
            elapsed+=rational(displayed["duration"])
        if elapsed!=rational(timeline["duration"]):
            fail("Actual retained garment APNG changed its qualified whole time domain")
        original_faces=set()
        for i,w in enumerate(policy["captures"]):
            identity="original-pose-"+str(i);raw=records[identity]
            rec,=steps[identity]["result"]["records"];payload=rec["payload"];capture=payload["captureAuthority"]
            if (rec["id"]!=w["object"] or payload["resource"]!=w["resource"] or raw["sha256"]!=w["sha256"]
                    or any(raw[k]!=sources["original"][k] for k in PINS[:2]) or capture["partition"]!="heldout"
                    or capture["mediaSha256"]!=w["sha256"] or capture["evidenceRoot"]!=w["evidenceRoot"]
                    or capture["measurementState"]!="source-asserted-measured" or not isinstance(capture["sourceWork"],str)
                    or not capture["sourceWork"] or capture["sourceWork"] in acquired_works or
                    not isinstance(capture["captureLineage"],list) or not capture["captureLineage"]
                    or acquired_ancestry.intersection(capture["captureLineage"]) or not isinstance(capture["calibration"],dict)
                    or capture["calibration"]["frame"]!=garment["frame"] or capture["calibration"]["lengthUnit"]!="m"):
                fail("Actual withheld garment observation did not independently reopen the exact separately signed raw source and metric space")
            observations=[p for p in payload["observedSurfacePoints"] if p["originalFace"]==w["originalFace"] and p["pixel"]==w["originalPixel"]]
            if len(observations)!=1 or observations[0]["positionMetres"]!=w["pointMetres"]:
                fail("Actual original evidence differs from the sealed garment point and source face ordinal")
            frame=w["renderFrame"];phase=rational(samples[frame]);face=faces.index(w["originalFace"])
            probe,=(v for v in metadata[frame]["sampledSurfacePointObservation"]["points"] if v["id"]==w["probe"])
            if probe["component"]!=char["component"] or probe["triangle"]!=face or phase not in clock:
                fail("Actual native rendered garment and signed original are not bound to the same source face and solver key")
            match,=(v for v in mech["triangles"] if v["source"]["component"]==char["component"] and v["source"]["triangle"]==face)
            state=coordinate_path["states"][clock.index(phase)]["coordinates"]
            corners=[];left=[policy["maximumPhysicsExpressions"]]
            for j in match["vertices"]:
                corner=[]
                for axis in range(3):
                    origin,terms=_project(mech["vertices"][j]["position"],tuple(int(k==axis) for k in range(3)),len(state),left,budget)
                    corner.append(float(origin+sum(coeff*Fraction(state[idx]) for idx,coeff in terms.items())))
                corners.append(corner)
            native_corners=probe["orientedPosedWorldCornersMetres"]
            world=tuple(sum(a*p[k] for a,p in zip(probe["barycentric"],corners,strict=True)) for k in range(3))
            original,=raw["decoded"]["frames"]
            target_rgb=_rgb(_material(garment["materials"],next(v for v in garment["components"] if v["id"]==char["component"]),face))
            if (any(math.dist(a,b)>policy["maximumWorldErrorMetres"] for a,b in zip(corners,native_corners,strict=True))
                    or math.dist(world,probe["worldPositionMetres"])>policy["maximumWorldErrorMetres"]
                    or math.dist(world,w["pointMetres"])>policy["maximumWorldErrorMetres"]
                    or math.dist(target_rgb,probe["evaluatedLinearBaseColor"])>policy["maximumMaterialError"]
                    or _raster_pixel(animation[frame],probe["pixel"])!=tuple(probe["actualRgba"])
                    or _raster_pixel(original,w["originalPixel"])!=tuple(probe["actualRgba"])):
                fail("Actual E04 garment physics face, native projected material and independently decoded held-out playback disagree")
            positions.append(world);original_faces.add(w["originalFace"])
        if max(math.dist(positions[0],p) for p in positions)<policy["minimumMotionMetres"]:
            fail("Static garment cannot qualify actual ordinary held-out pose response")
        frozen_frames=records["frozen-animation"]["decoded"]["frames"]
        if len(frozen_frames)<2 or len({f["rgbaSha256"] for f in frozen_frames})<2:
            fail("Geometry-only retained Character must actually animate, not show one still diagnostic image")
    return {"actualFrozenConventionalFaces":frozen_faces,"actualObservedGarmentFaces":gear_faces,
        "actualPairedOriginalPoseCount":len(positions),"actualPairedOriginalFaces":sorted(original_faces),
        "actualCleanReceivers":2,"sourceRevision":sources["character"]["revision"]}


def compile_retained_character_qualification(*,binding,owner_policy,max_input_bytes):
    request=_recipe(binding)
    tests={"isolated_equipment":[{"actual":"/actualObservedGarmentFaces","relation":"greater-or-equal","literal":1}],
        "correspondence":[{"actual":"/actualPairedOriginalPoseCount","relation":"greater-or-equal","literal":2},
            {"actual":"/actualFrozenConventionalFaces","relation":"greater-or-equal","literal":1}],
        "provenance":[{"actual":"/actualCleanReceivers","relation":"equal","literal":2},
            {"actual":"/sourceRevision","relation":"equal","truth":"/sourceRevision"}]}
    instruments=[]
    for key,identity in METRICS.items():
        checks=tests[key]
        descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
                "actual":"/conventional/"+OUTPUT,"truth":"/wp04G02RetainedAdmission","maximumElements":4096,
                "maximumChecks":len(checks),"maximumLoss":0,"checks":checks,
                "observationScope":"Actual standalone Character shape and sparse held-out original garment roles reused without modifying native consumers."}}
        compile_instrument(descriptor);instruments.append(descriptor)
    return {"schema":SCHEMA,"request":request,"independent_measurements":instruments,"truth":{
        "wp04G02RetainedTruth":deepcopy(binding),"wp04G02RetainedAdmission":{"sourceRevision":binding["sources"]["character"]["revision"]}}}


def validate_retained_character_request(request,frozen,truth):
    binding=request.get("wp04G02RetainedCharacter")
    if binding is None:
        if request.get("wp04Qualification")==SCHEMA or "wp04G02RetainedTruth" in truth:fail("G02 retained-shape native scope was lost")
        return None
    expected=_recipe(binding)
    if (frozen.get("profile")!="K01" or frozen.get("gate")!="G02" or frozen.get("fixtures")!=[]
            or any(expected[k]!=request.get(k) for k in expected) or binding!=truth.get("wp04G02RetainedTruth")
            or truth.get("wp04G02RetainedAdmission")!={"sourceRevision":binding["sources"]["character"]["revision"]}):
        fail("Scoped ordinary independent G02 retained Character and sparse garment scope changed")
    return binding


def seal_retained_character_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    if (compiled["schema"]!=SCHEMA or set(instruments)!=set(METRICS.values()) or any(not isinstance(i,NativeIndependentInstrument)
            or i.metric!=m for m,i in instruments.items()) or not all(isinstance(v,str) and v for v in (identity,evidence,independent_group,stratum))):
        fail("Exact independent G02 signed scoped instruments and independent original allocation are required")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"K01",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G02",fixtures=[],observables=list(METRICS),annexClauses=list(annex_clauses),
        instruments={k:{"identity":name,"owner":instruments[name].owner,"revision":instruments[name].revision,"kind":"exact"} for k,name in METRICS.items()},
        requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def retained_character_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="K01" or frozen.get("gate")!="G02"
            or frozen.get("fixtures")!=[] or set(frozen.get("observables",()))!=set(METRICS) or
            any(frozen["instruments"].get(k,{}).get("identity")!=m for k,m in METRICS.items())):
        fail("A scoped retained garment G02 renderer cannot substitute broader Character source acceptance")
    summary=observed.conventional.get(OUTPUT)
    if not isinstance(summary,dict):
        fail("Actual independently decoded retained garment and measured geometry-only verification is absent")
    return {**task,"truth":{"wp04G02RetainedAdmission":task["truth"]["wp04G02RetainedAdmission"]},
        "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}},replace(
        observed,native_state={key:observed.native_state[key] for key in ("files","receiversBefore","receiversAfter")},receipts=[],
        conventional={OUTPUT:summary})
