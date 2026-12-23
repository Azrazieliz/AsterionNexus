"""Owned compiler for grouped E08 case fitting under an exact reviewer pin."""
from __future__ import annotations

import re
from copy import deepcopy

from ..knowledge_providers import C,V,I,Q,R,L,At,Map,Len,Both,Require,Program,fail
from .knowledge_reconstruction_native import G
from .production_native import scoped_request

SHA=re.compile(r"[0-9a-f]{64}")


def pregraph_fit_policy(policy):
    required={"schema","producer","taxonomy","reviewer","orderedFamilies","maximumCases","maximumPatterns",
        "maximumFamilies","minimumClassWorks","simultaneousErrorProbability","maximumConditionalError"}
    if (not isinstance(policy,dict) or set(policy)!=required
            or policy["schema"]!="asterion.pregraph-group-likelihood-policy/1"):
        fail("invalid_calibration_policy","Expected the concrete grouped pregraph identity calibration scope")
    for role in ("producer","taxonomy","reviewer"):
        pin=policy[role]
        fields={"namespace","revision",*({"mechanism"} if role=="producer" else set())}
        if (not isinstance(pin,dict) or set(pin)!=fields or not all(isinstance(pin[k],str) and pin[k] for k in fields)
                or not SHA.fullmatch(pin["revision"])):
            fail("invalid_calibration_policy","Exact signed independent reviewer, producer and K07 pins required",role=role)
    if len({policy[k]["namespace"] for k in ("producer","taxonomy","reviewer")})!=3:
        fail("invalid_calibration_policy","Calibration reviewer cannot be the producer or K07")
    fields=("maximumCases","maximumPatterns","maximumFamilies")
    if any(type(policy[k]) is not int or policy[k]<=0 for k in fields) or policy["maximumPatterns"]>policy["maximumCases"]:
        fail("invalid_calibration_policy","Declare the bounded native fitting frontier")
    works=policy["minimumClassWorks"]
    if (not isinstance(works,dict) or set(works)!={"fit","selection","evaluation"}
            or any(type(n) is not int or not 1<=n<=policy["maximumCases"] for n in works.values())):
        fail("invalid_calibration_policy","Declare independent positive and negative class support in all phases")
    if any(type(policy[k]) not in (int,float) or not 0<policy[k]<1
            for k in ("simultaneousErrorProbability","maximumConditionalError")):
        fail("invalid_calibration_policy","Declare explicit trusted conditional error and simultaneous risk")
    families=policy["orderedFamilies"]
    if (not isinstance(families,list) or not 1<=len(families)<=policy["maximumFamilies"]
            or any(not isinstance(row,dict) or set(row)!={"family","calibration"}
                or not isinstance(row["family"],str) or not row["family"]
                or not isinstance(row["calibration"],str) or not SHA.fullmatch(row["calibration"]) for row in families)
            or len({row["family"] for row in families})!=len(families)):
        fail("invalid_calibration_policy","Declare the exact ordered K07 subject cue group and its observation calibration revisions")
    return deepcopy(policy)


def pregraph_fit_program(policy):
    policy=pregraph_fit_policy(policy)
    sources=I("/reviewedCases")
    handle=V("handle")
    record=At(G(V("page"),"/records"),C(0))
    case=G(V("row"),"/payload/case")
    reviewed=L([
        ("bound",Require(Both(*[Q("eq",G(handle,"/"+key),C(policy["reviewer"][key]))
                               for key in ("namespace","revision")]),handle,"independently-authorized-exact-reviewer-pin")),
        ("page",{"op":"native.query","request":scoped_request(V("bound"),operation=C("get"),kind=C("objects"),
                                                               id=G(handle,"/object"),pointer=C(""))}),
        ("row",Require(Both(G(V("page"),"/complete"),Q("eq",Len(G(V("page"),"/records")),C(1))),
                        record,"actual-signed-independent-pregraph-review")),
    ],Require(Both(Q("eq",G(V("row"),"/type"),C("recognition:grouped-pregraph-case")),
                    Q("eq",G(V("row"),"/id"),G(handle,"/object")),
                    Q("eq",G(V("row"),"/payload/schema"),C("asterion.independently-reviewed-pregraph-case/1")),
                    Q("eq",G(case,"/producer"),C(policy["producer"])),
                    Q("eq",G(case,"/taxonomy"),C(policy["taxonomy"]))),
        R(case=case,partition=G(V("row"),"/payload/partition"),reviewer=C(policy["reviewer"]),
            signedRecordDigest={"op":"digest","domain":"independently-reviewed-pregraph-case","value":V("row")}),
        "actual-frozen-independent-pregraph-case-and-phase"))
    return Program(L([
        ("sources",Require(Both(Q("gt",Len(sources),C(0)),Q("le",Len(sources),C(policy["maximumCases"]))),
                           sources,"bounded-independent-pregraph-cases")),
        ("rows",Map(V("sources"),reviewed,"handle")),
        ("fit",{"op":"statistics.fit-pregraph-group-likelihood","observations":V("rows"),"policy":C(policy)}),
    ],R(state=G(V("fit"),"/state"),revision=G(V("fit"),"/revision",None),
        calibration=G(V("fit"),"/calibration",None),reason=G(V("fit"),"/reason",None),
        canonicalWrite=C(False),promoted=C(False))))


# Offered only by a separate signed E08 file holding the approved fit. Its
# outcome can prioritize comparison work, never decide identity or remove rows.
CARRIER_OPERATION="identification.approved-pregraph-group-fit"
CARRIER_SEMANTIC="asterion:recognition/approved-grouped-fit-scope"


def pregraph_carrier_contract():
    from ..knowledge_providers import ordinary_contract
    result=ordinary_contract("recognition","read-approved-pregraph-group-fit",["scope"],
        ["schema","fit","approval","state","canonicalWrite","exclusionAuthority"],nullable=("fit","approval"))
    result["inputs"]["scope"].update(semantic_id=CARRIER_SEMANTIC,native_type="asterion:recognition-exact-producer-taxonomy-scope")
    result["outputs"]["fit"].update(semantic_id="asterion:recognition/approved-grouped-pregraph-fit",
        native_type="asterion:grouped-pregraph-fit")
    return result


def pregraph_carrier_slot():
    return {"id":"pregraphFit","label":"Approved character cue calibration","semanticRole":CARRIER_SEMANTIC,
        "requiredProfile":"E08","requiredOperation":CARRIER_OPERATION,"requiredContract":pregraph_carrier_contract(),
        "multiple":False,"required":False}


def pregraph_carrier_program(carrier_namespace,approved):
    """Compile the native, read-only carrier from exact admitted approval evidence."""
    from .resolver_native import const,var,record,bind,branch,compare
    if (not isinstance(approved,dict) or set(approved)!={"schema","fit","approval"}
            or approved["schema"]!="asterion.approved-pregraph-group-fit/1"):
        fail("unavailable_fit","An actual owner-approved grouped fit source is required")
    fit=approved["fit"]
    if (not isinstance(fit,dict) or fit.get("state")!="fitted" or fit.get("promoted") is not False
            or fit.get("canonicalWrite") is not False or not isinstance(fit.get("revision"),str)
            or not SHA.fullmatch(fit["revision"])):
        fail("invalid_calibration_policy","Approved carrier requires the actual native grouped fit result")
    model=fit.get("calibration")
    if (not isinstance(model,dict) or model.get("schema")!="asterion.pregraph-group-likelihood-fit/1"
            or model.get("operatingSupport")!="exact-complete-group-and-reviewed-cohort-only"
            or model.get("canonicalWrite") is not False or model.get("posteriorAsserted") is not False):
        fail("invalid_calibration_policy","Approved carrier requires the exact independently evaluated grouped fit data")
    policy=pregraph_fit_policy(model.get("policy"))
    approval=approved["approval"]
    if (not isinstance(approval,dict) or set(approval)!={"body","proof"}
            or not isinstance(approval["proof"],dict) or set(approval["proof"])!={"publicKey","signature"}):
        fail("unavailable_fit","An actual independent fit approval signature is required")
    statement=approval["body"]
    required={"schema","state","carrierNamespace","producer","taxonomy","caseReviewer","evaluator",
              "fitRevision","fitEvidenceDigest","reportDigest"}
    if (not isinstance(statement,dict) or set(statement)!=required
            or statement["schema"]!="asterion.independent-pregraph-fit-approval/1"
            or statement["state"]!="approved-after-independent-evaluation"
            or statement["carrierNamespace"]!=carrier_namespace
            or statement["producer"]!=policy["producer"] or statement["taxonomy"]!=policy["taxonomy"]
            or statement["caseReviewer"]!=policy["reviewer"] or statement["fitRevision"]!=fit["revision"]
            or statement["fitEvidenceDigest"]!=model.get("evidenceDigest")
            or any(not isinstance(statement[key],str) or not SHA.fullmatch(statement[key])
                   for key in ("fitEvidenceDigest","reportDigest"))):
        fail("invalid_calibration_policy","Independent approval differs from the exact fitted model and evaluated original cohort")
    if carrier_namespace in {policy["producer"]["namespace"],policy["taxonomy"]["namespace"]}:
        fail("invalid_calibration_policy","The carrier must be distinct from both the fitted E08 producer and K07")
    request=I("/scope")
    scope=record(producer=const(policy["producer"]),taxonomy=const(policy["taxonomy"]))
    # Exact signed output is also verified against its native fit digest by
    # the receiver. A mismatched revision or mechanism never gets a score.
    return Program(bind([("inScope",compare("eq",request,scope))],
        record(schema=const("asterion.approved-pregraph-group-fit-carrier/1"),
            state=branch(var("inScope"),const("approved-fit"),const("outside-approved-scope")),
            fit=branch(var("inScope"),const(fit),const(None)),
            approval=branch(var("inScope"),const(approval),const(None)),canonicalWrite=const(False),exclusionAuthority=const(False))))


def pregraph_score_program(namespace,decoder,maximum_page_bytes,pin):
    from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,merge,require,map_
    from .construction_native import and_
    from .production_native import length,native_invocation,resource_functions

    if (not isinstance(pin,dict) or set(pin)!={"namespace","revision","object","fitRevision"}
            or any(not isinstance(value,str) or not value for value in pin.values())
            or not SHA.fullmatch(pin["revision"]) or not SHA.fullmatch(pin["fitRevision"])
            or not pin["object"].startswith(pin["namespace"]+":")):
        fail("invalid_calibration_policy","Read-only grouped likelihood requires an exact separately approved fitted record")
    if type(maximum_page_bytes) is not int or maximum_page_bytes<=0:
        fail("invalid_calibration_policy","Grouped likelihood requires a bounded retained-page reader")
    inputs={"op":"input","path":""}
    construction=get(inputs,"/constructionSource")
    source=get(inputs,"/calibrationSource")
    who=get(inputs,"/subject")
    target=get(inputs,"/candidate")
    ordinal=get(inputs,"/pageOrdinal")
    fitted=var("fitted");policy=get(fitted,"/calibration/policy")
    evidence=var("evidence");member=var("member");decision=var("decision")
    actual_subject=get(member,"/identity")
    taxonomy=get(evidence,"/taxonomy")
    tax_pin=record(namespace=get(taxonomy,"/namespace"),revision=get(taxonomy,"/revision"))
    producer=get(evidence,"/identityBandProducer")
    page=var("page");decoded=var("decoded");content=get(decoded,"/value/content")
    cue=var("cue")
    family=get(cue,"/family")
    observed=get(cue,"/observed")
    canonical=get(cue,"/canonical")
    support=get(observed,"/support")
    probability=get(support,"/probability",None)
    def kind(value,native_type):
        return get({"op":"match","value":value,"pattern":{"$var":"typed","$type":native_type}},"/matched")
    def select(values,name,test):
        return {"op":"filter","value":values,"itemName":name,"body":test}
    def read(handle,label):
        return bind([("found",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const(""))})],
            require(and_(get(var("found"),"/complete"),compare("eq",length(get(var("found"),"/records")),const(1))),
                at(get(var("found"),"/records"),const(0)),label))
    def one(values,name,test,label):
        return bind([("rows",select(values,name,test))],require(compare("eq",length(var("rows")),const(1)),
            at(var("rows"),const(0)),label))
    def unavailable(reason):
        return record(state=const("unavailable"),reason=const(reason),fitRevision=get(fitted,"/revision"),
            logLikelihoodRatio=const(None),logRatioLowerBound=const(None),logRatioUpperBound=const(None),
            canonicalWrite=const(False),exclusionAuthority=const(False),posteriorAsserted=const(False),identityAsserted=const(False))
    supported=and_(
        compare("in",family,var("fitFamilies")),
        compare("eq",get(observed,"/status"),const("accepted")),
        compare("eq",get(observed,"/applicability"),const("applicable")),
        compare("eq",get(observed,"/visibility"),const("visible")),
        compare("eq",get(canonical,"/status"),const("known")),
        compare("eq",get(canonical,"/applicability",None),const("applicable")),
        compare("gt",length(get(canonical,"/evidence",[])),const(0)),
        compare("eq",get(observed,"/subject"),actual_subject),
        compare("eq",get(observed,"/source"),get(evidence,"/source")),
        compare("eq",get(support,"/epistemic",None),const("inferred-observation")),
        compare("eq",get(support,"/mask",None),var("mask")),
        kind(get(observed,"/evidenceGroup",None),"string"),
        kind(get(observed,"/calibration",None),"string"),
        kind(probability,"number"),compare("ge",probability,const(0)),compare("le",probability,const(1)),
        compare("gt",length(get(observed,"/evidenceGroup")),const(0)),
        compare("gt",length(get(observed,"/values")),const(0)),
        compare("gt",length(get(canonical,"/values")),const(0)))
    # Only the approved discrete cohorts can enter the fitted ratio. An
    # interval-only alternative need not have a /values array at all. Guard
    # the whole discrete path before inspecting a missing or null array.
    discrete=and_(compare("in",get(cue,"/state"),const(["supported-alternative","unresolved-disagreement"])),
        compare("ne",get(canonical,"/values",None),const(None)),
        branch(compare("eq",get(cue,"/rangeOverlap",False),const(True)),
            compare("eq",get(cue,"/state"),const("supported-alternative")),const(True)))
    supported=branch(discrete,supported,const(False))
    overlap=select(get(observed,"/values"),"term",compare("in",var("term"),get(canonical,"/values")))
    expected_comparison=branch(compare("gt",length(overlap),const(0)),
        const("supported-alternative"),const("unresolved-disagreement"))
    compatible=and_(compare("eq",get(evidence,"/interpretationState"),const("grounded-interpretation")),
        compare("eq",length(get(evidence,"/interpretations")),const(1)),
        compare("eq",producer,get(policy,"/producer")),compare("eq",tax_pin,get(policy,"/taxonomy")))
    opened=bind([
        ("member",one(get(evidence,"/regionSubjects"),"row",compare("eq",get(var("row"),"/identity"),who),
            "actual-grounded-recognition-subject")),
        ("mask",at(get(evidence,"/masks"),get(member,"/region"))),
        ("decision",one(get(evidence,"/interpretations/0/identifications"),"row",compare("eq",get(var("row"),"/subject"),who),
            "actual-retained-recognition-candidate-pages")),
        ("pages",get(decision,"/candidatePages")),
        ("page",require(and_(kind(ordinal,"number"),compare("ge",ordinal,const(0)),compare("lt",ordinal,length(var("pages")))),
            at(var("pages"),ordinal),"actual-candidate-page-ordinal")),
        ("resource",call("read_resource_bounded",merge(construction,record(object=get(page,"/resource"))),const(maximum_page_bytes))),
        ("decoded",get(native_invocation(namespace,decoder,record(bytes=get(var("resource"),"/bytes"))),"/result")),
        ("valid",require(and_(
            compare("eq",get(var("resource"),"/metadata/mime"),const("application/json")),
            compare("eq",get(var("resource"),"/resourcePin/sha256"),get(page,"/sha256")),
            compare("eq",get(decoded,"/sourceSha256"),get(page,"/sha256")),
            compare("eq",get(decoded,"/value/schema"),const("asterion.recognition-evidence-page/1")),
            compare("eq",get(decoded,"/value/kind"),const("candidate-comparisons")),
            compare("eq",get(decoded,"/value/scope"),get(page,"/scope")),
            compare("eq",get(decoded,"/value/source"),get(evidence,"/source")),
            compare("eq",get(decoded,"/value/selection"),get(page,"/selection")),
            compare("eq",get(decoded,"/value/selection/subject"),who),
            compare("eq",get(decoded,"/value/selection/ordinal"),ordinal),
            compare("eq",get(content,"/taxonomy"),taxonomy)),
            const(True),"exact-retained-k07-candidate-trace-with-original-subject-scope")),
        ("trace",require(compare("eq",length(get(content,"/trace")),const(1)),at(get(content,"/trace"),const(0)),
            "actually-executed-k07-candidate-page-comparison")),
        ("k07",require(compare("eq",get(var("trace"),"/comparison/subject"),who),get(var("trace"),"/comparison/candidates"),
            "subject-local-k07-comparison-before-k01")),
        ("candidate",one(var("k07"),"row",compare("eq",get(var("row"),"/identity"),target),
            "one-actual-pregraph-candidate-not-eliminated-by-k07")),
        ("fitFamilies",map_(get(policy,"/orderedFamilies"),"row",get(var("row"),"/family"))),
        ("cues",select(get(var("candidate"),"/evidence"),"cue",branch(compare("eq",get(observed,"/status"),const("accepted")),supported,const(False)))),
        ("sameObservation",require(compare("eq",length(select(var("cues"),"cue",
            and_(compare("eq",observed,at(get(member,"/observations"),family)),
                compare("eq",get(cue,"/state"),expected_comparison)))),length(var("cues"))),
            const(True),"exact-actually-observed-cue-not-the-canonical-tag")),
    ],{"op":"statistics.apply-pregraph-group-likelihood","observation":record(producer=producer,taxonomy=tax_pin,
        orderedJointPattern=map_(var("cues"),"cue",record(family=family,comparison=get(cue,"/state"),calibration=get(observed,"/calibration")))),
        "calibration":fitted})
    body=bind([
        ("fitSource",require(and_(*[compare("eq",get(source,"/"+key),const(pin[key]))
            for key in ("namespace","revision","object")]),source,"exact-owner-approved-grouped-fit-record")),
        ("fitRecord",read(var("fitSource"),"signed-grouped-likelihood-fit")),
        ("fitted",require(and_(compare("eq",get(var("fitRecord"),"/type"),const("recognition:grouped-pregraph-fit")),
            compare("eq",get(var("fitRecord"),"/id"),const(pin["object"])),
            compare("eq",get(var("fitRecord"),"/payload/schema"),const("asterion.approved-pregraph-group-fit/1")),
            compare("eq",get(var("fitRecord"),"/payload/fit/revision"),const(pin["fitRevision"]))),
            get(var("fitRecord"),"/payload/fit"),"exact-approved-independent-grouped-fit-value")),
        ("entry",read(construction,"signed-retained-e08-construction")),
        ("evidence",require(and_(compare("eq",get(var("entry"),"/id"),get(construction,"/object")),
            compare("eq",get(var("entry"),"/type"),const("owned:E08-construction"))),
            get(var("entry"),"/payload"),"exact-actual-e08-retained-result")),
        ("scoped",require(and_(compare("eq",get(producer,"/namespace"),get(construction,"/namespace")),
            compare("eq",get(producer,"/revision"),get(construction,"/revision"))),const(True),"actual-retained-e08-producer-pin")),
    ],merge(branch(compatible,opened,unavailable("retained-reading-outside-exact-e08-k07-fit")),
        record(candidate=target,subject=who,independentGeneralizationAsserted=const(False))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":resource_functions(),"body":body}
