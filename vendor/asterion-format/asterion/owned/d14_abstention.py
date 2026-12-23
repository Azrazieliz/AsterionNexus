"""Independently recompute E08 decision and uncertainty from actual retained pages."""
from __future__ import annotations

import math
import re

from .contracts import OwnedFault
from .wp03_visual_trials import eq,exact_measure,truth_check


HEX=re.compile(r"[0-9a-f]{64}")
CH=re.compile(r"CH[0-9]{1,18}")


def fail(message):
    raise OwnedFault("incomplete_d14_abstention",message)


def abstention_truth(record,frontiers):
    if (not isinstance(record,dict) or set(record)!={"identityCalibration","knownnessCalibration","identityA","scoreWindows"}
            or any(not isinstance(record[key],str) or not HEX.fullmatch(record[key])
                   for key in ("identityCalibration","knownnessCalibration"))
            or record["identityCalibration"]==record["knownnessCalibration"] or not isinstance(record["identityA"],str)
            or not CH.fullmatch(record["identityA"]) or record["identityA"] not in frontiers["A"]):
        fail("D14 requires separate held-out calibration pins and authorized A identity")
    windows=record["scoreWindows"]
    if (not isinstance(windows,dict) or set(windows)!={"A","B"}
            or any(not isinstance(rows,list) or len(rows)!=2 or any(
                not isinstance(span,list) or len(span)!=2 or any(type(v) not in (int,float) or not math.isfinite(v) for v in span)
                or not 0<=span[0]<=span[1]<=1 for span in rows) for rows in windows.values())):
        fail("D14 independently freezes two actual pairwise score windows per subject, not a catalog posterior")
    return record


def abstention_measure(*,export_policy,max_input_bytes,maximum_elements,output,truth):
    root="/conventional/"+output+"/candidateReplay/abstention"
    checks=[truth_check(root+"/A/identity","/D14/annotation/abstention/identityA"),
        eq(root+"/A/accepted",True),eq(root+"/B/abstained",True),
        eq(root+"/B/marginInsufficient",True),eq(root+"/B/openSetRetained",True),
        eq(root+"/A/catalogPosteriorAvailable",False),eq(root+"/B/catalogPosteriorAvailable",False)]
    for label,rows in truth["scoreWindows"].items():
        for index,span in enumerate(rows):
            checks.extend([{"actual":root+f"/{label}/pairwiseScores/{index}","literal":span[0],"relation":"greater-or-equal"},
                           {"actual":root+f"/{label}/pairwiseScores/{index}","literal":span[1],"relation":"less-or-equal"}])
    return exact_measure("D14/actual_calibrated_abstention","",checks,export_policy=export_policy,
                         max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)


def _number(value):
    if type(value) not in (int,float) or not math.isfinite(value):
        fail("D14 independent evaluator needs actual finite numeric operands")
    return float(value)


def _prob(logit):
    return 1/(1+math.exp(-max(-700.,min(700.,logit))))


def _knownness(output,member,policy,budget):
    masks=output["masks"]
    region=member.get("region")
    if type(region) is not int or not 0<=region<len(masks) or not masks[region]:
        fail("D14 knownness must address the same actual observed subject support")
    mask=masks[region]
    budget.charge(work=len(mask)+1)
    fraction=sum(mask)/len(mask)
    logits=output.get("observations",{}).get("knownness",{}).get("values")
    if not isinstance(logits,list) or region>=len(logits):
        fail("D14 independently recomputes knownness from the actual retained model logit")
    temp,off,lower,upper,visibility=map(lambda field:_number(policy.get(field)),(
        "temperature","offset","maximum_unknown_probability","minimum_known_probability","minimum_visible_fraction"))
    if temp<=0 or not 0<=lower<upper<=1 or not 0<visibility<=1:
        fail("D14 actual held-out knownness calibration has inconsistent thresholds")
    probability=_prob((_number(logits[region])+off)/temp)
    supported=fraction>=visibility
    knownness=member.get("knownness",{})
    permits=supported and probability>=upper
    unknown=supported and probability<=lower
    if (not math.isclose(_number(knownness.get("probability")),probability,rel_tol=1e-12,abs_tol=1e-14)
            or not math.isclose(_number(knownness.get("visibleFraction")),fraction,abs_tol=1e-14)
            or knownness.get("calibration")!=policy["revision"] or knownness.get("supported") is not supported
            or knownness.get("permitsIdentity") is not permits or knownness.get("openSetUnknown") is not unknown):
        fail("D14 actual knownness does not follow its independent signed binary calibration")
    return probability,supported,permits,unknown


def _score(row,policy,budget):
    if row.get("probability") is None:
        return None
    graph=row.get("graph")
    if not isinstance(graph,dict) or graph.get("globalOptimumWithinTolerance") is not True:
        fail("D14 compared score cannot use a partial or unavailable Character graph")
    assignments=graph.get("assignments")
    relations=graph.get("relations",[])
    if not isinstance(assignments,list) or not isinstance(relations,list):
        fail("D14 sampled actual Character comparison must retain its assignment and relation support")
    budget.charge(work=len(assignments)+len(relations)+1)
    matched=sum(item.get("state")=="assigned" for item in assignments)
    compared=0
    for group in (assignments,relations):
        for item in group:
            value=item.get("quantitySupport",{}).get("compared",0)
            if type(value) is not int or value<0:
                fail("D14 comparison support must be actual nonnegative quantity evidence")
            compared+=value
    minimum=policy.get("minimum_comparable_quantities",1)
    if type(minimum) is not int or minimum<=0 or matched==0 or compared<minimum or row.get("measuredQuantityCount")!=compared:
        fail("D14 calibrated identity probability lacks actual comparable measured graph evidence")
    projected=policy.get("projection")
    if isinstance(projected,dict) and projected.get("model")=="perspective-articulated-image/1":
        actual=graph.get("source",{}).get("projection",{})
        if (actual.get("model")!=projected["model"] or actual.get("calibration")!=projected["revision"]
                or actual.get("state")!="heldout-projection" or actual.get("independentlyEvaluated") is not True
                or actual.get("fitExcludedFromProjectionScore") is not True or actual.get("heldoutUsedForSelection") is not False):
            fail("D14 identity score substituted fit-only or unrelated geometric projection")
    coefficients=policy.get("logistic_coefficients")
    if not isinstance(coefficients,list) or len(coefficients)!=3:
        fail("D14 actual pairwise score lacks fitted independent coefficients")
    a,b,c=map(_number,coefficients)
    count=max(1,len(assignments))
    score=_prob(a+b*(_number(graph.get("bestCost"))/count)+c*(matched/count))
    if row.get("status")!="compared-inferred" or not math.isclose(_number(row["probability"]),score,rel_tol=1e-12,abs_tol=1e-14):
        fail("D14 actual retained pairwise score differs from the signed calibration and graph operands")
    return score


def observe_abstention(output,member,decision,rows,truth,budget):
    calibrations=output.get("calibrations",{})
    identity=calibrations.get("identity_calibration",{})
    known=calibrations.get("knownness_calibration",{})
    for bank,pin in ((identity,truth["identityCalibration"]),(known,truth["knownnessCalibration"])):
        if bank.get("revision")!=pin or not bank.get("evidence") or bank.get("independent") is not True:
            fail("D14 cannot use a replacement, missing, or self-attested calibration")
    probability,supported,permits,perceptual_unknown=_knownness(output,member,known,budget)
    ranked=[]
    missing=0
    for row in rows:
        probability_i=_score(row,identity,budget)
        if probability_i is None:
            missing+=1
        else:
            ranked.append((probability_i,row["identity"]))
    budget.charge(work=max(1,len(ranked))*max(1,len(ranked).bit_length()))
    ranked.sort(key=lambda item:-item[0])  # Stable in the actually retained priority/fallback order.
    low,high,margin=map(lambda field:_number(identity.get(field)),(
        "maximum_unknown_probability","minimum_identity_probability","minimum_margin"))
    if not 0<=low<high<=1 or not 0<=margin<=1:
        fail("D14 actual identity decision thresholds overlap or omit separation")
    complete=decision.get("pageScanComplete") is True and not missing and bool(ranked)
    winner,runner=(ranked+[(0.,None),(0.,None)])[:2]
    gap=winner[0]-runner[0]
    accepted=complete and permits and winner[0]>=high and gap>0 and gap>=margin
    known_miss=complete and winner[0]<=low
    expected_status=("identified-inferred" if accepted else "unknown-under-calibrated-scope" if known_miss else
        "unknown-perceptual-domain" if perceptual_unknown else "ambiguous" if complete else "unresolved")
    expected_state=("unresolved-candidate-coverage" if not complete else "not-selected" if accepted else
        "supported-no-known-match" if known_miss else "supported-outside-perceptual-domain" if perceptual_unknown
        else "retained-uncertain")
    hypothesis=decision.get("openSetHypothesis",{})
    stated=decision.get("rankSummary",{})
    native_best=stated.get("best")
    native_runner=stated.get("runner")
    # Match the stored graph-derived scores by ID; order with exactly tied
    # runners carries no identity claim and need not be lexicographically fixed.
    if (stated.get("missing")!=missing or stated.get("count")!=len(rows) or stated.get("scored")!=len(ranked)
            or ranked and (not isinstance(native_best,dict) or native_best.get("identity")!=winner[1]
                or not math.isclose(_number(native_best.get("probability")),winner[0],rel_tol=1e-12,abs_tol=1e-14))
            or len(ranked)>1 and (not isinstance(native_runner,dict) or native_runner.get("identity")==winner[1]
                or not math.isclose(_number(native_runner.get("probability")),runner[0],rel_tol=1e-12,abs_tol=1e-14))
            or decision.get("calibration")!=identity["revision"] or decision.get("knownness")!=member["knownness"]
            or decision.get("identity")!=(winner[1] if accepted else None) or decision.get("status")!=expected_status
            or hypothesis.get("scope")!="unassigned-open-set-identity" or hypothesis.get("identity") is not None
            or hypothesis.get("state")!=expected_state or hypothesis.get("candidateCoverageComplete") is not complete
            or hypothesis.get("missingCandidateComparisons")!=missing or hypothesis.get("candidateCalibration")!=identity["revision"]
            or hypothesis.get("perceptualCalibration")!=known["revision"]
            or hypothesis.get("perceptualDomainUnknown") is not perceptual_unknown
            or hypothesis.get("candidateScoreScope")!="binary-pairwise-candidate-compatibility"
            or hypothesis.get("catalogPosteriorAvailable") is not False or hypothesis.get("catalogPosterior") is not None
            or (not math.isclose(_number(hypothesis.get("perceptualKnownProbability")),probability,rel_tol=1e-12,abs_tol=1e-14)
                if supported else hypothesis.get("perceptualKnownProbability") is not None)):
        fail("D14 actual decision or open-set claim disagrees with independent score, coverage and threshold reconstruction")
    return {"identity":decision["identity"],"accepted":accepted,"abstained":not accepted,
            "marginInsufficient":complete and permits and gap<margin,
            "openSetRetained":expected_state!="not-selected","catalogPosteriorAvailable":False,
            "pairwiseScores":[winner[0],runner[0]] if len(ranked)>=2 else []}
