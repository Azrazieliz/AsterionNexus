"""Compile source-bound relational evidence from the existing E08 mask head.

No additional vision model or semantic relation catalogue is introduced. The
same acquired score calibration and exact producer mask cutoff remain pinned.
"""
from .resolver_native import const, record, get, at, array


def relational_observation(plan, source, pixels, perception, threshold_logit):
    policy = plan["measurement_policy"]
    return {"op": "image.recognition-relations", "request": record(
        schema=const("asterion.recognition-relational-observation/1"),
        source=source, sourceSha256=get(pixels, "/sourceSha256"),
        sourceExtent=array(at(get(pixels, "/shape"), const(2)), at(get(pixels, "/shape"), const(3))),
        logits=get(perception, "/mask_logits"), calibration=const(plan["mask_calibration"]),
        scorePolicy=const("acquired-mask-calibration"),
        thresholdLogit=const(threshold_logit), maximumPixels=const(policy["maximum_pixels"]),
        maximumRegions=const(policy["maximum_regions"]))}
