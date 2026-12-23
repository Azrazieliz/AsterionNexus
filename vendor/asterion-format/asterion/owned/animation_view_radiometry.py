"""Bounded linear-light fitting for already registered original artwork views."""
from __future__ import annotations

import math

from .contracts import OwnedFault


def _fail(detail):
    raise OwnedFault("unresolved_material_view_radiometry",detail)


def validate_radiometry(policy):
    if (not isinstance(policy,dict) or set(policy)!={"schema","maximumSamples","minimumFitSamples","minimumCheckSamples",
            "maximumGainRatio","maximumLinearOffset","maximumFitResidual","maximumCheckResidual",
            "minimumChannelSpan","maximumExtrapolation"}
            or policy["schema"]!="asterion.native-linear-material-appearance-transfer-policy/1"
            or type(policy["maximumSamples"]) is not int or not 64<=policy["maximumSamples"]<=4096
            or type(policy["minimumFitSamples"]) is not int or not 12<=policy["minimumFitSamples"]
            or type(policy["minimumCheckSamples"]) is not int or not 6<=policy["minimumCheckSamples"]
            or policy["minimumFitSamples"]+policy["minimumCheckSamples"]>policy["maximumSamples"]
            or any(type(policy[k]) not in (int,float) or not low<=policy[k]<=high for k,low,high in (
                 ("maximumGainRatio",1.,4.),("maximumLinearOffset",0.,0.15),("maximumFitResidual",1.e-5,0.08),
                 ("maximumCheckResidual",1.e-5,0.1),("minimumChannelSpan",0.02,1.),("maximumExtrapolation",0.,0.10)))):
        _fail("Appearance calibration requires exact signed material-channel and independent check limits")
    return policy


def to_linear(srgb):
    return srgb/12.92 if srgb<=0.04045 else ((srgb+0.055)/1.055)**2.4


def to_srgb(linear):
    return linear*12.92 if linear<=0.0031308 else 1.055*linear**(1./2.4)-0.055


def _fit_channel(pairs,threshold,budget):
    pairs=list(pairs)
    weights=[1.]*len(pairs)
    for _ in range(5):
        budget.charge(work=64*len(pairs))
        n=math.fsum(weights)
        xbar=math.fsum(w*x for w,(x,_) in zip(weights,pairs,strict=True))/n
        ybar=math.fsum(w*y for w,(_,y) in zip(weights,pairs,strict=True))/n
        variance=math.fsum(w*(x-xbar)**2 for w,(x,_) in zip(weights,pairs,strict=True))
        if variance<=1.e-12*n:
            _fail("Measured material channel has insufficient independent contrast for exposure correction")
        covariance=math.fsum(w*(x-xbar)*(y-ybar) for w,(x,y) in zip(weights,pairs,strict=True))
        gain=covariance/variance
        offset=ybar-gain*xbar
        weights=[min(1.,threshold/max(abs(gain*x+offset-y),1.e-15)) for x,y in pairs]
    return gain,offset


def fit_view_radiometry(samples,policy,budget):
    # The spatial partition is imposed at sample collection and does not
    # depend on color residual, confidence, or the separate hold-out image.
    fitting=[(source,target) for split,source,target in samples if split=="fit"]
    checks=[(source,target) for split,source,target in samples if split=="check"]
    if len(fitting)<policy["minimumFitSamples"] or len(checks)<policy["minimumCheckSamples"]:
        _fail("Original overlap does not independently support both photometric fit and check")
    budget.charge(reserve=len(samples)*512)
    try:
        cap=policy["maximumFitResidual"]
        preliminary=[_fit_channel(((a[i],b[i]) for a,b in fitting),cap,budget) for i in range(3)]
        admitted=[(a,b) for a,b in fitting if max(abs(scale*x+shift-y) for (scale,shift),x,y
                    in zip(preliminary,a,b,strict=True))<=cap]
        if len(admitted)<policy["minimumFitSamples"] or len(admitted)*5<len(fitting)*4:
            _fail("Measured source coloration does not support one stable material transfer")
        model=[]
        for i in range(3):
            values=[a[i] for a,_ in admitted]
            minimum,maximum=min(values),max(values)
            if maximum-minimum<policy["minimumChannelSpan"]:
                _fail("Material color correction is not identifiable over the admitted channel range")
            gain,bias=_fit_channel(((a[i],b[i]) for a,b in admitted),cap,budget)
            if not (1./policy["maximumGainRatio"]<=gain<=policy["maximumGainRatio"]
                    and abs(bias)<=policy["maximumLinearOffset"]):
                _fail("Recovered color change exceeds the authorized physical capture response")
            model.append([gain,bias,minimum,maximum])
        final_fit=[max(abs(gain*v+bias-expected)
            for (gain,bias,_,_),v,expected in zip(model,source,target,strict=True)) for source,target in admitted]
        final_fit=[error for error in final_fit if error<=cap]
        if len(final_fit)<policy["minimumFitSamples"] or len(final_fit)*5<len(fitting)*4:
            _fail("Final exposure response no longer fits the independently observed original material")
        results=[]
        for source,target in checks:
            budget.charge(work=20)
            # Do not silently use unsupported check values for evaluation.
            if any(not low<=v<=high for (_,_,low,high),v in zip(model,source,strict=True)):
                continue
            results.append(max(abs(gain*v+bias-expected)
                for (gain,bias,_,_),v,expected in zip(model,source,target,strict=True)))
        passed=[error for error in results if error<=policy["maximumCheckResidual"]]
        if len(passed)<policy["minimumCheckSamples"] or len(passed)*5<len(checks)*4:
            _fail("Linear-light material transfer does not verify on the reserved observed spatial samples")
        return {"schema":"asterion.native-calibrated-linear-material-transfer/1","channels":model,
            "fitSamples":len(final_fit),"reservedCheckSamples":len(passed),"maximumFittedLinearError":max(final_fit),
            "maximumCheckedLinearError":max(passed),
            "maximumExtrapolation":policy["maximumExtrapolation"]}
    finally:
        budget.release(len(samples)*512)


def correct_premultiplied(linear,model):
    alpha=linear[3]
    if alpha<=0.:
        return None
    adjusted=[]
    for (gain,bias,low,high),value in zip(model["channels"],linear[:3],strict=True):
        straight=value/alpha
        scope=model["maximumExtrapolation"]
        if not low-scope<=straight<=high+scope:
            return None
        corrected=gain*straight+bias
        if not 0.<=corrected<=1.:
            return None
        adjusted.append((2.*to_srgb(corrected)-1.)*alpha)
    return (*adjusted,alpha)
