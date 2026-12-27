"""Authenticated native E08 continuation with retained evidence pages.

Perception is acquired once. Exact source masks, evidence, K07/K01 pins and
branch state survive interruption in the existing task journal. Only one
candidate page and a depth-first partition frontier stay active. Completed
comparison graphs, taxonomy rejection traces and partitions become actual
native artifacts, with exact decision statistics and references retained.
"""
from __future__ import annotations
from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,integer,native_invocation,native_result,scoped_request
from .construction_native import and_,or_,range_,flat
from .identification_native import filter_,all_
from .identification_pages_native import page_functions, empty_scan

def substitute(value,replacement):
    if isinstance(value,list):return [substitute(child,replacement) for child in value]
    if not isinstance(value,dict) or value.get("op")=="const":return value
    if value.get("op")=="input":return get(replacement,value["path"]) if value.get("path") else replacement
    return {key:substitute(child,replacement) for key,child in value.items()}

def replace_at(values,index,value):
    return map_(range_(length(values)),"replaceIndex",branch(compare("eq",var("replaceIndex"),index),value,at(values,var("replaceIndex"))))

def identification_task_program(namespace,plan,entries,functions,capture):
    if not plan.get("mechanism_identity"):
        raise OwnedFault("incomplete_plan","Recognition continuation requires its exact signed mechanism")
    functions={**functions, **page_functions(namespace,plan,entries)}
    def define(name,args,body):functions[name]=function(args,body)
    define("candidate.has-retained-work",["candidate"],and_(
        compare("eq",get(var("candidate"),"/graph/globalOptimumWithinTolerance",False),const(False)),
        compare("ne",get(var("candidate"),"/graph/continuation",None),const(None)),
        or_(compare("eq",get(var("candidate"),"/graph/continuation/coverage",None),const("authenticated-durable-owner-mechanism-state")),
            compare("eq",get(var("candidate"),"/graph/continuationRetention",None),const("authenticated task checkpoint under renewed live source authorization")))))
    define("candidate.resume-slice",["scan","subject","characters"],bind([
        ("candidates",get(var("scan"),"/candidates")),
        ("pending",filter_(range_(length(var("candidates"))),"index",call("candidate.has-retained-work",at(var("candidates"),var("index")))))],
        branch(compare("eq",length(var("pending")),const(0)),merge(var("scan"),record(blocked=const(False))),bind([
            ("index",at(var("pending"),const(0))),
            ("candidate",call("compare_character",at(var("candidates"),var("index")),var("subject"),var("characters"),const(plan["graph_work_per_candidate"])))],
            merge(var("scan"),record(candidates=replace_at(var("candidates"),var("index"),var("candidate")),
                blocked=compare("eq",get(var("candidate"),"/graph/resourceLimit",None),const("frontier-capacity"))))))))
    raw={"op":"input","path":""};captured=get(raw,"/request");context=var("taskContext")
    normalized={name:branch(compare("eq",get(captured,"/"+name,None),const(None)),const(value),get(captured,"/"+name)) for name,value in plan["request_defaults"].items()}
    request=merge(captured,record(**normalized))
    define("identify.capture",["request"],substitute(capture,var("request")))
    define("partition.begin-task",["observed","evidence"],bind([
        ("regions",{"op":"sort","order":"numeric","value":map_(get(var("observed"),"/subjects"),"subject",get(var("subject"),"/region"))}),
        ("pairs",flat(map_(var("regions"),"left",map_(filter_(var("regions"),"right",compare("gt",var("right"),var("left"))),"right",
            call("partition.pair",var("left"),var("right"),get(var("evidence"),"/masks"),get(var("evidence"),"/measurement/measurements"),get(var("evidence"),"/perception/features"))))))],
        record(pairs=var("pairs"),searchPairs=call("partition.schedule",var("pairs")),stack=array(record(pairIndex=const(0),groups=map_(var("regions"),"region",array(var("region"))),separations=const([]),logProbability=const(0.0))),
            alternatives=const([]),pages=const([]),count=const(0),unique=const(None),visited=const(0),complete=const(False),calibration=const(plan["partition_calibration"]["revision"]))))
    state=var("state");stack=get(state,"/stack");last=integer("sub",length(stack),const(1))
    define("partition.depth-step",["state"],branch(compare("eq",length(stack),const(0)),merge(state,record(complete=const(True))),bind([
        ("current",at(stack,last)),("rest",map_(range_(last),"index",at(stack,var("index")))),
        ("leaf",compare("eq",get(var("current"),"/pairIndex"),length(get(state,"/pairs")))),
        ("expanded",branch(var("leaf"),const([]),map_(call("partition.expand",var("current"),at(branch(compare("eq",get(state,"/searchPairs",None),const(None)),get(state,"/pairs"),get(state,"/searchPairs")),get(var("current"),"/pairIndex"))),"candidate",
            merge(var("candidate"),record(pairIndex=integer("add",get(var("current"),"/pairIndex"),const(1))))))),
        ("stack",concat(var("rest"),var("expanded")))],merge(state,record(stack=var("stack"),visited=integer("add",get(state,"/visited"),const(1)),complete=compare("eq",length(var("stack")),const(0)),
            alternatives=branch(var("leaf"),concat(get(state,"/alternatives"),array(call("partition.finalize",var("current"),get(state,"/pairs")))),get(state,"/alternatives")))))))
    define("partition.task-slice",["state"],{"op":"fold","value":range_(const(plan["partition_calibration"]["maximum_pairs_per_stage"])),"initial":state,
        # Materialize at most one potentially large subject-mask alternative
        # per page. This is a working-set boundary, not a search count limit.
        "body":branch(or_(get(var("acc"),"/complete"),compare("gt",length(get(var("acc"),"/alternatives")),const(0))),var("acc"),call("partition.depth-step",var("acc")))})
    evidence=var("evidence");reading=var("reading");tax=get(evidence,"/taxonomy_handle");operations=get(evidence,"/taxonomy_profile/operations")
    traversal=lambda subject,observations,scenery:branch(compare("eq",tax,const(None)),get(native_invocation(namespace,entries["default_taxonomy"],record(subject=subject,observations=observations,sceneryOnly=scenery)),"/result"),
        get({"op":"native.invoke","request":scoped_request(tax,operation=at(operations,const("taxonomy.traverse")),inputs=record(subject=subject,observations=observations,sceneryOnly=scenery))},"/result"))
    define("identify.task-initialize",["request"],bind([("evidence",call("identify.capture",var("request")))],record(
        evidence=evidence,cursor=const(0),phase=const("comparisons"),artifacts=const([]),interpretations=map_(get(evidence,"/interpretation/readings"),"reading",bind([
            ("observed",get(reading,"/checked/value"))],
            record(observed=var("observed"),proposal=get(reading,"/proposal"),scene=const(None),partition=call("partition.begin-task",var("observed"),evidence),
                identifications=const([]),subjectCursor=const(0),subjectCharacterization=const(None),candidateState=const(empty_scan())))))))
    current=var("current");cursor=get(state,"/cursor");interpretations=get(state,"/interpretations")
    empty=const(empty_scan())
    page_ready=all_(get(var("scan"),"/candidates"),"candidate",compare("eq",call("candidate.has-retained-work",var("candidate")),const(False)))
    page_write=call("evidence.page",var("scope"),const("candidate-comparisons"),get(evidence,"/source"),
        record(reading=cursor,subject=get(var("subject"),"/identity"),ordinal=length(get(var("scan"),"/pages")),
            start=get(var("scan"),"/summary/count"),count=length(get(var("scan"),"/candidates"))),
        record(candidates=get(var("scan"),"/candidates"),trace=get(var("scan"),"/trace"),taxonomy=tax,
            cursor=get(var("scan"),"/cursor"),pageScanComplete=get(var("scan"),"/complete")))
    # Retain a compact, byte-addressed projection alongside the original
    # graph page. The projection is generated by the same authenticated
    # producer from the actual completed graph rows, never by the caller.
    raw_candidate=var("candidate")
    graph=get(raw_candidate,"/graph")
    examined=and_(compare("eq",get(raw_candidate,"/status"),const("compared-inferred")),
        compare("ne",get(raw_candidate,"/probability",None),const(None)),get(graph,"/globalOptimumWithinTolerance",False),
        compare("gt",length(get(graph,"/assignments",[])),const(0)))
    projection_write=call("evidence.page",var("scope"),const("identity-band-projection"),get(evidence,"/source"),
        get(var("written"),"/page/selection"),record(originalPage=get(var("written"),"/page"),taxonomy=tax,
            admitted=length(get(var("scan"),"/candidates")),cursor=get(var("scan"),"/cursor"),pageScanComplete=get(var("scan"),"/complete"),
            examined=map_(filter_(get(var("scan"),"/candidates"),"candidate",examined),"candidate",record(
                identity=get(raw_candidate,"/identity"),bestCost=get(graph,"/bestCost"),assignments=length(get(graph,"/assignments"))))))
    close_page=bind([("written",page_write),("projection",projection_write),
        ("summary",call("candidate.reduce-page",get(var("scan"),"/summary"),get(var("scan"),"/candidates"),get(var("written"),"/page")))],
        record(scan=merge(var("scan"),record(candidates=const([]),trace=const([]),loaded=const(False),summary=var("summary"),
            pages=concat(get(var("scan"),"/pages"),array(merge(get(var("written"),"/page"),record(identityBandProjection=get(var("projection"),"/page"))))))),
            artifacts=concat(get(state,"/artifacts"),array(get(var("written"),"/artifact"),get(var("projection"),"/artifact")))))
    close_page=branch(and_(page_ready,compare("ne",tax,const(None))),close_page,record(scan=var("scan"),artifacts=get(state,"/artifacts")))
    define("identify.compare-slice",["state","request","scope"],branch(compare("ge",cursor,length(interpretations)),merge(state,record(phase=const("partitions"),cursor=const(0))),bind([
        ("evidence",get(state,"/evidence")),("current",at(interpretations,cursor)),("subjects",get(current,"/observed/subjects"))],
        branch(compare("ge",get(current,"/subjectCursor"),length(var("subjects"))),bind([
            # Image-specific traversal is legal only after this reading's subject families.
            ("scene",traversal(const(None),get(current,"/observed/imageObservations"),compare("eq",length(var("subjects")),const(0))))],
            merge(state,record(cursor=integer("add",cursor,const(1)),
                interpretations=replace_at(interpretations,cursor,merge(current,record(scene=var("scene"))))))),bind([
            ("subject",at(var("subjects"),get(current,"/subjectCursor"))),
            ("savedCharacterization",get(current,"/subjectCharacterization",None)),
            # Persist the actual precomparison traversal across candidate and graph slices.
            ("characterization",branch(compare("eq",var("savedCharacterization"),const(None)),
                traversal(get(var("subject"),"/identity"),get(var("subject"),"/observations"),const(False)),
                var("savedCharacterization"))),
            ("scan",branch(compare("eq",tax,const(None)),merge(empty,record(complete=const(True),loaded=const(True))),
                branch(get(current,"/candidateState/loaded"),call("candidate.resume-slice",get(current,"/candidateState"),var("subject"),get(var("request"),"/characters",[])),
                    merge(get(current,"/candidateState"),merge(call("candidate_page",get(current,"/candidateState"),tax,operations,var("subject"),get(evidence,"/taxonomy_profile/data/taxonomy"),
                        get(var("request"),"/characters",[]),const(plan["candidate_page_size"]),const(plan["graph_work_per_candidate"]),
                        get(var("request"),"/pregraphFit",None),record(namespace=const(namespace),
                            revision=get(var("request"),"/revision"),mechanism=const(plan["operation"]))),record(loaded=const(True))))))),
            ("comparisonFinished",and_(get(var("scan"),"/complete"),page_ready)),("closed",close_page),
            ("updated",branch(var("comparisonFinished"),bind([
                ("classificationComplete",all_(get(var("characterization"),"/rows"),"row",compare("in",get(var("row"),"/observation/status"),const(["accepted","inapplicable"])))),
                ("decision",branch(compare("eq",tax,const(None)),record(subject=get(var("subject"),"/identity"),identity=const(None),status=const("characterized-with-owned-default"),
                    canonical_write=const(False),corpusIdentityAuthority=const(False),pageScanComplete=const(True),complete=var("classificationComplete")),call("identity.paged-decision",get(var("closed"),"/scan"),var("subject"),tax)))],
                merge(current,record(subjectCursor=integer("add",get(current,"/subjectCursor"),const(1)),subjectCharacterization=const(None),candidateState=empty,
                    identifications=concat(get(current,"/identifications"),array(merge(var("decision"),record(characterization=var("characterization"),classificationComplete=var("classificationComplete"),
                        complete=and_(get(var("decision"),"/complete"),var("classificationComplete"))))))))),
                merge(current,record(candidateState=get(var("closed"),"/scan"),subjectCharacterization=var("characterization")))))],
            merge(state,record(artifacts=get(var("closed"),"/artifacts"),interpretations=replace_at(interpretations,cursor,var("updated")),
                phase=branch(get(var("scan"),"/blocked",False),const("comparison-resource-bound"),const("comparisons")))))))))
    # Classification precedes partition materialization. A finished page retains
    # actual subject masks and their correlated-member decisions together.
    materialized=map_(get(var("partition"),"/alternatives"),"candidate",bind([
        ("partition",merge(var("candidate"),record(subjects=map_(get(var("candidate"),"/groups"),"group",
            call("partition.group",var("group"),get(current,"/observed/subjects"),get(evidence,"/masks"),get(evidence,"/source"))))))],
        merge(var("partition"),record(identifications=call("partition.decisions",var("partition"),get(current,"/identifications"))))))
    partition_write=call("evidence.page",var("scope"),const("subject-partitions"),get(evidence,"/source"),
        record(reading=cursor,ordinal=length(get(var("partition"),"/pages")),start=get(var("partition"),"/count"),count=length(var("alternatives"))),
        record(alternatives=var("alternatives"),calibration=get(var("partition"),"/calibration"),canonicalWrite=const(False)))
    partition_flush=bind([("written",partition_write),("count",integer("add",get(var("partition"),"/count"),length(var("alternatives"))))],
        record(partition=merge(var("partition"),record(alternatives=const([]),count=var("count"),
            unique=branch(compare("eq",var("count"),const(1)),branch(compare("eq",get(var("partition"),"/count"),const(0)),at(var("alternatives"),const(0)),get(var("partition"),"/unique")),const(None)),
            pages=concat(get(var("partition"),"/pages"),array(get(var("written"),"/page"))))),
            artifacts=concat(get(state,"/artifacts"),array(get(var("written"),"/artifact")))))
    define("identify.partition-slice",["state","scope"],branch(compare("ge",cursor,length(interpretations)),merge(state,record(phase=const("complete"))),bind([
        ("evidence",get(state,"/evidence")),("current",at(interpretations,cursor)),("partition",call("partition.task-slice",get(current,"/partition"))),
        ("alternatives",materialized),("flushed",branch(compare("eq",length(var("alternatives")),const(0)),
            record(partition=var("partition"),artifacts=get(state,"/artifacts")),partition_flush))],
        merge(state,record(artifacts=get(var("flushed"),"/artifacts"),
            interpretations=replace_at(interpretations,cursor,merge(current,record(partition=get(var("flushed"),"/partition")))),
            cursor=branch(get(var("partition"),"/complete"),integer("add",cursor,const(1)),cursor))))))
    result_readings=map_(get(state,"/interpretations"),"reading",merge(get(reading,"/observed"),record(proposal=get(reading,"/proposal"),
        scene=get(reading,"/scene"),identifications=get(reading,"/identifications"),partitions=record(complete=get(reading,"/partition/complete"),
            alternatives=branch(compare("eq",get(reading,"/partition/count"),const(1)),array(get(reading,"/partition/unique")),const([])),
            alternativeCount=get(reading,"/partition/count"),alternativePages=get(reading,"/partition/pages"),alternativeStorage=const("actual-native-evidence-pages/1"),
            alternativesInlineComplete=compare("le",get(reading,"/partition/count"),const(1)),pairs=get(reading,"/partition/pairs"),
            calibration=get(reading,"/partition/calibration"),visited=get(reading,"/partition/visited"),canonicalWrite=const(False)))))
    only=at(var("interpretations"),const(0))
    define("identify.task-result",["state"],bind([
        ("evidence",get(state,"/evidence")),("interpretations",result_readings),
        ("unique",and_(get(evidence,"/interpretation/decoderComplete"),compare("eq",length(var("interpretations")),const(1)),
            get(only,"/partitions/complete"),compare("eq",get(only,"/partitions/alternativeCount"),const(1))))],
        record(source=get(evidence,"/source"),pixels=get(evidence,"/pixels"),observations=get(evidence,"/perception"),masks=get(evidence,"/masks"),measurements=get(evidence,"/measurement"),
            interpretations=var("interpretations"),correction=get(evidence,"/interpretation"),
            regionSubjects=branch(compare("eq",length(var("interpretations")),const(1)),get(only,"/subjects"),const([])),
            subjects=branch(var("unique"),get(at(get(only,"/partitions/alternatives"),const(0)),"/subjects"),const([])),
            identifications=branch(var("unique"),get(at(get(only,"/partitions/alternatives"),const(0)),"/identifications"),const([])),
            scene=branch(var("unique"),get(only,"/scene"),const(None)),scene_relations=branch(var("unique"),get(only,"/sceneRelations"),const([])),
            interpretationState=branch(var("unique"),const("grounded-interpretation"),branch(or_(compare("gt",length(var("interpretations")),const(1)),
                compare("gt",length(filter_(var("interpretations"),"reading",compare("gt",get(reading,"/partitions/alternativeCount"),const(1)))),const(0))),const("ambiguous-interpretation"),const("unresolved-interpretation"))),
            taxonomy=get(evidence,"/taxonomy_handle"),canonical_write=const(False),calibrations=const({key:plan[key] for key in ("mask_calibration","observation_calibration","identity_calibration","knownness_calibration","partition_calibration")}),
            evidenceStorage=const("actual-native-evidence-pages/1"),ownedOperations=const(entries),empiricalAcceptance=const("pending"),traversalComplete=const(True))))
    scope={"op":"digest","domain":"owned-E08-authenticated-recognition/2","value":record(request=request,entry=get(context,"/entry"),context=get(context,"/context"),
        pins=get(context,"/pins"),dependencies=get(context,"/dependencyFingerprints"),numericPolicy=get(context,"/numericPolicy"))}
    prior=get(context,"/continuation");first=compare("eq",get(context,"/checkpoint/stage"),const(0));complete=compare("eq",get(var("next"),"/phase"),const("complete"))
    final_payload=merge(call("identify.task-result",var("next")),record(
        identityBandProducer=record(namespace=const(namespace),revision=get(request,"/revision"),mechanism=const(plan["operation"]))))
    partial_payload=record(source=get(var("next"),"/evidence/source"),phase=get(var("next"),"/phase"),interpretationCursor=get(var("next"),"/cursor"),
        progress=map_(get(var("next"),"/interpretations"),"reading",record(partitionComplete=get(reading,"/partition/complete"),partitionVisited=get(reading,"/partition/visited"),
            partitionAlternatives=get(reading,"/partition/count"),subjectCursor=get(reading,"/subjectCursor"),candidateCursor=get(reading,"/candidateState/cursor"),
            completedComparisons=get(reading,"/candidateState/summary/count"))),
        traversalComplete=const(False),canonical_write=const(False),empiricalAcceptance=const("pending"))
    stage=bind([("scope",scope),("valid",branch(first,const(True),require(and_(compare("eq",get(prior,"/schema"),const("asterion.identification-continuation/2")),compare("eq",get(prior,"/scope"),var("scope"))),const(True),"authenticated-recognition-source-and-calibration-scope"))),
        ("state",branch(first,call("identify.task-initialize",request),get(prior,"/recognition"))),
        ("next",branch(first,state,branch(compare("eq",get(state,"/phase"),const("partitions")),call("identify.partition-slice",state,var("scope")),call("identify.compare-slice",state,request,var("scope"))))),
        ("payload",branch(complete,final_payload,partial_payload)),
        ("output",substitute(native_result("E08",namespace,plan,payload=var("payload"),construction=var("payload")),request))],
        record(protocol=const("asterion.continuation/1"),status=branch(complete,const("completed"),
            branch(compare("eq",get(var("next"),"/phase"),const("comparison-resource-bound")),const("paused"),const("yielded"))),phase=get(var("next"),"/phase"),nativeState=merge(var("output"),record(artifacts=get(var("next"),"/artifacts"))),
            continuation=branch(complete,const(None),record(schema=const("asterion.identification-continuation/2"),scope=var("scope"),recognition=var("next"))),
            retainedArtifacts=map_(get(context,"/artifacts/artifacts"),"artifact",get(var("artifact"),"/artifact"))))
    authentic=and_(compare("eq",get(raw,"/protocol"),const("asterion.continuation/1")),compare("eq",get(context,"/protocol"),const("asterion.task-context/1")),get(context,"/authenticated"),
        compare("eq",get(context,"/entry/mechanism"),const(plan["mechanism_identity"])),compare("eq",get(context,"/entry/namespace"),const(namespace)),compare("eq",get(context,"/entry/revision"),get(captured,"/revision")),
        compare("eq",get(context,"/request"),captured),compare("eq",get(context,"/context"),get(raw,"/context")),
        *[compare("eq",get(context,"/task/"+key),get(raw,"/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,
        "body":bind([("taskContext",{"op":"native.query","request":const({"operation":"taskContext"})})],require(authentic,stage,"live-host-authenticated-identification-task"))}
