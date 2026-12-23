"""Acquired native-scope localization and exact preservation of source pixels."""
from __future__ import annotations

import math
from .contracts import OwnedFault


def calibration_policy(value):
    low,high=value["protectedMaximum"],value["editableMinimum"]
    if not all(type(number) in (int,float) and math.isfinite(number) for number in (low,high)) or not 0<=low<high<=1:
        raise OwnedFault("invalid_calibration","Acquired edit localization needs distinct finite confidence boundaries")
    receipt=value["evidenceRevision"]
    if not isinstance(receipt,str) or len(receipt)!=64 or any(c not in "0123456789abcdef" for c in receipt):
        raise OwnedFault("unacquired","Edit localization lacks its actual frozen calibration evidence identity")
    return low,high


def editable_region(model,image,native,mask,*,policy,budget,retention,protected=None):
    import numpy as np
    import torch
    low,high=calibration_policy(policy)
    amount=image.shape[-2]*image.shape[-1]
    budget.charge(work=amount,reserve=amount*16)
    transferred=False
    try:
        logits=model.edit(image,native,mask)
        probabilities=logits.sigmoid()[0,0].detach().cpu().numpy()
        if not np.isfinite(probabilities).all():
            raise OwnedFault("nonfinite_correspondence","Acquired source correspondence is nonfinite")
        protection=np.zeros(probabilities.shape,dtype=bool) if protected is None else np.asarray(protected)
        if protection.shape!=probabilities.shape or protection.dtype.kind!="b":
            raise OwnedFault("invalid_native_scope","Native protected samples must retain their exact actual boolean extent")
        unresolved=(probabilities>low)&(probabilities<high)&~protection
        if unresolved.any():
            raise OwnedFault("ambiguous_native_correspondence","Owned localization requires a resolved source/feature interpretation before pixel edits",
                unresolvedPixels=int(unresolved.sum()),calibration=policy["evidenceRevision"])
        editable=(probabilities>=high)&~protection
        retained={"probability":probabilities,"editable":editable,"protected":~editable,"explicitProtection":protection,
            "calibration":policy,"method":"owned-multiscale-native-attention","empiricalLocalityAcceptance":"pending"}
        retention.claim(retained,credit=amount*16);transferred=True
        return editable,retained
    finally:
        if not transferred:budget.release(amount*16)
