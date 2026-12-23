"""Independent full-resolution still-image comparisons for frozen visual trials.

Only actual registered, hash-checked original and edited bytes are decoded.
The editable domain comes from the independently frozen truth, never from the
candidate's claimed edit mask. No full pixel tensor is transported to the
separate file-owned evaluator: exact source-code comparisons run here, under
the independent reader's budget, and expose compact measured observations.
"""
from __future__ import annotations

from .contracts import OwnedFault, digest
from .conformance import reserved
from .conventional_observation import observe_outputs


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def selection_rows(width, height, runs):
    """Validate an explicit, sorted, disjoint half-open editable union.

    Independently authored transition pixels must already be included in this
    union. We never infer or expand it from the candidate's actual changes.
    """
    if not isinstance(runs, list) or not runs:
        fail("invalid_observation", "Independent selection requires nonempty explicit row runs")
    previous = (-1, 0)
    count = 0
    for run in runs:
        if (not isinstance(run, list) or len(run) != 3 or any(type(v) is not int for v in run)):
            fail("invalid_observation", "Each editable run must be [row, start, length]")
        y, x, length = run
        if not (0 <= y < height and 0 <= x < width and 0 < length <= width - x):
            fail("invalid_observation", "Independent editable run exceeds its exact source extent")
        if y < previous[0] or y == previous[0] and x < previous[1]:
            fail("invalid_observation", "Independent editable runs must be sorted and disjoint")
        previous = (y, x + length)
        count += length
    if not 0 < count < width * height:
        fail("invalid_observation", "An exact protected-edit trial needs both editable and protected pixels")
    return count


def proportional_enlargement_grid(source, target):
    """Freeze a review grid, not a resampled source artifact or learned metric."""
    if any(not isinstance(axis, (list, tuple)) or len(axis)!=2 or
           any(type(n) is not int or not 1<=n<=2**32-1 for n in axis) for axis in (source,target)):
        fail("invalid_observation","Exact oriented source and target extent are required")
    sw,sh=source
    tw,th=target
    if tw<=sw or th<=sh or sw*th!=sh*tw:
        fail("invalid_observation","The evaluation grid must be one exact proportional enlargement")
    return {"schema":"asterion.retained-raster-evaluation-grid/1","sourceExtent":list(source),"targetExtent":list(target),
            "rawProjection":"source-centre-nearest","candidateProjection":"identity-oriented-rgba16"}


def _raw_centre(index,source,target):
    # Integer source sample containing the corresponding target sample centre.
    return ((2*index+1)*source)//(2*target)


def compare_stills(before, after, policy, budget):
    """Compare real RGBA codes on the exact frozen oriented evaluation grid."""
    import numpy as np
    width, height = policy["extent"]
    extent = [width, height]
    result = {"extent": [after["width"], after["height"]],
              "originalExtent": [before["width"], before["height"]],
              "sampleFormat": "rgba16-expanded",
              "verdict": "unknown", "changedProtectedPixels": None,
              "changedEditablePixels": None, "protectedPixels": None,
              "editablePixels": None, "points": {}, "alphaEqual": None}
    grid=policy.get("comparisonGrid")
    if grid is not None:
        if grid!=proportional_enlargement_grid(result["originalExtent"],extent):
            fail("stale_receipt","The actual retained raw/target extents do not bind the frozen enlargement grid")
        result["comparisonGrid"]=grid
    elif result["originalExtent"] != extent:
        return {**result, "verdict": "false", "reason": "actual_canvas_extent_changed"}
    if result["extent"]!=extent:
        return {**result, "verdict": "false", "reason": "actual_canvas_extent_changed"}
    if any(row.get("sampleFormat") != "rgba16-expanded" or row.get("bitDepth") != 16
           or row.get("colorAuthority") is None for row in (before, after)):
        return {**result, "reason": "actual_exact_color_sample_authority_missing"}
    if before["colorAuthority"] != after["colorAuthority"]:
        return {**result, "verdict": "false", "reason": "actual_color_authority_changed"}
    arrays = [row["rgba"] for row in (before, after)]
    sw,sh=result["originalExtent"]
    if any(getattr(a, "dtype", None) is None or a.dtype.str != "<u2"
           or a.shape != shape or not a.flags.c_contiguous
           for a,shape in zip(arrays,((sh,sw,4),(height,width,4)),strict=True)):
        fail("invalid_observation", "Exact visual comparison requires actual contiguous unsigned RGBA16 samples")
    left, right = arrays
    runs = policy["editableRuns"]
    budget.charge(work=len(runs))
    editable = selection_rows(width, height, runs)
    protected_changed = editable_changed = alpha_changed = transparent_editable = transparent_edited = 0
    cursor = 0
    # Row-bounded scratch; no complete expanded mask or difference tensor.
    with reserved(budget, width * (40 if grid is not None else 16) + 4096):
        mask = np.zeros(width, dtype=np.bool_)
        xmap=None
        if grid is not None:
            budget.charge(work=width*16+1)
            xmap=np.fromiter((_raw_centre(x,sw,width) for x in range(width)),dtype=np.intp,count=width)
        for y in range(height):
            budget.charge(work=width * (24 if grid is not None else 16) + 1)
            raw_row=left[y] if xmap is None else left[_raw_centre(y,sh,height),xmap]
            mask.fill(False)
            while cursor < len(runs) and runs[cursor][0] == y:
                _, x, length = runs[cursor]
                mask[x:x + length] = True
                cursor += 1
            changed = np.any(raw_row != right[y], axis=1)
            editable_changed += int(np.count_nonzero(changed & mask))
            protected_changed += int(np.count_nonzero(changed & ~mask))
            hidden = mask & (raw_row[:, 3] == 0)
            transparent_editable += int(np.count_nonzero(hidden))
            transparent_edited += int(np.count_nonzero(changed & hidden))
            alpha_changed += int(np.count_nonzero(raw_row[:, 3] != right[y, :, 3]))
        for identity, point in policy["protectedPoints"].items():
            budget.charge(work=len(runs) + 1)
            x, y = point
            # A protected test point cannot fall inside the independent mask.
            if any(row == y and start <= x < start + length for row, start, length in runs):
                fail("invalid_observation", "Protected sample lies inside the independently editable domain", point=identity)
            sy,sx=(y,x) if xmap is None else (_raw_centre(y,sh,height),int(xmap[x]))
            a, b = [int(v) for v in left[sy, sx]], [int(v) for v in right[y, x]]
            result["points"][identity] = {"coordinate": point, "originalRGBA16": a,
                "editedRGBA16": b, "originalRGBA8": [v // 257 for v in a] if all(v % 257 == 0 for v in a) else None,
                "editedRGBA8": [v // 257 for v in b] if all(v % 257 == 0 for v in b) else None}
            if grid is not None:
                result["points"][identity]["rawCoordinate"]=[sx,sy]
    return {**result, "verdict": "true" if not protected_changed else "false",
        "protectedPixels": width * height - editable, "editablePixels": editable,
        "changedProtectedPixels": protected_changed, "changedEditablePixels": editable_changed,
        "transparentEditablePixels": transparent_editable, "changedTransparentEditablePixels": transparent_edited,
        "alphaEqual": alpha_changed == 0, "changedAlphaPixels": alpha_changed,
        "originalRGBA16Digest": before["rgbaSha256"], "editedRGBA16Digest": after["rgbaSha256"],
        "colorAuthority": before["colorAuthority"], "selectionDigest": digest(runs)}


def compare_reference_restoration(before, after, comparison, frozen, budget):
    """Adjudicate one localized restoration against withheld exact sample codes.

    This is a technical fidelity instrument for a frozen restoration objective,
    not an aesthetic score, whole-image recovery, or owner acceptance. Actual
    PNGs remain untouched. Only an independently admissible strict improvement
    can propose replacing the raw result.
    """
    required = {"referenceSha256", "referenceSamples", "minimumCodeImprovement"}
    if not isinstance(frozen, dict) or set(frozen) != required:
        fail("invalid_observation", "Reference restoration needs a frozen objective and exact withheld samples")
    reference = frozen["referenceSha256"]
    samples = frozen["referenceSamples"]
    minimum = frozen["minimumCodeImprovement"]
    if (not isinstance(reference, str) or len(reference) != 64
            or any(c not in "0123456789abcdef" for c in reference)
            or not isinstance(samples, list) or not samples or type(minimum) is not int
            or not 1 <= minimum <= len(samples) * 3 * 65535):
        fail("invalid_observation", "Invalid independently frozen reference or restoration margin")

    # The reference pin and sample values are held by the frozen evaluator,
    # never admitted into the candidate production request. The evaluator's
    # evidence enrollment must establish their relation to the source reference.
    answer = {"scope": "exact independently frozen restoration samples",
              "referenceSha256": reference, "samples": len(samples),
              "minimumCodeImprovement": minimum, "ownerAcceptance": "not-observed",
              "rawError": None, "candidateError": None, "improvement": None,
              "transparentEditablePixels": comparison.get("transparentEditablePixels", 0),
              "preservesTransparentSourceCodes": comparison.get("changedTransparentEditablePixels", 0) == 0,
              "selected": "raw", "reason": "exact_protected_or_alpha_sample_authority_not_preserved"}
    if comparison["verdict"] != "true" or comparison["alphaEqual"] is not True:
        return answer
    if not answer["preservesTransparentSourceCodes"]:
        return {**answer, "reason": "transparent_source_codes_changed"}
    # Fully transparent source pixels have no visible target sample. They
    # satisfy coverage only by exact retained RGBA, never by ignoring RGB.
    visible_editable = comparison["editablePixels"] - answer["transparentEditablePixels"]
    if not 0 <= visible_editable <= comparison["editablePixels"]:
        fail("invalid_observation", "Invalid transparent and visible restoration coverage")
    runs = comparison["runs"]
    left, right = before["rgba"], after["rgba"]
    grid=comparison.get("comparisonGrid")
    if grid is not None and grid!=proportional_enlargement_grid([left.shape[1],left.shape[0]],[right.shape[1],right.shape[0]]):
        fail("stale_receipt","The measured restoration grid does not match the actual reopened artifacts")
    before_error = after_error = cursor = 0
    previous = (-1, -1)
    reference_alpha_mismatch = False
    for sample in samples:
        budget.charge(work=12)
        if (not isinstance(sample, list) or len(sample) != 6
                or any(type(v) is not int for v in sample)):
            fail("invalid_observation", "Each withheld reference sample must be [row, column, red, green, blue, alpha]")
        y, x, r, g, b, a = sample
        if (not 0 <= y < right.shape[0] or not 0 <= x < right.shape[1]
                or not all(0 <= code <= 65535 for code in (r, g, b, a))
                or a == 0 or (y, x) <= previous):
            fail("invalid_observation", "Withheld reference samples must be sorted, unique, visible and in the common source extent")
        previous = (y, x)
        while cursor < len(runs):
            row, start, length = runs[cursor]
            if (row, start + length - 1) >= (y, x):
                break
            budget.charge(work=1)
            cursor += 1
        if cursor == len(runs) or not (row == y and start <= x < start + length):
            fail("invalid_observation", "Withheld reference sample must belong to the independently editable union")
        sy,sx=(y,x) if grid is None else (
            _raw_centre(y,left.shape[0],right.shape[0]),_raw_centre(x,left.shape[1],right.shape[1]))
        reference_alpha_mismatch |= int(left[sy, sx, 3]) != a
        for channel, target in enumerate((r, g, b)):
            before_error += abs(int(left[sy, sx, channel]) - target)
            after_error += abs(int(right[y, x, channel]) - target)
    if reference_alpha_mismatch:
        return {**answer, "reason": "withheld_reference_alpha_differs"}
    improvement = before_error - after_error
    complete = len(samples) == visible_editable
    eligible = complete and improvement >= minimum
    reason = ("incomplete_withheld_reference_coverage" if not complete else
              "strict_measured_fidelity_improvement" if eligible else "insufficient_measured_improvement")
    return {**answer, "rawError": before_error, "candidateError": after_error,
            "improvement": improvement, "selected": "candidate" if eligible else "raw", "reason": reason}


def _require_restoration_pair(outcome, policy, budget):
    """Match both later decoded artifacts to the actual producer-owned lineage.

    Frozen truth determines the technical objective; neither the pair handoff
    nor edited-file metadata supplies the reference or proves improvement.
    """
    step_id = policy.get("pairStep")
    if not isinstance(step_id, str) or not step_id:
        fail("invalid_observation", "Reference restoration needs its frozen native raw/candidate comparison step")
    steps = outcome.native_state.get("steps")
    step = steps.get(step_id) if isinstance(steps, dict) else None
    if not isinstance(step, dict) or not isinstance(step.get("observation"), dict):
        fail("invalid_observation", "Actual retained native comparison observation is missing")
    dispatch = step["observation"]
    pair = step.get("result")
    if (dispatch.get("operation") != "nativeRefinementComparison"
            or dispatch.get("nativeRequestMethod") != "nativeRefinementComparison"
            or dispatch.get("nativeOperation") != "prepareIndependentComparison"
            or dispatch.get("actualNativeDispatch") is not True
            or not isinstance(pair, dict) or pair.get("schema") != "asterion.retained-raster-refinement-comparison/1"
            or pair.get("profile") not in ("E01", "E02") or pair["profile"] != outcome.profile
            or pair.get("candidatePromoted") is not False or pair.get("canonicalPublication") is not False):
        fail("invalid_observation", "Reference restoration requires an actual separately recorded read-only native comparison")
    budget.charge(work=1)
    if dispatch.get("resultDigest") != digest(pair):
        fail("stale_receipt", "Retained raw/candidate comparison differs from its actual native dispatch")
    for role, identity in (("rawBaseline", policy["original"]), ("candidate", policy["edited"])):
        actual, expected = outcome.outputs[identity], pair.get(role)
        if (actual.media_type != "image/png" or not actual.resource or not isinstance(expected, dict)
                or (actual.namespace, actual.revision) != (dispatch.get("sourceNamespace"), dispatch.get("sourceRevision"))
                or any(expected.get(key) != getattr(actual, key) for key in ("namespace", "revision", "sha256", "resource"))):
            fail("stale_receipt", "Reference restoration artifact is not the actual retained comparison member", artifact=identity)
    raw, candidate = pair["rawBaseline"], pair["candidate"]
    selected = pair.get("selected")
    tie = raw["sha256"] == candidate["sha256"]
    if (not isinstance(selected, dict) or any(not isinstance(member.get("object"), str) or not member["object"]
            for member in (raw, candidate)) or raw["object"] == candidate["object"]
            or selected.get("object") != raw["object"] or selected.get("sha256") != raw["sha256"]
            or pair.get("comparisonState") != ("exact-encoded-tie" if tie else "requires-independent-measurement")):
        fail("stale_receipt", "Native comparison has an invalid immutable raw fallback")
    return {"step": step_id, "digest": dispatch["resultDigest"], "extent": pair.get("extent"),"grid":pair.get("comparisonGrid")}


def _reopen_withheld_reference(outcome,identity,reader,objective,extent,raw,budget):
    """Verify every enrolled sample against the independently held actual media."""
    reference=outcome.outputs.get(identity)
    if (not isinstance(objective,dict) or reference is None or not reference.resource or reference.namespace==raw.namespace
            or reference.media_type not in {"image/png","image/jpeg","image/webp"}
            or reference.sha256!=objective.get("referenceSha256")):
        fail("stale_receipt","Withheld restoration evidence needs separate original-resource authority and the exact frozen digest")
    width,height=extent
    samples=objective.get("referenceSamples")
    if not isinstance(samples,list) or not 1<=len(samples)<=width*height:
        fail("invalid_observation","Withheld reference must contain bounded frozen original sample locators")
    with observe_outputs(outcome,{identity:reader},budget) as observed:
        record=observed.records[identity]
        rows=record.get("decoded",{}).get("frames")
        if (record.get("namespace")!=reference.namespace or record.get("revision")!=reference.revision
                or record.get("sha256")!=reference.sha256 or not isinstance(rows,list) or len(rows)!=1):
            fail("stale_receipt","Independent reference reader used different authorized bytes")
        frame=rows[0]
        codes=frame.get("rgba")
        if (frame.get("sampleFormat")!="rgba16-expanded" or frame.get("bitDepth")!=16
                or frame.get("colorAuthority") is None or [frame.get("width"),frame.get("height")]!=extent
                or getattr(codes,"shape",None)!=(height,width,4)):
            fail("invalid_observation","Withheld still does not occupy the same exact oriented sample lattice")
        previous=(-1,-1)
        for sample in samples:
            budget.charge(work=12)
            if (not isinstance(sample,list) or len(sample)!=6 or any(type(value) is not int for value in sample)
                    or not (0<=sample[0]<height and 0<=sample[1]<width) or (sample[0],sample[1])<=previous):
                fail("invalid_observation","Withheld reference sample locators must be sorted, unique and on the actual original")
            y,x=sample[:2]
            previous=(y,x)
            if sample[2:]!=[int(channel) for channel in codes[y,x]]:
                fail("stale_receipt","Independently reopened original does not reproduce the frozen reference samples")
        return {"sha256":reference.sha256,"decodedRgbaSha256":frame["rgbaSha256"],
                "sampleFormat":"rgba16-expanded","extent":extent,"sampleCount":len(samples)},frame["colorAuthority"]


def observe_visual_edits(outcome, policies, truth, budget):
    """Derive compact actual evidence for exact, independently frozen edits."""
    if not isinstance(policies, dict) or not isinstance(truth, dict):
        fail("invalid_observation", "Visual policies and independently frozen truth must be records")
    records = {}
    for identity, policy in policies.items():
        budget.charge(work=1)
        policy_roles = {"original", "edited", "reader", "truthKey"}
        if (not isinstance(identity, str) or not identity or not isinstance(policy, dict)
                or set(policy) not in (policy_roles, policy_roles | {"pairStep"}, policy_roles | {"pairStep","reference"})):
            fail("invalid_observation", "A visual comparison requires exact registered original/output roles")
        original, edited = policy["original"], policy["edited"]
        if original == edited or not {original, edited} <= outcome.outputs.keys():
            fail("invalid_observation", "Visual comparison requires two distinct actual registered artifacts")
        frozen = truth.get(policy["truthKey"])
        required = {"extent", "editableRuns", "protectedPoints"}
        if not isinstance(frozen, dict) or not required <= set(frozen) <= required | {"regions", "restoration", "comparisonGrid"}:
            fail("invalid_observation", "Missing independently frozen exact editable domain")
        extent, points = frozen["extent"], frozen["protectedPoints"]
        if (not isinstance(extent, list) or len(extent) != 2 or any(type(n) is not int or n <= 0 for n in extent)
                or not isinstance(points, dict) or not points):
            fail("invalid_observation", "Exact image extent and protected point observations are mandatory")
        width, height = extent
        pair = None
        grid=frozen.get("comparisonGrid")
        if "comparisonGrid" in frozen and (not isinstance(grid,dict) or
                grid!=proportional_enlargement_grid(grid.get("sourceExtent"),extent) or
                "reference" not in policy or "restoration" not in frozen or "regions" in frozen):
            fail("invalid_observation","Enlargement requires a frozen target grid and separate original reference readback")
        if "restoration" in frozen:
            pair = _require_restoration_pair(outcome, policy, budget)
            if pair["extent"] != extent or pair["grid"] != grid:
                fail("stale_receipt", "Native comparison grid differs from the independently frozen restoration objective")
        elif "pairStep" in policy:
            fail("invalid_observation", "A retained restoration pair requires an independently frozen restoration objective")
        for name, point in points.items():
            if (not isinstance(name, str) or not name or not isinstance(point, list) or len(point) != 2
                    or any(type(n) is not int for n in point) or not (0 <= point[0] < width and 0 <= point[1] < height)):
                fail("invalid_observation", "Independent protected point exceeds its source extent")
        reader = policy["reader"]
        if (not isinstance(reader, dict) or reader.get("sampleFormat") != "rgba16-expanded"
                or reader.get("maximumFrames") != 1 or type(reader.get("maximumPixels")) is not int
                or reader["maximumPixels"] < width * height):
            fail("invalid_observation", "Exact visual comparison requires a frozen still-image common code reader")
        reference_readback=reference_color=None
        if "reference" in policy:
            reference=policy["reference"]
            if not isinstance(reference,str) or not reference or reference in (original,edited):
                fail("invalid_observation","The actual withheld reference may not be a raw/candidate comparison member")
            reference_readback,reference_color=_reopen_withheld_reference(outcome,reference,reader,
                frozen["restoration"],extent,outcome.outputs[original],budget)
        # Only the independently observed compact record survives this scope.
        # The complete originals remain in the authenticated retained store.
        with observe_outputs(outcome, {original: reader, edited: reader}, budget) as observed:
            source, target = observed.records[original], observed.records[edited]
            frames_a, frames_b = source["decoded"]["frames"], target["decoded"]["frames"]
            if len(frames_a) != 1 or len(frames_b) != 1:
                fail("incompatible_output", "Exact still-image correction cannot substitute a temporal result")
            if reference_readback is not None and frames_a[0].get("colorAuthority")!=reference_color:
                fail("invalid_observation","Withheld original and raw result do not share an exact decoded color authority")
            measured = compare_stills(frames_a[0], frames_b[0], frozen, budget)
            if "regions" in frozen and measured["extent"] == frozen["extent"] and measured["originalExtent"] == frozen["extent"]:
                measured["originalRegions"] = observe_regions(frames_a[0], frozen["regions"], budget)
                measured["editedRegions"] = observe_regions(frames_b[0], frozen["regions"], budget)
            if "restoration" in frozen:
                restoration = compare_reference_restoration(frames_a[0], frames_b[0],
                    {**measured, "runs": frozen["editableRuns"]}, frozen["restoration"], budget)
                selected = source if restoration["selected"] == "raw" else target
                measured["restoration"] = {**restoration, "selectedArtifact": selected["identity"],
                    "selectedSha256": selected["sha256"], "nativePairStep": pair["step"],
                    "nativePairResultDigest": pair["digest"],
                    **({"referenceReadback":reference_readback} if reference_readback is not None else {})}
            records[identity] = {"scope": "actual independent original/edit RGBA code comparison",
                "decoder": source["decoded"]["decoder"], "originalSha256": source["sha256"],
                "editedSha256": target["sha256"], "originalMediaType": source["mediaType"],
                "editedMediaType": target["mediaType"], "truthDigest": digest(frozen), **measured}
    return records


def _refinement_statement_digest(domain, body):
    """Match the native statement protocol for its integer/string-only fields."""
    from hashlib import sha256
    import json
    from unicodedata import normalize

    def canonical(value):
        if type(value) is str:
            return normalize("NFC", value)
        if value is None or type(value) in (bool, int):
            return value
        if type(value) is list:
            return [canonical(item) for item in value]
        if type(value) is dict:
            normalized = {normalize("NFC", key): canonical(item) for key, item in value.items()}
            if len(normalized) == len(value):
                return normalized
        fail("invalid_observation", "Noncanonical field in independent refinement authority")

    label = domain.encode("ascii")
    payload = json.dumps(canonical(body), ensure_ascii=False, sort_keys=True,
                         separators=(",", ":"), allow_nan=False).encode("utf-8")
    return sha256(b"ASTERION/request/v1\0" + len(label).to_bytes(8, "little") + label
                  + len(payload).to_bytes(8, "little") + payload).hexdigest()


def refinement_policy_statement(prepared, *, profile, frozen, reviewer_namespace, reviewer_key,
                                reviewer_epoch, valid_from, expires_at):
    """Prepare the exact producer-owner policy and its signing digest.

    The caller provides authorized signer capabilities separately. The actual
    immutable raw source comes from the existing native correction preparation,
    and the independent objective can be frozen before constructing a candidate.
    """
    raw = prepared["rawBaseline"]
    body = {"schema": "asterion.retained-raster-refinement-policy/1", "profile": profile,
            "rawBaseline": raw, "extent": frozen["extent"], "truthDigest": digest(frozen),
            "referenceSha256": frozen["restoration"]["referenceSha256"],
            "minimumCodeImprovement": frozen["restoration"]["minimumCodeImprovement"],
            "reviewerNamespace": reviewer_namespace, "reviewerKey": reviewer_key,
            "reviewerEpoch": reviewer_epoch, "validFrom": valid_from, "expiresAt": expires_at}
    raw_extent=[prepared.get("width"),prepared.get("height")]
    if "comparisonGrid" in frozen:
        grid=frozen["comparisonGrid"]
        if not isinstance(grid,dict) or grid!=proportional_enlargement_grid(raw_extent,body["extent"]):
            fail("invalid_observation","Enlargement policy must bind both independently frozen oriented grids")
        body["comparisonGrid"]=grid
    elif body["extent"]!=raw_extent:
        fail("invalid_observation","Same-canvas restoration requires the immutable raw canvas")
    if profile not in ("E01","E02") or raw.get("replacement")!="not-authorized":
        fail("invalid_observation", "Restoration policy must bind the native prepared immutable raw canvas")
    return {"body": body, "signingDigest": _refinement_statement_digest(
        "retained-raster-refinement-policy", body)}


def refinement_selection_request(outcome, policies, truth, identity, authorization, *, measured_at,
                                 sign_review, budget):
    """Independently measure the actual pair and prepare its native selection.

    The authorized review signer receives only its exact domain-bound
    measurement digest, never the producer's authority or a publication grant.
    Native selection rechecks both signatures and live artifact rights.
    """
    policy = authorization["body"]
    measured = observe_visual_edits(outcome, {identity: policies[identity]}, truth, budget)[identity]
    restoration = measured.get("restoration")
    if (not isinstance(restoration, dict) or policy["profile"] != outcome.profile
            or policy["truthDigest"] != measured["truthDigest"]
            or policy["rawBaseline"]["sha256"] != measured["originalSha256"]
            or policy["extent"] != measured["extent"]
            or policy.get("comparisonGrid") != measured.get("comparisonGrid")
            or policy["referenceSha256"] != restoration["referenceSha256"]
            or not isinstance(restoration.get("referenceReadback"),dict)
            or policy["minimumCodeImprovement"] != restoration["minimumCodeImprovement"]):
        fail("stale_receipt", "Independent restoration observation differs from the authorized frozen baseline/objective")
    step = outcome.native_state["steps"][restoration["nativePairStep"]]["result"]
    if step["rawBaseline"] != policy["rawBaseline"]:
        fail("stale_receipt", "The reviewer did not reopen the exact authorized retained raw raster")
    review = {"schema": "asterion.retained-raster-refinement-review/1",
              "policyDigest": _refinement_statement_digest("retained-raster-refinement-policy", policy),
              "pairDigest": _refinement_statement_digest("retained-raster-refinement-pair", step),
              "truthDigest": measured["truthDigest"], "referenceSha256": restoration["referenceSha256"],
              "reviewerEpoch": policy["reviewerEpoch"], "measuredAt": measured_at,
              "referenceReadback": restoration["referenceReadback"],
              "measurement": {
                  "exactColorAuthority": measured.get("colorAuthority") is not None,
                  "preservesProtected": measured["verdict"] == "true" and measured.get("changedProtectedPixels") == 0,
                  "preservesAlpha": measured.get("alphaEqual") is True,
                  "referenceAlphaMatches": restoration["rawError"] is not None and restoration["candidateError"] is not None,
                  "editablePixels": measured["editablePixels"], "protectedPixels": measured["protectedPixels"],
                  "changedEditablePixels": measured["changedEditablePixels"],
                  "transparentEditablePixels": restoration["transparentEditablePixels"],
                  "preservesTransparentSourceCodes": restoration["preservesTransparentSourceCodes"],
                  "referenceSamples": restoration["samples"], "rawError": restoration["rawError"],
                  "candidateError": restoration["candidateError"]}}
    if "comparisonGrid" in measured:
        review["comparisonGrid"]=measured["comparisonGrid"]
    proof = sign_review(_refinement_statement_digest("retained-raster-refinement-review", review))
    if not isinstance(proof, dict) or proof.get("publicKey") != policy["reviewerKey"]:
        fail("unavailable_authority", "Actual refinement reviewer does not own the policy's exact key")
    return {"method": "nativeResultCorrection", "operation": "selectIndependentRefinement",
            "namespace": step["rawBaseline"]["namespace"], "revision": step["rawBaseline"]["revision"],
            "object": step["rawBaseline"]["object"], "candidateObject": step["candidate"]["object"],
            "refinementPolicy": authorization, "refinementReview": {"body": review, "proof": proof}}


def refinement_set_selection_request(outcome, policies, truth, identities, authorization, *, measured_at,
                                     sign_review, budget):
    """Build the native best-valid request from independently reopened alternatives.

    Each candidate is measured against the same frozen objective and raw pin.
    The existing single-pair observer retains the original resource and admits
    at most one pair of decoded artifacts at a time.
    """
    if (not isinstance(identities, (list, tuple)) or not 2 <= len(identities) <= 6
            or any(not isinstance(value, str) or value not in policies for value in identities)
            or len(set(identities)) != len(identities)):
        fail("invalid_observation", "Select two to six distinct independently frozen alternative identities")
    candidates, seen = [], set()
    original = None
    for identity in identities:
        request = refinement_selection_request(outcome, policies, truth, identity, authorization,
                                               measured_at=measured_at, sign_review=sign_review, budget=budget)
        pin = tuple(request[key] for key in ("namespace", "revision", "object"))
        candidate = request["candidateObject"]
        if (original is not None and pin != original) or candidate in seen:
            fail("stale_receipt", "Alternative reviews must share exactly one immutable raw and distinct retained candidates")
        original = pin
        seen.add(candidate)
        candidates.append({"candidateObject": candidate, "refinementReview": request["refinementReview"]})
    namespace, revision, raw_object = original
    return {"method": "nativeResultCorrection", "operation": "selectIndependentRefinementSet",
            "namespace": namespace, "revision": revision, "object": raw_object,
            "refinementPolicy": authorization, "refinementCandidates": candidates}


def refinement_set_selection_step(outcome, policies, truth, identities, authorization, *, measured_at,
                                  sign_review, budget, identity, file):
    """Prepare a read-only native ranking step for the live retaining session.

    The caller executes the existing native experiment on the same live
    session holding the raw and candidate artifacts. This helper neither
    starts a producer nor transfers its independent frozen truth to it.
    """
    if any(not isinstance(value,str) or not value for value in (identity,file)):
        fail("invalid_observation","Retained refinement selection requires an exact experiment step and file role")
    request=refinement_set_selection_request(outcome,policies,truth,identities,authorization,
                                             measured_at=measured_at,sign_review=sign_review,budget=budget)
    return {"id":identity,"kind":"request","file":file,"request":{**request,"updateViewSelection":False}}


def observe_regions(frame, regions, budget):
    """Independently count exact/near palette incidence in registered regions.

    These are pixel witnesses, not a claim that visual quality or semantic
    correspondence is established by color alone. Region authority is sealed
    independently of the candidate. A missing mark must fail the criterion.
    """
    import numpy as np
    if not isinstance(regions, dict) or not regions:
        fail("invalid_observation", "Independent registered region truth is required")
    if frame.get("sampleFormat") != "rgba16-expanded" or frame.get("colorAuthority") is None:
        fail("unavailable_observation", "Region inspection needs actual exact decoded sample authority")
    width, height = frame["width"], frame["height"]
    image = frame["rgba"]
    if image.shape != (height, width, 4) or image.dtype.str != "<u2":
        fail("invalid_observation", "Independent region samples have an invalid actual extent")
    measured = {}
    for name, region in regions.items():
        budget.charge(work=1)
        if not isinstance(name, str) or not name or not isinstance(region, dict) or set(region) != {"runs", "rgba16", "tolerance", "minimumMatches"}:
            fail("invalid_observation", "Region witness needs exact independent runs and palette bounds")
        runs, palette, tolerance, minimum = (region[k] for k in ("runs", "rgba16", "tolerance", "minimumMatches"))
        if (not isinstance(palette, list) or len(palette) != 4 or any(type(v) is not int or not 0 <= v <= 65535 for v in palette)
                or type(tolerance) is not int or not 0 <= tolerance < 65535 or type(minimum) is not int or minimum <= 0):
            fail("invalid_observation", "Region palette and match threshold must be independently frozen")
        budget.charge(work=len(runs))
        total = selection_rows(width, height, runs)
        if minimum > total:
            fail("invalid_observation", "Region match requirement exceeds its actual registered sample count")
        matches = 0
        with reserved(budget, width * 64 + 4096):
            expected = np.asarray(palette, dtype=np.int32)
            for y, start, length in runs:
                budget.charge(work=length * 16)
                observed = image[y, start:start + length].astype(np.int32)
                matches += int(np.count_nonzero(np.all(np.abs(observed - expected) <= tolerance, axis=1)))
        measured[name] = {"samples": total, "matches": matches, "minimumMatches": minimum,
            "paletteCriterionMet": matches >= minimum, "regionDigest": digest(runs)}
    return measured


def observe_visual_images(outcome, policies, truth, budget):
    """Measure exact conventional still extent, opacity and independent regions."""
    if not isinstance(policies, dict) or not isinstance(truth, dict):
        fail("invalid_observation", "Independent image policies and truth must be named records")
    records = {}
    for name, policy in policies.items():
        budget.charge(work=1)
        if not isinstance(name, str) or not name or not isinstance(policy, dict) or set(policy) != {"artifact", "reader", "truthKey"}:
            fail("invalid_observation", "Independent image witness must select one actual registered output")
        identity, reader, frozen = policy["artifact"], policy["reader"], truth.get(policy["truthKey"])
        if (not isinstance(frozen, dict) or set(frozen) != {"extent", "regions"}
                or not isinstance(frozen["extent"], list) or len(frozen["extent"]) != 2
                or any(type(v) is not int or v <= 0 for v in frozen["extent"])
                or not isinstance(reader, dict) or reader.get("sampleFormat") != "rgba16-expanded" or reader.get("maximumFrames") != 1):
            fail("invalid_observation", "Independent still witness requires frozen extent and region authority")
        with observe_outputs(outcome, {identity: reader}, budget) as observed:
            record = observed.records[identity]
            frames = record["decoded"]["frames"]
            if len(frames) != 1:
                fail("incompatible_output", "Independent still witness cannot substitute an animation")
            frame = frames[0]
            extent = [frame["width"], frame["height"]]
            alpha = frame["rgba"][:, :, 3]
            # Counts are derived from actual decoded codes, never output metadata.
            import numpy as np
            opaque = transparent = 0
            with reserved(budget, frame["width"] * 8 + 4096):
                for row in alpha:
                    budget.charge(work=frame["width"] * 2)
                    opaque += int(np.count_nonzero(row == 65535))
                    transparent += int(np.count_nonzero(row == 0))
            regions = observe_regions(frame, frozen["regions"], budget) if extent == frozen["extent"] and frozen["regions"] else {}
            records[name] = {"scope": "actual independent conventional still observation", "extent": extent,
                "extentMatches": extent == frozen["extent"], "opaquePixels": opaque,
                "transparentPixels": transparent, "partialAlphaPixels": extent[0] * extent[1] - opaque - transparent,
                "rgba16Digest": frame["rgbaSha256"], "colorAuthority": frame["colorAuthority"],
                "sourceSha256": record["sha256"], "mediaType": record["mediaType"],
                "decoder": record["decoded"]["decoder"], "regions": regions, "truthDigest": digest(frozen)}
    return records


def _grid_observation(frame, grid, budget):
    """Independently pool actual final decoded pixels, not a generator latent.

    Each bin reports the mean premultiplied RGB and alpha in the common
    declared integer code domain. This is a bounded numerical witness, not
    a perceptual, semantic, identity or artistic quality score.
    """
    import numpy as np
    width, height = frame["width"], frame["height"]
    image = frame["rgba"]
    columns, rows = grid
    if (frame.get("sampleFormat") != "rgba16-expanded" or frame.get("colorAuthority") is None
            or image.dtype.str != "<u2" or image.shape != (height, width, 4)
            or not 1 <= columns <= min(64, width) or not 1 <= rows <= min(64, height)):
        fail("unavailable_observation", "Actual image grid needs exact common sample authority and nonempty bins")
    values = []
    # Exact integer sums. A bounded row is the only expanded workspace.
    with reserved(budget, width * 80 + rows * columns * 512 + 65536):
        for j in range(rows):
            top, bottom = j * height // rows, (j + 1) * height // rows
            for i in range(columns):
                left, right = i * width // columns, (i + 1) * width // columns
                sums = [0, 0, 0, 0]
                for y in range(top, bottom):
                    budget.charge(work=(right - left) * 16 + 1)
                    pixels = image[y, left:right].astype(np.uint64)
                    alpha = pixels[:, 3]
                    premultiplied = pixels[:, :3] * alpha[:, None]
                    for channel in range(3):
                        sums[channel] += int(np.sum(premultiplied[:, channel], dtype=np.uint64))
                    sums[3] += int(np.sum(alpha, dtype=np.uint64))
                count = (right - left) * (bottom - top)
                values.extend([sums[channel] / (count * 65535**2) for channel in range(3)])
                values.append(sums[3] / (count * 65535))
    return values


def _set_resource(outcome, name, reference, members, budget):
    # The retained object links an exact producer resource and digest, not
    # a path. It must match one independently collected artifact.
    if not isinstance(reference, dict) or not isinstance(reference.get("artifact"), str):
        fail("invalid_observation", "Retained visual record lacks its actual resource identity")
    budget.charge(work=len(members))
    matches = [identity for identity, value in members.items()
               if value.resource == reference["artifact"]]
    if len(matches) != 1:
        fail("incompatible_output", "Retained visual record does not resolve exactly one actual PNG", member=name)
    identity = matches[0]
    artifact = members[identity]
    if reference.get("sha256") != artifact.sha256:
        fail("stale_receipt", "Retained visual record refers to a different conventional digest", member=name)
    return identity


def observe_visual_sets(outcome, policies, truth, budget):
    """Observe every actual retained image in a study or composition search.

    All membership, selection and byte bindings are checked independently.
    Each image is decoded and released in turn; no portfolio-sized pixel
    tensor is assembled. Artistic adequacy still requires the separate
    signed blinded review of these exact retained artifacts.
    """
    import math
    from .native_experiments import exact_pointer, artifact_set_contains
    from .ownership import MemoryOwner
    if not isinstance(policies, dict) or not isinstance(truth, dict):
        fail("invalid_observation", "Visual set observations need frozen named policies")
    observed = {}
    with MemoryOwner(budget) as owner:
        for identity, policy in policies.items():
            budget.charge(work=1)
            if (not isinstance(identity, str) or not identity or not isinstance(policy, dict)
                    or set(policy) != {"kind", "prefix", "reader", "truthKey", "recordStep", "recordPointer"}
                    or policy["kind"] not in {"matched-study", "portfolio"}):
                fail("invalid_observation", "A visual set must have an exact retained record and independent policy")
            frozen = truth.get(policy["truthKey"])
            required = {"extent", "grid", "minimumDistance", "requestedCount", "maximumAttempts"}
            if not isinstance(frozen, dict) or set(frozen) != required:
                fail("invalid_observation", "Visual set needs independently frozen extent, count and measurement bounds")
            extent, grid = frozen["extent"], frozen["grid"]
            minimum, count, attempts = (frozen[k] for k in ("minimumDistance", "requestedCount", "maximumAttempts"))
            if (not isinstance(extent, list) or len(extent) != 2 or any(type(v) is not int or v <= 0 for v in extent)
                    or not isinstance(grid, list) or len(grid) != 2
                    or any(type(v) is not int or not 1 <= v <= min(64, dimension) for v, dimension in zip(grid, extent))
                    or type(minimum) not in (int, float) or not math.isfinite(minimum) or not 0 < minimum <= 1
                    or type(count) is not int or type(attempts) is not int or not 2 <= count <= attempts <= 8
                    or policy["kind"] == "matched-study" and (count != 2 or attempts != 2)):
                fail("invalid_observation", "Invalid independently allocated composition set")
            reader = policy["reader"]
            if (not isinstance(reader, dict) or reader.get("mediaTypes") != ["image/png"]
                    or reader.get("maximumFrames") != 1 or reader.get("sampleFormat") != "rgba16-expanded"
                    or type(reader.get("maximumPixels")) is not int or reader["maximumPixels"] < extent[0] * extent[1]):
                fail("invalid_observation", "A complete still set requires an exact bounded PNG reader")
            if not isinstance(policy["prefix"], str) or not policy["prefix"]:
                fail("invalid_observation", "Visual set needs its exact registered output prefix")
            members = {key: value for key, value in outcome.outputs.items()
                       if artifact_set_contains({"prefix": policy["prefix"]}, key)}
            if not members or len(members) > attempts:
                fail("incompatible_output", "Actual image set is absent or exceeds the frozen attempt extent")
            step = outcome.native_state["steps"].get(policy["recordStep"])
            if not isinstance(step, dict) or step["observation"].get("operation") != "nativeQuery":
                fail("invalid_observation", "Visual set must inspect a real retained native record")
            record = exact_pointer(step["result"], policy["recordPointer"])
            if not isinstance(record, dict):
                fail("invalid_observation", "Actual retained visual set record is absent")
            if policy["kind"] == "matched-study":
                construction = record.get("construction")
                if not isinstance(construction, dict):
                    fail("invalid_observation", "Matched study lacks both retained constructions")
                refs = [construction.get("baseline"), construction.get("candidate")]
                selected = [0, 1]
            else:
                rows = record.get("attempts")
                if not isinstance(rows, list) or not 1 <= len(rows) <= attempts:
                    fail("incompatible_output", "Portfolio has no actual bounded attempt record")
                refs = []
                selected = []
                for index, row in enumerate(rows):
                    if (not isinstance(row, dict) or row.get("attempt") != index
                            or type(row.get("screenedDistinct")) is not bool):
                        fail("stale_receipt", "Actual retained portfolio attempt order or selection is invalid")
                    if not isinstance(row.get("output"), dict):
                        fail("invalid_observation", "Actual portfolio attempt lacks its retained output record")
                    refs.append(row["output"])
                    if row["screenedDistinct"]:
                        selected.append(index)
                if (record.get("requestedCount") != count or record.get("attemptedCount") != len(refs)
                        or record.get("screenedCount") != len(selected)
                        or record.get("outputs") != [refs[i].get("object") for i in selected]):
                    fail("stale_receipt", "Actual portfolio selection does not reconcile to its attempt records")
            order = [_set_resource(outcome, str(index), ref, members, budget) for index, ref in enumerate(refs)]
            if len(set(order)) != len(order) or set(order) != set(members):
                fail("incompatible_output", "Retained visual set does not include each actual collected PNG exactly once")
            summaries, signatures = [], []
            with MemoryOwner(budget) as current:
                for key in order:
                    with observe_outputs(outcome, {key: reader}, budget) as decoded:
                        artifact = decoded.records[key]
                        frames = artifact["decoded"]["frames"]
                        if len(frames) != 1:
                            fail("incompatible_output", "A still portfolio member cannot substitute animation")
                        frame = frames[0]
                        actual_extent = [frame["width"], frame["height"]]
                        if actual_extent != extent:
                            fail("incompatible_output", "Actual complete visual set member has a different canvas")
                        signature = _grid_observation(frame, grid, budget)
                        signatures.append(signature)
                        summaries.append({"artifact": key, "resource": members[key].resource,
                            "sha256": artifact["sha256"], "decodedDigest": frame["rgbaSha256"],
                            "extent": actual_extent, "colorAuthority": frame["colorAuthority"],
                            "decoder": artifact["decoded"]["decoder"]})
                        current.claim([summaries, signatures])
                pairs = []
                # All selected pairs, not just the first or the most different.
                for k, left in enumerate(selected):
                    for right in selected[k + 1:]:
                        budget.charge(work=len(signatures[left]) + 1)
                        comparable = summaries[left]["colorAuthority"] == summaries[right]["colorAuthority"]
                        distance = math.sqrt(math.fsum((a - b)**2 for a, b in
                            zip(signatures[left], signatures[right])) / len(signatures[left])) if comparable else None
                        pairs.append({"left": left, "right": right, "comparable": comparable,
                            "decodedDistinct": summaries[left]["decodedDigest"] != summaries[right]["decodedDigest"],
                            "gridRms": distance, "criterionMet": comparable and distance >= minimum})
                enough = len(selected) >= count and len(pairs) == len(selected) * (len(selected) - 1) // 2
                observed[identity] = {"scope": "all actual retained conventional PNG members; independent premultiplied code grid only",
                    "members": summaries, "attemptedCount": len(order), "selectedIndices": selected,
                    "selectedCount": len(selected), "requestedCount": count, "completeMembership": True,
                    "allExtentsMatch": True, "grid": grid, "minimumDistance": minimum,
                    "pairs": pairs, "allSelectedPairsMeet": enough and all(
                        pair["criterionMet"] and pair["decodedDistinct"] for pair in pairs),
                    "truthDigest": digest(frozen), "independentArtisticReviewRequired": True}
                owner.claim(observed)
    return observed
