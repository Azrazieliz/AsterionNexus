"""Owned E08 proposal checking and source-preserving semantic correction.

Only the acquired interpretation model proposes semantic labels. The pure
checker binds each proposal to real subject masks, measured quantities and
the selected taxonomy. Failed proposals are retained as counterexamples for
the same owned model; resource, type and integrity failures are never repaired
by relabeling them as poor observations.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .identification import require_calibration
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,arithmetic,integer,native_invocation
from .construction_native import and_,or_,range_,flat
from .identification_native import keys,all_,filter_,object_


def knownness_policy(value):
    value=require_calibration(value,"identity-knownness")
    for key in ("temperature","offset","minimum_known_probability","maximum_unknown_probability","minimum_visible_fraction"):
        if type(value.get(key)) not in (int,float) or not math.isfinite(value[key]):
            raise OwnedFault("invalid_calibration","Knownness needs its actual finite held-out calibration",field=key)
    if value["temperature"]<=0 or not 0<=value["maximum_unknown_probability"]<value["minimum_known_probability"]<=1 or not 0<value["minimum_visible_fraction"]<=1:
        raise OwnedFault("invalid_calibration","Knownness probability/visible-support domains differ")
    return value


def correction_functions(namespace,plan,entries):
    policy=knownness_policy(plan["knownness_calibration"])
    limits=plan["observation_repair_limits"]
    if type(limits.get("maximum_attempts")) is not int or limits["maximum_attempts"]<=0:
        raise OwnedFault("invalid_resource_profile","Observation correction needs an actual bounded iteration policy")
    f={}
    logit=arithmetic("div",arithmetic("add",var("logit"),const(policy["offset"])),const(policy["temperature"]))
    probability=arithmetic("div",const(1.0),arithmetic("add",const(1.0),arithmetic("exp",arithmetic("neg",arithmetic("max",const(-700),arithmetic("min",const(700),logit))))))
    f["identify.knownness"]=function(["logit","mask"],bind([
        ("probability",probability),
        ("coverage",arithmetic("div",length(filter_(var("mask"),"sample",var("sample"))),length(var("mask")))),
        ("supported",compare("ge",var("coverage"),const(policy["minimum_visible_fraction"]))),
    ],record(probability=var("probability"),visibleFraction=var("coverage"),supported=var("supported"),
        permitsIdentity=and_(var("supported"),compare("ge",var("probability"),const(policy["minimum_known_probability"]))),
        openSetUnknown=and_(var("supported"),compare("le",var("probability"),const(policy["maximum_unknown_probability"]))),
        calibration=const(policy["revision"]),canonicalWrite=const(False))))
    f["identify.scene-port"]=function(["port","subjects"],bind([
        ("matching",filter_(var("subjects"),"subject",compare("eq",get(var("subject"),"/region"),get(var("port"),"/subject_region")))),
        ("subject",require(compare("eq",length(var("matching")),const(1)),at(var("matching"),const(0)),"actual-scene-port-subject")),
    ],require(compare("in",get(var("port"),"/node"),keys(get(var("subject"),"/nodes"))),
        merge(var("port"),record(subject=get(var("subject"),"/identity"))),"actual-scene-port-node")))
    pair_support=and_(
        compare("eq",length(get(var("measured"),"/regions")),const(2)),
        compare("eq",length({"op":"unique","value":get(var("measured"),"/regions")}),const(2)),
        all_(get(var("measured"),"/regions"),"region",compare("in",var("region"),var("regions"))))
    measured_support=bind([("measured",at(var("quantities"),var("key")))],and_(
        compare("eq",get(var("measured"),"/source"),var("source")),
        branch(compare("eq",get(var("measured"),"/region"),const(None)),pair_support,
            compare("in",get(var("measured"),"/region"),var("regions")))))
    f["identify.scene-edge"]=function(["edge","subjects","catalog","relational","source"],bind([
        ("ports",map_(get(var("edge"),"/ports"),"port",call("identify.scene-port",var("port"),var("subjects")))),
        ("regions",{"op":"unique","value":map_(var("ports"),"port",get(var("port"),"/subject_region"))}),
        ("quantities",call("quantities",get(var("edge"),"/quantities"),var("catalog"),const(None))),
        ("valid",require(and_(compare("eq",length(var("ports")),length({"op":"unique","value":map_(var("ports"),"port",get(var("port"),"/role"))})),
            all_(keys(var("quantities")),"key",measured_support)),const(True),"scene-relation-actual-source-and-port-support")),
        ("pair_evidence",map_(filter_(get(var("relational"),"/pairs"),"pair",
            all_(get(var("pair"),"/regions"),"region",compare("in",var("region"),var("regions")))),"pair",
            record(ordinal=get(var("pair"),"/ordinal"),regions=get(var("pair"),"/regions"),state=get(var("pair"),"/state"),
                supportGeometry=get(var("pair"),"/thresholdSupportGeometry",None)))),
    ],merge(var("edge"),record(ports=var("ports"),quantities=var("quantities"),
        imagePlaneEvidence=record(inputDigest=get(var("relational"),"/inputDigest"),pairs=var("pair_evidence"),
            semanticRelationProven=const(False),hiddenDepthObserved=const(False)),canonicalWrite=const(False)))))
    f["identify.check"]=function(["reading","source","masks","taxonomy","catalog","knownness","relational","measurements"],bind([
        ("relational_source",require(and_(compare("eq",get(var("relational"),"/source"),var("source")),
            compare("eq",get(var("relational"),"/scorePolicy"),const("acquired-mask-calibration")),
            compare("eq",get(var("relational"),"/calibration"),const(plan["mask_calibration"]))),const(True),"same-source-and-acquired-relational-score-policy")),
        ("subjects",map_(get(var("reading"),"/subjects"),"subject",bind([
            ("graph",call("subject_graph",var("subject"),var("source"),var("masks"),var("taxonomy"),var("catalog"))),
        ],merge(var("graph"),record(knownness=call("identify.knownness",at(get(var("knownness"),"/values"),get(var("subject"),"/region")),at(var("masks"),get(var("subject"),"/region"))),
            appearanceLandmarks=get(at(var("measurements"),get(var("subject"),"/region")),"/appearanceLandmarks",None)))))),
        ("unique_subjects",require(compare("eq",length(var("subjects")),length({"op":"unique","value":map_(var("subjects"),"subject",get(var("subject"),"/region"))})),const(True),"one-observed-graph-per-subject-region")),
        ("image_observations",object_(get(var("reading"),"/image_attributes"),"attribute",get(var("attribute"),"/family"),
            require(compare("eq",get(at(get(var("taxonomy"),"/families"),get(var("attribute"),"/family")),"/scope"),const("image")),
                call("observation",var("attribute"),const(None),var("source"),const(None),var("taxonomy")),"actual-image-family-scope"))),
        ("unique_image",require(compare("eq",length(keys(var("image_observations"))),length(get(var("reading"),"/image_attributes"))),const(True),"unique-image-level-observations")),
        ("scene_relations",map_(get(var("reading"),"/scene_relations"),"edge",call("identify.scene-edge",var("edge"),var("subjects"),var("catalog"),var("relational"),var("source")))),
        ("unique_relations",require(compare("eq",length(var("scene_relations")),length({"op":"unique","value":map_(var("scene_relations"),"edge",get(var("edge"),"/id"))})),const(True),"unique-actual-scene-relations")),
    ],record(subjects=var("subjects"),imageObservations=var("image_observations"),sceneRelations=var("scene_relations"),canonicalWrite=const(False))))
    f["identify.interpret-step"]=function(["state","encoded","perception","measurement","taxonomy","source","masks"],branch(get(var("state"),"/finished"),var("state"),bind([
        ("field_context",call("construction.context",record(measurements=get(var("measurement"),"/summary"),
            imagePlaneRelations=get(var("measurement"),"/relational/context"),
            taxonomy=var("taxonomy"),counterexamples=get(var("state"),"/counterexamples")),get(var("encoded"),"/context"),get(var("encoded"),"/mask"))),
        ("evidence_context",get(native_invocation(namespace,entries["evidence_context"],record(features=get(var("perception"),"/features"),native=get(var("field_context"),"/context"))),"/result/outputs/context")),
        ("evidence_mask",record(shape=const([1,1,1,plan["context_capacity"]+plan["construction_profile"]["nodes"]+plan["instances"]]),
            values=concat(get(var("field_context"),"/mask/values"),const([1]*plan["instances"])))),
        ("decoded",get(native_invocation(namespace,entries["interpret"],record(context_tensor=var("evidence_context"),context_mask=var("evidence_mask"),
            value_schema=call("observation_schema",var("taxonomy"),get(var("measurement"),"/catalog")))),"/result")),
        ("attempts",map_(get(var("decoded"),"/values"),"proposal",record(proposal=var("proposal"),checked={"op":"attempt","value":call("identify.check",
            get(var("proposal"),"/value"),var("source"),var("masks"),var("taxonomy"),get(var("measurement"),"/catalog"),get(var("perception"),"/knownness"),get(var("measurement"),"/relational"),get(var("measurement"),"/measurements"))}))),
        ("readings",filter_(var("attempts"),"attempt",get(var("attempt"),"/checked/accepted"))),
        ("errors",map_(filter_(var("attempts"),"attempt",{"op":"not","value":get(var("attempt"),"/checked/accepted")}),"attempt",
            record(proposal=get(var("attempt"),"/proposal/value"),error=get(var("attempt"),"/checked/error")))),
        ("fingerprint",{"op":"digest","domain":"owned-identification-correction","value":var("errors")}),
        ("repeated",compare("in",var("fingerprint"),get(var("state"),"/history"))),
    ],record(readings=var("readings"),counterexamples=var("errors"),decoderComplete=get(var("decoded"),"/complete"),
        finished=or_(compare("gt",length(var("readings")),const(0)),{"op":"not","value":get(var("decoded"),"/complete")},var("repeated")),
        history=concat(get(var("state"),"/history"),array(var("fingerprint"))),
        trace=concat(get(var("state"),"/trace"),array(record(decoded=var("decoded"),attempts=var("attempts"),fieldProjection=get(var("field_context"),"/retained"),repeated=var("repeated"))))))))
    f["identify.interpret"]=function(["encoded","perception","measurement","taxonomy","source","masks"],{"op":"fold","value":range_(const(limits["maximum_attempts"])),
        "initial":const({"readings":[],"counterexamples":[],"decoderComplete":False,"finished":False,"history":[],"trace":[]}),
        "body":call("identify.interpret-step",var("acc"),var("encoded"),var("perception"),var("measurement"),var("taxonomy"),var("source"),var("masks"))})
    return f
