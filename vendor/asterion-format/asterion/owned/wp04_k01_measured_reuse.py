"""Future normal E09-created K01, ordinary E03/E04 and disjoint conventional observations."""
from copy import deepcopy
from dataclasses import replace
import math
from pathlib import Path

from .character_reconstruction_native import METRIC_OPERATION, METRIC_SCENE_OPERATION, METRIC_SCENE_SCHEMA
from .conformance import NativeIndependentInstrument, rational, reserved
from .contracts import digest
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer, resolve_observed
from .wp04_depth_observation import _pixel, intersect, projection, vec
from .wp04_g02_geometry_observation import _marker
from .wp04_k01_measured_candidate import _sha,fail


SCHEMA="asterion.wp04.g11-measured-character-reuse/1"
EXECUTION_SCOPE="asterion.wp04.measured-k01-self-owned-consumers/1"
OUTPUT="wp04-g11-measured-native-character-reuse"
PINS=("namespace","revision","signedManifestChunk","closureDigest")
OBSERVABLES=("all_sixteen_reconstruction","analytic_mechanisms","honest_entry_status")
DEFAULT_SOURCES={"character","geometry","animation","original"}


def _metric(key):
    return "G11/K01/measured-native-reuse/"+key


def _owned(value,namespace):
    return isinstance(value,str) and value.startswith(namespace+":") and len(value)>len(namespace)+1


def _bounded(v):
    return type(v) is int and 0<v<=2**31


def _reference(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _calibration_marker(row):
    return (isinstance(row,dict) and set(row)=={"rectangle","rgba","minimumPixels","maximumPixels"}
        and isinstance(row["rectangle"],list) and len(row["rectangle"])==4 and all(type(v) is int and v>=0 for v in row["rectangle"])
        and isinstance(row["rgba"],list) and len(row["rgba"])==4 and all(isinstance(pair,list) and len(pair)==2
            and all(type(v) is int for v in pair) and 0<=pair[0]<=pair[1]<=255 for pair in row["rgba"])
        and row["rgba"][3][0]>0 and _bounded(row["minimumPixels"]) and _bounded(row["maximumPixels"])
        and row["minimumPixels"]<=row["maximumPixels"])


def _build(binding):
    if not isinstance(binding,dict) or set(binding)!={"enrollment","sources","attachments","requests","observation"}:
        fail("the exact source preparation and original conventional qualification must enroll together")
    enrolled,sources,attachments,request,observed=(binding[k] for k in ("enrollment","sources","attachments","requests","observation"))
    if (not isinstance(enrolled,dict) or set(enrolled)!=set(PINS)|{"object","candidateSha256","creatorNamespace","creatorRevision",
            "fitOperation","fitMechanism","fitEnvelopeDigest","fitValueDigest","mount","sourceRoots","originalHeldOutRoots","fittedOriginalSha256","originalHeldOutSha256","readerMechanism","fitReaderMechanism"}
            or not all(_sha(enrolled[k]) for k in (*PINS[1:],"fitEnvelopeDigest","fitValueDigest","creatorRevision","candidateSha256"))
            or not str(enrolled["fitOperation"]).startswith("reconstruct/native/K01/")
            or not _owned(enrolled["fitMechanism"],enrolled["creatorNamespace"]) or not _owned(enrolled["object"],enrolled["namespace"])):
        fail("an actual independently prepared newly signed E09 K01 candidate is required")
    for role in ("sourceRoots","originalHeldOutRoots","fittedOriginalSha256","originalHeldOutSha256"):
        if (not isinstance(enrolled[role],list) or len(enrolled[role])<2 or not all(map(_sha,enrolled[role]))
                or len(set(enrolled[role]))!=len(enrolled[role])):
            fail("actual distinct fitted and retained held-out original evidence must be frozen")
    if (set(enrolled["sourceRoots"]+enrolled["fittedOriginalSha256"])&set(enrolled["originalHeldOutRoots"]+enrolled["originalHeldOutSha256"])):
        fail("independent conventional acceptance cannot reuse E09 acquisition originals")
    mount=enrolled["mount"]
    if (not isinstance(mount,dict) or set(mount)!={"object","schema","operation","candidateDigest","bindingGeometryDigest","rigCatalogDigest","requiresExactClippedRevision"}
            or mount["schema"]!=METRIC_SCENE_SCHEMA or mount["operation"]!=METRIC_SCENE_OPERATION
            or not _owned(mount["object"],enrolled["namespace"]) or mount["requiresExactClippedRevision"] is not True
            or not all(_sha(mount[k]) for k in ("candidateDigest","bindingGeometryDigest","rigCatalogDigest"))):
        fail("reconstructed/edited image-only alternatives cannot substitute the specific E09 measured-body signed rig and material")
    if not isinstance(sources,dict) or set(sources)!=DEFAULT_SOURCES:
        fail("actual E03, E04, K01 and independently held-out originals need closed standalone host scope")
    for role,src in sources.items():
        fields=set(PINS)|({"readerMechanism","fitReaderMechanism"} if role=="character" else
                         {"operation","mechanism","lease"} if role!="original" else set())
        if (not isinstance(src,dict) or set(src)!=fields or not isinstance(src["namespace"],str) or not src["namespace"]
                or not all(_sha(src[k]) for k in PINS[1:]) or any(not _owned(src[k],src["namespace"]) for k in fields if "Mechanism" in k or k=="mechanism")):
            fail("one standalone signed source revision or exact ordinary mechanism cannot be resolved")
    if (len({src["namespace"] for src in sources.values()})!=len(sources) or enrolled["creatorNamespace"] in {s["namespace"] for s in sources.values()}
            or any(sources["character"][k]!=enrolled[k] for k in (*PINS,"readerMechanism","fitReaderMechanism"))
            or not str(sources["geometry"]["operation"]).startswith("produce/from-character/")
            or not str(sources["animation"]["operation"]).startswith("produce/spatial/")):
        fail("direct recipient trial must run actual ordinary E03/E04 with E09 physically absent from its declared sources")
    if not isinstance(request,dict) or set(request)!={"geometry","animation"} or not isinstance(attachments,dict) or set(attachments)!=set(request):
        fail("both ordinary production calls must be exactly authorized")
    char=sources["character"]
    steps=[{"id":"self-closure","kind":"closure","file":"character"},
        {"id":"fitted","kind":"request","file":"character","request":{"method":"nativeInvoke","operation":METRIC_OPERATION,"inputs":{"request":{}}}},
        {"id":"measured","kind":"request","file":"character","request":{"method":"nativeInvoke","operation":METRIC_SCENE_OPERATION,
            "inputs":{"request":{"candidateDigest":mount["candidateDigest"]}}}}]
    calls={}
    for output in ("geometry","animation"):
        src=sources[output]
        clip=attachments[output]
        if (not isinstance(src["lease"],str) or not src["lease"] or not isinstance(clip,dict)
                or set(clip)!={"method","namespace","revision","manifestChunk","policy"} or clip["method"]!="clipAttach"
                or any(clip[k]!=char[k] for k in PINS[:2]) or clip["manifestChunk"]!=char["signedManifestChunk"]
                or not isinstance(clip["policy"],dict) or clip["policy"].get("activeLease")!=src["lease"]):
            fail("a recipient must actually attach the same exact signed acquired K01 with its distinct active authorization")
        step="clip-"+output
        steps.append({"id":step,"kind":"request","file":output,"request":clip})
        inputs=deepcopy(request[output])
        allowed={"instruction","seed","deterministic"}|({"nativeDynamics","view"} if output=="animation" else set())
        if (not isinstance(inputs,dict) or not {"seed"}<=set(inputs)<=allowed):
            fail("a conventional proxy, alternate scene or receiver retraining stays outside ordinary measured K01 reuse")
        if output=="animation":
            dynamics=inputs.get("nativeDynamics")
            if (not isinstance(dynamics,dict) or not isinstance(dynamics.get("bindings"),list)
                    or not any(row.get("kind")=="joint" and row.get("frame")=="local" for row in dynamics["bindings"])):
                fail("E04 must actually animate the attached original K01 rig, not merely show a static captured body")
            inputs.update(outputFormat="apng",playback="once")
        inputs["revision"]=src["revision"]
        handle={k:_reference(step,"/"+k) for k in ("namespace","revision","lease","lease_epoch","generation")}
        handle["object"]=_reference("measured","/result/spatialSceneSource/handle/object")
        inputs["nativeCharacterScene"]={"schema":METRIC_SCENE_SCHEMA,"handle":handle,
            **{k:_reference("measured","/result/spatialSceneSource/"+k) for k in ("candidateDigest","bindingGeometryDigest","rigCatalogDigest")}}
        calls[output]={"method":"nativeInvoke","operation":src["operation"],"inputs":inputs}
    if sources["geometry"]["lease"]==sources["animation"]["lease"]:
        fail("the two independent recipients need their own actual K01 lease")
    obs_keys={"depthOriginals","opticalOriginals","maximumDepthSigmas","maximumPixelError","minimumMotionPixels","glb","apng"}
    if (not isinstance(observed,dict) or set(observed)!=obs_keys or
            any(type(observed[k]) not in (int,float) or not math.isfinite(observed[k]) or not 0<observed[k]<=64
            for k in ("maximumDepthSigmas","maximumPixelError","minimumMotionPixels"))):
        fail("held-out measurements need bounded independently authorized actual depth and optical scopes")
    glb,apng=observed["glb"],observed["apng"]
    if (not isinstance(glb,dict) or set(glb)!={"maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels","maximumRayTests"}
            or not isinstance(apng,dict) or set(apng)!={"maximumBytes","maximumFrames","maximumPixels"}
            or any(not _bounded(v) for v in (*glb.values(),*apng.values())) or apng["maximumFrames"]<2):
        fail("ordinary 3D and Animation conventional decoders require protected aggregate extents")
    readers={"geometry-output":{**{k:v for k,v in glb.items() if k!="maximumRayTests"},"mediaTypes":["model/gltf-binary"],
                 "maximumPoses":1,"poses":[{}],"includeGeometry":True},
             "animation-output":{**apng,"mediaTypes":["image/apng"]}}
    for role,mime in (("geometry","model/gltf-binary"),("animation","image/apng")):
        steps.append({"id":role,"kind":"request","file":role,"request":calls[role],
            "artifacts":[{"id":role+"-output","kind":"inline-codec","pointer":"/result/artifacts/0",
                          "mediaTypes":[mime],"maximumBytes":readers[role+"-output"]["maximumBytes"]}]})
    paths=observed["depthOriginals"],observed["opticalOriginals"]
    seen=set()
    roots=set()
    phase_to_marker_count={}
    for medium,captures in zip(("depth","optical"),paths,strict=True):
        if not isinstance(captures,list) or not 2<=len(captures)<=16:
            fail("actual held-out calibration requires multiple independent captures per consumer")
        for index,item in enumerate(captures):
            key=medium+"-"+str(index)
            all_fields={"object","resource","sha256","evidenceRoot","maximumBytes","maximumPixels"}|({"rays","frame"} if medium=="depth" else {"time","markers"})
            original=sources["original"]
            if (not isinstance(item,dict) or set(item)!=all_fields or not _sha(item["sha256"]) or item["sha256"] in seen
                    or item["evidenceRoot"] not in enrolled["originalHeldOutRoots"] or item["evidenceRoot"] in enrolled["sourceRoots"]
                    or item["sha256"] in enrolled["fittedOriginalSha256"]
                    or any(not _owned(item[k],original["namespace"]) for k in ("object","resource"))
                    or any(not _bounded(item[k]) for k in ("maximumBytes","maximumPixels"))):
                fail("the exact distinct signed held-out media and raw artifact authority are independently required")
            seen.add(item["sha256"])
            roots.add(item["evidenceRoot"])
            if medium=="depth":
                if (not isinstance(item["frame"],str) or not item["frame"] or not isinstance(item["rays"],list)
                        or not 4<=len(item["rays"])<=64
                        or any(not isinstance(pixel,list) or len(pixel)!=2 or any(type(v) is not int or v<0 for v in pixel) for pixel in item["rays"])
                        or len({tuple(p) for p in item["rays"]})!=len(item["rays"])):
                    fail("depth scope needs independently measured original rays in the acquired metric coordinate frame")
                readers[key]={"mediaTypes":["application/json"],"maximumBytes":item["maximumBytes"]}
            else:
                phase=rational(item["time"])
                markers=item["markers"]
                if (phase<0 or phase in phase_to_marker_count or not isinstance(markers,list) or not 2<=len(markers)<=16
                        or any(not _calibration_marker(mark) for mark in markers)):
                    fail("actual independent optical captures need different phases and bounded original matched surface marker scopes")
                phase_to_marker_count[phase]=len(markers)
                readers[key]={"mediaTypes":["image/png"],"maximumBytes":item["maximumBytes"],"maximumPixels":item["maximumPixels"],"maximumFrames":1}
            steps.append({"id":key,"kind":"request","file":"original","request":{"method":"nativeQuery","operation":"get","kind":"objects","id":item["object"],"limit":1},
                "artifacts":[{"id":key,"pointer":"/records/0/payload"}]})
    if 0 not in phase_to_marker_count or len(set(phase_to_marker_count.values()))!=1 or roots!=set(enrolled["originalHeldOutRoots"]) or seen!=set(enrolled["originalHeldOutSha256"]):
        fail("exact original evidence group or independent physical optical marker clock changed")
    return {"wp04Qualification":SCHEMA,"wp04MeasuredK01Reuse":deepcopy(binding),
            "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":sorted(DEFAULT_SOURCES),
                                         "executionScope":EXECUTION_SCOPE,"steps":steps}},
            "outputObservations":{"candidate":readers}},calls


def _original(native,records,binding,item,identity):
    output=records[identity]
    pinned=binding["sources"]["original"]
    actual=exact_pointer(native["steps"][identity]["result"],"/records/0")
    capture=actual["payload"].get("captureAuthority")
    if (output["namespace"]!=pinned["namespace"] or output["revision"]!=pinned["revision"] or output["sha256"]!=item["sha256"]
            or actual["id"]!=item["object"] or actual["payload"]["resource"]!=item["resource"]
            or not isinstance(capture,dict) or capture.get("evidenceRoot")!=item["evidenceRoot"] or capture.get("mediaSha256")!=item["sha256"]
            or capture.get("partition")!="heldout" or capture.get("measurementState")!="source-asserted-measured"
            or not isinstance(capture.get("sourceWork"),str) or not capture["sourceWork"] or not capture.get("calibration")):
        fail("actual held-out original output is not the enrolled signed calibrated authority")
    return output,capture["sourceWork"]


def measured_reuse_frame_projection(binding,budget):
    """Decode every actual animation frame but retain only predeclared optical phases."""
    from contextlib import contextmanager
    desired={rational(row["time"]):row["markers"] for row in binding["observation"]["opticalOriginals"]}
    def select(identity,_):
        if identity!="animation-output":
            return None
        @contextmanager
        def manager():
            now=rational([0,1])
            def observe(_,frame):
                nonlocal now
                at=now
                now+=rational(frame["duration"])
                chosen=desired.get(at)
                marks=None
                if chosen is not None:
                    marks=tuple(_marker({"mediaType":"image/png","decoded":{"frames":[frame]}},row,budget,visible=True) for row in chosen)
                return {"width":frame["width"],"height":frame["height"],"pixelSha256":frame["rgbaSha256"],
                    "duration":frame["duration"],"markerCentres":None if marks is None else [
                        [[v.numerator,v.denominator] for v in marker] for marker in marks]}
            yield observe
        return manager()
    return select


def _depth(native,records,binding,budget):
    conventional=records["geometry-output"]["decoded"]
    document=conventional["document"]
    pose,=conventional["poses"]
    bank=pose["primitives"]
    if (not isinstance(document.get("skins"),list) or not document["skins"] or not pose.get("triangles")
            or not any("JOINTS_0" in p.get("attributes",{}) and "WEIGHTS_0" in p.get("attributes",{})
                       for row in document["meshes"] for p in row["primitives"])
            or not conventional.get("materials")):
        fail("ordinary E03 conventional reopening lost the original editable signed rig or material population")
    if any(row.get("mode")!=4 for row in bank):
        fail("actual signed K01 model requires reopened finite editable triangles, not a preview")
    case=binding["observation"]
    origins=set()
    pairs=tests=0
    max_error=0.
    with reserved(budget,pose["triangles"]*4096+pose["vertices"]*512+8192):
        triangles=[]
        for row in bank:
            positions=[vec(v,3) for v in row["actualPositions"]]
            indices=row["actualIndices"]
            for i in range(0,len(indices),3):
                budget.charge(work=64)
                triangles.append(tuple(positions[j] for j in indices[i:i+3]))
        for i,item in enumerate(case["depthOriginals"]):
            output,_=_original(native,records,binding,item,"depth-"+str(i))
            raw=output["decoded"]["value"]
            if (raw.get("schema")!="asterion.depth-observations/1" or raw.get("frame")!=item["frame"]
                    or raw.get("lengthUnit")!="m" or raw.get("imageOrigin")!="top-left-pixel-centers"
                    or raw.get("depthConvention")!="projective-denominator" or not raw.get("calibration")
                    or raw.get("measurementState")!="source-asserted-measured" or raw.get("independentPartition",{}).get("role")!="heldout"):
                fail("actual E03 source comparison needs independently measured metric held-out cameras")
            origin,inverse,_=projection(raw.get("projection"))
            origins.add(origin)
            for pixel in item["rays"]:
                target,sigma=_pixel(raw,pixel,item["maximumPixels"])
                heading=inverse((*pixel,1))
                first=None
                for triangle in triangles:
                    tests+=1
                    budget.charge(work=512)
                    if tests>case["glb"]["maximumRayTests"]:
                        fail("bounded independent E03 first-surface readback exhausted its declared work")
                    hit=intersect(origin,heading,triangle)
                    if hit is not None and (first is None or hit<first):
                        first=hit
                if first is None:
                    fail("actual conventional K01 GLB lost the captured held-out surface")
                pairs+=1
                max_error=max(max_error,float(abs(first-target)/sigma))
    if len(origins)!=len(case["depthOriginals"]):
        fail("independent E03 metric witnesses repeat an identical actual camera")
    return {"actualReopenedRig":True,"actualDepthRays":pairs,"actualMaximumHeldOutDepthSigmas":max_error}


def _optical(native,records,binding,construction,budget):
    case=binding["observation"]
    source=construction["scene"]["timeline"]["coordinatePath"]
    joints=[i for i,row in enumerate(source["bindings"]) if row.get("kind")=="joint" and row.get("frame")=="local"]
    poses=source["states"]
    if not joints or len(poses)<2 or not any(
            poses[0]["coordinates"][i]!=pose["coordinates"][i] for pose in poses[1:] for i in joints):
        fail("ordinary E04 must solve actual motion in the directly inherited original K01 rig, not only change camera pixels")
    decoded=records["animation-output"]["decoded"]
    frames=decoded["frames"]
    if not decoded["envelope"]["frames"] or len(frames)!=len(decoded["envelope"]["frames"]) or len(frames)!=len(construction["samples"]):
        fail("ordinary E04 actual APNG does not contain the complete native retained frame and clock")
    clock=rational([0,1])
    markers={}
    encountered_pixels=set()
    for frame,source_clock in zip(frames,construction["samples"],strict=True):
        budget.charge(work=32)
        if clock!=rational(source_clock):
            fail("actual conventional Animation presentation time differs from the acquired rig's native samples")
        encountered_pixels.add(frame["pixelSha256"])
        if frame["markerCentres"] is not None:
            markers[clock]=[tuple(rational(v) for v in marker) for marker in frame["markerCentres"]]
        clock+=rational(frame["duration"])
    if clock!=rational(construction["mechanicalPlan"]["duration"]) or len(encountered_pixels)<2:
        fail("actual E04 signed Character animation is incomplete or visually static")
    original_by_time={}
    expected_count=0
    worst=0.
    for i,item in enumerate(case["opticalOriginals"]):
        when=rational(item["time"])
        original,_=_original(native,records,binding,item,"optical-"+str(i))
        original_frame,=original["decoded"]["frames"]
        if original_frame["rgbaSha256"] in encountered_pixels:
            fail("candidate-rendered pixels cannot act as an independently withheld physical source")
        expected=tuple(_marker(original,row,budget,visible=True) for row in item["markers"])
        actual=markers.get(when)
        if actual is None or len(actual)!=len(expected):
            fail("actual conventional APNG missed the independently held-out calibrated pose")
        original_by_time[when]=expected
        for a,b in zip(actual,expected,strict=True):
            budget.charge(work=64)
            expected_count+=1
            worst=max(worst,math.dist(a,b))
    ordered=sorted(original_by_time)
    base=original_by_time[ordered[0]]
    travel=max(math.dist(a,b) for t in ordered[1:] for a,b in zip(base,original_by_time[t],strict=True))
    if travel<case["minimumMotionPixels"]:
        fail("independent original optical cohort contains no meaningful motion of the captured targets")
    return {"actualHeldOutOpticalMarkers":expected_count,"actualMaximumHeldOutPixelError":worst,"actualRigMotionObserved":True}


def observe_k01_measured_reuse(native,records,binding,budget):
    sources=binding["sources"]
    expected=binding["enrollment"]
    before=native["receiversBefore"]
    if (set(before)!=DEFAULT_SOURCES or set(native["files"])!=DEFAULT_SOURCES or before!=native["receiversAfter"]
            or any(row["authority"]!="authorized-for-observation" or not row.get("materialized")
                   or any(row[k]!=sources[role][k] for k in PINS) for role,row in before.items())):
        fail("ordinary recipient training, changed model bytes or introduced external Creator is not direct native reuse")
    steps=native["steps"]
    closed=steps["self-closure"]["result"]
    if (not closed.get("materialized") or any(closed[k]!=sources["character"][k] for k in PINS)
            or any(row["profile"]=="E09" for row in before["character"]["requiredManifestProfiles"])
            or native.get("executionScope",{}).get("schema")!=EXECUTION_SCOPE
            or native["executionScope"].get("actualMountedDependencyRoles")!=["animation","geometry"]):
        fail("actual constructed independently owned K01 does not have a standalone native closure")
    raw_fit=steps["fitted"]["result"]
    fitted=dict(raw_fit["result"])
    fitted.pop("reusablePose",None)
    char=sources["character"]
    if (any(raw_fit[k]!=char[field] for k,field in (("namespace","namespace"),("revision","revision"),("mechanism","fitReaderMechanism")))
            or observed_fingerprint(fitted,budget)!=expected["fitValueDigest"]):
        fail("actual K01 native re-read differs from the exact measured fit generated and signed by its ordinary E09 predecessor")
    measured=steps["measured"]["result"]
    returned=measured["result"]
    mount=expected["mount"]
    authored=returned["spatialSceneSource"]
    handle=authored["handle"]
    if (any(measured[k]!=char[field] for k,field in (("namespace","namespace"),("revision","revision"),("mechanism","readerMechanism")))
            or any(handle[k]!=char[k] for k in PINS[:2]) or handle["object"]!=mount["object"]
            or any(authored[k]!=mount[k] for k in ("candidateDigest","bindingGeometryDigest","rigCatalogDigest"))
            or returned["canonicalMutation"] is not False or returned["receiverTrainingRequired"] is not False
            or returned["nativeMesh"]!=fitted["riggedAppearanceScene"]["nativeRiggedAppearanceBody"]):
        fail("the native K01 measured operable rig and appearance lost its exact original immutable provenance")
    def construction(role):
        observed=steps[role]
        produced=observed["result"]
        src=sources[role]
        pin=steps["clip-"+role]["result"]
        if (any(produced[k]!=src[k] for k in ("namespace","revision","mechanism"))
                or observed["observation"].get("operation")!="nativeInvoke"
                or observed["observation"].get("requestDigest")!=digest(resolve_observed(binding["calls"][role],steps,budget))
                or pin.get("attached") is not True or pin.get("receiverUnchanged") is not True or pin.get("lease")!=src["lease"]
                or pin.get("recipient")!={k:src[k] for k in PINS[:2]}
                or any(pin[k]!=char[k] for k in PINS[:2])):
            fail("actual ordinary recipient must consume the same immutable native asset through its authorized clip")
        reads=[row for row in produced["dependencies"] if row.get("consumerRevision")==src["revision"] and row.get("operation")=="get"
               and row.get("object")==mount["object"] and all(row[k]==pin[k] for k in ("namespace","revision","lease","lease_epoch","generation"))]
        if not reads:
            fail("ordinary 3D/Animation recipient did not actually read the exact signed measured geometry owned by K01")
        actual=exact_pointer(produced,"/result/objects/1/payload")
        received=actual["nativeCharacterSource"] if role=="geometry" else actual["scene"]["nativeCharacterSource"]
        if (any(received[k]!=char[k] for k in PINS[:2]) or received["object"]!=mount["object"]
                or any(received[k]!=mount[k] for k in ("candidateDigest","bindingGeometryDigest","rigCatalogDigest"))
                or received["receiverTrainingRequired"] is not False or received["appearanceCoverage"]["wholeCharacterAppearanceCertified"] is not False
                or received["appearanceCoverage"]["independentlySupportedFaces"]!=returned["supportedNativeFaces"]
                or received["appearanceCoverage"]["unresolvedFaces"]!=returned["unresolvedNativeFaces"]):
            fail("native recipient hid provisional surface support, flattened the body or implicitly retrained its receiver")
        output=records[role+"-output"]
        if (any(output[k]!=src[k] for k in PINS[:2]) or output["sha256"]!=produced["result"]["artifacts"][0]["sha256"]):
            fail("independent conventional media did not originate in the actual pinned native recipient")
        return actual
    geom=construction("geometry")
    animated=construction("animation")
    if (geom["learnedProposalUsed"] is not False or geom["receiverTrainingRequired"] is not False or geom["canonicalMutation"] is not False
            or geom["surfaceSourceAsset"]["joints"]!=returned["nativeMesh"]["joints"] or
            animated["spatialRevision"]["restScene"]["joints"]!=returned["nativeMesh"]["joints"]):
        fail("actual retained native K01 rig was replaced by a receiver-only representation")
    return {"actualMeasuredCreatorSourceRevision":expected["creatorRevision"],"actualMeasuredCandidateRevision":char["revision"],
            "actualMountedRigDigest":mount["rigCatalogDigest"],"actualIndependentRecipients":2,
            "actualUnresolvedNativeAppearanceFaces":returned["unresolvedNativeFaces"],
            **_depth(native,records,binding,budget),**_optical(native,records,binding,animated,budget)}


def compile_k01_measured_reuse(*,binding,owner_policy,max_input_bytes):
    request,_=_build(binding)
    expected=binding["enrollment"]
    initial=binding["observation"]
    admission={"creatorRevision":expected["creatorRevision"],"candidateRevision":expected["revision"],
               "rigDigest":expected["mount"]["rigCatalogDigest"],"maximumDepth":initial["maximumDepthSigmas"],
               "maximumPixel":initial["maximumPixelError"]}
    def check(path,relation,*,truth=None,literal=None):
        return {"actual":path,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}
    tests={
        "all_sixteen_reconstruction":[check("/actualMeasuredCreatorSourceRevision","equal",truth="/creatorRevision"),
            check("/actualMeasuredCandidateRevision","equal",truth="/candidateRevision"),check("/actualIndependentRecipients","equal",literal=2)],
        "analytic_mechanisms":[check("/actualMountedRigDigest","equal",truth="/rigDigest"),check("/actualRigMotionObserved","equal",literal=True),
            check("/actualReopenedRig","equal",literal=True),check("/actualMaximumHeldOutDepthSigmas","less-or-equal",truth="/maximumDepth"),
            check("/actualMaximumHeldOutPixelError","less-or-equal",truth="/maximumPixel")],
        "honest_entry_status":[check("/actualUnresolvedNativeAppearanceFaces","greater-or-equal",literal=0),
            check("/actualDepthRays","greater-or-equal",literal=8),check("/actualHeldOutOpticalMarkers","greater-or-equal",literal=4)]}
    definitions=[]
    for key in OBSERVABLES:
        name=_metric(key)
        descriptor={"operation":"evaluation.measure/"+name,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
                    "specification":{"schema":"asterion.independent-measurement/1","metric":name,"measure":"assertions","kind":"exact",
                        "actual":"/conventional/"+OUTPUT,"truth":"/wp04MeasuredK01Admission","maximumElements":4096,
                        "maximumChecks":len(tests[key]),"maximumLoss":0,"checks":tests[key],
                        "observationScope":"Whitelist exact signed prepared K01, disjoint calibrated raw captures, and actual editable/animated conventional receiver products; not whole G11."}}
        compile_instrument(descriptor)
        definitions.append(descriptor)
    return {"schema":SCHEMA,"request":request,"independent_measurements":definitions,
            "truth":{"wp04MeasuredK01Truth":deepcopy(binding),"wp04MeasuredK01Admission":admission}}


def validate_k01_measured_reuse(request,frozen,truth):
    binding=request.get("wp04MeasuredK01Reuse")
    if binding is None:
        if request.get("wp04Qualification")==SCHEMA or "wp04MeasuredK01Truth" in truth:
            fail("claimed acquired Character interoperability lacks exact ordinary enrollment")
        return None
    reconstructed,calls=_build(binding)
    if (frozen.get("profile")!="K01" or frozen.get("gate")!="G11" or frozen.get("fixtures")!=[]
            or binding!=truth.get("wp04MeasuredK01Truth") or any(request.get(k)!=value for k,value in reconstructed.items())):
        fail("actual acquisition/ordinary consuming calls and controlled withheld originals differ from frozen inputs")
    return {**binding,"calls":calls}


def seal_k01_measured_reuse_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    if (compiled["schema"]!=SCHEMA or not evidence or not all(isinstance(v,str) and v for v in (identity,independent_group,stratum))
            or set(instruments)!={_metric(k) for k in OBSERVABLES}):
        fail("exact independent signed G11 measured Character source case required")
    allocations={}
    for shape in OBSERVABLES:
        name=_metric(shape)
        entry=instruments[name]
        if not isinstance(entry,NativeIndependentInstrument) or entry.metric!=name:
            fail("actual G11 source criterion is not enrolled with its independently owned native instrument")
        allocations[shape]={"identity":name,"owner":entry.owner,"revision":entry.revision,"kind":"exact"}
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"K01",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G11",fixtures=[],observables=list(OBSERVABLES),instruments=allocations,annexClauses=list(annex_clauses),
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def k01_measured_reuse_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="K01" or frozen.get("gate")!="G11"
            or frozen.get("fixtures")!=[] or set(frozen.get("observables",()))!=set(OBSERVABLES)
            or any(frozen["instruments"].get(k,{}).get("identity")!=_metric(k) for k in OBSERVABLES)
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        fail("one measured K01 branch cannot substitute global File Creator or release acceptance")
    record=observed.conventional.get(OUTPUT)
    if not isinstance(record,dict):
        fail("actual independently observed acquired K01 conventional consumers are absent")
    return {**task,"truth":{"wp04MeasuredK01Admission":task["truth"]["wp04MeasuredK01Admission"]},
        "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}},replace(
        observed,native_state={"files":observed.native_state["files"],"receiversBefore":observed.native_state["receiversBefore"],
        "receiversAfter":observed.native_state["receiversAfter"]},receipts=[],conventional={OUTPUT:record})


def admit_measured_k01_reuse(experiment,fixed):
    """Host allows only immutable declared files and both exact K01 mounts."""
    if set(experiment.files)!=DEFAULT_SOURCES or set(fixed)!=DEFAULT_SOURCES or experiment.primary!="character":
        fail("measured native reuse must physically exclude the constructing E09 from the available host files")
    profiles={"character":"K01","geometry":"E03","animation":"E04"}
    source_path=experiment.paths["character"]
    revision=experiment.revisions["character"]
    mounted=[]
    for role,file in experiment.files.items():
        if role in profiles and file.profile!=profiles[role]:
            fail("exact measured K01 consumer role has another derivative")
        opening=experiment.options[role]
        experiment.budget.charge(work=len(opening)+len(file.allowed_effects))
        deps=opening.get("dependencies",[])
        expected_effects={"clipAttach"} if role in ("geometry","animation") else set()
        if (file.allowed_effects!=expected_effects or file.operation_capabilities
                or any(opening.get(k) for k in ("edit","construct","publication","taskRuntime","signingKeyFile","inspectUntrusted"))):
            fail("qualification recipients may attach an immutable measured owner but cannot train or mutate source revisions")
        if role not in ("geometry","animation"):
            if deps:
                fail("standalone K01 or independent original must not mount a second production provider")
            continue
        if (not isinstance(deps,list) or len(deps)!=1 or not isinstance(deps[0],dict) or set(deps[0])!={"path","revision"}
                or Path(deps[0]["path"]).resolve()!=source_path or deps[0]["revision"]!=revision):
            fail("ordinary recipient mounting must expose exactly the independently staged measured K01, never E09 or an old snapshot")
        mounted.append(role)
    return {"schema":EXECUTION_SCOPE,"actualMountedDependencyRoles":sorted(mounted)}
