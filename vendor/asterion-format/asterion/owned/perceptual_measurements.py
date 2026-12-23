"""Actual source-pixel, silhouette and landmark measurements for owned E08.

These are derived observations with explicit image coordinates and calibrated
support. They do not turn rendered colors into physical reflectance, estimate
unseen body dimensions, or promote a model's label to canonical knowledge.
"""
from __future__ import annotations

import math

from .contracts import OwnedFault


def measurement_policy(record):
    from .identification import require_calibration
    require_calibration(record, "native-perceptual-measurement")
    positive = ("maximum_pixels", "maximum_regions", "maximum_landmarks", "minimum_pixels")
    if any(type(record.get(key)) is not int or record[key] <= 0 for key in positive):
        raise OwnedFault("invalid_calibration", "Native measurement resource/support bounds differ")
    if type(record.get("erosion_radius")) is not int or record["erosion_radius"] < 0:
        raise OwnedFault("invalid_calibration", "Native mask erosion is an explicit nonnegative grid radius")
    if not 0 <= record.get("opacity_threshold", -1) <= 1 or not 0 < record.get("minimum_chromatic_sum", 0) <= 3:
        raise OwnedFault("invalid_calibration", "Actual color measurement support domain differs")
    probabilities = record.get("quantiles")
    if not isinstance(probabilities, list) or not probabilities or probabilities != sorted(set(probabilities)) or any(type(p) not in (int, float) or not math.isfinite(p) or not 0 <= p <= 1 for p in probabilities):
        raise OwnedFault("invalid_calibration", "Actual robust measurement quantiles differ")
    landmark = record.get("landmark", {})
    if not 0 < landmark.get("temperature", 0) or not math.isfinite(landmark.get("temperature", math.inf)) or not math.isfinite(landmark.get("offset", math.inf)):
        raise OwnedFault("invalid_calibration", "Actual landmark visibility calibration differs")
    sigma = landmark.get("coordinate_sigma", ())
    if len(sigma) != 2 or any(type(value) not in (int, float) or not math.isfinite(value) or value <= 0 for value in sigma):
        raise OwnedFault("invalid_calibration", "Actual normalized landmark uncertainty is unavailable")
    if not 0 < landmark.get("minimum_visibility", 0) < 1:
        raise OwnedFault("invalid_calibration", "Landmark support needs a measured visibility threshold")
    floors=record.get("uncertainty_floors",{})
    required=("code_value","chromaticity","area","centroid","boundary_length")
    if set(floors)!=set(required) or any(type(floors[k]) not in (int,float) or not math.isfinite(floors[k]) or floors[k]<=0 for k in required):
        raise OwnedFault("invalid_calibration", "Source measurement comparison needs its actual independently acquired uncertainty floors")
    seen = set()
    for ratio in record.get("ratios", ()):
        if not ratio.get("id") or ratio["id"] in seen or any(len(ratio.get(key, ())) != 2 or any(type(index) is not int or not 0 <= index < record["maximum_landmarks"] for index in ratio[key]) for key in ("numerator", "denominator")):
            raise OwnedFault("invalid_calibration", "Actual image-landmark ratio declaration differs")
        if not 0 < ratio.get("minimum_denominator", 0) or not math.isfinite(ratio["minimum_denominator"]) or not 0 <= ratio.get("perspective_uncertainty", -1) or not math.isfinite(ratio["perspective_uncertainty"]):
            raise OwnedFault("invalid_calibration", "A ratio lacks its actual perspective/denominator uncertainty policy")
        seen.add(ratio["id"])
    return record


def quantile(values, probability):
    """Linear order-statistic quantile, retaining the actual interpolation."""
    if not values:
        return None
    ordered = sorted(values)
    position = probability * (len(ordered) - 1)
    lower = math.floor(position)
    upper = min(lower + 1, len(ordered) - 1)
    return ordered[lower] + (ordered[upper] - ordered[lower]) * (position - lower)


def _measure(pixels, masks, landmarks, *, source, policy, budget):
    """pixels=NCHW code values, masks=QHW booleans, landmarks=QL3."""
    import numpy as np
    policy = measurement_policy(policy)
    if not all(isinstance(value,np.ndarray) for value in (pixels,masks,landmarks)):
        raise OwnedFault("invalid_native_value","Measurement arrays must already be decoded and admitted by their source owner")
    if pixels.ndim != 4 or pixels.shape[0] != 1 or pixels.shape[1] not in (3, 4) or masks.ndim != 3 or masks.dtype != np.bool_:
        raise OwnedFault("invalid_native_value", "Actual pixel/mask representation differs")
    _, channels, height, width = pixels.shape
    regions, mh, mw = masks.shape
    if min(height, width, mh, mw, regions) <= 0 or max(height * width, mh * mw) > policy["maximum_pixels"] or regions > policy["maximum_regions"]:
        raise OwnedFault("resource_exhausted", "Actual complete measurement extent exceeds its source profile")
    if landmarks.ndim != 3 or landmarks.shape[0] != regions or landmarks.shape[2] != 3 or landmarks.shape[1] > policy["maximum_landmarks"]:
        raise OwnedFault("invalid_native_value", "Actual labeled landmark extent differs")
    # Actual source arrays remain retained by the caller. Admit numerical and
    # observation-list scratch before selecting or sorting their observations.
    budget.charge(work=height * width * regions,
        reserve=height * width * regions * 512 + mh * mw * regions * 512 + regions * landmarks.shape[1] * 2048)
    if not np.isfinite(pixels).all() or not np.isfinite(landmarks).all() or (pixels < -1).any() or (pixels > 1).any():
        raise OwnedFault("invalid_native_value", "Actual pixel/landmark value domain differs")
    radius = policy["erosion_radius"]
    result = []
    for region in range(regions):
        supported, core = [], []
        for my in range(mh):
            budget.charge(work=mw * ((2 * radius + 1) ** 2 + regions))
            for mx in range(mw):
                if not masks[region, my, mx]:
                    continue
                supported.append(my * mw + mx)
                if (radius <= mx < mw - radius and radius <= my < mh - radius
                    and masks[region, my-radius:my+radius+1, mx-radius:mx+radius+1].all()
                    and not any(masks[other, my, mx] for other in range(regions) if other != region)):
                    core.append(my * mw + mx)
        core_set = set(core)
        indices = []
        rgb = [[], [], []]
        chromaticity = [[], []]
        for y in range(height):
            budget.charge(work=width * 8)
            my = ((2*y+1) * mh) // (2*height)
            for x in range(width):
                mx = ((2*x+1) * mw) // (2*width)
                if my*mw+mx not in core_set or channels == 4 and (float(pixels[0, 3, y, x])+1)/2 < policy["opacity_threshold"]:
                    continue
                indices.append(y*width+x)
                values = [(float(pixels[0, channel, y, x])+1)/2 for channel in range(3)]
                for channel in range(3):
                    rgb[channel].append(values[channel])
                energy = sum(values)
                if energy >= policy["minimum_chromatic_sum"]:
                    chromaticity[0].append(values[0]/energy)
                    chromaticity[1].append(values[1]/energy)
        points = [((index % mw + .5)/mw, (index//mw + .5)/mh) for index in supported]
        budget.charge(work=len(points) * 32)
        count = len(points)
        centroid = [sum(point[axis] for point in points)/count for axis in range(2)] if count else None
        covariance = [[sum((p[i]-centroid[i])*(p[j]-centroid[j]) for p in points)/count for j in range(2)] for i in range(2)] if count else None
        boundary = 0.
        for index in supported:
            y, x = divmod(index, mw)
            for dx, dy, length in ((-1, 0, 1/mh), (1, 0, 1/mh), (0, -1, 1/mw), (0, 1, 1/mw)):
                if not 0 <= x+dx < mw or not 0 <= y+dy < mh or not masks[region, y+dy, x+dx]:
                    boundary += length
        def robust(values):
            # Each quantile below performs its own real order-statistic sort.
            budget.charge(work=max(1,len(values)) * max(1,len(values).bit_length()) * (len(policy["quantiles"])+2))
            median = quantile(values, .5)
            return {"count": len(values), "quantiles": [quantile(values, p) for p in policy["quantiles"]],
                    "median": median, "medianAbsoluteDeviation": quantile([abs(value-median) for value in values], .5) if values else None}
        actual_landmarks = []
        calibration = policy["landmark"]
        for index, (x, y, logit) in enumerate(landmarks[region].tolist()):
            budget.charge(work=1)
            probability = 1/(1+math.exp(-max(-700., min(700., (logit+calibration["offset"])/calibration["temperature"]))))
            inside = 0 <= x < 1 and 0 <= y < 1
            mask_supported = inside and bool(masks[region, math.floor(y*mh), math.floor(x*mw)])
            live = mask_supported and probability >= calibration["minimum_visibility"]
            actual_landmarks.append({"index": index, "position": [x, y], "visibilityProbability": probability, "maskSupported": mask_supported,
                "status": "observed-inferred" if live else "insufficient-evidence",
                "covariance": [[calibration["coordinate_sigma"][0]**2, 0.], [0., calibration["coordinate_sigma"][1]**2]],
                "units": "normalized-image", "frame": source})
        ratios = {}
        metric=(width/math.hypot(width,height),height/math.hypot(width,height))
        for declaration in policy.get("ratios", ()):
            budget.charge(work=32)
            ids = [*declaration["numerator"], *declaration["denominator"]]
            if max(ids) >= len(actual_landmarks) or any(actual_landmarks[index]["status"] != "observed-inferred" for index in ids):
                ratios[declaration["id"]] = {"status": "insufficient-evidence", "value": None}
                continue
            def distance(pair):
                left, right = (actual_landmarks[index]["position"] for index in pair)
                return math.hypot((left[0]-right[0])*metric[0], (left[1]-right[1])*metric[1])
            numerator, denominator = distance(declaration["numerator"]), distance(declaration["denominator"])
            if denominator < declaration["minimum_denominator"]:
                ratios[declaration["id"]] = {"status": "insufficient-evidence", "value": None}
                continue
            value = numerator/denominator
            # A conservative first-order perturbation bound under the actual
            # calibrated coordinate radius, plus declared perspective support.
            displacement = 2*math.hypot(*(calibration["coordinate_sigma"][axis]*metric[axis] for axis in (0,1)))
            if denominator <= displacement:
                ratios[declaration["id"]] = {"status": "insufficient-evidence", "value": None}
                continue
            lower = max(0., numerator-displacement)/(denominator+displacement)
            upper = (numerator+displacement)/(denominator-displacement)
            uncertainty = max(value-lower, upper-value)+declaration["perspective_uncertainty"]
            ratios[declaration["id"]] = {"status": "observed-inferred", "value": value, "uncertainty": uncertainty,
                "interval": [max(0., value-uncertainty), value+uncertainty], "units": "ratio", "frame": source, "landmarks": ids,
                "projection":{"metric":"source-pixel-diagonal","sourceExtent":[height,width]},
                "perspectiveResolved": declaration["perspective_uncertainty"] == 0}
        result.append({"region": region, "source": source, "support": {"sourcePixelIndices": indices, "maskIndices": supported, "coreMaskIndices": core,
            "maskShape": [mh, mw], "sourceExtent": [height, width], "mapping": "pixel-center-to-mask-cell; excludes competing subject support"},
            "color": {"space": "actual-decoded-code-values", "quantilePositions": policy["quantiles"], "channels": [robust(row) for row in rgb],
                "chromaticity": [robust(row) for row in chromaticity], "status": "observed-inferred" if len(indices) >= policy["minimum_pixels"] else "insufficient-evidence"},
            "shape": {"area": count/(mh*mw), "centroid": centroid, "covariance": covariance, "boundaryLength": boundary,
                "units": "normalized-image", "perspectiveResolved": False},
            "landmarks": actual_landmarks, "ratios": ratios, "calibration": policy["revision"], "canonicalWrite": False})
    return result


def measure(pixels, masks, landmarks, *, source, policy, budget, retention):
    """Keep the complete derived observations admitted for their actual life.

    The caller owns the source arrays and supplies the same-budget result
    owner. No returned graph outlives a released numerical reservation.
    """
    if retention is None or retention.budget is not budget:
        raise OwnedFault("invalid_budget", "Measurement output requires an actual matching retained owner")
    before=budget.reservations
    try:
        value=_measure(pixels,masks,landmarks,source=source,policy=policy,budget=budget)
        return retention.claim(value,credit=budget.reservations-before)
    except BaseException:
        budget.release(budget.reservations-before)
        raise


def measurement_summary(measurements):
    """An owned numerical conditioning view; the exact supports stay retained."""
    return [{key:row[key] for key in ("region","source","color","shape","landmarks","ratios","calibration")} for row in measurements]


def measurement_catalog(measurements, policy):
    """Only actual supported numerical observations can become graph quantities.

    A learned output chooses semantic associations to these values. It cannot
    invent a number, a unit, a source coordinate frame or its uncertainty.
    Image-frame quantities remain explicitly dependent on native correspondence
    when compared with independently owned canonical geometry.
    """
    floors=measurement_policy(policy)["uncertainty_floors"]
    result={}
    for row in measurements:
        prefix=f"region/{row['region']}/"
        def append(name,value,uncertainty,units,*,support,perspective=False):
            if value is None:
                return
            if not all(math.isfinite(x) for x in (value,uncertainty)) or uncertainty<=0:
                raise OwnedFault("invalid_native_value","Actual measured value/uncertainty is invalid")
            key=prefix+name
            result[key]={"measurement":key,"region":row["region"],"value":value,"uncertainty":uncertainty,"units":units,
                "frame":row["source"],"source":row["source"],"support":support,"calibration":row["calibration"],
                "perspectiveResolved":perspective,"status":"observed-inferred","canonicalWrite":False}
        if row["color"]["status"]=="observed-inferred":
            for name in ("channels","chromaticity"):
                for channel,values in enumerate(row["color"][name]):
                    floor=floors["code_value" if name=="channels" else "chromaticity"]
                    if values["count"]>=policy["minimum_pixels"]:
                        append(f"color/{name}/{channel}",values["median"],max(floor,values["medianAbsoluteDeviation"]),
                            "code-value" if name=="channels" else "code-chromaticity",support={"path":["color",name,channel]})
        shape=row["shape"]
        if row["support"]["maskIndices"]:
            append("shape/area",shape["area"],floors["area"],"image-area-fraction",support={"path":["shape","area"]})
            append("shape/boundary",shape["boundaryLength"],floors["boundary_length"],"normalized-image",support={"path":["shape","boundaryLength"]})
            for axis in (0,1):
                append(f"shape/centroid/{axis}",shape["centroid"][axis],floors["centroid"],"normalized-image",support={"path":["shape","centroid",axis]})
        for landmark in row["landmarks"]:
            if landmark["status"]=="observed-inferred":
                for axis in (0,1):
                    append(f"landmark/{landmark['index']}/{axis}",landmark["position"][axis],math.sqrt(landmark["covariance"][axis][axis]),
                        "normalized-image",support={"path":["landmarks",landmark["index"],"position",axis]})
        for identity,ratio in row["ratios"].items():
            if ratio["status"]=="observed-inferred":
                append("ratio/"+identity,ratio["value"],ratio["uncertainty"],"ratio",support={"path":["ratios",identity],"landmarks":ratio["landmarks"]},perspective=ratio["perspectiveResolved"])
    return result
