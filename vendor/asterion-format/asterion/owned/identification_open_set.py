"""One honest open-set decision contract for portable and host E08 paths."""
from __future__ import annotations

import math

from .contracts import OwnedFault
from .resolver_native import const,record,get,branch


SCORE_SCOPE="binary-pairwise-candidate-compatibility"
HYPOTHESIS_SCOPE="unassigned-open-set-identity"


def identity_decision_policy(policy):
    cuts=[policy.get(name) for name in ("maximum_unknown_probability","minimum_identity_probability","minimum_margin")]
    if (any(type(value) not in (int,float) or not math.isfinite(value) for value in cuts)
            or not 0<=cuts[0]<cuts[1]<=1 or not 0<=cuts[2]<=1):
        raise OwnedFault("invalid_calibration","Identity decision needs ordered calibrated cutoffs and a valid separation margin")
    return policy


def _state(complete,knownness,accepted,unknown):
    if not complete:
        return "unresolved-candidate-coverage"
    if accepted:
        return "not-selected"
    if unknown:
        return "supported-no-known-match"
    if knownness["openSetUnknown"]:
        return "supported-outside-perceptual-domain"
    return "retained-uncertain"


def open_set_result(complete,knownness,accepted,unknown,missing,policy):
    return {"scope":HYPOTHESIS_SCOPE,"identity":None,"state":_state(complete,knownness,accepted,unknown),
            "candidateCoverageComplete":complete,"missingCandidateComparisons":missing,
            "perceptualDomainUnknown":knownness["openSetUnknown"],
            "perceptualKnownProbability":knownness["probability"] if knownness["supported"] else None,
            "perceptualCalibration":knownness["calibration"],"candidateScoreScope":SCORE_SCOPE,
            "candidateCalibration":policy["revision"],"catalogPosteriorAvailable":False,"catalogPosterior":None}


def open_set_term(complete,knownness,accepted,unknown,missing,policy):
    state=branch(complete,branch(accepted,const("not-selected"),
        branch(unknown,const("supported-no-known-match"),
        branch(get(knownness,"/openSetUnknown"),const("supported-outside-perceptual-domain"),const("retained-uncertain")))),
        const("unresolved-candidate-coverage"))
    return record(scope=const(HYPOTHESIS_SCOPE),identity=const(None),state=state,
        candidateCoverageComplete=complete,missingCandidateComparisons=missing,
        perceptualDomainUnknown=get(knownness,"/openSetUnknown"),
        perceptualKnownProbability=branch(get(knownness,"/supported"),get(knownness,"/probability"),const(None)),
        perceptualCalibration=get(knownness,"/calibration"),candidateScoreScope=const(SCORE_SCOPE),
        candidateCalibration=const(policy["revision"]),catalogPosteriorAvailable=const(False),catalogPosterior=const(None))
