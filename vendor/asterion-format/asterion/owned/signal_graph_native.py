"""Owned causal graph vocabulary and explicit resource admission.

This compiles executable signal relationships, including nonlinear branching,
sidechains and delayed feedback. It neither names sounds nor supplies learned
musical choices. The E05/Artist construction owns those actual decisions.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver import object_schema


def graph_policy(value):
    counts=("maximumNodes","maximumEdges","maximumSamples","maximumTotalSamples","maximumDelaySamples",
        "maximumFirTaps","maximumOversampling","maximumStabilityIterations","maximumControlPoints")
    if not isinstance(value,dict) or set(value)!=set(counts)|{"coefficientTolerance","stabilityMargin"} or any(
            type(value[name]) is not int or value[name]<=0 for name in counts):
        raise OwnedFault("invalid_resource_profile","Causal audio requires its exact positive processing/state extents")
    if value["maximumSamples"]>value["maximumTotalSamples"] or value["maximumOversampling"]<2:
        raise OwnedFault("invalid_resource_profile","Actual graph block and oversampled clocks are inconsistent")
    for name in ("coefficientTolerance","stabilityMargin"):
        if type(value[name]) not in (int,float) or not math.isfinite(value[name]) or not 0<value[name]<1:
            raise OwnedFault("invalid_resource_profile","Causal audio needs explicit finite numerical admission margins",field=name)
    return dict(value)


def graph_schema(*,maximum_nodes,maximum_edges,text_bytes=4096,policy):
    p=graph_policy(policy)
    label={"type":"string","minLength":1,"maxLength":text_bytes}
    number={"type":"number","maxDigits":24};positive={**number,"minimum":0}
    count={"type":"integer","minimum":0,"maxDigits":18}
    array=lambda item,maximum,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":maximum}
    coefficients=object_schema({"a":array(number,3,3),"b":array(number,3,3)})
    effect={"oneOf":[object_schema({"kind":{"const":"sum"}}),object_schema({"kind":{"const":"biquad"},"coefficients":coefficients}),
        object_schema({"kind":{"const":"tanh"},"drive":positive,"ceiling":positive,
            "oversampling":{**count,"minimum":2,"maximum":p["maximumOversampling"]},"lowpass":array(number,p["maximumFirTaps"],1)}),
        object_schema({"kind":{"const":"compressor"},"threshold":positive,"ratio":{**number,"minimum":1},
            "attackSeconds":positive,"releaseSeconds":positive,"makeupGain":positive,"sidechain":{"type":"boolean"}}),
        object_schema({"kind":{"const":"switch"},"threshold":positive,"transitionSeconds":positive,"sidechain":{"type":"boolean"}})]}
    edge=object_schema({"from":label,"port":{"enum":["signal","alternate","sidechain"]},"delaySamples":{**count,"maximum":p["maximumDelaySamples"]},
        "matrix":array(array(number,8,1),8,1),"gain":number})
    node=object_schema({"id":label,"channels":{**count,"minimum":1,"maximum":8},
        "inputs":array(edge,min(maximum_edges,p["maximumEdges"]),1),"effect":effect})
    from .sound import CHANNEL_LAYOUTS
    return object_schema({"schema":{"const":"asterion.signal-graph/2"},"sampleRate":{**count,"minimum":1},
        "channelLayout":{"enum":[list(row) for row in CHANNEL_LAYOUTS]},"nodes":array(node,min(maximum_nodes,p["maximumNodes"]),1),"output":label,
        "feedbackWeights":array(object_schema({"id":label,"weight":{**number,"exclusiveMinimum":0}}),min(maximum_nodes,p["maximumNodes"]),1),
        "tailSamples":{**count,"maximum":p["maximumTotalSamples"]}})
