"""Protected D07 measurement of real K02 intervention and realization results.

The allocation supplies record paths, not values for any native result. The
same ordinary K02 production supplies the full and ablated native states;
the independent observer recomputes the worked quantities from their operands.
"""
from copy import deepcopy
import math

from .contracts import OwnedFault, digest
from .ownership import MemoryOwner
from .initial_seed import pin
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer, resolve_observed
from .visual_observation import observe_regions, selection_rows
from .wp03_visual_trials import eq, exact_measure, reader, recipe, ref, step
from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY

KEY = "d07ExactFusion"
OUTPUT = "d07-independent-fusion"
LEAVES = ("feline", "crystalline", "mechanical")
TOPOLOGIES = ("serial-prism-flexures", "suspended-rhombic-lattice", "nested-curved-prism-tracks")
METRICS = {
    "three_carrier_topologies": "macro",
    "all_subsets_same_seed": "all_subsets_same_seed",
    "joint_constraint_response": "meso",
    "whole_population": "whole_population",
    "native_realization": "micro",
}
# The blind review deliberately goes through the general exact owner-review
# observer. That observer binds the encoded and independently decoded PNGs.
WORKED = {**METRICS, "blinded_integration": "higher_order_integration"}
QUANTITIES = ("three_carrier_flex_radians", "directional_stage_travel_metres", "paw_phases")
EQUATIONS = tuple("D07/" + name for name in QUANTITIES)
MECHANICS = (
    {"hingeAngles", "force", "alignedStiffness", "offAxisStiffness", "travelLimit"},
    {"rhombusAngles", "projectionCoefficients", "couplingRatio"},
    {"radius", "trackTravel"},
)

def fail(message, **details):
    raise OwnedFault("incomplete_d07_source_trace", message, **details)


def _ptr(value, *, root=False):
    if (not isinstance(value, str) or len(value) > 512 or
            (value == "" and not root) or (value and not value.startswith("/")) or
            any(part in {"", "request", "truth", "expected", "integrationEvidence", "eligibility",
                         "receipt", "summary", "active"} for part in value.split("/")[1:])):
        fail("D07 needs a direct native record selector, not an input, expected result, or producer verdict")
    return value


def _text(value):
    return isinstance(value, str) and 0 < len(value) <= 512


def _get(value, pointer):
    return exact_pointer(value, pointer)


def _numbers(value, extent):
    if (not isinstance(value, list) or len(value) != extent
            or any(type(x) not in (int, float) or not math.isfinite(x) for x in value)):
        fail("D07 physical operands must be finite actual native numbers")
    return value


def _num(value):
    return _numbers([value], 1)[0]


def _near(actual, required, tolerance):
    return math.isclose(actual, required, rel_tol=0.0, abs_tol=tolerance)


def _digest(value, budget):
    return observed_fingerprint(value, budget)


def _mechanics(branch, native, alloc, tolerance):
    fields = {name: _get(native, path) for name, path in alloc["mechanics"].items()}
    if branch == 0:
        angles = _numbers(fields["hingeAngles"], 4)
        force, a, b, limit = map(_num, (fields["force"], fields["alignedStiffness"],
                                      fields["offAxisStiffness"], fields["travelLimit"]))
        if min(a, b, limit) <= 0:
            fail("D07 stiffness or travel limit is not physical")
        pass_travel, fail_travel = force / a, force / b
        if (not all(_near(x, y, tolerance) for x, y in zip(
                    [*angles, force, a, b, limit], [.10, .12, .15, .13, 6., 120., 65., .06]))
                or not pass_travel <= limit < fail_travel):
            fail("D07 actual anisotropic stage must admit aligned travel and reject off-axis travel")
        return sum(angles), [pass_travel, fail_travel]
    if branch == 1:
        a, b = _numbers(fields["rhombusAngles"], 2)
        c, d = _numbers(fields["projectionCoefficients"], 2)
        ratio = _num(fields["couplingRatio"])
        if not all(_near(x, y, tolerance) for x, y in zip([a, b, c, d, ratio, b], [.4, -.3, .8, -.7, -.75, ratio * a])):
            fail("D07 actual lattice must retain the paired support equation")
        return a*c+b*d, None
    radius, travel = _num(fields["radius"]), _num(fields["trackTravel"])
    if not (_near(radius, .12, tolerance) and _near(travel, .06, tolerance) and radius > 0):
        fail("D07 actual carriage must retain the solved rolling contact radius and travel")
    return travel / radius, None


def _palette_trial(scope):
    """Rebuild only the path to the swatch. All sibling values are live observations."""
    trial = scope["paletteTrial"]
    if (not isinstance(trial, dict) or set(trial) != {"donor", "siblings"}
            or type(trial["donor"]) is not int or trial["donor"] not in (1, 2)):
        fail("D07 needs a different actual K02 palette donor")
    donor, siblings = trial["donor"], trial["siblings"]
    path = _ptr(scope["cases"][0]["descriptor"]["palette"])
    keys = path[1:].split("/")
    if (not isinstance(siblings, list) or not 0 < len(siblings) == len(keys) <= 32
            or any("~" in key for key in keys)):
        fail("Freeze the complete object-key route to the first native palette")
    replacement = ref("construct", f"/result/population/{donor}/native" +
                      _ptr(scope["cases"][donor]["descriptor"]["palette"]))
    for depth in reversed(range(len(keys))):
        members, key = siblings[depth], keys[depth]
        if (not isinstance(members, list) or len(members) > 4096
                or any(not _text(k) or "/" in k or "~" in k or k == key for k in members)
                or len(set(members)) != len(members)):
            fail("D07 palette siblings must be direct, nonduplicated native keys")
        parent = "/result/population/0/native/" + "".join(k + "/" for k in keys[:depth])
        replacement = {**{k: ref("construct", parent + k) for k in members}, key: replacement}
    # Do not borrow a successful integration or validation receipt for a
    # deliberately altered control. Only the pairwise distance can reject it.
    return {"requested": 4, "candidates": [
        *[ref("construct", f"/result/population/{i}") for i in range(3)],
        {"index": 3, "native": replacement}]}


def _palette_collision(state, lab, scope, pins, budget):
    with MemoryOwner(budget) as owner:
        inputs = resolve_observed(_palette_trial(scope), state["steps"], budget)
        owner.claim(inputs)
        cases = scope["cases"]
        original = lab["population"][0]["native"]
        changed = inputs["candidates"][3]["native"]
        path = cases[0]["descriptor"]["palette"]
        donor = scope["paletteTrial"]["donor"]
        other = _get(lab["population"][donor]["native"], cases[donor]["descriptor"]["palette"])
        if (not other or not _get(original, path) or _digest(other, budget) == _digest(_get(original, path), budget)
                or _get(changed, path) != other):
            fail("A same-palette duplicate cannot establish the D07 colour-only differential")
        # Replace the control swatch back in this detached input projection
        # after binding the dispatched request; require byte-semantic identity.
        request = {"method": "nativeInvoke", "operation": "methodology.population", "inputs": inputs}
        if state["steps"]["palette"]["observation"].get("requestDigest") != digest(request):
            fail("The palette measurement did not invoke the real four candidates")
        prefix, _, key = path.rpartition("/")
        _get(changed, prefix)[key] = _get(original, path)
        if _digest(changed, budget) != _digest(original, budget):
            fail("The palette control changed or omitted another native field")
    trial = _dispatch(state, "palette", "laboratory", "methodology.population", pins)["result"]
    pairs = trial.get("pairs", [])
    if (lab["validation"].get("state") != "native-predicates-satisfied"
            or trial.get("state") != "incomplete" or trial.get("accepted") is not False
            or [p["pair"] for p in pairs] != [[i,j] for i in range(4) for j in range(i+1,4)]
            or [p for p in pairs if p["pair"][1] < 3] != lab["validation"]["pairs"]):
        fail("D07 original successful three-slot metric must survive the complete six-pair comparison")
    for row in pairs:
        distance, floor = _num(row["distance"]), _num(row["minimum"])
        collision = row["pair"] == [0,3]
        if (min(distance, floor) < 0 or not row["values"]
                or any(_num(d) < 0 for d in row["values"].values())
                or (distance == 0 or distance < floor) != collision
                or row["state"] != ("native-population-collision" if collision else "distinct-under-native-metric")):
            fail("Only the true palette-only pair may fail the measured structural separation")
    if not any(f.get("code") == "native-population-collision" and f.get("pair") == [0,3]
               and f.get("witness") == pairs[2] for f in trial["failures"]):
        fail("Missing predicates or a generic population failure cannot prove palette rejection")
    return {"pair": [0,3], "distance": pairs[2]["distance"], "minimum": pairs[2]["minimum"]}


def _geometry(opened, checks, support, palette, flex, tol, budget):
    """Use the independently re-imported unedited rest pose, not declared bounds."""
    pose = opened["poses"][0]
    def face(locator):
        if (not isinstance(locator, list) or len(locator) != 3
                or any(type(k) is not int or k < 0 for k in locator)):
            fail("D07 geometry probes select an actual primitive, face and corner")
        p, triangle, corner = locator
        primitives = pose["primitives"]
        if p >= len(primitives) or corner > 2:
            fail("D07 operand missing from actual spatial output")
        part = primitives[p]
        indices, points = part["actualIndices"], part["actualPositions"]
        if part["mode"] != 4 or 3*triangle + 3 > len(indices):
            fail("D07 contact probe must select a real indexed triangle")
        tri = [_numbers(points[indices[3*triangle+(corner+j)%3]], 3) for j in range(3)]
        if math.dist(tri[0], tri[1]) <= 0:
            fail("D07 contact edge is collapsed")
        return tri, part
    def unit(v):
        length = math.hypot(*v)
        if not math.isfinite(length) or length <= 0:
            fail("D07 actual directional witness is degenerate")
        return [x/length for x in v]
    direction = lambda a,b: unit([y-x for x,y in zip(a,b)])
    dot = lambda a,b: sum(x*y for x,y in zip(a,b))
    a,b,c = [face(point)[0][0] for point in checks["backbone"]]
    measured = math.acos(max(-1., min(1., dot(direction(a,b), direction(b,c)))))
    if not _near(measured, flex, tol):
        fail("D07 solved flex does not agree with the actual exported spine")
    witnesses = []
    for j, probe in enumerate(checks["supports"]):
        budget.charge(work=64)
        (a,b,c), part = face(probe["edge"])
        axis = unit(_numbers(_get(support["principalAxes"], probe["axis"]), 3))
        alignment = abs(dot(direction(a,b), axis))
        colour = _numbers(_get(palette, probe["baseColor"]), 4)
        index = part.get("material")
        if (abs(dot(direction(a,b), direction(a,c))) >= 1. or not _near(alignment, 1., tol)
                or type(index) is not int or not 0 <= index < len(opened["materials"])
                or not all(_near(x,y,tol) for x,y in zip(opened["materials"][index]["baseColorFactor"], colour))):
            fail("D07 independent bearing direction or material does not match the solved carrier")
        witnesses.append({"support": j, "edge": probe["edge"], "alignment": alignment, "material": index})
    return {"backboneRadians": measured, "supports": witnesses,
            "mesh": _digest([[p["topologySha256"],p["posedPositionSha256"]] for p in pose["primitives"]], budget)}


def _depiction(opened, checks, extent, budget):
    # Independently enrolled visible supports and negative space, not a flag
    # from the generator. Regions cannot borrow the same pixels.
    frame, = opened["frames"]
    if [frame["width"], frame["height"]] != list(extent):
        fail("D07 independently decoded depiction has the wrong extent")
    hits = observe_regions(frame, checks, budget)
    if not all(row["paletteCriterionMet"] for row in hits.values()):
        fail("D07 actual depiction failed the protected support/silhouette probes")
    return {"regions": hits, "pixels": frame["rgbaSha256"]}


def _binding(state, key, kind, result, candidate, artifact, observed, pins, budget):
    pin = pins[kind]
    record = state["steps"][key+"-construction"]
    if (record["observation"].get("operation") != "nativeQuery" or len(record["result"]["records"]) != 1
            or any(result.get(k) != v or observed.get(k) != v or getattr(artifact,k) != v for k,v in pin.items())
            or observed.get("sha256") != artifact.sha256 or observed["size"] != artifact.size
            or result.get("published") is not False or result.get("state") != "unaccepted-candidate"):
        fail("D07 real native result, retained resource and independent re-import must agree")
    construction, = record["result"]["records"]
    payload = construction["payload"]
    handle = result["artifacts"][0]
    if (construction["id"] != result["construction"] or handle["resource"] != artifact.resource
            or handle["sha256"] != artifact.sha256 or handle["size"] != artifact.size
            or payload.get("seed") != candidate["seed"]):
        fail("D07 must reopen each actual production’s own construction and original seed")
    retained = payload["nativeConstruction"]
    received = retained["nativeConstruction"]
    if kind == "geometry":
        received = received["nativeConstruction"]
    expected = {"native": candidate["native"], "constraints": candidate["validation"],
                "integration": candidate["integrationEvidence"], "retainedBindings": candidate["bindings"]}
    if (retained.get("projection") != "owned-typed-fields/1" or not retained.get("fields")
            or retained.get("receiverAdaptation") is not False or retained.get("canonicalAuthorityChanged") is not False
            or _digest(received,budget) != _digest(expected,budget)):
        fail("D07 does not retain the exact independently selected carrier, bindings and constraints")
    return _digest(received,budget)


def _definition(scope):
    fields = {"laboratory", "leaves", "cases", "extent", "maximumBytes", "glb",
              "tolerance", "evaluator", "review", "reviewTruth", "paletteTrial"}
    if not isinstance(scope, dict) or set(scope) != fields:
        fail("D07 requires its exact separately allocated laboratory, actual carriers, readers and review")
    lab, leaves, cases = (scope[k] for k in ("laboratory", "leaves", "cases"))
    if (not isinstance(lab, dict) or set(lab) != {"inputs", "pin", "attachment"}
            or not isinstance(lab["inputs"], dict) or not isinstance(leaves, dict)
            or set(leaves) != set(LEAVES) or any(not _text(value) for value in leaves.values())
            or len(set(leaves.values())) != 3 or not isinstance(cases, list) or len(cases) != 3):
        fail("D07 must freeze the three exact concept leaves and three ordinary authored carrier allocations")
    inputs = deepcopy(lab["inputs"])
    if (inputs.get("count") != 3 or not pin(inputs.get("seed")) or
            not isinstance(inputs.get("selections"), list) or
            inputs["selections"] != [{"kind": "fixed", "value": leaves[key]} for key in LEAVES]):
        fail("D07 fixed ordered leaves and requested population of three are mandatory")
    def exact_pin(value):
        if (not isinstance(value, dict) or set(value) != {"namespace", "revision"}
                or not _text(value["namespace"]) or not pin(value["revision"])):
            fail("D07 source roles must have immutable pre-feedback namespace/revision pins")
        return value
    source_pins = {"laboratory": exact_pin(lab["pin"])}
    producer, attachment = inputs.get("producer"), lab["attachment"]
    if (not isinstance(producer, dict) or producer.get("constructionRole") != "nativeConstruction"
            or not _text(producer.get("operation")) or not producer["operation"].startswith("produce/")
            or not isinstance(producer.get("inputs"),dict)
            or not isinstance(attachment,dict) or set(attachment) != {"namespace","revision","manifestChunk","policy"}
            or any(attachment[k] != producer.get(k) for k in ("namespace","revision"))
            or not pin(attachment["manifestChunk"]) or not isinstance(attachment["policy"],dict)
            or not _text(attachment["policy"].get("activeLease"))):
        fail("D07 K02 production needs an exact host-authorized specialist attachment")
    producer.update({k: ref("attach", "/"+k) for k in ("lease","lease_epoch","generation")})
    steps = [step("attach","laboratory","clipAttach",**attachment),
             step("construct","laboratory","nativeInvoke",operation="methodology.produce",inputs=inputs,seed=inputs["seed"])]
    reader_policies, png_roles = {}, []
    for i, case in enumerate(cases):
        if (not isinstance(case, dict) or set(case) != {"topology", "descriptor", "mechanics", "phases", "support", "visual", "geometry"}
                or case["topology"] != TOPOLOGIES[i] or not isinstance(case["mechanics"], dict)
                or set(case["mechanics"]) != MECHANICS[i] or not isinstance(case["descriptor"], dict)
                or set(case["descriptor"]) != {"carrier", "incidence", "loopCount", "contactClass", "coupling", "silhouette", "palette"}
                or not isinstance(case["support"], dict)
                or set(case["support"]) != {"contactOrder", "principalAxes", "loadPaths"}):
            fail("Every D07 topology needs native structural, contact, phase, material-bearing and silhouette selectors")
        path_list = [*case["descriptor"].values(), *case["mechanics"].values(), case["phases"], *case["support"].values()]
        if len(set(_ptr(path) for path in path_list)) != len(path_list):
            fail("A single native record cannot impersonate multiple D07 operands")
        for kind, profile, suffix in (("visual", "E01", "png"), ("geometry", "E03", "glb")):
            binding = case[kind]
            if (not isinstance(binding, dict)
                    or set(binding) != {"pin", "operation", "inputs", "constructionRole", "artifact", "checks"}
                    or not _text(binding["operation"]) or not binding["operation"].startswith("produce/")
                    or not isinstance(binding["inputs"], dict) or binding["constructionRole"] != "nativeConstruction"
                    or {"nativeConstruction","seed","revision","namespace"} & set(binding["inputs"])
                    or not isinstance(binding["checks"], dict) or binding["artifact"] != "/artifacts/0"):
                fail("D07 ordinary production must deliver its original encoded result and actual native construction")
            exact_pin(binding["pin"])
            if source_pins.setdefault(kind, binding["pin"]) != binding["pin"]:
                fail("One fixed ordinary specialist file must independently realize each carrier within its medium")
            checks = binding["checks"]
            if kind == "visual":
                if set(checks) != {"supportA","supportB","gap"} or not all(isinstance(v,dict) for v in checks.values()):
                    fail("D07 requires registered independent support and negative-space depiction witnesses")
                runs = []
                for region in checks.values():
                    selection_rows(*scope["extent"], region.get("runs"))
                    runs.extend(region["runs"])
                selection_rows(*scope["extent"], sorted(runs))
                for name in ("supportA","supportB"):
                    region, gap = checks[name], checks["gap"]
                    if (len(_numbers(region["rgba16"],4)) != 4 or region["rgba16"][3] <= region["tolerance"]
                            or max(abs(a-b) for a,b in zip(region["rgba16"], _numbers(gap["rgba16"],4)))
                            <= region["tolerance"]+gap["tolerance"]):
                        fail("A flat fill cannot satisfy both support and silhouette witnesses")
            else:
                if (set(checks) != {"backbone","supports"} or not isinstance(checks["backbone"],list)
                        or len(checks["backbone"]) != 3 or not isinstance(checks["supports"],list)
                        or len(checks["supports"]) != 2 or any(not isinstance(p,dict) or set(p) != {"edge","axis","baseColor"}
                            for p in checks["supports"])):
                    fail("D07 requires actual backbone and two registered load-path material probes")
                first, second = checks["supports"]
                if (first["edge"][:2] == second["edge"][:2] or _ptr(first["axis"]) == _ptr(second["axis"])):
                    fail("D07 bearings must use separate native axes and real incident triangles")
                for p in (first,second):
                    _ptr(p["baseColor"], root=True)
            artifact = f"{kind}-{i}.{suffix}"
            defaults = ({"characterSources":[],"characterSelections":[],"nativeReferenceMode":"creative-reference"}
                        if kind=="visual" else {"referenceCameras":[],"surfaceTexture":"auto","directDepthPreset":"auto"})
            steps.append(step(f"{kind}-{i}", kind, "derivativeInvoke", operation=binding["operation"],
                seed=inputs["seed"], inputs={"nativeInputs":{},"deterministic":True,"instruction":inputs["instruction"],
                    **defaults, **binding["inputs"], binding["constructionRole"]: {
                    "native": ref("construct", f"/result/population/{i}/native"),
                    "constraints": ref("construct", f"/result/population/{i}/validation"),
                    "integration": ref("construct", f"/result/population/{i}/integrationEvidence"),
                    "retainedBindings": ref("construct", f"/result/population/{i}/bindings")},
                    "seed": ref("construct", f"/result/population/{i}/seed")},
                artifacts=[(artifact, binding["artifact"])]))
            steps.append(step(f"{kind}-{i}-construction",kind,"nativeQuery",operation="get",kind="objects",
                              id=ref(f"{kind}-{i}", "/construction")))
            if profile == "E01":
                png_roles.append(artifact)
                reader_policies[artifact] = reader(scope["extent"], scope["maximumBytes"])
            else:
                glb = scope["glb"]
                if (not isinstance(glb, dict) or glb.get("includeGeometry") is not True or not glb.get("poses")
                        or not isinstance(glb["poses"][0],dict) or not set(glb["poses"][0]) <= {"scene","weightTolerance"}):
                    fail("D07 spatial outputs require a bounded independent geometry re-import")
                reader_policies[artifact] = {**deepcopy(glb), "mediaTypes": ["model/gltf-binary"], "maximumBytes": scope["maximumBytes"]}
    if not any(all(producer.get(k) == source_pins[role][k] for k in ("namespace","revision"))
               and producer["operation"] == cases[0][role]["operation"] for role in ("visual","geometry")):
        fail("K02 must invoke one of the same frozen ordinary specialist files")
    steps.insert(2,step("palette","laboratory","nativeInvoke",operation="methodology.population",
                        inputs=_palette_trial(scope)))
    if len({binding["namespace"] for binding in source_pins.values()}) != 3:
        fail("K02, E01 and E03 must be distinct exact independently reopened files")
    tol = scope["tolerance"]
    if type(tol) not in (int, float) or not math.isfinite(tol) or not 0 < tol <= .002:
        fail("D07 tolerance must remain inside the preregistered numerical precision")
    evaluator = scope["evaluator"]
    if not isinstance(evaluator, dict) or set(evaluator) != {"export_policy", "max_input_bytes", "maximum_elements"}:
        fail("D07 requires bounded independently signed instrumentation")
    instruments = {gate: exact_measure("D07/" + facet, "/conventional/" + OUTPUT, [eq("/" + facet, True)], **evaluator)
                   for facet, gate in METRICS.items()}
    review = deepcopy(scope["review"])
    if not isinstance(review, dict) or set(review) != {"namespace", "keys", "role", "criterion"} or not isinstance(scope["reviewTruth"], dict):
        fail("D07 artistic quality must go to the separately enrolled blinded reviewer")
    from .independent_metrics import compile_instrument
    metric = "D07/blinded_integration"
    review_spec = {"schema": "asterion.independent-measurement/1", "metric": metric, "measure": "owner-review",
        "kind": "exact", "actual": "", "truth": "/D07Review", "maximumElements": evaluator["maximum_elements"],
        "maximumChecks": 3, "maximumLoss": 0, "reviewerNamespace": review["namespace"], "reviewerKeys": review["keys"],
        "reviewerRole": review["role"], "reviewCriterion": review["criterion"], "requireBlinded": True,
        "requireNativeInspection": False, "d25BlindPngRoles": png_roles,
        "observationScope": "Independently retained D07 three-carrier artistic comparison"}
    descriptor = {"operation": "evaluation.measure/" + metric, "specification": review_spec,
                  "export_policy": deepcopy(evaluator["export_policy"]), "max_input_bytes": evaluator["max_input_bytes"]}
    compile_instrument(descriptor)
    instruments[WORKED["blinded_integration"]] = descriptor
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    equations = compile_worked_fixture("D07", **evaluator, maximum_checks=4,
        selectors={name: "/conventional/" + OUTPUT + "/" + name for name in QUANTITIES},
        tolerances={name: tol for name in QUANTITIES})
    instruments.update({row["specification"]["metric"]: row for row in equations["independent_measurements"]})
    return {"fixture": "D07", "request": {KEY: deepcopy(scope),
            "experiments": {"candidate": recipe(steps, tuple(source_pins))},
            "outputObservations": {"candidate": reader_policies}},
            "truth": {"D07Review": deepcopy(scope["reviewTruth"]), **equations["protectedTruth"]},
            "instruments": instruments, "workedObservations": dict(WORKED)}, source_pins


def prepare(scope):
    return _definition(scope)[0]


def seal(scope, *, identity, evidence, independent_group, stratum, instrument_pins,
         verified_instruments, annex_clauses, budget):
    # Numeric equations must be enrolled alongside the protected behavioral
    # checks, not incorrectly declared as additional G03 observables.
    from .wp04_instrument_enrollment import seal_trial_request
    trial = prepare(scope)
    if (not all(_text(v) for v in (identity,evidence,independent_group,stratum))
            or set(instrument_pins) != set(trial["instruments"])):
        fail("D07 needs all three independent equations and every behavioral instrument")
    request = seal_trial_request(trial["request"], list(trial["instruments"].values()),
        instruments=verified_instruments, bindings=instrument_pins, budget=budget)
    core = dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="K02")
    frozen = dict(core, gate="G03", fixtures=["D07"], observables=sorted(WORKED.values()),
        workedEquations=list(EQUATIONS), workedObservations={"D07":dict(WORKED)}, annexClauses=list(annex_clauses),
        instruments=deepcopy(instrument_pins), requestDigest=_digest(request,budget), truthDigest=_digest(trial["truth"],budget))
    verify(request,trial["truth"],frozen,budget)
    return {"frozenTask": frozen, "executionTask": dict(core,request=request,truth=trial["truth"])}


def verify(request, truth, frozen, budget):
    if "D07" not in frozen.get("fixtures", ()):
        if KEY in request:
            fail("Unrelated trial cannot borrow D07's exact protected mechanism")
        return
    scope = request.get(KEY)
    expected, pins = _definition(scope)
    proof, instruments = request.get(TRIAL_ENROLLMENT_KEY), frozen.get("instruments", {})
    descriptors = expected["instruments"]
    if (frozen.get("profile") != "K02" or frozen.get("gate") != "G03"
            or frozen.get("workedObservations", {}).get("D07") != WORKED
            or frozen.get("workedEquations") != list(EQUATIONS) or set(frozen.get("observables", ())) != set(WORKED.values())
            or truth != expected["truth"] or set(request) != set(expected["request"]) | {TRIAL_ENROLLMENT_KEY}
            or any(request[key] != value for key, value in expected["request"].items())
            or set(instruments) != set(descriptors) or not isinstance(proof, dict)
            or set(proof) != {desc["specification"]["metric"] for desc in descriptors.values()}):
        fail("D07 cannot substitute a narrower producer, measurement, artifact scope or review")
    for gate, desc in descriptors.items():
        metric = desc["specification"]["metric"]
        if (instruments[gate].get("identity") != metric or instruments[gate].get("kind") != "exact"
                or proof[metric].get("descriptorSha256") != _digest(desc, budget)):
            fail("D07 independent instrument changed after freeze")
    return {"scope": scope, "pins": pins, "experiment": digest(expected["request"]["experiments"]["candidate"])}


def _dispatch(native, key, role, operation, pins, method="nativeInvoke"):
    row = native["steps"][key]
    observation = row.get("observation", {})
    if (observation.get("actualNativeDispatch") is not True
            or observation.get("nativeRequestMethod") != method
            or observation.get("nativeOperation") != operation
            or observation.get("sourceNamespace") != pins[role]["namespace"]
            or observation.get("sourceRevision") != pins[role]["revision"]):
        fail("D07 retained result is not the actual frozen ordinary file invocation", step=key)
    return row["result"]


def _structure(native, case, budget):
    descriptor = {k: _get(native, path) for k,path in case["descriptor"].items()}
    if (not isinstance(descriptor["incidence"], (dict,list)) or not descriptor["incidence"]
            or type(descriptor["loopCount"]) is not int or descriptor["loopCount"] < 0
            or not descriptor["coupling"] or not descriptor["silhouette"]):
        fail("D07 carrier identity alone does not describe real typed incidence, coupling and silhouette")
    return _digest({key:value for key,value in descriptor.items() if key not in {"carrier","palette"}}, budget), descriptor


def observe(outcome, records, allocation, budget):
    scope, pins = allocation["scope"], allocation["pins"]
    state = outcome.native_state
    if (outcome.profile != "K02" or state.get("experiment") != allocation["experiment"]
            or set(state.get("files", ())) != set(pins)
            or any(state["files"][role] != {**pins[role], "profile": p}
                   for role, p in (("laboratory","K02"),("visual","E01"),("geometry","E03")))
            or state.get("receiverUnchanged") is not True):
        fail("D07 requires real K02, E01 and E03 ordinary untouched receivers")
    lab = _dispatch(state, "construct", "laboratory", "methodology.produce", pins)["result"]
    if (lab.get("state") != "constructed-native-population" or len(lab.get("population", ())) != 3
            or len(lab.get("outputs", ())) != 3 or lab.get("receiverModified") is not False):
        fail("D07 requires the whole actual successful unadapted K02 population")
    leaves = [scope["leaves"][key] for key in LEAVES]
    collision = _palette_collision(state, lab, scope, pins, budget)
    structural, realizations = set(), []
    native_models, native_pngs = set(), set()
    for i, (candidate, case) in enumerate(zip(lab["population"], scope["cases"])):
        budget.charge(work=1)
        bindings = candidate.get("bindings", ())
        if [row.get("identity") for row in bindings] != leaves:
            fail("D07 candidate did not retain the exact three actual concept selections")
        full = candidate.get("native")
        signature, descriptor = _structure(full, case, budget)
        support = {k:_get(full, path) for k,path in case["support"].items()}
        if (signature in structural or descriptor["carrier"] != case["topology"]
                or not isinstance(support["loadPaths"], list) or len(support["loadPaths"]) < 2
                or len({_digest(path,budget) for path in support["loadPaths"]}) < 2
                or not support["contactOrder"] or not support["principalAxes"]):
            fail("D07 requires three noncosmetic macro carriers with actual distinct jointly loaded support")
        structural.add(signature)
        tol = scope["tolerance"]
        flex, travels = _mechanics(i, full, case, tol)
        if not .35 <= flex <= .65 or not _near(flex, (.50, .53, .50)[i], tol):
            fail("D07 actual solved backbone violates the independently recomputed flex requirements")
        phases = _numbers(_get(full, case["phases"]), 4)
        if not all(_near(a,b,tol) for a,b in zip(phases, (0.,.5,.75,.25))):
            fail("D07 actual load events do not retain the phased paw ordering")
        integration = candidate.get("integrationEvidence", {})
        rows = integration.get("counterfactuals", ())
        seed = candidate.get("seed")
        if (not isinstance(seed,dict) or seed.get("seed") != scope["laboratory"]["inputs"]["seed"]
                or integration.get("allSubsetsResolved") is not True or
                [row.get("mask") for row in rows] != list(range(8))):
            fail("D07 requires all eight actual same-seed native constructions")
        for mask, row in enumerate(rows):
            budget.charge(work=1)
            if (row.get("seed") != seed or not row.get("receipt") or row.get("state") != "constructed"
                    or row.get("active") != [value for idx,value in enumerate(leaves) if mask & (1<<idx)]):
                fail("D07 intervention failed or changed the frozen seed, mask or leaf identities")
            if mask == 7:
                if row.get("native") != full:
                    fail("D07 complete interaction must be the original independently realized candidate")
            elif _structure(row.get("native"),case,budget)[0] == signature:
                fail("D07 a proper same-seed subset preserved the full worked formal structure", mask=mask)
        measures = {"carrier": case["topology"], "signature": signature, "flex": flex, "travel": travels, "phases": phases}
        for kind, suffix, seen in (("visual","png",native_pngs),("geometry","glb",native_models)):
            binding = case[kind]
            result = _dispatch(state, f"{kind}-{i}", kind, binding["operation"], pins, "derivativeInvoke")
            artifact_id = f"{kind}-{i}.{suffix}"
            artifact, opened = outcome.outputs.get(artifact_id), records.get(artifact_id, {}).get("decoded", {})
            target_mime = "image/png" if kind == "visual" else "model/gltf-binary"
            if artifact is None or artifact.media_type != target_mime:
                fail("D07 retained realization was absent, the wrong format, or reused in another slot")
            if kind == "geometry" and (opened.get("decoder") != "asterion.independent-glb/1" or not opened.get("poses") or not opened.get("materials")):
                fail("D07 must independently reopen real editable geometry and material state")
            if kind == "visual" and (not opened.get("decoder") or len(opened.get("frames", ())) != 1):
                fail("D07 must independently decode each retained PNG")
            received = _binding(state,f"{kind}-{i}",kind,result,candidate,artifact,records[artifact_id],pins,budget)
            measured = (_geometry(opened,binding["checks"],support,descriptor["palette"],flex,tol,budget)
                        if kind=="geometry" else _depiction(opened,binding["checks"],scope["extent"],budget))
            identity = measured["mesh" if kind=="geometry" else "pixels"]
            if identity in seen:
                fail("D07 changing a file wrapper or material alone cannot fill another carrier slot")
            seen.add(identity)
            measures[kind] = {"measured": measured, "construction": received, "artifact": artifact.sha256}
        realizations.append(measures)
    return {**{key: True for key in METRICS}, "carrierCount": len(structural), "actualProperSubsets": 21,
            "paletteRejection": collision, "realizations": realizations,
            "three_carrier_flex_radians": [r["geometry"]["measured"]["backboneRadians"] for r in realizations],
            "directional_stage_travel_metres": realizations[0]["travel"], "paw_phases": realizations[0]["phases"]}

# G03's held-out nonphysical arm and G15 use the existing D25 lattice,
# ordinary K02 producer and blinded owner observer, not a second generator.
_D25_FACTORS = ("botanical", "celestial", "ceremonial")
_D25_SLOTS = {"G03": ("nonphysical_integration", "withheld_tuples", "higher_order_integration"),
              "G15": ("nonphysical_fusion", "all_population_scales", "independent_artistic_comparison")}
_D25_WORKED = {"nonphysical_joint_form": "nonphysical_fusion", "all_subsets_same_seed": "nonphysical_fusion",
               "unequal_expression": "all_population_scales", "whole_population": "all_population_scales",
               "blinded_integration": "independent_artistic_comparison", "actual_specialist_realization": "nonphysical_fusion",
               "canonical_taxonomy_unchanged": "all_population_scales"}
D25_OUTPUT = "d25-protected-form"


def _d25_require(condition, detail):
    if not condition:
        raise OwnedFault("incomplete_d25_source_trace", detail)


def _d25_partition(scope, leaves, review):
    # Exposure rows belong to the independent allocator, not the K02
    # request. Check the actual tuple as an unordered subset (including
    # supersets), family holdout, sibling groups and exact original reuse.
    split = scope["partition"]
    _d25_require(set(split["files"]) == {"laboratory", "visual"} and split["tuple"] == leaves
                 and split["heldFamily"] in split["families"].values()
                 and set(split["families"]) == set(leaves) and all(map(_text, split["families"].values()))
                 and pin(split["original"]) and review["reviewPolicy"]["d25PartitionDigest"] == digest(split),
                 "Blind review must freeze the independent family/tuple split for both actual closures")
    for owner in split["files"].values():
        _d25_require(pin(owner["closureDigest"]) and pin(owner["signedManifestChunk"])
                     and isinstance(owner["fit"], list) and len(owner["fit"]) <= scope["evaluator"]["maximum_elements"],
                     "Each held-out roster must bind its actual file revision and bounded fit exposure")
        for row in owner["fit"]:
            _d25_require(pin(row["sha256"]) and row["sha256"] not in (split["original"], review["evidence"])
                         and _text(row["group"]) and row["group"] != review["independentGroup"]
                         and _text(row["evidence"]) and row["evidence"] != review["evidence"]
                         and all(isinstance(row[k], list) and all(map(_text, row[k])) for k in ("concepts", "families"))
                         and split["heldFamily"] not in row["families"]
                         and not any(split["families"].get(c) == split["heldFamily"] for c in row["concepts"])
                         and not set(leaves) <= set(row["concepts"]),
                         "A fitting exposure contains the held family, tuple, source bytes or source group")


def prepare_d25(scope, gate):
    """Bind D25's actual fixed triad, plus two matched G03 negative controls."""
    from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
    from .independent_metrics import compile_instrument
    lattice, measured, blind = _D25_SLOTS[gate]
    formal, ornament, args = scope["formal"], scope["ornament"], scope["evaluator"]
    lab, review, trust = scope["laboratory"], scope["reviewTruth"], scope["review"]
    inputs = deepcopy(lab["inputs"])
    attachment, producer = lab["attachment"], inputs["producer"]
    leaves = [formal[k]["identity"] for k in _D25_FACTORS]
    roles = formal["pngRoles"]
    _d25_require(inputs["count"] == 3 and pin(inputs["seed"]) and inputs["selections"] ==
                 [{"kind": "fixed", "value": leaf} for leaf in leaves] and
                 producer["constructionRole"] == "nativeConstruction" and producer["operation"].startswith("produce/")
                 and all(producer[k] == attachment[k] for k in ("namespace", "revision"))
                 and _text(attachment["policy"]["activeLease"]) and pin(attachment["manifestChunk"])
                 and all(pin(source["revision"]) and _text(source["namespace"]) for source in (lab["pin"], producer))
                 and lab["pin"]["namespace"] != producer["namespace"]
                 and not {"nativeConstruction", "seed", "revision", "instruction"}.intersection(producer["inputs"]),
                 "Ordinary immutable K02 and E01 must use the same fixed three factors and authorized realization")
    _d25_require(set(ornament) == {"path", "minimumChange"} and _num(ornament["minimumChange"]) > 0
                 and len({_ptr(p["path"]) for p in [*(formal[k] for k in _D25_FACTORS), ornament]}) == 4
                 and not set(ornament["path"].split("/")) & {"palette", "color", "colour", "seed", "controls", "bindings"},
                 "The independent micro probe must address actual ornament geometry, not colour or a factor role")
    producer.update({k: ref("attach", "/" + k) for k in ("lease", "lease_epoch", "generation")})
    steps = [step("attach", "laboratory", "clipAttach", **attachment),
             step("construct", "laboratory", "nativeInvoke", operation="methodology.produce", inputs=inputs, seed=inputs["seed"])]
    def inline(role, prefix):
        return {"id": role, "kind": "inline-codec", "pointer": prefix + "/artifacts/0",
                "maximumBytes": scope["maximumBytes"], "mediaTypes": ["image/png"]}
    steps[1]["artifacts"] = [inline(role, f"/result/outputs/{i}/production/result") for i, role in enumerate(roles)]
    controls = []
    if gate == "G03":
        _d25_partition(scope, leaves, review)
        # Use the same instruction, E01 and candidate stream. Controls have
        # no borrowed full-design predicates, integration or passing receipts.
        controls = scope["controlRoles"]
        _d25_require(isinstance(controls, list) and len(controls) == 2 and all(map(_text, controls)),
                     "Independently allocate two neutral blind comparison positions")
        base = "/result/population/0"
        def ablation(mask, subpath=""):
            return ref("construct", base + f"/integrationEvidence/counterfactuals/{mask}/native" + subpath)
        for key, role, native in (("decoration", controls[0], {"base": ablation(0), "ornament": ablation(7, ornament["path"])}),
                                  ("juxtaposed", controls[1], {"independentForms": [ablation(i) for i in (1, 2, 4)]})):
            call = step(key, "visual", "nativeInvoke", operation=producer["operation"], seed=inputs["seed"],
                        inputs={**producer["inputs"], "instruction": inputs["instruction"], "revision": producer["revision"],
                                "seed": ref("construct", base + "/seed"), "nativeConstruction": {"native": native}})
            call["artifacts"] = [inline(role, "/result")]
            steps.append(call)
    ids = roles + controls
    policy, metric = review["reviewPolicy"], gate + "/D25/" + blind
    _d25_require(len(set(ids)) == len(ids) and D25_OUTPUT not in ids and policy["d25BlindPngRoles"] == roles
                 and sorted(policy["requiredArtifactIds"]) == sorted(ids) and policy["blinded"] is True
                 and policy["requireNativeInspection"] is False and review["metric"] == metric and pin(review["policyDigest"])
                 and all(_text(review[k]) and review[k] == policy[k] for k in ("task", "evidence", "independentGroup", "metric"))
                 and trust["namespace"] not in (lab["pin"]["namespace"], producer["namespace"])
                 and any(c["id"] == trust["criterion"] and c["kind"] == "approval" for c in policy["criteria"]),
                 "The signed blinded comparison must concern these exact actual images, including both allocated controls")
    equations = numerical_references("D25")
    selectors = {name: {"population": "/native_state/steps/construct/result/result/population", "formal": formal}
                 for name in equations}
    compiled = compile_worked_fixture("D25", selectors=selectors, tolerances=dict.fromkeys(equations, 0),
                                      maximum_checks=39, **args)
    instruments = {row["specification"]["metric"]: row for row in compiled["independent_measurements"]} if gate == "G15" else {}
    intervention = deepcopy(compiled["independent_measurements"][0])
    intervention["specification"]["metric"] = gate + "/D25/" + lattice
    intervention["operation"] = "evaluation.measure/" + intervention["specification"]["metric"]
    instruments[lattice] = intervention
    checks = [eq("/actualPairs", 3), eq("/separatedCarriers", 3), eq("/observedScales", ["macro", "meso", "micro"]),
              eq("/unchangedClosures", 2), eq("/decodedImages", len(ids))]
    if controls:
        checks += [eq("/heldOutClosures", 2), eq("/negativeControls", 2)]
    instruments[measured] = exact_measure(gate + "/D25/" + measured, "/conventional/" + D25_OUTPUT, checks, **args)
    instruments[blind] = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(args["export_policy"]),
        "max_input_bytes": args["max_input_bytes"], "specification": {"schema": "asterion.independent-measurement/1",
        "metric": metric, "measure": "owner-review", "kind": "exact", "maximumLoss": 0, "actual": "", "truth": "/D25Review",
        "maximumElements": args["maximum_elements"], "maximumChecks": len(ids), "d25BlindPngRoles": roles,
        "requireBlinded": True, "requireNativeInspection": False, "reviewerRole": policy["reviewerRole"],
        "reviewerNamespace": trust["namespace"], "reviewerKeys": trust["keys"], "reviewCriterion": trust["criterion"],
        "observationScope": "Blinded higher-order artistic integration and whole-population differentiation of actual D25 outputs"}}
    compile_instrument(instruments[blind])
    return {"fixture": "D25" if gate == "G15" else None, "instruments": instruments,
            "request": {"experiments": {"candidate": recipe(steps, ("laboratory", "visual"))},
                        "outputObservations": {"candidate": {key: reader(scope["extent"], scope["maximumBytes"]) for key in ids}}},
            "truth": {**compiled["protectedTruth"], "D25Scope": deepcopy(scope), "D25Review": deepcopy(review)}}

def seal_d25(scope, gate, *, instruments, stratum, annex_clauses, budget):
    from .wp04_instrument_enrollment import seal_trial_request
    trial = prepare_d25(scope, gate)
    review = trial["truth"]["D25Review"]
    bindings = {}
    for slot, descriptor in trial["instruments"].items():
        metric = descriptor["specification"]["metric"]
        live = instruments[metric]
        if descriptor["specification"]["measure"] == "owner-review":
            _d25_require(live.review_source is not None, "Protected human judgment cannot be replaced with embedded truth")
        bindings[slot] = dict(identity=metric, owner=live.owner, revision=live.revision, kind="exact")
    request = seal_trial_request(trial["request"], list(trial["instruments"].values()), instruments=instruments,
                                 bindings=bindings, budget=budget)
    core = dict(identity=review["task"], evidence=review["evidence"], independent_group=review["independentGroup"],
                stratum=stratum, profile="K02")
    frozen = dict(core, gate=gate, observables=list(_D25_SLOTS[gate]), fixtures=["D25"] if trial["fixture"] else [],
                  workedObservations={"D25": dict(_D25_WORKED)} if trial["fixture"] else {},
                  workedEquations=sorted(set(bindings) - set(_D25_SLOTS[gate])), annexClauses=list(annex_clauses),
                  instruments=bindings, requestDigest=_digest(request, budget), truthDigest=_digest(trial["truth"], budget))
    freeze_d25(request, trial["truth"], frozen, budget)
    return {"frozenTask": frozen, "executionTask": dict(core, request=request, truth=trial["truth"])}


def freeze_d25(request, truth, frozen, budget):
    from .conformance import reserved
    from .ownership import inventory
    gate, observed = frozen.get("gate"), set(frozen.get("observables", ()))
    if not ("D25" in frozen.get("fixtures", ()) or "D25Scope" in truth
            or gate == "G03" and observed.intersection(_D25_SLOTS["G03"][:2])
            or gate == "G15" and observed.intersection(_D25_SLOTS["G15"])):
        return None
    scope = truth.get("D25Scope")
    _d25_require(isinstance(scope, dict) and gate in _D25_SLOTS and frozen["profile"] == "K02"
                 and observed == set(_D25_SLOTS[gate]), "Ordinary nonphysical acceptance cannot use a generic gate task")
    with reserved(budget, 8 * sum(inventory((request, truth)).values()) + (2 << 20)):
        budget.charge(work=sum(inventory(truth).values()))
        trial = prepare_d25(scope, gate)
        review = truth["D25Review"]
        expected = trial["instruments"]
        proof = request.get(TRIAL_ENROLLMENT_KEY)
        _d25_require((review["task"], review["evidence"], review["independentGroup"]) ==
                     (frozen["identity"], frozen["evidence"], frozen["independent_group"])
                     and frozen["fixtures"] == (["D25"] if trial["fixture"] else [])
                     and frozen["workedObservations"] == ({"D25": _D25_WORKED} if trial["fixture"] else {})
                     and set(frozen["workedEquations"]) == set(expected) - observed
                     and set(frozen["instruments"]) == set(expected) and truth == trial["truth"]
                     and isinstance(proof, dict) and request == {**trial["request"], TRIAL_ENROLLMENT_KEY: proof},
                     "D25 cannot omit an intervention, withheld control, artist comparison or original production")
        for slot, desc in expected.items():
            metric = desc["specification"]["metric"]
            binding = frozen["instruments"][slot]
            _d25_require(binding["identity"] == metric and binding["kind"] == "exact"
                         and proof[metric]["descriptorSha256"] == _digest(desc, budget),
                         "D25 needs the independently reopened exact gate predicate")
    return scope, request["experiments"]["candidate"], gate


def observe_d25(outcome, records, allocation, budget):
    """Independent readback of actual form at all scales, without a physical gate."""
    scope, experiment, gate = allocation
    lab, formal = scope["laboratory"], scope["formal"]
    producer = lab["inputs"]["producer"]
    pins = {"laboratory": lab["pin"], "visual": {k: producer[k] for k in ("namespace", "revision")}}
    state, steps = outcome.native_state, outcome.native_state["steps"]
    controls = scope["controlRoles"] if gate == "G03" else []
    ids = formal["pngRoles"] + controls
    _d25_require(outcome.profile == "K02" and state["experiment"] == digest(experiment)
                 and state["receiverUnchanged"] is True and state["receiversBefore"] == state["receiversAfter"]
                 and set(state["receiversBefore"]) == set(state["files"]) == set(pins)
                 and set(steps) == {s["id"] for s in experiment["steps"]} and set(outcome.outputs) == set(ids),
                 "The actual K02 and E01 receivers, typed operations and blinded PNG roster must all match")
    for role, profile in (("laboratory", "K02"), ("visual", "E01")):
        before = state["receiversBefore"][role]
        _d25_require(state["files"][role] == {**pins[role], "profile": profile}
                     and before["authority"] == "authorized-for-observation" and before["materialized"] is True
                     and all(before[k] == v for k, v in pins[role].items())
                     and (not controls or all(before[k] == scope["partition"]["files"][role][k]
                                              for k in ("closureDigest", "signedManifestChunk"))),
                     "Actual immutable file differs from the one admitted by the independent split")
    clip = steps["attach"]["result"]
    _d25_require(steps["attach"]["observation"]["operation"] == "clipAttach" and clip["attached"] is True
                 and clip["receiverUnchanged"] is True and clip["recipient"] == pins["laboratory"]
                 and clip["lease"] == lab["attachment"]["policy"]["activeLease"]
                 and state["receiversBefore"]["visual"]["signedManifestChunk"] == lab["attachment"]["manifestChunk"]
                 and all(clip[k] == v for k,v in pins["visual"].items()),
                 "K02 must use the independently admitted ordinary visual lease, with no receiver adaptation")
    body = _dispatch(state, "construct", "laboratory", "methodology.produce", pins)["result"]
    population = body["population"]
    _d25_require(body["state"] == "constructed-native-population" and len(population) == len(body["outputs"]) == 3
                 and body["receiverModified"] is False and body["journal"][0]["result"]["taxonomyUnchanged"] is True,
                 "All three actual K02 realizations must preserve the immutable taxonomy and controls")
    probes = [formal[k] for k in _D25_FACTORS] + [scope["ornament"]]
    def coordinates(native, probe):
        values = _get(native, probe["path"])
        _d25_require(isinstance(values, list), "A native form probe must select actual coordinates")
        def flatten(row, depth=0):
            budget.charge(work=1)
            _d25_require(depth <= 128, "Native contour exceeds admissible probe depth")
            if isinstance(row, list):
                for child in row:
                    yield from flatten(child, depth + 1)
            else:
                yield _num(row)
        numbers = []
        for value in flatten(values):
            _d25_require(len(numbers) < scope["evaluator"]["maximum_elements"], "Protected form probe exceeds grant")
            numbers.append(value)
        _d25_require(len(numbers) >= 2, "Independent local contour, phase, progression or ornament coordinates missing")
        return numbers
    actual, pixels, pairs, effects = [], set(), [], []
    for i, role in enumerate(ids):
        frame, = records[role]["decoded"]["frames"]
        _d25_require([frame["width"], frame["height"]] == scope["extent"] and pin(frame["rgbaSha256"])
                     and frame["rgbaSha256"] not in pixels, "Re-encoded duplicates cannot be compared as independent controls")
        pixels.add(frame["rgbaSha256"])
        if i < 3:
            candidate = population[i]
            rows = candidate["integrationEvidence"]["counterfactuals"]
            _d25_require([row["identity"] for row in candidate["bindings"]] == [p["identity"] for p in probes[:3]]
                         and candidate["seed"]["seed"] == lab["inputs"]["seed"] and len(rows) == 8
                         and (not controls or i != 0 or all(rows[k]["state"] == "constructed" and rows[k]["native"]
                                                      for k in (0,1,2,4))),
                         "Retain the exact held-out tuple and original random stream")
            current = [coordinates(candidate["native"], probe) for probe in probes]
            actual.append(current)
            # Amounts are independent per role; no equality-of-expression gate.
            removed = [coordinates(rows[7 ^ (1 << j)]["native"], probe) for j, probe in enumerate(probes[:3])]
            effects.append([max(abs(x-y) for x, y in zip(current[j], points, strict=True))
                            for j, points in enumerate(removed)])
            production = body["outputs"][i]["production"]
            _d25_require(all(production[k] == v for k, v in pins["visual"].items()), "Unenrolled specialist realization")
            result, seed = production["result"], candidate["seed"]
            design = {"native": candidate["native"], "constraints": candidate["validation"],
                      "integration": candidate["integrationEvidence"], "retainedBindings": candidate["bindings"]}
        else:
            arm = experiment["steps"][2 + i - len(population)]
            key = arm["id"]
            result = _dispatch(state, key, "visual", producer["operation"], pins)["result"]
            with MemoryOwner(budget) as owner:
                call = resolve_observed(arm["request"], steps, budget)
                owner.claim(call)
                _d25_require(steps[key]["observation"]["requestDigest"] == digest(call),
                             "The negative controls must actually render the observed empty/singleton native constructions")
                design = call["inputs"]["nativeConstruction"]
                seed = population[0]["seed"]
                _d25_require(_digest(result["objects"][1]["payload"]["nativeConstruction"]["nativeConstruction"], budget)
                             == _digest(design, budget), "A control's actual received native state was substituted")
            del call
            design = None
        record = result["objects"][1]
        retained = record["payload"]["nativeConstruction"]
        received = retained["nativeConstruction"]
        _d25_require(result["construction"] == record["id"] == result["artifacts"][0]["construction"]
                     and result["artifacts"][0]["sha256"] == records[role]["sha256"] == outcome.outputs[role].sha256
                     and record["payload"]["seed"] == seed and retained["projection"] == "owned-typed-fields/1"
                     and retained["receiverAdaptation"] is False and retained["canonicalAuthorityChanged"] is False
                     and retained["fields"] and (design is None or all(_digest(received[k], budget) == _digest(v, budget)
                                                                       for k,v in design.items())),
                     "Reopened E01 output did not consume this exact design, seed and dependent operative state")
    for i,j in ((0,1), (0,2), (1,2)):
        changes = [max(abs(x-y) for x,y in zip(a,b,strict=True)) for a,b in zip(actual[i], actual[j], strict=True)]
        _d25_require(all(map(math.isfinite, changes)), "Nonfinite independent population distance")
        pairs.append(changes)
    separated = sum(row[0] >= probes[0]["minimumChange"] for row in pairs)
    _d25_require(separated == 3 and all(any(row[k] >= probes[k]["minimumChange"] for row in pairs) for k in (1,2,3))
                 and all(math.isfinite(d) and d >= probes[j]["minimumChange"] for effect in effects for j,d in enumerate(effect)),
                 "Surface decoration alone, collapsed scale coverage or a missing removal response cannot discharge D25")
    return {"actualPairs": len(pairs), "separatedCarriers": separated, "pairDistances": pairs, "removalEffects": effects,
            "observedScales": ["macro", "meso", "micro"], "decodedImages": len(pixels), "unchangedClosures": len(pins),
            "heldOutClosures": len(pins) if controls else 0, "negativeControls": len(controls)}
