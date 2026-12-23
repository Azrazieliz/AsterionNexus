"""E03-owned bounded skin acquisition and untouched numerical pose checks.

Source support, Dirichlet seeds and semantic joint anchors are emitted by the
owned geometric reconstruction mechanism. Heldout pose cases never participate
in the harmonic solve. Their numeric checks establish the requested deformation
predicates, not source authenticity, intended anatomy or empirical acceptance.
Those remain independently evaluated through the file's acceptance machinery.
"""
from __future__ import annotations

from copy import deepcopy
import math
from .contracts import OwnedFault
from .resolver import object_schema
from .resolver_native import const,var,record,get,bind,call,compare,branch,map_,filter_,concat,merge,function,require
from .construction_native import flat
from .production_native import length,integer


def skin_policy(value):
    counts=("maximumVertices","maximumFaces","maximumJoints","maximumInfluences","maximumComponents","maximumPoses",
        "maximumIterations","maximumPairChecks","maximumPolarIterations")
    positive=("minimumEdgeLength","minimumDoubleArea","minimumScale","maximumScale","weightTolerance","quaternionTolerance",
        "matrixTolerance","inverseTolerance","polarTolerance","solverTolerance","minimumEdgeRatio","maximumEdgeRatio",
        "minimumAreaRatio","maximumAreaRatio")
    fields=set(counts+positive)|{"maximumDualLinearDifference"}
    if not isinstance(value,dict) or not fields<=set(value) or set(value)-fields-{"continuousCapPoseChecks"}:
        raise OwnedFault("invalid_resource_profile","Native rig acquisition requires every actual solver, memory, deformation and export tolerance")
    if "continuousCapPoseChecks" in value:
        config=value["continuousCapPoseChecks"]
        limits={"schema","maximumIntervalCells","maximumPairIntervalCells","maximumSubdivisionDepth","maximumSweptPairs"}
        if not isinstance(config,dict) or set(config)!=limits or config["schema"] not in {"asterion.native-decoded-cap-affine-path-proof/1",
                "asterion.native-decoded-cap-affine-or-common-rigid-path-proof/1","asterion.native-decoded-cap-local-arc-path-proof/1",
                "asterion.native-decoded-cap-relative-rig-path-proof/1","asterion.native-decoded-cap-relative-trs-path-proof/1",
                "asterion.native-decoded-cap-directed-trs-path-proof/1"}:
            raise OwnedFault("invalid_resource_profile","Continuous decoded cap coverage needs the signed path and proof budgets")
        if any(type(config[k]) is not int or config[k]<=0 for k in limits-{"schema"}) or config["maximumSubdivisionDepth"]>24:
            raise OwnedFault("invalid_resource_profile","Continuous cap proof limits must be positive and bounded")
        if type(value["maximumPairChecks"]) is not int or config["maximumSweptPairs"]>value["maximumPairChecks"]:
            raise OwnedFault("invalid_resource_profile","Continuous cap sweep cannot exceed the native rig pair admission")
    if any(type(value[k]) is not int or value[k]<=0 for k in counts):
        raise OwnedFault("invalid_resource_profile","Actual native rig work and influence bounds must be explicit")
    if any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<=0 for k in positive):
        raise OwnedFault("invalid_resource_profile","Actual rig numerical tolerances must be finite and positive")
    difference=value["maximumDualLinearDifference"]
    if type(difference) not in (int,float) or not math.isfinite(difference) or difference<0:
        raise OwnedFault("invalid_resource_profile","Actual conventional/native deformation error must be measured and bounded")
    if value["minimumScale"]>=value["maximumScale"] or value["minimumEdgeRatio"]>1 or value["maximumEdgeRatio"]<1 or value["minimumAreaRatio"]>1 or value["maximumAreaRatio"]<1:
        raise OwnedFault("invalid_resource_profile","Rig constraints must admit their actual undeformed source")
    if any(value[k]>=1 for k in ("weightTolerance","quaternionTolerance","inverseTolerance")):
        raise OwnedFault("invalid_resource_profile","Actual normalized rig tolerances must preserve their invariants")
    return deepcopy(value)


def skin_schema(base,policy,limits):
    p=skin_policy(policy)
    label={"type":"string","minLength":1,"maxLength":limits["label_bytes"]}
    scalar={"type":"number","maxDigits":24}
    integer={"type":"integer","minimum":0,"maxDigits":20}
    vertex={**integer,"maximum":limits["vertices"]-1}
    joint={**integer,"maximum":limits["joints"]-1}
    sequence=lambda item,n,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":n}
    vec=lambda n:sequence(scalar,n,n)
    seed=object_schema({"vertex":vertex,"joints":sequence(joint,p["maximumInfluences"],1),
        "weights":sequence({**scalar,"minimum":0,"maximum":1},p["maximumInfluences"],1)})
    component=object_schema({"component":label,"mode":{"enum":["articulated","rigid-independent"]},
        "support":sequence(sequence(joint,p["maximumInfluences"],1),limits["vertices"]),
        "seeds":sequence(seed,limits["vertices"])})
    anchor=object_schema({"joint":joint,"component":label,"samples":sequence(object_schema({"vertex":vertex,
        "weight":{**scalar,"exclusiveMinimum":0}}),limits["vertices"],1),"minimum":vec(3),"maximum":vec(3)})
    local=object_schema({"translation":vec(3),"rotation":vec(4),"scale":sequence({**scalar,"exclusiveMinimum":0},3,3)})
    # The learned decoder can propose stress cases. It cannot confer
    # independence or fabricate a capture identifier for its own output.
    pose=object_schema({"id":label,"partition":{"const":"generated-stress"},"independent":{"const":False},
        "evidence":sequence({"type":"null"},0),"joints":sequence(local,limits["joints"],1)})
    out=deepcopy(base)
    out["properties"]["rigConstruction"]=object_schema({"components":sequence(component,limits["components"]),
        "jointAnchors":sequence(anchor,limits["joints"]),"poses":sequence(pose,p["maximumPoses"],1)})
    # Optional coupled construction uses the same native fit/verify exports.
    # Its relationships belong to this character and metric frame, not to a
    # human anatomical template. Actual observed anchors are always fixed.
    rest_common={"id":label,"minimum":scalar,"maximum":scalar,"tolerance":{**scalar,"exclusiveMinimum":0}}
    def relationship(kind,count,extra=None):
        return object_schema({**rest_common,"kind":{"const":kind},"joints":sequence(joint,count,count),**(extra or {})})
    distance=relationship("distance",2,{"minimum":{**scalar,"minimum":0},"maximum":{**scalar,"minimum":0}})
    proportion=relationship("proportion",4,{"minimum":{**scalar,"minimum":0},"maximum":{**scalar,"minimum":0}})
    angle=relationship("angle",3,{"minimum":{**scalar,"minimum":0,"maximum":math.pi},
        "maximum":{**scalar,"minimum":0,"maximum":math.pi}})
    plane=object_schema({**rest_common,"kind":{"const":"weighted-plane"},"joints":sequence(joint,limits["joints"],1),
        "weights":sequence({**scalar,"exclusiveMinimum":0},limits["joints"],1),"normal":vec(3),"offsetMetres":scalar})
    rest=object_schema({"schema":{"const":"asterion.character-rest-constraints/1"},"frame":label,"lengthUnit":{"const":"m"},
        "movableJoints":sequence(object_schema({"joint":joint,"mobility":{**scalar,"exclusiveMinimum":0,"maximum":1},
            "maximumDisplacementMetres":{**scalar,"exclusiveMinimum":0}}),limits["joints"]),
        "constraints":sequence({"oneOf":[distance,proportion,angle,plane]},p["maximumPairChecks"],1),
        "maximumSweeps":{"type":"integer","minimum":1,"maximum":p["maximumIterations"],"maxDigits":20},
        "maximumBacktracks":{"type":"integer","minimum":1,"maximum":p["maximumIterations"],"maxDigits":20},
        "maximumReconstructionResidualMetres":{**scalar,"exclusiveMinimum":0}})
    out["properties"]["rigConstruction"]["properties"]["restConstraints"]=rest
    out["required"]=sorted([*out["required"],"rigConstruction"])
    return out


def skin_functions(policy,limits):
    """Keep the source incidence of every fitted rig boundary through remeshing.

    The post-remeshing check uses transferred actual weights and the untouched
    pose bank; it does not rerun fitting against a different vertex numbering.
    """
    schema=skin_schema({"properties":{},"required":[]},policy,limits)["properties"]["rigConstruction"]
    component=schema["properties"]["components"]["items"]
    rest=schema["properties"]["restConstraints"]
    poses=schema["properties"]["poses"]
    pose=poses["items"]
    pose_schema=merge(const(poses),record(items=merge(const(pose),record(properties=merge(
        const(pose["properties"]),record(joints=merge(const(pose["properties"]["joints"]),
            record(minItems=var("joint_count"),maxItems=var("joint_count")))))))))
    rest_schema=merge(
        const(rest),
        record(properties=merge(
            const(rest["properties"]),
            record(frame=record(const=get(var("asset"),"/frame",None))),
        )),
    )
    # This schema is derived from the actual post-reconstruction mesh. Decoder
    # proposals from an earlier vertex count cannot become skin incidence.
    dynamic=function(["asset"],bind([
        ("joint_count",length(get(var("asset"),"/joints"))),
        ("components",map_(get(var("asset"),"/components"),"part",bind([
            ("count",length(get(var("part"),"/vertices"))),
            ("support",merge(const(component["properties"]["support"]),record(minItems=var("count"),maxItems=var("count"),
                items=merge(const(component["properties"]["support"]["items"]),record(items=record(type=const("integer"),minimum=const(0),maxDigits=const(20),maximum=integer("sub",var("joint_count"),const(1)))))))),
        ],record(oneOf={"op":"array","items":[
            merge(const(component),record(properties=merge(const(component["properties"]),record(component=record(const=get(var("part"),"/id")),mode=record(const=const("articulated")),support=var("support"))))),
            merge(const(component),record(properties=merge(const(component["properties"]),record(component=record(const=get(var("part"),"/id")),mode=record(const=const("rigid-independent")),
                support=const({"type":"array","items":{"type":"null"},"maxItems":0}),seeds=const({"type":"array","items":{"type":"null"},"maxItems":0}))))),
        ]})))),
    ],merge(const(schema),record(properties=merge(const(schema["properties"]),record(poses=pose_schema,restConstraints=rest_schema,components=record(type=const("array"),
        minItems=length(var("components")),maxItems=length(var("components")),items=record(oneOf=var("components")))))))))
    return {"skin.schema":dynamic,"skin.protect":function(["surface","rig"],merge(var("surface"),record(
        components=map_(get(var("surface"),"/components"),"component",bind([
            ("seeds",flat(map_(filter_(get(var("rig"),"/components"),"r",compare("eq",get(var("r"),"/component"),get(var("component"),"/component"))),"r",get(var("r"),"/seeds",[])))),
            ("anchors",flat(map_(filter_(get(var("rig"),"/jointAnchors"),"r",compare("eq",get(var("r"),"/component"),get(var("component"),"/component"))),"r",get(var("r"),"/samples")))),
        ],merge(var("component"),record(protectedVertices={"op":"unique","value":concat(
            get(var("component"),"/protectedVertices"),map_(concat(var("seeds"),var("anchors")),"p",get(var("p"),"/vertex")))})))))))}


def articulation_slot():
    """The same read-only K06 clock as E04, with no animation dependency."""
    from ..knowledge_motion_samples import sample_contract
    return {"id":"articulationMotion","label":"Test local joint motion",
        "semanticRole":"asterion:motion/sample-times","requiredProfile":"K06",
        "requiredOperation":"motion.sample-fields","requiredContract":sample_contract(),
        "requiresQuery":True,"multiple":False,"required":False}


def articulation_functions(namespace,policy):
    """Probe the real final E03 rig, not a decoded pose or a Character's identity.

    Only direct matching local hinge offsets are admitted. This finite geometric
    compatibility study is not animation, a physical solve or a cycle proof.
    """
    from ..knowledge_motion import _rational,_constructed_fraction
    from ..knowledge_motion_samples import sample_contract
    from ..knowledge_providers import At,Both,C,Filter,G,L,Len,List,Map,Q,R,Range,Require,V
    from .production_native import scoped_request
    handle,asset=V("handle"),V("asset")
    zero=C({"numerator":0,"denominator":1})
    unit=C({"numerator":1,"denominator":1})
    count=min(8,policy["maximumPoses"])
    def invoke(end,times):
        return {"op":"native.invoke","request":scoped_request(handle,
            operation=C("motion.sample-fields"),expectedProfile=C("K06"),
            expectedRequiredContract=C(sample_contract()),inputs=R(
                times=times,start=zero,end=end,receiver=C(None),correspondence=C(None),
                receiverState=C(None),correspondenceState=C(None),
                drivers=G(handle,"/drivers",C(None)),periods=G(handle,"/periods",C(None)),
                intensities=G(handle,"/intensities",C(None))))}
    def exact(reply,times,end):
        return Both(Q("eq",G(reply,"/namespace"),G(handle,"/namespace")),
            Q("eq",G(reply,"/revision"),G(handle,"/revision")),
            Q("eq",G(reply,"/result/source"),V("pin")),
            Q("eq",G(reply,"/result/state"),C("native-sampled-fields")),
            Q("eq",G(reply,"/result/clock/start"),zero),
            Q("eq",G(reply,"/result/clock/end"),end),
            Q("eq",G(reply,"/result/clock/times"),times),
            Q("eq",G(reply,"/result/sourceAuthorityUnchanged"),C(True)),
            Q("eq",G(reply,"/result/receiverModified"),C(False)))
    field,rows,sample=V("field"),V("rows"),V("sample")
    driver=G(field,"/nativeDriver")
    actual=G(V("called"),"/result/fields")
    ids=lambda values:Map(values,G(V("item"),"/id"))
    targets=Map(actual,G(V("item"),"/target"))
    angles=Map(rows,At(G(sample,"/value"),C(0)),"sample")
    compatible=Both(
        Q("eq",G(field,"/source"),V("pin")),Q("eq",G(field,"/transfer"),C(None)),
        Q("eq",G(field,"/effect"),C("displacement")),Q("eq",G(field,"/frame"),C("local")),
        Q("in",G(field,"/units"),C(["rad",["rad"]])),Q("eq",G(driver,"/representation"),C("native-3d")),
        Q("eq",G(driver,"/period"),V("period")),Q("eq",G(driver,"/retarget/valueKind"),C("scalar")),
        Q("eq",G(driver,"/retarget/required",C(False)),C(False)),
        Q("eq",G(driver,"/stateLaw",C(None)),C(None)),Q("eq",G(driver,"/weightKnots",C(None)),C(None)),
        Q("eq",G(field,"/observationPlan",C(None)),C(None)),
        Q("eq",Len(G(field,"/constraints")),C(0)),Q("eq",Len(G(field,"/forceExpressions")),C(0)),
        Q("in",G(field,"/target"),ids(G(asset,"/joints"))),
        Q("eq",Map(rows,G(sample,"/time"),"sample"),V("times")),
        Q("eq",Len(Filter(rows,Both(Q("eq",Len(G(sample,"/value")),C(1)),
            Q("eq",Len(G(sample,"/derivative")),C(1))),"sample")),C(count)),
        Q("gt",Len({"op":"unique","value":angles}),C(1)))
    track=L([("rows",G(field,"/samples"))],Require(compatible,
        R(driver=G(field,"/id"),joint=G(field,"/target"),radians=angles),
        "applicable-varying-native-local-joint-hinge-without-unresolved-dynamics"))
    probe=R(clock=At(V("times"),V("ordinal")),rotations=Map(V("tracks"),
        R(joint=G(V("item"),"/joint"),radians=At(G(V("item"),"/radians"),V("ordinal")))))
    body=L([
        ("scope",Require(Both(Q("ne",G(handle,"/namespace"),C(namespace)),
            Q("ne",G(handle,"/revision"),C("self")),Q("eq",G(handle,"/operation"),C("motion.sample-fields")),
            Q("gt",Len(G(asset,"/joints")),C(0)),Q("gt",C(count),C(1))),
            C(True),"pinned-independent-Motion-and-actual-articulated-asset-required")),
        ("initial",invoke(unit,List(zero))),("pin",G(V("initial"),"/result/source")),
        ("population",Require(Both(exact(V("initial"),List(zero),unit),
            Q("eq",G(V("pin"),"/namespace"),G(handle,"/namespace")),
            Q("eq",G(V("pin"),"/revision"),G(handle,"/revision")),
            Q("gt",Len(G(V("initial"),"/result/fields")),C(0)),
            Q("le",Len(G(V("initial"),"/result/fields")),Len(G(asset,"/joints")))),
            G(V("initial"),"/result/fields"),"exact-Motion-fields-on-the-selected-immutable-revision")),
        ("period",G(At(V("population"),C(0)),"/nativeDriver/period")),
        ("end",_rational(R(numerator=At(V("period"),C(0)),denominator=At(V("period"),C(1))))),
        ("times",Map(Range(C(0),C(count)),_rational(V("end"),scale=_constructed_fraction(V("tick"),C(count))),"tick")),
        ("called",invoke(V("end"),V("times"))),
        ("tracks",Require(Both(exact(V("called"),V("times"),V("end")),
            Q("eq",ids(actual),ids(V("population"))),
            Q("eq",Len({"op":"unique","value":ids(actual)}),Len(actual)),
            Q("eq",Len({"op":"unique","value":targets}),Len(actual))),
            Map(actual,track,"field"),"exact-source-drivers-and-distinct-joint-targets")),
    ],R(source=V("pin"),mechanism=G(V("called"),"/mechanism"),clock=G(V("called"),"/result/clock"),
        tracks=V("tracks"),probes=Map(Range(C(0),C(count)),probe,"ordinal"),
        scope=C("sampled-post-retopology-joint-and-skin-compatibility"),
        usedForFitting=C(False),independentEvidence=C(False),continuousCycleVerified=C(False),
        characterIdentityChanged=C(False),canonicalWrite=C(False)))
    return {"skin.articulation":function(["handle","asset"],body)}
