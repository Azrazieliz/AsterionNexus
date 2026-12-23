"""Extract operative Style measurements from actual paired native evidence.

Plans choose retained source objects and independently established role
correspondences. They cannot supply the measured coordinates, widths, colours
or inclusion labels. Those values are computed from the actual source geometry,
stroke state or decoded pixels. A missing source/correspondence remains missing.
Untouched test works expose manifests only and are never sampled by acquisition.
"""
from __future__ import annotations

from contextlib import contextmanager
from copy import deepcopy
from hashlib import sha256
import math
from pathlib import Path

from .knowledge_providers import canonical, digest, fail, finite, keyed


OBSERVATION_FIELDS = ("neutral", "target", "sigma", "role", "arclength", "depth", "scale", "curvature", "band", "colorSpace",
    "features", "applicable", "proxy", "intervention", "attribution")


def _at(value, pointer):
    if not isinstance(pointer, str) or pointer and not pointer.startswith("/"):
        fail("unbound_style_source", "An actual source selector must be a scoped JSON pointer")
    for raw in pointer.split("/")[1:] if pointer else ():
        key = raw.replace("~1", "/").replace("~0", "~")
        if isinstance(value, dict) and key in value:
            value = value[key]
        elif isinstance(value, list) and key.isdecimal() and int(key) < len(value):
            value = value[int(key)]
        else:
            fail("unobserved_style_source", "The declared actual source has no such measured native field", pointer=pointer)
    return value


def _positive_integer(value, field):
    if type(value) is not int or value <= 0:
        fail("invalid_style_measurement_policy", "Style extraction requires an actual finite positive work/memory extent", field=field)
    return value


def _plan_items(plans, maximum):
    if not isinstance(plans, (dict, list)) or not plans or len(plans) > maximum:
        fail("resource_exhausted", "Style extraction requires actual measurement plans within its admitted observation extent")
    seen = set()
    for identity, plan in plans.items() if isinstance(plans, dict) else ((plan.get("id"), plan) for plan in plans):
        if not isinstance(identity, str) or not identity or identity in seen or not isinstance(plan, dict):
            fail("ambiguous_style_measurement", "Every retained measurement plan needs its distinct actual identity")
        seen.add(identity)
        yield identity, plan


def _coordinates(value):
    if not isinstance(value, list) or len(value) not in (2, 3):
        fail("invalid_style_correspondence", "A morphometric correspondence must reach actual two- or three-dimensional coordinates")
    return [finite(number) for number in value]


def _linear_color(value, encoding):
    if not isinstance(value, list) or len(value) not in (3, 4):
        fail("unobserved_style_paint", "A native colour observation must contain actual RGB or RGBA channels")
    channels = [finite(channel) for channel in value]
    if any(not 0 <= channel <= 1 for channel in channels) or len(channels) == 4 and channels[3] <= 0:
        fail("unobserved_style_paint", "Invisible/out-of-range colour cannot become a style measurement")
    if encoding == "linear-srgb":
        return channels[:3]
    if encoding != "srgb":
        fail("unsupported_style_color", "The actual source colour encoding must be declared")
    return [channel / 12.92 if channel <= 0.04045 else ((channel + 0.055) / 1.055) ** 2.4 for channel in channels[:3]]


def _sample_color(source, sample, budget, maximum_samples):
    native = source["native"]
    if "color" in sample:
        return _linear_color(_at(native, sample["color"]), source["colorEncoding"])
    image = _at(native, sample["image"])
    width, height = image.get("width"), image.get("height")
    coordinates = _at(native, sample["samples"])
    if type(width) is not int or type(height) is not int or min(width, height) <= 0 or image.get("channels") != 4 \
            or image.get("alphaMode") != "straight" or image.get("colorEncoding") not in ("srgb", "linear-srgb"):
        fail("unsupported_style_pixels", "Native sampling requires actual straight-alpha RGBA dimensions and colour semantics")
    pixels = image.get("pixels")
    if not isinstance(pixels, list) or len(pixels) != width * height * 4 or image.get("sampleType") not in ("u8", "normalized"):
        fail("unobserved_style_pixels", "Decoded native pixels do not match their retained source extent")
    if not isinstance(coordinates, list) or not coordinates or len(coordinates) > maximum_samples:
        fail("resource_exhausted", "A colour measurement exceeds its actual sample grant")
    scale = 255.0 if image["sampleType"] == "u8" else 1.0
    totals, mass = [0.0, 0.0, 0.0], 0.0
    for coordinate in coordinates:
        budget.charge(work=32)
        if not isinstance(coordinate, list) or len(coordinate) != 2 or any(type(value) is not int for value in coordinate):
            fail("invalid_style_sample", "Pixel evidence must name actual exact source pixel coordinates")
        x, y = coordinate
        if not 0 <= x < width or not 0 <= y < height:
            fail("invalid_style_sample", "A style sample lies outside the actual source image")
        offset = 4 * (y * width + x)
        channels = pixels[offset:offset + 4]
        if image["sampleType"] == "u8" and any(type(value) is not int or not 0 <= value <= 255 for value in channels):
            fail("invalid_style_sample", "An octet pixel source contains a non-octet channel")
        rgba = [finite(value) / scale for value in channels]
        if any(not 0 <= value <= 1 for value in rgba):
            fail("invalid_style_sample", "A decoded source channel lies outside its declared representation")
        if rgba[3] == 0:
            continue
        color = _linear_color(rgba, image["colorEncoding"])
        for axis in range(3):
            totals[axis] += rgba[3] * color[axis]
        mass += rgba[3]
    if mass == 0:
        fail("unobserved_style_paint", "The actual selected source pixels contain no visible paint")
    return [value / mass for value in totals]


def _stroke_width(source, pair, budget):
    path = _at(source["native"], pair["target"])
    points = path.get("points")
    widths = path.get("widths")
    if path.get("included") is False or path.get("visible") is False:
        fail("unobserved_style_stroke", "An omitted native stroke has no observed depicted width")
    uniform = finite(path["width"]) if widths is None and "width" in path else None
    if not isinstance(points, list) or len(points) < 2 or uniform is None and (not isinstance(widths, list) or len(widths) != len(points)):
        fail("unobserved_style_stroke", "A width measurement requires the actual depicted path and corresponding native widths")
    coordinate = finite(pair["targetCoordinate"])
    if not 0 <= coordinate <= 1:
        fail("invalid_style_correspondence", "The retained stroke correspondence lies outside its complete arclength")
    segments = len(points) - 1 + bool(path.get("closed") and points[-1] != points[0])
    def width(index):
        value = uniform if uniform is not None else finite(widths[index % len(points)])
        if value < 0:
            fail("invalid_style_stroke", "A negative width is not an observed stroke")
        return value
    def length(index):
        budget.charge(work=8)
        a, b = _coordinates(points[index]), _coordinates(points[(index + 1) % len(points)])
        if len(a) != len(b):
            fail("invalid_style_stroke", "Actual path vertices have inconsistent native dimensions")
        return math.sqrt(math.fsum((x - y) ** 2 for x, y in zip(a, b)))
    # Two bounded passes retain no path-sized cumulative-distance buffer or
    # copied closing segment. The original source is already capability-held.
    total = math.fsum(length(index) for index in range(segments))
    for index in range(len(points)):
        budget.charge(work=1)
        width(index)
    if total <= 0:
        fail("invalid_style_stroke", "A degenerate path has no observed arclength width")
    position, previous = coordinate * total, 0.0
    for index in range(segments):
        extent = length(index)
        if extent > 0 and position <= previous + extent:
            fraction = (position - previous) / extent
            return (1 - fraction) * width(index) + fraction * width(index + 1)
        previous += extent
    return width(segments)


@contextmanager
def extract_style_evidence(style, evidence, *, context, budget, identity):
    """Yield measured rows and their actual retained evidence Objects.

    ``measurementPlans`` bind neutral/treated source wrappers and a separately
    retained correspondence object. A source wrapper uses
    ``asterion.style-source/1`` and owns its actual native data, work identity,
    units/frame, role annotation, control state and colour interpretation.
    Correspondences use ``asterion.style-correspondence/1`` and bind both exact
    source identities/revisions, controlled attribution and concrete pairs.
    This is derived evidence; it never creates canonical source facts.
    """
    policy = style["measurementPolicy"]
    maximum_rows = _positive_integer(policy["maximumObservations"], "maximumObservations")
    maximum_pairs = _positive_integer(policy["maximumPairsPerPlan"], "maximumPairsPerPlan")
    maximum_samples = _positive_integer(policy["maximumColorSamples"], "maximumColorSamples")
    maximum_source = _positive_integer(policy["maximumNativeSourceBytes"], "maximumNativeSourceBytes")
    sources = {record["root"]: record for record in evidence}
    if len(sources) != len(evidence):
        fail("ambiguous_style_evidence", "Authorized reconstruction evidence contains repeated source roots")
    reserved = 0
    rows, objects, additions, partitions, seen = [], {}, {}, {}, set()
    source_cache = {}
    def reserve(size):
        nonlocal reserved
        budget.charge(reserve=size)
        reserved += size
    def read(binding):
        root = binding["evidence"]
        if root not in sources:
            fail("unavailable_style_evidence", "Style extraction selected a source outside its authorized evidence roots", root=root)
        key = digest(binding)
        if key in source_cache:
            return source_cache[key]
        record = sources[root]
        handle = binding.get("handle")
        if handle is None:
            if "native" not in record:
                fail("unobserved_style_source", "Original source bytes have no actual decoded native representation; acquisition must first observe them", root=root)
            value = record["native"]
        else:
            if context is None or record.get("nativeSource") != handle:
                fail("unavailable_style_source", "A source object needs its exact authorized native source manifest")
            selected = [source for source in context.handles if source.namespace == handle.get("namespace") and source.revision == handle.get("revision")
                and source.object_id == handle.get("object")]
            if len(selected) != 1:
                fail("unavailable_style_source", "The actual neutral/treated source is not uniquely attached under its pinned revision")
            reserve(maximum_source * 80 + 65536)
            reply = context.query(selected[0], {"operation": "get", "kind": "objects", "id": selected[0].object_id, "limit": 1})
            if len(reply.get("records", ())) != 1 or reply["records"][0].get("id") != selected[0].object_id:
                fail("unobserved_style_source", "The actual pinned source did not return its retained native object")
            value = reply["records"][0]["payload"]
            if len(canonical(value)) > maximum_source:
                fail("resource_exhausted", "The actual source object exceeds the explicitly retained extraction grant")
        value = _at(value, binding.get("pointer", ""))
        source_cache[key] = value
        return value
    try:
        # Pin the actual implementation bytes; a named version is not a claim
        # that unrelated extractor implementations performed this observation.
        source_file = Path(__file__)
        source_size = source_file.stat().st_size
        reserve(source_size)
        budget.charge(work=source_size)
        extractor_source = source_file.read_bytes()
        if len(extractor_source) != source_size:
            fail("stale_receipt", "Style extractor source changed during its actual observation")
        extractor_revision = sha256(extractor_source).hexdigest()
        for plan_id, plan in _plan_items(style["measurementPlans"], maximum_rows):
            budget.charge(work=1)
            partition, work = plan["partition"], plan["sourceWork"]
            if partition not in ("fit", "selection", "test") or not isinstance(work, str) or not work:
                fail("invalid_style_partition", "Every actual source work needs its fixed independent acquisition partition")
            if partitions.setdefault(work, partition) != partition:
                fail("style_source_leakage", "One source work cannot cross actual Style acquisition partitions", sourceWork=work)
            if ("correspondence" in plan) == ("alignment" in plan):
                fail("ambiguous_style_alignment", "A measurement plan selects one retained correspondence or one actual automatic alignment declaration")
            correspondence_binding = plan.get("correspondence", plan.get("alignment"))
            roots = list(dict.fromkeys(binding["evidence"] for binding in (plan["neutral"], plan["target"], correspondence_binding)))
            if any(root not in sources for root in roots):
                fail("unavailable_style_evidence", "An extraction plan lacks actual authorized source evidence")
            if partition == "test":
                reserve(4096 + sum(len(root) * 8 for root in roots))
                rows.append({"id": plan_id, "sourceWork": work, "partition": partition, "evidence": roots})
                if len(rows) > maximum_rows:
                    fail("resource_exhausted", "Style evidence exceeds its admitted observation extent")
                continue
            neutral, target = read(plan["neutral"]), read(plan["target"])
            for source in (neutral, target):
                if source.get("schema") != "asterion.style-source/1" or any(not source.get(key) for key in
                        ("identity", "revision", "sourceWork", "frame", "units", "roleAnnotation", "controlState")) or not isinstance(source.get("native"), dict):
                    fail("unaligned_style_source", "The actual source lacks its operative data and independently established neutral/role/control scope")
            if target["sourceWork"] != work or neutral["frame"] != target["frame"] or neutral["units"] != target["units"]:
                fail("unaligned_style_source", "Paired native sources disagree with their actual work, frame or unit scope")
            if "alignment" in plan:
                from .knowledge_style_correspondence import align_style_sources
                declaration = read(plan["alignment"])
                # The computed correspondence remains retained until all its
                # measured Objects have been transferred to the assembly.
                reserve((len(canonical(neutral["roleAnnotation"])) + len(canonical(target["roleAnnotation"]))) * 96 + maximum_pairs * 8192)
                correspondence = align_style_sources(neutral, target, declaration, plan["kind"], budget)
            else:
                correspondence = read(plan["correspondence"])
            if correspondence.get("schema") != "asterion.style-correspondence/1" or any(correspondence.get(name) != {key: source[key] for key in ("identity", "revision")}
                    for name, source in (("neutral", neutral), ("target", target))):
                fail("unbound_style_correspondence", "The independently retained correspondence does not bind both actual source revisions")
            if correspondence.get("controlState") != neutral["controlState"] or target["controlState"] != neutral["controlState"]:
                fail("confounded_style_source", "The paired source changes the declared neutral pose/camera/light controls")
            pairs = correspondence.get("pairs")
            if not isinstance(pairs, list) or not pairs or len(pairs) > maximum_pairs:
                fail("resource_exhausted", "Actual Style correspondence extent is absent or exceeds its work grant")
            selected_ids = plan.get("pairs")
            if selected_ids is not None and (not isinstance(selected_ids, list) or len(set(selected_ids)) != len(selected_ids)
                    or not set(selected_ids) <= {pair["id"] for pair in pairs}):
                fail("unbound_style_correspondence", "The extraction plan selected an unavailable or repeated correspondence")
            proxy = {key: neutral[key] for key in ("identity", "revision", "frame", "units", "roleAnnotation", "controlState")}
            for pair in pairs:
                if selected_ids is not None and pair["id"] not in selected_ids:
                    continue
                if len(rows) >= maximum_rows:
                    fail("resource_exhausted", "Style extraction reached its admitted measurement count")
                sigma = finite(pair["sigma"])
                if sigma <= 0 or not pair.get("role") or pair.get("state") != "observed":
                    fail("unobserved_style_correspondence", "A measurement requires actual visible correspondence, role and positive uncertainty")
                row_id = digest({"plan": plan_id, "pair": pair["id"], "neutral": correspondence["neutral"], "target": correspondence["target"]})
                if row_id in seen:
                    fail("ambiguous_style_measurement", "The actual extraction repeats a measurement identity")
                seen.add(row_id)
                reserve(8192 + len(canonical(pair)) * 80 + len(canonical(proxy)) * 80)
                row = {"id": row_id, "fit": plan["fit"], "sourceWork": work, "partition": partition, "evidence": roots,
                    "role": pair["role"], "sigma": sigma, "proxy": deepcopy(proxy), "attribution": correspondence["attribution"]}
                if correspondence.get("intervention") is not None:
                    row["intervention"] = deepcopy(correspondence["intervention"])
                kind = plan["kind"]
                if kind == "morphometry":
                    row["neutral"], row["target"] = _coordinates(_at(neutral["native"], pair["neutral"])), _coordinates(_at(target["native"], pair["target"]))
                    if len(row["neutral"]) != len(row["target"]):
                        fail("unaligned_style_source", "A source correspondence changes its actual native dimension")
                elif kind == "stroke-width":
                    row["target"] = _stroke_width(target, pair, budget)
                    row["arclength"] = finite(pair["neutralCoordinate"])
                    if not 0 <= row["arclength"] <= 1:
                        fail("invalid_style_correspondence", "The neutral arclength correspondence lies outside its actual path")
                    for field, pointer in pair.get("conditioners", {}).items():
                        if field not in ("depth", "scale", "curvature"):
                            fail("unsupported_style_measurement", "Stroke extraction has no actual conditioner with this meaning", field=field)
                        row[field] = finite(_at(neutral["native"], pointer))
                elif kind in ("material-palette", "color-response"):
                    row["target"] = _sample_color(target, pair, budget, maximum_samples)
                    row["colorSpace"] = "linear-srgb"
                    if kind == "material-palette":
                        row["band"] = pair["band"]
                    else:
                        row["features"] = {name: finite(_at(neutral["native"], pointer)) for name, pointer in pair["features"].items()}
                elif kind == "rule-applicability":
                    row["features"] = {}
                    for name, pointer in pair["features"].items():
                        value = _at(neutral["native"], pointer)
                        size = len(canonical(value))
                        if size > maximum_source:
                            fail("resource_exhausted", "A native rule-inclusion feature exceeds its actual extraction grant")
                        reserve(4096 + size * 80)
                        row["features"][name] = deepcopy(value)
                    actual = _at(target["native"], pair["target"])
                    if type(actual) is not bool:
                        fail("unobserved_style_inclusion", "A rule inclusion label must be an actual observed native Boolean")
                    row["applicable"] = actual
                else:
                    fail("unsupported_style_measurement", "The declared extraction has no actual native measurement algorithm", kind=kind)
                native_id = identity("style/measurement/" + row_id)
                source_root = plan["target"]["evidence"]
                row["measurementProvenance"] = {"sourceRoot": source_root, "extractorRevision": extractor_revision, "nativeObject": native_id}
                observed = {"schema": "asterion.style-measurement/1", "sourceWork": work, "extractorRevision": extractor_revision,
                    "sourceRoots": roots, "observation": {key: deepcopy(row[key]) for key in OBSERVATION_FIELDS if key in row},
                    "derivation": {"plan": plan_id, "pair": pair["id"], "kind": kind, "neutral": correspondence["neutral"],
                        "target": correspondence["target"], "correspondenceDigest": digest(correspondence),
                        "nativeRoles": deepcopy(pair.get("nativeCorrespondence")), "sourceAuthoritative": False}}
                objects[native_id] = observed
                additions.setdefault(source_root, {})[native_id] = observed
                rows.append(row)
        augmented = [{**record, "nativeMeasurements": {**record.get("nativeMeasurements", {}), **additions.get(record["root"], {})}} for record in evidence]
        yield {"observations": rows, "evidence": augmented, "objects": objects, "extractorRevision": extractor_revision}
    finally:
        budget.release(reserved)


def proposed_style_bindings(candidate, *, retained_catalog=None):
    """Resolve declared real owned bodies before final namespace materialization.

    This is candidate admission only. The ordinary materializer subsequently
    checks program/parameter bytes and the immutable model registry, owns the
    closure and rebinds the resulting semantic operation IDs. A learned rule
    without its actual declared program/decoder adapter cannot pass this stage.
    """
    bindings = {}
    def retain(name, contract):
        if not isinstance(name, str) or not name or not isinstance(contract, dict) or not isinstance(contract.get("inputs"), dict) or not isinstance(contract.get("outputs"), dict):
            fail("unacquired_style_operator", "A proposed Style mechanism needs its actual named native contract")
        value = {"operation": name, "inputs": list(contract["inputs"]), "outputs": list(contract["outputs"])}
        if name in bindings:
            fail("ambiguous_style_operator", "Two independently owned proposed closures claim one Style operation", operation=name)
        bindings[name] = value
    for specification in candidate.get("programs", ()):
        if not isinstance(specification.get("program"), dict) or not specification["program"]:
            fail("unacquired_style_operator", "A proposed callable Style program has no actual body")
        retain(specification["name"], specification["contract"])
    for selected in candidate.get("retainedOperations", ()):
        if not isinstance(retained_catalog, dict) or retained_catalog.get("schema") != "asterion.retained-knowledge-input/1" \
                or retained_catalog.get("scope") != "actual-read-only-predecessor":
            fail("unacquired_style_operator", "A retained Style operation needs the actual host-observed predecessor contract catalog")
        matches = [row for row in retained_catalog["operations"] if all(row.get(field) == selected.get(field)
            for field in ("operation", "namespace", "revision", "object"))]
        if set(selected) != {"operation", "namespace", "revision", "object"} or len(matches) != 1:
            fail("unbound_style_operator", "A retained Style selector differs from its actual prior owned mechanism")
        retain(selected["operation"], matches[0]["contract"])
    for model in candidate.get("owned_models", ()):
        if not model.get("model") or "owned_model" in model or not model.get("revision"):
            fail("unacquired_style_operator", "A proposed learned Style closure must select an actual immutable model-registry revision")
        for entry in model.get("entries", ()):
            adapter = entry.get("native_adapter")
            if adapter is not None:
                if entry.get("entry") != "sequence.decode" or not entry.get("encode_context", True) or set(entry.get("contract", {}).get("inputs", {})) != {"captured_context"}:
                    fail("incompatible_style_operator", "A Style adapter must be connected to the declared owned native decoder")
                retain(adapter["operation"], adapter["contract"])
            else:
                retain(entry["operation"], entry["contract"])
    return bindings


def correction_scope(proposal, counterexamples, evidence, previous, budget):
    """Apply independently evidenced *measurement* corrections to actual fits.

    Structural corrections remain the owned creator's construction work. A
    numerical correction source uses ``asterion.style-correction/1`` and names
    exact failed prior-rule digests, fit IDs and new actual measurement plans.
    The correction changes those fitted coefficients; all other rule parameters
    remain the previously constructed values, with normal whole-file independent
    admission still required before publication.
    """
    actual = {}
    for record in evidence:
        for key in ("root", "sha256", "source_hash"):
            if record.get(key):
                actual[record[key]] = record
    documents = []
    for counterexample in counterexamples:
        source = actual.get(counterexample["source_hash"])
        native = source.get("native") if source is not None else None
        if not isinstance(native, dict) or native.get("schema") != "asterion.style-correction/1":
            return None
        if not counterexample.get("independently_reproduced") or native.get("independent") is not True or not native.get("verifierRevision"):
            fail("unverified_style_correction", "A parameter correction must retain its actual independent failing instrument")
        documents.append((counterexample["source_hash"], native))
    if not documents:
        return None
    style = deepcopy(proposal["knowledge"])
    prior = previous.get("style") if isinstance(previous, dict) else None
    if not isinstance(prior, dict):
        fail("unavailable_style_revision", "A measured correction requires the actual previous constructed native Style")
    previous_rules, proposed_rules = keyed(prior["rules"]), keyed(style["rules"])
    if set(previous_rules) != set(proposed_rules):
        fail("structural_style_correction", "A measured parameter repair cannot silently add or remove a native rule")
    if style["identity"] != prior["identity"] or style["acquisitionPolicy"] != prior["acquisitionPolicy"]:
        fail("structural_style_correction", "A measured parameter repair cannot replace the actual Style identity or its independently chosen fitting policy")
    fits = keyed(style["acquisitionPolicy"]["fits"])
    selected, plans, roots = set(), deepcopy(keyed(prior.get("measurementPlans", {}))), []
    for identity, plan in keyed(style.get("measurementPlans", {})).items():
        if identity in plans and plans[identity] != plan:
            fail("conflicting_style_measurement", "The source proposal redefines a previously retained immutable measurement plan", plan=identity)
        plans[identity] = deepcopy(plan)
    for root, document in documents:
        budget.charge(work=1)
        if document.get("styleIdentityDigest") != digest(prior["identity"]):
            fail("stale_style_correction", "An independent correction belongs to another actual Style identity")
        declared = document.get("priorRules", {})
        if not declared or any(rule not in previous_rules or digest(previous_rules[rule]) != revision for rule, revision in declared.items()):
            fail("stale_style_correction", "The actual independently failed native rule differs from its pinned source")
        requested = document.get("fits", ())
        if not requested or any(identity not in fits or fits[identity]["rule"] not in declared for identity in requested):
            fail("unbound_style_correction", "A correction must bind actual existing fitted rules under its independent witness")
        selected.update(requested)
        incoming = keyed(document.get("measurementPlans", {}))
        if not incoming or any(plan.get("fit") not in requested for plan in incoming.values()):
            fail("unobserved_style_correction", "Correcting a fitted rule requires actual newly bound source measurements")
        for identity, plan in incoming.items():
            if identity in plans and plans[identity] != plan:
                fail("conflicting_style_measurement", "A correction cannot redefine an existing immutable measurement plan", plan=identity)
            plans[identity] = deepcopy(plan)
        roots.append(root)
    # Examples are descriptor labels before materialization and semantic object
    # IDs afterward. Keep the newly resolved labels while preserving every
    # prior operative parameter; the ordinary provider rebinds their actual IDs.
    style["rules"] = {identity: {**deepcopy(rule), **({"examples": deepcopy(proposed_rules[identity]["examples"])}
        if "examples" in proposed_rules[identity] else {"examples": []})} for identity, rule in previous_rules.items()}
    style["measurementPlans"] = plans
    style["nativeCorrection"] = {"fits": sorted(selected), "evidence": roots, "previousRulesDigest": digest(previous_rules),
        "changedRules": sorted({fits[identity]["rule"] for identity in selected}), "independentReverificationRequired": True,
        "priorAcquisition": deepcopy(prior.get("nativeAcquisition"))}
    return {**proposal, "knowledge": style}
