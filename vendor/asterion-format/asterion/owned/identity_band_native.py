"""Owned E08 slate extraction from actual leased retained inference."""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import arithmetic,integer,length,native_invocation,resource_functions,scoped_request
from .construction_native import and_,all_


def identity_band_program(namespace,decoder_operation,maximum_page_bytes, *, calibration_pin=None):
    if type(maximum_page_bytes) is not int or maximum_page_bytes<=0:
        raise OwnedFault("invalid_resource_profile","Identity slate extraction requires an actual bounded evidence page reader")
    inputs={"op":"input","path":""}
    source=get(inputs,"/constructionSource")
    record_id=get(source,"/object")
    functions=resource_functions()

    def define(name,parameters,body):
        functions[name]=function(parameters,body)

    def filter_(value,name,predicate):
        return {"op":"filter","value":value,"itemName":name,"body":predicate}

    def unique(value):
        return {"op":"unique","value":value}

    def exact_pair(rows,role,value):
        return filter_(rows,role,compare("eq",get(var(role),"/identity"),value))

    def scope_read(handle):
        return {"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
                 id=get(handle,"/object"),pointer=const(""))}

    graph=get(var("candidate"),"/graph")
    define("slate.examined",["candidate"],and_(
        compare("eq",get(var("candidate"),"/status"),const("compared-inferred")),
        compare("ne",get(var("candidate"),"/probability",None),const(None)),
        get(graph,"/globalOptimumWithinTolerance",False),
        compare("gt",length(get(graph,"/assignments",[])),const(0))))
    define("slate.leading",["candidates","decision"],map_(filter_(var("candidates"),"candidate",and_(
        call("slate.examined",var("candidate")),
        compare("in",get(var("candidate"),"/identity"),array(
            get(var("decision"),"/rankSummary/best/identity"),get(var("decision"),"/rankSummary/runner/identity"))))),
        "candidate",record(identity=get(var("candidate"),"/identity"),bestCost=get(graph,"/bestCost"),assignments=length(get(graph,"/assignments")))))
    define("slate.leader",["retained","identity"],bind([
        ("matching",exact_pair(var("retained"),"candidate",var("identity"))),
        ("row",require(compare("eq",length(var("matching")),const(1)),at(var("matching"),const(0)),
                       "exactly-one-actually-examined-native-leader"))],
        arithmetic("div",get(var("row"),"/bestCost"),get(var("row"),"/assignments"))))

    page=var("page")
    decoded=var("decoded")
    value=get(decoded,"/value")
    selection=get(value,"/selection")
    candidates=get(value,"/content/candidates")
    ordinal=get(var("prior"),"/ordinal")
    examined=map_(filter_(candidates,"candidate",call("slate.examined",var("candidate"))),
                  "candidate",get(var("candidate"),"/identity"))
    page_args=["source","page","prior","decision","evidence","pageCount","examinedLimit"]
    define("slate.full-page",page_args,bind([
        ("resource",call("read_resource_bounded",merge(var("source"),record(object=get(page,"/resource"))),const(maximum_page_bytes))),
        ("decoded",get(native_invocation(namespace,decoder_operation,record(bytes=get(var("resource"),"/bytes"))),"/result")),
        ("valid",require(and_(
            compare("eq",get(var("resource"),"/metadata/mime"),const("application/json")),
            compare("eq",get(var("resource"),"/resourcePin/sha256"),get(page,"/sha256")),
            compare("eq",get(decoded,"/sourceSha256"),get(page,"/sha256")),
            compare("eq",get(value,"/schema"),const("asterion.recognition-evidence-page/1")),
            compare("eq",get(value,"/kind"),const("candidate-comparisons")),
            compare("eq",get(value,"/scope"),get(page,"/scope")),
            compare("eq",get(value,"/source"),get(var("evidence"),"/source")),
            compare("eq",selection,get(page,"/selection")),
            compare("eq",get(selection,"/subject"),get(var("decision"),"/subject")),
            compare("eq",get(selection,"/ordinal"),ordinal),
            compare("eq",get(selection,"/start"),get(var("prior"),"/admitted")),
            compare("eq",get(selection,"/count"),length(candidates)),
            compare("eq",get(value,"/content/taxonomy"),get(var("evidence"),"/taxonomy")),
            branch(compare("eq",integer("add",ordinal,const(1)),var("pageCount")),
                and_(get(value,"/content/pageScanComplete"),compare("eq",get(value,"/content/cursor"),const(None))),
                compare("eq",get(value,"/content/pageScanComplete"),const(False)))),
            const(True),"exact-retained-candidate-page-bytes-and-full-scan-frontier"))],
        bind([("examined",examined),
              ("withinClaimedScan",require(compare("le",integer("add",length(get(var("prior"),"/examined")),length(var("examined"))),
                  var("examinedLimit")),const(True),"bounded-actual-examined-candidate-roster"))],
            record(ordinal=integer("add",ordinal,const(1)),admitted=integer("add",get(var("prior"),"/admitted"),length(candidates)),
                examined=concat(get(var("prior"),"/examined"),var("examined")),
                leaders=concat(get(var("prior"),"/leaders"),call("slate.leading",candidates,var("decision")))))))
    # New producer editions retain the exact compact projection bytes, so
    # calibration never needs to reload every detailed correspondence graph.
    # Older retained outputs continue through the full graph verification.
    projection=get(page,"/identityBandProjection")
    content=get(value,"/content")
    parent=get(content,"/originalPage")
    compact=get(content,"/examined")
    compact_ids=map_(compact,"candidate",get(var("candidate"),"/identity"))
    define("slate.projected-page",page_args,bind([
        ("resource",call("read_resource_bounded",merge(var("source"),record(object=get(projection,"/resource"))),const(maximum_page_bytes))),
        ("decoded",get(native_invocation(namespace,decoder_operation,record(bytes=get(var("resource"),"/bytes"))),"/result")),
        ("valid",require(and_(
            compare("eq",get(var("resource"),"/metadata/mime"),const("application/json")),
            compare("eq",get(var("resource"),"/resourcePin/sha256"),get(projection,"/sha256")),
            compare("eq",get(decoded,"/sourceSha256"),get(projection,"/sha256")),
            compare("eq",get(value,"/schema"),const("asterion.recognition-evidence-page/1")),
            compare("eq",get(value,"/kind"),const("identity-band-projection")),
            compare("eq",get(projection,"/kind"),const("identity-band-projection")),
            compare("eq",get(page,"/kind"),const("candidate-comparisons")),
            compare("ne",get(projection,"/resource"),get(page,"/resource")),
            compare("eq",get(value,"/scope"),get(page,"/scope")),
            compare("eq",get(value,"/scope"),get(projection,"/scope")),
            compare("eq",get(value,"/source"),get(var("evidence"),"/source")),
            compare("eq",selection,get(projection,"/selection")),compare("eq",selection,get(page,"/selection")),
            *[compare("eq",get(parent,"/"+field),get(page,"/"+field)) for field in ("resource","sha256","mime","kind","selection","scope","contentDigest")],
            compare("eq",get(selection,"/subject"),get(var("decision"),"/subject")),
            compare("eq",get(selection,"/ordinal"),ordinal),
            compare("eq",get(selection,"/start"),get(var("prior"),"/admitted")),
            compare("eq",get(selection,"/count"),get(content,"/admitted")),
            compare("le",length(compact),get(content,"/admitted")),
            compare("eq",get(content,"/taxonomy"),get(var("evidence"),"/taxonomy")),
            all_(compact,"candidate",and_(compare("gt",get(var("candidate"),"/assignments"),const(0)),compare("ge",get(var("candidate"),"/bestCost"),const(0)))),
            branch(compare("eq",integer("add",ordinal,const(1)),var("pageCount")),
                and_(get(content,"/pageScanComplete"),compare("eq",get(content,"/cursor"),const(None))),
                compare("eq",get(content,"/pageScanComplete"),const(False)))),const(True),"actual-native-projection-bytes-bound-to-graph-page-and-scan")),
        ("examined",compact_ids),
        ("withinClaimedScan",require(compare("le",integer("add",length(get(var("prior"),"/examined")),length(var("examined"))),var("examinedLimit")),
            const(True),"bounded-actual-examined-candidate-roster"))],
        record(ordinal=integer("add",ordinal,const(1)),admitted=integer("add",get(var("prior"),"/admitted"),get(content,"/admitted")),
            examined=concat(get(var("prior"),"/examined"),var("examined")),leaders=concat(get(var("prior"),"/leaders"),
                filter_(compact,"candidate",compare("in",get(var("candidate"),"/identity"),array(
                    get(var("decision"),"/rankSummary/best/identity"),get(var("decision"),"/rankSummary/runner/identity"))))))))
    define("slate.page",page_args,branch(compare("eq",get(page,"/identityBandProjection",None),const(None)),
        call("slate.full-page",*[var(arg) for arg in page_args]),call("slate.projected-page",*[var(arg) for arg in page_args])))
    subject=get(inputs,"/subject")
    producer=get(var("evidence"),"/identityBandProducer")
    knownness=get(var("member"),"/knownness")
    taxonomy=get(var("evidence"),"/taxonomy")
    decision=var("decision")
    best=get(decision,"/rankSummary/best/identity")
    runner=get(decision,"/rankSummary/runner/identity")
    mask_shape=get(var("evidence"),"/observations/mask_logits/shape")
    heldout_aperture=record(originalSha256=get(var("evidence"),"/pixels/sourceSha256"),
        region=get(var("member"),"/region"),mask=var("regionMask"),maskFrame=const("E08-perception-grid"),
        maskShape=array(at(mask_shape,const(2)),at(mask_shape,const(3))))
    aperture={"op":"digest","domain":"owned-identity-calibration-source-aperture/1","value":heldout_aperture}
    inputs_validation=[
            ("opened",scope_read(source)),
            ("entry",require(and_(get(var("opened"),"/complete"),compare("eq",length(get(var("opened"),"/records")),const(1))),
                at(get(var("opened"),"/records"),const(0)),"exact-retained-native-E08-construction")),
            ("evidence",get(var("entry"),"/payload")),
            ("actual",require(and_(
                compare("eq",get(var("entry"),"/id"),record_id),
                compare("eq",get(var("entry"),"/type"),const("owned:E08-construction")),
                compare("eq",get(producer,"/namespace"),get(source,"/namespace")),
                compare("eq",get(producer,"/revision"),get(source,"/revision"))),
                const(True),"actual-owned-identity-producer-and-exact-taxonomy-scope")),
    ]
    grounded=and_(compare("ne",get(taxonomy,"/revision",None),const(None)),
        compare("ne",get(taxonomy,"/revision",None),const("self")),
        compare("eq",get(var("evidence"),"/interpretationState"),const("grounded-interpretation")),
        compare("eq",length(get(var("evidence"),"/interpretations")),const(1)))
    subject_validation=[
            ("members",exact_pair(get(var("evidence"),"/regionSubjects"),"member",subject)),
            ("member",require(compare("eq",length(var("members")),const(1)),at(var("members"),const(0)),
                              "actual-same-source-region-observation")),
            ("regionMask",at(get(var("evidence"),"/masks"),get(var("member"),"/region"))),
            ("decisions",filter_(get(var("evidence"),"/interpretations/0/identifications"),"candidate",
                compare("eq",get(var("candidate"),"/subject"),subject))),
            ("decision",require(compare("eq",length(var("decisions")),const(1)),at(var("decisions"),const(0)),
                               "actual-matching-native-candidate-decision")),
    ]
    scan=[("pages",require(compare("gt",length(get(decision,"/candidatePages")),const(0)),get(decision,"/candidatePages"),
                             "actual-retained-candidate-evidence-pages")),
            ("acc",{"op":"fold","value":var("pages"),"initial":record(ordinal=const(0),admitted=const(0),
                 examined=const([]),leaders=const([])),"itemName":"page",
                 "body":call("slate.page",source,var("page"),var("acc"),decision,var("evidence"),length(var("pages")),get(decision,"/rankSummary/scored"))}),
            ("verified",require(and_(
                get(knownness,"/supported"),get(decision,"/pageScanComplete"),
                compare("ne",best,runner),compare("eq",length(get(var("acc"),"/leaders")),const(2)),
                compare("eq",length(unique(get(var("acc"),"/examined"))),length(get(var("acc"),"/examined"))),
                compare("eq",length(get(var("acc"),"/examined")),get(decision,"/rankSummary/scored")),
                compare("eq",get(var("acc"),"/admitted"),get(decision,"/candidateCount"))),
                const(True),"actual-distinct-leaders-and-complete-retained-examined-roster")),
            ("slate",record(schema=const("asterion.identity-candidate-band/1"),producer=producer,
                taxonomy=record(namespace=get(taxonomy,"/namespace"),revision=get(taxonomy,"/revision")),
                sourceBinding=aperture,leadingExamined=array(best,runner),examined=get(var("acc"),"/examined"),
                admittedCount=get(var("acc"),"/admitted"),catalogTraversalComplete=get(decision,"/pageScanComplete"),
                features=record(bestCostRate=call("slate.leader",get(var("acc"),"/leaders"),best),
                    runnerCostRate=call("slate.leader",get(var("acc"),"/leaders"),runner),
                    knownnessProbability=get(knownness,"/probability")))),
    ]
    evidence_record=record(record=record(type=const("recognition:identity-band-prediction"),
        payload=record(slate=var("slate"),sourceAperture=heldout_aperture,subject=subject,
                       retainedConstruction=record(namespace=get(source,"/namespace"),revision=get(source,"/revision"),object=record_id),
                       retainedPageDigests=map_(var("pages"),"page",get(var("page"),"/sha256")),
                       retainedProjectionDigests=map_(filter_(var("pages"),"page",compare("ne",get(var("page"),"/identityBandProjection",None),const(None))),
                           "page",get(var("page"),"/identityBandProjection/sha256")),
                       referenceAdjudicated=const(False),canonicalWrite=const(False))),
        state=const("measured-ready-for-authorized-retention"),canonicalWrite=const(False))
    body=bind(inputs_validation+[("grounded",require(grounded,const(True),"actual-grounded-retained-reading"))]
        +subject_validation+scan,evidence_record)
    if calibration_pin is not None:
        from .recognition_calibration_native import joint_result,pinned_joint_fit
        # The consumer need not be the fitted producer. This signed reading must
        # actually have been produced by the exact fitted E08 and K07 revisions.
        fitted=var("fitted")
        fit_policy=get(fitted,"/calibration/policy")
        ready=and_(
            compare("eq",producer,get(fit_policy,"/producer")),
            compare("eq",record(namespace=get(taxonomy,"/namespace"),revision=get(taxonomy,"/revision")),get(fit_policy,"/taxonomy")),
            get(knownness,"/supported"),get(decision,"/pageScanComplete"),
            compare("ge",get(decision,"/rankSummary/scored"),const(2)),
            compare("le",get(decision,"/rankSummary/scored"),get(fit_policy,"/maximumExaminedCandidates")),
            compare("ne",get(decision,"/rankSummary/runner",None),const(None)))
        posterior=bind(scan+[("applied",{"op":"statistics.apply-joint-identity-calibration",
            "slate":var("slate"),"calibration":fitted})],joint_result(var("applied")))
        unavailable=record(state=const("unavailable"),posterior=const(None),calibration=get(fitted,"/revision"),
            reason=const("retained-recognition-outside-exact-joint-fit-scope"),scope=const(None),
            candidateCoverageComplete=get(decision,"/pageScanComplete"),canonicalWrite=const(False))
        unsupported_reading=record(state=const("unavailable"),posterior=const(None),calibration=get(fitted,"/revision"),
            reason=const("retained-recognition-has-no-grounded-pinned-reading"),scope=const(None),
            candidateCoverageComplete=const(None),canonicalWrite=const(False))
        body=bind([("fitted",pinned_joint_fit(calibration_pin,get(inputs,"/calibrationSource"))),
                   *inputs_validation],branch(grounded,bind(subject_validation,branch(ready,posterior,unavailable)),unsupported_reading))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
