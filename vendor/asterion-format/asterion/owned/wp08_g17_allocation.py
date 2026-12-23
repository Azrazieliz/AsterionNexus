"""Complete-product allocation of actual WP08 interface observations.

This module is a source-side trial compiler, not a device simulator. The
independent host must supply actual signed objects, native action sequences,
expected effects, reader policies, and enrolled evaluators. Missing coverage
remains a missing obligation; neither a layout declaration nor a screenshot
can be substituted for an actual operation or a signed device review.
"""
from __future__ import annotations

from copy import deepcopy
import re
from .wp08_interface_trials import (PROFILES, SECTIONS, fail, identity, pointer, pin, req,
    result, exact, from_truth, assertion_instrument, observed, _concrete)
from .native_experiments import INSPECTION, EXECUTION, OWNER_EFFECTS, HOST_FIELDS, exact_pointer
from .experiment_authority import HOST_METHODS
from .checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS, numerical_references
from .conformance import GATE_OBSERVABLES

# Fixed content roles, with optional slots populated by the worked fixture
# wherever their content is applicable. Role witnesses inspect the actual
# semantic body and never only the role declaration.
ROLES = {
    "K01": "character.model character.identity character.canonical character.clinical character.details character.clothing character.weapons character.equipment".split(),
    "K02": "methodology.purpose methodology.rules methodology.controls methodology.taxonomy methodology.laboratory methodology.experiments".split(),
    "K03": "theme.identity theme.representations theme.systems theme.relations theme.versions theme.variation".split(),
    "K04": "style.identity style.illustrations style.grammar style.studies style.variation".split(),
    "K05": "artist.identity artist.examples artist.grammar artist.demonstrations artist.studies artist.variation".split(),
    "K06": "motion.identity motion.loops motion.dynamics motion.interactions motion.variation".split(),
    "K07": [],
    **{p: "executable.production executable.results executable.mechanisms executable.evolution".split()
       for p in PROFILES if p.startswith("E")},
}
# Each obligation needs a real request and independently held result
# assertions. A producer may admit ordinary or durable invocation; neither
# route is counted by the name of a UI widget.
INVOKE = {"nativeInvoke", "derivativeInvoke", "viewOperation", "derivativeAction", "derivativeTask"}
CONTEXT = {"conversationResolve", "contextCommand"}
MEDIA = {"mediaSelect", "mediaSeek", "mediaInfo", "audio"}
CORRECTION = INVOKE | {"nativeRetainedAnimationCorrection", "nativeRetainedSpatialAnimationCorrection",
    "nativeRetainedSurfaceCorrection", "nativeRecognitionCorrection"}
COMMON = {"selection": {"viewSelect", "derivativeSelect"}, "context": CONTEXT,
          "retained-change": CORRECTION | {"conversationCommit"}, "comparison": {"viewStudy", "mediaCompare", "compare"} | INVOKE}
ACTIONS = {
    "K01": {"orbit": {"viewOrbit"}, "isolate": {"viewIsolate"}, "voice": MEDIA, "edit": {"conversationCommit"}},
    "K02": {"taxonomy-navigation": {"viewSelect", "nativeQuery", "viewGraph"}, "construct": INVOKE, "evaluate": INVOKE},
    "K03": {"version": {"viewVersion"}, "system": {"viewSelect", "derivativeSelect"}},
    "K04": {"visual-study": INVOKE | {"viewStudy", "viewImage"}, "variation": INVOKE | {"viewStudy"}},
    "K05": {"play": MEDIA, "score": {"viewScore", "viewSelect"}, "stem": {"mediaStem", "viewStudy"}},
    "K06": {"play": MEDIA | {"toggle", "tick"}, "motion-phase": {"viewSelect", "viewStudy", "mediaSeek", "tick"}},
    "K07": {"lookup": {"nativeQuery", "query", "nativeInvoke"}, "authoritative-update": {"nativeInvoke", "conversationCommit"}},
    "E01": {"produce": INVOKE, "visual-correction": CORRECTION},
    "E02": {"produce": INVOKE, "optical-correction": CORRECTION},
    "E03": {"produce": INVOKE, "orbit": {"viewOrbit"}, "isolate": {"viewIsolate"}, "native-surface-edit": CORRECTION},
    "E04": {"produce": INVOKE, "timeline": MEDIA | {"tick"}, "temporal-correction": CORRECTION},
    "E05": {"produce": INVOKE, "sound-playback": MEDIA, "score": {"viewScore"}, "stem": {"mediaStem"}},
    "E06": {"produce": INVOKE, "voice-playback": MEDIA, "voice-correction": CORRECTION},
    "E07": {"produce": INVOKE, "editorial": {"viewEditorial", "nativeText"}, "text-revision": CORRECTION},
    "E08": {"identify": INVOKE, "evidence": {"viewRecognitionEvidence"}, "protected-correction": CORRECTION},
    "E09": {"construct": {"nativeCreator", "nativeOriginalCharacter", "nativeCollection"} | INVOKE,
            "research": {"nativeResearch"}, "verify-candidate": {"nativeCreator", "nativeConstructedView", "nativeVerify"}},
}
EFFECTS = {"retained-change", "edit", "authoritative-update", "construct", "produce", "visual-correction",
           "optical-correction", "native-surface-edit", "temporal-correction", "voice-correction",
           "text-revision", "protected-correction", "identify"}

# Annex A sections 2–7: these identities enumerate the actual normative
# interface obligations, rather than permitting arbitrary clause names.
SELECT={"viewSelect","derivativeSelect","scenePick","imagePick","resultPick"}
STUDY={"viewStudy","mediaCompare","compare"}
ANALYSIS={"mediaWaveform","viewScore","mediaInfo","viewSelect"}
COMMON.update({"shared-native-authority":{"nativeQuery","query","nativeInvoke"},
    "contextual-clipping":{"clipIssue","clipAttach","clipRevoke","clipDetach"},
    "contextual-dependencies":SELECT | {"nativeQuery"}, "uncertainty-conflicts":CONTEXT | SELECT})
ADDITIONAL={
    "K01":{"palette-correspondence":SELECT,"linked-representations":SELECT,"isolated-equipment":SELECT,"identity":SELECT,"neutral-articulation":{"sceneDescribe","viewMode","viewOrbit"}},
    "K02":{"taxonomy-search":{"viewGraph","nativeQuery"},"taxonomy-materialization":SELECT | INVOKE,"differentiated-laboratory-comparison":STUDY | INVOKE,"experimental-history":{"history","derivativeTask","viewStudy"}},
    "K03":{"relations":{"viewGraph"},"system-obligation":SELECT,"system-dependency":SELECT,"system-variation":SELECT,"system-interaction":SELECT,"system-verification":SELECT},
    "K04":{"rendering-decomposition":{"viewImage","viewStudy","viewSelect"},"matched-subject-comparison":STUDY,"feature-grammar":SELECT,"boundary-counterexample":STUDY},
    "K05":{"audible-mechanism":MEDIA | STUDY,"matched-material":STUDY,"acoustic-musical-structure":ANALYSIS,"creative-era-variation":STUDY},
    "K06":{"coupling-contact":SELECT | STUDY,"dynamics":SELECT | STUDY,"adaptation-boundaries":STUDY | INVOKE},
    "E01":{"full-resolution":{"mediaInfo","viewImage","nativeExport"},"feature-construction":SELECT | {"viewImage"},"matched-image-test":STUDY},
    "E02":{"full-resolution":{"mediaInfo","viewImage","nativeExport"},"reference-comparison":STUDY,"material-detail":SELECT,"camera-lighting":SELECT | STUDY},
    "E03":{"cross-section":{"viewMode"},"topology":{"viewMode"},"uv-material":{"viewMode"},"articulation-deformation":{"sceneDescribe","viewMode","viewOrbit"},"face-material":{"nativeRetainedSurfaceCorrection"},"diagonal-replacement":{"nativeRetainedSurfaceCorrection"}},
    "E04":{"frame-inspection":{"mediaSeek","viewImage","nativeRetainedAnimationCorrection"},"motion-phase-contact":SELECT | STUDY,"synchronized-comparison":{"mediaCompare"},"long-planar-correction":{"nativeRetainedAnimationCorrection"},"spatial-correction":{"nativeRetainedSpatialAnimationCorrection"}},
    "E05":{"non-musical-sound":INVOKE,"waveform-spectrum":ANALYSIS,"arrangement-comparison":STUDY},
    "E06":{"speech":INVOKE,"singing":INVOKE,"phoneme-note-alignment":SELECT | ANALYSIS,"timing-pitch-spectrum":ANALYSIS,"voice-comparison":STUDY},
    "E07":{"passage-selection":{"nativeText"},"alternative-passages":STUDY | {"viewEditorial"},"continuity":{"viewEditorial","viewSelect","nativeQuery"}},
    "E08":{"source-region-overlay":{"viewSelect","derivativeSelect","imagePick","viewRecognitionEvidence"},"hypotheses":{"viewSelect","derivativeSelect","viewRecognitionEvidence","nativeRecognitionCorrection"},"uncertainty":SELECT | {"viewRecognitionEvidence"},"cross-reference":{"viewRecognitionEvidence","nativeQuery","characterGraphMatch"},"scoped-reinspection":{"derivativeTask"}},
    "E09":{"original-construction":{"nativeOriginalCharacter","nativeCreator"},"reconstruction":{"nativeCreator"},"created-file-content":{"nativeConstructedView","derivativeSelect"},"evidence-conflicts":{"nativeCreator","nativeResearch"},"source-inventory":{"nativeOriginalCharacter"}},
}
EXECUTABLE_COMMON={"laboratory":INVOKE,"intelligence-study":STUDY | SELECT,
    "evolution-evidence":{"nativeEvolution","history","viewStudy","compare"},"contextual-consumption":SELECT | {"nativeQuery"}}
EFFECTS.update({"face-material","diagonal-replacement","long-planar-correction","spatial-correction","scoped-reinspection"})

def profile_actions(profile):
    return ACTIONS[profile] | ADDITIONAL.get(profile,{}) | (COMMON if profile!="K07" else {}) | (EXECUTABLE_COMMON if profile.startswith("E") else {})

def clause(profile,kind,name):
    return "AnnexA/"+profile+"/"+kind+"/"+name

def annex_clause_registry():
    out={}
    for profile in PROFILES:
        for role in ROLES[profile] or ["machine-authority"]:
            out[clause(profile,"role",role)]=(profile,"all_annex_roles")
        for action in profile_actions(profile):
            out[clause(profile,"action",action)]=(profile,"all_annex_actions")
            if action in EFFECTS:
                out[clause(profile,"effect",action)]=(profile,"actual_effects")
        out[clause(profile,"layout","fixed")]=(profile,"fixed_layouts")
        if profile=="K07":
            out[clause(profile,"layout","machine-only")]=(profile,"machine_only_k07")
        else:
            out[clause(profile,"context","actual-change")]=(profile,"contextual_changes")
            for target in ("SM-S948B-native","browser-companion"):
                out[clause(profile,"device",target)]=(profile,"target_devices")
                out[clause(profile,"owner-review",target)]=(profile,"owner_ux_review")
        if profile in {"K01","K03","K04","K05","K06"} or profile.startswith("E"):
            out[clause(profile,"output","conventional")]=(profile,"conventional_exports")
            out[clause(profile,"output","independent-roundtrip")]=(profile,"independent_edit_playback")
    out[clause("K01","coverage","all-derivatives")]=("K01","all_derivatives")
    return out

ACTION_PARAMETERS={
    "cross-section":("viewMode","mode",{"cross-section"}),
    "topology":("viewMode","mode",{"topology","wireframe"}),
    "uv-material":("viewMode","mode",{"uv","material","materials"}),
    "face-material":("nativeRetainedSurfaceCorrection","operation",{"invoke"}),
    "diagonal-replacement":("nativeRetainedSurfaceCorrection","operation",{"invoke"}),
    "long-planar-correction":("nativeRetainedAnimationCorrection","operation",{"invoke"}),
    "spatial-correction":("nativeRetainedSpatialAnimationCorrection","operation",{"invoke"}),
    "scoped-reinspection":("derivativeTask","operation",{"reinspect"}),
    "source-inventory":("nativeOriginalCharacter","operation",{"prepare"}),
}
E08_EVIDENCE_ACTIONS = {"evidence", "hypotheses", "source-region-overlay", "cross-reference"}
_ORD = r"(?:0|[1-9][0-9]*)"
_PARTITION_PAGE = re.compile(rf"/interpretations/{_ORD}/partitions/alternativePages/{_ORD}")
_CANDIDATE_PAGE = re.compile(rf"/interpretations/{_ORD}/identifications/{_ORD}/candidatePages/{_ORD}")
_ALTERNATIVE = rf"/content/alternatives/{_ORD}"
_SUBJECT = re.compile(rf"/interpretations/{_ORD}(?:/partitions/alternatives/{_ORD})?/subjects/{_ORD}")
_INLINE_ALTERNATIVE = re.compile(rf"/interpretations/{_ORD}/partitions/alternatives/{_ORD}")


def _matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def _e08_binding(action, call):
    method = call.get("method")
    path = call.get("pagePath")
    target = call.get("pointer", "/content")
    if method == "viewRecognitionEvidence":
        if not isinstance(call.get("object"), str) or not call["object"]:
            return False
        operation = call.get("operation", "open")
        if not isinstance(operation, str) or operation not in {"open", "read"}:
            return False
        partition = _matches(_PARTITION_PAGE, path)
        candidate = _matches(_CANDIDATE_PAGE, path)
        if action == "evidence":
            return (partition or candidate) and _matches(r"/content(?:/[^/]+)*", target)
        if action == "hypotheses":
            return partition and _matches(_ALTERNATIVE, target)
        if action == "source-region-overlay":
            # The exact selected subject row, not a JSON sub-field, invokes
            # the native overlay viewport. Reading the mask alone cannot.
            return operation == "open" and partition and _matches(rf"{_ALTERNATIVE}/subjects/{_ORD}", target)
        if action == "cross-reference":
            return operation == "read" and candidate and _matches(rf"/content/candidates/{_ORD}/(?:character|graph)(?:/[^/]+)*", target)
    if method in {"viewSelect", "derivativeSelect"}:
        if action == "hypotheses":
            return _matches(_INLINE_ALTERNATIVE, call.get("nativePath"))
        if action == "source-region-overlay":
            return _matches(_SUBJECT, call.get("nativePath"))
    if action == "source-region-overlay" and method == "imagePick":
        return isinstance(call.get("object"), str) and bool(call["object"]) and all(
            key in call for key in ("x", "y", "imageRect", "imageExtent"))
    if action == "hypotheses" and method == "nativeRecognitionCorrection":
        return call.get("operation") == "compare" and call.get("kind") == "hypothesis" and all(
            isinstance(call.get(key), str) and call[key] for key in ("object", "alternativeObject", "subject"))
    if action == "cross-reference":
        return method == "characterGraphMatch" or method == "nativeQuery" and call.get("operation") == "characterGraphMatch"
    return False


def e08_witness_path(action, call, path, value):
    """Distinguish a real retained selection or body from acknowledgement."""
    if action not in E08_EVIDENCE_ACTIONS:
        return True
    method = call["method"]
    def branch(root):
        return path == root or path.startswith(root + "/")
    if method == "viewRecognitionEvidence":
        if call.get("operation", "open") == "read":
            return branch("/value")
        return path == "/selection/evidenceResource/pointer" and value == call.get("pointer", "/content")
    if method in {"viewSelect", "derivativeSelect", "imagePick"}:
        return path == "/selection/nativePath" and (
            value == call["nativePath"] if method != "imagePick" else _matches(_SUBJECT, value))
    if method == "nativeRecognitionCorrection":
        return branch("/before") or branch("/after")
    return branch("/assignments") or branch("/relations")


def _e07_passage_request(call):
    start, end, text = (call.get(name) for name in ("start", "end", "text"))
    obj = call.get("object")
    return (call.get("method") == "nativeText" and call.get("operation") == "select"
            and (isinstance(obj, str) and bool(obj) or isinstance(obj, dict)
                 and set(obj) == {"observedStep", "pointer"} and isinstance(obj.get("observedStep"), str)
                 and obj.get("observedStep") and _matches(r"/[^/]+(?:/[^/]+)*", obj.get("pointer")))
            and _matches(r"/[^/]+(?:/[^/]+)*", call.get("textPath"))
            and _matches(r"[0-9a-f]{64}", call.get("sha256"))
            and type(start) is int and type(end) is int and 0 <= start < end
            and isinstance(text, str) and 0 < len(text) == end - start <= 8192
            and not any(0xD800 <= ord(char) <= 0xDFFF for char in text)
            and call.get("ask", False) is False and call.get("prepareRevision", False) is False)


def _e07_passage_witness(name, scope, requests, observations, changes, file_pin, revision):
    """The same native action used by the accessible passage picker must
    select a literal from a read of this exact object and change live context.
    Source semantics are witnessed separately from later physical UI use.
    """
    call = requests[name]
    observed_values = {(row["step"], row["path"]): row["value"] for row in observations}
    handle = observed_values.get((name, "/selection"))
    if not isinstance(handle, dict) or handle.get("namespace") != file_pin["namespace"]:
        return False
    if isinstance(revision, str) and handle.get("revision") != revision:
        return False
    obj = handle.get("object")
    if not isinstance(obj, str) or not obj or isinstance(call["object"], str) and obj != call["object"]:
        return False
    selected = handle.get("textRange")
    if not isinstance(selected, dict) or selected.get("path") != call["textPath"] or any(
            selected.get(key) != call[key] for key in ("sha256", "start", "end", "text")):
        return False
    links = selected.get("links")
    if not isinstance(links, list) or not any(
            isinstance(link, dict) and isinstance(link.get("kind"), str) and bool(link["kind"])
            and _matches(r"/[^/]+(?:/[^/]+)*", link.get("path"))
            and type(link.get("start")) is int and type(link.get("end")) is int
            and link["start"] < call["end"] and link["end"] > call["start"] and link["end"] > link["start"]
            and link.get("native") not in (None, {}, [], "")
            for link in links):
        return False
    positions = {step: index for index, step in enumerate(scope)}
    for reader in list(scope)[:positions[name]]:
        read = requests[reader]
        if (read.get("method") != "nativeText" or read.get("operation", "read") != "read"
                or read.get("object") != call["object"] or read.get("textPath") != call["textPath"]
                or read.get("sha256") != call["sha256"]):
            continue
        page = {key: observed_values.get((reader, "/" + key)) for key in ("object", "textPath", "sha256", "offsetUnit", "start", "end", "text")}
        if (page["object"] != obj or page["textPath"] != call["textPath"] or page["sha256"] != call["sha256"]
                or page["offsetUnit"] != "unicode-scalar" or type(page["start"]) is not int or type(page["end"]) is not int
                or not isinstance(page["text"], str) or page["end"] - page["start"] != len(page["text"])
                or not 0 <= page["start"] <= call["start"] < call["end"] <= page["end"]):
            continue
        if page["text"][call["start"] - page["start"]:call["end"] - page["start"]] != call["text"]:
            continue
        return any(isinstance(change, dict) and change.get("path") == "/selected"
                   and isinstance(change.get("before"), str) and change["before"] in positions
                   and isinstance(change.get("after"), str) and change["after"] in positions
                   and requests[change["before"]].get("method") == "viewState"
                   and requests[change["after"]].get("method") == "viewState"
                   and positions[change["before"]] < positions[name] < positions[change["after"]]
                   and change.get("beforeValue") != handle and change.get("afterValue") == handle
                   for change in changes)
    return False


def action_matches(action,call,methods):
    if call.get("method") not in methods:
        return False
    if action == "passage-selection":
        return _e07_passage_request(call)
    if action in E08_EVIDENCE_ACTIONS:
        return _e08_binding(action, call)
    if action in ACTION_PARAMETERS:
        method,key,values=ACTION_PARAMETERS[action]
        if call.get("method")!=method or not isinstance(call.get(key),str) or call.get(key) not in values:
            return False
    if action=="face-material":
        return call.get("mode")=="material"
    if action=="diagonal-replacement":
        return call.get("mode")=="retriangulate"
    if action=="long-planar-correction":
        return bool(call.get("sourceTask"))
    if action=="scoped-reinspection":
        return bool(call.get("scope"))
    return True

def _step_id(value):
    value = identity(value, "interface step")
    if "/" in value or "~" in value:
        fail("An interface step identity must be an unescaped pointer token")
    return value

def _semantic(path):
    path = pointer(path, "actual semantic result")
    # Require body/selection/receipt-bearing data. Do not accept booleans
    # declaring success, generic status, or a request echoed by the producer.
    if path.split("/")[1] in {"status", "available", "ok", "success", "method",
                              "operation", "request", "profile", "revision", "namespace"}:
        fail("An interface action needs substantive actual effect evidence", path=path)
    return path


# Optional roles are not fabricated to satisfy a layout. The independent
# allocation records all actual applicable members; mandatory roles require
# content, and optional roles may be genuinely absent.
OPTIONAL_ROLES = {
    "K01": {"character.clothing", "character.weapons", "character.equipment"},
    "K02": {"methodology.experiments"},
    "K03": {"theme.variation"},
    **{p: {"executable.results"} for p in PROFILES if p.startswith("E")},
}

def role_inventory_observation(step, results, budget):
    """Independently reconcile actual fixed sections with selected role cards."""
    if set(step) != {"id", "kind", "file", "sections", "selections"} or step["file"] not in PROFILES:
        fail("Invalid interface role inventory allocation")
    profile = step["file"]
    sections = step["sections"]
    if not isinstance(sections, list) or len(sections) != len(SECTIONS[profile]):
        fail("Observe every actual fixed section")
    membership = {role: [] for role in ROLES[profile]}
    seen = set()
    for i, name in enumerate(sections):
        budget.charge(work=1)
        row = results.get(name, {})
        if row.get("observation", {}).get("operation") != "derivativeDescribe":
            fail("Role inventory requires the actual native derivative description")
        actual = row["result"]
        if actual.get("profile") != profile or actual.get("missing") != []:
            fail("Actual populated profile has missing native content")
        section = exact_pointer(actual, "/sections/" + str(i))
        if section.get("id") != SECTIONS[profile][i] or section.get("loaded") is not True:
            fail("Actual native fixed section is not loaded")
        for card in section.get("cards", []):
            budget.charge(work=1)
            role, obj = card.get("role"), card.get("id")
            if role not in membership or not isinstance(obj, str) or not obj:
                fail("Actual profile contains an invalid native card")
            if (role, obj) in seen or exact_pointer(card, "/handle/object") != obj or not isinstance(card.get("native"), dict) or not card["native"]:
                fail("Role inventory needs real selected native content and its handle")
            if profile == "K01" and card.get("medium") in {"illustration", "independent-asset"}:
                plates = [card] if card["medium"] == "illustration" else [card.get("illustration")]
                for plate in plates:
                    if not isinstance(plate, dict) or not plate.get("palette") or not plate.get("legend"):
                        fail("An actual Character plate needs its own palette and legend")
                if card["medium"] == "independent-asset":
                    ids = [obj, card["illustration"].get("id"), exact_pointer(card, "/mesh/id")]
                    if len(set(ids)) != 3 or not all(isinstance(v, str) and v for v in ids):
                        fail("Equipment must retain distinct actual isolated 2D and 3D identities")
            membership[role].append(obj)
            seen.add((role, obj))
    if set(step["selections"]) != set(membership):
        fail("Every actual role needs a complete independently allocated selection list")
    for role, objects in membership.items():
        if role not in OPTIONAL_ROLES.get(profile, set()) and not objects:
            fail("Actual mandatory native role has no content", role=role)
        selected = []
        for name in step["selections"][role]:
            budget.charge(work=1)
            row = results.get(name, {})
            if row.get("observation", {}).get("operation") != "derivativeSelect":
                fail("Role membership needs actual selected native records")
            card = row["result"]["content"]
            if card["role"] != role:
                fail("Selected native object belongs to a different role")
            selected.append(card["id"])
        if len(set(selected)) != len(selected) or set(selected) != set(objects):
            fail("Independent allocation did not select every actual applicable card", role=role)
    return {"profile": profile, "roles": membership, "roleCounts": {k: len(v) for k,v in membership.items()},
            "nativeCardCount": len(seen), "completeSelection": True}

def freeze_annex_profile(*, profile, file, roles, actions, export_policy, max_input_bytes,
                         maximum_elements, immutable_receivers=True):
    """Freeze actual role selections and action/effect trials for one derivative.

    Actions contain an ordered native request sequence, semantic assertions,
    and, for state-changing obligations, a distinct before/after assertion
    against independently allocated values. Real host grants still apply.
    """
    if profile not in PROFILES or set(roles) != set(ROLES[profile]):
        fail("Missing actual fixed content-role witness", profile=profile)
    pins = {profile: pin(file)}
    required = profile_actions(profile)
    if not isinstance(actions, dict) or set(actions) != set(required):
        fail("Incomplete native interface action allocation", profile=profile)
    steps = [req("header", profile, pins, "derivativeDescribe", headerOnly=True)]
    names = {"header"}
    requests = {}
    revision = pins[profile]["revision"]
    coverage = {}
    action_checks, role_checks, effect_checks = [], [], []
    truth = {"actions": {}, "roles": {}}
    allowed = INSPECTION | EXECUTION | OWNER_EFFECTS | HOST_METHODS.keys() | {
        "nativeConstructedView", "nativeCreator", "nativeOriginalCharacter", "nativeCollection", "nativeResearch"}
    for index, (action, methods) in enumerate(required.items()):
        row = actions[action]
        if not isinstance(row, dict) or set(row) != {"steps", "observations", "changes"}:
            fail("Each action needs actual requests, observations and explicit effects", action=action)
        scope = {}
        for step in row["steps"]:
            if not isinstance(step, dict) or set(step) != {"id", "request"}:
                fail("Action sequence needs a frozen native request")
            name = _step_id(step["id"])
            call = step["request"]
            if (name in names or not isinstance(call, dict) or call.get("method") not in allowed
                    or set(call) & (HOST_FIELDS | {"namespace", "revision"})):
                fail("Invalid or unpinned native interface action", action=action)
            if call["method"] in HOST_METHODS:
                if not isinstance(call.get("hostBinding"), str) or not call["hostBinding"]:
                    fail("Native host action requires an independently allocated exact capability", action=action)
            names.add(name)
            scope[name] = call["method"]
            requests[name] = deepcopy(call)
            if call["method"] in {"conversationCommit","nativeCommitPatch"} and immutable_receivers:
                fail("An owner-authorized effect requires a disposable writable receiver",action=action)
            steps.append({"id":name,"file":profile,"request":{**pins[profile],"revision":deepcopy(revision),**deepcopy(call)}})
            if call["method"] in {"conversationCommit","nativeCommitPatch"}:
                revision=observed(name,"/revision")
                if name+"-reopen" in names:
                    fail("Repeated reopen step")
                names.add(name+"-reopen")
                steps.append({"id":name+"-reopen","file":profile,"kind":"reopen"})
        if not any(action_matches(action,requests[name],methods) for name in scope):
            fail("Actual action mechanism is missing", action=action)
        key = str(index)
        truth["actions"][key] = {"observations": [], "changes": []}
        if not isinstance(row["observations"], list) or not row["observations"]:
            fail("Every interface action must observe actual native result content", action=action)
        verified = set()
        for pos, observation in enumerate(row["observations"]):
            if (not isinstance(observation, dict) or set(observation) != {"step", "path", "value"}
                    or observation["step"] not in scope):
                fail("Action evidence must reference this actual native sequence")
            path = _semantic(observation["path"])
            value = _concrete(observation["value"], "independent action truth")
            truth["actions"][key]["observations"].append(value)
            action_checks.append(from_truth(result(observation["step"], path), f"/actions/{key}/observations/{pos}"))
            request = requests[observation["step"]]
            if action_matches(action, request, methods) and e08_witness_path(action, request, path, value):
                verified.add(observation["step"])
        if not verified:
            fail("Evidence does not observe the actual required action", action=action)
        changes = row["changes"]
        if not isinstance(changes, list) or action in EFFECTS and not changes:
            fail("Actual effect requires separately observed before and after values", action=action)
        if action == "passage-selection" and not any(
                _e07_passage_witness(name, scope, requests, row["observations"], changes, pins[profile], revision)
                for name in verified):
            fail("Passage evidence needs the exact retained read, selected literal and semantic correspondence, and changed native context",
                 action=action)
        positions = {name: i for i, name in enumerate(scope)}
        coverage[clause(profile,"action",action)]="G17/"+profile+"/all_annex_actions"
        if action in EFFECTS:
            coverage[clause(profile,"effect",action)]="G17/"+profile+"/actual_effects"
        for pos, change in enumerate(changes):
            if (not isinstance(change, dict) or set(change) != {"before", "after", "path", "beforeValue", "afterValue"}
                    or change["before"] not in positions or change["after"] not in positions
                    or positions[change["before"]] >= positions[change["after"]]
                    or change["beforeValue"] == change["afterValue"]):
                fail("Actual effect cannot be an unchanged or out-of-order observation")
            if action in EFFECTS and not any(positions[change["before"]]<positions[name]<=positions[change["after"]] for name in verified):
                fail("Changed native state must straddle the observed requested action",action=action)
            path = _semantic(change["path"])
            truth["actions"][key]["changes"].append({"before": deepcopy(change["beforeValue"]), "after": deepcopy(change["afterValue"])})
            for side in ("before", "after"):
                effect_checks.append(from_truth(result(change[side], path), f"/actions/{key}/changes/{pos}/{side}"))
    inventory_steps = []
    for section in SECTIONS[profile]:
        name = "annex-section-" + section
        if name in names:
            fail("Repeated actual section")
        names.add(name)
        steps.append(req(name, profile, pins, "derivativeDescribe", revision=deepcopy(revision), section=section))
        inventory_steps.append(name)
    selections = {}
    for role, allocation in roles.items():
        rows = allocation if isinstance(allocation, list) else [allocation]
        if not rows and role not in OPTIONAL_ROLES.get(profile, set()):
            fail("Mandatory role lacks its actual independent allocation", role=role)
        truth["roles"][role] = []
        selections[role] = []
        coverage[clause(profile,"role",role)]="G17/"+profile+"/all_annex_roles"
        for pos, row in enumerate(rows):
            if not isinstance(row, dict) or not {"object", "path", "value"} <= set(row) <= {"object", "path", "value", "version"}:
                fail("Role witness needs an actual object and independent semantic value", role=role)
            obj = row["object"]
            if isinstance(obj, dict):
                if set(obj) != {"observedStep", "pointer"} or obj["observedStep"] not in requests:
                    fail("Generated role must select an actual preceding result")
                pointer(obj["pointer"], "actual returned identity")
            else:
                identity(obj, role)
            path = _semantic(row["path"])
            if not path.startswith(("/content/native/", "/content/palette", "/content/legend", "/content/relations", "/content/voiceSamples",
                                    "/content/illustration", "/content/mesh", "/context/", "/featureRecord/", "/correspondence/")):
                fail("Role assertion must inspect actual selected content", role=role)
            name = "annex-role-" + role + "-" + str(pos)
            if name in names:
                fail("Repeated interface step")
            names.add(name)
            selections[role].append(name)
            steps.append(req(name, profile, pins, "derivativeSelect", revision=deepcopy(revision), object=deepcopy(obj),
                **({"version": identity(row["version"], "actual Theme version")} if "version" in row else {})))
            truth["roles"][role].append(_concrete(row["value"], "actual role semantics"))
            role_checks.extend([exact(result(name, "/content/role"), role),
                from_truth(result(name, path), "/roles/" + role + "/" + str(pos))])
            if isinstance(obj, str):
                role_checks.append(exact(result(name, "/content/id"), obj))
    if profile != "K07":
        name = "actual-role-inventory"
        if name in names:
            fail("Repeated actual inventory step")
        steps.append({"id": name, "file": profile, "kind": "interfaceRoleInventory",
                      "sections": inventory_steps, "selections": selections})
        role_checks.append(exact(result(name, "/completeSelection"), True))
        role_checks.extend(exact(result(name, "/roleCounts/" + role), len(rows))
                           for role, rows in selections.items())
    if profile == "K07":
        coverage[clause(profile,"role","machine-authority")]="G17/"+profile+"/all_annex_roles"
        role_checks = [exact(result("header", "/humanFacing"), False), exact(result("header", "/state"), "machine-only")]
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    metrics = {"all_annex_roles": role_checks, "all_annex_actions": action_checks, "actual_effects": effect_checks}
    instruments = [assertion_instrument("G17/" + profile + "/" + name, checks, **args)
                   for name, checks in metrics.items()]
    return {"experiment": {"schema": "asterion.native-experiment/1", "steps": steps,
            "immutableReceivers": [profile] if immutable_receivers else []},
            "protectedTruth": truth, "instruments": instruments, "annexCoverage": coverage, "executed": False}

def bind_g17_trial(*, trial, profile, task_identity, evidence, independent_group, stratum,
                   observables, worked_observations, annex_clauses, instruments, budget, review_policy=None):
    """Create the actual CompleteProductPlan task and sealed task-reader row.

    Each supplied instrument pin is independently enrolled later. The metric
    must select a descriptor produced by this trial, not an arbitrary label.
    No grant or acceptance is created by binding this allocation.
    """
    from .native_evaluation import observed_fingerprint
    if profile not in PROFILES:
        fail("Unknown G17 derivative")
    if not isinstance(observables, dict) or not observables or not set(observables) <= GATE_OBSERVABLES["G17"]:
        fail("Invalid G17 observable allocation")
    descriptors = {d["specification"]["metric"]: d["specification"] for d in trial["instruments"]}
    equations = {"D29/" + name for name in numerical_references("D29")}
    selected_equations = equations & descriptors.keys()
    if set(instruments) != set(observables.values()) | selected_equations:
        fail("Every exact instrument must be independently pinned")
    bindings = {}
    for key, metric in {**observables, **{equation: equation for equation in selected_equations}}.items():
        if metric not in descriptors:
            fail("Observable lacks its actual independent descriptor", observable=key)
        binding = instruments[metric]
        if not isinstance(binding, dict) or set(binding) != {"identity", "owner", "revision", "kind"} or binding["identity"] != metric:
            fail("Missing exact named instrument enrollment", observable=key)
        owner = pin({"namespace": binding["owner"], "revision": binding["revision"]})
        if binding["kind"] != descriptors[metric]["kind"]:
            fail("Instrument kind differs from frozen measurement")
        if key in {"target_devices", "owner_ux_review"}:
            if descriptors[metric].get("measure") != "owner-review" or descriptors[metric].get("requireNativeInspection") is not True:
                fail("Device/UX acceptance requires independent native signed review")
        if key in {"conventional_exports", "independent_edit_playback"} and not trial.get("outputObservations"):
            fail("Conventional evidence requires actual independent decoded artifacts")
        bindings[key] = {"identity": metric, "owner": owner["namespace"], "revision": owner["revision"], "kind": binding["kind"]}
    if not isinstance(worked_observations, dict) or not set(worked_observations) <= set(REQUIRED_OBSERVATIONS["D29"]) or not set(worked_observations.values()) <= set(observables):
        fail("D29 worked behavior is missing its measured gate observable")
    if not isinstance(annex_clauses, list) or not annex_clauses or len(set(annex_clauses)) != len(annex_clauses):
        fail("Provide exact controlling Annex clause allocation")
    registry=annex_clause_registry()
    coverage=dict(trial.get("annexCoverage",{}))
    known={"fixed_layouts":"D29/fixed-layout/"+profile,"machine_only_k07":"D29/fixed-layout/K07",
        "conventional_exports":"D29/conventional/"+profile,"independent_edit_playback":"D29/conventional/"+profile,
        "all_derivatives":"D29/actual-all-profile-selection",
        "contextual_changes":"D29/actual-conversational-edit" if profile=="K01" else "G17/"+profile+"/actual_effects"}
    for key,metric in known.items():
        if observables.get(key)==metric and metric in descriptors:
            for name,(owner,dimension) in registry.items():
                if owner==profile and dimension==key:
                    coverage[name]=metric
    contextual_metric="D29/contextual-identity-and-version-selection"
    if observables.get("all_annex_actions")==contextual_metric and contextual_metric in descriptors:
        for action in ({"K01":("isolated-equipment","palette-correspondence","voice"),"K03":("version","system")}.get(profile,())):
            coverage[clause(profile,"action",action)]=contextual_metric
    for target in ("SM-S948B-native","browser-companion"):
        for category,key in (("device","target_devices"),("owner-review","owner_ux_review")):
            metric="D29/owner-review/"+profile+"/"+target
            if observables.get(key)==metric and descriptors.get(metric,{}).get("reviewCriterion")=="Annex A "+profile+" "+target+" actual native interaction, production quality and owner UX":
                coverage[clause(profile,category,target)]=metric
    for name in annex_clauses:
        if name not in registry:
            fail("Unknown normative Annex A clause",clause=name)
        owner,dimension=registry[name]
        if owner!=profile or coverage.get(name)!=observables.get(dimension) or not coverage.get(name):
            fail("Annex clause lacks the corresponding actual compiled observation",clause=name)
    worked_metrics={
        "all_derivative_native_interfaces":{"D29/actual-all-profile-selection"},
        "equipment_content_selection":{"D29/contextual-identity-and-version-selection"},
        "per_plate_palette":{"D29/contextual-identity-and-version-selection"},
        "playable_attributed_voice":{"D29/contextual-identity-and-version-selection"},
        "actual_conversational_edit":{"D29/actual-conversational-edit"},
        "theme_version_system_selection":{"D29/contextual-identity-and-version-selection"},
        "decoded_comparison":{"D29/conventional/"+profile},
        "conventional_roundtrip":{"D29/conventional/"+profile},
        "target_device_interaction":{"D29/owner-review/"+profile+"/"+target for target in ("SM-S948B-native","browser-companion")},
        "independent_owner_review":{"D29/owner-review/"+profile+"/"+target for target in ("SM-S948B-native","browser-companion")},
        "machine_only_k07":{"D29/fixed-layout/K07"},
    }
    for name,dimension in worked_observations.items():
        if name == "decoded_comparison" and (profile != "E01" or len(trial.get("outputObservations", {})) < 2 or
                any(reader.get("mediaTypes") != ["image/png"] for reader in trial["outputObservations"].values())):
            fail("D29 decoded comparison must observe the actual independent Anime PNG pair")
        if observables[dimension] not in worked_metrics[name]:
            fail("D29 obligation must bind its actual behavioral observation",observation=name)
    request = {"experiments": {"candidate": deepcopy(trial["experiment"])},
               "outputObservations": {"candidate": deepcopy(trial.get("outputObservations", {}))}}
    truth = deepcopy(trial["protectedTruth"])
    review_metrics = {metric for metric in observables.values() if descriptors[metric].get("measure") == "owner-review"}
    if review_metrics:
        if len(review_metrics) != 1 or not isinstance(review_policy, dict) or set(review_policy) - {"policy", "policyDigest", "revokedReviewerKeys"}:
            fail("Each independent native review needs its own exact frozen protected policy")
        metric = next(iter(review_metrics))
        policy, policy_digest = review_policy.get("policy"), review_policy.get("policyDigest")
        target = trial.get("reviewTargets", {}).get(metric)
        if (not isinstance(policy, dict) or policy.get("schema") != "asterion.quality-review-policy/1"
                or policy.get("task") != task_identity or policy.get("evidence") != evidence
                or policy.get("independentGroup") != independent_group or policy.get("metric") != metric
                or policy.get("reviewerRole") != descriptors[metric]["reviewerRole"]
                or policy.get("requireNativeInspection") is not True or policy.get("blinded") is not False
                or policy.get("requiredArtifactIds") != trial.get("reviewArtifactIds")
                or not isinstance(policy_digest, str) or len(policy_digest) != 64
                or any(c not in "0123456789abcdef" for c in policy_digest)):
            fail("Frozen review policy differs from the independently allocated actual trial and artifact scope")
        scope = policy.get("deviceScope")
        if (not isinstance(scope, dict) or not target or scope.get("targetProfile") != target
                or len(scope) < 2 or any(not isinstance(key, str) or not key or value is None or value == ""
                    for key, value in scope.items())):
            fail("An actual-device review requires exact independently allocated target observations")
        if target=="SM-S948B-native":
            pin=policy.get("d29PhysicalDevicePreflight")
            if (not isinstance(pin,dict) or set(pin)!={"sha256","bytes"} or type(pin["bytes"]) is not int
                    or not 1<=pin["bytes"]<=65536 or not isinstance(pin["sha256"],str) or not re.fullmatch(r"[0-9a-f]{64}",pin["sha256"])
                    or scope.get("model")!="SM-S948B" or scope.get("abi")!="arm64-v8a"
                    or not all(isinstance(scope.get(k),str) and 1<=len(scope[k])<=n for k,n in (("android",64),("package",256)))
                    or type(scope.get("nativeLibraryBytes")) is not int or not 1<=scope["nativeLibraryBytes"]<=256*1024*1024
                    or any(not isinstance(scope.get(key),str) or not re.fullmatch(r"[0-9a-f]{"+str(n)+r"}",scope[key])
                           for key,n in (("installedApkSha256",64),("declaredRuntimePin",40),("deviceSerialSha256",64),
                                         ("embeddedBuildReceiptSha256",64),("sourceGitTree",40),("nativeLibrarySha256",64)))):
                fail("D29 Samsung qualification needs its physical preflight bytes and exact embedded source and ARM64 build identity")
        criterion = descriptors[metric]["reviewCriterion"]
        criteria = policy.get("criteria")
        if (not isinstance(criteria, list) or len([row for row in criteria if isinstance(row, dict)
                    and row.get("id") == criterion and row.get("kind") == "approval"]) != 1):
            fail("Native owner review requires its independently frozen actual approval criterion")
        revoked = review_policy.get("revokedReviewerKeys", [])
        if not isinstance(revoked, list) or any(not isinstance(key, str) or len(key) != 64
                or any(c not in "0123456789abcdef" for c in key) for key in revoked):
            fail("Invalid independently allocated reviewer revocations")
        # These are frozen policy inputs, not review judgments. The actual
        # native verifier checks the signed policy digest and device records.
        truth.update({"policyDigest": policy_digest, "reviewPolicy": deepcopy(policy),
            "task": task_identity, "evidence": evidence, "independentGroup": independent_group,
            "metric": metric, "revokedReviewerKeys": deepcopy(revoked)})
    elif review_policy is not None:
        fail("No independent owner review is assigned to this trial")
    row = {"identity": identity(task_identity, "task"), "profile": profile, "evidence": identity(evidence, "independent evidence"),
           "independent_group": identity(independent_group, "independent group"), "stratum": identity(stratum, "stratum")}
    task = {**row, "gate": "G17", "observables": sorted(observables), "instruments": bindings, "fixtures": ["D29"],
            "workedEquations": sorted(selected_equations), "workedObservations": {"D29": deepcopy(worked_observations)} if worked_observations else {},
            "annexClauses": deepcopy(annex_clauses), "requestDigest": observed_fingerprint(request, budget),
            "truthDigest": observed_fingerprint(truth, budget)}
    return {"planTask": task, "taskReaderRow": {**row, "request": request, "truth": truth}, "executed": False}

def validate_g17_plan_tasks(tasks, *, annex_clauses):
    """Enforce the complete interface gate even for a hand-authored release plan."""
    tasks = [task for task in tasks if task.get("gate") == "G17"]
    if set(t["profile"] for t in tasks) != set(PROFILES) or len({t["identity"] for t in tasks}) != len(tasks):
        fail("G17 must allocate all sixteen actual derivatives without repeated tasks")
    actual_annex = {clause for t in tasks for clause in t["annexClauses"]}
    required_annex=set(annex_clause_registry())
    if not required_annex <= set(annex_clauses) or not required_annex <= actual_annex:
        fail("G17 omits exact controlling Annex clauses",missing=sorted(required_annex-actual_annex),extra=sorted(actual_annex-required_annex))
    required = {"fixed_layouts", "all_annex_roles", "all_annex_actions", "actual_effects"}
    for profile in PROFILES:
        covered = {o for t in tasks if t["profile"] == profile for o in t["observables"]}
        needed = required | ({"machine_only_k07"} if profile == "K07" else {"target_devices", "owner_ux_review", "contextual_changes"})
        if profile in {"K01", "K03", "K04", "K05", "K06"} or profile.startswith("E"):
            needed |= {"conventional_exports", "independent_edit_playback"}
        if not needed <= covered:
            fail("G17 derivative lacks required actual observation dimensions", profile=profile, missing=sorted(needed-covered))
    if {o for t in tasks for o in t["observables"]} != GATE_OBSERVABLES["G17"]:
        fail("G17 gate coverage is incomplete")
    if {k for t in tasks for k in t.get("workedObservations", {}).get("D29", {})} != set(REQUIRED_OBSERVATIONS["D29"]):
        fail("D29 behavioral trace allocation is incomplete")
    if {k for t in tasks for k in t["workedEquations"]} != {"D29/" + n for n in numerical_references("D29")}:
        fail("D29 actual arithmetic allocation is incomplete")
    registry = annex_clause_registry()
    for task in tasks:
        for name in task["annexClauses"]:
            if name not in registry:
                continue
            owner, dimension = registry[name]
            if owner != task["profile"] or dimension not in task["observables"]:
                fail("A G17 clause is assigned to a different profile or observation", clause=name)
            if dimension in {"target_devices", "owner_ux_review"}:
                target = name.rsplit("/", 1)[-1]
                if task["instruments"][dimension]["identity"] != "D29/owner-review/" + owner + "/" + target:
                    fail("Native device review is bound to another target", clause=name)
    return tasks


def require_g17_coverage(allocations, *, annex_clauses):
    """Reject incomplete G17 allocation before the full release plan is frozen."""
    tasks = validate_g17_plan_tasks([a["planTask"] for a in allocations], annex_clauses=annex_clauses)
    if len(tasks) != len(allocations):
        fail("An interface allocation cannot substitute a different gate")
    return {"tasks": tasks, "taskReaderRows": [a["taskReaderRow"] for a in allocations], "executed": False}

def attach_native_device_review(trial, *, profile, target, reviewer_namespace, reviewer_keys,
                                export_policy, max_input_bytes, maximum_elements):
    """Allocate independent actual-device review without asserting it happened."""
    from .wp08_interface_trials import native_device_review_instrument
    if profile not in PROFILES or profile=="K07" or target not in {"SM-S948B-native","browser-companion"}:
        fail("Actual human interface review requires an admitted target and derivative")
    if not trial.get("reviewArtifactIds"):
        fail("Device review requires actual allocated native capture artifacts")
    captures={step.get("artifact") for step in trial["experiment"]["steps"] if step.get("kind")=="captureFrame" and step.get("file")==profile}
    if not set(trial["reviewArtifactIds"])<=captures:
        fail("Review artifacts must select actual captures of this derivative")
    out=deepcopy(trial)
    metric="D29/owner-review/"+profile+"/"+target
    if any(d["specification"]["metric"]==metric for d in out["instruments"]):
        fail("Repeated independent review instrument")
    out.setdefault("reviewTargets", {})[metric] = target
    out["instruments"].append(native_device_review_instrument(metric=metric,
        reviewer_namespace=reviewer_namespace,reviewer_keys=reviewer_keys,
        criterion="Annex A "+profile+" "+target+" actual native interaction, production quality and owner UX",
        export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=maximum_elements))
    return out
