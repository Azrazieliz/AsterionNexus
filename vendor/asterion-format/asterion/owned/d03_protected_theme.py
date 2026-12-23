"""Protected ordinary D03 authoring and independent exact measurement binding."""
from copy import deepcopy
import math

from .checkpoint19_worked_fixtures import numerical_references
from .contracts import OwnedFault
from .initial_seed import pin
from .native_evaluation import observed_fingerprint
from .wp03_visual_trials import actual_selector, d03_instruments, d03_theme_trial, freeze_visual_task, exact_measure, truth_check
from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY, seal_trial_request

KEY = "d03ExactThemeTrace"
OBSERVABLES = {
    "role_binding": "intended_interaction", "contact_ik": "hard_relations",
    "visibility_ray": "camera_intervention", "lighting_occluder_branch": "lighting_intervention",
    "complete_versions": "every_version", "actual_render": "unfamiliar_dimensions",
}
EQUATIONS = {
    "horizontal_projection": ("perspective-normalized-x", 2, {"frontal"}),
    "contact_corrections_metres": ("difference", 2, {"frontal", "repaired"}),
    "key_fill_ratio": ("ratio", 1, {"frontal", "repaired"}),
}


def fail(message):
    raise OwnedFault("incomplete_d03_source_trace", message)


def _definition(scope):
    if (not isinstance(scope, dict) or set(scope) != {"recipe", "geometric", "instruments", "relocation"}
            or not all(isinstance(scope[k], dict) for k in scope)
            or set(scope["geometric"]) != set(EQUATIONS)):
        fail("D03 requires exact independent trace arguments and numeric component authority")
    config = scope["recipe"]
    if (not pin(config.get("seed")) or config.get("independent_roles") is None or not isinstance(config.get("sides"), list)
            or len(config["sides"]) != 2 or any(not isinstance(side, dict) for side in config["sides"])
            or config["sides"][0].get("version") == config["sides"][1].get("version")):
        fail("D03 needs independent role truth and two separately selected complete Theme versions")
    truth_roles = config["independent_roles"]
    regions = config.get("regions")
    policy = scope["instruments"]
    if (not isinstance(truth_roles, dict) or set(truth_roles) != set(policy.get("role_paths", {}))
            or set(policy.get("tolerances", ())) != set(EQUATIONS)
            or not isinstance(regions, dict)
            or set(regions) != set(policy.get("regions", ()))
            or list(config.get("extent", ())) != list(policy.get("extent", ()))):
        fail("D03 exact roles and conventional measurement canvas must be frozen together")
    # Keep the six concrete ordinary independent checks. The existing
    # worked constructor accepts exact numeric projections from actual
    # scene operands rather than copying producer-reported numbers.
    authored = d03_theme_trial(**config)
    spec_args = {**policy, "selectors": scope["geometric"]}
    for name, (operation, length, stages) in EQUATIONS.items():
        components = scope["geometric"][name]
        if (not isinstance(components, list) or len(components) != length
                or any(not isinstance(c, dict) or set(c) != {"operation", "pointers"}
                       or c["operation"] != operation or not isinstance(c["pointers"], list) for c in components)):
            fail("D03 expected numerical equations require actual independently scoped operands")
        prefixes = ("/result/native/", "/result/realization/", "/result/construction/", "/result/verification/")
        for component in components:
            for pointer in component["pointers"]:
                actual_selector(pointer, steps=stages)
                if not any(mark in pointer for mark in prefixes):
                    fail("D03 numerical operands must belong to actual reopened native geometric/light state")
    relocation = scope["relocation"]
    if (set(relocation) != {"object", "referenceDepth", "blockedDepth", "repairedDepth", "selectors"}
            or not isinstance(relocation["object"], str) or not relocation["object"]
            or not isinstance(relocation["selectors"], dict)
            or set(relocation["selectors"]) != {"blockedObject", "repairedObject", "blockedDepth", "repairedDepth"}):
        fail("D03 needs independent same-partition identity and allowed depth-plane alternatives")
    origin, blocked, repaired = (relocation[k] for k in ("referenceDepth", "blockedDepth", "repairedDepth"))
    if (not all(type(n) in (float, int) and math.isfinite(n) for n in (origin, blocked, repaired))
            or not (blocked < origin < repaired or repaired < origin < blocked)):
        fail("The frozen D03 alternate partition placement must cross its declared independent reference plane")
    relocation_checks = []
    for field in ("blockedObject", "repairedObject", "blockedDepth", "repairedDepth"):
        side = "blocked-light" if field.startswith("blocked") else "repaired"
        pointer = actual_selector(relocation["selectors"][field], steps={side})
        if "/result/native/" not in pointer and "/result/realization/" not in pointer:
            fail("D03 relocation must name the actual retained native scene partition or depth, not a branch label")
        expected = "/D03Partition/object" if field.endswith("Object") else "/D03Partition/" + field
        relocation_checks.append(truth_check(pointer, expected))
    authored["truth"]["D03Partition"] = {key: relocation[key] for key in ("object", "blockedDepth", "repairedDepth")}
    descriptors = d03_instruments(**spec_args)
    descriptors.append(exact_measure("D03/environment_relocation", "", relocation_checks,
        **{k: policy[k] for k in ("export_policy", "max_input_bytes", "maximum_elements")}))
    if {desc["specification"]["metric"] for desc in descriptors} != ({"D03/" + x for x in OBSERVABLES.keys() | EQUATIONS.keys()}
            | {"D03/environment_relocation"}):
        fail("D03 requires every fixed independently compiled actual scene obligation")
    authored["request"][KEY] = deepcopy(scope)
    return authored, descriptors


def prepare(*, recipe, geometric, instruments, relocation):
    """Compile the exact existing worked trial and separately signed laws."""
    authored, descriptors = _definition({"recipe": recipe, "geometric": geometric, "instruments": instruments, "relocation": relocation})
    return {"trial": authored, "independent_measurements": descriptors}


def seal(*, recipe, geometric, instrument_policy, relocation, actual_instruments, instrument_pins,
         identity, evidence, independent_group, stratum, annex_clauses, budget):
    scope = {"recipe": recipe, "geometric": geometric, "instruments": instrument_policy, "relocation": relocation}
    trial, descriptors = _definition(scope)
    equations = sorted("D03/" + key for key in numerical_references("D03"))
    required = {**{name: "D03/" + facet for facet, name in OBSERVABLES.items()}, **{eq: eq for eq in equations}, "environment_intervention": "D03/environment_relocation"}
    if (not isinstance(instrument_pins, dict) or set(instrument_pins) != set(required)
            or any(binding.get("identity") != required[name] or binding.get("kind") != "exact"
                   for name, binding in instrument_pins.items())):
        fail("D03 exact independent measurement roster cannot be replaced with metadata")
    trial["request"] = seal_trial_request(trial["request"], descriptors, instruments=actual_instruments,
                                          bindings=instrument_pins, budget=budget)
    return freeze_visual_task(trial, identity=identity, profile="K03", gate="G04", evidence=evidence,
                              independent_group=independent_group, stratum=stratum, instrument_pins=instrument_pins,
                              worked_observations=OBSERVABLES, worked_equations=equations,
                              annex_clauses=annex_clauses, budget=budget)


def verify(request, truth, frozen, budget):
    if "D03" not in frozen.get("fixtures", ()):
        if KEY in request:
            fail("Unrelated visual source cannot use the exact D03 worked route")
        return
    scope = request.get(KEY)
    authored, descriptors = _definition(scope)
    equations = {"D03/" + key for key in EQUATIONS}
    binding = frozen.get("instruments", {})
    required = {**{name: "D03/" + facet for facet, name in OBSERVABLES.items()}, **{eq: eq for eq in equations}, "environment_intervention": "D03/environment_relocation"}
    proof = request.get(TRIAL_ENROLLMENT_KEY)
    if (frozen.get("gate") != "G04" or frozen.get("profile") != "K03"
            or frozen.get("workedObservations", {}).get("D03") != OBSERVABLES
            or set(frozen.get("workedEquations", ())) != equations
            or truth != authored["truth"] or set(request) != set(authored["request"]) | {TRIAL_ENROLLMENT_KEY}
            or any(request[key] != value for key, value in authored["request"].items())
            or set(binding) != set(required) or any(row["identity"] != required[key] or row["kind"] != "exact" for key, row in binding.items())
            or not isinstance(proof, dict) or set(proof) != set(required.values())
            or any(not isinstance(proof[desc["specification"]["metric"]], dict)
                   or proof[desc["specification"]["metric"]].get("descriptorSha256") != observed_fingerprint(desc, budget)
                   for desc in descriptors)):
        fail("D03 normal CompleteProduct cannot substitute a recipe, geometric equation or independent signed evaluator")
