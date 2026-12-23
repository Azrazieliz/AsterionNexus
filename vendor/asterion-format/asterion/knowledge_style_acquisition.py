"""Source-work-separated acquisition of actual native Style parameters.

This is later-phase acquisition code. It reads attributed, aligned numerical
measurements, never pictures or prose as a substitute for operative rules.
Its bounded fits emit the actual matrices, curves, palettes and small decision
trees executed by knowledge_style. Artistic acceptance remains independent.
"""
from __future__ import annotations

from collections import Counter
from copy import deepcopy
import math

from .knowledge_providers import finite, fail, keyed, canonical, digest


def _positive(value, field, *, zero=False):
    value = finite(value)
    if value < 0 if zero else value <= 0:
        fail("invalid_style_acquisition_policy", "Style acquisition requires actual positive numerical policy", field=field)
    return value


def _solver_policy(policy):
    for field in ("maximumIterations", "maximumActiveSetIterations"):
        if type(policy[field]) is not int or policy[field] <= 0:
            fail("invalid_style_acquisition_policy", "A numerical iteration grant must be an actual positive integer", field=field)
    for field in ("maximumConditionNumber", "rankTolerance", "coefficientTolerance", "kktTolerance", "huberThreshold", "lossTolerance"):
        _positive(policy[field], field)
    if policy["rankTolerance"] >= 1 or policy["maximumConditionNumber"] <= 1:
        fail("invalid_style_acquisition_policy", "The declared source numerical rank and condition policies are invalid")


def _bounded_least_squares(design, target, lower, upper, initial, policy, budget):
    """Deterministic BVLS active set with explicit free-system/KKT checks."""
    import numpy as np
    rows, columns = design.shape
    x = np.minimum(upper, np.maximum(lower, initial.copy()))
    fixed = lower == upper
    status = np.where(fixed | (x <= lower), -1, np.where(x >= upper, 1, 0))
    trace = []
    for iteration in range(policy["maximumActiveSetIterations"]):
        budget.charge(work=rows * columns * max(1, columns))
        free = np.flatnonzero(status == 0)
        bound = np.flatnonzero(status != 0)
        candidate = x.copy()
        singular = np.asarray([], dtype=np.float64)
        if len(free):
            matrix = design[:, free]
            right = target - design[:, bound] @ x[bound]
            solution, _, rank, singular = np.linalg.lstsq(matrix, right, rcond=policy["rankTolerance"])
            if rank != len(free) or not np.isfinite(solution).all() or singular[-1] <= 0 or singular[0] / singular[-1] > policy["maximumConditionNumber"]:
                fail("underdetermined_style_fit", "Actual aligned works do not identify the free native rule parameters", freeParameters=free.tolist())
            candidate[free] = solution
        direction = candidate - x
        alpha, hit = 1.0, None
        for index in free:
            if candidate[index] < lower[index]:
                fraction, side = float((lower[index] - x[index]) / direction[index]), -1
            elif candidate[index] > upper[index]:
                fraction, side = float((upper[index] - x[index]) / direction[index]), 1
            else:
                continue
            if fraction < alpha or fraction == alpha and (hit is None or index < hit[0]):
                alpha, hit = fraction, (int(index), side)
        if hit is not None:
            if not 0 <= alpha <= 1:
                fail("numeric_style_fit", "Native constrained regression left its feasible active-set segment")
            x += alpha * direction
            index, side = hit
            x[index] = lower[index] if side == -1 else upper[index]
            status[index] = side
            trace.append({"iteration": iteration, "activated": index, "bound": side})
            continue
        x = candidate
        residual = design @ x - target
        gradient = design.T @ residual
        if not np.isfinite(x).all() or not np.isfinite(gradient).all():
            fail("numeric_style_fit", "Native fit produced nonfinite parameters or stationarity residuals")
        violations = []
        for index in range(columns):
            if fixed[index]:
                continue
            value = -gradient[index] if status[index] == -1 else gradient[index] if status[index] == 1 else abs(gradient[index])
            if value > policy["kktTolerance"]:
                violations.append((float(value), index))
        if not violations:
            return x, {"iterations": iteration + 1, "active": status.tolist(), "gradient": gradient.tolist(),
                "freeSingularValues": singular.tolist(), "trace": trace}
        _, index = min(violations, key=lambda value: (-value[0], value[1]))
        if status[index] == 0:
            fail("unresolved_style_fit", "The actual free solution did not satisfy its declared stationarity tolerance", parameter=index)
        status[index] = 0
        trace.append({"iteration": iteration, "released": index})
    fail("unresolved_style_fit", "The bounded native coefficient solve needs more work; it has not acquired a rule", trace=trace)


def robust_regression(design, target, sigmas, work_ids, bounds, initial, policy, *, budget):
    """Source-balanced Huber IRLS over bounded, identifiable actual parameters."""
    import numpy as np
    _solver_policy(policy)
    rows, columns = len(design), len(design[0]) if design else 0
    outputs = len(target[0]) if target else 0
    if not rows or not columns or not outputs or len(target) != rows or len(sigmas) != rows or len(work_ids) != rows:
        fail("invalid_style_measurements", "Native robust regression requires complete paired observations")
    if any(len(row) != columns for row in design) or any(len(row) != outputs for row in target):
        fail("invalid_style_measurements", "Native regression observation dimensions disagree")
    if len(bounds) != outputs or len(initial) != outputs or any(len(row) != columns for row in initial) or any(len(row) != columns for row in bounds):
        fail("invalid_style_fit_bounds", "Every acquired coefficient requires its actual initial value and interval")
    if any(len(interval) != 2 or finite(interval[0]) > finite(interval[1]) for row in bounds for interval in row):
        fail("invalid_style_fit_bounds", "Native parameter intervals must be finite and ordered")
    for row in [*design, *target, *initial]:
        for value in row:
            finite(value)
    for value in sigmas:
        _positive(value, "observation.sigma")
    # Charge all matrix/QR/active-set/IRLS scratch simultaneously before NumPy
    # constructs it. The caller retains the original native observations.
    allocation = 8 * (24 * rows * (columns + outputs + 1) + 32 * columns * (columns + outputs + 1))
    budget.charge(reserve=allocation, work=rows * (columns + outputs))
    try:
        x, y = np.asarray(design, dtype=np.float64), np.asarray(target, dtype=np.float64)
        sigma = np.asarray(sigmas, dtype=np.float64)
        beta = np.asarray(initial, dtype=np.float64).T
        lower = np.asarray([[interval[0] for interval in row] for row in bounds], dtype=np.float64).T
        upper = np.asarray([[interval[1] for interval in row] for row in bounds], dtype=np.float64).T
        if (beta < lower).any() or (beta > upper).any():
            fail("invalid_style_fit_initial", "The actual source initial parameters must lie in their declared envelopes")
        counts = Counter(work_ids)
        source_weights = np.asarray([1.0 / counts[work] for work in work_ids], dtype=np.float64)
        threshold = policy["huberThreshold"]
        def loss(residual):
            distance = np.sqrt(np.sum((residual / sigma[:, None]) ** 2, axis=1))
            terms = np.where(distance <= threshold, 0.5 * distance ** 2, threshold * (distance - 0.5 * threshold))
            value = float(np.sum(source_weights * terms))
            if not math.isfinite(value):
                fail("numeric_style_fit", "Actual normalized source residuals exceed the fitting domain")
            return value, distance
        previous, distances = loss(x @ beta - y)
        history, active_records = [], []
        for iteration in range(policy["maximumIterations"]):
            budget.charge(work=rows * columns * outputs)
            robust = np.ones_like(distances)
            outside = distances > threshold
            robust[outside] = threshold / distances[outside]
            weights = np.sqrt(source_weights * robust) / sigma
            design_weighted = x * weights[:, None]
            target_weighted = y * weights[:, None]
            proposed = beta.copy()
            active_records = []
            for output in range(outputs):
                proposed[:, output], active = _bounded_least_squares(design_weighted, target_weighted[:, output],
                    lower[:, output], upper[:, output], beta[:, output], policy, budget)
                active_records.append(active)
            residual = x @ proposed - y
            value, distances = loss(residual)
            change = float(np.max(np.abs(proposed - beta)))
            improvement = previous - value
            if improvement < -policy["lossTolerance"] * max(1.0, previous):
                fail("numeric_style_fit", "The actual robust-fit objective increased outside its declared numerical tolerance")
            beta = proposed
            converged = change <= policy["coefficientTolerance"] and abs(improvement) <= policy["lossTolerance"] * max(1.0, previous)
            history.append({"iteration": iteration, "loss": value, "maximumCoefficientChange": change, "converged": converged})
            previous = value
            if converged:
                return beta.T.tolist(), {"loss": value, "residuals": residual.tolist(), "normalizedResiduals": distances.tolist(),
                    "sourceWorks": sorted(counts), "sourceBalanced": True, "trace": history, "activeSet": active_records,
                    "scope": "acquired-native-measurement-fit", "independentArtisticAcceptance": False}
        fail("unresolved_style_fit", "Source acquisition reached its declared IRLS work bound without convergence", trace=history)
    finally:
        budget.release(allocation)


def _measurement_scope(observations, evidence, policy, context, budget):
    actual = {}
    for record in evidence:
        for key in ("root", "id", "source_hash", "sha256", "revision"):
            if record.get(key):
                identity = str(record[key])
                if identity in actual and actual[identity] != record:
                    fail("ambiguous_style_evidence", "An actual evidence alias addresses two different source records", identity=identity)
                actual[identity] = record
    partitions, identities = {}, set()
    groups = {name: [] for name in ("fit", "selection", "test")}
    for row in observations:
        budget.charge(work=1)
        if not row.get("id") or row["id"] in identities or not row.get("sourceWork") or row.get("partition") not in groups:
            fail("invalid_style_evidence", "Every native measurement needs its distinct actual identity, source work and fixed partition")
        identities.add(row["id"])
        partition = partitions.setdefault(row["sourceWork"], row["partition"])
        if partition != row["partition"]:
            fail("style_source_leakage", "One source work cannot cross acquisition, selection or untouched test partitions", sourceWork=row["sourceWork"])
        roots = row.get("evidence", ())
        if not roots or any(not isinstance(root, str) or root not in actual for root in roots):
            fail("unavailable_style_evidence", "A native style measurement must be grounded in actual authorized evidence roots", observation=row["id"])
        if row["partition"] == "test":
            if set(row) != {"id", "sourceWork", "partition", "evidence"}:
                fail("style_source_leakage", "Untouched test works may expose only their fixed manifest identities to the acquisition code")
            groups["test"].append(row)
            continue
        measurement = row.get("measurementProvenance", {})
        if measurement.get("sourceRoot") not in roots or not measurement.get("extractorRevision") or not measurement.get("nativeObject"):
            fail("unscoped_style_measurement", "Actual native measurements must retain their exact extraction and object lineage", observation=row["id"])
        # A proposed numerical row is never evidence merely because it names a
        # source. Resolve its exact previously observed native Object either
        # from authorized source bytes or the existing pinned native context.
        observed = actual[measurement["sourceRoot"]].get("nativeMeasurements", {}).get(measurement["nativeObject"])
        if observed is None and measurement.get("handle") is not None:
            if context is None:
                fail("unavailable_style_measurement", "The observed native measurement needs its actual scoped query context")
            pin = measurement["handle"]
            handles = [handle for handle in context.handles if handle.namespace == pin.get("namespace") and handle.revision == pin.get("revision")
                and handle.object_id == measurement["nativeObject"] and pin.get("object") == handle.object_id]
            if len(handles) != 1:
                fail("unavailable_style_measurement", "A native measurement is not an actual uniquely attached source object")
            result = context.query(handles[0], {"operation": "get", "kind": "objects", "id": handles[0].object_id, "limit": 1})
            records = result.get("records", ())
            if len(records) != 1 or records[0].get("id") != handles[0].object_id:
                fail("unavailable_style_measurement", "The pinned source did not return its actual observed measurement Object")
            observed = records[0].get("payload")
        fields = ("neutral", "target", "sigma", "role", "arclength", "depth", "scale", "curvature", "band", "colorSpace",
            "features", "applicable", "proxy", "intervention", "attribution")
        actual_fields = {key: deepcopy(row[key]) for key in fields if key in row}
        if not isinstance(observed, dict) or observed.get("schema") != "asterion.style-measurement/1" or observed.get("sourceWork") != row["sourceWork"] \
                or observed.get("extractorRevision") != measurement["extractorRevision"] or set(observed.get("sourceRoots", ())) != set(roots) \
                or observed.get("observation") != actual_fields:
            fail("unsupported_style_measurement", "Proposed style measurements differ from their actual retained observed native Object", observation=row["id"])
        proxy = row.get("proxy", {})
        if any(not proxy.get(key) for key in ("identity", "revision", "frame", "units", "roleAnnotation", "controlState")):
            fail("unaligned_style_source", "Style fitting needs an actual independent neutral proxy, semantic role alignment and controlled state", observation=row["id"])
        if row.get("attribution") not in ("approved-neutral-comparison", "attributed-authored-neutral-example"):
            intervention = row.get("intervention")
            if not isinstance(intervention, dict) or not intervention.get("newNeutralSubject") or not intervention.get("referenceRoot") or not intervention.get("treatedRoot"):
                fail("ambiguous_style_source", "Ambiguous anatomy versus treatment requires its actual neutral-subject intervention", observation=row["id"])
            if intervention["referenceRoot"] == intervention["treatedRoot"] or any(intervention[key] not in actual for key in ("referenceRoot", "treatedRoot")):
                fail("unavailable_style_intervention", "Style attribution must retain both actual distinct authorized intervention observations")
            if intervention.get("controlledState") != proxy["controlState"] or intervention.get("neutralSubject") != proxy["identity"]:
                fail("confounded_style_intervention", "Style comparison changes the actual neutral subject or controlled pose/camera/light")
        groups[row["partition"]].append(row)
    for partition, minimum in (("fit", policy["minimumFitWorks"]), ("selection", policy["minimumSelectionWorks"]), ("test", policy["minimumUntouchedTestWorks"])):
        if type(minimum) is not int or minimum <= 0 or len({row["sourceWork"] for row in groups[partition]}) < minimum:
            fail("insufficient_style_source_holdouts", "The acquired style lacks its actual preregistered source-work split", partition=partition)
    return groups


def _spline_basis(knots, coordinate, mode):
    if mode not in ("linear", "hermite") or len(knots) < 2 or not knots[0][0] <= coordinate <= knots[-1][0]:
        fail("unsupported_style_measurement", "A measured curve coordinate lies outside its actual owned spline")
    index = min(next((index for index in range(len(knots) - 1) if coordinate <= knots[index + 1][0]), len(knots) - 2), len(knots) - 2)
    left, right = knots[index][0], knots[index + 1][0]
    if right <= left:
        fail("invalid_style_curve", "Actual acquired spline coordinates must be strictly ordered")
    t, width = (coordinate - left) / (right - left), right - left
    basis = [0.0] * (len(knots) * (2 if mode == "hermite" else 1))
    if mode == "linear":
        basis[index], basis[index + 1] = 1 - t, t
    else:
        basis[2 * index:2 * index + 4] = [2 * t ** 3 - 3 * t ** 2 + 1, width * (t ** 3 - 2 * t ** 2 + t),
            -2 * t ** 3 + 3 * t ** 2, width * (t ** 3 - t ** 2)]
    return basis


def _spline_value(knots, coordinate, mode):
    coefficients = [value for knot in knots for value in knot[1:]]
    return math.fsum(a * b for a, b in zip(_spline_basis(knots, coordinate, mode), coefficients))


def _source_metrics(rows, predict):
    values = []
    for row in rows:
        actual = predict(row)
        target = row["target"] if isinstance(row["target"], list) else [row["target"]]
        if len(actual) != len(target):
            fail("invalid_style_holdout", "Held-out native target and actual prediction extents differ")
        values.append({"observation": row["id"], "sourceWork": row["sourceWork"], "evidence": deepcopy(row["evidence"]),
            "residual": [a - finite(b) for a, b in zip(actual, target)]})
    return values


def fit_affine_rule(rule, fit, selection, specification, solver, budget):
    dimension = specification["dimension"]
    if dimension not in (2, 3):
        fail("invalid_style_dimension", "Style morphometry must preserve its actual two- or three-dimensional frame")
    if rule["kind"] == "morphology-cage":
        index = specification["targetIndex"]
        if type(index) is not int or not 0 <= index < len(rule["targets"]):
            fail("invalid_style_target", "Acquisition must bind an actual existing cage target")
        target = rule["targets"][index]
        reference = target["reference"]
        initial = [list(row) + [offset] for row, offset in zip(target["matrix"], target["offset"])]
    elif rule["kind"] == "morphology-affine":
        target, reference = rule, [0.0] * dimension
        initial = [list(row[:dimension]) + [row[3]] for row in rule["matrix"][:dimension]]
    else:
        fail("incompatible_style_fit", "Affine observations cannot replace a different owned rule kind")
    if len(reference) != dimension:
        fail("invalid_style_reference", "The actual morphometric source reference dimension differs")
    def design(row):
        if len(row["neutral"]) != dimension or len(row["target"]) != dimension or row["proxy"]["frame"] != specification["frame"] or row["proxy"]["units"] != specification["units"]:
            fail("incompatible_style_observation", "Aligned morphometric observations must share the declared actual native frame and units")
        return [finite(value) - origin for value, origin in zip(row["neutral"], reference)] + [1.0]
    matrix, fitted = robust_regression([design(row) for row in fit], [[finite(value) - origin for value, origin in zip(row["target"], reference)] for row in fit],
        [row["sigma"] for row in fit], [row["sourceWork"] for row in fit], specification["bounds"], initial, solver, budget=budget)
    if rule["kind"] == "morphology-cage":
        target["matrix"], target["offset"] = [row[:-1] for row in matrix], [row[-1] for row in matrix]
    else:
        for axis, row in enumerate(matrix):
            rule["matrix"][axis][:dimension] = row[:-1]
            rule["matrix"][axis][3] = row[-1]
    fitted["heldoutNativeResiduals"] = _source_metrics(selection,
        lambda row: [math.fsum(a * b for a, b in zip(coefficients, design(row))) + reference[axis] for axis, coefficients in enumerate(matrix)])
    return fitted


def fit_stroke_rule(rule, fit, selection, specification, solver, budget):
    if rule["kind"] != "stroke":
        fail("incompatible_style_fit", "Actual width correspondences require the owned stroke operator")
    component = specification["component"]
    if component == "arclength":
        knots, mode = rule["widthKnots"], rule["widthInterpolation"]
    elif component in ("depth", "scale", "curvature"):
        descriptor = rule["widthFactors"][component]
        knots, mode = descriptor["knots"], descriptor["interpolation"]
    else:
        fail("unsupported_style_fit", "Width conditioning must address an actual retained native measurement")
    def multiplier(row):
        value = 1.0 if component == "arclength" else _spline_value(rule["widthKnots"], finite(row["arclength"]), rule["widthInterpolation"])
        for name, descriptor in rule.get("widthFactors", {}).items():
            if name != component:
                value *= _spline_value(descriptor["knots"], finite(row[name]), descriptor["interpolation"])
        if rule.get("roleWidths"):
            value *= finite(rule["roleWidths"][row["role"]])
        if not math.isfinite(value) or value <= 0:
            fail("unidentifiable_style_width", "A zero or unsupported independent conditioner cannot identify this actual spline")
        return value
    design = [[value * multiplier(row) for value in _spline_basis(knots, finite(row[component]), mode)] for row in fit]
    initial = [[value for knot in knots for value in knot[1:]]]
    coefficients, fitted = robust_regression(design, [[finite(row["target"])] for row in fit], [row["sigma"] for row in fit],
        [row["sourceWork"] for row in fit], [specification["bounds"]], initial, solver, budget=budget)
    stride = 2 if mode == "hermite" else 1
    updated = [[knot[0], *coefficients[0][index * stride:(index + 1) * stride]] for index, knot in enumerate(knots)]
    if component == "arclength":
        rule["widthKnots"] = updated
    else:
        rule["widthFactors"][component]["knots"] = updated
    # Check every exact Hermite extremum, not a few plotting samples.
    for left, right in zip(updated, updated[1:]):
        candidates = [0.0, 1.0]
        if mode == "hermite":
            width = right[0] - left[0]
            a = 2 * left[1] - 2 * right[1] + width * (left[2] + right[2])
            b = -3 * left[1] + 3 * right[1] - width * (2 * left[2] + right[2])
            c = width * left[2]
            if a == 0 and b != 0:
                candidates.append(-c / (2 * b))
            elif a != 0 and 4 * b * b - 12 * a * c >= 0:
                root = math.sqrt(4 * b * b - 12 * a * c)
                candidates.extend(((-2 * b - root) / (6 * a), (-2 * b + root) / (6 * a)))
        if any(_spline_value(updated, left[0] + t * (right[0] - left[0]), mode) < 0 for t in candidates if 0 <= t <= 1):
            fail("invalid_acquired_stroke", "The actual fitted width spline becomes negative between its controls")
    fitted["heldoutNativeResiduals"] = _source_metrics(selection,
        lambda row: [_spline_value(updated, finite(row[component]), mode) * multiplier(row)])
    return fitted


def induce_rule_tree(fit, selection, features, policy, *, budget):
    """Source-work-separated description-length selection of small rule trees."""
    for field in ("maximumDepth", "maximumCandidates", "minimumLeafWorks"):
        if type(policy[field]) is not int or policy[field] <= 0:
            fail("invalid_style_tree_policy", "Actual rule induction needs explicit finite search and support grants", field=field)
    prior = _positive(policy["probabilityPrior"], "probabilityPrior")
    leaf_bits = _positive(policy["leafDescriptionBits"], "leafDescriptionBits")
    split_bits = _positive(policy["splitDescriptionBits"], "splitDescriptionBits")
    threshold = finite(policy["acceptanceProbability"])
    if not 0 < threshold < 1:
        fail("invalid_style_tree_policy", "The owned decision threshold must be a strict probability")
    features = keyed(features)
    if not features or any(row.get("kind") not in ("numeric", "categorical") or not row.get("path", "").startswith("/") for row in features.values()):
        fail("invalid_style_tree_features", "Induced rules require actual typed native feature paths")
    def weights(rows):
        counts = Counter(row["sourceWork"] for row in rows)
        return [1.0 / counts[row["sourceWork"]] for row in rows]
    def leaf(rows):
        values = weights(rows)
        probability = (math.fsum(weight for row, weight in zip(rows, values) if row["applicable"]) + prior) / (math.fsum(values) + 2 * prior)
        return {"kind": "leaf", "value": probability >= threshold, "probability": probability,
            "sourceWorks": sorted({row["sourceWork"] for row in rows}), "scope": "source-work-observed-rule"}
    def branch(row, key, operator, value):
        if key not in row["features"]:
            fail("missing_style_tree_observation", "A training/selection row lacks the exact native feature under induction", feature=key)
        actual = row["features"][key]
        return finite(actual) <= value if operator == "le" else actual == value
    def probability(tree, row):
        while tree["kind"] != "leaf":
            tree = tree["left"] if branch(row, tree["feature"], tree["operator"], tree["threshold"]) else tree["right"]
        return tree["probability"]
    def description(tree):
        return leaf_bits if tree["kind"] == "leaf" else split_bits + math.log2(len(features)) + tree["thresholdBits"] + description(tree["left"]) + description(tree["right"])
    def score(tree, rows):
        budget.charge(work=len(rows) * max(1, policy["maximumDepth"]))
        loss = math.fsum(weight * -math.log2(probability(tree, row) if row["applicable"] else 1 - probability(tree, row)) for row, weight in zip(rows, weights(rows)))
        return loss + description(tree)
    considered = 0
    def build(rows, heldout, depth):
        nonlocal considered
        current = leaf(rows)
        best, best_score = current, score(current, heldout)
        if depth >= policy["maximumDepth"] or len({row["sourceWork"] for row in rows}) < 2 * policy["minimumLeafWorks"]:
            return best
        candidates = []
        for key, feature in sorted(features.items()):
            values = [row["features"][key] for row in rows]
            if feature["kind"] == "numeric":
                values = sorted(set(finite(value) for value in values))
                choices = [left / 2 + right / 2 if left / 2 + right / 2 < right else left for left, right in zip(values, values[1:])]
                operator = "le"
            else:
                unique = {canonical(value): value for value in values}
                choices = [unique[key] for key in sorted(unique)]
                operator = "eq"
            for value in choices:
                considered += 1
                if considered > policy["maximumCandidates"]:
                    fail("incomplete_style_induction", "The declared small-rule search grant was exhausted; no complete selection is claimed", considered=considered)
                budget.charge(work=len(rows) + len(heldout), reserve=0)
                left = [row for row in rows if branch(row, key, operator, value)]
                right = [row for row in rows if not branch(row, key, operator, value)]
                held_left = [row for row in heldout if branch(row, key, operator, value)]
                held_right = [row for row in heldout if not branch(row, key, operator, value)]
                if min(len({row["sourceWork"] for row in left}), len({row["sourceWork"] for row in right})) < policy["minimumLeafWorks"] or not held_left or not held_right:
                    continue
                tree = {"kind": "split", "feature": key, "path": feature["path"], "operator": operator, "threshold": value,
                    "missing": "reject", "thresholdBits": 8 * len(canonical(value)), "left": leaf(left), "right": leaf(right)}
                objective = score(tree, heldout)
                candidates.append((objective, key, canonical(value), tree, left, right, held_left, held_right))
        # Expand only the best directly improving split. Selection remains
        # explicitly a bounded greedy model search, never global optimality.
        if candidates:
            objective, _, _, tree, left, right, held_left, held_right = min(candidates, key=lambda value: value[:3])
            if objective < best_score:
                tree["left"] = build(left, held_left, depth + 1)
                tree["right"] = build(right, held_right, depth + 1)
                if score(tree, heldout) < best_score:
                    best = tree
        return best
    if not fit or not selection or any(type(row.get("applicable")) is not bool or not isinstance(row.get("features"), dict) for row in [*fit, *selection]):
        fail("invalid_style_tree_labels", "Rule induction needs real aligned binary inclusion observations and separate source-work holdouts")
    # Account the retained candidate trees and partition references during the
    # bounded search, including recursive sibling retention.
    allocation = policy["maximumCandidates"] * (512 + 64 * (len(fit) + len(selection))) + 4096 * policy["maximumDepth"]
    budget.charge(reserve=allocation)
    try:
        tree = build(fit, selection, 0)
        return tree, {"descriptionLengthBits": score(tree, selection), "consideredSplits": considered,
            "search": "bounded-greedy-source-work-MDL", "globalOptimality": False,
            "fitWorks": sorted({row["sourceWork"] for row in fit}), "selectionWorks": sorted({row["sourceWork"] for row in selection}),
            "independentArtisticAcceptance": False}
    finally:
        budget.release(allocation)


def _isotonic(values, weights):
    """Weighted PAVA for the explicit ordered luminance variables."""
    blocks = []
    for index, (value, weight) in enumerate(zip(values, weights)):
        blocks.append([index, index + 1, weight, value * weight])
        while len(blocks) > 1 and blocks[-2][3] / blocks[-2][2] > blocks[-1][3] / blocks[-1][2]:
            right = blocks.pop(); left = blocks.pop()
            blocks.append([left[0], right[1], left[2] + right[2], left[3] + right[3]])
    result = [0.0] * len(values)
    for start, end, weight, total in blocks:
        result[start:end] = [total / weight] * (end - start)
    return result


def _luminance_project(color, luminance, coefficients, policy, budget):
    """Box-constrained nearest RGB with an actual luminance equality."""
    result, free = list(color), set(range(3))
    fixed = {}
    for _ in range(4):
        budget.charge(work=16)
        residual = luminance - math.fsum(coefficients[index] * value for index, value in fixed.items()) - math.fsum(coefficients[index] * color[index] for index in free)
        norm = math.fsum(coefficients[index] ** 2 for index in free)
        if norm <= 0:
            break
        for index in free:
            result[index] = color[index] + residual * coefficients[index] / norm
        violations = [index for index in free if not 0 <= result[index] <= 1]
        if not violations:
            if abs(math.fsum(a * b for a, b in zip(coefficients, result)) - luminance) > policy["luminanceTolerance"]:
                fail("unresolved_style_palette", "The actual native palette projection misses its declared luminance equality")
            return result
        for index in sorted(violations):
            result[index] = min(1.0, max(0.0, result[index]))
            fixed[index] = result[index]; free.remove(index)
    if abs(math.fsum(a * b for a, b in zip(coefficients, result)) - luminance) <= policy["luminanceTolerance"]:
        return result
    fail("infeasible_style_palette", "The acquired luminance hierarchy cannot be realized in the declared linear color gamut")


def fit_palette_rule(rule, fit, selection, specification, solver, budget):
    if rule["kind"] != "palette-bands" or specification["colorSpace"] != "linear-srgb":
        fail("unsupported_style_palette", "This actual palette solver requires retained linear sRGB observations and the owned band operator")
    coefficients = specification["luminanceCoefficients"]
    if len(coefficients) != 3 or any(finite(value) <= 0 for value in coefficients) or abs(math.fsum(coefficients) - 1) > specification["luminanceTolerance"]:
        fail("invalid_style_luminance", "The actual palette luminance functional must be positive and normalized")
    _positive(specification["luminanceTolerance"], "luminanceTolerance")
    bands = rule["bands"]
    colors, weights, records = [], [], []
    roles = [band["role"] for band in bands]
    if len(set(roles)) != len(roles):
        fail("ambiguous_style_palette", "Every fitted palette band needs its distinct actual role")
    for band in bands:
        rows = [row for row in fit if row["band"] == band["role"]]
        if not rows:
            fail("unobserved_style_palette", "A palette band lacks actual attributed source samples", band=band["role"])
        if any(row["colorSpace"] != specification["colorSpace"] or len(row["target"]) != 3 for row in rows):
            fail("incompatible_style_palette", "Actual palette observations use a different native color interpretation")
        initial = [[finite(value)] for value in band["linearColor"]]
        beta, fit_record = robust_regression([[1.0] for _ in rows], [row["target"] for row in rows], [row["sigma"] for row in rows],
            [row["sourceWork"] for row in rows], [[[0.0, 1.0]]] * 3, initial, solver, budget=budget)
        colors.append([row[0] for row in beta])
        weights.append(float(len({row["sourceWork"] for row in rows})))
        records.append(fit_record)
    order = specification["luminanceOrder"]
    if set(order) != set(roles) or len(order) != len(roles):
        fail("invalid_style_luminance", "Luminance hierarchy must cover every actual retained palette band")
    gaps = specification["minimumGaps"]
    if len(gaps) != max(0, len(order) - 1) or any(finite(value) < 0 for value in gaps) or math.fsum(gaps) > 1:
        fail("invalid_style_luminance", "Actual palette hierarchy has impossible or absent separation bounds")
    offsets = [0.0]
    for gap in gaps:
        offsets.append(offsets[-1] + gap)
    index = {role: at for at, role in enumerate(roles)}
    observed = [math.fsum(a * b for a, b in zip(coefficients, colors[index[role]])) for role in order]
    projected = _isotonic([value - offset for value, offset in zip(observed, offsets)], [weights[index[role]] for role in order])
    upper = 1.0 - offsets[-1]
    projected = [min(upper, max(0.0, value)) + offset for value, offset in zip(projected, offsets)]
    def encode(value):
        return 12.92 * value if value <= 0.0031308 else 1.055 * value ** (1 / 2.4) - 0.055
    for role, luminance in zip(order, projected):
        at = index[role]
        color = _luminance_project(colors[at], luminance, coefficients, specification, budget)
        bands[at]["linearColor"] = color
        bands[at]["color"] = [*[encode(value) for value in color], finite(bands[at]["alpha"])]
        bands[at]["colorEncoding"] = "srgb"
        bands[at]["luminance"] = luminance
    # Lines are separate native authority; a supplied line hierarchy constrains
    # the measured line luminance, never silently recolors the actual line.
    for line in specification.get("lineHierarchy", ()):
        band = bands[index[line["band"]]]
        contrast = abs(finite(line["linearLuminance"]) - band["luminance"])
        if contrast < finite(line["minimumContrast"]):
            fail("infeasible_style_line_hierarchy", "The acquired palette conflicts with its actual protected line contrast", band=line["band"])
    return {"bands": records, "luminanceOrder": deepcopy(order), "minimumGaps": deepcopy(gaps), "projection": "source-weighted-isotonic-linear-luminance",
        "heldoutNativeResiduals": _source_metrics(selection, lambda row: bands[index[row["band"]]]["linearColor"]),
        "independentArtisticAcceptance": False}


def acquire_style_rules(style, evidence, *, context=None, budget, only_fits=None):
    """Fit only the declared actual native models; leave final tests untouched."""
    policy = style["acquisitionPolicy"]
    observations = style["observations"]
    groups = _measurement_scope(observations, evidence, policy, context, budget)
    rules = keyed(style["rules"])
    fits = keyed(policy["fits"])
    if not fits:
        fail("unacquired_style", "A style acquisition request must name actual executable fitting operations")
    if only_fits is not None and (not only_fits or not set(only_fits) <= set(fits)):
        fail("unbound_style_correction", "Selective correction must name actual existing native fits")
    record = []
    for identity, specification in fits.items():
        if only_fits is not None and identity not in only_fits:
            continue
        budget.charge(work=1)
        rule_id = specification["rule"]
        if rule_id not in rules:
            fail("unbound_style_fit", "Native acquisition targets an absent owned rule", rule=rule_id)
        fit = [row for row in groups["fit"] if row["fit"] == identity]
        selection = [row for row in groups["selection"] if row["fit"] == identity]
        if not fit or not selection:
            fail("unobserved_style_fit", "Every native fitted rule requires actual independent source-work observations", fit=identity)
        if specification["kind"] == "affine-morphometry":
            result = fit_affine_rule(rules[rule_id], fit, selection, specification, policy["solver"], budget)
        elif specification["kind"] == "stroke-width":
            result = fit_stroke_rule(rules[rule_id], fit, selection, specification, policy["solver"], budget)
        elif specification["kind"] == "material-palette":
            result = fit_palette_rule(rules[rule_id], fit, selection, specification, policy["solver"], budget)
        elif specification["kind"] == "rule-tree":
            tree, result = induce_rule_tree(fit, selection, specification["features"], specification["search"], budget=budget)
            rules[rule_id]["decisionTree"] = tree
        elif specification["kind"] == "color-response":
            from .knowledge_style_response import fit_color_response
            result = fit_color_response(rules[rule_id], fit, selection, specification, policy["solver"], budget)
        else:
            fail("unimplemented_style_acquisition", "The requested native fitting path has no implemented acquisition mechanism", fit=identity)
        record.append({"fit": identity, "rule": rule_id, "sourceEvidence": sorted({root for row in fit for root in row["evidence"]}), "result": result})
    output = deepcopy(style)
    output["rules"] = rules
    output["nativeAcquisition"] = {"sourceDigest": digest(observations), "policyDigest": digest(policy), "fits": record,
        "untouchedTestWorks": sorted({row["sourceWork"] for row in groups["test"]}),
        "acquisitionState": "fitted-owned-native-parameters", "independentStyleIdentityQualityAcceptance": False}
    if only_fits is not None:
        prior = style.get("nativeCorrection", {}).get("priorAcquisition")
        if not prior:
            fail("unavailable_style_fit_history", "Selective fitting cannot silently discard the prior acquired native mechanisms")
        retained = [deepcopy(row) for row in prior["fits"] if row["fit"] not in only_fits]
        output["nativeAcquisition"]["fits"] = retained + record
        output["nativeAcquisition"]["selectivelyRefitted"] = sorted(only_fits)
        output["nativeAcquisition"]["priorAcquisitionDigest"] = digest(prior)
    return output
