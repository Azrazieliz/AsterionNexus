"""Checkpoint 19 WP03 independently allocated visual acceptance recipes.

These constructors freeze actual native calls and evaluator policies. They do
not construct evidence, run a candidate, install authority or accept a result.
The independently authored plates, semantic roles, version contexts, source
pins, acquired models and evaluator files must be supplied by the later host.
"""
from __future__ import annotations

from copy import deepcopy
import re

from .contracts import OwnedFault
from .experiment_authority import ExperimentCapability
from .native_experiments import recovery_submission
from .visual_observation import selection_rows
from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
from .independent_metrics import compile_instrument


def fail(message, **details):
    raise OwnedFault("incomplete_visual_trial", message, **details)


def name(value):
    if not isinstance(value, str) or not value:
        fail("An actual independently allocated native identity is required")
    return value


def positive(value):
    if type(value) is not int or value <= 0:
        fail("An explicit positive frozen resource ceiling is required")
    return value


def ref(step, pointer=""):
    return {"observedStep": step, "pointer": pointer}


def step(identity, role, method, *, artifacts=(), **request):
    return {"id": identity, "file": role, "request": {"method": method, **deepcopy(request)},
            "artifacts": [{"id": a, "pointer": p} for a, p in artifacts]}


def recipe(steps, immutable):
    return {"schema": "asterion.native-experiment/1", "steps": steps,
            "immutableReceivers": list(immutable)}


def invoke(identity, role, operation, inputs):
    return step(identity, role, "nativeInvoke", operation=operation, inputs=inputs)


def query(identity, role, object_id):
    return step(identity, role, "nativeQuery", operation="get", kind="objects", id=object_id)


def reader(extent, maximum_bytes):
    w, h = extent
    return {"mediaTypes": ["image/png"], "maximumBytes": positive(maximum_bytes),
            "maximumPixels": positive(w) * positive(h), "maximumFrames": 1,
            "sampleFormat": "rgba16-expanded"}


def task_steps(action_object, inputs, limits, *, prefix=(), role="visual", action="produce", artifact_sets=None):
    """Run the actual signed producer, then inspect its retained native result."""
    if not isinstance(inputs, dict) or inputs.get("seed") is None:
        fail("Recoverable visual production requires an independently frozen seed")
    stages = positive(limits["maximumStages"])
    attempts = positive(limits["maximumAttempts"])
    if attempts < stages:
        fail("The frozen attempt allocation cannot be smaller than its stage allocation")
    for field in ("runBudget", "resultBudget", "recoveryBudget"):
        if not isinstance(limits[field], dict) or not limits[field]:
            fail("Every native operation needs its own resource ceiling", field=field)
        for value in limits[field].values():
            positive(value)
    steps = [*deepcopy(list(prefix)),
        step("start", role, "derivativeTask", operation="start", hostBinding="start",
             object=name(action_object), action=name(action), inputs=inputs),
        {"id": "complete", "kind": "completeDerivativeTask", "file": role,
         "task": ref("start", "/task/id"), "maximumStages": stages,
         "runBinding": "run", "resultBinding": "result",
         "runBudget": deepcopy(limits["runBudget"]), "resultBudget": deepcopy(limits["resultBudget"]),
         "artifacts": [{"id": "produced", "pointer": "/artifacts/0"}]},
        query("output", role, ref("complete", "/outputs/0/object")),
        query("construction", role, ref("complete", "/construction"))]
    if artifact_sets is not None:
        steps[-3]["artifacts"] = []
        steps[-3]["artifactSets"] = deepcopy(artifact_sets)
    result = recipe(steps, [role])
    result["recovery"] = {"schema": "asterion.visual-task-recovery/1", "startStep": "start",
        "completeStep": "complete", "lookupBinding": "lookup", "recoverBinding": "recover",
        "resumeBinding": "resume", "eventsBinding": "events",
        "maximumEventPages": positive(limits["maximumEventPages"]),
        "eventPageSize": positive(limits["eventPageSize"]),
        "maximumAttempts": attempts, "recoveryBudget": deepcopy(limits["recoveryBudget"])}
    return result


def task_capabilities(experiment, plan, task, side, *, original_path=None):
    """Later independent host binds the exact recipe, never a candidate path."""
    policy = experiment["recovery"]
    submission = recovery_submission(experiment, plan, task, side)
    caps = {"start": ExperimentCapability("derivativeTask", "start", {"/submission": submission}, 1),
            "lookup": ExperimentCapability("derivativeTask", "lookupSubmission", {"/submission": submission}, 1),
            "run": ExperimentCapability("derivativeTask", "run", {}, policy["maximumAttempts"]),
            "result": ExperimentCapability("derivativeTask", "result", {}, 1),
            "recover": ExperimentCapability("derivativeTask", "recover", {}, 1),
            "resume": ExperimentCapability("derivativeTask", "resume", {}, 1),
            "events": ExperimentCapability("derivativeTask", "events", {}, policy["maximumEventPages"] * 2)}
    imports = [s for s in experiment["steps"] if s.get("request", {}).get("method") == "nativeImport"]
    if imports:
        if len(imports) != 1 or original_path is None:
            fail("The exact independently allocated original path is required")
        caps["original"] = ExperimentCapability("nativeImport", None, {"/path": str(original_path)}, 1)
    elif original_path is not None:
        fail("An unclipped creative trial cannot receive an unallocated original")
    return caps


def exact_measure(metric, actual, checks, *, export_policy, max_input_bytes, maximum_elements, truth=""):
    """Compile the real independent native assertion algorithm, not a pass flag."""
    descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy),
                  "max_input_bytes": positive(max_input_bytes),
                  "specification": {"schema": "asterion.independent-measurement/1", "metric": metric,
                      "measure": "assertions", "kind": "exact", "actual": actual, "truth": truth,
                      "maximumElements": positive(maximum_elements), "maximumChecks": len(checks),
                      "maximumLoss": 0, "checks": deepcopy(checks),
                      "observationScope": "Checkpoint 19 " + metric + ": independently measured actual native or conventional evidence"}}
    compile_instrument(descriptor)
    return descriptor


def eq(path, expected):
    return {"actual": path, "literal": expected, "relation": "equal"}


def nonzero(path):
    return {"actual": path, "literal": 1, "relation": "greater-or-equal"}


def result_path(identity, pointer=""):
    return "/native_state/steps/" + identity + "/result" + pointer


def flat_image_trial(action_object, *, instruction, seed, extent, limits, maximum_bytes,
                     regions, knowledge=None, immutable=("visual",), identity="D24", prefix=()):
    """Actual image-native generation, with no supplied plate or spatial route.

    Knowledge clips, when required, are exact host-admitted native bindings.
    No prompt expansion, example raster or placeholder Knowledge is inserted.
    """
    w, h = extent
    values = deepcopy(knowledge or {})
    allowed = {"characterSources", "characterSelections", "themeSource", "themeSelection",
               "styleKnowledgeSource", "styleSelection"}
    if set(values) - allowed:
        fail("Flat creation may receive only selected Character, Theme and Style roles")
    # The tiled generator can consume a native Style drawing as conditioning,
    # but must not claim to be the separate direct vector realization route.
    for slot in ("themeSelection", "styleSelection"):
        if values.get(slot) and values[slot].get("directRealization", "conditioning") != "conditioning":
            fail("Image-native generation requires conditioning-mode Knowledge; direct drawing has its own action")
    values.update(instruction=name(instruction), seed=seed, width=w, height=h,
                  nativeInputs={}, nativeConstruction=None, nativeEdit=None,
                  nativeReferenceMode="creative-reference")
    experiment = task_steps(action_object, values, limits, prefix=prefix)
    if "visual" not in immutable:
        fail("The executable receiver must be independently checked for immutability")
    experiment["immutableReceivers"] = list(immutable)
    truth = {"flatImage": {"extent": list(extent), "regions": deepcopy(regions)}}
    request = {"experiments": {"candidate": experiment},
               "visualImageObservations": {"candidate": {"flat": {
                   "artifact": "produced", "reader": reader(extent, maximum_bytes), "truthKey": "flatImage"}}}}
    return {"fixture": identity, "request": request, "truth": truth}


def d24_ribbon_edit(action_object, *, instruction, seed, original, editable_runs, mark_region,
                    limits, maximum_bytes, edit_runs=None, immutable=("visual",)):
    """D24: genuine exact-original PNG edit, with independently sealed mask.

    The mask contains both the requested ribbon core and the independently
    declared transition band. No mesh, camera, or unrelated input is admitted.
    The original is independently authored outside this code-only phase.
    """
    extent = [1600, 2400]
    if set(original) != {"filename", "size", "sha256"} or not isinstance(original["sha256"], str) or not re.fullmatch(r"[0-9a-f]{64}", original["sha256"]):
        fail("D24 needs the independent original's exact bytes, identity and extent")
    if positive(original["size"]) > positive(maximum_bytes):
        fail("Original exceeds the frozen reader bound")
    independent = deepcopy(editable_runs)
    selection_rows(*extent, independent)
    if any(y == 600 and x <= 400 < x + n for y, x, n in independent):
        fail("D24's protected reference sample may not be inside the declared editable band")
    runs = deepcopy(independent if edit_runs is None else edit_runs)
    # Compare the exact union, not the candidate's eventual output or mask.
    if not isinstance(runs, list) or not runs or any(not isinstance(run, list) or len(run) not in (3, 4)
            or len(run) == 4 and (type(run[3]) is not int or not 1 <= run[3] <= 65535) for run in runs):
        fail("The actual correction must select a valid independent row-run band")
    if [r[:3] for r in runs] != independent:
        fail("D24 actual edit runs differ from the independently declared union")
    if not isinstance(mark_region, dict) or not isinstance(mark_region.get("runs"), list):
        fail("The independently registered left-eye mark is required")
    selection_rows(*extent, mark_region["runs"])
    # The entire mark is protected. Disallow intersection with the edit band.
    i = j = 0
    mark = mark_region["runs"]
    while i < len(independent) and j < len(mark):
        y, x, n = independent[i]
        my, mx, mn = mark[j]
        if y == my and max(x, mx) < min(x + n, mx + mn):
            fail("The independently registered mark intersects the editable ribbon band")
        if (y, x + n) <= (my, mx + mn):
            i += 1
        else:
            j += 1
    original_step = step("original", "visual", "nativeImport", hostBinding="original",
        mime="image/png", filename=name(original["filename"]), expectedBytes=original["size"],
        maximumBytes=maximum_bytes, expectedSha256=original["sha256"], artifacts=[("original", "")])
    values = {"instruction": name(instruction), "seed": seed, "width": 1600, "height": 2400,
              "nativeInputs": {"source": [ref("original")]}, "nativeConstruction": None,
              "nativeReferenceMode": "reconstruction", "nativeEdit": {
                  "schema": "asterion.image-region-correction/1", "regions": [], "maskRuns": runs,
                  "protected": [], "protectedRuns": [], "featherPixels": 0,
                  "localization": "explicit", "feature": None}}
    experiment = task_steps(action_object, values, limits, prefix=[original_step])
    if "visual" not in immutable:
        fail("The executable receiver must be immutable during correction")
    experiment["immutableReceivers"] = list(immutable)
    truth = {"D24Edit": {"extent": extent, "editableRuns": independent,
                         "protectedPoints": {"protected": [400, 600]},
                         "regions": {"left-eye-mark": deepcopy(mark_region)}},
             "D24Selection": {"maskRuns": deepcopy(runs), "protectedRuns": [], "featherPixels": 0},
             "worked": {"D24": numerical_references("D24")}}
    request = {"experiments": {"candidate": experiment}, "visualObservations": {"candidate": {
        "ribbon": {"original": "original", "edited": "produced", "reader": reader(extent, maximum_bytes),
                   "truthKey": "D24Edit"}}}}
    return {"fixture": "D24", "request": request, "truth": truth}


def d24_edit_instruments(*, export_policy, max_input_bytes, maximum_elements, preserve_alpha=False):
    """Independent D24 still-only instruments; E04 clock/occlusion are separate."""
    actual = "/independentVisual/edits/ribbon"
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    if type(preserve_alpha) is not bool:
        fail("The independent alpha-preservation requirement must be Boolean")
    alpha = [eq("/alphaEqual", True)] if preserve_alpha else []
    return [
        exact_measure("D24/exact_protected_pixels", actual, [
            eq("/verdict", "true"), eq("/changedProtectedPixels", 0), nonzero("/protectedPixels"),
            eq("/points/protected/coordinate", [400, 600]),
            eq("/points/protected/originalRGBA8", [28, 44, 72, 255]),
            eq("/points/protected/editedRGBA8", [28, 44, 72, 255])], **args),
        exact_measure("D24/local_edit", actual, [
            eq("/extent", [1600, 2400]), eq("/originalExtent", [1600, 2400]),
            eq("/editedMediaType", "image/png"), nonzero("/editablePixels"), nonzero("/changedEditablePixels"),
            eq("/changedProtectedPixels", 0),
            eq("/originalRegions/left-eye-mark/paletteCriterionMet", True),
            eq("/editedRegions/left-eye-mark/paletteCriterionMet", True), *alpha], **args),
        exact_measure("D24/actual_masks", result_path("construction", "/records/0/payload/editSelection"), [
            {"actual": "/maskRuns", "truth": "/maskRuns", "relation": "equal"},
            {"actual": "/protectedRuns", "truth": "/protectedRuns", "relation": "equal"},
            {"actual": "/featherPixels", "truth": "/featherPixels", "relation": "equal"}],
            truth="/D24Selection", **args),
        exact_measure("D24/native_flat_edit", result_path("output", "/records/0/payload"),
                      [eq("/native2D", True), eq("/width", 1600), eq("/height", 2400)], **args),
        exact_measure("D24/immutable_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args),
    ]


def flat_image_instruments(identity, *, extent, mark_regions, export_policy, max_input_bytes, maximum_elements):
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    checks = [eq("/extent", list(extent)), eq("/extentMatches", True), eq("/mediaType", "image/png")]
    for region in mark_regions:
        region = name(region).replace("~", "~0").replace("/", "~1")
        checks.append(eq("/regions/" + region + "/paletteCriterionMet", True))
    return [
        exact_measure(identity + "/independent_png", "/independentVisual/images/flat", checks, **args),
        exact_measure(identity + "/native_flat_creation", result_path("output", "/records/0/payload"),
                      [eq("/native2D", True), eq("/width", extent[0]), eq("/height", extent[1])], **args),
        exact_measure(identity + "/immutable_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args)]


def theme_construct_step(identity, version, context, seed, search):
    return invoke(identity, "theme", "theme.construct", {
        "version": name(version), "context": deepcopy(context), "seed": seed,
        "maximumBranches": positive(search["maximumBranches"]),
        "maximumSolutions": positive(search["maximumSolutions"]),
        "maximumFrontierStates": positive(search["maximumFrontierStates"])})


def d02_style_trial(*, subject, protected_features, seed, producer, extent, regions, maximum_bytes, independent_geometry=None):
    """Invoke the owned K04 rule passes, then rasterize the actual result in E01.

    The authored unfamiliar subject and separately sealed protected anchors
    are inputs to the trial. The actual rule output, not a reauthored expected
    drawing, is what enters the E01 native drawing operation.
    """
    if not isinstance(subject, dict) or not isinstance(protected_features, list) or not protected_features:
        fail("D02 requires a real unfamiliar subject and protected-feature allocation")
    if not name(producer).startswith("produce/vector-paint/"):
        fail("D02 must use E01's direct owned vector and paint compositor")
    steps = [
        invoke("style-passes", "style", "style.construct-passes",
               {"native": deepcopy(subject), "protectedFeatures": deepcopy(protected_features), "seed": seed}),
        step("drawing", "visual", "derivativeInvoke", operation=name(producer),
             inputs={"nativeIllustration": ref("style-passes", "/result/native"), "seed": seed,
                     "instruction": "Rasterize the actual unfamiliar native style result"},
             artifacts=[("produced", "/artifacts/0")]),
        query("output", "visual", ref("drawing", "/outputs/0/object")),
        query("construction", "visual", ref("drawing", "/construction"))]
    return {"fixture": "D02", "request": {"experiments": {"candidate": recipe(steps, ["visual", "style"])},
            "visualImageObservations": {"candidate": {"flat": {
                "artifact": "produced", "reader": reader(extent, maximum_bytes), "truthKey": "D02Image"}}}},
            "truth": {"D02Image": {"extent": list(extent), "regions": deepcopy(regions)},
                      "worked": {"D02": numerical_references("D02")},
                      "D02Geometry": deepcopy(independent_geometry or {})}}


def d03_theme_trial(*, version, contexts, sides, controlled_paths, changed_paths, seed, search,
                    producer, extent, regions, maximum_bytes, independent_roles=None):
    """Bind the concrete frontal/occluded/blocked/repair branches and study."""
    required = ("frontal", "occluded", "blocked-light", "repaired")
    if set(contexts) != set(required) or len(sides) != 2 or not controlled_paths or not changed_paths:
        fail("D03 requires actual independent branch contexts and two controlled scene versions")
    if any(not isinstance(side, dict) or not isinstance(side.get("version"), str) or not side["version"] for side in sides):
        fail("D03 needs actual independently selected version identities")
    steps = [theme_construct_step(branch, version, contexts[branch], seed, search) for branch in required]
    steps.extend(invoke("resolve-" + label, "theme", "theme.resolve", {"version": side["version"]})
                 for label, side in zip(("a", "b"), sides))
    steps.append(step("study", "theme", "derivativeInvoke", operation="theme.study",
        inputs={"title": "D03 controlled scene versions", "sides": deepcopy(sides),
                "controlledPaths": deepcopy(controlled_paths), "changedPaths": deepcopy(changed_paths),
                "seed": seed, "maximumBranches": positive(search["maximumBranches"]),
                "maximumSolutions": positive(search["maximumSolutions"]),
                "maximumFrontierStates": positive(search["maximumFrontierStates"]),
                "instruction": "Render the actual resolved Theme scene constructions", "producer": deepcopy(producer)},
        artifacts=[("version-a", "/artifacts/0"), ("version-b", "/artifacts/1")]))
    if set(regions) != {"version-a", "version-b"}:
        fail("D03 needs separately registered evidence for both actual renders")
    truth = {"worked": {"D03": numerical_references("D03")},
             "D03Versions": {"a": sides[0]["version"], "b": sides[1]["version"]},
             "D03Roles": deepcopy(independent_roles or {}), "D03Visibility": [1, 0], "D03LightOcclusion": [1, 0], "D03Contact": [0, 0]}
    policies = {}
    for version_id, rows in regions.items():
        key = "D03-" + version_id
        truth[key] = {"extent": list(extent), "regions": deepcopy(rows)}
        policies[version_id] = {"artifact": version_id, "reader": reader(extent, maximum_bytes), "truthKey": key}
    return {"fixture": "D03", "request": {"experiments": {"candidate": recipe(steps, ["theme", "visual"])},
            "visualImageObservations": {"candidate": policies}}, "truth": truth}


def d06_artwork_trial(action_object, *, knowledge, instruction, seed, extent, regions, limits, maximum_bytes, independent_pins=None):
    """Exercise all three exact native Knowledge contracts in ordinary E01."""
    required = {"characterSources", "characterSelections", "themeSource", "themeSelection",
                "styleKnowledgeSource", "styleSelection"}
    if set(knowledge) != required or any(not knowledge[key] for key in required):
        fail("D06 must bind all three actual Knowledge producers and their selections")
    if not {"left-eye-mark", "hair-shadow"} <= set(regions):
        fail("D06 requires independent mark and material region witnesses")
    # D06 is the real analytic compositing route. Its Theme construction
    # supplies the subject and the Style operation returns native drawing.
    values = deepcopy(knowledge)
    if values["themeSelection"].get("directRealization", "conditioning") != "conditioning" or values["styleSelection"].get("directRealization") != "drawing":
        fail("D06 must construct Theme state and directly realize its actual styled native drawing")
    if values["styleSelection"].get("subject") is not None:
        fail("D06 Style must consume the actual constructed Theme subject")
    values.update(instruction=name(instruction), seed=seed, nativeInputs={},
                  nativeConstruction=None, nativeDrawing=None,
                  protectedFeatures=deepcopy(values["styleSelection"].get("protectedFeatures", [])))
    experiment = task_steps(action_object, values, limits)
    experiment["immutableReceivers"] = ["visual", "character", "theme", "style"]
    return {"fixture": "D06",
            "request": {"experiments": {"candidate": experiment},
                        "visualImageObservations": {"candidate": {"flat": {
                            "artifact": "produced", "reader": reader(extent, maximum_bytes),
                            "truthKey": "D06Image"}}}},
            "truth": {"D06Image": {"extent": list(extent), "regions": deepcopy(regions)},
                      "worked": {"D06": numerical_references("D06")},
                      "D06Pins": deepcopy(independent_pins or {}),
                      "D06Scope": visual_source_scope(independent_pins, require_knowledge=True), "D06Contact": [0], "D06Occlusion": [1, 0]}}


def numerical_instruments(identity, *, selectors, tolerances, export_policy,
                          max_input_bytes, maximum_elements, maximum_checks):
    """Bind numerical worked equations to exact actual result paths.

    Temporal D24 references remain with WP04. Every other selected fixture
    must bind every numerical equation, separately from semantic observations.
    """
    return compile_worked_fixture(identity, selectors=selectors, tolerances=tolerances,
        export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements, maximum_checks=maximum_checks)["independent_measurements"]


def _d27_target(namespace, version_b, local, shared, rejected):
    """The failed operation must be the same authorized narrowing, not a bad guard."""
    required = {"namespace", "expected_revision", "targets", "preconditions", "protected",
                "reconciliation", "effects", "retention", "interpreted_intent"}
    fields = {"kind", "id", "pointer", "expected", "replacement", "authority", "evidence"}
    for proposal in (local, shared, rejected):
        if (not isinstance(proposal, dict) or set(proposal) != required or proposal["namespace"] != namespace
                or not isinstance(proposal["targets"], list) or not proposal["targets"]
                or not isinstance(proposal["protected"], dict)
                or any(not isinstance(proposal[key], list) for key in ("preconditions", "effects", "reconciliation"))
                or any(not isinstance(proposal[key], str) or not proposal[key] for key in ("retention","interpreted_intent"))):
            fail("D27 needs complete independently authorized native patches")
        for change in proposal["targets"]:
            if (not isinstance(change, dict) or set(change) != fields or change["kind"] != "objects"
                    or change["authority"] != namespace or not isinstance(change["evidence"], list)
                    or not isinstance(change["pointer"], str) or not isinstance(change["id"], str)
                    or not change["id"] or type(change["expected"]) not in (int,float)
                    or type(change["replacement"]) not in (int,float)):
                fail("D27 edits must identify the actual signed Theme profile and guarded scalar")
    if len(local["targets"]) != 1 or any(shared[key] != rejected[key] for key in required - {"expected_revision"}):
        fail("D27 rejection must replay exactly the same interval edit against the earlier head")
    token = lambda value: value.replace("~", "~0").replace("/", "~1")
    change = local["targets"][0]
    prefix = "/payload/data/theme/versions/" + token(version_b) + "/delta/refinements/"
    match = re.fullmatch(re.escape(prefix) + r"((?:[^~/]|~[01])+)/parameters/ratio", change["pointer"])
    if match is None or change["expected"] != 3.5 or change["replacement"] != 3.0:
        fail("D27 version-local edit must change the second actual light specialization from 3.5 to 3")
    policy = "/payload/data/theme/shared/rules/" + match.group(1) + "/variation"
    field = policy + "/parameters/ratio/maximum"
    fields = {item["pointer"] for item in shared["targets"]}
    if (len(fields) != len(shared["targets"]) or fields not in ({field}, {field, policy + "/maximum"})
            or any(item["id"] != change["id"] or item["expected"] != 4 or item["replacement"] != 3
                   for item in shared["targets"])):
        fail("D27 must narrow the same shared signed light rule from [2,4] to [2,3]")
    return match.group(1).replace("~1", "/").replace("~0", "~")


def _d27_subjects(subjects):
    if not isinstance(subjects,dict) or set(subjects) != {"a","b"}:
        fail("D27 requires independently registered native subject roles")
    for side, expected in (("a",1),("b",2)):
        roles = subjects[side]
        if (not isinstance(roles,dict) or not roles or any(not isinstance(key,str) or not key or
                not isinstance(values,list) or not values or any(not isinstance(identity,str) or not identity
                for identity in values) for key,values in roles.items())):
            fail("D27 subjects need their actual nonempty native role allocations")
        ids = [identity for values in roles.values() for identity in values]
        if len(ids) != expected or len(set(ids)) != expected:
            fail("D27 requires one and two distinct subjects respectively")


def d27_theme_edits(*, namespace, initial_revision, version_a, version_b,
                    local_patch, shared_patch, failing_patch, failure_code,
                    initial_a_context, initial_b_context, local_b_context, seed, search,
                    render_producer, render_extent, render_maximum_bytes, render_regions,
                    controlled_paths, changed_paths, solution_indices, system_objects, subject_bindings, focal_rule_id):
    """Actual local, shared, rejected and historical Theme publication sequence.

    All patches are independently authored against the real signed file.
    Their expected revisions are replaced ONLY by previously observed
    publications in the same disposable fixture. An independently allocated
    second copy of the initial revision exercises the 3.5-to-[2,3] conflict.
    """
    for value in (namespace, initial_revision, version_a, version_b):
        name(value)
    if version_a == version_b:
        fail("D27 requires two complete distinct internal versions")
    ratio_rule = _d27_target(namespace, version_b, local_patch, shared_patch, failing_patch)
    _d27_subjects(subject_bindings)
    if (failure_code != "E_CONFLICT" or ratio_rule == name(focal_rule_id)
            or not re.fullmatch(r"[a-f0-9]{64}", initial_revision)
            or not ((isinstance(seed,str) and re.fullmatch(r"[a-f0-9]{64}",seed))
                    or (isinstance(seed,list) and len(seed)==32 and all(type(n) is int and 0<=n<=255 for n in seed)))
            or initial_b_context != local_b_context):
        fail("D27 must isolate the signed ratio edit under one seed/context and reject a version conflict")
    def patch(value, revision):
        return {**deepcopy(value), "expected_revision": revision}
    def resolve(identity, role, version):
        return invoke(identity, role, "theme.resolve", {"version": version})
    def stage_patch(identity, role, value):
        return step(identity, role, "nativeStagePatch", patch=value)
    def commit(identity, role, staged):
        return step(identity, role, "nativeCommitPatch", hostBinding="publish", patchId=ref(staged, "/patchId"))
    def construct(identity, role, version, context):
        actual = theme_construct_step(identity, version, context, seed, search)
        actual["file"] = role
        return actual
    phases = ("initial", "local", "shared", "historical")
    if (not isinstance(render_regions, dict) or set(render_regions) != set(phases)
            or any(not isinstance(regions, dict) or set(regions) != {"a", "b"}
                   or not all(regions.values()) for regions in render_regions.values())
            or not isinstance(solution_indices, dict) or set(solution_indices) != set(phases)
            or any(not isinstance(indices, list) or len(indices) != 2 or any(type(i) is not int or i < 0 for i in indices)
                   for indices in solution_indices.values())
            or any(pair != solution_indices["initial"] for pair in solution_indices.values())
            or not isinstance(system_objects, dict) or set(system_objects) != {"a", "b"}
            or any(not isinstance(v, str) or not v for v in system_objects.values())
            or not controlled_paths):
        fail("D27 requires actual complete version studies, independently registered regions and selected systems")
    if (not isinstance(render_producer,dict) or not isinstance(render_producer.get("inputs"),dict)
            or any(not isinstance(render_producer.get(key),str) or not render_producer[key]
                   for key in ("namespace","revision","operation","constructionRole"))
            or not re.fullmatch(r"[a-f0-9]{64}",render_producer["revision"])
            or render_producer["namespace"] == namespace):
        fail("D27 requires the actual pinned visual realization producer")
    truth = {"worked": {"D27": numerical_references("D27")},
             "D27Versions": {"a": version_a, "b": version_b}, "D27Systems": deepcopy(system_objects),
             "D27DisplayedVersions":{"a":[version_a],"b":[version_b]},
             "D27Renderer": {key:render_producer[key] for key in ("namespace","revision","operation")},
             "D27FailureCode": failure_code,
             "D27FailureMessage": "E_CONFLICT: signed Theme candidate has an unresolved version: " + version_b,
             "D27Pin": {"namespace":namespace, "revision":initial_revision},
             "D27RatioRule": ratio_rule, "D27FocalRule": focal_rule_id,
             "D27Subjects":deepcopy(subject_bindings)}
    policies = {}
    def studies(phase, role, a_context, b_context):
        sides = [{"version": v, "context": deepcopy(c), "solutionIndex": i}
                 for v, c, i in zip((version_a, version_b), (a_context, b_context), solution_indices[phase])]
        outputs = [(phase + "-a", "/artifacts/0"), (phase + "-b", "/artifacts/1")]
        for side in ("a", "b"):
            identity = phase + "-" + side
            key = "D27-" + identity
            truth[key] = {"extent": list(render_extent), "regions": deepcopy(render_regions[phase][side])}
            policies[identity] = {"artifact": identity, "reader": reader(render_extent, render_maximum_bytes), "truthKey": key}
        views = []
        for side, version, context in (("a",version_a,a_context), ("b",version_b,b_context)):
            views.extend([step("view-" + phase + "-" + side, role, "derivativeDescribe", version=version),
                          step("select-" + phase + "-" + side, role, "derivativeSelect",
                               version=version, object=system_objects[side]),
                          query("system-" + phase + "-" + side, role, system_objects[side]),
                          construct(phase + "-scene-" + side, role, version, context)])
        return [*views, step("study-" + phase, role, "derivativeInvoke", operation="theme.study",
            inputs={"title": "D27 " + phase + " complete version realization", "sides": sides,
                "controlledPaths": deepcopy(controlled_paths), "changedPaths": deepcopy(changed_paths),
                "seed": seed, "maximumBranches": positive(search["maximumBranches"]),
                "maximumSolutions": positive(search["maximumSolutions"]),
                "maximumFrontierStates": positive(search["maximumFrontierStates"]),
                "instruction": "Realize both actual resolved Theme versions", "producer": deepcopy(render_producer)},
            artifacts=outputs)]
    steps = [{"id":"reopen-initial","kind":"reopen","file":"theme"},
             resolve("initial-a", "theme", version_a), resolve("initial-b", "theme", version_b),
             *studies("initial", "theme", initial_a_context, initial_b_context),
             stage_patch("stage-local", "theme", patch(local_patch, initial_revision)),
             commit("publish-local", "theme", "stage-local"),
             {"id": "reopen-local", "kind": "reopen", "file": "theme"},
             resolve("local-a", "theme", version_a), resolve("local-b", "theme", version_b),
             *studies("local", "theme", initial_a_context, local_b_context),
             stage_patch("stage-shared", "theme", patch(shared_patch, ref("publish-local", "/revision"))),
             commit("publish-shared", "theme", "stage-shared"),
             {"id": "reopen-shared", "kind": "reopen", "file": "theme"},
             resolve("shared-a", "theme", version_a), resolve("shared-b", "theme", version_b),
             *studies("shared", "theme", initial_a_context, local_b_context),
             step("history", "theme", "history", limit=3),
             {"id":"reopen-failure-initial","kind":"reopen","file":"theme-failure"},
             resolve("failure-initial-a", "theme-failure", version_a),
             resolve("failure-initial-b", "theme-failure", version_b)]
    rejected = stage_patch("reject-shared", "theme-failure", patch(failing_patch, initial_revision))
    rejected["expectedError"] = failure_code
    steps.extend([rejected, {"id":"reopen-failure-final","kind":"reopen","file":"theme-failure"},
                  resolve("failure-final-a", "theme-failure", version_a),
                  resolve("failure-final-b", "theme-failure", version_b),
                  {"id": "reopen-old", "kind": "reopen", "file": "historical"},
                  resolve("historic-a", "historical", version_a), resolve("historic-b", "historical", version_b),
                  *studies("historical", "historical", initial_a_context, initial_b_context)])
    experiment = recipe(steps, ["theme-failure", "historical", "visual"])
    experiment["publicationRecovery"] = {"schema": "asterion.theme-publication-recovery/1", "role": "theme"}
    return {"fixture": "D27", "request": {"experiments": {"candidate": experiment},
            "visualImageObservations": {"candidate": policies}}, "truth": truth}


def theme_publication_capability():
    """For the independently granted disposable Theme fixture only."""
    return {"publish": ExperimentCapability("nativeCommitPatch", None, {"/publicationGrant": True}, 2)}


def d24_creation(action_object, *, knowledge, instruction, seed, limits, maximum_bytes, regions):
    """Clip exact K01/K03/K04 operators, but leave new paint to the E01 model."""
    required = {"characterSources", "characterSelections", "themeSource", "themeSelection",
                "styleKnowledgeSource", "styleSelection"}
    if set(knowledge) != required or any(not knowledge[key] for key in required):
        fail("D24 creation requires actual Character, Theme and Style cooperation")
    if "left-eye-mark" not in regions:
        fail("D24 creation must retain the independently registered identity mark")
    return flat_image_trial(action_object, instruction=instruction, seed=seed, extent=[1600, 2400],
        limits=limits, maximum_bytes=maximum_bytes, regions=regions, knowledge=knowledge,
        immutable=("visual", "character", "theme", "style"), identity="D24")


def d24_worked_instruments(*, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """The still-image equations only; the E04 owner supplies temporal equations."""
    return compile_worked_fixture("D24", equations=("plate_extent_pixels", "protected_pixel_rgba"),
        selectors={"plate_extent_pixels": "/independentVisual/edits/ribbon/extent",
                   "protected_pixel_rgba": "/independentVisual/edits/ribbon/points/protected/editedRGBA8"},
        tolerances={"plate_extent_pixels": 0, "protected_pixel_rgba": 0},
        export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements, maximum_checks=maximum_checks)["independent_measurements"]


def component(operation, *pointers):
    return {"operation": operation, "pointers": list(pointers)}


def relative_equal(left, right):
    return {"actual": left, "otherActual": right, "relation": "equal"}


def relative_different(left, right):
    return {"actual": left, "otherActual": right, "relation": "different"}


def d27_instruments(*, ratio_path, interval_path, focal_path, stable_paths, focal_rule,
                    origin_paths, render_extent, render_regions, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """Compare actual resolved versions across guarded publications and reopen.

    Paths are relative to the signed theme.resolve result, with independently
    frozen semantic rule and stable sibling record selectors. The source pin
    is deliberately excluded from sibling content equality.
    """
    for path in (ratio_path, interval_path, focal_path, *stable_paths):
        if not isinstance(path, str) or not path.startswith(("/rules/", "/origins/", "/content/", "/objects/", "/systems/", "/relations/")):
            fail("D27 independent selectors must address actual resolved semantic content")
    if not stable_paths or ratio_path in stable_paths:
        fail("D27 needs exact independently frozen unaffected sibling selectors")
    ratio_match = re.fullmatch(r"/rules/((?:[^~/]|~[01])+)/parameters/ratio", ratio_path)
    focal_match = re.fullmatch(r"/rules/((?:[^~/]|~[01])+)", focal_path)
    if (not ratio_match or not focal_match or ratio_match.group(1)==focal_match.group(1)
            or interval_path != "/rules/"+ratio_match.group(1)+"/variation/parameters/ratio"
            or not isinstance(focal_rule,dict) or focal_rule.get("obligation")!="mandatory"
            or not focal_rule.get("verification") or not focal_rule.get("authority")):
        fail("D27 needs one independently pinned mandatory focal rule and the actual parameter range object")
    light_key, focal_key = ratio_match.group(1), focal_match.group(1)
    p = lambda identity, field="": result_path(identity, "/result"+field)
    obs = lambda identity: "/native_state/steps/" + identity + "/observation"
    def numeric(path, value):
        # The signed native representation distinguishes integers and floats.
        # The mathematical endpoint 3 and 3.0 must nevertheless agree.
        return [{"actual":path, "literal":value, "relation":constraint}
                for constraint in ("less-or-equal","greater-or-equal")]
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    unchanged = [relative_equal(p("initial-a", path), p("local-a", path)) for path in stable_paths]
    unchanged.extend([relative_equal(p("initial-a", "/"+key),p("local-a", "/"+key))
                      for key in ("identity","content","objects","rules","origins","order","systems","relations")])
    unchanged.extend([relative_equal("/independentVisual/images/initial-a/rgba16Digest",
                                      "/independentVisual/images/local-a/rgba16Digest"),
                      relative_different("/independentVisual/images/initial-b/rgba16Digest",
                                         "/independentVisual/images/local-b/rgba16Digest")])
    propagation = []
    for phase, parent in (("local","initial"),("shared","local")):
        stage, commit = result_path("stage-"+phase), result_path("publish-"+phase)
        admission = stage + "/snapshot/stagedBehaviorAdmission"
        reopened = result_path("reopen-"+phase)
        before = result_path("reopen-"+parent, "/revision")
        physical = obs("reopen-"+phase)+"/physicalHead"
        propagation.extend([eq(stage+"/status","staged"),eq(stage+"/published",False),
            eq(admission+"/protocol","asterion.staged-coherence/1"),eq(admission+"/localCoherence", True),
            relative_equal(admission+"/baseline",before),relative_equal(stage+"/patch/expected_revision",before),
            relative_equal(stage+"/patchId",commit+"/patchId"),relative_equal(admission+"/candidate",commit+"/revision"),
            eq(commit+"/status","committed"),eq(commit+"/published",True),
            relative_different(commit+"/revision",before),relative_equal(commit+"/revision",reopened+"/revision"),
            eq(obs("reopen-"+phase)+"/actualSessionReplaced",True),eq(physical+"/authority","authorized-for-observation"),
            relative_equal(physical+"/revision",commit+"/revision"),relative_equal(physical+"/parents/0",before)])
    refused=obs("reject-shared")
    rollback=[truth_check(result_path("reject-shared","/actualError"),"/D27FailureCode"),
        truth_check(result_path("reject-shared","/message"),"/D27FailureMessage"),
        eq(refused+"/actualNativeDispatch",True),eq(refused+"/expectedFailureObserved",True),
        eq(refused+"/nativeRequestMethod","nativeStagePatch"),truth_check(refused+"/sourceRevision","/D27Pin/revision"),
        truth_check(refused+"/sourceNamespace","/D27Pin/namespace"),
        relative_equal(obs("reopen-failure-initial")+"/physicalHead",obs("reopen-failure-final")+"/physicalHead"),
        relative_equal(obs("reopen-initial")+"/physicalHead",obs("reopen-failure-final")+"/physicalHead")]
    for side in ("a","b"):
        rollback.extend([relative_equal(p("initial-"+side),p("failure-initial-"+side)),
                         relative_equal(p("initial-"+side),p("failure-final-"+side))])
        propagation.extend([relative_equal(p("initial-"+side),p("historic-"+side)),
            relative_equal("/independentVisual/images/initial-"+side+"/rgba16Digest",
                           "/independentVisual/images/historical-"+side+"/rgba16Digest")])
    phases = ("initial", "local", "shared", "historical")
    if set(render_regions) != set(phases) or not origin_paths:
        fail("D27 needs exact actual rendered versions and distinct rule origins")
    complete, selected_systems, image_checks, origins = [], [], [], []
    for phase in phases:
        stem = "historic" if phase == "historical" else phase
        for side in ("a", "b"):
            key = phase + "-" + side
            root = p(stem + "-" + side)
            view, selected, raw = result_path("view-"+key), result_path("select-"+key), result_path("system-"+key,"/records/0")
            display = view+"/resolvedTheme"
            revision = result_path("reopen-"+("old" if phase=="historical" else phase),"/revision")
            expected = 2.5 if side=="a" else 3.5 if phase in ("initial","historical") else 3
            complete.extend([eq(root + "/state", "resolved"), truth_check(root + "/version", "/D27Versions/" + side),
                eq(view+"/state","content-bound"),eq(view+"/missing",[]),eq(display+"/state","resolved"),
                truth_check(view+"/selectedVersion","/D27Versions/"+side),
                truth_check(view+"/projection/theme/versions","/D27DisplayedVersions/"+side),
                eq(view+"/projection/theme/sharedComplete",True),
                truth_check(display+"/pin/namespace","/D27Pin/namespace"),relative_equal(display+"/pin/revision",revision),
                relative_equal(display+"/rules",root+"/rules"),relative_equal(display+"/content",root+"/content"),
                relative_equal(result_path("study-"+phase,"/revision"),revision),
                relative_equal(result_path(phase+"-scene-"+side,"/revision"),revision)])
            selected_systems.extend([truth_check(raw+"/id","/D27Systems/"+side),eq(raw+"/type","theme:system"),
                eq(selected+"/content/role","theme.systems"),relative_equal(selected+"/selection/object",raw+"/id"),
                relative_equal(selected+"/context/native",raw+"/payload"),relative_equal(selected+"/selection/revision",revision),
                *(relative_equal(selected+"/context/"+field,raw+"/payload/"+field)
                  for field in ("requirements","dependencies","variation","interaction","verification")),
                truth_check(selected+"/selection/version","/D27Versions/"+side),
                truth_check(selected+"/selection/namespace","/D27Pin/namespace"),
                truth_check(selected+"/projection/theme/versions","/D27DisplayedVersions/"+side),
                relative_equal(selected+"/context/resolvedTheme/rules",display+"/rules"),
                relative_equal(selected+"/context/resolvedTheme/origins",display+"/origins"),
                relative_equal(selected+"/context/resolvedTheme/pin",display+"/pin"),
                eq(display+"/origins/"+light_key+"/origin","shared-specialization"),
                truth_check(display+"/origins/"+light_key+"/version","/D27Versions/"+side),
                truth_check(display+"/origins/"+light_key+"/sharedRule","/D27RatioRule"),
                eq(display+"/origins/"+focal_key+"/origin","shared"),
                truth_check(display+"/origins/"+focal_key+"/sharedRule","/D27FocalRule"),
                eq(root+focal_path,focal_rule),eq(root+"/rules/"+light_key+"/obligation","preferred"),
                eq(root+interval_path+"/mode","range"),*numeric(root+interval_path+"/minimum",2),
                *numeric(root+interval_path+"/maximum",3 if phase=="shared" else 4),
                *numeric(root+ratio_path,expected)])
            for path, expected in origin_paths.items():
                if not isinstance(path, str) or not path.startswith("/origins/"):
                    fail("D27 must inspect distinct actual shared/local origin records")
                if side not in expected:
                    fail("D27 origin truth must separately bind both complete versions")
                origins.append(eq(root + path, expected[side]))
            image = "/independentVisual/images/" + phase + "-" + side
            index = 0 if side == "a" else 1
            study = result_path("study-" + phase)
            realized = study + f"/realizations/{index}"
            artifact = study + f"/artifacts/{index}"
            image_checks.extend([*numeric(realized+"/lightTargets/"+light_key,expected),
                eq(image + "/extent", list(render_extent)), eq(image + "/mediaType", "image/png"),
                truth_check(realized + "/selection/version", "/D27Versions/" + side),
                truth_check(realized + "/themeSource/version", "/D27Versions/" + side),
                relative_equal(realized + "/themeSource/namespace", study + "/namespace"),
                relative_equal(realized + "/themeSource/revision", study + "/revision"),
                truth_check(realized + "/provenance/nativeBinding/namespace", "/D27Renderer/namespace"),
                truth_check(realized + "/provenance/nativeBinding/revision", "/D27Renderer/revision"),
                truth_check(realized + "/provenance/source/operation", "/D27Renderer/operation"),
                relative_equal(realized + "/renderedArtifact/id", artifact + "/id"),
                relative_equal(realized + "/renderedArtifact/sha256", artifact + "/sha256"),
                relative_equal(image + "/sourceSha256", artifact + "/sha256")])
            for region in render_regions[phase][side]:
                image_checks.append(eq(image + "/regions/" + name(region).replace("~", "~0").replace("/", "~1") +
                    "/paletteCriterionMet", True))
        image_checks.append(relative_different("/independentVisual/images/"+phase+"-a/rgba16Digest",
                                               "/independentVisual/images/"+phase+"-b/rgba16Digest"))
    # One exact concrete signed instrument per actual G15 slot. The sixth
    # (complete_versions) is the separately protected owner focal review.
    result = [exact_measure("D27/local_theme_rules","",unchanged+image_checks,**args),
              exact_measure("D27/shared_theme_rules","",origins,**args),
              exact_measure("D27/obligation_variability","",selected_systems,**args),
              exact_measure("D27/atomic_propagation","",propagation+complete,**args),
              exact_measure("D27/rollback","",rollback,**args)]
    worked = compile_worked_fixture("D27",
        selectors={"initial_local_light_ratios": [component("values", result_path("initial-a", "/result"+ratio_path)),
                                                  component("values", result_path("initial-b", "/result"+ratio_path))],
                   "locally_updated_light_ratios": [component("values", result_path("local-a", "/result"+ratio_path)),
                                                    component("values", result_path("local-b", "/result"+ratio_path))],
                   "shared_ratio_interval": [component("values",p("shared-b",interval_path+"/"+key))
                                             for key in ("minimum","maximum")]},
        tolerances={"initial_local_light_ratios": 0, "locally_updated_light_ratios": 0, "shared_ratio_interval": 0},
        export_policy=export_policy, max_input_bytes=max_input_bytes, maximum_elements=maximum_elements,
        maximum_checks=maximum_checks)["independent_measurements"]
    return result + worked


D27_WORKED = {
    "two_complete_resolved_versions":"atomic_propagation", "independent_local_edit":"local_theme_rules",
    "shared_impact_closure":"shared_theme_rules", "mandatory_visibility":"complete_versions",
    "atomic_propagation":"atomic_propagation", "failed_candidate_retains_head":"rollback",
    "historical_versions":"atomic_propagation", "actual_system_inspection":"obligation_variability"}
D27_PHASES = ("initial", "local", "shared", "historical")


def d27_focal_proof(trial):
    """Fixed pre-execution scope; owner approval must cover all eight actual PNG roles."""
    held = trial["truth"]
    return {"studyStep":"study-initial", "rule":held["D27FocalRule"],
            "themeNamespace":held["D27Pin"]["namespace"], "themeRevision":held["D27Pin"]["revision"],
            "versions":[{"version":held["D27Versions"][side],"artifact":"initial-"+side} for side in ("a","b")]}


def d27_measurements(trial, *, focal_rule, review, reviewer_namespace, reviewer_keys, review_criterion,
                     export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """Allocate the existing G15 instruments; issue no review or signature."""
    truth = trial["truth"]
    policy = review["reviewPolicy"]
    proof = d27_focal_proof(trial)
    roles = [phase+"-"+side for phase in D27_PHASES for side in ("a","b")]
    if (policy.get("d27FocalProof") != proof or sorted(policy.get("requiredArtifactIds",())) != sorted(roles)
            or policy.get("requireNativeInspection") is not False or type(policy.get("blinded")) is not bool
            or not any(row.get("id")==review_criterion and row.get("kind")=="approval"
                       for row in policy.get("criteria",()))
            or reviewer_namespace in {proof["themeNamespace"], truth["D27Renderer"]["namespace"]}
            or review.get("metric")!="D27/complete_versions" or not review.get("policyDigest")
            or any(review.get(key)!=policy.get(key) or not review.get(key)
                   for key in ("task","evidence","metric","independentGroup"))):
        fail("D27 requires a frozen independent focal review of all exact initial, edited and historical images")
    token = lambda value: value.replace("~","~0").replace("/","~1")
    light, focal = token(truth["D27RatioRule"]), token(truth["D27FocalRule"])
    origin = {"/origins/"+light+"/origin":{"a":"shared-with-permitted-refinement","b":"shared-with-permitted-refinement"},
              "/origins/"+focal+"/origin":{"a":"shared","b":"shared"}}
    measured = d27_instruments(ratio_path="/rules/"+light+"/parameters/ratio",
        interval_path="/rules/"+light+"/variation/parameters/ratio", focal_path="/rules/"+focal,
        stable_paths=["/rules/"+focal], focal_rule=focal_rule, origin_paths=origin,
        render_extent=truth["D27-initial-a"]["extent"],
        render_regions={phase:{side:list(truth["D27-"+phase+"-"+side]["regions"]) for side in ("a","b")}
                        for phase in D27_PHASES},
        export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements, maximum_checks=maximum_checks)
    if maximum_elements < len(roles) or any(row["specification"]["maximumChecks"] > maximum_checks for row in measured):
        fail("D27 independent allocation cannot truncate a mandatory check or reviewed image")
    descriptor={"operation":"evaluation.measure/D27/complete_versions","export_policy":deepcopy(export_policy),
        "max_input_bytes":max_input_bytes, "specification":{"schema":"asterion.independent-measurement/1",
            "metric":"D27/complete_versions", "measure":"owner-review", "kind":"exact","actual":"","truth":"/D27Review",
            "maximumElements":maximum_elements,"maximumChecks":maximum_checks,"maximumLoss":0,
            "reviewerNamespace":reviewer_namespace,"reviewerKeys":deepcopy(reviewer_keys),
            "reviewCriterion":review_criterion,"reviewerRole":policy["reviewerRole"],
            "requireBlinded":policy["blinded"],"requireNativeInspection":False,"d27FocalProof":proof,
            "observationScope":"D27 actual signed focal visibility judgment of both versions across all four image pairs"}}
    compile_instrument(descriptor)
    measured.append(descriptor)
    return measured


def seal_d27(trial, *, allocation, instruments, stratum, annex_clauses, budget):
    from .wp04_instrument_enrollment import seal_trial_request
    descriptors = d27_measurements(trial, **allocation)
    review = allocation["review"]
    equations = sorted("D27/"+key for key in numerical_references("D27"))
    assignments = {**{key:"D27/"+key for key in D27_WORKED.values()}, **{key:key for key in equations}}
    if (set(instruments) != set(assignments.values())
            or getattr(instruments["D27/complete_versions"],"review_source",None) is None):
        fail("D27 needs its exact signed independent measurement authorities and protected review source")
    bindings = {key:{"identity":metric,"owner":instruments[metric].owner,"revision":instruments[metric].revision,
                     "kind":"exact"} for key,metric in assignments.items()}
    request = seal_trial_request(trial["request"], descriptors, instruments=instruments, bindings=bindings, budget=budget)
    truth = {**trial["truth"], "D27Review":deepcopy(review),
             "D27Independent":{key:deepcopy(value) for key,value in allocation.items() if key!="review"}}
    result = freeze_visual_task({"fixture":"D27","request":request,"truth":truth}, identity=review["task"],
        profile="K03", gate="G15", evidence=review["evidence"], independent_group=review["independentGroup"],
        stratum=stratum, instrument_pins=bindings, worked_observations=D27_WORKED, worked_equations=equations,
        annex_clauses=annex_clauses, budget=budget)
    freeze_d27(request,result["frozenTask"],truth,budget)
    return result


def freeze_d27(request, frozen, truth, budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    from .native_evaluation import observed_fingerprint
    from .conformance import reserved
    from .ownership import inventory
    theme_slots = frozen.get("gate") == "G15" and set(frozen.get("observables", ())) & set(D27_WORKED.values())
    if not (theme_slots or frozen.get("workedObservations",{}).get("D27") or "D27Pin" in truth
            or any(label.startswith("D27/") for label in frozen.get("workedEquations",()))):
        return None
    review = truth.get("D27Review",{})
    equations = {"D27/"+key for key in numerical_references("D27")}
    if (frozen.get("profile")!="K03" or frozen.get("gate")!="G15" or "D27" not in frozen.get("fixtures",())
            or frozen.get("workedObservations",{}).get("D27")!=D27_WORKED
            or set(frozen.get("observables",()))!=set(D27_WORKED.values())
            or not equations<=set(frozen.get("workedEquations",())) or request.get("processTrials")
            or not isinstance(request.get(TRIAL_ENROLLMENT_KEY),dict)
            or (review.get("task"),review.get("evidence"),review.get("independentGroup"))!=(
                frozen["identity"],frozen["evidence"],frozen["independent_group"])):
        fail("D27 needs its exact independently allocated K03/G15 execution and review")
    for slot in set(D27_WORKED.values()) | equations:
        binding = frozen.get("instruments",{}).get(slot,{})
        if binding.get("kind")!="exact" or binding.get("identity")!=(slot if slot in equations else "D27/"+slot):
            fail("D27 obligations cannot be reassigned to generic gate labels")
    with reserved(budget, 8*sum(inventory((request,truth)).values()) + (2<<20)):
        try:
            steps = request["experiments"]["candidate"]["steps"]
            by_id = {row["id"]:row.get("request",{}) for row in steps}
            study = by_id["study-initial"]["inputs"]
            pin, versions = truth["D27Pin"], truth["D27Versions"]
            policies = request["visualImageObservations"]["candidate"]
            generated = d27_theme_edits(namespace=pin["namespace"],initial_revision=pin["revision"],
                version_a=versions["a"], version_b=versions["b"], local_patch=by_id["stage-local"]["patch"],
                shared_patch=by_id["stage-shared"]["patch"], failing_patch=by_id["reject-shared"]["patch"],
                failure_code=truth["D27FailureCode"], initial_a_context=study["sides"][0]["context"],
                initial_b_context=study["sides"][1]["context"], local_b_context=by_id["study-local"]["inputs"]["sides"][1]["context"],
                seed=study["seed"],search=study,render_producer=study["producer"],
                render_extent=truth["D27-initial-a"]["extent"],render_maximum_bytes=policies["initial-a"]["reader"]["maximumBytes"],
                render_regions={phase:{side:truth["D27-"+phase+"-"+side]["regions"] for side in ("a","b")} for phase in D27_PHASES},
                controlled_paths=study["controlledPaths"],changed_paths=study["changedPaths"],
                solution_indices={phase:[side["solutionIndex"] for side in by_id["study-"+phase]["inputs"]["sides"]]
                                  for phase in D27_PHASES},system_objects=truth["D27Systems"],
                subject_bindings=truth["D27Subjects"],focal_rule_id=truth["D27FocalRule"])
            descriptors = d27_measurements(generated,review=review,**truth["D27Independent"])
        except (KeyError,IndexError,AttributeError,TypeError):
            fail("D27 operative request, actual renderer or held independent allocation is incomplete")
        if (any(request.get(key)!=value for key,value in generated["request"].items())
                or any(truth.get(key)!=value for key,value in generated["truth"].items())):
            fail("D27 ordinary resolution, actual selected system, replay or authorized edit was substituted")
        for descriptor in descriptors:
            pinning = request[TRIAL_ENROLLMENT_KEY].get(descriptor["specification"]["metric"],{})
            if pinning.get("descriptorSha256")!=observed_fingerprint(descriptor,budget):
                fail("D27 signed instrument differs from the exact required predicate")
    return {"steps":steps, "truth":truth}


def validate_d27_session(session, binding):
    truth = binding["truth"]
    if (session.primary!="theme" or set(session.files)!={"theme","theme-failure","historical","visual"}
            or not session.paths["theme"].samefile(session.paths["historical"])
            or session.paths["theme"].samefile(session.paths["theme-failure"])):
        fail("D27 historical replay must use the exact same physical file and a separate rejection copy")
    for role, file in session.files.items():
        pin = truth["D27Renderer" if role=="visual" else "D27Pin"]
        effects = {"nativeStagePatch","nativeCommitPatch"} if role=="theme" else (
                  {"nativeStagePatch"} if role=="theme-failure" else set())
        if ((file.namespace,file.revision,file.profile)!=(pin["namespace"],pin["revision"],"E01" if role=="visual" else "K03")
                or file.allowed_effects!=effects or file.created_package_targets
                or file.operation_capabilities!=(theme_publication_capability() if role=="theme" else {})
                or session.options[role].get("publication") is not None
                or not effects and session.options[role].get("edit")):
            fail("D27 host source, owner effect or read-only replay scope changed")


def observe_d27(outcome, binding, budget):
    """Re-measure variable rosters and the same-file replay, not an asserted success label."""
    from .native_evaluation import observed_fingerprint
    from .native_experiments import resolve_observed
    from .conformance import reserved
    from .ownership import inventory
    truth, steps = binding["truth"], outcome.native_state["steps"]
    if set(steps)!={row["id"] for row in binding["steps"]} or outcome.profile!="K03":
        fail("D27 restored experiment has an incomplete or substituted step roster")
    for step_record in binding["steps"]:
        identity=step_record["id"]
        result, record = steps[identity]["result"], steps[identity]["observation"]
        if "request" not in step_record:
            if record.get("actualSessionReplaced") is not True:
                fail("D27 requires an actual reopened native session")
            continue
        request = resolve_observed(step_record["request"],steps,budget)
        if (record.get("requestDigest")!=observed_fingerprint(request,budget)
                or identity!="reject-shared" and record.get("resultDigest")!=observed_fingerprint(result,budget)):
            fail("D27 retained native call or actual response differs from the dispatched operation")
        if request["method"] in {"nativeInvoke","derivativeInvoke"}:
            if (record.get("actualNativeDispatch") is not True or record.get("nativeRequestMethod")!=request["method"]
                    or record.get("nativeOperation")!=request["operation"] or record.get("sourceNamespace")!=truth["D27Pin"]["namespace"]
                    or record.get("sourceRevision")!=result.get("revision") or result.get("namespace")!=record["sourceNamespace"]):
                fail("D27 result was not an actual pinned Theme invocation")
    read = lambda key: steps[key]["result"]
    first = truth["D27Pin"]["revision"]
    history = read("history")["revisions"]
    chain = [read("reopen-"+key)["revision"] for key in ("shared","local","initial")]
    if ([row["revision"] for row in history]!=chain or len(set(chain))!=3
            or any(history[i]["parents"]!=[chain[i+1]] for i in range(2))):
        fail("D27 native history did not retain both actual parent revisions")
    if any(read("reopen-"+key)["revision"]!=first for key in ("initial","old","failure-initial","failure-final")):
        fail("D27 replay or rejection used another signed revision")
    for phase, parent in (("local",first),("shared",read("reopen-local")["revision"])):
        if steps["reopen-"+phase]["observation"]["physicalHead"]["parents"]!=[parent]:
            fail("D27 signed physical publication does not have the one pre-admitted parent")
    for phase in D27_PHASES:
        stem = "historic" if phase=="historical" else phase
        study = read("study-"+phase)
        if len(study["realizations"])!=2 or len(study["artifacts"])!=2:
            fail("D27 requires a real pair at every phase")
        for i,(side,other) in enumerate((("a","b"),("b","a"))):
            key = phase+"-"+side
            view,selection = read("view-"+key), read("select-"+key)
            direct, sibling = read(stem+"-"+side), read(stem+"-"+other)
            plates = direct["result"]["content"]["theme.representations"]
            forbidden = sibling["result"]["content"]["theme.representations"]
            realized = study["realizations"][i]
            with reserved(budget, 4*sum(inventory((plates,forbidden,realized["bindingIDs"])).values())+4096):
                budget.charge(work=64+len(plates)+len(forbidden))
                if not plates or not forbidden or set(plates)&set(forbidden):
                    fail("D27 needs separate complete representations for both actual versions")
                for display in (view,selection):
                    hydrated = display["projection"]["theme"]["hydrated"]
                    budget.charge(work=len(hydrated))
                    if (not isinstance(hydrated,list) or not hydrated or not set(forbidden).isdisjoint(hydrated)
                            or display is view and not set(plates).issubset(hydrated)):
                        fail("D27 view did not hydrate its own complete plates or touched the other version")
            if (direct["revision"]!=study["revision"] or realized["themeSource"]["revision"]!=study["revision"]
                    or truth["D27FocalRule"] not in realized["themeSource"]["mandatoryRules"]
                    or any(selection["context"].get(field) is None for field in
                           ("requirements","dependencies","variation","interaction","verification"))):
                fail("D27 selected authority, mandatory focal rule or actual interaction witness missing")
            scene = read(phase+"-scene-"+side)["result"]
            index = realized["selection"]["solutionIndex"]
            if type(index) is not int or not 0<=index<len(scene["solutions"]):
                fail("D27 study selected an absent native construction")
            solution = scene["solutions"][index]
            selected = truth["D27Subjects"][side]
            if (scene["version"]!=truth["D27Versions"][side] or solution.get("lightTargets")!=realized["lightTargets"]
                    or solution["lightTargets"].get(truth["D27RatioRule"])!=direct["result"]["rules"][truth["D27RatioRule"]]["parameters"]["ratio"]):
                fail("D27 actual light objective differs from the currently resolved specialization")
            for role, expected in selected.items():
                actual = solution["bindings"].get(role,[])
                budget.charge(work=len(actual)+len(expected))
                if (len(actual)!=len(expected) or [row["candidate"]["id"] for row in actual]!=expected
                        or realized["bindingIDs"].get(role)!=expected):
                    fail("D27 ordinary construction and resulting study do not bind the actual one/two subject roster")


def freeze_visual_task(trial, *, identity, profile, gate, evidence, independent_group, stratum,
                       instrument_pins, worked_observations, worked_equations, annex_clauses, budget):
    """Join the WP03 scenario to the real global CompleteProductPlan.

    No pin is minted here. Each independently owned actual evaluator must
    already be allocated by the later host. The global plan still demands
    coverage of ALL D/G/Annex obligations and all sixteen derivatives.
    """
    from .conformance import GATE_OBSERVABLES
    from .checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS
    from .native_evaluation import observed_fingerprint
    fixture = trial["fixture"]
    if gate not in GATE_OBSERVABLES or profile not in {"K03", "K04", "E01", "E02"} or fixture is not None and fixture not in REQUIRED_OBSERVATIONS:
        fail("This allocation must belong to WP03 and the controlling trace registry")
    equations = list(worked_equations)
    allowed = {fixture + "/" + key for key in numerical_references(fixture)} if fixture is not None else set()
    if len(set(equations)) != len(equations) or not set(equations) <= allowed:
        fail("Worked equation selection is not part of this controlling trace")
    observables = sorted(set(instrument_pins) - set(equations))
    if (not observables or not set(observables) <= GATE_OBSERVABLES[gate] or
            not set(worked_observations) <= set(REQUIRED_OBSERVATIONS.get(fixture, ())) or
            not set(worked_observations.values()) <= set(observables)):
        fail("Independent observable pins must match the exact controlling gate and trace roles")
    for key, pin in instrument_pins.items():
        if (not isinstance(pin, dict) or set(pin) != {"identity", "owner", "revision", "kind"}
                or not isinstance(pin["revision"], str) or not re.fullmatch(r"[0-9a-f]{64}", pin["revision"])
                or pin["kind"] not in {"exact", "empirical"} or not pin["identity"] or not pin["owner"]):
            fail("Each independent instrument requires its actual immutable signed owner pin")
        if key in equations and (pin["identity"] != key or pin["kind"] != "exact"):
            fail("Each exact worked equation needs its own real named independent instrument")
    if not set(equations) <= set(instrument_pins):
        fail("Every selected worked equation needs its actual evaluator")
    if any(pin["kind"] == "empirical" for pin in instrument_pins.values()) and "baseline" not in trial["request"]["experiments"]:
        fail("Empirical gates must retain a real independently allocated paired baseline")
    task = {"identity": name(identity), "profile": profile, "gate": gate,
            "evidence": name(evidence), "independent_group": name(independent_group), "stratum": name(stratum),
            "fixtures": [fixture] if fixture is not None else [], "observables": observables, "workedEquations": equations,
            "workedObservations": {fixture: deepcopy(worked_observations)} if worked_observations else {},
            "annexClauses": list(annex_clauses), "instruments": deepcopy(instrument_pins),
            "requestDigest": observed_fingerprint(trial["request"], budget),
            "truthDigest": observed_fingerprint(trial["truth"], budget)}
    return {"frozenTask": task, "executionTask": {
        **{key: task[key] for key in ("identity", "profile", "evidence", "independent_group", "stratum")},
        "request": deepcopy(trial["request"]), "truth": deepcopy(trial["truth"])}}


# Independently frozen selectors address the actual file's variable semantic
# identities, not fixed illustrative schemas or generated expected records.
# The same descriptors are compiled into the independent owner's signed file.
def actual_selector(path, *, steps=None):
    if not isinstance(path, str) or not path.startswith("/native_state/steps/"):
        fail("A visual semantic witness must address an actual native execution result")
    parts = path.split("/")
    if len(parts) < 6 or parts[4] != "result" or steps is not None and parts[3] not in steps:
        fail("A visual witness cannot substitute request, expected state, or an unrelated operation")
    if any(part in {"request", "expected", "success", "accepted", "hardValid"} for part in parts[5:]):
        fail("A producer-supplied success flag cannot stand for independent visual observation")
    return path


def truth_check(actual, expected, relation="equal"):
    if not isinstance(expected, str) or not expected.startswith("/"):
        fail("Independent expected observation must be separately sealed")
    return {"actual": actual, "truth": expected, "relation": relation}


def numeric_witness(metric, *, components, truth, tolerance, export_policy,
                    max_input_bytes, maximum_elements, maximum_checks):
    descriptor = {"operation": "evaluation.measure/" + metric,
        "export_policy": deepcopy(export_policy), "max_input_bytes": positive(max_input_bytes),
        "specification": {"schema": "asterion.independent-measurement/1", "metric": metric,
            "measure": "numeric", "kind": "exact", "actual": "", "actualComponents": deepcopy(components),
            "truth": truth, "maximumLoss": tolerance, "scale": 1, "aggregation": "maximum",
            "maximumElements": positive(maximum_elements), "maximumChecks": positive(maximum_checks),
            "observationScope": "Independently recomputed actual geometry/physical operands; no unobserved claims"}}
    compile_instrument(descriptor)
    return descriptor


def d02_instruments(*, anchors, temple, curves, bands, extent, regions,
                    selectors, tolerances, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """D02 actual cage motion, preserved anchors, curve gating and material law.

    The selectors identify records of the actual owned Style operation. The
    independent truth holds fixed anchors, the permitted temple interval, the
    independently admitted curve identities and expected separate material
    bands. Its raster is measured only from E01's independently decoded PNG.
    """
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    if set(anchors) != {"chin", "left-eye", "right-eye"} or set(bands) != {"rough", "eye"}:
        fail("D02 requires each protected anchor and both material-specific responses")
    style = lambda path: actual_selector(path, steps={"style-passes"})
    checks = [truth_check(style(anchors[key]), "/D02Geometry/anchors/" + key) for key in sorted(anchors)]
    image_checks = [eq("/extent", list(extent)), eq("/extentMatches", True), eq("/mediaType", "image/png")]
    if not regions:
        fail("D02 requires independent registered raster observations")
    for region in regions:
        escaped = name(region).replace("~", "~0").replace("/", "~1")
        image_checks.append(eq("/regions/" + escaped + "/paletteCriterionMet", True))
    return [
        exact_measure("D02/cage_edit", "", [
            truth_check(style(temple), "/D02Geometry/templeInterval/0", "greater-or-equal"),
            truth_check(style(temple), "/D02Geometry/templeInterval/1", "less-or-equal")], **args),
        exact_measure("D02/protected_anchors", "", checks, **args),
        exact_measure("D02/curve_gating", "", [
            truth_check(style(curves), "/D02Geometry/curveIdentities", "exact-set")], **args),
        exact_measure("D02/material_bands", "", [
            truth_check(style(bands["rough"]), "/D02Geometry/roughBand"),
            truth_check(style(bands["eye"]), "/D02Geometry/eyeBand")], **args),
        exact_measure("D02/actual_raster", "/independentVisual/images/flat", image_checks, **args),
        exact_measure("D02/immutable_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args),
        *numerical_instruments("D02", selectors=selectors, tolerances=tolerances,
            maximum_checks=maximum_checks, **args)]


def d03_instruments(*, role_paths, contact_components, visibility_components, light_components,
                    extent, regions, selectors, tolerances, export_policy, max_input_bytes,
                    maximum_elements, maximum_checks):
    """D03 independent exact branch operands and actual rendered versions."""
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    n_args = {**args, "maximum_checks": maximum_checks}
    if not role_paths or len(contact_components) != 2 or len(visibility_components) != 2 or len(light_components) != 2:
        fail("D03 needs actual role, corrected-contact, occluder and lighting operands")
    if any(c.get("operation") != "distance" for c in contact_components) or any(
            c.get("operation") != "segment-triangle" for c in visibility_components + light_components):
        fail("D03 uses independent geometric distances and ray/triangle intersections")
    for c in contact_components + visibility_components + light_components:
        for path in c["pointers"]:
            actual_selector(path, steps={"frontal", "occluded", "blocked-light", "repaired"})
    role_checks = [truth_check(actual_selector(path, steps={"frontal", "repaired"}),
                               "/D03Roles/" + key.replace("~", "~0").replace("/", "~1"))
                   for key, path in sorted(role_paths.items())]
    render_checks = []
    if set(regions) != {"version-a", "version-b"}:
        fail("D03 independently observes both complete version renders")
    for identity, keys in regions.items():
        root = "/images/" + identity
        render_checks.extend([eq(root + "/extent", list(extent)), eq(root + "/mediaType", "image/png")])
        if not keys:
            fail("Each D03 rendered version needs registered independent regions")
        render_checks.extend(eq(root + "/regions/" + name(key).replace("~", "~0").replace("/", "~1") +
                                "/paletteCriterionMet", True) for key in keys)
    return [
        exact_measure("D03/role_binding", "", role_checks, **args),
        numeric_witness("D03/contact_ik", components=contact_components, truth="/D03Contact", tolerance=.003, **n_args),
        numeric_witness("D03/visibility_ray", components=visibility_components, truth="/D03Visibility", tolerance=0, **n_args),
        numeric_witness("D03/lighting_occluder_branch", components=light_components, truth="/D03LightOcclusion", tolerance=0, **n_args),
        exact_measure("D03/complete_versions", "", [eq("/native_state/receiverUnchanged", True),
            *[check for side in ("a", "b") for check in (
                eq(result_path("resolve-" + side, "/result/state"), "resolved"),
                truth_check(result_path("resolve-" + side, "/result/version"), "/D03Versions/" + side))]], **args),
        exact_measure("D03/actual_render", "/independentVisual", render_checks, **args),
        *numerical_instruments("D03", selectors=selectors, tolerances=tolerances,
            maximum_checks=maximum_checks, **args)]


def d06_instruments(*, contact_components, occlusion_components, extent, selectors,
                    tolerances, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """D06 native cooperation identity, geometry repair and conventional mark."""
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    n_args = {**args, "maximum_checks": maximum_checks}
    if len(contact_components) != 1 or contact_components[0].get("operation") != "distance" or len(occlusion_components) != 2 or any(
            c.get("operation") != "segment-triangle" for c in occlusion_components):
        fail("D06 requires independent contact distance and before/after occluder intersections")
    for c in contact_components + occlusion_components:
        for path in c["pointers"]:
            actual_selector(path, steps={"construction", "output"})
    root = result_path("construction", "/records/0/payload/knowledgeCooperation")
    checks = []
    for path, role, contract in (("/characters/0/invocation", "character", "asterion.character.correspondence/1"),
            ("/theme/invocation", "theme", "asterion.theme.construct/1"),
            ("/style/invocation", "style", "asterion.style.apply/1")):
        checks.extend([eq(path + "/contract", contract),
            truth_check(path + "/source/namespace", "/D06Pins/" + role + "/namespace"),
            truth_check(path + "/source/revision", "/D06Pins/" + role + "/revision")])
    checks.extend([eq("/receiverTrainingRequired", False), eq("/canonicalMutation", False)])
    return [
        exact_measure("D06/three_native_knowledge_calls", root, checks, **args),
        exact_measure("D06/no_methodology_grant", result_path("start"), [
            truth_check("/capturedSourceProfiles", "/D06Scope/sourceProfiles"),
            truth_check("/capturedEntry", "/D06Scope/entry")], **args),
        numeric_witness("D06/contact_repair", components=contact_components, truth="/D06Contact", tolerance=.003, **n_args),
        numeric_witness("D06/occlusion_repair", components=occlusion_components, truth="/D06Occlusion", tolerance=0, **n_args),
        exact_measure("D06/mark_raster", "/independentVisual/images/flat", [
            eq("/regions/left-eye-mark/paletteCriterionMet", True), eq("/regions/hair-shadow/paletteCriterionMet", True)], **args),
        exact_measure("D06/independent_png", "/independentVisual/images/flat", [
            eq("/extent", list(extent)), eq("/extentMatches", True), eq("/mediaType", "image/png")], **args),
        *numerical_instruments("D06", selectors=selectors, tolerances=tolerances,
            maximum_checks=maximum_checks, **args)]


def _image_set(prefix, minimum, maximum):
    return {"prefix": prefix, "pointer": "/artifacts", "mediaType": "image/png",
            "minimumCount": minimum, "maximumCount": maximum}


def _set_trial(experiment, *, kind, extent, grid, minimum, count, attempts, maximum_bytes, immutable):
    import math
    if not isinstance(extent, (tuple, list)) or len(extent) != 2 or any(type(v) is not int or v <= 0 for v in extent):
        fail("Visual study requires its independently allocated complete canvas")
    if (not isinstance(grid, (tuple, list)) or len(grid) != 2
            or any(type(v) is not int or not 1 <= v <= min(64, dimension) for v, dimension in zip(grid, extent))
            or type(minimum) not in (int, float) or not math.isfinite(minimum) or not 0 < minimum <= 1):
        fail("A distinct-output trial needs its independent composition witness and threshold")
    if "visual" not in immutable:
        fail("The visual producer must remain an unchanged native closure")
    experiment["immutableReceivers"] = list(immutable)
    return {"fixture": None, "request": {"experiments": {"candidate": experiment},
        "visualSetObservations": {"candidate": {"complete": {
            "kind": kind, "prefix": "image", "reader": reader(extent, maximum_bytes),
            "truthKey": "VisualSet", "recordStep": "construction", "recordPointer": "/records/0/payload"}}}},
        "truth": {"VisualSet": {"extent": list(extent), "grid": list(grid),
            "minimumDistance": minimum, "requestedCount": count, "maximumAttempts": attempts}}}


def matched_visual_study(action_object, *, instruction, seed, baseline, candidate, changed_roles,
                         extent, grid, minimum_distance, limits, maximum_bytes, immutable=("visual",)):
    """Actual two full-resolution productions in the signed shared-Knowledge study."""
    from .visual_knowledge_native import visual_knowledge_defaults
    shared_roles = set(visual_knowledge_defaults())
    if (not isinstance(baseline, dict) or not isinstance(candidate, dict) or set(baseline) != set(candidate)
            or not isinstance(changed_roles, (list, tuple)) or not changed_roles or len(set(changed_roles)) != len(changed_roles)
            or set(changed_roles) & ({"namespace", "revision", "seed", "nativeInputs"} | shared_roles)
            or {key for key in baseline if baseline[key] != candidate[key]} != set(changed_roles)
            or baseline.get("seed") != seed or candidate.get("seed") != seed
            or any([side.get("width"), side.get("height")] != list(extent) for side in (baseline, candidate))):
        fail("The actual matched study must change only its frozen production controls, not original inputs or shared Knowledge")
    # Freeze and verify the plans with the same seed on both sides, but the
    # actual ordinary action takes that seed only at the task root and
    # authorizes selected clips at its signed shared cooperation ports.
    def side_controls(side):
        return {key: deepcopy(value) for key,value in side.items() if key != "seed" and key not in shared_roles}
    shared = {key: deepcopy(baseline[key]) for key in sorted(shared_roles & set(baseline))}
    experiment = task_steps(action_object, {"instruction": name(instruction), "seed": seed,
        "baselineInputs": side_controls(baseline), "candidateInputs": side_controls(candidate),
        "changedInputRoles": list(changed_roles), **shared}, limits, action="compare",
        artifact_sets=[_image_set("image", 2, 2)])
    trial = _set_trial(experiment, kind="matched-study", extent=extent, grid=grid, minimum=minimum_distance,
        count=2, attempts=2, maximum_bytes=maximum_bytes, immutable=immutable)
    trial["truth"]["StudyControls"] = {"changedRoles": list(changed_roles), "seed": seed}
    return trial


def composition_portfolio_trial(action_object, *, instruction, seed, production_inputs, requested_count,
                                maximum_attempts, producer_screening_distance, extent, grid,
                                independent_minimum_distance, limits, maximum_bytes, immutable=("visual",)):
    """Exercise all bounded attempts of the actual native portfolio producer."""
    import math
    if (type(requested_count) is not int or type(maximum_attempts) is not int or not 2 <= requested_count <= maximum_attempts <= 8
            or type(producer_screening_distance) not in (int, float)
            or not math.isfinite(producer_screening_distance) or not 0 < producer_screening_distance <= 1
            or not isinstance(production_inputs, dict) or [production_inputs.get("width"), production_inputs.get("height")] != list(extent)
            or production_inputs.get("nativeEdit") is not None or production_inputs.get("nativeProtection") is not None):
        fail("Composition alternatives require an actual original-production scope, complete canvas and bounded attempts")
    experiment = task_steps(action_object, {"instruction": name(instruction), "seed": seed,
        "productionInputs": deepcopy(production_inputs), "candidateCount": requested_count,
        "maximumAttempts": maximum_attempts, "minimumCompositionDistance": producer_screening_distance}, limits,
        artifact_sets=[_image_set("image", 1, maximum_attempts)])
    return _set_trial(experiment, kind="portfolio", extent=extent, grid=grid, minimum=independent_minimum_distance,
        count=requested_count, attempts=maximum_attempts, maximum_bytes=maximum_bytes, immutable=immutable)


def visual_set_instruments(*, metric_prefix, requested_count, maximum_attempts, extent,
                           export_policy, max_input_bytes, maximum_elements, matched=False):
    """Complete membership and pairwise differentiation, not artistic acceptance."""
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    if not 2 <= requested_count <= maximum_attempts <= 8:
        fail("A complete independent image set needs an admitted count")
    result = [
        exact_measure(name(metric_prefix) + "/complete_images", "/independentVisual/sets/complete", [
            eq("/completeMembership", True), eq("/allExtentsMatch", True),
            eq("/requestedCount", requested_count),
            {"actual": "/attemptedCount", "literal": maximum_attempts, "relation": "less-or-equal"},
            {"actual": "/selectedCount", "literal": requested_count, "relation": "greater-or-equal"}], **args),
        exact_measure(metric_prefix + "/all_selected_pairs", "/independentVisual/sets/complete", [
            eq("/allSelectedPairsMeet", True), eq("/independentArtisticReviewRequired", True)], **args),
        exact_measure(metric_prefix + "/unchanged_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args)]
    if matched:
        result.append(exact_measure(metric_prefix + "/matched_controls", result_path("construction", "/records/0/payload/construction"), [
            truth_check("/actualChangedInputRoles", "/StudyControls/changedRoles"),
            truth_check("/matchedInputs/baseline/seed", "/StudyControls/seed"),
            truth_check("/matchedInputs/candidate/seed", "/StudyControls/seed"),
            eq("/matchedInputs/baseline/width", extent[0]), eq("/matchedInputs/baseline/height", extent[1]),
            eq("/matchedInputs/candidate/width", extent[0]), eq("/matchedInputs/candidate/height", extent[1]),
            *[relative_equal("/matchedInputs/baseline/"+role, "/matchedInputs/candidate/"+role) for role in (
                "nativeInputs","characterSources","characterSelections","themeSource","themeSelection","styleKnowledgeSource","styleSelection")],
            relative_different("/baseline/object", "/candidate/object"),
            relative_different("/baseline/construction", "/candidate/construction")], **args))
    return result


def paired_visual_quality(candidate, baseline, *, metric, reviewer_namespace, reviewer_keys,
                          reviewer_role, criterion, protected_truth, export_policy, max_input_bytes,
                          maximum_elements, kind="empirical", require_native=False):
    """Use the existing independently signed actual-output review instrument.

    The baseline is another frozen real trial, not an expected PNG or score.
    The later reviewer independently observes the exact retained artifacts;
    this constructor cannot create, sign or preanswer a judgment.
    """
    if candidate["fixture"] != baseline["fixture"]:
        fail("Paired visual review must compare the same frozen scenario")
    if kind not in {"exact", "empirical"} or type(require_native) is not bool:
        fail("The actual human review policy must be explicitly allocated")
    trial = deepcopy(candidate)
    if "baseline" in trial["request"]["experiments"]:
        fail("The independent baseline cannot replace another frozen execution")
    trial["request"]["experiments"]["baseline"] = deepcopy(baseline["request"]["experiments"]["candidate"])
    # Baseline observation policies and protected truth are separately scoped.
    for category in ("visualImageObservations", "visualObservations", "visualSetObservations", "radiometricObservations"):
        if category not in baseline["request"]:
            continue
        policies = deepcopy(baseline["request"][category]["candidate"])
        for policy in policies.values():
            old = policy["truthKey"]
            new = "Baseline/" + old
            if new in trial["truth"] and trial["truth"][new] != baseline["truth"][old]:
                fail("Baseline evidence has conflicting frozen truth")
            trial["truth"][new] = deepcopy(baseline["truth"][old])
            policy["truthKey"] = new
        trial["request"].setdefault(category, {})["baseline"] = policies
    if "outputObservations" in baseline["request"]:
        trial["request"].setdefault("outputObservations", {})["baseline"] = deepcopy(baseline["request"]["outputObservations"]["candidate"])
    review_key = "ProtectedReview"
    if review_key in trial["truth"] or not isinstance(protected_truth, dict):
        fail("The independent review must have its separately sealed policy digest and scope")
    trial["truth"][review_key] = deepcopy(protected_truth)
    spec = {"schema": "asterion.independent-measurement/1", "metric": name(metric), "measure": "owner-review",
        "kind": kind, "actual": "", "truth": "/" + review_key, "maximumElements": positive(maximum_elements),
        "maximumChecks": 1, "reviewerNamespace": reviewer_namespace, "reviewerKeys": deepcopy(reviewer_keys),
        "reviewerRole": name(reviewer_role), "reviewCriterion": name(criterion),
        "requireBlinded": not require_native, "requireNativeInspection": require_native,
        "observationScope": "Authenticated independent review of actual retained visual outputs"}
    spec["lossNormalization" if kind == "empirical" else "maximumLoss"] = 1 if kind == "empirical" else 0
    descriptor = {"operation": "evaluation.measure/" + metric, "specification": spec,
                  "export_policy": deepcopy(export_policy), "max_input_bytes": positive(max_input_bytes)}
    compile_instrument(descriptor)
    return trial, descriptor


def factorial_visual_cells(base_inputs, factor_levels, *, maximum_cells, include_spatial=False):
    """Build the complete independently allocated visual intervention matrix.

    Every factor level is a mapping of exact existing JSON-pointer roles to
    independently authored values. Factors must be disjoint; no candidate
    can choose which combinations are evaluated. A separately frozen seed
    and complete source closure are retained across the matrix.
    """
    from itertools import product
    from .native_experiments import exact_pointer
    expected = {"character", "theme", "style"} | ({"camera", "lighting"} if include_spatial else set())
    if not isinstance(base_inputs, dict) or base_inputs.get("seed") is None or not isinstance(factor_levels, dict) or set(factor_levels) != expected:
        fail("Every applicable independent visual factor must be allocated, including spatial interventions when applicable")
    maximum = positive(maximum_cells)
    paths = {}
    choices = []
    total = 1
    for factor in sorted(expected):
        levels = factor_levels[factor]
        if not isinstance(levels, list) or len(levels) < 2 or any(not isinstance(level, dict) or not level for level in levels):
            fail("Each independent visual factor requires at least two actual role choices", factor=factor)
        selected = set(levels[0])
        if any(set(level) != selected for level in levels):
            fail("All factor levels must address the same exact native roles", factor=factor)
        for pointer in selected:
            if not isinstance(pointer, str) or not pointer.startswith("/") or pointer.split("/")[1] in {"seed", "namespace", "revision", "instruction", "width", "height"}:
                fail("A factorial intervention cannot alter its fixed brief, seed, receiver or canvas")
            exact_pointer(base_inputs, pointer)
            if any(pointer == prior or pointer.startswith(prior + "/") or prior.startswith(pointer + "/") for prior in paths):
                fail("Independent factor interventions overlap", factor=factor)
            paths[pointer] = factor
        if levels[0] != {pointer: exact_pointer(base_inputs, pointer) for pointer in selected}:
            fail("The first level must bind the actual preallocated baseline roles")
        from .contracts import digest
        if len({digest(level) for level in levels}) != len(levels):
            fail("A factorial trial cannot duplicate levels under new labels")
        total *= len(levels)
        if total > maximum:
            fail("Complete factorial matrix exceeds the independent host allocation")
        choices.append((factor, levels))
    cells = []
    for indices in product(*(range(len(levels)) for _, levels in choices)):
        inputs = deepcopy(base_inputs)
        labels = {}
        for (factor, levels), index in zip(choices, indices):
            labels[factor] = index
            for pointer, value in levels[index].items():
                parent, leaf = pointer.rsplit("/", 1)
                owner = exact_pointer(inputs, parent)
                key = leaf.replace("~1", "/").replace("~0", "~")
                if isinstance(owner, list):
                    owner[int(key)] = deepcopy(value)
                else:
                    owner[key] = deepcopy(value)
        cells.append({"levels": labels, "inputs": inputs})
    return cells


def physical_visual_trial(action_object, *, inputs, extent, regions, samples, radiance_intervals,
                          maximum_tiles, maximum_tile_pixels, limits, maximum_bytes, maximum_tile_bytes,
                          prefix=(), immutable=("visual",)):
    """Actual E02 full-sensor production with independent lossless witnesses."""
    if not isinstance(inputs, dict) or [inputs.get("width"), inputs.get("height")] != list(extent):
        fail("Physical production must request the independently allocated complete sensor")
    if not samples or set(samples) != set(radiance_intervals):
        fail("Each independent sensor point requires a separately allocated radiance interval")
    import math
    for interval in radiance_intervals.values():
        if (not isinstance(interval, list) or len(interval) != 2
                or any(type(v) not in (int, float) or not math.isfinite(v) or v < 0 for v in interval)
                or interval[1] < interval[0]):
            fail("Independent radiance intervals must be finite and ordered")
    experiment = task_steps(action_object, inputs, limits, prefix=prefix, artifact_sets=[
        _image_set("image", 1, 1),
        {"prefix": "radiometry", "pointer": "/artifacts", "mediaType": "application/json",
         "minimumCount": 1, "maximumCount": positive(maximum_tiles)}])
    if "visual" not in immutable:
        fail("The physical producer must retain its admitted executable closure")
    experiment["immutableReceivers"] = list(immutable)
    return {"fixture": None, "request": {"experiments": {"candidate": experiment},
        "visualImageObservations": {"candidate": {"flat": {"artifact": "image-0",
            "reader": reader(extent, maximum_bytes), "truthKey": "PhysicalImage"}}},
        "radiometricObservations": {"candidate": {"sensor": {"prefix": "radiometry",
            "reader": {"mediaTypes": ["application/json"], "maximumBytes": positive(maximum_tile_bytes)},
            "truthKey": "Sensor", "recordStep": "construction", "recordPointer": "/records/0/payload"}}}},
        "truth": {"PhysicalImage": {"extent": list(extent), "regions": deepcopy(regions)},
            "Sensor": {"extent": list(extent), "samples": deepcopy(samples), "maximumTiles": maximum_tiles,
                "maximumTilePixels": positive(maximum_tile_pixels)}, "RadianceIntervals": deepcopy(radiance_intervals)}}


def radiometric_instruments(*, samples, extent, export_policy, max_input_bytes, maximum_elements):
    """Test independently measured full-sensor coverage and radiance intervals."""
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    if not samples:
        fail("The independent physical gate cannot substitute a producer success flag for sample values")
    checks = [eq("/extent", list(extent)), eq("/coveredPixels", extent[0] * extent[1]),
              eq("/completeCoverage", True), eq("/allTransportComplete", True)]
    for key in samples:
        escaped = name(key).replace("~", "~0").replace("/", "~1")
        root = "/samples/" + escaped
        checks.extend([truth_check(root + "/coordinate", "/Sensor/samples/" + escaped),
            truth_check(root + "/minimumRadiance", "/RadianceIntervals/" + escaped + "/0", "greater-or-equal"),
            truth_check(root + "/maximumRadiance", "/RadianceIntervals/" + escaped + "/1", "less-or-equal")])
    return [exact_measure("E02/radiometric_response", "/independentVisual/radiometry/sensor", checks, **args),
            exact_measure("E02/independent_physical_png", "/independentVisual/images/flat", [
                eq("/extent", list(extent)), eq("/extentMatches", True), eq("/mediaType", "image/png")], **args),
            exact_measure("E02/immutable_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args)]


def visual_source_scope(pins, *, require_knowledge):
    """Freeze real signed source scopes, including the actual admitted entry.

    This is a fixture-specific scope, not a restriction on general Artwork.
    The independent owner supplies exact source and entry pins.
    """
    if not isinstance(pins, dict) or not isinstance(pins.get("sourceProfiles"), list) or not isinstance(pins.get("entry"), dict):
        fail("An independent visual authority trial needs its actual captured source and entry pins")
    rows = pins["sourceProfiles"]
    if not rows or any(not isinstance(row, dict) or set(row) != {"namespace", "revision", "profile"}
            or not isinstance(row["namespace"], str) or not row["namespace"] or not isinstance(row["revision"], str)
            or row["profile"] is not None and (not isinstance(row["profile"], str) or not row["profile"])
            or not re.fullmatch(r"[0-9a-f]{64}", row["revision"]) for row in rows):
        fail("Visual source authority must be an exact pinned manifest allocation")
    profiles = {row["profile"] for row in rows}
    required = {"E01", "K01", "K03", "K04"} if require_knowledge else {"E01"}
    if not required <= profiles or "K02" in profiles:
        fail("This ordinary visual fixture requires its independent Knowledge scope without a Methodology grant")
    if len({(row["namespace"], row["revision"]) for row in rows}) != len(rows):
        fail("Visual source pins cannot repeat")
    entry = pins["entry"]
    if not isinstance(entry.get("operation"), str) or not entry["operation"] or not any(
            row["profile"] == "E01" and row["namespace"] == entry.get("namespace") and row["revision"] == entry.get("revision") for row in rows):
        fail("Visual fixture must address its actual acquired E01 native entry")
    return {"sourceProfiles": deepcopy(sorted(rows, key=lambda row: (row["namespace"], row["revision"]))),
            "entry": deepcopy(entry)}


def d24_scope(trial, pins, *, export_policy, max_input_bytes, maximum_elements, require_knowledge):
    """Bind the no-compulsory-3D observation to actual native task admission."""
    if trial.get("fixture") != "D24":
        fail("The direct flat-art scope belongs to the actual D24 fixture")
    result = deepcopy(trial)
    result["truth"]["D24Scope"] = visual_source_scope(pins, require_knowledge=require_knowledge)
    result["truth"]["D24Scope"]["nativeInputRoles"] = ["source"] if "D24Edit" in trial["truth"] else []
    descriptor = exact_measure("D24/no_3d_dependency", "", [
        truth_check(result_path("start", "/capturedSourceProfiles"), "/D24Scope/sourceProfiles"),
        truth_check(result_path("start", "/capturedEntry"), "/D24Scope/entry"),
        eq(result_path("start", "/capturedInputScope/spatialInputPresent"), False),
        truth_check(result_path("start", "/capturedInputScope/nativeInputRoles"), "/D24Scope/nativeInputRoles"),
        eq(result_path("output", "/records/0/payload/native2D"), True)],
        export_policy=export_policy, max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)
    return result, descriptor


def factorial_visual_trials(action_object, *, base_inputs, factor_levels, maximum_cells,
                            extent, regions_by_cell, limits, maximum_bytes, include_spatial=False,
                            immutable=("visual", "character", "theme", "style")):
    """Materialize the complete independent intervention allocation as real recipes.

    No native operation is executed by this constructor; every future cell
    contains its own recoverable signed action and actual conventional reader.
    """
    cells = factorial_visual_cells(base_inputs, factor_levels, maximum_cells=maximum_cells, include_spatial=include_spatial)
    if not isinstance(regions_by_cell, list) or len(regions_by_cell) != len(cells):
        fail("Every independently allocated factorial cell needs its actual region evidence policy")
    trials = []
    for index, cell in enumerate(cells):
        if [cell["inputs"].get("width"), cell["inputs"].get("height")] != list(extent):
            fail("Factorial cell changed the fixed complete canvas")
        experiment = task_steps(action_object, cell["inputs"], limits)
        experiment["immutableReceivers"] = list(immutable)
        trials.append({"fixture": None, "request": {"experiments": {"candidate": experiment},
            "visualImageObservations": {"candidate": {"flat": {"artifact": "produced",
                "reader": reader(extent, maximum_bytes), "truthKey": "FactorialImage"}}}},
            "truth": {"FactorialImage": {"extent": list(extent), "regions": deepcopy(regions_by_cell[index])},
                "FactorialCell": {"index": index, "levels": cell["levels"], "cellCount": len(cells)}}})
    return trials

def d26_learned_visual_trial(action_object, *, knowledge, instruction, seed, extent, regions, limits,
                            maximum_bytes, model_weight, style_body, source_pins, optional_cache=None, phone_cache=None):
    """Actual unfamiliar Knowledge through the owned global image-native model.

    The omission copies are independently host-allocated physical variants
    of the same signed files. Their paths never enter the recipe. A missing
    required byte is tested by the actual independent package reader.
    """
    required = {"characterSources", "characterSelections", "styleKnowledgeSource", "styleSelection"}
    if not isinstance(knowledge, dict) or not required <= set(knowledge) or any(not knowledge[key] for key in required):
        fail("D26 must use actual independently authored unfamiliar Character and learned Style Knowledge")
    if not isinstance(source_pins, dict) or set(source_pins) != {"character", "style"}:
        fail("D26 requires separately frozen unfamiliar Knowledge source pins")
    for pin in source_pins.values():
        if (not isinstance(pin, dict) or set(pin) != {"namespace", "revision"} or not isinstance(pin["namespace"], str)
                or not pin["namespace"] or not isinstance(pin["revision"], str) or not re.fullmatch(r"[0-9a-f]{64}", pin["revision"])):
            fail("D26 must select actual pinned unfamiliar Knowledge")
    selection = knowledge["styleSelection"]
    protected = selection.get("protectedFeatures") if isinstance(selection, dict) else None
    if (not isinstance(protected, list) or not protected
            or any(not isinstance(value, str) or not value for value in protected) or len(set(protected)) != len(protected)):
        fail("D26 learned Style must preserve a nonempty selection of distinct actual identity features")
    # Android compiled caches are external to the file. An additional
    # removable locator may be exercised, but is not cache evidence.
    omissions = (("missing-weight", "visual-original", model_weight), ("missing-style-body", "style", style_body))
    if optional_cache is not None:
        omissions += (("missing-cache", "visual-original", optional_cache),)
    if any(not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{64}", value) for _, _, value in omissions) or model_weight == optional_cache:
        fail("D26 requires actual independent learned-body, parameter and optional-cache digests")
    prefix = [{"id": "owned-" + role, "kind": "closure", "file": role}
              for role in ("visual", "visual-original", "character", "style")]
    prefix.append({"id": "flow-coordinate", "kind": "flowTrainingCoordinate", "file": "visual",
                   "target": .8, "noise": -.2, "time": .25})
    prefix.extend({"id": key, "kind": "closureVariant", "file": role, "variant": key, "omittedDigest": value,
                   **({"executionFileRole": "visual"} if key == "missing-cache" else {})}
                  for key, role, value in omissions)
    immutable = ("visual", "visual-original", "character", "style") + (("theme",) if knowledge.get("themeSource") else ())
    result = flat_image_trial(action_object, instruction=instruction, seed=seed, extent=extent,
                              regions=regions, limits=limits, maximum_bytes=maximum_bytes, knowledge=knowledge,
                              immutable=immutable, identity="D26", prefix=prefix)
    result["truth"]["D26Pins"] = deepcopy(source_pins)
    result["truth"]["D26ProtectedFeatures"] = deepcopy(protected)
    if phone_cache is not None:
        from .d26_visual_omission import cache_scope
        result["truth"]["D26PhoneCache"] = cache_scope(phone_cache)
    result["truth"]["D26Omissions"] = {key: value for key, _, value in omissions}
    result["truth"]["worked"] = {"D26": numerical_references("D26")}
    return result


def d26_visual_instruments(*, extent, regions, export_policy, max_input_bytes, maximum_elements):
    """Independent byte-closure and actual learned visual observations only.

    The actual compiled-cache comparison uses a separately signed phone
    observation of the same selected revision. The acquired parameter and signed Style
    dispatcher must belong to that actual production, not unrelated required
    bytes. Independent artistic quality remains a separate observation.
    """
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    weight = result_path("missing-weight", "/d26Omission")
    style = result_path("missing-style-body", "/d26Omission")
    entry = result_path("start", "/capturedEntry")
    style_call = result_path("construction", "/records/0/payload/knowledgeCooperation/style/invocation")
    parameter_checks = [
        eq(weight + "/profile", "E01"), eq(weight + "/reachableParameter", True),
        nonzero(weight + "/parameterBytes"),
        truth_check(weight + "/removedDigest", "/D26Omissions/missing-weight"),
        relative_equal(weight + "/producerOperation", entry + "/operation"),
        relative_equal(weight + "/producerMechanism", entry + "/mechanism"),
        relative_equal(result_path("missing-weight", "/namespace"), entry + "/namespace"),
        relative_equal(result_path("missing-weight", "/revision"), entry + "/revision"),
        relative_equal(result_path("missing-weight", "/signedManifestChunk"), result_path("owned-visual", "/signedManifestChunk")),
        eq(result_path("start", "/capturedInputScope/nativeInputRoles"), []),
        eq(result_path("start", "/capturedInputScope/spatialInputPresent"), False)]
    deletion_checks = [*parameter_checks,
        eq(style + "/profile", "K04"), eq(style + "/operation", "style.apply"),
        eq(style + "/learnedStyle", True), nonzero(style + "/parameterBytes"),
        truth_check(style + "/removedDigest", "/D26Omissions/missing-style-body"),
        relative_equal(style + "/bodySha256", style_call + "/receipt/body"),
        relative_equal(result_path("missing-style-body", "/signedManifestChunk"), result_path("owned-style", "/signedManifestChunk")),
        *[truth_check(result_path("missing-style-body", "/" + pin), "/D26Pins/style/" + pin) for pin in ("namespace", "revision")],
        *[truth_check(style_call + "/source/" + pin, "/D26Pins/style/" + pin) for pin in ("namespace", "revision")]]
    result = [exact_measure("D26/owned_global_learned_closure", "", [
        *parameter_checks, eq(result_path("owned-visual", "/materialized"), True),
        eq(result_path("owned-style", "/materialized"), True),
        eq(result_path("output", "/records/0/payload/native2D"), True)], **args),
        exact_measure("D26/actual_parameters", "", parameter_checks, **args),
        exact_measure("D26/immutable_receiver", "/native_state", [eq("/receiverUnchanged", True)], **args)]
    for key in ("missing-weight", "missing-style-body"):
        root = result_path(key)
        checks = [truth_check(root + "/omittedDigest", "/D26Omissions/" + key),
            eq(root + "/actualLocatorAbsent", True), eq(root + "/requiredClosureRejected", True),
            eq(root + "/omittedKind", 6), nonzero(root + "/omittedRawBytes")]
        deletion_checks.extend(checks)
        result.append(exact_measure("D26/" + key, "", checks, **args))
    result.append(exact_measure("D26/owned_weight_deletion_rejected", "", deletion_checks, **args))
    from .d26_visual_omission import CACHE_OUTPUT
    physical = "/conventional/" + CACHE_OUTPUT
    result.append(exact_measure("D26/cache_deletion_survives", "", [
        truth_check(physical + "/backend", "/D26PhoneCache/backend"),
        truth_check(physical + "/caseNonce", "/D26PhoneCache/caseNonce"),
        truth_check(physical + "/requestSha256", "/D26PhoneCache/requestSha256"),
        eq(physical + "/processCachesDiscarded", True), eq(physical + "/persistentCacheRequired", False),
        nonzero(physical + "/actualRemovedCache/bytes"), eq(physical + "/cold/actualOutput/mediaType", "image/png"),
        relative_equal(physical + "/signedSource/revision", entry + "/revision"),
        relative_equal(physical + "/signedSource/mechanism", weight + "/directMechanism"),
        relative_equal(physical + "/built/actualOutput", physical + "/warm/actualOutput"),
        relative_equal(physical + "/warm/actualOutput", physical + "/cold/actualOutput"),
        *[nonzero(physical + "/" + phase + "/actualAcceleratorCalls") for phase in ("built", "warm", "cold")],
        eq("/independentVisual/images/flat/extentMatches", True)], **args))
    result.append(exact_measure("D26/optional_package_chunk_omission", "", [
        truth_check(result_path("missing-cache", "/omittedDigest"), "/D26Omissions/missing-cache"),
        eq(result_path("missing-cache", "/actualLocatorAbsent"), True),
        eq(result_path("missing-cache", "/requiredClosureUnchanged"), True),
        eq(result_path("missing-cache", "/executionFileRole"), "visual"),
        relative_equal(result_path("missing-cache", "/baselineClosureDigest"), result_path("owned-visual", "/closureDigest")),
        relative_equal(result_path("missing-cache", "/revision"), result_path("start", "/capturedEntry/revision")),
        eq(result_path("output", "/records/0/payload/native2D"), True),
        eq("/independentVisual/images/flat/extentMatches", True)], **args))
    root = result_path("construction", "/records/0/payload/knowledgeCooperation")
    checks = []
    for path, role, contract in (("/characters/0/invocation", "character", "asterion.character.correspondence/1"),
                                 ("/style/invocation", "style", "asterion.style.apply/1")):
        checks.extend([eq(path + "/contract", contract),
            truth_check(path + "/source/namespace", "/D26Pins/" + role + "/namespace"),
            truth_check(path + "/source/revision", "/D26Pins/" + role + "/revision")])
    result.append(exact_measure("D26/unfamiliar_knowledge", root, [*checks, eq("/receiverTrainingRequired", False),
        eq("/canonicalMutation", False)], **args))
    result.append(exact_measure("D26/actual_complete_png", "/independentVisual/images/flat", [
        eq("/extent", list(extent)), eq("/extentMatches", True), eq("/mediaType", "image/png"),
        *[eq("/regions/" + name(key).replace("~", "~0").replace("/", "~1") + "/paletteCriterionMet", True)
          for key in regions]], **args))
    return result


def d26_worked_instruments(*, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """Compare the actual shared training arithmetic with the independent rational reference."""
    return compile_worked_fixture("D26",
        selectors={"flow_training_coordinate_velocity": result_path("flow-coordinate", "/values")},
        tolerances={"flow_training_coordinate_velocity": 1e-12}, export_policy=export_policy,
        max_input_bytes=max_input_bytes, maximum_elements=maximum_elements, maximum_checks=maximum_checks)["independent_measurements"]
