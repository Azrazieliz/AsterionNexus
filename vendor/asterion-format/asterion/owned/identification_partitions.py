"""Calibrated source-supported duplicate/split hypotheses, without identity votes.

Each partition retains all original region graphs. Repeated evidence from the
same pixels is grouped once; merging does not average canonical facts, erase
uncertainty or multiply correlated recognition probabilities.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault,digest
from .identification import require_calibration


def partition_policy(value):
    value=require_calibration(value,"subject-partitions")
    coefficients=value.get("logistic_coefficients",())
    if len(coefficients)!=5 or any(type(x) not in (int,float) or not math.isfinite(x) for x in coefficients):
        raise OwnedFault("invalid_calibration","Duplicate hypotheses need an acquired overlap/landmark/feature likelihood")
    for key in ("minimum_shared_landmarks","maximum_frontier_states","maximum_pairs_per_stage"):
        if type(value.get(key)) is not int or value[key]<=0:
            raise OwnedFault("invalid_calibration","Partition resource/support domain differs",field=key)
    if not 0<=value.get("maximum_distinct_probability",-1)<value.get("minimum_duplicate_probability",-1)<=1:
        raise OwnedFault("invalid_calibration","Duplicate/distinct thresholds have no independently calibrated domain")
    return value


def _partitions(subjects,masks,measurements,features,*,source,policy,budget):
    import numpy as np
    policy=partition_policy(policy)
    regions=sorted(subject["region"] for subject in subjects)
    if len(regions)!=len(set(regions)):
        raise OwnedFault("invalid_native_value","Partition input repeats an actual region")
    feature=np.asarray(features)
    if feature.ndim!=2 or len(feature)!=len(masks) or not np.isfinite(feature).all():
        raise OwnedFault("invalid_native_value","Actual query features do not cover the source masks")
    pairs=[]
    for i,left in enumerate(regions):
        for right in regions[i+1:]:
            budget.charge(work=masks[left].size*2+feature.shape[1]*8+len(measurements[left]["landmarks"])*16)
            intersection=int(np.logical_and(masks[left],masks[right]).sum())
            union=int(np.logical_or(masks[left],masks[right]).sum())
            iou=intersection/union if union else 0.
            common=[]
            for a,b in zip(measurements[left]["landmarks"],measurements[right]["landmarks"]):
                if a["index"]!=b["index"]:
                    raise OwnedFault("invalid_native_value","Actual landmark correspondence indices differ")
                if a["status"]==b["status"]=="observed-inferred":
                    common.append(math.sqrt(sum((a["position"][axis]-b["position"][axis])**2/
                        (a["covariance"][axis][axis]+b["covariance"][axis][axis]) for axis in (0,1))))
            x,y=feature[left].astype(np.float64),feature[right].astype(np.float64)
            norm=math.sqrt(float(x@x)*float(y@y))
            cosine=float(x@y)/norm if norm>0 else None
            measured=len(common)>=policy["minimum_shared_landmarks"] and cosine is not None
            probability=None
            if measured:
                variables=(1.,iou,sum(common)/len(common),cosine,len(common)/max(1,len(measurements[left]["landmarks"])))
                logit=sum(a*b for a,b in zip(variables,policy["logistic_coefficients"]))
                probability=1/(1+math.exp(-max(-700.,min(700.,logit))))
            state="duplicate-inferred" if measured and probability>=policy["minimum_duplicate_probability"] else "distinct-inferred" if measured and probability<=policy["maximum_distinct_probability"] else "ambiguous"
            pairs.append({"left":left,"right":right,"intersection":intersection,"union":union,"intersectionOverUnion":iou,
                "sharedLandmarks":len(common),"meanScaledLandmarkDistance":sum(common)/len(common) if common else None,
                "featureCosine":cosine,"duplicateProbability":probability,"state":state,"calibration":policy["revision"]})
    frontier=[{"groups":[[region] for region in regions],"separations":[],"logProbability":0.}]
    position=0;reason=None
    search_pairs=sorted(pairs,key=lambda pair: {"duplicate-inferred":0,"distinct-inferred":1,"ambiguous":2}[pair["state"]])
    for pair in search_pairs:
        if position>=policy["maximum_pairs_per_stage"]:
            reason="pair-stage-bound";break
        proposed=[]
        for state in frontier:
            budget.charge(work=max(1,len(regions))**2)
            left=next(group for group in state["groups"] if pair["left"] in group)
            right=next(group for group in state["groups"] if pair["right"] in group)
            for duplicate in ((True,) if pair["state"]=="duplicate-inferred" else (False,) if pair["state"]=="distinct-inferred" else (False,True)):
                if not duplicate and left is right:
                    continue
                joined=sorted(set(left+right))
                if duplicate and any(a in joined and b in joined for a,b in state["separations"]):
                    continue
                groups=[list(group) for group in state["groups"]]
                separations=list(state["separations"])
                if duplicate and left is not right:
                    groups=[group for group in groups if group!=left and group!=right]+[joined]
                    groups.sort(key=lambda group:group[0])
                elif not duplicate:
                    separations.append([pair["left"],pair["right"]])
                probability=pair["duplicateProbability"]
                score=0. if probability is None else math.log(max(1e-300,probability if duplicate else 1-probability))
                proposed.append({"groups":groups,"separations":separations,"logProbability":state["logProbability"]+score})
        if len(proposed)>policy["maximum_frontier_states"]:
            reason="frontier-bound";break
        frontier=proposed;position+=1
        if not frontier:
            reason="conflicting-calibrated-partition-evidence";break
    complete=position==len(pairs)
    by_region={subject["region"]:subject for subject in subjects}
    alternatives=[]
    if complete:
        for state in frontier:
            membership={region:i for i,group in enumerate(state["groups"]) for region in group}
            separations=[];score=0.
            for pair in pairs:
                duplicate=membership[pair["left"]]==membership[pair["right"]]
                if not duplicate:separations.append([pair["left"],pair["right"]])
                probability=pair["duplicateProbability"]
                if probability is not None:score+=math.log(max(1e-300,probability if duplicate else 1-probability))
            state={**state,"separations":separations,"logProbability":score}
            groups=[]
            for members in state["groups"]:
                actual=np.zeros_like(masks[members[0]],dtype=np.bool_)
                for region in members:
                    budget.charge(work=actual.size)
                    actual|=masks[region]
                groups.append({"identity":digest({"source":source,"regions":members}),"regions":members,
                    "members":[by_region[region] for region in members],"mask":actual,"source":source,
                    "evidencePolicy":"one correlated source group; no multiplied member likelihood","canonicalWrite":False})
            alternatives.append({**state,"subjects":groups})
    return {"complete":complete,"alternatives":alternatives,"pairs":pairs,
        "continuation":None if complete else {"pairIndex":position,"frontier":frontier,"reason":reason,
            "source":source,"calibration":policy["revision"],"searchPairs":search_pairs,"requiresAuthenticatedTaskResume":True},
        "calibration":policy["revision"],"canonicalWrite":False}


def partitions(subjects,masks,measurements,features,*,source,policy,budget,retention):
    policy=partition_policy(policy)
    if retention is None or retention.budget is not budget:
        raise OwnedFault("invalid_budget","Partition hypotheses need their actual retained output owner")
    regions=len(subjects);frontier=policy["maximum_frontier_states"]
    amount=regions*regions*4096+frontier*max(1,regions*regions)*1024+frontier*regions*masks.shape[-1]*masks.shape[-2]*8+features.size*32
    budget.charge(reserve=amount)
    try:
        result=_partitions(subjects,masks,measurements,features,source=source,policy=policy,budget=budget)
        return retention.claim(result,credit=amount)
    except BaseException:
        budget.release(amount)
        raise


def grouped_decisions(partition,decisions):
    by_subject={decision["subject"]:decision for decision in decisions}
    result=[]
    for group in partition["subjects"]:
        members=[by_subject[subject["identity"]] for subject in group["members"]]
        identities={row.get("identity") for row in members}
        identity=next(iter(identities)) if len(identities)==1 and None not in identities else None
        statuses={row["status"] for row in members}
        status="identified-inferred" if identity else next(iter(statuses)) if len(statuses)==1 else "ambiguous-or-unresolved-members"
        result.append({"subject":group["identity"],"identity":identity,"status":status,
            "members":members,"evidencePolicy":"correlated source observations are not multiplied","canonical_write":False})
    return result
