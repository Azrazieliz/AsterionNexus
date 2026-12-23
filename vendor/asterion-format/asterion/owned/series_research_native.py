"""E09's owned evidence investigation and preference operations.

The native research graph primitive receives the file's actual typed predicate
mapping and search strategy. Source language is interpreted and reconciled by
the exact clipped WP06 operation, never a second parser or external AI.
"""
from math import isfinite
from .contracts import OwnedFault
from .resolver_native import const, get, record, bind, require, compare, var
from .construction_native import and_

ROLES = ("title", "alias", "franchise", "parent", "sequel", "prequel",
         "adaptation", "spinOff", "continuity", "roster", "affiliation",
         "classification", "transformation", "identity")
OPTIONAL_ROLES = ("portraitAttribution", "biography", "personality",
                  "species", "occupation", "ability", "relationship")
PHRASES = {
    "title": "official title and alternate titles", "alias": "alternate names",
    "franchise": "franchise and connected entries", "parent": "parent series",
    "sequel": "sequels", "prequel": "prequels", "adaptation": "adaptations",
    "spinOff": "spin-offs", "continuity": "continuities and versions",
    "roster": "character cast roster official credits",
    "affiliation": "character affiliations", "classification": "character role in story",
    "transformation": "forms transformations separate identities",
    "identity": "identity aliases same character evidence",
    "portrait": "official character portrait identity reference",
    "portraitAttribution": "source publication explicitly identifying character and original image reference",
    "biography": "official character profile biography narrative history",
    "personality": "official character characterization personality",
    "species": "official character species or ancestry",
    "occupation": "official character occupation and roles",
    "ability": "official character abilities and powers",
    "relationship": "official character relationships and interactions",
}

def research_policy(value=None, portrait_calibration=None):
    # This is a declared semantic vocabulary/search strategy, not acquired
    # character knowledge. A WP06 reconciliation profile maps its actual
    # learned predicate identifiers onto these typed semantic properties.
    default = {
        "relations": {f"asterion:research/{role}": {"role": role, "direction": "forward"} for role in ROLES + OPTIONAL_ROLES},
        "queryPhrases": PHRASES,
        "classValues": {"Major":"Major","Supporting":"Supporting","Minor":"Minor"},
        "maximumClaims": 1024, "maximumCandidates": 256, "maximumGoals": 4096,
        "maximumHits": 256, "maximumPreferenceFeatures": 8192,
    }
    policy = dict(default if value is None else value)
    if not set(default)<=set(policy)<=set(default)|{"portraitCalibration"}:
        raise OwnedFault("invalid_research_policy", "E09 research requires an explicit complete owned policy")
    bounds = {"maximumClaims":32768,"maximumCandidates":4096,"maximumGoals":32768,
              "maximumHits":4096,"maximumPreferenceFeatures":65536}
    for key, maximum in bounds.items():
        if type(policy[key]) is not int or not 1 <= policy[key] <= maximum:
            raise OwnedFault("invalid_research_policy", "Research resource bound", field=key)
    relations = policy["relations"]
    if not isinstance(relations,dict) or not relations or any(
        not isinstance(key,str) or not key or not isinstance(row,dict) or
        set(row)!={"role","direction"} or row["role"] not in ROLES + OPTIONAL_ROLES or
        row["direction"] not in ("forward","reverse") for key,row in relations.items()
    ) or not set(ROLES) <= set(row["role"] for row in relations.values()):
        raise OwnedFault("invalid_research_policy", "Every investigation role needs its actual typed WP06 property mapping")
    if not set(PHRASES) - set(OPTIONAL_ROLES) <= set(policy["queryPhrases"]) <= set(PHRASES) or any(
        not isinstance(text,str) or not text.strip() or len(text)>512 for text in policy["queryPhrases"].values()
    ):
        raise OwnedFault("invalid_research_policy", "Every missing evidence role requires a bounded search strategy")
    if any(row["role"] in OPTIONAL_ROLES and row["role"] not in policy["queryPhrases"] for row in relations.values()):
        raise OwnedFault("invalid_research_policy", "An enrolled optional research predicate requires an actual search strategy")
    if not isinstance(policy["classValues"],dict) or set(policy["classValues"].values())!={"Major","Supporting","Minor"}:
        raise OwnedFault("invalid_research_policy", "Classification semantics must cover all three owner review categories")
    if portrait_calibration is not None:
        if policy.get("portraitCalibration") is not None and policy["portraitCalibration"] != portrait_calibration:
            raise OwnedFault("conflict", "Conflicting cross-original portrait calibration")
        policy["portraitCalibration"]=portrait_calibration
    calibration=policy.get("portraitCalibration")
    if calibration is not None:
        from .identification import require_calibration
        require_calibration(calibration,"cross-original portrait identity")
        coefficients=calibration.get("logistic_coefficients")
        low=calibration.get("maximum_distinct_probability")
        high=calibration.get("minimum_same_probability")
        producer=calibration.get("producer")
        if (calibration.get("schema")!="asterion.portrait-reference-calibration/1"
                or calibration.get("comparisonSchema")!="asterion.portrait-comparison/1"
                or not isinstance(producer,dict) or any(not isinstance(producer.get(key),str) or not producer[key] for key in ("namespace","revision","mechanism"))
                or not isinstance(calibration.get("taxonomyRevision"),str) or not calibration["taxonomyRevision"]
                or not isinstance(coefficients,list) or len(coefficients)!=4
                or any(type(x) not in (int,float) or not isfinite(x) for x in coefficients)
                or type(low) not in (int,float) or type(high) not in (int,float) or not 0<=low<high<=1
                or any(type(calibration.get(k)) is not int or calibration[k]<=0 for k in ("minimumReferenceWorks","minimumCommonFamilies"))
                or not calibration.get("independentEvaluation") or not calibration.get("independenceScope")):
            raise OwnedFault("invalid_calibration","Research requires separately acquired cross-original E08 calibration")
    return policy

def reasoning_program(policy):
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":record(plan={"op":"research.reason","policy":const(policy),
            "request":{"op":"input","path":"/request"}})}

def reconciliation_program():
    provider={"op":"input","path":"/provider"}
    request={"op":"input","path":"/request"}
    invoked={"op":"native.invoke","request":record(
        namespace=get(provider,"/namespace"),revision=get(provider,"/revision"),
        operation=get(provider,"/operation"),inputs=record(
            sources=get(request,"/sources"),correspondences=get(request,"/correspondences"),
            proofHandles=get(request,"/proofHandles")))}
    actual=get(var("observed"),"/result")
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":bind([("observed",invoked)],require(and_(
            compare("eq",get(actual,"/schema"),const("asterion.factual-reconciliation/1")),
            compare("eq",get(actual,"/authorityChanged"),const(False)),
            compare("eq",get(actual,"/externalTruthAsserted"),const(False))),
            record(reconciliation=actual,receipt=get(var("observed"),"/receipt")),
            "actual-pinned-WP06-factual-reconciliation"))}
