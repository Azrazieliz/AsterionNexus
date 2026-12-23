"""Later-phase acquisition of actual periodic native Motion from evidence.

This module estimates spectra and lag correlations on attributed region
tracks, aligns actual cycles with bounded DTW and a continuous clock fit, and
fits the selected file-owned harmonic or cyclic-cubic basis. Source samples,
visibility, uncertainty, numerical rank and competing readings are retained.
It neither obtains evidence nor confers empirical Motion acceptance.
"""
from __future__ import annotations

from bisect import bisect_left
from collections import Counter, defaultdict
from copy import deepcopy
from fractions import Fraction
import math

from .knowledge_providers import finite, fail, canonical, digest
from .owned.contracts import OwnedFault


def _capture_partition_keys(identity, source):
    """Only original evidence metadata, never a learned measurement row."""
    keys = {("root", identity)}
    provenance = source.get("provenance")
    provenance = provenance if isinstance(provenance, dict) else {}
    for value in (source.get("sha256"), source.get("source_hash"), provenance.get("originalSha256")):
        if isinstance(value, str) and value:
            keys.add(("original-byte-identity", value))
    for value in provenance.get("captureLineage", ()) or ():
        if isinstance(value, str) and value:
            keys.add(("capture-lineage", value))
    return keys


def grounded_motion_evidence(records, evidence, *, schema, context, budget):
    """Resolve proposed measurements against their actual pinned native source."""
    roots = {}
    for source in evidence:
        for name in ("id", "source_hash", "sha256", "revision"):
            if source.get(name):
                identity = str(source[name])
                if identity in roots and roots[identity] != source:
                    fail("ambiguous_motion_evidence", "One evidence identity addresses different actual sources", identity=identity)
                roots[identity] = source
    partitions, capture_partitions, identities, grounded, untouched = {}, {}, set(), [], []
    for record in records:
        budget.charge(work=1)
        identity, work, partition = record.get("id"), record.get("sourceWork"), record.get("partition")
        if not isinstance(identity, str) or not identity or identity in identities or not isinstance(work, str) or not work or partition not in ("fit", "selection", "test"):
            fail("unscoped_motion_evidence", "Every measured source needs actual identity, source work and fixed evidence partition")
        identities.add(identity)
        if partitions.setdefault(work, partition) != partition:
            fail("motion_source_leakage", "One source work cannot cross acquisition and independent evidence partitions", sourceWork=work)
        admitted_roots = record.get("evidence", ())
        if not admitted_roots or any(not isinstance(root, str) or root not in roots for root in admitted_roots):
            fail("unavailable_motion_evidence", "Motion acquisition cannot treat proposed values as authorized observations", observation=identity)
        provenance = record.get("measurementProvenance", {})
        consumed_roots = admitted_roots if partition == "test" else [provenance.get("sourceRoot")]
        for root in consumed_roots:
            if root not in admitted_roots:
                continue  # The exact observed-record gate below rejects it.
            for key in _capture_partition_keys(root, roots[root]):
                budget.charge(work=1)
                if capture_partitions.setdefault(key, partition) != partition:
                    fail("motion_source_leakage", "One original capture cannot cross independently observed Motion partitions",
                        evidence=root, identity=key[0])
        if partition == "test":
            if set(record) != {"id", "sourceWork", "partition", "evidence"}:
                fail("motion_source_leakage", "Untouched test works expose only actual fixed manifest identities during acquisition")
            untouched.append(deepcopy(record))
            continue
        if provenance.get("sourceRoot") not in admitted_roots or not provenance.get("nativeObject") or not provenance.get("extractorRevision"):
            fail("unscoped_motion_measurement", "Native Motion measurement requires its actual source Object and extraction revision")
        observed = roots[provenance["sourceRoot"]].get("nativeMeasurements", {}).get(provenance["nativeObject"])
        if observed is None and provenance.get("handle") is not None:
            if context is None:
                fail("unavailable_motion_measurement", "The source observation needs an actual admitted native query context")
            pin = provenance["handle"]
            handles = [handle for handle in context.handles if handle.namespace == pin.get("namespace") and handle.revision == pin.get("revision")
                and handle.object_id == provenance["nativeObject"] and pin.get("object") == handle.object_id]
            if len(handles) != 1:
                fail("unavailable_motion_measurement", "The source measurement has no unique actual pinned attached handle")
            answer = context.query(handles[0], {"operation": "get", "kind": "objects", "id": handles[0].object_id, "limit": 1})
            native_records = answer.get("records", ())
            if len(native_records) != 1 or native_records[0].get("id") != handles[0].object_id:
                fail("unavailable_motion_measurement", "The actual source query did not yield its pinned measurement Object")
            observed = native_records[0].get("payload")
        actual = {key: value for key, value in record.items() if key not in ("partition", "measurementProvenance")}
        if not isinstance(observed, dict) or observed.get("schema") != schema or observed.get("sourceWork") != work or \
                observed.get("extractorRevision") != provenance["extractorRevision"] or set(observed.get("sourceRoots", ())) != set(admitted_roots) or \
                canonical(observed.get("observation")) != canonical(actual):
            fail("unsupported_motion_measurement", "Proposed Motion values differ from their actual observed native Object", observation=identity)
        grounded.append(record)
    return grounded, untouched


def _positive(value, field, *, zero=False):
    value = finite(value)
    if value < 0 if zero else value <= 0:
        fail("invalid_motion_acquisition", "Motion acquisition needs its actual positive numerical policy", field=field)
    return value


def _integer(value, field, *, minimum=1):
    if type(value) is not int or value < minimum:
        fail("invalid_motion_acquisition", "Motion acquisition needs a bounded exact integer policy", field=field)
    return value


def _time(value):
    if isinstance(value, Fraction):
        result = value
    elif isinstance(value, dict):
        numerator, denominator = value.get("numerator"), value.get("denominator")
        if type(numerator) is not int or type(denominator) is not int or denominator <= 0:
            fail("invalid_motion_clock", "A native evidence clock requires exact numerator and positive denominator")
        result = Fraction(numerator, denominator)
    elif type(value) is int:
        result = Fraction(value)
    else:
        result = Fraction(finite(value))
    if not math.isfinite(float(result)):
        fail("invalid_motion_clock", "The declared source clock has no finite numerical projection")
    return result


def _clock(value):
    return {"numerator": value.numerator, "denominator": value.denominator}


def _vector(value, dimensions, field, *, positive=False):
    values = value if isinstance(value, list) else [value] * dimensions
    if len(values) != dimensions:
        fail("invalid_motion_observation", "Actual native region dimensions disagree", field=field)
    return [_positive(item, field) if positive else finite(item) for item in values]


def _normalize_tracks(tracks, policy, budget):
    if not isinstance(tracks, list) or not tracks:
        fail("unacquired_motion_tracks", "Motion acquisition requires actual attributed region tracks")
    maximum = _integer(policy["maximumObservations"], "maximumObservations")
    count = sum(len(track.get("observations", ())) for track in tracks)
    if count > maximum:
        fail("motion_observation_limit", "The actual evidence set exceeds its acquisition grant", required=count, maximum=maximum)
    identifiers = set()
    source_partitions = {}
    result = []
    domain = None
    for track in tracks:
        budget.charge(work=1)
        identity = track.get("id")
        if not isinstance(identity, str) or not identity or identity in identifiers:
            fail("invalid_motion_track", "Independent source region tracks need distinct actual identities")
        identifiers.add(identity)
        if not track.get("source") or not track.get("evidence") or not track.get("condition") or not track.get("sourceWork"):
            fail("unattributed_motion_track", "Each measured condition must retain its source work, provenance and evidence", track=identity)
        partition = track.get("partition")
        if partition not in ("fit", "selection", "test") or not isinstance(track["sourceWork"], str) or not isinstance(track["condition"], str):
            fail("unscoped_motion_evidence", "Actual source work identities and separated fit/selection/test partitions are required", track=identity)
        previous_partition = source_partitions.setdefault(track["sourceWork"], partition)
        if previous_partition != partition:
            fail("motion_source_leakage", "One source work cannot enter both acquisition and independent comparison partitions", sourceWork=track["sourceWork"])
        anchor = track.get("phaseAnchor")
        if anchor is not None and (not isinstance(anchor, dict) or not anchor.get("evidence") or "time" not in anchor):
            fail("unattributed_motion_phase", "An attributed phase anchor requires its actual source event and evidence", track=identity)
        if anchor is not None and ("phase" not in anchor or not 0 <= finite(anchor["phase"]) < 1):
            fail("unattributed_motion_phase", "An attributed phase event requires its actual declared phase on the native circle", track=identity)
        current_domain = (track.get("representation"), track.get("frame"), track.get("units"))
        if current_domain[0] not in ("native-2d", "native-3d", "appearance") or current_domain[1] is None or current_domain[2] is None:
            fail("unscoped_motion_track", "A measured track needs its actual native representation, frame and units", track=identity)
        if domain is None:
            domain = current_domain
        if canonical(current_domain) != canonical(domain):
            fail("incompatible_motion_tracks", "Independent source frames or units require an explicit native correspondence before fitting")
        raw = track.get("observations", ())
        dimensions = len(raw[0].get("value", ())) if raw else 0
        if dimensions <= 0:
            fail("unacquired_motion_track", "A measured native region has no actual field extent", track=identity)
        rows = []
        previous = None
        for index, row in enumerate(raw):
            budget.charge(work=dimensions)
            clock = _time(row["time"])
            if previous is not None and clock <= previous:
                fail("invalid_motion_clock", "Actual evidence clocks must be strictly increasing", track=identity, observation=index)
            previous = clock
            value = _vector(row["value"], dimensions, "value")
            sigma = _vector(row["sigma"], dimensions, "sigma", positive=True)
            visibility = row.get("visible", [row.get("status") == "observed"] * dimensions)
            if len(visibility) != dimensions or any(type(item) is not bool for item in visibility) or not row.get("evidence"):
                fail("invalid_motion_observation", "Measured visibility and attribution must cover each actual field coordinate")
            if row.get("status") != "observed":
                visibility = [False] * dimensions
            rows.append({"time": clock, "numericTime": float(clock), "value": value, "sigma": sigma,
                "visible": visibility, "index": index, "evidence": row["evidence"]})
        if len(rows) < policy["minimumTrackSamples"]:
            fail("underdetermined_motion", "A source track has insufficient actual observations", track=identity)
        if any(rows[index]["numericTime"] <= rows[index - 1]["numericTime"] for index in range(1, len(rows))):
            fail("unrepresentable_motion_clock", "Distinct source times collapse in the selected numerical projection", track=identity)
        result.append({"id": identity, "source": track["source"], "sourceWork": track["sourceWork"], "condition": track["condition"],
            "evidence": track["evidence"], "domain": current_domain, "partition": partition, "rows": rows, "times": [row["numericTime"] for row in rows],
            "dimensions": dimensions, "origin": _time((track.get("phaseAnchor") or {}).get("time", rows[0]["time"])),
            "phaseAnchor": track.get("phaseAnchor"), "ambiguities": deepcopy(track.get("ambiguities", [])),
            "maximumInterpolationGap": _positive(track["maximumInterpolationGap"], "maximumInterpolationGap"),
            "interpolationSigma": _vector(track["interpolationSigma"], dimensions, "interpolationSigma", positive=True)})
    if len({track["dimensions"] for track in result}) != 1:
        fail("incompatible_motion_tracks", "Source field extents require an actual correspondence before fitting")
    return result


def _interpolate(track, time, budget):
    """Use only bounded observed intervals; retain their exact source support."""
    budget.charge(work=track["dimensions"])
    index = bisect_left(track["times"], time)
    if index < len(track["times"]) and track["times"][index] == time:
        row = track["rows"][index]
        return {**row, "support": [{"observation": row["index"], "weight": 1.0}], "interpolated": False}
    if index == 0 or index == len(track["times"]):
        return None
    left, right = track["rows"][index - 1:index + 1]
    interval = right["numericTime"] - left["numericTime"]
    if interval > track["maximumInterpolationGap"]:
        return None
    weight = (time - left["numericTime"]) / interval
    return {"numericTime": time,
        "value": [(1 - weight) * a + weight * b for a, b in zip(left["value"], right["value"])],
        "sigma": [(1 - weight) * a + weight * b + extra for a, b, extra in zip(left["sigma"], right["sigma"], track["interpolationSigma"])],
        "visible": [a and b for a, b in zip(left["visible"], right["visible"])],
        "support": [{"observation": left["index"], "weight": 1 - weight}, {"observation": right["index"], "weight": weight}],
        "interpolated": True, "uncertaintyPolicy": "retained-interpolation-envelope-and-max-correlated-source-sigma"}


def _spectral_score(track, period, order, policy, budget):
    import numpy as np
    rows = track["rows"]
    width = 1 + 2 * order
    allocation = 8 * (16 * len(rows) * width + 16 * width * width)
    budget.charge(reserve=allocation, work=len(rows) * width * width * track["dimensions"])
    try:
        scores, supports = [], []
        for dimension in range(track["dimensions"]):
            observed = [row for row in rows if row["visible"][dimension]]
            if len(observed) < max(width, policy["minimumTrackSamples"]):
                continue
            times = np.asarray([row["numericTime"] for row in observed], dtype=np.float64)
            values = np.asarray([row["value"][dimension] for row in observed], dtype=np.float64)
            weights = np.asarray([1.0 / row["sigma"][dimension] for row in observed], dtype=np.float64)
            phase = math.tau * (times - float(track["origin"])) / period
            design = np.stack([np.ones_like(times), *[value for harmonic in range(1, order + 1)
                for value in (np.sin(harmonic * phase), np.cos(harmonic * phase))]], axis=1)
            solution, _, rank, singular = np.linalg.lstsq(design * weights[:, None], values * weights, rcond=policy["rankTolerance"])
            if rank != width or singular[-1] <= 0 or singular[0] / singular[-1] > policy["maximumConditionNumber"]:
                continue
            mean = float(np.sum(values * weights ** 2) / np.sum(weights ** 2))
            baseline = float(np.sum(((values - mean) * weights) ** 2))
            if baseline <= policy["minimumSpectralVariance"]:
                continue
            residual = float(np.sum(((design @ solution - values) * weights) ** 2))
            if not math.isfinite(residual):
                fail("numeric_motion_acquisition", "An actual spectral residual is nonfinite")
            scores.append(1.0 - residual / baseline)
            supports.append({"dimension": dimension, "observations": len(observed), "rank": int(rank),
                "conditionNumber": float(singular[0] / singular[-1]), "baseline": baseline, "residual": residual})
        return {"score": sum(scores) / len(scores) if scores else None, "support": supports}
    finally:
        budget.release(allocation)


def _lag_score(track, period, policy, budget):
    pairs = []
    for row in track["rows"]:
        right = _interpolate(track, row["numericTime"] + period, budget)
        if right is not None:
            pairs.append((row, right))
    scores, supports = [], []
    for dimension in range(track["dimensions"]):
        used = [(left, right) for left, right in pairs if left["visible"][dimension] and right["visible"][dimension]]
        if len(used) < policy["minimumLagPairs"]:
            continue
        weights = [1.0 / (left["sigma"][dimension] ** 2 + right["sigma"][dimension] ** 2) for left, right in used]
        total = math.fsum(weights)
        mean_left = math.fsum(weight * left["value"][dimension] for weight, (left, _) in zip(weights, used)) / total
        mean_right = math.fsum(weight * right["value"][dimension] for weight, (_, right) in zip(weights, used)) / total
        covariance = math.fsum(weight * (left["value"][dimension] - mean_left) * (right["value"][dimension] - mean_right) for weight, (left, right) in zip(weights, used))
        left_variance = math.fsum(weight * (left["value"][dimension] - mean_left) ** 2 for weight, (left, _) in zip(weights, used))
        right_variance = math.fsum(weight * (right["value"][dimension] - mean_right) ** 2 for weight, (_, right) in zip(weights, used))
        if min(left_variance, right_variance) <= policy["minimumSpectralVariance"]:
            continue
        correlation = covariance / math.sqrt(left_variance * right_variance)
        if not math.isfinite(correlation):
            fail("numeric_motion_acquisition", "An actual lag correlation is nonfinite")
        scores.append(correlation)
        supports.append({"dimension": dimension, "pairs": len(used), "correlation": correlation,
            "sourceIndices": [[left["index"], right["support"]] for left, right in used]})
    return {"score": sum(scores) / len(scores) if scores else None, "support": supports}


def infer_motion_periods(tracks, policy, *, budget):
    """Actual irregular-track spectral peaks and time-lag autocorrelation."""
    lower, upper = _time(policy["minimumPeriod"]), _time(policy["maximumPeriod"])
    if not 0 < lower <= upper:
        fail("invalid_motion_period_domain", "The actual period interval must be positive and ordered")
    count = _integer(policy["spectralBins"], "spectralBins", minimum=2)
    order = _integer(policy["spectralOrder"], "spectralOrder")
    maximum = _integer(policy["maximumCandidates"], "maximumCandidates")
    minimum_cycles = _positive(policy["minimumObservedCycles"], "minimumObservedCycles")
    weights = [_positive(policy[name], name, zero=True) for name in ("spectralWeight", "autocorrelationWeight")]
    if sum(weights) <= 0:
        fail("invalid_motion_period_domain", "Period inference must actually use a declared observed criterion")
    grid = []
    for index in range(count):
        frequency = 1 / upper + (1 / lower - 1 / upper) * Fraction(index, count - 1)
        period = 1 / frequency
        sources = []
        for track in tracks:
            if track["rows"][-1]["time"] - track["rows"][0]["time"] < period * Fraction(minimum_cycles):
                continue
            spectral = _spectral_score(track, float(period), order, policy, budget)
            lag = _lag_score(track, float(period), policy, budget)
            if spectral["score"] is None or lag["score"] is None:
                continue
            sources.append({"track": track["id"], "sourceWork": track["sourceWork"], "condition": track["condition"],
                "spectral": spectral, "autocorrelation": lag})
        by_work = defaultdict(list)
        for source in sources:
            by_work[source["sourceWork"]].append((weights[0] * source["spectral"]["score"] + weights[1] * source["autocorrelation"]["score"]) / sum(weights))
        score = math.fsum(math.fsum(values) / len(values) for values in by_work.values()) / len(by_work) if by_work else None
        grid.append({"period": _clock(period), "frequency": _clock(frequency), "score": score, "sources": sources})
    peaks = []
    for index, row in enumerate(grid):
        if row["score"] is None:
            continue
        neighbours = [grid[other]["score"] for other in (index - 1, index + 1) if 0 <= other < len(grid) and grid[other]["score"] is not None]
        if not neighbours or all(row["score"] >= score for score in neighbours):
            peaks.append(index)
    ordered = sorted(peaks, key=lambda index: (-grid[index]["score"], _time(grid[index]["period"]), index))
    selected = []
    separation = _positive(policy["minimumPeakSeparation"], "minimumPeakSeparation", zero=True)
    for index in ordered:
        period = float(_time(grid[index]["period"]))
        if all(abs(period / float(_time(grid[other]["period"])) - 1) > separation for other in selected):
            selected.append(index)
    admitted = selected[:maximum]
    return {"candidates": [grid[index] for index in admitted], "grid": grid,
        "peakIndices": selected, "omittedPeakIndices": selected[maximum:], "completePeakEnumeration": len(selected) <= maximum,
        "scope": "declared-finite-spectral-grid-and-actual-observed-lag-support", "minimumPeriod": _clock(lower), "maximumPeriod": _clock(upper)}


def _cycle(track, start, period, samples, budget):
    values = []
    for index in range(samples):
        time = start + period * index / (samples - 1)
        row = _interpolate(track, time, budget)
        if row is None:
            return None
        values.append({**row, "numericTime": time})
    return values


def bounded_cycle_alignment(reference, candidate, policy, *, budget):
    """Sakoe–Chiba window plus an explicit repeated-step slope bound."""
    import numpy as np
    rows, columns = len(reference), len(candidate)
    run = _integer(policy["maximumRepeatedSteps"], "maximumRepeatedSteps")
    states = 1 + 2 * run
    maximum_cells = _integer(policy["maximumCells"], "maximumCells")
    if min(rows, columns) < 2 or rows * columns * states > maximum_cells:
        fail("motion_alignment_limit", "The actual bounded DTW state space exceeds its declared grant")
    band = _positive(policy["maximumPhaseDeviation"], "maximumPhaseDeviation", zero=True)
    if band > 1:
        fail("invalid_motion_alignment", "The cycle's admitted phase deviation cannot exceed one complete cycle")
    allocation = rows * columns * states * 16 + rows * columns * 8 + 1024
    budget.charge(reserve=allocation)
    try:
        costs = np.full((rows, columns, states), np.inf, dtype=np.float64)
        previous = np.full((rows, columns, states), -1, dtype=np.int64)
        for i in range(rows):
            for j in range(columns):
                budget.charge(work=states + len(reference[i]["value"]))
                if abs(i / (rows - 1) - j / (columns - 1)) > band:
                    continue
                left, right = reference[i], candidate[j]
                terms = [(a - b) ** 2 / (sa ** 2 + sb ** 2) for a, b, sa, sb, va, vb in
                    zip(left["value"], right["value"], left["sigma"], right["sigma"], left["visible"], right["visible"]) if va and vb]
                if len(terms) < policy["minimumSharedDimensions"]:
                    continue
                local = math.fsum(terms) / len(terms)
                if i == 0 and j == 0:
                    costs[i, j, 0] = local
                    continue
                transitions = []
                if i and j:
                    state = int(np.argmin(costs[i - 1, j - 1]))
                    transitions.append((0, i - 1, j - 1, state))
                if j:
                    prior = [0, *range(run + 1, states)]
                    state = min(prior, key=lambda item: (float(costs[i, j - 1, item]), item))
                    transitions.append((1, i, j - 1, state))
                    transitions.extend((length, i, j - 1, length - 1) for length in range(2, run + 1))
                if i:
                    prior = [0, *range(1, run + 1)]
                    state = min(prior, key=lambda item: (float(costs[i - 1, j, item]), item))
                    transitions.append((run + 1, i - 1, j, state))
                    transitions.extend((run + length, i - 1, j, run + length - 1) for length in range(2, run + 1))
                for state, pi, pj, ps in transitions:
                    earlier = float(costs[pi, pj, ps])
                    if not math.isfinite(earlier):
                        continue
                    cost = earlier + local
                    if not math.isfinite(cost):
                        fail("numeric_motion_alignment", "Actual normalized DTW cost exceeded the numerical domain")
                    costs[i, j, state] = cost
                    previous[i, j, state] = (pi * columns + pj) * states + ps
        state = int(np.argmin(costs[-1, -1]))
        value = float(costs[-1, -1, state])
        if not math.isfinite(value):
            return {"state": "out-of-domain", "reason": "no-complete-path-within-actual-phase-slope-and-visibility-domain", "path": []}
        i, j = rows - 1, columns - 1
        path = []
        while True:
            budget.charge(work=1)
            path.append([i, j])
            if i == 0 and j == 0:
                break
            predecessor = int(previous[i, j, state])
            if predecessor < 0:
                fail("numeric_motion_alignment", "The actual DTW predecessor chain is incomplete")
            state = predecessor % states
            cell = predecessor // states
            i, j = divmod(cell, columns)
        path.reverse()
        return {"state": "bounded-native-cycle-alignment", "path": path, "cost": value,
            "meanCost": value / len(path), "maximumPhaseDeviation": band, "maximumRepeatedSteps": run,
            "sourceSupport": {"reference": [row["support"] for row in reference], "candidate": [row["support"] for row in candidate]}}
    finally:
        budget.release(allocation)


def _continuous_clock(rows, policy, budget):
    import numpy as np
    allocation = 8 * (32 * len(rows) + 128)
    budget.charge(reserve=allocation, work=len(rows) * 16)
    try:
        origin = rows[0]["time"]
        matrix = np.asarray([[1.0, row["time"] - origin] for row in rows], dtype=np.float64)
        target = np.asarray([row["unwrappedPhase"] for row in rows], dtype=np.float64)
        weights = np.asarray([row["weight"] for row in rows], dtype=np.float64)
        solution, _, rank, singular = np.linalg.lstsq(matrix * np.sqrt(weights)[:, None], target * np.sqrt(weights), rcond=policy["rankTolerance"])
        if rank != 2 or singular[-1] <= 0 or singular[0] / singular[-1] > policy["maximumConditionNumber"] or solution[1] <= 0:
            return {"state": "unidentified-continuous-clock", "rank": int(rank), "singularValues": singular.tolist()}
        residual = matrix @ solution - target
        return {"state": "native-continuous-clock-fit", "origin": origin, "phase": float(solution[0]), "frequency": float(solution[1]),
            "period": float(1.0 / solution[1]), "phaseResiduals": residual.tolist(), "weightedResidual": float(np.sum(weights * residual ** 2)),
            "singularValues": singular.tolist(), "scope": "actual-DTW-pairs-and-source-clock-projection"}
    finally:
        budget.release(allocation)


def _basis_row(phase, basis):
    phase %= 1.0
    if basis["kind"] == "harmonic":
        return [1.0, *[value for order in range(1, basis["order"] + 1)
            for value in (math.sin(math.tau * order * phase), math.cos(math.tau * order * phase))]]
    count = basis["controlCount"]
    point = phase * count
    segment, t = math.floor(point), point - math.floor(point)
    weights = [-0.5 * t + t*t - 0.5*t*t*t, 1 - 2.5*t*t + 1.5*t*t*t,
        0.5*t + 2*t*t - 1.5*t*t*t, -0.5*t*t + 0.5*t*t*t]
    result = [0.0] * count
    for offset, weight in zip((-1, 0, 1, 2), weights):
        result[(segment + offset) % count] += weight
    return result


def fit_aligned_motion_basis(rows, basis, policy, *, budget):
    """Weighted actual native coefficients; rank loss stays unidentified."""
    import numpy as np
    if basis.get("kind") == "harmonic":
        width = 1 + 2 * _integer(basis["order"], "harmonic.order")
    elif basis.get("kind") == "periodic-cubic":
        width = _integer(basis["controlCount"], "periodic-cubic.controlCount", minimum=4)
    else:
        fail("invalid_motion_basis", "The driver must select its actual native harmonic or periodic cubic basis")
    if not rows:
        return {"state": "unidentified-native-field", "reason": "no-complete-aligned-observations"}
    dimensions = len(rows[0]["value"])
    allocation = 8 * (24 * len(rows) * (width + dimensions + 1) + 24 * width * (width + dimensions + 1))
    budget.charge(reserve=allocation)
    try:
        design = np.asarray([_basis_row(row["phase"], basis) for row in rows], dtype=np.float64)
        coefficients = np.zeros((width, dimensions), dtype=np.float64)
        counts = Counter(row["sourceWork"] for row in rows)
        reports = []
        regularization = _positive(basis["regularization"], "basis.regularization", zero=True)
        if basis["kind"] == "harmonic":
            penalty = np.diag([0.0, *[float(order ** 2) for order in range(1, basis["order"] + 1) for _ in range(2)]]) * math.sqrt(regularization)
        else:
            penalty = np.zeros((width, width), dtype=np.float64)
            for index in range(width):
                penalty[index, index] = -2.0
                penalty[index, (index - 1) % width] = 1.0
                penalty[index, (index + 1) % width] = 1.0
            penalty *= math.sqrt(regularization)
        for dimension in range(dimensions):
            budget.charge(work=len(rows) * width * width)
            selected = [index for index, row in enumerate(rows) if row["visible"][dimension]]
            matrix = design[selected]
            values = np.asarray([rows[index]["value"][dimension] for index in selected], dtype=np.float64)
            weights = np.asarray([1.0 / (math.sqrt(counts[rows[index]["sourceWork"]]) * rows[index]["sigma"][dimension]) for index in selected], dtype=np.float64)
            weighted = matrix * weights[:, None]
            _, _, rank, singular = np.linalg.lstsq(weighted, values * weights, rcond=policy["rankTolerance"])
            if rank != width or not len(singular) or singular[-1] <= 0 or singular[0] / singular[-1] > policy["maximumConditionNumber"]:
                return {"state": "unidentified-native-field", "dimension": dimension, "rank": int(rank), "requiredRank": width,
                    "singularValues": singular.tolist(), "reason": "actual-evidence-does-not-identify-the-selected-native-basis"}
            solution, _, _, _ = np.linalg.lstsq(np.concatenate((weighted, penalty)), np.concatenate((values * weights, np.zeros(width))), rcond=policy["rankTolerance"])
            residual = matrix @ solution - values
            if not np.isfinite(solution).all() or not np.isfinite(residual).all():
                fail("numeric_motion_acquisition", "Actual field fitting produced nonfinite native coefficients")
            coefficients[:, dimension] = solution
            reports.append({"dimension": dimension, "observations": selected, "residuals": residual.tolist(),
                "weightedResidual": float(np.sum((residual * weights) ** 2)), "singularValues": singular.tolist(), "rank": int(rank)})
        native = {"basis": basis["kind"], "phase": 0.0}
        if basis["kind"] == "harmonic":
            native.update(offset=coefficients[0].tolist(), harmonics=[{"order": order,
                "sin": coefficients[2*order-1].tolist(), "cos": coefficients[2*order].tolist()} for order in range(1, basis["order"] + 1)])
        else:
            native["controls"] = coefficients.tolist()
        return {"state": "native-coefficients-fitted", "native": native, "coordinates": reports,
            "weightedResidual": math.fsum(report["weightedResidual"] for report in reports), "basis": deepcopy(basis),
            "sourceBalance": dict(counts), "evidence": [{"track": row["track"], "condition": row["condition"], "support": row["support"]} for row in rows],
            "heldoutAmplitudeMorphologyInteractionAndSeamAcceptance": "required"}
    finally:
        budget.release(allocation)


def _aligned_candidate(tracks, candidate, basis, policy, budget):
    exact_candidate_period = _time(candidate["period"])
    period = float(exact_candidate_period)
    def origin(track):
        return track["origin"] - (Fraction(track["phaseAnchor"]["phase"]) * exact_candidate_period if track["phaseAnchor"] is not None else 0)
    alignment = policy["alignment"]
    samples = _integer(alignment["phaseSamples"], "alignment.phaseSamples", minimum=3)
    reference_tracks = [track for track in tracks if track["id"] == alignment["referenceTrack"]]
    if len(reference_tracks) != 1:
        fail("unavailable_motion_phase_reference", "Phase alignment requires its actual source reference track")
    reference_track = reference_tracks[0]
    reference_start = float(origin(reference_track)) + _integer(alignment["referenceCycle"], "alignment.referenceCycle", minimum=0) * period
    reference = _cycle(reference_track, reference_start, period, samples, budget)
    if reference is None:
        return {"state": "unidentified-period-candidate", "reason": "reference-cycle-outside-actual-measured-support", "period": candidate["period"]}
    maximum_cycles = _integer(alignment["maximumCyclesPerTrack"], "alignment.maximumCyclesPerTrack")
    shift_steps = _integer(alignment["phaseOffsetSteps"], "alignment.phaseOffsetSteps")
    maximum_shift = _positive(alignment["maximumPhaseOffset"], "alignment.maximumPhaseOffset", zero=True)
    if maximum_shift >= 0.5:
        fail("invalid_motion_alignment", "A bounded phase offset must distinguish each admitted cyclic branch explicitly")
    shifts = [0.0] if maximum_shift == 0 else [-maximum_shift + 2*maximum_shift*index/shift_steps for index in range(shift_steps + 1)]
    fitted_rows, clocks, receipts, unresolved = [], [], [], []
    for track in tracks:
        rows = []
        first = math.ceil((track["rows"][0]["time"] - origin(track)) / exact_candidate_period)
        last = math.floor((track["rows"][-1]["time"] - origin(track)) / exact_candidate_period) - 1
        total_cycles = max(0, last - first + 1)
        if total_cycles > maximum_cycles:
            return {"state": "unresolved-period-candidate", "period": candidate["period"], "reason": "actual-cycle-count-exceeds-declared-alignment-work",
                "track": track["id"], "cycles": total_cycles, "maximumCyclesPerTrack": maximum_cycles}
        for cycle in range(first, last + 1):
            proposals = []
            for shift in shifts:
                measured = _cycle(track, float(origin(track)) + (cycle + shift)*period, period, samples, budget)
                if measured is None:
                    continue
                result = bounded_cycle_alignment(reference, measured, alignment, budget=budget)
                if result["state"] == "bounded-native-cycle-alignment":
                    proposals.append((result["meanCost"], abs(shift), shift, measured, result))
            if not proposals:
                unresolved.append({"track": track["id"], "cycle": cycle, "reason": "no-admitted-actual-cycle-alignment"})
                continue
            proposals.sort(key=lambda row: row[:3])
            cost, _, shift, measured, result = proposals[0]
            competitors = [row for row in proposals[1:] if row[0] <= cost + alignment["ambiguityCost"]]
            receipts.append({"track": track["id"], "cycle": cycle, "offset": shift, "alignment": result,
                "phaseAlternatives": [{"offset": row[2], "cost": row[0], "path": row[4]["path"]} for row in competitors]})
            if competitors:
                unresolved.append({"track": track["id"], "cycle": cycle, "reason": "retained-confounded-phase-alternatives"})
                # A deterministic ordering makes the receipt reproducible,
                # but does not identify a physical phase. Only independently
                # distinguishable cycles may estimate the common model.
                continue
            by_sample = defaultdict(list)
            for i, j in result["path"]:
                by_sample[j].append(i / (samples - 1))
            for j, phases in sorted(by_sample.items()):
                observed = measured[j]
                phase = math.fsum(phases) / len(phases)
                row = {**observed, "track": track["id"], "sourceWork": track["sourceWork"], "condition": track["condition"],
                    "phase": phase, "unwrappedPhase": cycle + phase, "time": observed["numericTime"],
                    "weight": 1.0 / math.fsum(sigma*sigma for sigma in observed["sigma"])}
                rows.append(row)
        if len(rows) < policy["minimumTrackSamples"]:
            unresolved.append({"track": track["id"], "reason": "insufficient-complete-aligned-cycles"})
            continue
        clock = _continuous_clock(rows, policy, budget)
        in_scope=clock["state"]=="native-continuous-clock-fit" and alignment["minimumClockScale"]<=clock["period"]/period<=alignment["maximumClockScale"]
        clocks.append({"track":track["id"],"sourceWork":track["sourceWork"],"withinOwnedClockScale":in_scope,**clock})
        if not in_scope:
            unresolved.append({"track": track["id"], "reason": "continuous-clock-outside-owned-alignment-scope"})
            continue
        fitted_rows.extend(rows)
    complete_clocks = [clock for clock in clocks if clock["withinOwnedClockScale"]]
    if not complete_clocks:
        return {"state": "unidentified-period-candidate", "period": candidate["period"], "alignments": receipts, "clocks": clocks, "unresolved": unresolved}
    by_work = defaultdict(list)
    for clock in complete_clocks:
        by_work[clock["sourceWork"]].append(clock["frequency"])
    frequency = math.fsum(math.fsum(values)/len(values) for values in by_work.values()) / len(by_work)
    fitted_period = 1.0 / frequency
    denominator = _integer(policy["maximumPeriodDenominator"], "maximumPeriodDenominator")
    exact_period = Fraction(fitted_period).limit_denominator(denominator)
    quantization = abs(float(exact_period) - fitted_period)
    if quantization > policy["maximumPeriodQuantizationError"] or not _time(policy["minimumPeriod"]) <= exact_period <= _time(policy["maximumPeriod"]):
        unresolved.append({"reason": "continuous-period-has-no-admitted-exact-native-clock", "estimate": fitted_period, "rational": _clock(exact_period), "error": quantization})
    fitted = fit_aligned_motion_basis(fitted_rows, basis, policy, budget=budget)
    native = fitted.get("native")
    if native is not None:
        native["period"] = [exact_period.numerator, exact_period.denominator]
    identifier = digest({"period": candidate["period"], "source": [track["source"] for track in tracks], "basis": basis})
    return {"id": identifier, "state": "acquired-native-motion-candidate" if native is not None and not unresolved else "unresolved-native-motion-candidate",
        "native": native, "periodCandidate": candidate, "continuousPeriod": fitted_period, "nativePeriod": _clock(exact_period), "periodQuantizationError": quantization,
        "fit": fitted, "alignments": receipts, "clocks": clocks, "unresolved": unresolved,
        "phaseGauge": {"track": reference_track["id"], "source": reference_track["source"], "cycle": alignment["referenceCycle"],
            "origin": _clock(origin(reference_track)), "nativePhase": 0.0, "attributedAnchor": reference_track["phaseAnchor"]}}


def _compare_native_period_candidates(candidates, selection, basis, policy, budget):
    """Compare real predictions on the same independent original support.

    Fit residuals from different DTW paths/cycle counts are not a common
    score. Selection anchors are applied as measured; no alignment or
    coefficient is fitted on a selection work.
    """
    margin=policy.get("minimumIndependentWinnerMargin")
    if margin is None:
        return {"state":"unresolved-independent-period-comparison","reason":"signed-independent-score-margin-not-enrolled"}
    margin=_positive(margin,"minimumIndependentWinnerMargin",zero=True)
    max_work=policy.get("maximumIndependentSourceNormalizedRmse")
    if max_work is not None:
        max_work=_positive(max_work,"maximumIndependentSourceNormalizedRmse",zero=True)
    if not selection or any(track["phaseAnchor"] is None for track in selection):
        return {"state":"unresolved-independent-period-comparison","reason":"actual-independent-selection-phase-anchors-missing"}
    if not candidates:
        return {"state":"unresolved-independent-period-comparison","reason":"no-actual-native-period-candidates"}
    comparisons=sum(len(track["rows"])*track["dimensions"] for track in selection)
    allocation=2048*(1+len(candidates)*len(selection))+128*(1+comparisons)
    budget.charge(reserve=allocation,work=1)
    try:
        supports=[]
        for track in selection:
            anchor=track["phaseAnchor"]
            rows=[row for row in track["rows"] if any(row["visible"])]
            budget.charge(work=len(track["rows"]))
            if len(rows)<policy["minimumTrackSamples"]:
                return {"state":"unresolved-independent-period-comparison","reason":"missing-observed-comparison-support","track":track["id"]}
            supports.append((track,_time(anchor["time"]),Fraction(anchor["phase"]),rows))
        scores=[]
        for candidate in candidates:
            period=_time(candidate["nativePeriod"])
            native=candidate["native"]
            if basis["kind"]=="harmonic":
                vectors=[native["offset"]]
                for k,harmonic in enumerate(native["harmonics"],1):
                    if harmonic["order"]!=k:
                        fail("invalid_motion_basis","Independent comparison needs the actual ordered retained harmonics")
                    vectors.extend([harmonic["sin"],harmonic["cos"]])
            else:
                vectors=native["controls"]
            per_work=defaultdict(list)
            count=0
            for track,anchor_time,anchor_phase,rows in supports:
                for row in rows:
                    phase=float((anchor_phase+(row["time"]-anchor_time)/period)%1)
                    weights=_basis_row(phase,basis)
                    if len(weights)!=len(vectors) or any(len(vector)!=track["dimensions"] for vector in vectors):
                        fail("invalid_motion_basis","The comparison track and actual candidate coefficients use different native domains")
                    for channel,visible in enumerate(row["visible"]):
                        if not visible:
                            continue
                        budget.charge(work=8*len(weights))
                        prediction=math.fsum(value*vector[channel] for value,vector in zip(weights,vectors))
                        normalized=(prediction-row["value"][channel])/row["sigma"][channel]
                        error=normalized**2
                        if not math.isfinite(error):
                            fail("invalid_motion_comparison","Finite independent normalized candidate residual required")
                        per_work[track["sourceWork"]].append(error)
                        count+=1
            each={work:math.fsum(values)/len(values) for work,values in per_work.items()}
            worst=math.sqrt(max(each.values()))
            scores.append({"candidate":candidate["id"],"normalizedRmse":math.sqrt(math.fsum(each.values())/len(each)),
                "maximumSourceNormalizedRmse":worst,"passedIndependentSourceBounds":max_work is None or worst<=max_work,
                "sourceWorkCount":len(each),"observedScalars":count,"sourceMeanSquaredResiduals":each})
        scores.sort(key=lambda row:(row["normalizedRmse"],row["candidate"]))
        supported=[row for row in scores if row["passedIndependentSourceBounds"]]
        separation=supported[1]["normalizedRmse"]-supported[0]["normalizedRmse"] if len(supported)>1 else None
        winner=supported[0]["candidate"] if supported and (separation is None or separation>margin) else None
        return {"state":"independently-compared-period-candidates" if winner else "unresolved-independent-period-comparison",
            "method":"common original source-clock samples; actual phase anchors; source-work-balanced normalized error",
            "selectedCandidate":winner,"minimumIndependentWinnerMargin":margin,"winnerMargin":separation,
            "maximumIndependentSourceNormalizedRmse":max_work,"scores":scores}
    finally:
        budget.release(allocation)


def acquire_motion_driver(tracks, basis, policy, *, evidence, context, budget):
    """Return actual operative coefficients only for an unambiguous fit policy."""
    tracks, untouched = grounded_motion_evidence(tracks, evidence, schema="asterion.motion-track/1", context=context, budget=budget)
    _integer(policy["minimumTrackSamples"], "minimumTrackSamples", minimum=3)
    _integer(policy["minimumLagPairs"], "minimumLagPairs", minimum=3)
    _positive(policy["rankTolerance"], "rankTolerance")
    _positive(policy["maximumConditionNumber"], "maximumConditionNumber")
    if policy["rankTolerance"] >= 1 or policy["maximumConditionNumber"] <= 1:
        fail("invalid_motion_acquisition", "Actual rank and condition policies must distinguish identifiable numerical systems")
    for key in ("minimumSpectralVariance", "maximumPeriodQuantizationError", "minimumWinnerMargin"):
        _positive(policy[key], key, zero=True)
    alignment = policy["alignment"]
    _positive(alignment["ambiguityCost"], "alignment.ambiguityCost", zero=True)
    _integer(alignment["minimumSharedDimensions"], "alignment.minimumSharedDimensions")
    _positive(alignment["minimumClockScale"], "alignment.minimumClockScale")
    if finite(alignment["maximumClockScale"]) < alignment["minimumClockScale"]:
        fail("invalid_motion_alignment", "Actual continuous scale intervals must be ordered")
    # Native result trees and numerical scratch coexist. This admission is
    # deliberately based on the actual source counts and declared retained
    # search extent; no observation is silently dropped to fit a smaller run.
    observations = sum(len(track.get("observations", ())) for track in tracks)
    dimensions = max((len(row.get("value", ())) for track in tracks for row in track.get("observations", ())), default=0)
    scalar_extent = observations * max(1, dimensions)
    bins = _integer(policy["spectralBins"], "spectralBins", minimum=2)
    candidates_bound = _integer(policy["maximumCandidates"], "maximumCandidates")
    cycles_bound = _integer(alignment["maximumCyclesPerTrack"], "alignment.maximumCyclesPerTrack")
    sample_bound = _integer(alignment["phaseSamples"], "alignment.phaseSamples", minimum=3)
    offset_bound = _integer(alignment["phaseOffsetSteps"], "alignment.phaseOffsetSteps") + 1
    from .owned.ownership import inventory
    source_storage = sum(inventory((tracks, basis, policy)).values())
    retained = source_storage * 4 + 2048 * (scalar_extent * (bins + 1) + len(tracks) * candidates_bound * cycles_bound * sample_bound * (dimensions + offset_bound + 8))
    budget.charge(reserve=retained, work=observations)
    try:
        normalized = _normalize_tracks(tracks, policy, budget)
        fitting = [track for track in normalized if track["partition"] == "fit"]
        if not fitting:
            fail("unacquired_motion_tracks", "No attributed source work belongs to the actual fitting partition")
        period_search = infer_motion_periods(fitting, policy, budget=budget)
        candidates = [_aligned_candidate(fitting, candidate, basis, policy, budget) for candidate in period_search["candidates"]]
        viable = [candidate for candidate in candidates if candidate["state"] == "acquired-native-motion-candidate"]
        unresolved = [{"track": track["id"], "alternatives": track["ambiguities"]} for track in normalized if track["ambiguities"]]
        selected = None
        comparison = None
        if viable and len(viable) == len(candidates) and period_search["completePeakEnumeration"] and not unresolved:
            if len(viable)==1 and not any(key in policy for key in ("minimumIndependentWinnerMargin","maximumIndependentSourceNormalizedRmse")):
                selected=viable[0]
            else:
                comparison=_compare_native_period_candidates(viable,
                    [track for track in normalized if track["partition"]=="selection"],basis,policy,budget)
                winner=comparison.get("selectedCandidate")
                selected=next((candidate for candidate in viable if candidate["id"]==winner),None)
        result = {"state": "native-motion-acquired-pending-independent-acceptance" if selected else "unresolved-native-motion-acquisition",
            "native": deepcopy(selected["native"]) if selected else None, "selectedCandidate": selected["id"] if selected else None,
            "periodSearch": period_search, "candidates": candidates, "independentPeriodComparison":comparison,
            "confoundedSourceReadings": unresolved,
            "source": [{"id": track["id"], "source": track["source"], "sourceWork": track["sourceWork"], "condition": track["condition"],
                "evidence": track["evidence"], "domain": track["domain"], "partition": track["partition"]} for track in normalized],
            "untouchedTestWorks": untouched, "policy": deepcopy(policy), "basis": deepcopy(basis), "empiricalAcceptance": "required"}
        budget.charge(output=len(canonical(result)))
        return result
    finally:
        budget.release(retained)


def _physical_equation_rows(observation, model, *, budget):
    if (observation.get("kind") != "observed" or not observation.get("source") or not observation.get("evidence")
            or not isinstance(observation.get("condition"), str) or not observation["condition"]
            or not isinstance(observation.get("sourceWork"), str) or not observation["sourceWork"]):
        fail("unattributed_motion_physical_evidence", "A physical equation needs its attributable independent observed source")
    if observation.get("frame") != model["frame"] or observation.get("equationUnits") != model["equationUnits"]:
        fail("incompatible_motion_physical_units", "Physical residuals must share the actual owned equation frame and units")
    dimensions = len(model["equationUnits"])
    values = _vector(observation["right"], dimensions, "physical.right")
    sigma = _vector(observation["sigma"], dimensions, "physical.sigma", positive=True)
    for equation in range(dimensions):
        row = []
        for parameter in model["parameters"]:
            coefficient = 0.0
            for term in parameter["terms"]:
                budget.charge(work=1)
                if term["equation"] != equation:
                    continue
                signal_kind = term["signal"]
                signals = observation.get("signals", {})
                signal = signals.get(signal_kind) if isinstance(signals, dict) else None
                if signal_kind not in ("acceleration", "velocity", "deformation", "load") or not isinstance(signal, dict):
                    fail("unobserved_motion_physical_signal", "Physical equations cannot substitute an unmeasured acceleration or force")
                if signal.get("units") != term["signalUnits"]:
                    fail("incompatible_motion_physical_signal", "Each actual equation incidence preserves its native signal units")
                component = _integer(term["component"], "physical.component", minimum=0)
                if component >= len(signal.get("value", ())) or not signal.get("evidence"):
                    fail("unobserved_motion_physical_signal", "Physical equations cannot substitute an unmeasured acceleration or force")
                coefficient += finite(term["factor"]) * finite(signal["value"][component])
            row.append(finite(coefficient))
        yield equation, row, values[equation], sigma[equation]


def observe_heldout_motion_physics(fitted, fitting, selection, policy, *, budget):
    """Rebuild actual independent observed forces without re-running the fit.

    Caller first resolves immutable source Objects and capture partitions.
    This checks held-out force equations, not a held-out generated animation.
    """
    fit_works = {row["sourceWork"] for row in fitting if row.get("kind") == "observed"}
    fit_roots = {root for row in fitting if row.get("kind") == "observed" for root in row["evidence"]}
    observed = [row for row in selection if row.get("kind") == "observed"]
    select_works = {row["sourceWork"] for row in observed}
    select_roots = {root for row in observed for root in row["evidence"]}
    minimum = _integer(policy.get("minimumSelectionWorks", 1), "physical.minimumSelectionWorks")
    if len(select_works) < minimum:
        return {"state": "unresolved", "reason": "insufficient-independent-observed-force-works",
                "actualWorks": sorted(select_works), "requiredWorks": minimum}
    if fit_works & select_works or fit_roots & select_roots:
        fail("motion_source_leakage", "An original source work or root cannot validate its own physical fit")
    maximum = _positive(policy.get("maximumPhysicalSelectionResidualSigma", policy.get("maximumSelectionRms")),
                        "physical.maximumSelectionResidualSigma")
    model = fitted["model"]
    coefficients = [finite(fitted["parameters"][row["id"]]["value"]) for row in model["parameters"]]
    records, failed = [], 0
    reserved = 0
    try:
        for observation in observed:
            for equation, row, target, sigma in _physical_equation_rows(observation, model, budget=budget):
                work = len(row) * 2 + 1
                budget.charge(work=work, reserve=768 + 32 * len(row))
                reserved += 768 + 32 * len(row)
                predicted = finite(sum(term * coefficient for term, coefficient in zip(row, coefficients)))
                residual = finite(abs(predicted-target)/sigma)
                failed += residual > maximum
                records.append({"observation": observation.get("id"), "sourceWork": observation["sourceWork"],
                                "condition": observation["condition"], "equation": equation, "predicted": predicted,
                                "observed": target, "sigma": sigma, "errorSigma": residual})
        out = {"state": "verified-heldout-force-equations" if not failed else "violating",
               "records": records, "sourceWorks": sorted(select_works), "maximumResidualSigma": maximum,
               "failedEquationCount": failed, "actualMotionAcceptance": "required"}
        budget.charge(output=len(canonical(out)))
        return out
    finally:
        budget.release(reserved)


def fit_motion_physical_parameters(observations, model, policy, *, budget):
    """Constrained actual acceleration/deformation residual identification.

    Each owned parameter declares its actual linear incidences in measured
    acceleration, velocity, deformation or applied load. Rank-deficient mass/
    force/geometry combinations retain a nullspace and cannot acquire a unique
    physical interpretation. Simulated evidence is distinguished from observed
    independent conditions rather than counted as an observed source.
    """
    import numpy as np
    from .knowledge_style_acquisition import robust_regression
    parameters = model["parameters"]
    if not parameters or len({parameter["id"] for parameter in parameters}) != len(parameters):
        fail("invalid_motion_physical_model", "Physical identification requires actual distinct parameter roles")
    for parameter in parameters:
        if not isinstance(parameter["id"], str) or not parameter["id"] or not parameter.get("units") or not parameter.get("terms") or len(parameter["bounds"]) != 2 or \
                not finite(parameter["bounds"][0]) <= finite(parameter["initial"]) <= finite(parameter["bounds"][1]):
            fail("invalid_motion_physical_model", "An owned physical parameter needs an actual role, units, incidences and admitted initial envelope")
    if any(row.get("kind") not in ("observed","simulated") for row in observations):
        fail("unattributed_motion_physical_evidence", "Separate an observed source from an authored simulation")
    observed = [row for row in observations if row["kind"] == "observed"]
    conditions = {row["condition"] for row in observed}
    if len(conditions) < _integer(model["minimumIndependentObservedConditions"], "minimumIndependentObservedConditions"):
        return {"state": "unidentified-physical-parameters", "reason": "insufficient-independent-observed-conditions", "conditions": sorted(conditions)}
    design, target, deviations, work_ids, support = [], [], [], [], []
    dimensions = len(model["equationUnits"])
    if not dimensions or model.get("frame") is None:
        fail("invalid_motion_physical_model", "Physical fitting requires its actual force equation extent and frame")
    for parameter in parameters:
        for term in parameter["terms"]:
            if _integer(term["equation"], "physical.equation", minimum=0) >= dimensions or not term.get("signalUnits"):
                fail("invalid_motion_physical_model", "An actual parameter incidence addresses an absent equation or unit scope")
    row_storage = len(observed) * dimensions * (768 + 80 * len(parameters))
    budget.charge(reserve=row_storage, work=len(observed))
    try:
        # Simulations cannot supply a missing observed identification direction.
        for observation in observed:
            for equation, row, right, sigma in _physical_equation_rows(observation, model, budget=budget):
                design.append(row)
                target.append([right])
                deviations.append(sigma)
                work_ids.append((observation["kind"], observation["sourceWork"], observation["condition"]))
                support.append({"source": observation["source"], "kind": observation["kind"], "condition": observation["condition"],
                    "equation": equation, "evidence": observation["evidence"]})
        if not design:
            return {"state": "unidentified-physical-parameters", "reason": "no-actual-equation-observations"}
        allocation = 8 * (16 * len(design) * len(parameters) + 16 * len(parameters) ** 2)
        budget.charge(reserve=allocation, work=len(design)*len(parameters)**2)
        try:
            free = [index for index, parameter in enumerate(parameters) if parameter["bounds"][0] != parameter["bounds"][1]]
            weighted = np.asarray(design, dtype=np.float64)[:, free] / np.asarray(deviations, dtype=np.float64)[:, None]
            if not np.isfinite(weighted).all():
                fail("numeric_motion_acquisition", "Actual physical uncertainty weights exceed the numerical domain")
            if free:
                _, singular, right = np.linalg.svd(weighted, full_matrices=len(design) < len(free))
            else:
                singular, right = np.asarray([], dtype=np.float64), np.zeros((0, 0), dtype=np.float64)
            threshold = (float(singular[0]) if len(singular) else 0.0) * policy["rankTolerance"]
            rank = int(np.count_nonzero(singular > threshold))
            if free and (rank < len(free) or singular[-1] <= 0 or singular[0] / singular[-1] > policy["maximumConditionNumber"]):
                nullspace = [[float(direction[free.index(index)]) if index in free else 0.0 for index in range(len(parameters))] for direction in right[rank:]]
                return {"state": "unidentified-physical-parameters", "rank": rank, "requiredRank": len(free), "singularValues": singular.tolist(),
                    "nullspace": nullspace, "freeParameterIndices": free, "parameters": [{"id": parameter["id"], "units": parameter["units"], "bounds": parameter["bounds"]} for parameter in parameters],
                    "support": support, "reason": "actual-forcing-depth-mass-or-response-is-confounded"}
        finally:
            budget.release(allocation)
        coefficients, fit = robust_regression(design, target, deviations, work_ids,
            [[parameter["bounds"] for parameter in parameters]], [[parameter["initial"] for parameter in parameters]], policy, budget=budget)
        values = coefficients[0]
        return {"state": "native-physical-parameters-fitted", "parameters": {parameter["id"]: {"value": value, "units": parameter["units"],
            "bounds": parameter["bounds"], "terms": deepcopy(parameter["terms"])} for parameter, value in zip(parameters, values)},
            "model": deepcopy(model), "fit": fit, "support": support, "observedConditions": sorted(conditions),
            "simulatedEvidenceIsObservedEvidence": False, "heldoutPhysicalInteractionsAndMorphology": "required"}
    finally:
        budget.release(row_storage)
