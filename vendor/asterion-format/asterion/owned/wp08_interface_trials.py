"""Frozen Checkpoint 19 D29/G17 native-interface trials.

This source consumes independently allocated, actual signed derivative files,
their semantic identities and conventional media observations. It never
constructs illustrative substitutes, invokes a producer on import, or accepts
a screenshot, role declaration, or self-reported success as human UX proof.
"""
from __future__ import annotations

from copy import deepcopy
from uuid import UUID
from .contracts import OwnedFault
from .checkpoint19_worked_fixtures import SPECIFICATION_SHA256
from .independent_metrics import compile_instrument

PROFILES = tuple(f"K{i:02}" for i in range(1, 8)) + tuple(f"E{i:02}" for i in range(1, 10))
SECTIONS = {
    "K01": ("atlas",),
    "K02": ("purpose", "taxonomy", "laboratory"),
    "K03": ("overview", "systems", "relations", "versions"),
    "K04": ("overview", "grammar", "studies", "variation"),
    "K05": ("overview", "grammar", "studies", "variation"),
    "K06": ("overview", "dynamics", "interactions", "variation"),
    "K07": (),
    **{f"E{i:02}": ("laboratory", "intelligence", "evolution") for i in range(1, 10)},
}

def fail(message, **details):
    raise OwnedFault("invalid_interface_trial", message, **details)

def identity(value, label):
    if not isinstance(value, str) or not value.strip() or len(value) > 4096:
        fail("Independent fixture requires an actual bounded native identity", role=label)
    return value

def pointer(value, label):
    if not isinstance(value, str) or not value.startswith("/") or len(value) > 4096:
        fail("An actual observation requires an exact pointer", role=label)
    return value

def pin(value):
    if not isinstance(value, dict) or set(value) != {"namespace", "revision"}:
        fail("The independent allocation must pin the exact actual file")
    namespace = identity(value["namespace"], "namespace")
    try:
        canonical = str(UUID(namespace))
    except (ValueError, AttributeError):
        fail("The interface trial needs an actual native owner UUID")
    if canonical != namespace:
        fail("The interface trial needs a canonical native owner UUID")
    if len(identity(value["revision"], "revision")) != 64 or any(c not in "0123456789abcdef" for c in value["revision"]):
        fail("The interface trial needs an immutable revision digest")
    return deepcopy(value)

def req(step, profile, pins, method, **fields):
    return {"id": step, "file": profile, "request": {"method": method, **pins[profile], **fields}}

def result(step, path=""):
    return "/native_state/steps/" + step + "/result" + path

def exact(actual, literal):
    return {"actual": actual, "literal": deepcopy(literal), "relation": "equal"}

def from_truth(actual, truth, relation="equal"):
    return {"actual": actual, "truth": truth, "relation": relation}

def assertion_instrument(metric, checks, *, export_policy, max_input_bytes, maximum_elements):
    if not checks:
        fail("An interface invariant needs actual observations")
    descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy),
                  "max_input_bytes": max_input_bytes, "specification": {
                      "schema": "asterion.independent-measurement/1", "metric": metric,
                      "measure": "assertions", "kind": "exact", "actual": "", "truth": "",
                      "maximumLoss": 0, "maximumElements": maximum_elements,
                      "maximumChecks": len(checks), "checks": deepcopy(checks),
                      "observationScope": "Checkpoint19 D29/G17 actual pinned interface results; no UX or empirical acceptance from structure alone"}}
    compile_instrument(descriptor)
    return descriptor

def freeze_layout_trials(*, files, viewport, export_policy, max_input_bytes, maximum_elements):
    """Allocate every fixed derivative layout and actual native frame capture.

    The host must allocate all sixteen real source files before freezing this
    trial. Each human-facing file has its own output set for later device-
    native signed review; K07 receives no human presentation trial.
    """
    if set(files) != set(PROFILES):
        fail("D29 requires every one of the seven Knowledge and nine Executable profiles")
    pins = {profile: pin(files[profile]) for profile in PROFILES}
    if len({(p["namespace"], p["revision"]) for p in pins.values()}) != len(PROFILES):
        fail("Every derivative needs its own actual signed file")
    if (not isinstance(viewport, (list, tuple)) or len(viewport) != 2 or
            any(type(n) is not int or n <= 0 for n in viewport) or viewport[0]*viewport[1] > 16_777_216):
        fail("Use the independently allocated actual native viewport")
    trials = {}
    for profile in PROFILES:
        steps = [req("header", profile, pins, "derivativeDescribe", headerOnly=True)]
        checks = [exact(result("header", "/profile"), profile),
                  exact(result("header", "/revision"), pins[profile]["revision"]),
                  exact(result("header", "/humanFacing"), profile != "K07")]
        artifacts = []
        if profile == "K07":
            checks.append(exact(result("header", "/state"), "machine-only"))
            # A machine-only file must still expose its actual machine
            # operations. The independent host freezes the required operations.
        else:
            checks.append(exact(result("header", "/namespace"), pins[profile]["namespace"]))
            checks.append(exact(result("header", "/sections"), [
                {"id": section, "title": title, "loaded": False, "cards": []}
                for section, title in _titles(profile)]))
            for index, section in enumerate(SECTIONS[profile]):
                describe = "describe-" + section
                steps.append(req(describe, profile, pins, "derivativeDescribe", section=section))
                checks.extend([exact(result(describe, "/missing"), []),
                               exact(result(describe, f"/sections/{index}/id"), section),
                               exact(result(describe, f"/sections/{index}/loaded"), True)])
                steps.append(req("open-" + section, profile, pins, "viewSection", section=section))
                checks.append(exact(result("open-" + section, "/section"), section))
                artifact = profile + "-" + section + "-frame"
                steps.append({"id": "frame-" + section, "file": profile, "kind": "captureFrame",
                              "width": viewport[0], "height": viewport[1],
                              # Capture the actual selected section via ast_frame. A non-null
                              # view routes to ast_object_frame, which requires an object ID.
                              "view": None, "artifact": artifact})
                artifacts.append(artifact)
        metric = "D29/fixed-layout/" + profile
        trials[profile] = {
            "experiment": {"schema": "asterion.native-experiment/1", "steps": steps, "immutableReceivers": [profile]},
            "instruments": [assertion_instrument(metric, checks, export_policy=export_policy,
                max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)],
            "reviewArtifactIds": artifacts,
            "protectedTruth": {"interfaceLayout": profile},
        }
    return {"schema": "asterion.wp08-layout-allocation/1", "specificationSha256": SPECIFICATION_SHA256,
            "profiles": trials, "requiresIndependentActualDeviceReview": True, "executed": False}

def _titles(profile):
    mapping = {
        "atlas": "Character", "purpose": "Purpose & rules", "taxonomy": "Taxonomy",
        "laboratory": "Laboratory", "overview": "Overview", "systems": "Systems",
        "relations": "Relations", "versions": "Versions", "grammar": "Grammar",
        "studies": "Studies", "variation": "Variation", "dynamics": "Dynamics",
        "interactions": "Interactions", "intelligence": "Intelligence", "evolution": "Evolution",
    }
    return [(section, mapping[section]) for section in SECTIONS[profile]]

def freeze_character_theme_trial(*, files, equipment, plates, voice, version_systems,
                                 export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """Bind the concrete D29 equipment, plate, voice and version selections.

    IDs, palette values, audio attribution and selected systems come from an
    independent source owner, not the output being evaluated. Actual media
    handles are collected for conventional decoding by the existing runner.
    """
    if set(files) != {"K01", "K03"}:
        fail("D29 contextual fixture requires its exact Character and Theme")
    pins = {key: pin(value) for key, value in files.items()}
    if not isinstance(equipment, list) or len(equipment) != 2:
        fail("The worked trace requires two independently retained equipment assets")
    if not isinstance(plates, list) or len(plates) < 2:
        fail("Choose separate actual Character plates and their own palettes")
    if not isinstance(version_systems, list) or len(version_systems) < 2:
        fail("Choose distinct complete Theme versions and actual system identities")
    steps, checks = [], []
    selected_equipment, selected_plates, selected_versions = [], [], []
    equipment_plates = set()
    truth = {"plates": [], "voice": deepcopy(voice), "versions": []}
    for i, row in enumerate(equipment):
        if set(row) != {"object", "illustration", "mesh"}:
            fail("Equipment must identify its actual independent 2D and 3D assets")
        objects = [identity(row[key], key) for key in ("object", "illustration", "mesh")]
        if len(set(objects)) != 3:
            fail("An independent equipment asset cannot alias its visual representations")
        selected_equipment.extend(objects)
        equipment_plates.add(row["illustration"])
        step = f"equipment-{i}"
        steps.append(req(step, "K01", pins, "derivativeSelect", object=row["object"]))
        checks.extend([exact(result(step, "/content/id"), row["object"]),
                       exact(result(step, "/content/medium"), "independent-asset"),
                       exact(result(step, "/content/illustration/id"), row["illustration"]),
                       exact(result(step, "/content/mesh/id"), row["mesh"])])
    if len(set(selected_equipment)) != len(selected_equipment):
        fail("The two independent equipment assets must be distinct")
    for i, row in enumerate(plates):
        if set(row) != {"object", "palette", "nativePath"} or not row["palette"]:
            fail("Each selected plate must have an independently held nonempty palette")
        object_id = identity(row["object"], "plate")
        selected_plates.append(object_id)
        step = f"plate-{i}"
        steps.append(req(step, "K01", pins, "derivativeSelect", object=object_id,
                         nativePath=pointer(row["nativePath"], "plate palette")))
        truth["plates"].append(deepcopy(row))
        checks.extend([exact(result(step, "/content/id"), object_id),
                       from_truth(result(step, "/content/palette"), f"/plates/{i}/palette")])
    if len(set(selected_plates)) != len(selected_plates):
        fail("Palette verification must address distinct actual plates")
    missing = equipment_plates - set(selected_plates)
    if missing:
        fail("Each selected equipment card needs a palette witness for its actual linked plate", missing=sorted(missing))
    if not isinstance(voice, dict) or set(voice) != {"object", "attributionPath", "attribution", "resourcePointer"}:
        fail("The Character voice needs an actual independently attributed audio sample")
    voice_id = identity(voice["object"], "voice")
    voice_path = pointer(voice["attributionPath"], "voice attribution")
    voice_step = req("voice", "K01", pins, "derivativeSelect", object=voice_id)
    voice_step["artifacts"] = [{"id": "character-attributed-voice", "pointer": pointer(voice["resourcePointer"], "voice resource")}]
    steps.extend([voice_step, req("voice-media", "K01", pins, "mediaInfo", object=voice_id)])
    checks.extend([exact(result("voice", "/content/id"), voice_id),
                   from_truth(result("voice", voice_path), "/voice/attribution"),
                   exact(result("voice-media", "/playable"), True)])
    for i, row in enumerate(version_systems):
        if set(row) != {"version", "system", "nativePath", "value"}:
            fail("An independently authored version/system semantic witness is required")
        version = identity(row["version"], "version")
        system = identity(row["system"], "system")
        selected_versions.append(version)
        steps.extend([req(f"version-{i}", "K03", pins, "viewVersion", version=version),
                      req(f"system-{i}", "K03", pins, "derivativeSelect", version=version,
                          object=system, nativePath=pointer(row["nativePath"], "system field"))])
        truth["versions"].append(deepcopy(row))
        checks.extend([exact(result(f"version-{i}", "/state"), "resolved"),
                       exact(result(f"system-{i}", "/content/id"), system),
                       from_truth(result(f"system-{i}", "/content/native" + row["nativePath"]), f"/versions/{i}/value")])
    if len(set(selected_versions)) != len(selected_versions):
        fail("Theme selections must resolve distinct actual complete versions")
    # The complete D29 arithmetic is allocated separately by the host; these
    # exact contextual observations cannot satisfy the remaining device,
    # conversational edit, round-trip and independent review requirements.
    if type(maximum_checks) is not int or maximum_checks < len(checks):
        fail("The complete contextual witness exceeds its independent check budget")
    metric = "D29/contextual-identity-and-version-selection"
    return {"experiment": {"schema": "asterion.native-experiment/1", "steps": steps,
                           "immutableReceivers": ["K01", "K03"]},
            "instruments": [assertion_instrument(metric, checks, export_policy=export_policy,
                    max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)],
            "protectedTruth": truth, "executed": False}

def native_device_review_instrument(*, metric, reviewer_namespace, reviewer_keys, criterion,
                                    export_policy, max_input_bytes, maximum_elements):
    """Require the independent signed actual-native-device review protocol.

    The later acceptance host supplies its frozen policy digest, actual output
    identities, captured native target and signed presentation/judgment.
    Missing protected review remains unknown, never a successful gate.
    """
    descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy),
                  "max_input_bytes": max_input_bytes, "specification": {
        "schema": "asterion.independent-measurement/1", "metric": metric,
        "measure": "owner-review", "kind": "exact", "actual": "", "truth": "",
        "maximumElements": maximum_elements, "maximumChecks": maximum_elements, "maximumLoss": 0,
        "reviewerNamespace": reviewer_namespace, "reviewerKeys": deepcopy(reviewer_keys),
        "reviewerRole": "independent-native-interface-reviewer", "reviewCriterion": criterion,
        "requireBlinded": False, "requireNativeInspection": True,
        "observationScope": "Actual device-native presentation, corresponding artifact bytes and independent signed owner judgment"}}
    compile_instrument(descriptor)
    return descriptor

def observed(step, field):
    """Only a preceding actual result can provide a subsequent input."""
    return {"observedStep": identity(step, "prior step"), "pointer": pointer(field, "prior result")}


def _concrete(value, label):
    # Independent truth must contain substantive evidence. False and zero are
    # legitimate expected values, but an absent/empty semantic record is not.
    if value is None or value == "" or value == [] or value == {}:
        fail("Independent witness is absent", role=label)
    return deepcopy(value)


def interface_count_observation(step, results, budget):
    """Count actual independently selected equipment and populated profile headers.

    This is a bounded host observation of actual completed native requests,
    not a count of the requested profiles or a model-produced success flag.
    """
    from .native_experiments import exact_pointer
    if set(step) != {"id", "file", "kind", "profiles", "equipment"}:
        fail("An interface count may select only its exact prior observations")
    headers = step["profiles"]
    equipment = step["equipment"]
    if (not isinstance(headers, list) or len(headers) != len(PROFILES)
            or len(set(headers)) != len(headers) or not isinstance(equipment, list)
            or len(equipment) != 2 or len(set(equipment)) != 2):
        fail("D29 requires separate actual profile and equipment observations")
    profiles, owners, assets, representations = set(), set(), set(), set()
    for name in headers:
        budget.charge(work=1)
        row = results.get(name, {})
        if row.get("observation", {}).get("operation") != "derivativeDescribe":
            fail("Profile arithmetic requires an actual native derivative description")
        actual = row["result"]
        profile = actual.get("profile")
        revision = actual.get("revision")
        if profile not in PROFILES or profile in profiles:
            fail("The actual described profile is absent or repeated")
        if not isinstance(revision, str) or len(revision) != 64 or revision in owners:
            fail("Each described profile must have its own actual immutable file revision")
        if actual.get("humanFacing") is not (profile != "K07"):
            fail("Actual human presentation authority differs from the derivative")
        if profile == "K07" and actual.get("state") != "machine-only":
            fail("Taxonomy is not an ordinary human-facing layout")
        profiles.add(profile)
        owners.add(revision)
    for name in equipment:
        budget.charge(work=1)
        row = results.get(name, {})
        if row.get("observation", {}).get("operation") not in {"derivativeSelect", "viewSelect"}:
            fail("Equipment arithmetic requires an actual selected asset")
        actual = row["result"]
        content = exact_pointer(actual, "/content")
        asset = identity(content.get("id"), "observed equipment")
        if (content.get("medium") != "independent-asset" or asset in assets
                or exact_pointer(actual, "/selection/object") != asset):
            fail("Equipment selections must identify different actual isolated assets")
        linked = [identity(exact_pointer(actual, "/content/" + medium + "/id"), medium)
                  for medium in ("illustration", "mesh")]
        if asset in linked or len(set(linked)) != 2 or set(linked) & representations:
            fail("Equipment observations must have independent actual 2D and 3D representations")
        assets.add(asset)
        representations.update(linked)
    if assets & representations or profiles != set(PROFILES):
        fail("D29 observed identities overlap or omit a required profile")
    return {"independent_equipment_assets": [len(assets)],
            "required_knowledge_executable_counts": [
                sum(p.startswith("K") for p in profiles),
                sum(p.startswith("E") for p in profiles)],
            "actualProfiles": sorted(profiles), "actualEquipment": sorted(assets)}


def freeze_d29_arithmetic(*, files, equipment, export_policy, max_input_bytes,
                          maximum_elements, maximum_checks):
    """Bind the two worked equations to actual native selections on all files."""
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    if set(files) != set(PROFILES) or not isinstance(equipment, list) or len(equipment) != 2:
        fail("Worked D29 arithmetic requires every actual profile and two actual equipment identities")
    pins = {profile: pin(files[profile]) for profile in PROFILES}
    if len({p["revision"] for p in pins.values()}) != len(PROFILES):
        fail("The independent allocation must use sixteen distinct file revisions")
    ids = [identity(value, "equipment") for value in equipment]
    if len(set(ids)) != 2:
        fail("Equipment must be distinct")
    headers = ["actual-" + profile for profile in PROFILES]
    steps = [req(name, profile, pins, "derivativeDescribe", headerOnly=True)
             for name, profile in zip(headers, PROFILES)]
    selected = ["selected-equipment-0", "selected-equipment-1"]
    for name, asset in zip(selected, ids):
        steps.append(req(name, "K01", pins, "viewSelect", object=asset))
    steps.append({"id": "actual-counts", "file": "K01", "kind": "interfaceEvidenceCount",
                  "profiles": headers, "equipment": selected})
    fields = ("independent_equipment_assets", "required_knowledge_executable_counts")
    compiled = compile_worked_fixture("D29",
        selectors={field: result("actual-counts", "/" + field) for field in fields},
        tolerances={field: 0 for field in fields}, export_policy=export_policy,
        max_input_bytes=max_input_bytes, maximum_elements=maximum_elements,
        maximum_checks=maximum_checks)
    checks = [exact(result(name, "/profile"), profile)
              for name, profile in zip(headers, PROFILES)]
    checks += [exact(result(name, "/revision"), pins[profile]["revision"])
               for name, profile in zip(headers, PROFILES)]
    checks += [exact(result(name, "/content/id"), asset) for name, asset in zip(selected, ids)]
    instruments = compiled["independent_measurements"]
    instruments.append(assertion_instrument("D29/actual-all-profile-selection", checks,
        export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements))
    return {"experiment": {"schema": "asterion.native-experiment/1", "steps": steps,
                            "immutableReceivers": list(PROFILES)},
            "instruments": instruments, "protectedTruth": compiled["protectedTruth"],
            "executed": False}


def freeze_character_conversational_edit(*, file, object_id, feature, utterance,
                                        changes, protected, linked, orbit, isolation,
                                        viewport, export_policy, max_input_bytes,
                                        maximum_elements):
    """A real selected-feature question, recorded edit, authorized commit and reopen.

    The host must provide a disposable signed Character, its actual write grant,
    and independent before/after semantic truth. No manual property patch is
    constructed, and no prospective edit is executed by freezing the trial.
    """
    pins = {"K01": pin(file)}
    target = identity(object_id, "Character object")
    feature = identity(feature, "Character feature")
    utterance = identity(utterance, "conversational modification")
    if not isinstance(changes, list) or not changes or not isinstance(protected, list) or not protected:
        fail("A contextual edit needs actual changed and protected native fields")
    if not isinstance(linked, list) or len(linked) < 2:
        fail("The Character edit must inspect at least two corresponding native representations")
    if (not isinstance(viewport, (list, tuple)) or len(viewport) != 2
            or any(type(n) is not int or n <= 0 for n in viewport) or viewport[0]*viewport[1] > 16_777_216):
        fail("The actual device viewport must be bounded")
    if (not isinstance(orbit, dict) or set(orbit) != {"yaw", "pitch", "zoom"}
            or not isinstance(isolation, dict) or not isolation):
        fail("Freeze actual orbit and isolation input")
    import math
    if any(type(n) not in (int, float) or not math.isfinite(n) for n in orbit.values()) or orbit["zoom"] <= 0:
        fail("Actual orbit must have finite angles and positive scale")
    if set(isolation) & {"method", "namespace", "revision", "object", "budget", "params"}:
        fail("Isolation cannot replace the actual selected source")
    steps = [
        req("select-before", "K01", pins, "viewSelect", object=target, feature=feature),
        req("orbit", "K01", pins, "viewOrbit", **orbit),
        req("isolate", "K01", pins, "viewIsolate", **isolation),
        {"id": "before-frame", "file": "K01", "kind": "captureFrame", "artifact": "character-before-edit",
         "width": viewport[0], "height": viewport[1], "view": {"object": target, "feature": feature}},
    ]
    truth = {"changed": [], "protected": [], "linked": []}
    checks = [exact(result("select-before", "/selection/object"), target),
              exact(result("select-before", "/feature"), feature)]
    for axis, value in orbit.items():
        checks.append(exact(result("orbit", "/" + axis), value))
    for key, value in isolation.items():
        checks.append(exact(result("isolate", "/" + key), value))
    for kind, values in (("changed", changes), ("protected", protected)):
        seen = set()
        for row in values:
            if not isinstance(row, dict) or set(row) != ({"path", "before", "after"} if kind == "changed" else {"path", "value"}):
                fail("A semantic edit witness requires independent exact expected values")
            path = pointer(row["path"], "native edit observation")
            if not path.startswith(("/content/native/", "/featureRecord/", "/correspondence/")) or path in seen:
                fail("Only distinct actual semantic fields can establish an edit")
            seen.add(path)
            if kind == "changed" and row["before"] == row["after"]:
                fail("A genuine requested edit must change the expected native value")
            truth[kind].append(deepcopy(row))
            index = len(truth[kind])-1
            checks.append(from_truth(result("select-before", path),
                f"/{kind}/{index}/" + ("before" if kind == "changed" else "value")))
    # Both the contextual command and the recorded patch reference the exact
    # observed selection. No independently invented replacement patch enters.
    steps.append(req("resolve-edit", "K01", pins, "conversationResolve",
        utterance=utterance, selection=observed("select-before", "/selection"),
        context={**pins["K01"], "version": None, "section": "atlas",
                 "selection": observed("select-before", "/selection"), "locale": "en", "units": "file-native"}))
    steps.append(req("commit-edit", "K01", pins, "conversationCommit",
        resolution=observed("resolve-edit", "/resolution"), patch=observed("resolve-edit", "/patch")))
    steps.append({"id": "reopen-character", "file": "K01", "kind": "reopen"})
    new_revision = observed("commit-edit", "/revision")
    steps.append({"id": "select-after", "file": "K01", "request": {
        "method": "viewSelect", "namespace": pins["K01"]["namespace"], "revision": new_revision,
        "object": target, "feature": feature}})
    checks.extend([exact(result("resolve-edit", "/state"), "awaiting-authorization"),
                   exact(result("commit-edit", "/status"), "committed"),
                   {"actual": result("commit-edit", "/revision"), "literal": pins["K01"]["revision"], "relation": "different"},
                   exact(result("select-after", "/selection/object"), target),
                   exact(result("select-after", "/feature"), feature)])
    for kind in ("changed", "protected"):
        for i, row in enumerate(truth[kind]):
            checks.append(from_truth(result("select-after", row["path"]),
                f"/{kind}/{i}/" + ("after" if kind == "changed" else "value")))
    # Each linked object must expose the same actual feature before and after;
    # expected native values are independently frozen for that representation.
    linked_ids = set()
    for i, row in enumerate(linked):
        if not isinstance(row, dict) or set(row) != {"object", "path", "before", "after"}:
            fail("Correspondence witness needs its actual object and before/after semantic value")
        obj = identity(row["object"], "linked representation")
        path = pointer(row["path"], "linked native field")
        if obj in linked_ids or not path.startswith(("/content/native/", "/featureRecord/", "/correspondence/")):
            fail("Select different actual linked representations and their native fields")
        linked_ids.add(obj)
        truth["linked"].append(deepcopy(row))
        a, b = "linked-before-" + str(i), "linked-after-" + str(i)
        steps.insert(1, req(a, "K01", pins, "derivativeSelect", object=obj, feature=feature))
        steps.append({"id": b, "file": "K01", "request": {"method": "derivativeSelect",
            "namespace": pins["K01"]["namespace"], "revision": new_revision, "object": obj, "feature": feature}})
        checks.extend([exact(result(a, "/selection/object"), obj), exact(result(b, "/selection/object"), obj),
                       exact(result(a, "/feature"), feature), exact(result(b, "/feature"), feature),
                       from_truth(result(a, path), f"/linked/{i}/before"),
                       from_truth(result(b, path), f"/linked/{i}/after")])
    if not any(row["before"] != row["after"] for row in truth["linked"]):
        fail("The requested change must propagate to at least one linked native representation")
    steps.append({"id": "after-frame", "file": "K01", "kind": "captureFrame", "artifact": "character-after-edit",
        "width": viewport[0], "height": viewport[1], "view": {"object": target, "feature": feature}})
    return {"experiment": {"schema": "asterion.native-experiment/1", "steps": steps, "immutableReceivers": []},
        "protectedTruth": truth, "instruments": [assertion_instrument("D29/actual-conversational-edit", checks,
            export_policy=export_policy, max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)],
        "reviewArtifactIds": ["character-before-edit", "character-after-edit"],
        "requiresDisposableOwnerEditGrant": True, "executed": False}


def actual_artifact_membership(step, artifacts, budget):
    """Observe actual registered output identities, not an export declaration."""
    from .conformance import Artifact
    if set(step) != {"id", "kind", "file", "artifacts"}:
        fail("Invalid independent media membership observation")
    names = step["artifacts"]
    if not isinstance(names, list) or not names or len(set(names)) != len(names):
        fail("Independent media membership requires distinct actual artifact roles")
    rows, handles = {}, set()
    for name in names:
        budget.charge(work=1)
        artifact = artifacts.get(name)
        if not isinstance(artifact, Artifact) or artifact.identity != name or artifact.size <= 0:
            fail("Media observation lacks the actual registered nonempty output", role=name)
        handle = (artifact.namespace, artifact.revision, artifact.resource, artifact.path)
        if handle in handles or (artifact.resource is None and artifact.path is None):
            fail("Different output roles cannot substitute the same physical/native handle", role=name)
        handles.add(handle)
        rows[name] = {"mediaType": artifact.media_type, "sha256": artifact.sha256,
                      "namespace": artifact.namespace, "revision": artifact.revision, "bytes": artifact.size}
    return {"members": rows, "count": len(rows),
            "distinctContentCount": len({row["sha256"] for row in rows.values()})}


def _require_e09_package_witness(reader, truth):
    from .conventional_observation import package_semantic_selectors
    selectors = package_semantic_selectors(reader.get("semanticRecords"))
    expected = {row["path"]: row["value"] for row in truth}
    target = expected.get("/report/profile")
    tables = {address["table"] for address in selectors.values()}
    if (target not in PROFILES or "objects" not in tables or target.startswith("E") and "mechanisms" not in tables
            or expected.get("/report/authority") != "authorized-for-observation" or expected.get("/closure/complete") is not True):
        fail("Created file needs independent target profile, complete authorized closure and relevant actual semantic witnesses")
    for name, address in selectors.items():
        pointer = "/semanticRecords/" + name
        payload = expected.get(pointer + "/payloadSha256")
        if not isinstance(payload, str) or len(payload) != 64 or any(c not in "0123456789abcdef" for c in payload):
            fail("Created file needs an independent expected digest of each actual typed payload", witness=name)
        # Exact identity/table are part of the frozen reader selection. The
        # digest is computed from physical canonical CBOR, not producer JSON.
        if (expected.get(pointer + "/identity", address["identity"]) != address["identity"]
                or expected.get(pointer + "/table", address["table"]) != address["table"]):
            fail("Created file witness differs from its fixed actual record address", witness=name)


def freeze_conventional_comparison(*, profile, file, actions, exports, observations,
                                   export_policy, max_input_bytes, maximum_elements,
                                   immutable_receivers=True):
    """Execute actual media-native action sequences then independently decode them.

    Actions are exact admitted native requests, including a real task sequence
    if the producer is durable. Export selects an actual returned object handle
    or a separately retained actual object, never a path or substitute bytes.
    A GLB intervention is performed by the independent GLB decoder, not a
    screenshot. Independent values must be drawn from the actual decoded
    frames/samples/poses/document/semantic tables, not only file metadata.
    """
    if profile not in PROFILES or not isinstance(actions, list) or not actions:
        fail("A media-native comparison requires actual native operations")
    pins = {profile: pin(file)}
    allowed = {"viewOperation", "nativeInvoke", "derivativeInvoke", "derivativeAction",
               "derivativeTask", "viewSelect", "mediaSelect", "mediaSeek", "audio",
               "viewStudy", "mediaCompare", "viewScore", "mediaStem", "viewEditorial",
               "viewRecognitionEvidence", "nativeRetainedAnimationCorrection",
               "nativeRetainedSpatialAnimationCorrection", "nativeRetainedSurfaceCorrection", "nativeRecognitionCorrection",
               "nativeCreator", "nativeOriginalCharacter", "nativeCollection", "nativeConstructedView"}
    steps, names = [], set()
    for row in actions:
        if not isinstance(row, dict) or set(row) != {"id", "request"} or not isinstance(row["request"], dict):
            fail("Each media action is a frozen exact native operation")
        name = identity(row["id"], "actual action step")
        request = row["request"]
        if name in names or request.get("method") not in allowed or set(request) & {"namespace", "revision", "path", "publicationGrant", "signingKeyFile"}:
            fail("Media action escaped its pinned native sequence")
        names.add(name)
        steps.append({"id": name, "file": profile, "request": {**pins[profile], **deepcopy(request)}})
    if not isinstance(exports, list) or len(exports) < (2 if profile in {"E01", "E02"} else 1):
        fail("Real image comparison needs two actual independent outputs")
    readers, artifact_ids, checks, truth = {}, set(), [], {}
    required_types = {
        "K01": {"image/png", "model/gltf-binary", "audio/wav", "audio/flac"},
        "K03": {"image/png", "model/gltf-binary", "application/x-ugoira", "video/quicktime"}, "K04": {"image/png"}, "K05": {"audio/wav", "audio/flac", "audio/mpeg"},
        "K06": {"image/png", "image/apng", "application/x-ugoira", "application/zip", "video/quicktime"},
        "E01": {"image/png"}, "E02": {"image/png"},
        "E03": {"model/gltf-binary"}, "E04": {"image/png", "image/apng", "application/x-ugoira", "application/zip", "video/mp4", "video/quicktime"},
        "E05": {"audio/wav", "audio/flac", "audio/mpeg"}, "E06": {"audio/wav", "audio/flac", "audio/mpeg"},
        "E07": {"text/plain", "text/markdown", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"},
        "E08": {"application/json"}, "E09": {"application/x-asterion", "application/vnd.asterion"},
    }.get(profile)
    if required_types is None:
        fail("Select a derivative with an applicable conventional output")
    for row in exports:
        if not isinstance(row, dict) or (set(row) != {"id", "object", "format", "reader"} and
                not (profile=="E09" and set(row)=={"id","createdPackage","targetGrant","reader"})):
            fail("Conventional output must select its actual native export or independently granted created package")
        name = identity(row["id"], "artifact identity")
        if name in artifact_ids or name in names or "/" in name:
            fail("Every conventional result needs a separate exact observation identity")
        artifact_ids.add(name)
        reader = row["reader"]
        if (not isinstance(reader, dict) or not isinstance(reader.get("mediaTypes"), list)
                or len(reader["mediaTypes"]) != 1 or reader["mediaTypes"][0] not in required_types
                or type(reader.get("maximumBytes")) is not int or reader["maximumBytes"] <= 0):
            fail("Conventional reader must match the profile and exact admitted output medium")
        mime = reader["mediaTypes"][0]
        if mime == "model/gltf-binary":
            poses = reader.get("poses")
            if (not isinstance(poses, list) or len(poses) < 2
                    or not any(isinstance(p, dict) and p.get("overrides") for p in poses)):
                fail("Editable GLB roundtrip requires an actual independent intervention and reference pose")
        if mime in ("application/x-asterion", "application/vnd.asterion") and not reader.get("readerLimits"):
            fail("A created target needs independent physical package reader limits")
        if "createdPackage" in row:
            source=row["createdPackage"]
            if profile!="E09" or mime!="application/x-asterion" or not isinstance(source,dict) or set(source)!={"observedStep","pointer"} or source["pointer"]!="" or source["observedStep"] not in names:
                fail("Actual created-package export needs the preceding complete Creator result")
            step={"id":"export-"+name,"file":profile,"kind":"captureCreatedPackage","artifact":name,
                  "source":deepcopy(source),"target":identity(row["targetGrant"],"independent created-package grant")}
            if step["id"] in names:
                fail("An output observation repeats a step identity")
            names.add(step["id"]);steps.append(step);readers[name]=deepcopy(reader)
            checks.append(exact("/conventional/"+name+"/mediaType",mime))
            continue
        if profile=="E09":
            fail("Created file output must independently reopen its actual physical publication, not substitute a native export")
        obj = row["object"]
        if isinstance(obj, dict):
            if set(obj) != {"observedStep", "pointer"} or obj["observedStep"] not in names:
                fail("An export must refer to an actual earlier native result")
            pointer(obj["pointer"], "actual returned object")
        else:
            identity(obj, "retained export object")
        step = req("export-" + name, profile, pins, "nativeExport",
                   object=deepcopy(obj), format=identity(row["format"], "native format"))
        if step["id"] in names:
            fail("An export step repeats an actual action identity")
        names.add(step["id"])
        # NativeExport returns the actual resource handle at its root.
        step["artifacts"] = [{"id": name, "pointer": ""}]
        steps.append(step)
        readers[name] = deepcopy(reader)
        checks.append(exact("/conventional/" + name + "/mediaType", mime))
        if mime == "model/gltf-binary":
            checks.append({"actual": "/conventional/" + name + "/decoded/poses", "literal": [], "relation": "different"})
    if not isinstance(observations, dict) or set(observations) != artifact_ids:
        fail("Every actual export needs independent substantive decoded evidence")
    content_prefixes = ("/frames/", "/samples", "/poses/", "/document/", "/materials", "/text",
                        "/value/", "/semanticTables/", "/semanticRecords/", "/closure/", "/report/")
    for name, rows in observations.items():
        if not isinstance(rows, list) or not rows:
            fail("Codec success or a file name does not establish roundtrip content")
        truth[name] = []
        seen = set()
        for row in rows:
            if not isinstance(row, dict) or set(row) != {"path", "value"}:
                fail("Independent decoded observations require exact native values")
            path = pointer(row["path"], "decoded content")
            if not path.startswith(content_prefixes) or path in seen:
                fail("Actual decoded content, not the output request or label, must be measured")
            seen.add(path)
            truth[name].append({"path": path, "value": _concrete(row["value"], "decoded truth")})
            checks.append(from_truth("/conventional/" + name + "/decoded" + path,
                f"/{name}/{len(truth[name])-1}/value"))
        mime = readers[name]["mediaTypes"][0]
        if mime == "model/gltf-binary" and not any(p.startswith("/poses/") for p in seen):
            fail("Editable asset roundtrip must independently observe actual edited geometry")
        if profile == "E04" and not any(p.startswith("/frames/") and ("duration" in p or "time" in p) for p in seen):
            fail("Animation roundtrip must independently observe its actual timing")
        if profile == "E09":
            _require_e09_package_witness(readers[name], truth[name])
    # A real comparison may deliberately yield equal bytes under unchanged
    # conditions, but must have distinct actual retained output handles.
    # A media label, repeated export of one handle or empty resource does
    # not establish independent conventional observation.
    inventory = "actual-media-membership"
    if inventory in names:
        fail("Media sequence repeats its independent membership observation")
    steps.append({"id": inventory, "file": profile, "kind": "interfaceArtifactMembership",
                  "artifacts": sorted(artifact_ids)})
    checks.append(exact(result(inventory, "/count"), len(artifact_ids)))
    for name, reader in readers.items():
        escaped = name.replace("~", "~0").replace("/", "~1")
        checks.append(exact(result(inventory, "/members/" + escaped + "/mediaType"), reader["mediaTypes"][0]))
    return {"experiment": {"schema": "asterion.native-experiment/1", "steps": steps,
            "immutableReceivers": [profile] if immutable_receivers else []},
        "protectedTruth": truth, "outputObservations": readers,
        "instruments": [assertion_instrument("D29/conventional/" + profile, checks,
            export_policy=export_policy, max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)],
        "executed": False}
