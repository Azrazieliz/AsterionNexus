"""Owned E08 evidence pages and exact constant-size ranking reductions.

Each page is actual encoded native content retained by the existing authenticated
task artifact mechanism. Its reference is not a substitute for its bytes. The
reduction preserves every decision-relevant statistic; complete comparisons and
taxonomic rejection traces remain in the independently readable page resources.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, function
from .production_native import length, integer, arithmetic, native_invocation
from .construction_native import and_, range_


def page_functions(namespace, plan, entries):
    if "recognition_page_encode" not in entries:
        raise OwnedFault("incomplete_plan", "Retained recognition requires its actual native JSON evidence encoder")
    functions = {}
    payload = record(schema=const("asterion.recognition-evidence-page/1"), kind=var("kind"),
        scope=var("scope"), source=var("source"), selection=var("selection"), content=var("content"))
    functions["evidence.page"] = function(["scope", "kind", "source", "selection", "content"], bind([
        ("payload", payload),
        ("contentDigest", {"op": "digest", "domain": "owned-recognition-page-content/1", "value": var("payload")}),
        ("encoded", get(native_invocation(namespace, entries["recognition_page_encode"], record(media=var("payload"))), "/result")),
        ("id", call("identity", const(namespace), var("scope"), record(kind=var("kind"), selection=var("selection"), content=var("contentDigest")))),
    ], record(artifact=record(id=var("id"), bytes=get(var("encoded"), "/bytes"), mime=get(var("encoded"), "/mime"),
        sha256=get(var("encoded"), "/sha256"), filename=concat(const("Asterion-recognition-"), var("contentDigest"), const(".json")),
        construction=record(scope=var("scope"), source=var("source"), selection=var("selection"), content=var("contentDigest")),
        nativeRole=const("actual-recognition-evidence-page")),
        page=record(resource=var("id"), sha256=get(var("encoded"), "/sha256"), mime=get(var("encoded"), "/mime"),
            kind=var("kind"), selection=var("selection"), scope=var("scope"), contentDigest=var("contentDigest")))))

    # The raw correspondence graph is not duplicated into the ranking state.
    # Its actual page and row remain attached to both leading scores.
    compact = record(identity=get(var("candidate"), "/identity"), probability=get(var("candidate"), "/probability"),
        status=get(var("candidate"), "/status"), character=get(var("candidate"), "/character", None),
        measuredQuantityCount=get(var("candidate"), "/measuredQuantityCount", 0),
        evidence=record(resource=get(var("page"), "/resource"), row=var("index"), field=const("candidates")))
    summary = var("summary")
    probability = get(var("candidate"), "/probability")
    better = branch(compare("eq", get(summary, "/best"), const(None)), const(True),
        compare("gt", probability, get(summary, "/best/probability")))
    view_supported=compare("eq",get(var("candidate"),"/alternateViewEvidence/state",None),const("corroborated-review-priority"))
    reviewed_basis=and_(
        compare("eq",get(var("candidate"),"/alternateViewEvidence/reviewedCorroboration/scope",None),const("reviewed-retrieval-priority-not-probability")),
        compare("eq",get(var("candidate"),"/alternateViewEvidence/reviewedCorroboration/identity",None),get(var("candidate"),"/identity")),
        compare("eq",get(var("candidate"),"/alternateViewEvidence/reviewedCorroboration/independentProbabilities",None),const(False)),
        compare("eq",get(var("candidate"),"/alternateViewEvidence/reviewedCorroboration/canonicalWrite",None),const(False)))
    view_reviewed=and_(view_supported,reviewed_basis)
    reference_review=and_(compare("eq",get(var("candidate"),"/alternateViewEvidence/state",None),const("unscored-reference-review-priority")),
        reviewed_basis)
    index_review=and_(compare("eq",get(var("candidate"),"/independentIndexEvidence/state",None),const("index-and-reviewed-contrast")),
        compare("eq",get(var("candidate"),"/independentIndexEvidence/identity",None),get(var("candidate"),"/identity")),
        compare("eq",get(var("candidate"),"/independentIndexEvidence/calibrated",None),const(False)),
        compare("eq",get(var("candidate"),"/independentIndexEvidence/canonicalWrite",None),const(False)),
        compare("eq",get(var("candidate"),"/independentIndexEvidence/identityClaim",None),const(False)))
    functions["candidate.reduce-one"] = function(["summary", "candidate", "page", "index"], branch(
        compare("eq", probability, const(None)), merge(summary, record(count=integer("add", get(summary, "/count"), const(1)),
            missing=integer("add", get(summary, "/missing"), const(1)),
            referenceViewCount=integer("add",get(summary,"/referenceViewCount",0),branch(reference_review,const(1),const(0))),
            referenceViewReview=branch(reference_review,compact,get(summary,"/referenceViewReview",None)),
            independentIndexCount=integer("add",get(summary,"/independentIndexCount",0),branch(index_review,const(1),const(0))),
            independentIndexReview=branch(index_review,compact,get(summary,"/independentIndexReview",None)))), bind([("item", compact)],
        merge(summary, record(count=integer("add", get(summary, "/count"), const(1)), scored=integer("add", get(summary, "/scored"), const(1)),
            alternateViewCount=integer("add",get(summary,"/alternateViewCount",0),branch(view_supported,const(1),const(0))),
            alternateViewReview=branch(view_supported,var("item"),get(summary,"/alternateViewReview",None)),
            reviewedViewCount=integer("add",get(summary,"/reviewedViewCount",0),branch(view_reviewed,const(1),const(0))),
            reviewedViewReview=branch(view_reviewed,var("item"),get(summary,"/reviewedViewReview",None)),
            best=branch(better, var("item"), get(summary, "/best")),
            runner=branch(better, get(summary, "/best"), branch(compare("eq", get(summary, "/runner"), const(None)), var("item"),
                branch(compare("gt", probability, get(summary, "/runner/probability")), var("item"), get(summary, "/runner")))))))))
    functions["candidate.reduce-page"] = function(["summary", "candidates", "page"], {
        "op": "fold", "value": range_(length(var("candidates"))), "initial": summary, "itemName": "index",
        "body": call("candidate.reduce-one", var("acc"), at(var("candidates"), var("index")), var("page"), var("index"))})

    from .identification_open_set import identity_decision_policy,open_set_term
    policy=identity_decision_policy(plan["identity_calibration"])
    scan = var("scan")
    summary = get(scan, "/summary")
    best = get(summary, "/best")
    runner = branch(compare("eq", get(summary, "/runner"), const(None)), const(0), get(summary, "/runner/probability"))
    complete = and_(get(scan, "/complete"), compare("eq", get(summary, "/missing"), const(0)), compare("gt", get(summary, "/scored"), const(0)))
    accepted = branch(complete, and_(get(var("subject"), "/knownness/permitsIdentity"),
        compare("ge", get(best, "/probability"), const(policy["minimum_identity_probability"])),
        compare("gt", get(best, "/probability"), runner),
        compare("ge", arithmetic("sub", get(best, "/probability"), runner), const(policy["minimum_margin"]))), const(False))
    unknown = branch(complete, compare("le", get(best, "/probability"), const(policy["maximum_unknown_probability"])), const(False))
    functions["identity.paged-decision"] = function(["scan", "subject", "taxonomy"], bind([
        ("complete", complete), ("accepted", accepted), ("unknown", unknown)],
        record(subject=get(var("subject"), "/identity"), identity=branch(var("accepted"), get(best, "/identity"), const(None)),
            status=branch(var("accepted"), const("identified-inferred"), branch(var("unknown"), const("unknown-under-calibrated-scope"),
                branch(get(var("subject"), "/knownness/openSetUnknown"), const("unknown-perceptual-domain"),
                    branch(var("complete"), const("ambiguous"), const("unresolved"))))),
            alternateViewReview=branch(and_(var("complete"),compare("eq",var("accepted"),const(False)),
                compare("eq",var("unknown"),const(False)),get(var("subject"),"/knownness/permitsIdentity")),
                branch(compare("eq",get(summary,"/alternateViewCount",0),const(1)),
                    record(identity=get(summary,"/alternateViewReview/identity"),evidence=get(summary,"/alternateViewReview/evidence"),
                        basis=const("geometry-only"),scope=const("review-first-not-identity"),canonicalWrite=const(False)),
                    branch(and_(compare("gt",get(summary,"/alternateViewCount",0),const(1)),
                        compare("eq",get(summary,"/reviewedViewCount",0),const(1))),
                        record(identity=get(summary,"/reviewedViewReview/identity"),evidence=get(summary,"/reviewedViewReview/evidence"),
                            basis=const("geometry-and-reviewed-retrieval"),scope=const("review-first-not-identity"),canonicalWrite=const(False)),const(None))),
                branch(and_(get(scan,"/complete"),compare("eq",var("complete"),const(False)),
                    get(var("subject"),"/knownness/permitsIdentity"),compare("eq",
                        integer("add",get(summary,"/referenceViewCount",0),get(summary,"/independentIndexCount",0)),const(1)),
                    branch(compare("eq",best,const(None)),const(True),
                        compare("lt",get(best,"/probability"),const(policy["minimum_identity_probability"])))),
                    branch(compare("eq",get(summary,"/independentIndexCount",0),const(1)),
                        record(identity=get(summary,"/independentIndexReview/identity"),evidence=get(summary,"/independentIndexReview/evidence"),
                            basis=const("independent-index-and-reviewed-contrast"),scope=const("review-first-not-identity"),canonicalWrite=const(False)),
                        record(identity=get(summary,"/referenceViewReview/identity"),evidence=get(summary,"/referenceViewReview/evidence"),
                            basis=const("unscored-reference-and-reviewed-retrieval"),scope=const("review-first-not-identity"),canonicalWrite=const(False))),const(None))),
            candidates=const([]), candidateCount=get(summary, "/count"), candidatePages=get(scan, "/pages"),
            candidateStorage=const("actual-native-evidence-pages/1"), rankSummary=summary,
            trace=const([]), traceStorage=const("same actual candidate pages"),
            complete=var("complete"), pageScanComplete=get(scan, "/complete"), continuation=get(scan, "/cursor"),
            missing_comparison_knowledge=record(count=get(summary, "/missing"), pages=get(scan, "/pages")),
            taxonomy=var("taxonomy"), calibration=const(policy["revision"]), knownness=get(var("subject"), "/knownness"),
            openSetHypothesis=open_set_term(var("complete"),get(var("subject"),"/knownness"),var("accepted"),var("unknown"),
                get(summary,"/missing"),policy),canonical_write=const(False))))
    return functions


def empty_scan():
    return {"cursor": None, "complete": False, "loaded": False, "candidates": [], "trace": [], "pages": [],
        "summary": {"count": 0, "scored": 0, "missing": 0, "best": None, "runner": None, "alternateViewCount": 0, "alternateViewReview": None,"reviewedViewCount":0,"reviewedViewReview":None}}
