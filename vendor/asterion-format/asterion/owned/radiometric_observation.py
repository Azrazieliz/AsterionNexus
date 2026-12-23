"""Independent E02 observations from actual authenticated full-sensor tiles.

Do not infer physical correctness from a producer's completion flag, display
image, or residual score. Decode the original lossless radiometry resources
and measure their exact independently allocated sensor samples and coverage.
"""
from __future__ import annotations

import math

from .contracts import OwnedFault, digest
from .conventional_observation import observe_outputs
from .native_experiments import artifact_set_contains, exact_pointer
from .ownership import MemoryOwner


def fail(message, **details):
    raise OwnedFault("invalid_radiometric_observation", message, **details)


def extent2(value, *, origin=False):
    return (isinstance(value, list) and len(value) == 2
            and all(type(v) is int and v >= (0 if origin else 1) for v in value))


def covered_area(rectangles, extent, budget):
    """Sweep clipped sensor rectangles, counting union area, never a bitmap."""
    width, height = extent
    if not rectangles:
        return 0
    with MemoryOwner(budget) as owner:
        events = {}
        for i, (x, y, w, h) in enumerate(rectangles):
            budget.charge(work=1)
            if not (0 <= x < width and 0 <= y < height and w > 0 and h > 0):
                fail("Tile has no actual in-canvas sensor origin")
            right, bottom = min(x + w, width), min(y + h, height)
            events.setdefault(x, []).append((i, y, bottom, True))
            events.setdefault(right, []).append((i, y, bottom, False))
        active = {}
        owner.claim(events)
        previous, total = 0, 0
        for x in sorted(events):
            budget.charge(work=max(1, len(active) * max(1, len(active).bit_length())))
            with MemoryOwner(budget) as scratch:
                intervals = sorted(active.values())
                scratch.claim(intervals)
                end, coverage = 0, 0
                for lo, hi in intervals:
                    coverage += max(0, hi - max(lo, end))
                    end = max(end, hi)
                total += (x - previous) * coverage
            for i, y, bottom, added in events[x]:
                budget.charge(work=1)
                if added:
                    active[i] = (y, bottom)
                else:
                    del active[i]
            owner.claim([events, active])
            previous = x
        return total


def tensor_values(value, shape):
    if not isinstance(value, dict) or value.get("shape") != shape:
        fail("Actual retained sensor tensor has a different extent")
    vals = value.get("values")
    if not isinstance(vals, list) or len(vals) != math.prod(shape):
        fail("Actual retained sensor tensor has incomplete sample storage")
    return vals


def finite_nonnegative(value):
    return type(value) in (int, float) and math.isfinite(value) and value >= 0


def observe_radiometry(outcome, policies, truth, budget):
    if not isinstance(policies, dict) or not isinstance(truth, dict):
        fail("Radiometric observation requires independently named frozen policies")
    observed = {}
    with MemoryOwner(budget) as owner:
        for identity, policy in policies.items():
            budget.charge(work=1)
            if not isinstance(policy, dict) or set(policy) != {"prefix", "reader", "truthKey", "recordStep", "recordPointer"}:
                fail("Radiometry needs the exact actual construction and retained resource collection")
            frozen = truth.get(policy["truthKey"])
            if (not isinstance(frozen, dict) or set(frozen) != {"extent", "samples", "maximumTiles", "maximumTilePixels"}
                    or not extent2(frozen["extent"]) or not isinstance(frozen["samples"], dict)
                    or not frozen["samples"] or any(type(frozen[k]) is not int or frozen[k] <= 0
                    for k in ("maximumTiles", "maximumTilePixels"))):
                fail("Radiometry requires separately frozen complete extent and sensor points")
            extent = frozen["extent"]
            points = frozen["samples"]
            for name, point in points.items():
                if (not isinstance(name, str) or not name or not isinstance(point, list) or len(point) != 3
                        or any(type(v) is not int for v in point) or not 0 <= point[0] < extent[0]
                        or not 0 <= point[1] < extent[1] or not 0 <= point[2] < 3):
                    fail("An independent radiometric sample must address an actual sensor coordinate and channel")
            members = {key: value for key, value in outcome.outputs.items()
                       if artifact_set_contains(policy, key)}
            by_resource = {value.resource: key for key, value in members.items()}
            if len(by_resource) != len(members) or not members or len(members) > frozen["maximumTiles"]:
                fail("Actual radiometric membership is not uniquely bounded")
            step = outcome.native_state["steps"].get(policy["recordStep"])
            if not isinstance(step, dict) or step["observation"].get("operation") != "nativeQuery":
                fail("Actual radiometric construction must be observed through a native query")
            record = exact_pointer(step["result"], policy["recordPointer"])
            if not isinstance(record, dict) or record.get("fullExtent") != extent or not isinstance(record.get("tiles"), list):
                fail("Actual construction does not expose the requested complete sensor")
            rows = record["tiles"]
            if len(rows) != len(members):
                fail("Actual construction and collected radiometric membership differ")
            seen, origins, rectangles, summaries = set(), set(), [], []
            samples = {key: [] for key in points}
            with MemoryOwner(budget) as retained:
                for row in rows:
                    budget.charge(work=1)
                    if not isinstance(row, dict):
                        fail("Invalid actual tile descriptor")
                    key = by_resource.get(row.get("radiometry"))
                    if key is None or key in seen or members[key].sha256 != row.get("radiometrySha256"):
                        fail("A retained radiometry resource is missing, repeated or has a different digest")
                    seen.add(key)
                    with observe_outputs(outcome, {key: policy["reader"]}, budget) as decoded:
                        artifact = decoded.records[key]
                        tile = artifact["decoded"]["value"]
                        if (not isinstance(tile, dict) or tile.get("schema") != "asterion.radiometric-tile/1"
                                or tile.get("fullExtent") != extent or not extent2(tile.get("origin"), origin=True)
                                or not extent2(tile.get("extent")) or row.get("origin") != tile["origin"]
                                or row.get("extent") != tile["extent"]):
                            fail("Actual lossless sensor tile does not agree with its retained construction")
                        x, y = tile["origin"]
                        w, h = tile["extent"]
                        n = w * h
                        if x >= extent[0] or y >= extent[1] or (x, y) in origins or n > frozen["maximumTilePixels"]:
                            fail("Actual sensor tile exceeds its independently allocated geometry")
                        origins.add((x, y))
                        rectangles.append((x, y, w, h))
                        clock, transport = tile.get("clock"), tile.get("transport")
                        window = {"fullExtent": extent, "origin": [x, y]}
                        if (not isinstance(clock, dict) or clock.get("sensorWindow") != window
                                or row.get("sensorWindow") != window or not isinstance(transport, dict)):
                            fail("Actual sensor clock does not identify original-camera pixels")
                        cap = clock.get("samplesPerPixelLimit")
                        if type(cap) is not int or cap <= 0:
                            fail("Actual transport has no positive sample limit")
                        means = tensor_values(tile.get("radiance"), [1, 3, h, w])
                        variances = tensor_values(tile.get("varianceOfMean"), [1, 3, h, w])
                        counts = tensor_values(tile.get("sampleCounts"), [h, w])
                        if tile["varianceOfMean"].get("validWhereSampleCountAtLeast") != 2:
                            fail("Actual variance validity threshold is missing")
                        minimum, maximum = cap, 0
                        valid_variances = 0
                        for j, count in enumerate(counts):
                            budget.charge(work=7)
                            if type(count) is not int or not 2 <= count <= cap:
                                fail("Actual sensor count is outside its completed sample extent")
                            minimum, maximum = min(minimum, count), max(maximum, count)
                            for c in range(3):
                                i = c * n + j
                                if not finite_nonnegative(means[i]) or not finite_nonnegative(variances[i]):
                                    fail("Actual lossless radiometric moments are not finite nonnegative numbers")
                            valid_variances += count >= 2
                        for name, (px, py, c) in points.items():
                            budget.charge(work=1)
                            if x <= px < x + w and y <= py < y + h:
                                j = (py - y) * w + px - x
                                i = c * n + j
                                samples[name].append({"tile": key, "radiance": means[i],
                                    "varianceOfMean": variances[i] if counts[j] >= 2 else None,
                                    "sampleCount": counts[j]})
                        summaries.append({"artifact": key, "sha256": artifact["sha256"],
                            "origin": [x, y], "extent": [w, h], "minimumSamples": minimum,
                            "maximumSamples": maximum, "pixelsWithVariance": valid_variances,
                            "transportComplete": transport.get("complete") is True and transport.get("samplingComplete") is True,
                            "depthLimitedPaths": transport.get("depthLimitedPaths"),
                            "finiteDepthBiasPresent": transport.get("finiteDepthBiasPresent")})
                    retained.claim([seen, origins, rectangles, samples, summaries])
                area = covered_area(rectangles, extent, budget)
                values = {}
                for name, entries in samples.items():
                    if not entries:
                        fail("Independent sensor point is absent from the actual output", point=name)
                    # Preserve every overlap witness rather than silently choose
                    # the best matching estimate. Min/max permit a strict
                    # independently frozen interval across all actual samples.
                    values[name] = {"coordinate": points[name], "observations": entries,
                        "minimumRadiance": min(r["radiance"] for r in entries),
                        "maximumRadiance": max(r["radiance"] for r in entries)}
                observed[identity] = {"scope": "independent decoded original-camera lossless radiometry",
                    "extent": extent, "tileCount": len(rows), "members": summaries,
                    "coveredPixels": area, "completeCoverage": area == extent[0] * extent[1],
                    "allTransportComplete": all(r["transportComplete"] and r["depthLimitedPaths"] == 0
                        and r["finiteDepthBiasPresent"] is False for r in summaries),
                    "samples": values, "truthDigest": digest(frozen),
                    "independentPhysicalAcceptanceRequired": True}
                owner.claim(observed)
    return observed
