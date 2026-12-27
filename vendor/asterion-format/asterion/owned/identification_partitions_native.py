"""Portable owned duplicate/split partition reasoning over real source evidence."""
from __future__ import annotations

from .identification_partitions import partition_policy
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,arithmetic,integer
from .construction_native import range_,flat,and_,or_
from .identification_native import filter_,all_,keys
from .perceptual_native import total,square


def partition_functions(policy):
    policy=partition_policy(policy)
    f={}
    f["partition.feature"]=function(["features","region"],map_(range_(at(get(var("features"),"/shape"),const(2))),"channel",
        at(get(var("features"),"/values"),integer("add",integer("mul",var("region"),at(get(var("features"),"/shape"),const(2))),var("channel")))))
    a=at(get(at(var("measurements"),var("left")),"/landmarks"),var("index"))
    b=at(get(at(var("measurements"),var("right")),"/landmarks"),var("index"))
    distance=arithmetic("sqrt",total(map_(const([0,1]),"axis",arithmetic("div",square(arithmetic("sub",at(get(a,"/position"),var("axis")),at(get(b,"/position"),var("axis")))),
        arithmetic("add",at(at(get(a,"/covariance"),var("axis")),var("axis")),at(at(get(b,"/covariance"),var("axis")),var("axis")))))))
    coefficients=policy["logistic_coefficients"]
    logit=arithmetic("add",const(coefficients[0]),arithmetic("mul",const(coefficients[1]),var("iou")),
        arithmetic("mul",const(coefficients[2]),var("mean")),arithmetic("mul",const(coefficients[3]),var("cosine")),
        arithmetic("mul",const(coefficients[4]),arithmetic("div",length(var("common")),arithmetic("max",const(1),var("landmark_count")))))
    f["partition.pair"]=function(["left","right","masks","measurements","features"],bind([
        ("a",at(var("masks"),var("left"))),("b",at(var("masks"),var("right"))),
        ("intersection",length(filter_(range_(length(var("a"))),"pixel",and_(at(var("a"),var("pixel")),at(var("b"),var("pixel")))))),
        ("union",length(filter_(range_(length(var("a"))),"pixel",or_(at(var("a"),var("pixel")),at(var("b"),var("pixel")))))),
        ("iou",branch(compare("gt",var("union"),const(0)),arithmetic("div",var("intersection"),var("union")),const(0.0))),
        ("landmark_count",length(get(at(var("measurements"),var("left")),"/landmarks"))),
        ("common",map_(filter_(range_(var("landmark_count")),"index",and_(compare("eq",get(a,"/status"),const("observed-inferred")),compare("eq",get(b,"/status"),const("observed-inferred")))),"index",distance)),
        ("mean",branch(compare("gt",length(var("common")),const(0)),arithmetic("div",total(var("common")),length(var("common"))),const(None))),
        ("x",call("partition.feature",var("features"),var("left"))),("y",call("partition.feature",var("features"),var("right"))),
        ("norm",arithmetic("sqrt",arithmetic("mul",total(map_(var("x"),"value",square(var("value")))),total(map_(var("y"),"value",square(var("value"))))))),
        ("cosine",branch(compare("gt",var("norm"),const(0)),arithmetic("div",total(map_(range_(length(var("x"))),"i",arithmetic("mul",at(var("x"),var("i")),at(var("y"),var("i"))))),var("norm")),const(None))),
        ("supported",and_(compare("ge",length(var("common")),const(policy["minimum_shared_landmarks"])),compare("ne",var("cosine"),const(None)))),
        ("probability",branch(var("supported"),arithmetic("div",const(1.0),arithmetic("add",const(1.0),arithmetic("exp",arithmetic("neg",arithmetic("max",const(-700),arithmetic("min",const(700),logit)))))),const(None))),
    ],record(left=var("left"),right=var("right"),intersection=var("intersection"),union=var("union"),intersectionOverUnion=var("iou"),
        sharedLandmarks=length(var("common")),meanScaledLandmarkDistance=var("mean"),featureCosine=var("cosine"),duplicateProbability=var("probability"),
        state=branch(var("supported"),branch(compare("ge",var("probability"),const(policy["minimum_duplicate_probability"])),const("duplicate-inferred"),
            branch(compare("le",var("probability"),const(policy["maximum_distinct_probability"])),const("distinct-inferred"),const("ambiguous"))),const("ambiguous")),calibration=const(policy["revision"]))))
    # Solve signed mandatory equivalences and separations before optional
    # ambiguous pairs. Keep the actual source observations in their original
    # order; search order alone cannot change the admissible partitions.
    pairs=var("pairs")
    f["partition.schedule"]=function(["pairs"],concat(
        filter_(pairs,"pair",compare("eq",get(var("pair"),"/state"),const("duplicate-inferred"))),
        filter_(pairs,"pair",compare("eq",get(var("pair"),"/state"),const("distinct-inferred"))),
        filter_(pairs,"pair",compare("eq",get(var("pair"),"/state"),const("ambiguous")))))
    pair=var("pair")
    together=compare("gt",length(filter_(get(var("state"),"/groups"),"group",and_(
        compare("in",get(pair,"/left"),var("group")),compare("in",get(pair,"/right"),var("group"))))),const(0))
    # Restore canonical separation and score order, including every measured
    # pair, even when its binary choice was logically forced by other pairs.
    f["partition.finalize"]=function(["state","pairs"],bind([
        ("split",map_(pairs,"pair",{"op":"not","value":together})),
        ("separations",map_(filter_(range_(length(pairs)),"i",at(var("split"),var("i"))),"i",
            array(get(at(pairs,var("i")),"/left"),get(at(pairs,var("i")),"/right")))),
        ("score",{"op":"fold","value":range_(length(pairs)),"initial":const(0.0),"body":bind([
            ("p",get(at(pairs,var("item")),"/duplicateProbability")),
        ],arithmetic("add",var("acc"),branch(compare("eq",var("p"),const(None)),const(0.0),
            arithmetic("log",arithmetic("max",const(1e-300),branch(at(var("split"),var("item")),
                arithmetic("sub",const(1.0),var("p")),var("p")))))))}),
    ],merge(var("state"),record(separations=var("separations"),logProbability=var("score")))))
    f["partition.expand"]=function(["state","pair"],bind([
        ("left",at(filter_(get(var("state"),"/groups"),"group",compare("in",get(var("pair"),"/left"),var("group"))),const(0))),
        ("right",at(filter_(get(var("state"),"/groups"),"group",compare("in",get(var("pair"),"/right"),var("group"))),const(0))),
        ("joined",{"op":"sort","order":"numeric","value":{"op":"unique","value":concat(var("left"),var("right"))}}),
        ("choices",branch(compare("eq",get(var("pair"),"/state"),const("duplicate-inferred")),const([True]),
            branch(compare("eq",get(var("pair"),"/state"),const("distinct-inferred")),const([False]),const([False,True])))),
        ("admissible",filter_(var("choices"),"duplicate",branch(var("duplicate"),all_(get(var("state"),"/separations"),"pair",
            {"op":"not","value":and_(compare("in",at(var("pair"),const(0)),var("joined")),compare("in",at(var("pair"),const(1)),var("joined")))}),compare("ne",var("left"),var("right"))))),
    ],map_(var("admissible"),"duplicate",bind([
        ("groups",branch(and_(var("duplicate"),compare("ne",var("left"),var("right"))),
            {"op":"sort","order":"numeric","value":concat(filter_(get(var("state"),"/groups"),"group",and_(compare("ne",var("group"),var("left")),compare("ne",var("group"),var("right")))),array(var("joined"))),"key":at(var("item"),const(0))},get(var("state"),"/groups"))),
        ("p",get(var("pair"),"/duplicateProbability")),
        ("score",branch(compare("eq",var("p"),const(None)),const(0.0),arithmetic("log",arithmetic("max",const(1e-300),branch(var("duplicate"),var("p"),arithmetic("sub",const(1.0),var("p"))))))),
    ],record(groups=var("groups"),separations=branch(var("duplicate"),get(var("state"),"/separations"),concat(get(var("state"),"/separations"),array(array(get(var("pair"),"/left"),get(var("pair"),"/right"))))),
        logProbability=arithmetic("add",get(var("state"),"/logProbability"),var("score")))))))
    f["partition.stage"]=function(["state","pairs"],branch(get(var("state"),"/paused"),var("state"),bind([
        ("position",get(var("state"),"/pairIndex")),
    ],branch(or_(compare("ge",var("position"),length(var("pairs"))),compare("ge",var("position"),const(policy["maximum_pairs_per_stage"]))),
        merge(var("state"),record(paused=compare("lt",var("position"),length(var("pairs"))),reason=const("pair-stage-bound"))),bind([
            ("proposed",flat(map_(get(var("state"),"/frontier"),"candidate",call("partition.expand",var("candidate"),at(var("pairs"),var("position")))))),
        ],branch(compare("gt",length(var("proposed")),const(policy["maximum_frontier_states"])),merge(var("state"),record(paused=const(True),reason=const("frontier-bound"))),
            record(pairIndex=integer("add",var("position"),const(1)),frontier=var("proposed"),paused=compare("eq",length(var("proposed")),const(0)),reason=const("conflicting-calibrated-partition-evidence"))))))))
    f["partition.group"]=function(["regions","subjects","masks","source"],record(
        identity={"op":"digest","domain":"owned-perceived-subject-group","value":record(source=var("source"),regions=var("regions"))},
        regions=var("regions"),members=filter_(var("subjects"),"subject",compare("in",get(var("subject"),"/region"),var("regions"))),
        mask=map_(range_(length(at(var("masks"),at(var("regions"),const(0))))),"pixel",compare("gt",length(filter_(var("regions"),"region",at(at(var("masks"),var("region")),var("pixel")))),const(0))),
        source=var("source"),evidencePolicy=const("one correlated source group; no multiplied member likelihood"),canonicalWrite=const(False)))
    f["partition.all"]=function(["subjects","masks","measurements","features","source"],bind([
        ("regions",{"op":"sort","order":"numeric","value":map_(var("subjects"),"subject",get(var("subject"),"/region"))}),
        ("pairs",flat(map_(var("regions"),"left",map_(filter_(var("regions"),"right",compare("gt",var("right"),var("left"))),"right",
            call("partition.pair",var("left"),var("right"),var("masks"),var("measurements"),var("features")))))),
        ("searchPairs",call("partition.schedule",var("pairs"))),
        ("state",{"op":"fold","value":range_(length(var("searchPairs"))),"initial":record(pairIndex=const(0),paused=const(False),reason=const(None),
            frontier=array(record(groups=map_(var("regions"),"region",array(var("region"))),separations=const([]),logProbability=const(0.0)))),
            "body":call("partition.stage",var("acc"),var("searchPairs"))}),
        ("complete",compare("eq",get(var("state"),"/pairIndex"),length(var("pairs")))),
        ("alternatives",branch(var("complete"),map_(get(var("state"),"/frontier"),"candidate",merge(call("partition.finalize",var("candidate"),var("pairs")),record(subjects=map_(get(var("candidate"),"/groups"),"group",
            call("partition.group",var("group"),var("subjects"),var("masks"),var("source")))))),const([]))),
    ],record(complete=var("complete"),alternatives=var("alternatives"),pairs=var("pairs"),calibration=const(policy["revision"]),canonicalWrite=const(False),
        continuation=branch(var("complete"),const(None),merge(var("state"),record(source=var("source"),calibration=const(policy["revision"]),searchPairs=var("searchPairs"),requiresAuthenticatedTaskResume=const(True)))))))
    f["partition.decisions"]=function(["partition","decisions"],map_(get(var("partition"),"/subjects"),"group",bind([
        ("ids",map_(get(var("group"),"/members"),"subject",get(var("subject"),"/identity"))),
        ("members",filter_(var("decisions"),"decision",compare("in",get(var("decision"),"/subject"),var("ids")))),
        ("identities",{"op":"unique","value":map_(var("members"),"member",get(var("member"),"/identity"))}),
        ("statuses",{"op":"unique","value":map_(var("members"),"member",get(var("member"),"/status"))}),
        ("valid",and_(compare("eq",length(var("members")),length(var("ids"))),compare("eq",length(var("identities")),const(1)),compare("ne",at(var("identities"),const(0)),const(None)))),
    ],record(subject=get(var("group"),"/identity"),identity=branch(var("valid"),at(var("identities"),const(0)),const(None)),status=branch(var("valid"),const("identified-inferred"),
        branch(compare("eq",length(var("statuses")),const(1)),at(var("statuses"),const(0)),const("ambiguous-or-unresolved-members"))),
        members=var("members"),evidencePolicy=const("correlated source observations are not multiplied"),canonical_write=const(False)))))
    return f
