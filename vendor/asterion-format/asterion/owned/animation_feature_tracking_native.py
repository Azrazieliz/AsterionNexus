"""Enrollment of independently sourced, optional E04 local raster tracking."""
from __future__ import annotations

from copy import deepcopy
from math import isfinite

from .contracts import OwnedFault

_FIELDS = {
    "role", "feature", "firstFramePixel", "patchRadius", "maximumStepPixels",
    "maximumSecondDifferencePixels", "minimumMeanSquaredContrast", "maximumMeanSquaredPatchError",
    "minimumDistinctMatchSeparation", "minimumAlpha", "independentCalibration", "observedOriginalPatch",
}
_NUMERIC = ("minimumMeanSquaredContrast", "maximumMeanSquaredPatchError",
            "minimumDistinctMatchSeparation", "minimumAlpha")


def checked_feature_tracks(rows, extent):
    """The bounds describe locally observed visible support, not canonical identity."""
    _, height, width = extent
    valid = (isinstance(rows, list) and bool(rows)
             and all(isinstance(row, dict) and _FIELDS <= set(row) <= _FIELDS | {"pixelSubdivisions", "affineTransforms", "maximumAffineCoefficientStepTicks", "visibilityRecovery"} for row in rows))
    if not valid:
        raise OwnedFault("invalid_planar_feature_tracking", "Actual typed local feature calibration roster is required")
    seen=set()
    grids=set()
    for row in rows:
        role, feature = row["role"], row["feature"]
        if not isinstance(role,str) or not role or role in seen or not isinstance(feature,str) or not feature:
            raise OwnedFault("invalid_planar_feature_tracking", "Each independently enrolled local feature needs a distinct role")
        seen.add(role)
        q=row.get("pixelSubdivisions",1)
        if (type(q) is not int or q<=0 or q & (q-1) or 2*q*max(width,height)>2**53):
            raise OwnedFault("invalid_planar_feature_tracking", "Actual feature lattice needs positive dyadic subdivisions and exact physical extent")
        grids.add(q)
        xy=row["firstFramePixel"]
        r,step,second=(row[name] for name in ("patchRadius","maximumStepPixels","maximumSecondDifferencePixels"))
        if (not isinstance(xy,list) or len(xy)!=2 or any(type(v) is not int for v in [*xy,r,step,second])
                or not (r>0 and 0<step<=max(width,height) and 0<=second<=2*max(width,height))
                or not (r<=xy[0]<width-r and r<=xy[1]<height-r)):
            raise OwnedFault("invalid_planar_feature_tracking", "Feature must have complete tracked patch and physically bounded local raster coordinates")
        affine=row.get("affineTransforms")
        affine_step=row.get("maximumAffineCoefficientStepTicks")
        if "affineTransforms" in row or "maximumAffineCoefficientStepTicks" in row:
            if (not isinstance(affine,list) or not affine or affine[0]!=[q,0,0,q]
                    or type(affine_step) is not int or not 0<affine_step<=2**64-1):
                raise OwnedFault("invalid_planar_feature_tracking", "Actual original-frame affine hypotheses and a positive transition bound are required")
            seen_matrices=set()
            for matrix in affine:
                if (not isinstance(matrix,list) or len(matrix)!=4
                        or any(type(v) is not int or not -2**63<=v<2**63 for v in matrix)):
                    raise OwnedFault("invalid_planar_feature_tracking", "Affine hypotheses are exact signed position-lattice matrices")
                a,b,c,d=matrix
                if (a*d-b*c==0 or tuple(matrix) in seen_matrices
                        or 2*r*(abs(a)+abs(b))>(width-1)*q
                        or 2*r*(abs(c)+abs(d))>(height-1)*q):
                    raise OwnedFault("invalid_planar_feature_tracking", "Distinct nonsingular affine hypotheses require complete possible original patch support")
                seen_matrices.add(tuple(matrix))
        if "visibilityRecovery" in row:
            recovery=row["visibilityRecovery"]
            if (not isinstance(recovery,dict) or set(recovery)!={"maximumUnobservedFrames","maximumReachableHypotheses"}
                    or any(type(v) is not int or not 0<v<=2**53 for v in recovery.values())):
                raise OwnedFault("invalid_planar_feature_tracking", "Visibility recovery needs an independently calibrated gap duration and reachable-state resource grant")
        vals=[row[key] for key in _NUMERIC]
        if (any(type(v) not in (int,float) or not isfinite(v) for v in vals)
                or min(vals[:3])<=0 or not 0<=vals[3]<=1):
            raise OwnedFault("invalid_planar_feature_tracking", "Local match requires independent finite contrast, appearance, uniqueness and visibility thresholds")
        measured=row["observedOriginalPatch"]
        side=2*r+1
        if not isinstance(measured,dict) or set(measured)!={"shape","samples"} or measured["shape"] not in ([1,side,side],[3,side,side]):
            raise OwnedFault("unacquired_planar_feature_tracking", "Actual original measured feature patch shape is required")
        pixels=measured["samples"]
        if (not isinstance(pixels,list) or len(pixels)!=measured["shape"][0]*side**2
                or any(type(v) not in (int,float) or not isfinite(v) or not -1<=v<=1 for v in pixels)):
            raise OwnedFault("unacquired_planar_feature_tracking", "Feature calibration needs complete original normalised sample values")
        pin=row["independentCalibration"]
        if (not isinstance(pin,dict) or set(pin)!={"evidenceRoot","revision","mediaSha256","partition"}
                or pin["partition"]!="protected-independent"
                or any(not isinstance(pin[k],str) or not pin[k] or pin[k]=="self" for k in ("revision","evidenceRoot"))
                or not isinstance(pin["mediaSha256"],str) or len(pin["mediaSha256"])!=64
                or any(c not in "0123456789abcdef" for c in pin["mediaSha256"])):
            raise OwnedFault("unacquired_planar_feature_tracking", "Local feature limits must pin exact independent original calibration")
    if len(grids)!=1:
        raise OwnedFault("invalid_planar_feature_tracking", "All local features in one raster use the same enrolled exact position lattice")
    return deepcopy(rows)


def pin_feature_tracks(rows, actual, authorized, channels):
    for row in rows:
        pin=row["independentCalibration"]
        root=pin["evidenceRoot"]
        record=actual.get(root)
        source=None if record is None else record.get("source")
        native=None if record is None else record.get("native")
        calibration=native.get("rasterFeatureCalibration") if isinstance(native,dict) else None
        measurement={k:v for k,v in row.items() if k!="independentCalibration"}
        if (root not in authorized or not isinstance(source,dict) or not isinstance(calibration,dict)
                or record["sha256"]!=pin["mediaSha256"] or source.get("revision")!=pin["revision"]
                or calibration.get("schema")!="asterion.native-raster-feature-calibration/1"
                or calibration.get("partition")!="protected-independent"
                or calibration.get("derivative")!="E04" or row["observedOriginalPatch"]["shape"][0]!=min(3,channels)
                or not isinstance(calibration.get("features"),list) or measurement not in calibration["features"]):
            raise OwnedFault("unacquired_planar_feature_tracking", "No authorized independent original calibrates the exact stated feature limits",
                             feature=row["feature"])


def phase_feature_enrollment(raw, phase, lift, actual, extent, channels, bounds):
    fields={"schema","evidence","periodFrames","phaseRevision","liftRevision","tracks"}
    if (not isinstance(raw,dict) or set(raw)!=fields or raw["schema"]!="asterion.native-phase-zero-feature-calibration/1"
            or raw["phaseRevision"]!=phase["revision"] or raw["liftRevision"]!=lift["lift"]["revision"]):
        raise OwnedFault("unacquired_planar_phase_tracking", "Phase-zero feature enrollment needs the actual signed phase and lift revisions")
    minimum,maximum,factor,first_window=bounds
    period=raw["periodFrames"]
    if (type(period) is not int or not minimum<=period<=maximum or period%factor!=0 or factor<2 or first_window<2):
        raise OwnedFault("invalid_planar_phase_tracking", "The actual phase cadence must support two independently checked cut samples")
    roots=raw["evidence"]
    if (not isinstance(roots,list) or not roots or any(not isinstance(root,str) or root not in actual for root in roots)
            or len(set(roots))!=len(roots) or set(roots)&set(lift["fittingEvidence"])):
        raise OwnedFault("unacquired_planar_phase_tracking", "Phase samples need original independent evidence, disjoint from learned phase fitting")
    tracks=checked_feature_tracks(raw["tracks"],extent)
    pin_feature_tracks(tracks,actual,roots,channels)
    for row in tracks:
        pin=row["independentCalibration"]
        record=actual[pin["evidenceRoot"]]["native"]["rasterFeatureCalibration"]
        if (record.get("phaseLiftRevision")!=raw["liftRevision"] or record.get("phaseRevision")!=raw["phaseRevision"]
                or record.get("periodFrames")!=period or record.get("originFrame")!=0):
            raise OwnedFault("unacquired_planar_phase_tracking", "Feature calibration must describe the actual admitted phase-zero sample")
    return {"periodFrames":period,"phaseRevision":raw["phaseRevision"],"liftRevision":raw["liftRevision"],
            "evidence":list(roots),"tracks":tracks}
