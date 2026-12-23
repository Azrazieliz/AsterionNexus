"""Opt-in finite, decoded-output repeat qualification for learned E04 clips."""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, G, L, Len, Q, R, V, Z
from .contracts import OwnedFault


RATE_KEYS=("maximumCrossCutRateRms","maximumCrossCutRateAbsolute","maximumScaleRateRms",
    "maximumScaleRateAbsolute","minimumInwardActivityRms")
RATE_OUTPUTS=("schema","passed","state","indexes","frameDigests","exactStep","twoInwardScales","linearLightUnit",
    "cutRateDisagreement","scaleRateDisagreement","leftInwardRate","rightInwardRate","exactDecodedAnchorAgreement",
    "continuousLearnedTrajectoryProved")


def repeat_enrollment(raw, actual, phase, lift, subframe):
    if not isinstance(raw,dict) or set(raw)!={"schema","revision","evidence","policy"} or raw["schema"]!="asterion.planar-learned-repeat-enrollment/1":
        raise OwnedFault("unacquired_planar_learned_repeat","Repeat needs a separate signed finite visible-rate policy")
    revision=raw["revision"]
    roots=raw["evidence"]
    used=set(phase["evidence"]) | set(lift["fittingEvidence"]) | set(lift["checkingEvidence"]) | set(subframe["evidence"])
    revisions={phase["revision"],subframe["revision"],lift["lift"]["revision"],lift["calibration"]["revision"],"self"}
    if not isinstance(revision,str) or not revision or revision in revisions or not isinstance(roots,list) or not roots or any(
        not isinstance(root,str) or root not in actual or root in used for root in roots) or len(set(roots))!=len(roots):
        raise OwnedFault("unacquired_planar_learned_repeat","Separate authority and exact evidence roots required for playback-rate gates")
    p=raw["policy"]
    if (not isinstance(p,dict) or set(p)!=set(RATE_KEYS) or any(type(p[k]) not in (int,float) or not 0<=p[k]<=float.fromhex("0x1.fffffep+127")
        for k in RATE_KEYS) or p["minimumInwardActivityRms"]<=0 or p["maximumCrossCutRateRms"]>p["maximumCrossCutRateAbsolute"]
        or p["maximumScaleRateRms"]>p["maximumScaleRateAbsolute"] or subframe["policy"]["maximumSubframeDenominator"]<3):
        raise OwnedFault("invalid_planar_learned_repeat","Finite distinct inward-scale and premultiplied-linear-light rate limits required")
    return {"revision":revision,"evidence":list(roots),"policy":dict(p)}


def signed_cut_function(namespace, codec_factor):
    handle,descriptor,windows,base,cut=map(V,("handle","descriptor","windows","base","cut"))
    total=G(descriptor,"/frameCount")
    original_terminal={"op":"rational","value":G(descriptor,"/delay"),"scale":total}
    period_end=G(cut,"/terminalTime",C(None))
    authority=G(descriptor,"/authority")
    entry=At(windows,C(0))
    exit=At(windows,Z("sub",Len(windows),C(1)))
    proof=L([
        ("base",Call("subframe.read",handle,C("/payload/standalonePhaseCandidate"))),
        ("cut",G(base,"/sampledCyclicCut",C(None))),
        ("readback",Both(Q("eq",G(handle,"/namespace"),C(namespace)),Q("eq",G(base,"/authority",C(None)),authority),
            Q("eq",G(base,"/repeatingOutput",C(None)),C(False)),Q("eq",G(cut,"/schema",C(None)),C("asterion.planar-sampled-cyclic-cut-observation/1")),
            Q("eq",G(cut,"/terminalFrameIsEmitted"),C(False)),Q("eq",period_end,original_terminal),
            Q("eq",G(cut,"/phaseAuthority"),authority),Q("eq",G(cut,"/sampleFramesPerSide"),C(codec_factor)),
            Q("eq",G(cut,"/entryWindow"),G(entry,"/sampleDigest")),Q("eq",G(cut,"/exitWindow"),G(exit,"/sampleDigest")),
            Q("eq",G(cut,"/exitContextOrigin"),G(exit,"/latentClock/originFrame")),
            Q("ne",G(cut,"/terminalOrigin"),G(cut,"/exitContextOrigin")),
            Q("ne",G(cut,"/terminalOrigin"),G(entry,"/latentClock/originFrame")),
            Q("ne",G(cut,"/terminalContextResidues"),G(cut,"/firstContextResidues")),
            G(cut,"/preTerminalComparison/passed"),G(cut,"/postTerminalComparison/passed"),
            Q("eq",G(cut,"/productionRepeatAuthorized"),C(False)))),
    ],R(period=period_end,terminalWindowOrigin=G(cut,"/terminalOrigin",C(None)),firstWindow=G(entry,"/sampleDigest"),
        lastWindow=G(exit,"/sampleDigest"),authority=authority,
        digest={"op":"digest","domain":"owned-E04-learned-high-rate-prior-cut/v1","value":cut},passed=V("readback")))
    return {"parameters":["handle","descriptor","windows"],"body":proof}
