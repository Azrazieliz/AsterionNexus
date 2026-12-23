"""Signed shared original-depth camera registration for K01 and native E03."""
from ..knowledge_providers import (At, Both, C, Call, Entries, G, L, Len, List, Map, Merge, Obj, Q, R, Require, T, V)
from .contracts import OwnedFault
from .production_native import scoped_request
from .resolver_native import const, get


def validate_frame_registration(registration, digest, target_frame, authorized, label):
    def reject(message):
        raise OwnedFault("unscoped_local_depth_frame_registration",message)
    def pinned_hash(value):
        return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)
    if (not isinstance(registration,dict) or not pinned_hash(digest)
            or registration.get("schema")!="asterion.depth-rigid-original-frame-registration/1"
            or registration.get("depthOriginalSha256")!=digest or registration.get("targetFrame")!=target_frame
            or not label(registration.get("localFrame")) or registration["localFrame"]==target_frame
            or not isinstance(registration.get("landmarks"),list) or not isinstance(registration.get("worldCaptures"),dict)
            or not registration["worldCaptures"]):
        reject("Bind each local source to its exact original digest, target frame and enrolled world landmarks")
    captures=registration["worldCaptures"]
    for capture_root,capture in captures.items():
        if (capture_root not in authorized or not label(capture_root) or not isinstance(capture,dict)
                or not all(isinstance(capture.get(k),str) and capture[k] for k in ("namespace","revision","object"))
                or capture["revision"]=="self" or not capture["object"].startswith(capture["namespace"]+":")
                or not pinned_hash(capture.get("sourceMediaSha256")) or not pinned_hash(capture.get("registeredStateSha256"))):
            reject("Pin each independent world landmark capture by an authorized immutable object and original")
    seen=set()
    partitions={"fit":set(),"heldout":set()}
    count={"fit":0,"heldout":0}
    for mark in registration["landmarks"]:
        if (not isinstance(mark,dict) or set(mark)!={"pixel","role","evidence","landmark"}
                or mark["role"] not in ("fit","heldout") or not label(mark["evidence"]) or mark["evidence"] not in captures
                or not label(mark["landmark"]) or not isinstance(mark["pixel"],list) or len(mark["pixel"])!=2
                or any(type(x) is not int or x<0 for x in mark["pixel"]) or tuple(mark["pixel"]) in seen):
            reject("Choose unique original pixels and captured landmark IDs, not caller-supplied world positions")
        seen.add(tuple(mark["pixel"]))
        count[mark["role"]]+=1
        partitions[mark["role"]].add(captures[mark["evidence"]]["sourceMediaSha256"])
    maximum=registration.get("maximumCalibrationLandmarks")
    if (type(maximum) is not int or maximum<len(seen) or count["fit"]<3 or count["heldout"]<1
            or partitions["fit"]&partitions["heldout"]):
        reject("Bind at least three fit landmarks and a separate heldout original inside the signed camera calibration grant")
    alignment=registration.get("alignmentPolicy")
    if isinstance(alignment,dict) and "robustOriginalConsensus" in alignment:
        from math import comb,isfinite
        consensus=alignment["robustOriginalConsensus"]
        fields={"schema","minimumInliers","maximumRejectedFitAnchors","minimumConsensusMargin",
            "maximumHypotheses","maximumConsensusResidualMetres","maximumEquivalentActionMetres"}
        def within(key,lo,hi):
            value=consensus[key]
            return type(value) is int and lo<=value<=hi
        def positive(value):
            if type(value) is not int and type(value) is not float:
                return False
            try:
                return isfinite(value) and value>0
            except OverflowError:
                return False
        if (alignment.get("schema")!="asterion.character-proper-rigid-differential-registration/1"
                or not isinstance(consensus,dict) or set(consensus)!=fields
                or consensus["schema"]!="asterion.measured-proper-rigid-registration-consensus/1"
                or not 4<=count["fit"]<=64 or count["heldout"]<3
                or not within("minimumInliers",4,count["fit"])
                or not within("maximumRejectedFitAnchors",1,32)
                or not within("minimumConsensusMargin",1,32)
                or not within("maximumHypotheses",comb(count["fit"],3),41_664)
                or not all(positive(value) for value in (alignment.get("maximumFitErrorMetres"),
                    consensus["maximumConsensusResidualMetres"],consensus["maximumEquivalentActionMetres"]))
                or not consensus["maximumEquivalentActionMetres"]<=consensus["maximumConsensusResidualMetres"]<=alignment["maximumFitErrorMetres"]):
            reject("Robust original camera registration needs a complete bounded fit consensus and at least three disjoint checking landmarks")
    if {mark["evidence"] for mark in registration["landmarks"]}!=set(captures):
        reject("No unused independent capture may be enrolled in the landmark lookup")


def validate_feature_frame_registration(registration, digest, target_frame, authorized, label, *, scene_scope=False):
    """Admit originals and bounded matching policy, never manual feature points."""
    from math import comb,isfinite
    def reject(message):
        raise OwnedFault("unscoped_local_depth_frame_registration",message)
    def pinned_hash(value):
        return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)
    def positive(value,upper=None):
        if type(value) not in (int,float):
            return False
        try:
            return isfinite(value) and 0<value and (upper is None or value<=upper)
        except OverflowError:
            return False
    def integer(value,lo,hi):
        return type(value) is int and lo<=value<=hi
    common={"schema","depthOriginalSha256","localFrame","targetFrame","worldDepthOriginals","matchingPolicy",
        "alignmentPolicy","maximumCalibrationLandmarks","maximumLandmarkAxialSigmaMetres",
        "maximumHeldoutReprojectionPixels","maximumHeldoutDepthResidualMetres"}
    if scene_scope:
        common|={"registeredSubject","component"}
    if (not isinstance(registration,dict) or set(registration) not in (common|{"seedMotion"},common|{"invariantSearch"})
            or registration["schema"]!="asterion.depth-rigid-original-feature-registration/1"
            or registration["depthOriginalSha256"]!=digest or registration["targetFrame"]!=target_frame
            or not label(registration["localFrame"]) or registration["localFrame"]==target_frame):
        reject("Bind an exact local original and frame and exactly one signed search mode before automatic registration")
    if scene_scope and not all(label(registration[name]) for name in ("registeredSubject","component")):
        reject("An E03 depth registration is scoped to an exact measured subject and component")
    captures=registration["worldDepthOriginals"]
    if not isinstance(captures,dict) or len(captures)!=2:
        reject("Automatic depth registration needs one separate world fit original and one independent world check original")
    required={"namespace","revision","object","sha256","encodedBytes","role"}
    optional={"lease","lease_epoch","generation","selector","binding"}
    hashes=set();handles=set();roles=set()
    for root,original in captures.items():
        if (root not in authorized or not label(root) or not isinstance(original,dict)
                or not required<=set(original)<=required|optional
                or any(not isinstance(original[k],str) or not original[k] for k in ("namespace","revision","object"))
                or original["revision"]=="self" or not original["object"].startswith(original["namespace"]+":")
                or not pinned_hash(original["sha256"]) or original["sha256"] in hashes or original["sha256"]==digest
                or not integer(original["encodedBytes"],1,2**63-1)
                or original["role"] not in ("fit","heldout") or original["role"] in roles):
            reject("Bind distinct authorized immutable world depth originals, roles and byte extents")
        handle=tuple(original[k] for k in ("namespace","revision","object"))
        if handle in handles:
            reject("The two world references cannot share an original resource")
        hashes.add(original["sha256"]);handles.add(handle);roles.add(original["role"])
    if "seedMotion" in registration:
        rough=registration["seedMotion"]
        if not isinstance(rough,dict) or set(rough)!={"rotation","translationMetres"}:
            reject("A seeded fit needs a signed coarse proper local-to-world pose prior")
        rotation=rough["rotation"]
        points=[*rotation,rough["translationMetres"]] if isinstance(rotation,list) and len(rotation)==3 else []
        if not points or any(not isinstance(row,list) or len(row)!=3 or any(type(v) not in (int,float) or
                not -1e6<=v<=1e6 for v in row) for row in points):
            reject("A coarse pose prior requires three finite rotation rows and an actual metric translation")
    else:
        invariant=registration["invariantSearch"]
        integer_fields={"maximumInvariantComparisons":(6,33_554_432),"maximumPoseHypotheses":(1,65_536)}
        scalar_fields={"minimumBasisLengthMetres":2.,"maximumBasisLengthErrorMetres":.2,
            "maximumBasisNormalInvariantError":.5,"minimumBasisNormalSine":1.}
        if (not isinstance(invariant,dict) or set(invariant)!=set(integer_fields)|set(scalar_fields)
                or any(not integer(invariant[k],*limits) for k,limits in integer_fields.items())
                or any(not positive(invariant[k],limit) for k,limit in scalar_fields.items())
                or invariant["minimumBasisNormalSine"]>=1.
                or invariant["maximumBasisLengthErrorMetres"]>=invariant["minimumBasisLengthMetres"]):
            reject("Prior-free metric registration needs a bounded complete invariant search and a resolvable oriented metric basis")
    policy=registration["matchingPolicy"]
    fields={"maximumDepthPixels","maximumFeaturesPerOriginal","featureTilePixels","maximumPairComparisons",
        "maximumFitMatches","maximumHeldoutMatches","maximumSeedDistanceMetres","maximumSignatureErrorPerMetre",
        "minimumCurvaturePerMetre","minimumNormalCosine","maximumMutualMatchRatio"}
    whole={"maximumDepthPixels":(27,16_777_216),"maximumFeaturesPerOriginal":(4,2048),"featureTilePixels":(3,128),
        "maximumPairComparisons":(16,8_388_608),"maximumFitMatches":(4,32),"maximumHeldoutMatches":(3,32)}
    if (not isinstance(policy,dict) or set(policy)!=fields
            or any(not integer(policy[k],*limits) for k,limits in whole.items())
            or not positive(policy["maximumSeedDistanceMetres"],2.)
            or not positive(policy["maximumSignatureErrorPerMetre"],10_000.)
            or not positive(policy["minimumCurvaturePerMetre"],10_000.)
            or not positive(policy["minimumNormalCosine"]) or policy["minimumNormalCosine"]>=1.
            or not positive(policy["maximumMutualMatchRatio"]) or policy["maximumMutualMatchRatio"]>=1.
            or not integer(registration["maximumCalibrationLandmarks"],policy["maximumFitMatches"]+policy["maximumHeldoutMatches"],64)
            or any(not positive(registration[k]) for k in ("maximumLandmarkAxialSigmaMetres","maximumHeldoutReprojectionPixels",
                "maximumHeldoutDepthResidualMetres"))):
        reject("Automatic calibration requires bounded raw rasters, feature work, mutual matching and camera readback tolerances")
    alignment=registration["alignmentPolicy"]
    robust=alignment.get("robustOriginalConsensus") if isinstance(alignment,dict) else None
    if (not isinstance(robust,dict) or set(robust)!={"schema","minimumInliers","maximumRejectedFitAnchors",
            "minimumConsensusMargin","maximumHypotheses","maximumConsensusResidualMetres","maximumEquivalentActionMetres"}
            or robust["schema"]!="asterion.measured-proper-rigid-registration-consensus/1"
            or alignment.get("schema")!="asterion.character-proper-rigid-differential-registration/1"
            or not integer(robust["maximumHypotheses"],comb(policy["maximumFitMatches"],3),41_664)
            or not integer(robust["minimumInliers"],4,policy["maximumFitMatches"])
            or not integer(robust["maximumRejectedFitAnchors"],1,32)
            or not integer(robust["minimumConsensusMargin"],1,32)
            or not positive(robust["maximumConsensusResidualMetres"])
            or not positive(robust["maximumEquivalentActionMetres"],robust["maximumConsensusResidualMetres"])
            or not positive(alignment.get("maximumFitErrorMetres"))
            or robust["maximumConsensusResidualMetres"]>alignment["maximumFitErrorMetres"]
            or "invariantSearch" in registration and robust["maximumConsensusResidualMetres"]>policy["maximumSeedDistanceMetres"]
            or not integer(alignment.get("minimumIndependentAlignmentChecks"),3,policy["maximumHeldoutMatches"])):
        reject("Automatic depth matching must use bounded proper-rigid robust filtering and at least three independent checks")


def metric_frame_functions():
    functions={}
    functions["metric.frame-landmark-capture"]={"parameters":["world","scope","root"],"body":L([
        ("lookup",{"op":"native.query","request":scoped_request(V("world"),operation=const("get"),kind=const("objects"),
            id=get(V("world"),"/object"),pointer=const("/payload"))}),
        ("one",At(Require(Both(G(V("lookup"),"/complete"),Q("eq",Len(G(V("lookup"),"/records")),C(1))),
            G(V("lookup"),"/records"),"one-original-world-metric-landmark-source"),C(0))),
        ("capture",G(V("one"),"/value")),
    ],Require(Both(T(Q("eq",G(V("scope"),"/registeredSubject",C(None)),C(None)),
            Both(Q("eq",G(V("capture"),"/schema"),C("asterion.character-metric-observations/1")),
                Q("eq",G(V("capture"),"/characterForm"),G(V("scope"),"/canonicalForm"))),
            Both(Q("eq",G(V("capture"),"/schema"),C("asterion.registered-metric-landmark-observations/1")),
                Q("eq",G(V("capture"),"/registeredSubject"),G(V("scope"),"/registeredSubject")))),
        Q("eq",G(V("capture"),"/evidenceRoot"),V("root")),
        Q("eq",G(V("capture"),"/sourceMediaSha256"),G(V("world"),"/sourceMediaSha256")),
        Q("eq",G(V("capture"),"/frame"),G(V("scope"),"/frame")),Q("eq",G(V("capture"),"/units"),C("m")),
        Q("eq",G(V("capture"),"/component"),G(V("scope"),"/component")),
        Q("eq",G(V("capture"),"/registeredStateSha256"),G(V("world"),"/registeredStateSha256")),
        Q("in",G(V("capture"),"/epistemic"),C(["measured-metric","triangulated-from-pinned-observations"]))),
        R(capture=V("capture"),witnessRevision=G(V("world"),"/revision"),witnessObject=G(V("world"),"/object")),
        "actual-disjoint-world-calibration-capture-and-original-metric-authority"))}
    functions["metric.frame-register"]={"parameters":["registration","scope"],"body":L([
        ("captures",Obj(Map(Entries(G(V("registration"),"/worldCaptures")),List(At(V("entry"),C(0)),
            Call("metric.frame-landmark-capture",At(V("entry"),C(1)),V("scope"),At(V("entry"),C(0)))),"entry"))),
    ],Merge(V("registration"),R(landmarks=Map(G(V("registration"),"/landmarks"),L([
        ("world",At(V("captures"),G(V("selection"),"/evidence"))),
        ("capture",G(V("world"),"/capture")),
        ("original",At(G(V("capture"),"/observations"),G(V("selection"),"/landmark"))),
    ],Require(Both(Q("eq",G(V("original"),"/vertex"),G(V("selection"),"/landmark")),
        Q("eq",G(V("original"),"/visibility"),C("observed")),Q("eq",Len(G(V("original"),"/position")),C(3))),
        R(pixel=G(V("selection"),"/pixel"),role=G(V("selection"),"/role"),evidence=G(V("selection"),"/evidence"),
            worldPointMetres=G(V("original"),"/position"),sourceWork=G(V("capture"),"/sourceWork"),
            sourceGroup=G(V("capture"),"/sourceGroup",C(None)),sourceMediaSha256=G(V("capture"),"/sourceMediaSha256"),captureLineage=G(V("capture"),"/captureLineage"),
            witnessRevision=G(V("world"),"/witnessRevision"),witnessObject=G(V("world"),"/witnessObject"),
            landmark=G(V("selection"),"/landmark")), "actual-observed-calibration-landmark-not-a-prediction")),"selection"))))}
    return functions
