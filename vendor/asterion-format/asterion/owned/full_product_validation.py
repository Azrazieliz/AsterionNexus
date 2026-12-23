"""Frozen complete-product trials through the actual native file host.

This source connects all gate dimensions to actual independently pinned
instruments, real product sequences and conventional byte readers. Evidence,
truth, trained candidate files, host grants and device/runtime availability are
separate later-phase prerequisites. No plan, placeholder model, successful
codec read or coverage declaration can produce release acceptance here.
"""
from __future__ import annotations

from contextlib import ExitStack
from dataclasses import dataclass, field
from pathlib import Path
import os
import stat
from time import monotonic

from .contracts import OwnedFault, digest
from .conformance import CompleteProductPlan, NativeIndependentInstrument, strict_json, reserved, validate_observation_binding
from .conventional_observation import observe_outputs
from .visual_observation import observe_visual_edits, observe_visual_images, observe_visual_sets
from .radiometric_observation import observe_radiometry
from .checkpoint19_wp04_scenarios import validate_worked_request, observe_worked_scenario, d24_frame_projection
from .native_evaluation import observed_fingerprint, save_evaluation_record
from .wp04_equipment_view_observation import validate_equipment_request, observe_equipment_views
from .native_experiments import NativeExperimentSession, recovery_submission
from .ownership import MemoryOwner
from .retained_trial import RetainedTrialStore
from .process_trial import ProcessTrialHost, process_policy


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


@dataclass(frozen=True)
class ObservedProduct:
    profile: str
    native_state: dict
    outputs: dict
    receipts: list
    conventional: dict
    independentVisual: dict = field(default_factory=dict)


def replay_content(result, decoded, visual=None):
    """The actual semantic/export state, excluding measured execution timing.

    Only transport-level receipts/counters are removed, at the exact native
    result envelope. A same-named field inside an owned output stays content.
    The first execution's complete timing/receipt evidence is retained in the
    durable journal and reused after a byte-identical result is reconstructed.
    """
    state = result.native_state
    steps = {}
    for identity, step in state["steps"].items():
        value = step["result"]
        operation = step["observation"].get("operation")
        if isinstance(value, dict) and operation in {"nativeInvoke", "derivativeInvoke", "viewOperation", "nativeQuery", "query", "nativeResourceRead", "nativeVerify", "conversationResolve",
            "nativeTask", "derivativeTask", "derivativeAction", "nativeStagePatch", "nativeCommitPatch", "conversationCommit", "nativeExperience", "nativeLearningCycle", "nativeConstruct", "nativeStageCandidate", "nativePublishCandidate", "nativeMaterializePortable", "nativeTransaction", "nativeEvolution", "nativeConformance"}:
            value = {key: item for key, item in value.items() if key not in {"receipt", "budget"}}
        steps[identity] = {"operation": operation, "result": value}
    return {"profile": result.profile, "experiment": state["experiment"], "files": state["files"], "steps": steps,
        "receiversBefore": state["receiversBefore"], "receiversAfter": state["receiversAfter"],
        **({"executionScope":state["executionScope"]} if "executionScope" in state else {}),
        **({"d23FreshThemeHost":state["d23FreshThemeHost"]} if "d23FreshThemeHost" in state else {}),
        "outputs": {identity: {"mediaType": artifact.media_type, "namespace": artifact.namespace, "revision": artifact.revision,
            "sha256": artifact.sha256, "size": artifact.size} for identity, artifact in result.outputs.items()},
        "conventional": decoded.records, "independentVisual": visual or {}}


def bind_reopened_product(row, side, result, decoded, visual, budget, *, completed=False):
    """Bind all pure observations of reopened output, including derived witnesses."""
    fingerprint = observed_fingerprint(replay_content(result, decoded, visual), budget)
    previous = row["actualOutputs"].get(side)
    if (completed or side in row["actualOutputs"]) and previous != fingerprint:
        fail("replay_changed", "Independent decoding of retained trial evidence changed")
    row["actualOutputs"][side] = fingerprint


def require_observation_binding(observation, frozen, binding):
    reason = validate_observation_binding(observation, frozen, binding)
    if reason is not None:
        fail("invalid_verifier", "Independent observation differs from its frozen allocation", reason=reason)


def reobserve_measurement(previous, actual, budget):
    """Only transport receipts may differ when a pure instrument is replayed."""
    retained = {key: value for key, value in previous.items() if key != "receipt"}
    measured = {key: value for key, value in actual.items() if key != "receipt"}
    if observed_fingerprint(retained, budget) != observed_fingerprint(measured, budget):
        fail("replay_changed", "Retained independent measurement differs from the actual pinned re-observation")


def validate_recovered_trial(row, frozen, experiments):
    """Reject incomplete or substituted resume records before reusing evidence."""
    if not isinstance(row, dict) or row.get("task") != frozen["identity"]:
        fail("stale_receipt", "Resume row changed its frozen trial identity")
    if any(row.get(key) != frozen[key] for key in ("gate", "profile", "stratum", "evidence", "independent_group")):
        fail("stale_receipt", "Resume row changed the independent trial scope")
    instruments = frozen["instruments"]
    for field, allocated in (("observations", instruments), ("actualOutputs", experiments), ("executionEvidence", experiments)):
        if not isinstance(row.get(field), dict) or not set(row[field]) <= set(allocated):
            fail("stale_receipt", "Resume row contains unallocated or malformed evidence", field=field)
    if type(row.get("complete")) is not bool or type(row.get("finalFailure")) is not bool:
        fail("stale_receipt", "Resume state is not an exact terminal or nonterminal state")
    if not set(row["actualOutputs"]) <= set(row["executionEvidence"]):
        fail("stale_receipt", "Decoded output has no retained execution evidence")
    if row["observations"] and set(row["actualOutputs"]) != set(experiments):
        fail("unavailable_observation", "Independent results precede complete conventional observation")
    original = row.get("originalObservationReceipts", {})
    if not isinstance(original, dict) or not set(original) <= set(row["observations"]) or not all(original.values()):
        fail("stale_receipt", "Original independent receipts do not match retained observations")
    for observable, observation in row["observations"].items():
        require_observation_binding(observation, frozen, instruments[observable])
    if row["complete"]:
        if row["finalFailure"] or row.get("failure") is not None or any(
                set(row[field]) != set(allocated) for field, allocated in
                (("observations", instruments), ("actualOutputs", experiments), ("executionEvidence", experiments))):
            fail("unavailable_observation", "Completed trial lacks its full retained independent evidence")
    return row["complete"]


class FullProductValidation:
    """Run each whole frozen trial, retaining honest failures and resume state.

    The host's session factory selects files, writable fixture copies and
    authority by frozen task identity/side. It receives no independently held
    truth and cannot replace a trial request. Every returned session must be an
    actual NativeExperimentSession backed by the existing C-ABI host.
    """
    def __init__(self, plan, *, task_reader, session_factory, instruments, journal,
                 output_authorities=None, scratch_root=None, process_host=None, d19_cutovers=None, d18_portable_hosts=None,
                 d23_baseline_hosts=None, d26_cache_hosts=None):
        if not isinstance(plan, CompleteProductPlan):
            fail("incomplete_validation", "The complete checkpoint scope must be frozen before execution")
        self.plan, self.task_reader, self.session_factory = plan, task_reader, session_factory
        self.instruments, self.journal = dict(instruments), Path(journal)
        self.output_authorities = dict(output_authorities or {})
        self.scratch_root = scratch_root
        if process_host is not None and not isinstance(process_host, ProcessTrialHost):
            fail("incompatible_host", "Independent process observations require their actual protected process host")
        self.process_host = process_host
        self.d19_cutovers = {key:dict(value) for key,value in (d19_cutovers or {}).items()}
        self.d18_portable_hosts = dict(d18_portable_hosts or {})
        self.d23_baseline_hosts = dict(d23_baseline_hosts or {})
        self.d26_cache_hosts = dict(d26_cache_hosts or {})
        # The independent journal's host-owned sibling is its durable
        # conventional evidence store, never a path supplied by a candidate.
        self.trial_store = RetainedTrialStore(self.journal)
        expected = {}
        for task in plan.plan["tasks"]:
            for binding in task["instruments"].values():
                name = binding["identity"]
                if name in expected and expected[name] != binding:
                    fail("invalid_validation", "One independent instrument name refers to conflicting frozen authority")
                expected[name] = binding
        if set(self.instruments) != set(expected):
            fail("unavailable_verifier", "Complete-product execution requires every frozen actual instrument")
        for name, binding in expected.items():
            instrument = self.instruments[name]
            if not isinstance(instrument, NativeIndependentInstrument) or instrument.owner != binding["owner"] or instrument.revision != binding["revision"] or instrument.metric != name:
                fail("circular_evaluation", "The host did not bind the exact independently owned native evaluator", instrument=name)

    def _recover(self, budget, retained):
        initial = {"schema": "asterion.full-product-observations/1", "plan": self.plan.identity, "tasks": {}}
        if not self.journal.exists():
            retained.claim(initial)
            return initial
        descriptor = os.open(self.journal, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
        with os.fdopen(descriptor, "rb") as stream:
            before = os.fstat(stream.fileno())
            if not stat.S_ISREG(before.st_mode):
                fail("invalid_evaluation", "Resume journal must be a host-owned ordinary record")
            with reserved(budget, before.st_size * 64 + 65536):
                raw = stream.read(before.st_size + 1)
                after = os.fstat(stream.fileno())
                if len(raw) != before.st_size or (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
                    fail("stale_receipt", "Independent resume journal changed during bounded reading")
                record = strict_json(raw, budget)
                if any(record.get(key) != initial[key] for key in ("schema", "plan")) or not isinstance(record.get("tasks"), dict):
                    fail("stale_receipt", "Resumed full-product observations belong to another frozen plan")
                retained.claim(record)
                return record

    def run(self, *, budget, grants):
        if not {"product_execution", "independent_evaluation"} <= set(grants):
            fail("execution_not_authorized", "Complete-product experiments require the later execution/validation phase")
        if digest(self.plan.plan) != self.plan.identity:
            fail("stale_receipt", "The complete plan changed after its independent scope was frozen")
        expected = {task["identity"]: task for task in self.plan.plan["tasks"]}
        with MemoryOwner(budget) as retained:
            state = self._recover(budget, retained)
            if not set(state["tasks"]) <= set(expected):
                fail("stale_receipt", "The resume journal contains an unallocated trial")
            seen = set()
            from .d18_impact_gate import (SUMMARY as D18_IMPACT_OUTPUT, requirements as d18_impact_requirements,
                selection as d18_impact_selection, observe as d18_impact_observe, reconcile as d18_impact_reconcile)
            d18_allocations, d18_observations = {}, {}
            exact_d24 = set()
            protected_worked = {name: {} for name in ('D01', 'D02', 'D06', 'D14')}
            from .wp04_d24_qualification import has_exact_d24_native_route, exact_d24_succeeded
            from .d23_bootstrap_join import (requirements as d23_requirements, reopen as d23_reopen,
                                             observe as d23_observe, reconcile as d23_reconcile,
                                             admit_fresh_theme_host as d23_admit_theme)
            d23_allocations, d23_observations = {}, {}
            technical_voice_writing = {"D12": set(), "D13": set()}
            voice_pins = {}
            for task in self.task_reader(self.plan.identity):
                budget.charge(work=1)
                identity = task.get("identity")
                if identity not in expected or identity in seen:
                    fail("evidence_leakage", "Actual held-out task repeats or escapes the complete frozen allocation")
                seen.add(identity)
                frozen = expected[identity]
                if any(task.get(key) != frozen[key] for key in ("evidence", "independent_group", "profile", "stratum")):
                    fail("evidence_leakage", "Actual task changed its source, grouping, derivative or stratum")
                if observed_fingerprint(task.get("request"), budget) != frozen["requestDigest"] or observed_fingerprint(task.get("truth"), budget) != frozen["truthDigest"]:
                    fail("stale_receipt", "Actual request/truth differs from the pre-feedback frozen bytes")
                request = task["request"]
                from .wp04_instrument_enrollment import (TRIAL_ENROLLMENT_KEY, verify_trial_request_enrollment,
                                                         verify_trial_runtime_independence)
                shared_enrollment = bool(set(frozen.get("fixtures", ())) & {"D14", "D20", "D21", "D22", "D28"}
                                         or TRIAL_ENROLLMENT_KEY in request)
                if shared_enrollment:
                    verify_trial_request_enrollment(request,frozen,self.instruments)
                if "D28" in frozen.get("fixtures", ()) and (
                        frozen.get("gate") == "G16" or frozen.get("workedObservations", {}).get("D28")):
                    from .wp09_shared_trials import verify_d28_route
                    verify_d28_route(request, task["truth"], frozen, budget)
                from .d03_protected_theme import verify as require_d03
                require_d03(request, task["truth"], frozen, budget)
                from .d07_protected_fusion import OUTPUT as D07_OUTPUT, observe as observe_d07, verify as verify_d07
                d07_fusion = verify_d07(request, task["truth"], frozen, budget)
                from .d07_protected_fusion import D25_OUTPUT, freeze_d25, observe_d25
                d25_fusion = freeze_d25(request, task["truth"], frozen, budget)
                from .d20_graph_replay import OUTPUT as D20_OUTPUT, observe as observe_d20_graph, verify_route as d20_graph_route
                d20_graph=d20_graph_route(request,frozen,task["truth"])
                from .d20_dispatch_cache import OUTPUT as D20_DISPATCH_OUTPUT, observe as observe_d20_dispatch, verify_route as d20_dispatch_route
                d20_dispatch=d20_dispatch_route(request,frozen,task["truth"])
                from .d20_weight_observation import verify_route as verify_d20_owned_parameter
                d20_owned_parameter=verify_d20_owned_parameter(request,frozen,task["truth"])
                from .d26_visual_omission import verify_route as verify_d26_visual_omission
                d26_cache = verify_d26_visual_omission(request, task["truth"], frozen)
                from .d20_renderer_workspace import OUTPUT as D20_CPU_RENDERER_OUTPUT, observe as observe_d20_renderer, verify_route as d20_renderer_route
                d20_renderer=d20_renderer_route(request,frozen,task["truth"])
                d20_worked=frozen.get("workedObservations",{}).get("D20",{})
                if "actual_deleted_disposable_state" in d20_worked:
                    if (d20_worked["actual_deleted_disposable_state"]!="indexed_exhaustive_equivalence"
                            or not d20_graph or not d20_graph.get("searchEmbeddingBinding")
                            or d20_dispatch is None or d20_renderer is None or d20_owned_parameter is None):
                        fail("incomplete_worked_fixture","D20 requires separate actual bitmap, search embedding, dispatch and native renderer disposal plus an independently located owned weight")
                from .d21_portable_trials import D21_REQUEST_KEY, verify_d21_frozen_route
                if "D21" in frozen.get("fixtures",()):
                    verify_d21_frozen_route(request,task["truth"],frozen,budget)
                elif D21_REQUEST_KEY in request:
                    fail("invalid_validation", "An unrelated task cannot borrow a frozen D21 acceptance scope")
                if request.get("wp04Qualification") is not None:
                    from .wp04_instrument_enrollment import verify_wp04_request_enrollment
                    verify_wp04_request_enrollment(request,frozen,self.instruments)
                from .d22_transaction_trials import verify_d22_frozen_route,admit_d22_transaction_host
                d22_transaction=verify_d22_frozen_route(request,task["truth"],frozen,budget)
                from .d22_history_geometry import validate_history_geometry
                d22_history_geometry=validate_history_geometry(request,frozen,task["truth"])
                from .d22_crash_trials import OUTPUT as D22_CRASH_OUTPUT,verify_crash_request
                d22_crash=verify_crash_request(request,frozen)
                from .d13_writing_trials import OUTPUT as D13_OUTPUT, freeze_route as d13_route, observe_trial as observe_d13
                d13_writing = d13_route(request, frozen, task["truth"], budget)
                from .d12_voice_trials import (OUTPUT as D12_OUTPUT, freeze_route as d12_route,
                                               observe_trial as observe_d12, validate_session as validate_d12_session)
                d12_voice = d12_route(request, frozen, task["truth"], budget)
                for fixture, technical_route in (("D12", d12_voice), ("D13", d13_writing)):
                    if technical_route and technical_route.get("technical"):
                        technical_voice_writing[fixture].add(identity)
                if d12_voice and (d12_voice.get("technical") or "identityStep" in d12_voice):
                    from .d12_identity_trials import voice_scope
                    voice_pins[identity] = voice_scope(d12_voice)
                from .d11_sound_trials import (OUTPUT as D11_OUTPUT, freeze_route as d11_route,
                                                observe_trial as observe_d11, validate_session as validate_d11_session)
                d11_sound = d11_route(request, frozen, task["truth"], budget)
                from .d04_artist_trials import (OUTPUT as D04_OUTPUT, freeze_route as d04_route,
                                                observe_trial as observe_d04, validate_session as validate_d04_session)
                d04_artist = d04_route(request, frozen, task["truth"], budget)
                from .d02_drawing_trials import (OUTPUT as D02_OUTPUT, freeze_route as d02_route,
                                                 observe_trial as observe_d02, validate_session as validate_d02_session)
                d02_drawing = d02_route(request, frozen, task["truth"], budget)
                from .d06_drawing_trials import (OUTPUT as D06_OUTPUT, freeze_route as d06_route,
                                                 observe_trial as observe_d06, validate_session as validate_d06_session)
                d06_drawing = d06_route(request, frozen, task["truth"], budget)
                from .d16_theme_trials import (OUTPUT as D16_OUTPUT, freeze_route as d16_route,
                                               observe_trial as observe_d16, validate_session as validate_d16_session)
                d16_theme = d16_route(request, frozen, task["truth"], budget)
                from .wp03_visual_trials import freeze_d27, validate_d27_session, observe_d27
                d27_theme = freeze_d27(request, frozen, task["truth"], budget)
                from .d14_identification_trials import verify_d14_request
                d14_attribution=verify_d14_request(request,frozen,task["truth"],budget)
                wp04_scenario = validate_worked_request(request, frozen, truth=task["truth"])
                if has_exact_d24_native_route(request,frozen,task["truth"]):
                    exact_d24.add(identity)
                if isinstance(request.get("wp04Scenario"),dict) and request["wp04Scenario"].get("fixture")=="D01":
                    from .wp04_d01_qualification import SCHEMA as D01_SCHEMA
                    bound=request["wp04Scenario"].get("d01_attachment") is not None
                    if bound!=(request.get("wp04Qualification")==D01_SCHEMA) or bound!=("wp04D01Enrollment" in task["truth"]):
                        fail("invalid_validation","Normal D01 admission requires the exact sealed original native authority and evaluator scope")
                    if bound:
                        protected_worked["D01"][identity] = frozen.get("workedObservations", {}).get("D01", {})
                for name, admitted in (("D02", d02_drawing), ("D06", d06_drawing), ("D14", d14_attribution)):
                    if admitted is not None:
                        protected_worked[name][identity] = frozen.get("workedObservations", {}).get(name, {})
                if isinstance(request.get("wp04Scenario"),dict) and request["wp04Scenario"].get("fixture")=="D08":
                    from .wp04_d08_qualification import SCHEMA as D08_SCHEMA
                    binding=request["wp04Scenario"].get("d08_enrollment")
                    enrolled=task["truth"].get("wp04D08Enrollment")
                    if (((binding is not None)!=(request.get("wp04Qualification")==D08_SCHEMA))
                            or ((binding is not None)!=(isinstance(enrolled,dict)))
                            or (binding is not None and any(binding[key]!=enrolled.get(key) for key in ("guard","sources")))):
                        fail("invalid_validation","Normal D08 requires the exact sealed original native authority and authorized edit guard")
                d19_protected=None
                if "D19" in frozen.get("fixtures",()):
                    from .wp04_d19_qualification import SCHEMA as D19_QUALIFICATION
                    from .d19_protected_gate_join import require_frozen_cutovers
                    if request.get("wp04Qualification")!=D19_QUALIFICATION or identity not in self.d19_cutovers:
                        fail("incomplete_validation","D19 normal acceptance needs both independently enrolled protected rejected forks")
                    d19_protected=require_frozen_cutovers(task["truth"])
                if isinstance(request.get("wp04Scenario"),dict) and request["wp04Scenario"].get("fixture")=="D19":
                    from .wp04_d19_qualification import SCHEMA as D19_SCHEMA
                    bound=request["wp04Scenario"].get("d19_attachments") is not None
                    if bound!=(request.get("wp04Qualification")==D19_SCHEMA) or bound!=("wp04D19Enrollment" in task["truth"]):
                        fail("invalid_validation","Normal D19 requires sealed exact owner clips, replacement body, and evaluator scope")
                from .wp04_g02_geometry_qualification import validate_g02_geometry_request
                wp04_g02_geometry=validate_g02_geometry_request(request,frozen,task["truth"])
                from .wp04_g06_occluded_character_qualification import validate_request as validate_occluded_character
                wp04_occluded_character=validate_occluded_character(request,frozen,task["truth"])
                from .wp04_short_layer_qualification import validate_request as validate_short_layer
                wp04_short_layer=validate_short_layer(request,frozen,task["truth"])
                from .wp04_g02_retained_character import validate_retained_character_request
                wp04_g02_retained=validate_retained_character_request(request,frozen,task["truth"])
                from .wp04_g13_learned_qualification import validate_g13_learned_request
                wp04_g13_learned=validate_g13_learned_request(request,frozen,task["truth"])
                from .d26_domain_omission import require_companion_request
                require_companion_request(frozen, wp04_g13_learned)
                from .wp04_g06_mechanics_qualification import validate_g06_mechanics_request
                wp04_g06_mechanics=validate_g06_mechanics_request(request,frozen,task["truth"])
                from .wp04_character_chart_bank_qualification import validate_character_bank
                wp04_character_bank=validate_character_bank(request,frozen,task["truth"])
                from .wp04_finite_hinge_qualification import validate_finite_hinge
                wp04_finite_hinge=validate_finite_hinge(request,frozen,task["truth"])
                from .wp04_finite_concurrent_qualification import validate_request as validate_finite_concurrent
                wp04_finite_concurrent=validate_finite_concurrent(request,frozen,task["truth"])
                from .wp04_finite_rig_qualification import validate_request as validate_finite_rig
                wp04_finite_rig=validate_finite_rig(request,frozen,task["truth"])
                from .wp04_nested_orientation_qualification import validate_request as validate_nested_orientation
                wp04_nested_orientation=validate_nested_orientation(request,frozen,task["truth"])
                from .wp04_mixed_scene_qualification import validate_request as validate_mixed_scene
                wp04_mixed_scene=validate_mixed_scene(request,frozen,task["truth"])
                from .wp04_stereo_semantic_qualification import validate_stereo_semantic_request
                wp04_stereo_semantic=validate_stereo_semantic_request(request,frozen,task["truth"])
                from .wp04_k01_measured_reuse import validate_k01_measured_reuse
                wp04_k01_reuse=validate_k01_measured_reuse(request,frozen,task["truth"])
                wp04_equipment = validate_equipment_request(request, frozen,
                    expected_binding=isinstance(task.get("truth"),dict) and "wp04EquipmentViews" in task["truth"])
                equipment_edit=request.get("wp04EquipmentEdit")
                if equipment_edit is not None:
                    from .wp04_d29_equipment_edit import validate_edit_truth
                    edit_truth=task["truth"].get("wp04EquipmentEditTruth")
                    validate_edit_truth(edit_truth)
                    if equipment_edit["patchGuard"]!=edit_truth["patchChanges"]:
                        fail("stale_receipt","The native edit commit guard differs from the independently frozen original field scope")
                experiments = request.get("experiments")
                if not isinstance(experiments, dict) or "candidate" not in experiments or not set(experiments) <= {"baseline", "candidate"}:
                    fail("invalid_validation", "Actual trial must bind its candidate and optional comparison sequences")
                if any(binding["kind"] == "empirical" for binding in frozen["instruments"].values()) and "baseline" not in experiments:
                    fail("incomplete_validation", "Paired empirical observations require the actual frozen comparison")
                from .d17_released_work import (OUTPUT as D17_OUTPUT, frozen_route as d17_route,
                                                admit as admit_d17, observe as observe_d17)
                d17_released = d17_route(experiments, frozen, task["truth"], budget)
                from .g12_governance import frozen_route as g12_route, admit as admit_g12, observe as observe_g12
                g12 = g12_route(request, frozen, task["truth"], budget)
                from .d18_cutover_join import (OUTPUT as D18_OUTPUT, route as d18_route,
                                               admit as admit_d18, observe as observe_d18)
                d18_cutover = d18_route(experiments, frozen, task["truth"], budget)
                impact_requirements = d18_impact_requirements(task["truth"], frozen, expected, d18_cutover)
                if impact_requirements is not None:
                    d18_allocations[identity] = impact_requirements
                    retained.claim(d18_allocations)
                d18_impact = d18_impact_selection(task["truth"], frozen, experiments, expected)
                from .d18_portable_contact import (D18PortableHost, KEY as D18_PORTABLE_KEY, OUTPUT as D18_PORTABLE_OUTPUT,
                    route as d18_portable_route, admit as admit_d18_portable, observe as observe_d18_portable)
                d18_portable = d18_portable_route(experiments, task["truth"].get(D18_PORTABLE_KEY), d18_impact)
                from .g11_created_trials import OUTPUT as G11_OUTPUT, frozen_route as g11_route, observe_created as observe_g11
                g11_created = g11_route(request, frozen, truth=task["truth"])
                from .d26_domain_omission import freeze as freeze_domains
                d26_domain = freeze_domains(frozen, task["truth"], request, d11_sound, d12_voice, d13_writing, g11_created)
                d23_theme_scope = bool(g11_created and g11_created.get("d16Continuation"))
                d23_scope = d23_requirements(task["truth"], frozen, expected, g11_created)
                if d23_scope is not None:
                    d23_allocations[identity] = (d23_scope, d23_reopen(d23_scope,
                        self.d23_baseline_hosts.get(identity), expected, budget, grants))
                    retained.claim(d23_allocations)
                from .g11_clean_writing import OUTPUT as G11_WRITING_OUTPUT, observe_retained as observe_clean_writing
                from .g11_clean_voice import OUTPUT as G11_VOICE_OUTPUT, observe_retained as observe_clean_voice
                from .g11_clean_sound import OUTPUT as G11_SOUND_OUTPUT, observe_retained as observe_clean_sound
                from .g11_clean_animation import OUTPUT as G11_ANIMATION_OUTPUT, observe_retained as observe_clean_animation
                from .g11_clean_geometry import OUTPUT as G11_GEOMETRY_OUTPUT, observe_retained as observe_clean_geometry
                from .g11_clean_visual import OUTPUT as G11_VISUAL_OUTPUT, observe_retained as observe_clean_visual
                from .g11_clean_taxonomy import OUTPUT as G11_TAXONOMY_OUTPUT, observe_retained as observe_clean_taxonomy
                from .g11_clean_motion import OUTPUT as G11_MOTION_OUTPUT, observe_retained as observe_clean_motion
                from .g11_clean_character import OUTPUT as G11_CHARACTER_OUTPUT, observe_retained as observe_clean_character
                from .g11_clean_methodology import OUTPUT as G11_METHODOLOGY_OUTPUT, observe_retained as observe_clean_methodology
                from .g11_clean_theme import OUTPUT as G11_THEME_OUTPUT, observe_retained as observe_clean_theme
                from .g11_clean_style import OUTPUT as G11_STYLE_OUTPUT, observe_retained as observe_clean_style
                from .g11_clean_artist import OUTPUT as G11_ARTIST_OUTPUT, observe_retained as observe_clean_artist
                from .g11_clean_identification import OUTPUT as G11_IDENTIFICATION_OUTPUT, observe_retained as observe_clean_identification
                from .g11_clean_creator import OUTPUT as G11_SUCCESSOR_OUTPUT, observe_retained as observe_clean_successor
                process_trials = request.get("processTrials", {})
                if not isinstance(process_trials, dict) or not set(process_trials) <= set(experiments):
                    fail("invalid_validation", "Process observations must select exact frozen experiment sides")
                process_trials = {side: process_policy(policy) for side, policy in process_trials.items()}
                d21_sample = task["truth"].get("D21OfflineSample")
                from .d21_portable_trials import OFFLINE_SCOPE as D21_SCOPE, OUTPUT as D21_OUTPUT, observe_d21_pixel
                d21_experiment = experiments["candidate"]
                if d21_experiment.get("executionScope") == D21_SCOPE or d21_sample is not None:
                    if (d21_experiment.get("executionScope") != D21_SCOPE or "D21" not in frozen["fixtures"]
                            or set(experiments) != {"candidate"} or set(process_trials) != {"candidate"}
                            or process_trials["candidate"]["requireCpuDispatch"] is not True):
                        fail("incomplete_validation", "D21 production must run in its exact isolated reference CPU process")
                    portable_pins = d21_experiment.get("d21PortablePins")
                    if not isinstance(portable_pins, dict) or portable_pins != task["truth"].get("D21PackagePins"):
                        fail("invalid_validation", "D21 execution and independent evaluation pin different portable closures")
                    if ("character" in portable_pins) != (d21_sample is not None):
                        fail("invalid_validation", "D21 clipped compositing and unclipped production require separate actual trials")
                required = set(frozen["observables"])
                d21 = frozen.get("workedObservations", {}).get("D21", {})
                offline_observables = ({"offline_cpu"} & required) | {name for key, name in d21.items() if key in {"network_confinement", "cpu_only"}}
                process_observables = offline_observables | ({"memory_cpu_wall"} & required)
                offline = bool(offline_observables)
                if process_observables:
                    if "candidate" not in process_trials or offline and not process_trials["candidate"]["requireCpuDispatch"]:
                        fail("incomplete_validation", "Offline/CPU and process resource gates require actual frozen independent process trials")
                if process_trials and self.process_host is None:
                    fail("unavailable_process_isolation", "The actual protected process observer was not allocated")
                full_digest = observed_fingerprint(task, budget)
                row = state["tasks"].get(identity)
                if row is None:
                    row = {"task": identity, "taskDigest": full_digest, "evidence": task["evidence"], "independent_group": task["independent_group"],
                        "gate": frozen["gate"], "profile": task["profile"], "stratum": task["stratum"], "observations": {},
                        "actualOutputs": {}, "executionEvidence": {}, "complete": False, "finalFailure": False}
                    state["tasks"][identity] = row
                    retained.claim(state)
                    save_evaluation_record(self.journal, state, budget)
                if row.get("taskDigest") != full_digest:
                    fail("stale_receipt", "A resumed task cannot change truth, instructions or exact source bindings")
                completed = validate_recovered_trial(row, frozen, experiments)
                if row["finalFailure"]:
                    continue
                try:
                    with ExitStack() as lifetime:
                        outputs = {}
                        for side in ("baseline", "candidate"):
                            if side not in experiments:
                                continue
                            experiment = experiments[side]
                            from .wp04_depth_observation import (protected_depth_roster, retain_protected_depth,
                                                                  reopen_protected_depth)
                            depth_roster = protected_depth_roster(wp04_scenario,task["truth"],wp04_occluded_character,
                                wp04_character_bank,wp04_mixed_scene) if side == "candidate" else {}
                            needs_admitted_host = request.get("wp04Qualification") is not None or (
                                side == "candidate" and any(binding is not None and binding is not False for binding in (
                                    wp04_scenario, wp04_g02_geometry, wp04_occluded_character, wp04_short_layer, wp04_g02_retained,
                                    wp04_g13_learned, d26_domain, wp04_g06_mechanics, wp04_character_bank, wp04_finite_hinge,
                                    wp04_finite_concurrent, wp04_finite_rig, wp04_nested_orientation, wp04_mixed_scene,
                                    wp04_stereo_semantic, wp04_k01_reuse, wp04_equipment, d13_writing, d06_drawing, d07_fusion, d16_theme, d27_theme,
                                    d17_released, d18_cutover, d18_portable, d23_theme_scope, g12,
                                )))
                            needs_admitted_host |= side == "candidate" and (d04_artist is not None or d25_fusion is not None)
                            if needs_admitted_host and side in process_trials:
                                fail("incompatible_host", "Scoped trials require the actual host's distinct file admission, not an unbound process trial")
                            evidence = row["executionEvidence"].get(side)
                            if evidence is not None:
                                # Never rerun a completed creative or mutating
                                # side merely to reconstruct its observations.
                                # Its original source/task IDs, receipts and
                                # conventional bytes remain exact.
                                result = self.trial_store.restore(evidence, experiment, budget, retained)
                            elif side in process_trials:
                                submission = None
                                if experiment.get("recovery") is not None or experiment.get("publicationRecovery") is not None:
                                    submission = recovery_submission(experiment, self.plan.identity, identity, side)
                                crash_options={"d22_crash":d22_crash} if side=="candidate" and d22_crash is not None else {}
                                evidence = self.process_host.run(identity, side, experiment, process_trials[side],
                                    store=self.trial_store, budget=budget, grants=frozenset(grants), submission=submission,
                                    independent_instruments=frozen["instruments"] if shared_enrollment else None,
                                    **crash_options)
                                row["executionEvidence"][side] = evidence
                                retained.claim(state)
                                save_evaluation_record(self.journal, state, budget)
                                result = self.trial_store.restore(evidence, experiment, budget, retained)
                            else:
                                with ExitStack() as actual_execution:
                                    transport = None
                                    if side == "candidate" and d18_portable is not None:
                                        donor = self.d18_portable_hosts.get(identity)
                                        if not isinstance(donor, D18PortableHost):
                                            fail("incompatible_host", "D18 portable contact requires the exact separately authorized materialization host")
                                        transport, transport_evidence = donor.prepare(d18_portable, budget, frozenset(grants),
                                            store=self.trial_store, prior=row.get("d18TransportEvidence"))
                                        row["d18TransportEvidence"] = transport_evidence
                                        retained.claim(state)
                                        save_evaluation_record(self.journal, state, budget)
                                    session = self.session_factory(identity, side, budget, frozenset(grants))
                                    if not isinstance(session, NativeExperimentSession) or session.budget is not budget:
                                        if hasattr(session, "close"):
                                            session.close()
                                        fail("incompatible_host", "Full-product trial requires the actual native host under its aggregate resource grant")
                                    actual_execution.enter_context(session)
                                    if transport is not None:
                                        admit_d18_portable(session, d18_portable, d18_impact, donor, transport, budget)
                                    if side == "candidate" and d22_transaction is not None:
                                        admit_d22_transaction_host(session,d22_transaction)
                                    if side == "candidate" and g12 is not None:
                                        admit_g12(session,g12)
                                    if side == "candidate" and d17_released is not None:
                                        admit_d17(session, d17_released)
                                    if side == "candidate" and d18_cutover is not None:
                                        admit_d18(session, d18_cutover)
                                    if side == "candidate" and d12_voice is not None:
                                        validate_d12_session(session, d12_voice)
                                    if side == "candidate" and d11_sound is not None:
                                        validate_d11_session(session, d11_sound)
                                    if side == "candidate" and d04_artist is not None:
                                        validate_d04_session(session, d04_artist)
                                    if side == "candidate" and d16_theme is not None:
                                        validate_d16_session(session, d16_theme)
                                    if side == "candidate" and d27_theme is not None:
                                        validate_d27_session(session, d27_theme)
                                    if side == "candidate" and d06_drawing is not None:
                                        validate_d06_session(session, d06_drawing)
                                    if side == "candidate" and d02_drawing is not None:
                                        validate_d02_session(session, d02_drawing)
                                    if side == "candidate" and d13_writing is not None and session.primary != d13_writing["producer"]:
                                        fail("incompatible_host", "D13 must invoke the exact frozen primary Writer")
                                    if shared_enrollment:
                                        verify_trial_runtime_independence(frozen["instruments"],session.files)
                                    if request.get("wp04Qualification") is not None:
                                        from .wp04_instrument_enrollment import verify_wp04_runtime_independence
                                        verify_wp04_runtime_independence(frozen,session.files)
                                    if side=="candidate" and wp04_occluded_character is not None:
                                        from .wp04_g06_occluded_character_qualification import validate_host as validate_occluded_host
                                        validate_occluded_host(session,wp04_occluded_character)
                                    if side=="candidate" and wp04_g13_learned is not None:
                                        from .wp04_g13_learned_qualification import validate_g13_learned_host
                                        validate_g13_learned_host(session,wp04_g13_learned)
                                    if side=="candidate" and wp04_short_layer is not None:
                                        from .wp04_short_layer_qualification import validate_host as validate_short_layer_host
                                        validate_short_layer_host(session,wp04_short_layer)
                                    if side=="candidate" and wp04_finite_hinge is not None:
                                        from .wp04_finite_hinge_qualification import validate_hinge_host
                                        validate_hinge_host(session,wp04_finite_hinge)
                                    if side=="candidate" and wp04_finite_concurrent is not None:
                                        from .wp04_finite_concurrent_qualification import validate_host as validate_concurrent_host
                                        validate_concurrent_host(session,wp04_finite_concurrent)
                                    if side=="candidate" and wp04_finite_rig is not None:
                                        from .wp04_finite_rig_qualification import validate_host as validate_rig_host
                                        validate_rig_host(session,wp04_finite_rig)
                                    if side=="candidate" and wp04_nested_orientation is not None:
                                        from .wp04_nested_orientation_qualification import validate_host as validate_nested_host
                                        validate_nested_host(session,wp04_nested_orientation)
                                    if side=="candidate" and wp04_mixed_scene is not None:
                                        from .wp04_mixed_scene_qualification import validate_host as validate_mixed_host
                                        validate_mixed_host(session,wp04_mixed_scene)
                                    if side=="candidate" and wp04_character_bank is not None:
                                        from .wp04_character_chart_bank_qualification import validate_host as validate_character_bank_host
                                        validate_character_bank_host(session,wp04_character_bank)
                                    if side=="candidate" and wp04_stereo_semantic is not None:
                                        if session.primary!="producer" or set(session.files)!={"producer","original"}:
                                            fail("invalid_observation","Stereo role matches require independently reopened actual geometry and held-out originals")
                                        owner_file,heldout_file=session.files["producer"],session.files["original"]
                                        if (owner_file.path.resolve()==heldout_file.path.resolve() or heldout_file.allowed_effects or
                                                heldout_file.operation_capabilities or any(isinstance(d,dict) and
                                                    (d.get("revision")==heldout_file.revision or isinstance(d.get("path"),str) and
                                                     Path(d["path"]).resolve()==heldout_file.path.resolve())
                                                    for d in session.options["producer"].get("dependencies",()))):
                                            fail("invalid_observation","Ordinary stereo production cannot use the separately withheld semantic originals")
                                    fresh_theme = d23_admit_theme(session, g11_created, budget) if side == "candidate" and d23_theme_scope else None
                                    dependency_witness = (d18_impact["step"] if side == "candidate" and d18_impact is not None
                                                          and d18_impact["kind"] == "g06Task" else None)
                                    if depth_roster:
                                        depth_deadline = monotonic() + session.grant.wall_seconds
                                    if experiment.get("recovery") is None and experiment.get("publicationRecovery") is None:
                                        observed = actual_execution.enter_context(session.run(experiment, d18_impact_step=dependency_witness,
                                            probe_trainability=bool(side == "candidate" and d26_domain and "creator" in d26_domain)))
                                    else:
                                        submission = recovery_submission(experiment, self.plan.identity, identity, side)
                                        observed = actual_execution.enter_context(session.run(experiment, retained_store=self.trial_store,
                                            submission_binding=submission, d18_impact_step=dependency_witness))
                                    if side == "candidate":
                                        if g11_created is not None:
                                            # The primary runs E09; the actual published bytes
                                            # establish the independently allocated derivative.
                                            observe_g11(observed, g11_created, frozen, budget)
                                        elif observed.profile != frozen["profile"]:
                                            fail("incompatible_validation", "Actual candidate file is not the allocated derivative")
                                    if needs_admitted_host:
                                        if side == "candidate" and wp04_finite_hinge is not None:
                                            validate_hinge_host(session, wp04_finite_hinge)
                                        admission = {
                                            "schema": "asterion.wp04-host-admission/1",
                                            "taskDigest": full_digest, "side": side, "primary": session.primary,
                                        }
                                        admission_owner = actual_execution.enter_context(MemoryOwner(budget))
                                        admission_owner.claim(admission)
                                        observed.native_state["wp04HostAdmission"] = admission
                                    if side == "candidate" and d26_domain and "creator" not in d26_domain:
                                        from .d26_domain_omission import capture as capture_domain
                                        domain_witness = capture_domain(session, observed, d26_domain)
                                        domain_owner = actual_execution.enter_context(MemoryOwner(budget))
                                        domain_owner.claim(domain_witness)
                                        observed.native_state["d26DomainOmissions"] = domain_witness
                                    if fresh_theme is not None:
                                        theme_owner = actual_execution.enter_context(MemoryOwner(budget))
                                        theme_owner.claim(fresh_theme)
                                        observed.native_state["d23FreshThemeHost"] = fresh_theme
                                    if transport is not None:
                                        transport_owner = actual_execution.enter_context(MemoryOwner(budget))
                                        transport_owner.claim(transport)
                                        observed.native_state["d18PortableTransport"] = transport
                                    if depth_roster:
                                        originals = retain_protected_depth(session,observed,experiment,depth_roster,
                                            depth_deadline,self.trial_store,budget)
                                        actual_execution.enter_context(MemoryOwner(budget)).claim(originals)
                                        observed.native_state["wp04DepthOriginals"] = originals
                                    evidence = self.trial_store.capture(observed, experiment, budget)
                                    row["executionEvidence"][side] = evidence
                                    retained.claim(state)
                                    # All actual bytes are fsynced before
                                    # the side is admitted into the journal.
                                    save_evaluation_record(self.journal, state, budget)
                                result = self.trial_store.restore(evidence, experiment, budget, retained)
                            result = reopen_protected_depth(result,experiment,depth_roster,self.trial_store,budget,retained)
                            if side=="candidate" and (
                                    (d22_crash is None)!=(D22_CRASH_OUTPUT not in result.native_state)):
                                fail("invalid_observation","D22 crash observation must come only from the actual frozen protected process route")
                            if shared_enrollment:
                                actual_files=result.native_state.get("files")
                                if not isinstance(actual_files,dict) or not actual_files:
                                    fail("invalid_observation", "Actual retained trial omitted its bound native source files")
                                verify_trial_runtime_independence(frozen["instruments"],actual_files)
                            primary = None
                            if needs_admitted_host:
                                admission = result.native_state.get("wp04HostAdmission")
                                if (not isinstance(admission, dict)
                                        or set(admission) != {"schema", "taskDigest", "side", "primary"}
                                        or admission["schema"] != "asterion.wp04-host-admission/1"
                                        or admission["taskDigest"] != full_digest or admission["side"] != side
                                        or not isinstance(admission["primary"], str)
                                        or admission["primary"] not in result.native_state.get("files", {})):
                                    fail("invalid_observation", "Retained product lacks its exact independent WP04 host admission")
                                primary = admission["primary"]
                            if side == "candidate" and g12 is not None:
                                observe_g12(result,g12,primary,budget)
                            created_witness = None
                            effective_profile = result.profile
                            if side == "candidate":
                                if g11_created is not None:
                                    created_witness = observe_g11(result, g11_created, frozen, budget)
                                    effective_profile = created_witness["profile"]
                                elif result.profile != frozen["profile"]:
                                    fail("incompatible_validation", "Actual candidate file is not the allocated derivative")
                            if side in process_trials:
                                actual_process = result.native_state.get("processObservation")
                                if (not isinstance(actual_process, dict) or actual_process.get("schema") != "asterion.independent-process-observation/1"
                                        or actual_process.get("policy") != process_trials[side] or actual_process.get("experiment") != digest(experiment)):
                                    fail("unavailable_observation", "Actual retained process observation is missing or differs from frozen policy")
                            if side == "candidate" and g11_created is not None and g11_created.get("d16Continuation") is not None:
                                study = result.native_state["steps"].get(g11_created["clean"], {}).get("result", {}).get("d16Continuation")
                                if isinstance(study, dict) and study.get("unavailable"):
                                    fail("invalid_d16_same_original", "D16 original was captured, but its same-original study is unavailable",
                                         reason=study.get("detail"))
                            reader_requests = request.get("outputObservations", {}).get(side, {})
                            projector=None
                            if side=="candidate" and wp04_scenario is not None:
                                if wp04_scenario["fixture"]=="D24":
                                    projector=d24_frame_projection(reader_requests,task["truth"],budget)
                                elif wp04_scenario["fixture"]=="D10":
                                    from .wp04_d10_frame_projection import d10_frame_projection
                                    projector=d10_frame_projection(reader_requests,task["truth"],budget)
                            if side=="candidate" and wp04_g02_geometry is not None:
                                from .wp04_g02_geometry_observation import g02_frame_projection
                                projector=g02_frame_projection(wp04_g02_geometry,budget)
                            if side=="candidate" and wp04_g13_learned is not None:
                                from .wp04_g13_learned_observation import g13_frame_projection
                                projector=g13_frame_projection(wp04_g13_learned,budget)
                            if side=="candidate" and wp04_g06_mechanics is not None:
                                from .wp04_g06_mechanics_qualification import wp04_g06_projection
                                projector=wp04_g06_projection(wp04_g06_mechanics,budget)
                            if side=="candidate" and wp04_k01_reuse is not None:
                                from .wp04_k01_measured_reuse import measured_reuse_frame_projection
                                projector=measured_reuse_frame_projection(wp04_k01_reuse,budget)
                            if side=="candidate" and wp04_finite_concurrent is not None:
                                from .wp04_finite_concurrent_qualification import frame_projection as concurrent_projection
                                projector=concurrent_projection(wp04_finite_concurrent,budget)
                            if side=="candidate" and wp04_finite_rig is not None:
                                from .wp04_finite_rig_qualification import frame_projection as finite_rig_projection
                                projector=finite_rig_projection(wp04_finite_rig,budget,result.native_state)
                            if side=="candidate" and wp04_nested_orientation is not None:
                                from .wp04_nested_orientation_qualification import frame_projection as nested_projection
                                projector=nested_projection(wp04_nested_orientation,budget,result.native_state)
                            if side=="candidate" and wp04_short_layer is not None:
                                from .wp04_short_layer_qualification import frame_projection as short_layer_projection
                                projector=short_layer_projection(wp04_short_layer,budget)
                            decoded = lifetime.enter_context(observe_outputs(result, reader_requests, budget,
                                authorities=self.output_authorities, scratch_root=self.scratch_root, frame_projection=projector,
                                d26_created=d26_domain if side=="candidate" and d26_domain and "creator" in d26_domain else None))
                            if side == "candidate" and d21_experiment.get("executionScope") == D21_SCOPE:
                                actual_scope = result.native_state.get("executionScope")
                                if actual_scope != {"schema": D21_SCOPE, "portablePins": portable_pins}:
                                    fail("invalid_observation", "D21 result omitted its actual independent portable admission")
                                if d21_sample is not None:
                                    key = "d21-independent-pixel"
                                    if key in decoded.records:
                                        fail("invalid_observation", "Candidate bytes cannot impersonate the D21 pixel observer")
                                    witness = observe_d21_pixel(decoded.records.get(D21_OUTPUT), d21_sample,
                                                                source_pin=portable_pins["visual"], budget=budget)
                                    owner = lifetime.enter_context(MemoryOwner(budget))
                                    owner.claim(witness)
                                    decoded.records[key] = witness
                            if side == "candidate" and d07_fusion is not None:
                                if D07_OUTPUT in decoded.records or primary != "laboratory":
                                    fail("invalid_observation", "An alternate source or artifact cannot impersonate the D07 independent instrument")
                                witness = observe_d07(result, decoded.records, d07_fusion, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D07_OUTPUT] = witness
                            if side == "candidate" and d25_fusion is not None:
                                if D25_OUTPUT in decoded.records or primary != "laboratory":
                                    fail("invalid_observation", "D25 needs its actual K02 laboratory and separate frozen observer")
                                witness = observe_d25(result, decoded.records, d25_fusion, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D25_OUTPUT] = witness
                            if side == "candidate" and d17_released is not None:
                                if D17_OUTPUT in decoded.records or primary != d17_released["role"]:
                                    fail("invalid_observation", "An artifact or alternate file cannot substitute the released D17 invocation")
                                witness = observe_d17(result, d17_released, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D17_OUTPUT] = witness
                            if side == "candidate" and d18_portable is not None:
                                if D18_PORTABLE_OUTPUT in decoded.records or primary != d18_impact["producer"]:
                                    fail("invalid_observation", "An artifact or alternate file cannot substitute the actual D18 portable producer")
                                witness = observe_d18_portable(result, d18_portable, d18_impact, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D18_PORTABLE_OUTPUT] = witness
                            if side == "candidate" and d18_impact is not None:
                                if D18_IMPACT_OUTPUT in decoded.records:
                                    fail("invalid_observation", "An artifact cannot impersonate the D18 retained existing-gate witness")
                                impact = d18_impact_observe(result, decoded.records, d18_impact, budget)
                                d18_observations[identity] = impact
                                retained.claim(d18_observations)
                                decoded.records[D18_IMPACT_OUTPUT] = impact
                            if side == "candidate" and d18_cutover is not None:
                                if D18_OUTPUT in decoded.records or primary != d18_cutover["role"]:
                                    fail("invalid_observation", "An artifact or alternate file cannot substitute the signed D18 cutover")
                                witness = observe_d18(result, d18_cutover, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D18_OUTPUT] = witness
                            if side == "candidate" and d26_cache is not None:
                                from .d26_visual_omission import CACHE_OUTPUT, observe_cache
                                if CACHE_OUTPUT in decoded.records:
                                    fail("invalid_observation", "Candidate bytes cannot replace the independent phone cache receipt")
                                witness = observe_cache(result, d26_cache, self.d26_cache_hosts.get(identity), budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[CACHE_OUTPUT] = witness
                            if side=="candidate" and d20_graph is not None:
                                if D20_OUTPUT in decoded.records:
                                    fail("invalid_observation","Candidate bytes cannot impersonate the D20 graph observer")
                                witness=observe_d20_graph(result,decoded.records,d20_graph,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D20_OUTPUT]=witness
                            if side=="candidate" and d20_dispatch is not None:
                                if D20_DISPATCH_OUTPUT in decoded.records:
                                    fail("invalid_observation","Candidate bytes cannot impersonate the D20 dispatch-cache observer")
                                dispatch_witness=observe_d20_dispatch(result,d20_dispatch,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(dispatch_witness)
                                decoded.records[D20_DISPATCH_OUTPUT]=dispatch_witness
                            if side=="candidate" and d20_renderer is not None:
                                if D20_CPU_RENDERER_OUTPUT in decoded.records:
                                    fail("invalid_observation","Candidate bytes cannot impersonate the D20 ordinary renderer observer")
                                renderer_witness=observe_d20_renderer(result,d20_renderer,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(renderer_witness)
                                decoded.records[D20_CPU_RENDERER_OUTPUT]=renderer_witness
                            if side == "candidate" and d12_voice is not None:
                                if D12_OUTPUT in decoded.records:
                                    fail("invalid_observation", "An artifact cannot impersonate the D12 independent voice observation")
                                witness = observe_d12(result, decoded.records, d12_voice, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D12_OUTPUT] = witness
                            if side == "candidate" and d13_writing is not None:
                                if D13_OUTPUT in decoded.records or primary != d13_writing["producer"]:
                                    fail("invalid_observation", "An artifact or alternate Writer cannot substitute the D13 independent observation")
                                witness = observe_d13(result, d13_writing, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D13_OUTPUT] = witness
                            if side == "candidate" and d11_sound is not None:
                                if D11_OUTPUT in decoded.records:
                                    fail("invalid_observation", "An artifact cannot impersonate the D11 independent Sound observation")
                                witness = observe_d11(result, decoded.records, d11_sound, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D11_OUTPUT] = witness
                            if side == "candidate" and d04_artist is not None:
                                if D04_OUTPUT in decoded.records or primary != "artist":
                                    fail("invalid_observation", "D04 requires the admitted original Artist and independent observer")
                                witness = observe_d04(result, decoded.records, d04_artist, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D04_OUTPUT] = witness
                            if side == "candidate" and d02_drawing is not None:
                                if D02_OUTPUT in decoded.records:
                                    fail("invalid_observation", "An artifact cannot impersonate the D02 independent drawing observation")
                                witness = observe_d02(result, decoded.records, d02_drawing, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D02_OUTPUT] = witness
                            if side == "candidate" and d06_drawing is not None:
                                if D06_OUTPUT in decoded.records or primary != d06_drawing["route"]["roles"]["artwork"]:
                                    fail("invalid_observation", "D06 needs its actual independently admitted E01 primary and observer")
                                witness = observe_d06(result, decoded.records, d06_drawing, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D06_OUTPUT] = witness
                            if side == "candidate" and d16_theme is not None:
                                if D16_OUTPUT in decoded.records or primary != d16_theme["route"]["roles"]["theme"]:
                                    fail("invalid_observation", "D16 needs its actual independently admitted K03 primary and study observer")
                                witness = observe_d16(result, decoded.records, d16_theme, budget)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(witness)
                                decoded.records[D16_OUTPUT] = witness
                            if side == "candidate" and wp04_scenario is not None:
                                if primary != wp04_scenario["primary"]:
                                    fail("incompatible_host", "Actual worked native primary differs from the frozen scenario")
                                observer_key = "wp04-worked-observation"
                                if observer_key in decoded.records:
                                    fail("invalid_observation", "An actual artifact cannot impersonate the independent worked observer")
                                measured = observe_worked_scenario(wp04_scenario["fixture"], result.native_state, decoded.records, budget,
                                    truth=task["truth"],sources=result.sources)
                                if d19_protected is not None:
                                    from .d19_protected_gate_join import observe_join
                                    measured["protectedCutover"]=observe_join(self.d19_cutovers[identity],d19_protected,measured,budget,grants)
                                observer_owner = lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(measured)
                                decoded.records[observer_key] = measured
                            if side=="candidate" and wp04_g02_geometry is not None:
                                from .wp04_g02_geometry_observation import observe_g02_geometry_cohort
                                from .wp04_g02_geometry_qualification import OUTPUT as geometry_output
                                if geometry_output in decoded.records or primary!="character":
                                    fail("invalid_observation","Actual G02 raw media cannot substitute the signed native geometry witness")
                                body=observe_g02_geometry_cohort(result.native_state,decoded.records,wp04_g02_geometry,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(body)
                                decoded.records[geometry_output]=body
                            if side=="candidate" and wp04_occluded_character is not None:
                                from .wp04_g06_occluded_character_qualification import OUTPUT as occluded_output,observe as observe_occluded
                                if occluded_output in decoded.records:
                                    fail("invalid_observation","Candidate bytes cannot replace the independent hidden-geometry check")
                                witness=observe_occluded(result,wp04_occluded_character,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[occluded_output]=witness
                            if side=="candidate" and wp04_short_layer is not None:
                                from .wp04_short_layer_qualification import OUTPUT as short_layer_output,observe as observe_short_layer
                                if short_layer_output in decoded.records:
                                    fail("invalid_observation","Candidate bytes cannot replace the independent original rest-material check")
                                witness=observe_short_layer(result.native_state,decoded.records,wp04_short_layer,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[short_layer_output]=witness
                            if side=="candidate" and wp04_g02_retained is not None:
                                from .wp04_g02_retained_character import OUTPUT as retained_k01_output,observe_retained_character
                                if retained_k01_output in decoded.records or primary!="character":
                                    fail("invalid_observation","Actual native Character and independent recipient media are required")
                                summary=observe_retained_character(result.native_state,decoded.records,wp04_g02_retained,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(summary)
                                decoded.records[retained_k01_output]=summary
                            if side=="candidate" and wp04_g13_learned is not None:
                                from .wp04_g13_learned_qualification import OUTPUT as learned_output
                                from .wp04_g13_learned_observation import observe_learned_production
                                if learned_output in decoded.records or primary!="producer":
                                    fail("invalid_observation","Actual conventional output cannot replace the independent learned observer")
                                measured=observe_learned_production(result.native_state,decoded.records,wp04_g13_learned,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(measured)
                                decoded.records[learned_output]=measured
                            if side=="candidate" and wp04_g06_mechanics is not None:
                                from .wp04_g06_mechanics_qualification import OUTPUT as mechanics_output,observe_g06_mechanics
                                if mechanics_output in decoded.records or primary!="producer":
                                    fail("invalid_observation","Actual conventional artifact cannot substitute the independent G06 mechanics observer")
                                measured=observe_g06_mechanics(result.native_state,decoded.records,wp04_g06_mechanics,budget,outcome=result)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(measured)
                                decoded.records[mechanics_output]=measured
                            if side=="candidate" and wp04_character_bank is not None:
                                from .wp04_character_chart_bank_qualification import OUTPUT as chart_output,observe_character_bank
                                if chart_output in decoded.records:
                                    fail("invalid_observation","Actual conventional bytes cannot replace independent Character depth observations")
                                witness=observe_character_bank(result,decoded.records,wp04_character_bank,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[chart_output]=witness
                            if side=="candidate" and wp04_finite_hinge is not None:
                                from .wp04_finite_hinge_qualification import OUTPUT as finite_hinge_output,observe_finite_hinge
                                if finite_hinge_output in decoded.records:
                                    fail("invalid_observation","Actual finite playback bytes cannot impersonate the independent held-out observer")
                                witness=observe_finite_hinge(result.native_state,decoded.records,budget,wp04_finite_hinge)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[finite_hinge_output]=witness
                            if side=="candidate" and wp04_finite_concurrent is not None:
                                from .wp04_finite_concurrent_qualification import OUTPUT as concurrent_output,observe as observe_concurrent
                                if concurrent_output in decoded.records:
                                    fail("invalid_observation","Actual bytes cannot impersonate the independent concurrent Motion observer")
                                witness=observe_concurrent(result.native_state,decoded.records,budget,wp04_finite_concurrent)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[concurrent_output]=witness
                            if side=="candidate" and wp04_finite_rig is not None:
                                from .wp04_finite_rig_qualification import OUTPUT as finite_rig_output,observe as observe_finite_rig
                                if finite_rig_output in decoded.records:
                                    fail("invalid_observation","Actual bytes cannot impersonate the independent signed K01 skin observer")
                                witness=observe_finite_rig(result.native_state,decoded.records,budget,wp04_finite_rig)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[finite_rig_output]=witness
                            if side=="candidate" and wp04_nested_orientation is not None:
                                from .wp04_nested_orientation_qualification import OUTPUT as nested_output,observe as observe_nested
                                if nested_output in decoded.records:
                                    fail("invalid_observation","Actual bytes cannot impersonate the independently observed nested rig")
                                witness=observe_nested(result,decoded.records,budget,wp04_nested_orientation)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[nested_output]=witness
                            if side=="candidate" and wp04_mixed_scene is not None:
                                from .wp04_mixed_scene_qualification import OUTPUT as mixed_output,observe as observe_mixed
                                if mixed_output in decoded.records:
                                    fail("invalid_observation","Actual bytes cannot impersonate the independently observed mixed E03 scene")
                                witness=observe_mixed(result,decoded.records,budget,wp04_mixed_scene)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[mixed_output]=witness
                            if side=="candidate" and wp04_stereo_semantic is not None:
                                from .wp04_stereo_semantic_qualification import OUTPUT as stereo_semantic_output,observe_stereo_semantic
                                if stereo_semantic_output in decoded.records or primary!="producer":
                                    fail("invalid_observation","Stereo role matches require independently reopened actual geometry and held-out originals")
                                summary=observe_stereo_semantic(result.native_state,decoded.records,wp04_stereo_semantic,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(summary)
                                decoded.records[stereo_semantic_output]=summary
                            if side=="candidate" and wp04_k01_reuse is not None:
                                from .wp04_k01_measured_reuse import OUTPUT as measured_reuse_output,observe_k01_measured_reuse
                                if measured_reuse_output in decoded.records or primary!="character":
                                    fail("invalid_observation","Actual conventional bytes cannot substitute the independent measured K01 reuse witness")
                                witness=observe_k01_measured_reuse(result.native_state,decoded.records,wp04_k01_reuse,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[measured_reuse_output]=witness
                            if d14_attribution is not None and (side=="candidate" or "swappedCrops" in d14_attribution["binding"]):
                                from .d14_identification_trials import OUTPUT as D14_OUTPUT,observe_d14
                                if D14_OUTPUT in decoded.records:
                                    fail("invalid_observation","E08 results cannot impersonate the independently measured D14 attribution")
                                witness=observe_d14(result.native_state,decoded.records,d14_attribution,budget,side=side)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D14_OUTPUT]=witness
                            if side == "candidate" and d22_history_geometry is not None:
                                from .d22_history_geometry import OUTPUT,observe_history_geometry
                                if OUTPUT in decoded.records:
                                    fail("invalid_observation","A product artifact cannot stand in for the independent D22 geometry replay")
                                witness=observe_history_geometry(result.native_state,task["truth"],d22_history_geometry,budget)
                                owner=lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[OUTPUT]=witness
                            if side == "candidate" and wp04_equipment:
                                observer_key = "wp04-d29-equipment-observation"
                                if observer_key in decoded.records:
                                    fail("invalid_observation", "An actual artifact cannot impersonate the D29 equipment observer")
                                measured=observe_equipment_views(result.native_state, decoded.records,
                                    task["truth"].get("wp04EquipmentViews"), budget)
                                if request["wp04EquipmentObservation"].get("signedOriginals"):
                                    from .wp04_d29_equipment_qualification import observe_equipment_enrollment
                                    measured=observe_equipment_enrollment(result.native_state,measured,
                                        task["truth"].get("wp04EquipmentEnrollment",{}))
                                if request.get("wp04EquipmentEdit") is not None:
                                    from .wp04_d29_equipment_edit import observe_equipment_edit
                                    measured["actualConversationalEdit"]=observe_equipment_edit(result.native_state,decoded.records,
                                        task["truth"].get("wp04EquipmentEditTruth"),measured,task["truth"]["wp04EquipmentViews"],budget)
                                observer_owner=lifetime.enter_context(MemoryOwner(budget))
                                observer_owner.claim(measured)
                                decoded.records[observer_key]=measured
                            visual = {"edits": observe_visual_edits(result, request.get("visualObservations", {}).get(side, {}), task["truth"], budget),
                                      "images": observe_visual_images(result, request.get("visualImageObservations", {}).get(side, {}), task["truth"], budget),
                                      "sets": observe_visual_sets(result, request.get("visualSetObservations", {}).get(side, {}), task["truth"], budget),
                                      "radiometry": observe_radiometry(result, request.get("radiometricObservations", {}).get(side, {}), task["truth"], budget)}
                            retained.claim(visual)
                            if side == "candidate" and d27_theme is not None:
                                if primary != "theme":
                                    fail("invalid_observation", "D27 requires its actual signed K03 publication owner")
                                observe_d27(result, d27_theme, budget)
                            if created_witness is not None:
                                if G11_OUTPUT in decoded.records:
                                    fail("invalid_observation", "An actual artifact cannot impersonate the independent G11 physical witness")
                                evidence_owner = lifetime.enter_context(MemoryOwner(budget))
                                evidence_owner.claim(created_witness)
                                decoded.records[G11_OUTPUT] = created_witness
                                if "clean" in g11_created:
                                    if "character" in g11_created:
                                        output_key,observe_clean=G11_CHARACTER_OUTPUT,observe_clean_character
                                    elif "methodology" in g11_created:
                                        output_key,observe_clean=G11_METHODOLOGY_OUTPUT,observe_clean_methodology
                                    elif "theme" in g11_created:
                                        output_key,observe_clean=G11_THEME_OUTPUT,observe_clean_theme
                                    elif "style" in g11_created:
                                        output_key,observe_clean=G11_STYLE_OUTPUT,observe_clean_style
                                    elif "artist" in g11_created:
                                        output_key,observe_clean=G11_ARTIST_OUTPUT,observe_clean_artist
                                    elif "identification" in g11_created:
                                        output_key,observe_clean=G11_IDENTIFICATION_OUTPUT,observe_clean_identification
                                    elif "successor" in g11_created:
                                        output_key,observe_clean=G11_SUCCESSOR_OUTPUT,observe_clean_successor
                                    elif "motion" in g11_created:
                                        output_key,observe_clean=G11_MOTION_OUTPUT,observe_clean_motion
                                    elif "taxonomy" in g11_created:
                                        output_key,observe_clean=G11_TAXONOMY_OUTPUT,observe_clean_taxonomy
                                    elif "visual" in g11_created:
                                        output_key,observe_clean=G11_VISUAL_OUTPUT,observe_clean_visual
                                    elif "geometry" in g11_created:
                                        output_key,observe_clean=G11_GEOMETRY_OUTPUT,observe_clean_geometry
                                    elif "animation" in g11_created:
                                        output_key,observe_clean=G11_ANIMATION_OUTPUT,observe_clean_animation
                                    elif "sound" in g11_created:
                                        output_key,observe_clean=G11_SOUND_OUTPUT,observe_clean_sound
                                    elif "voice" in g11_created:
                                        output_key,observe_clean=G11_VOICE_OUTPUT,observe_clean_voice
                                    else:
                                        output_key,observe_clean=G11_WRITING_OUTPUT,observe_clean_writing
                                    if output_key in decoded.records:
                                        fail("invalid_observation", "An artifact cannot impersonate independently observed clean use")
                                    clean_witness=observe_clean(result,g11_created,budget)
                                    evidence_owner.claim([created_witness,clean_witness])
                                    decoded.records[output_key]=clean_witness
                                    if g11_created.get("d16OriginalPublication"):
                                        from .d16_original_publication import OUTPUT as D16_PUBLICATION_OUTPUT, observe_original_publication
                                        if D16_PUBLICATION_OUTPUT in decoded.records:
                                            fail("invalid_observation", "An artifact cannot impersonate the D16 fresh original publication witness")
                                        publication = observe_original_publication(result, g11_created, created_witness, clean_witness, budget)
                                        evidence_owner.claim(publication)
                                        decoded.records[D16_PUBLICATION_OUTPUT] = publication
                                        if g11_created.get("d16Continuation") is not None:
                                            from .d16_created_continuation import observe_continuation
                                            if D16_OUTPUT in decoded.records:
                                                fail("invalid_observation", "An artifact cannot impersonate the D16 same-original study")
                                            linked = observe_continuation(result,decoded.records,publication,clean_witness,
                                                                          g11_created["d16Continuation"],budget)
                                            evidence_owner.claim(linked)
                                            decoded.records[D16_OUTPUT] = linked
                            if side == "candidate" and d26_domain is not None:
                                from .d26_domain_omission import OUTPUT as DOMAIN_OUTPUT, observe as observe_domain
                                if DOMAIN_OUTPUT in decoded.records or primary != d26_domain["role"]:
                                    fail("invalid_observation", "Actual D26 observations cannot be replaced by candidate data")
                                witness = observe_domain(result, decoded.records, d26_domain,
                                                         self.d26_cache_hosts.get(identity), budget)
                                domain_owner = lifetime.enter_context(MemoryOwner(budget))
                                domain_owner.claim(witness)
                                decoded.records[DOMAIN_OUTPUT] = witness
                            if side == "candidate" and d14_attribution is not None and "swappedCrops" in d14_attribution["binding"]:
                                from .d14_swapped_crops import OUTPUT as D14_SWAP_OUTPUT, observe_swap
                                if D14_SWAP_OUTPUT in decoded.records or "baseline" not in outputs:
                                    fail("invalid_observation", "D14 swap must compare two actual independent native executions")
                                candidate = ObservedProduct(effective_profile, result.native_state, result.outputs, result.receipts, decoded.records, visual)
                                witness = observe_swap(outputs["baseline"], candidate, d14_attribution, budget)
                                owner = lifetime.enter_context(MemoryOwner(budget))
                                owner.claim(witness)
                                decoded.records[D14_SWAP_OUTPUT] = witness
                            bind_reopened_product(row, side, result, decoded, visual, budget, completed=completed)
                            outputs[side] = ObservedProduct(effective_profile, result.native_state, result.outputs, result.receipts, decoded.records, visual)
                            if not completed:
                                retained.claim(state)
                                save_evaluation_record(self.journal, state, budget)
                        if set(frozen.get("fixtures", ())) & {"D15", "D16", "D23"}:
                            d23_facts = d23_observe(frozen, outputs["candidate"], budget)
                            if d23_facts:
                                d23_observations[identity] = d23_facts
                                retained.claim(d23_observations)
                        measurement_task,measured_product=task,outputs["candidate"]
                        if request.get("wp04Qualification") is not None:
                            from .wp04_g02_geometry_qualification import SCHEMA as G02_BODY,g02_geometry_measurement_input
                            from .wp04_g06_occluded_character_qualification import SCHEMA as G06_OCCLUSION,measurement_input as occlusion_measurement_input
                            from .wp04_short_layer_qualification import SCHEMA as G05_SHORT_LAYER,measurement_input as short_layer_measurement_input
                            from .wp04_g02_retained_character import SCHEMA as G02_RETAINED,retained_character_measurement_input
                            from .wp04_g13_learned_qualification import SCHEMA as G13_LEARNED,g13_learned_measurement_input
                            from .wp04_k01_measured_reuse import SCHEMA as K01_REUSE,k01_measured_reuse_measurement_input
                            from .wp04_g06_mechanics_qualification import SCHEMA as G06_MECHANICS,g06_mechanics_measurement_input
                            from .wp04_character_chart_bank_qualification import SCHEMA as G06_BANK,character_bank_measurement_input
                            from .wp04_finite_hinge_qualification import SCHEMA as G06_FINITE,finite_hinge_measurement_input
                            from .wp04_finite_concurrent_qualification import SCHEMA as G06_CONCURRENT,measurement_input as concurrent_measurement_input
                            from .wp04_finite_rig_qualification import SCHEMA as G06_FINITE_RIG,measurement_input as finite_rig_measurement_input
                            from .wp04_nested_orientation_qualification import SCHEMA as G06_NESTED,measurement_input as nested_measurement_input
                            from .wp04_mixed_scene_qualification import SCHEMA as G06_MIXED,measurement_input as mixed_measurement_input
                            from .wp04_stereo_semantic_qualification import SCHEMA as G06_STEREO,stereo_semantic_measurement_input
                            from .wp04_d01_qualification import SCHEMA as D01,d01_measurement_input
                            from .wp04_d05_qualification import SCHEMA as D05,d05_measurement_input
                            from .wp04_d08_qualification import SCHEMA as D08,d08_measurement_input
                            from .wp04_d10_qualification import SCHEMA as D10,d10_measurement_input
                            from .wp04_d19_qualification import SCHEMA as D19,d19_measurement_input
                            from .wp04_d23_qualification import SCHEMA as D23,d23_measurement_input
                            from .wp04_d24_qualification import SCHEMA as D24,d24_measurement_input
                            from .wp04_d29_equipment_qualification import SCHEMA as D29,equipment_measurement_input
                            from .wp04_spatial_qualification import SCHEMAS,spatial_measurement_input
                            qualification=request["wp04Qualification"]
                            if qualification not in {G02_BODY,G06_OCCLUSION,G05_SHORT_LAYER,G02_RETAINED,G13_LEARNED,G06_MECHANICS,G06_STEREO,G06_FINITE,G06_CONCURRENT,G06_FINITE_RIG,G06_NESTED,G06_MIXED,G06_BANK,K01_REUSE,D01,D05,D08,D10,D19,D23,D24,D29,*SCHEMAS.values()} or "baseline" in outputs:
                                fail("invalid_validation","Unknown qualification or unexpected paired comparison")
                            project={G02_BODY:g02_geometry_measurement_input,G06_OCCLUSION:occlusion_measurement_input,G05_SHORT_LAYER:short_layer_measurement_input,G02_RETAINED:retained_character_measurement_input,G13_LEARNED:g13_learned_measurement_input,G06_MECHANICS:g06_mechanics_measurement_input,G06_STEREO:stereo_semantic_measurement_input,G06_FINITE:finite_hinge_measurement_input,G06_CONCURRENT:concurrent_measurement_input,G06_FINITE_RIG:finite_rig_measurement_input,G06_NESTED:nested_measurement_input,G06_MIXED:mixed_measurement_input,G06_BANK:character_bank_measurement_input,K01_REUSE:k01_measured_reuse_measurement_input,D01:d01_measurement_input,D05:d05_measurement_input,D08:d08_measurement_input,D10:d10_measurement_input,D19:d19_measurement_input,D23:d23_measurement_input,D24:d24_measurement_input,D29:equipment_measurement_input}.get(qualification,spatial_measurement_input)
                            measurement_task,measured_product=project(task,frozen,outputs["candidate"])
                        for observable, binding in frozen["instruments"].items():
                            previous = row["observations"].get(observable)
                            # Re-measure only the pure pinned instrument, against restored
                            # actual outputs. Never trust a journal verdict or re-run a
                            # completed creative, mutating or process experiment.
                            instrument = self.instruments[binding["identity"]]
                            observation = instrument.measure(measurement_task, outputs.get("baseline"), measured_product, budget)
                            require_observation_binding(observation, frozen, binding)
                            if frozen.get("workedObservations",{}).get("D26",{}).get("heldout_quality")==observable:
                                from .checkpoint19_worked_fixtures import d26_quality_observed
                                if not d26_quality_observed(observation, task["truth"]["ProtectedReview"]["policyDigest"]):
                                    fail("invalid_verifier","D26 quality requires the frozen independent presentation and judgment")
                            if observable in process_observables and observation.get("measurement") != "process-observation":
                                fail("invalid_verifier", "Offline/resource acceptance must measure the actual protected process, not candidate flags")
                            if previous is not None:
                                reobserve_measurement(previous, observation, budget)
                                # Preserve the first invocation and use a fresh actual
                                # receipt as the current evidence, not a copied verdict.
                                original = row.setdefault("originalObservationReceipts", {})
                                original.setdefault(observable, previous["receipt"])
                            row["observations"][observable] = observation
                            retained.claim(state)
                            save_evaluation_record(self.journal, state, budget)
                        row["complete"] = True
                        row.pop("failure", None)
                except Exception as error:
                    if completed:
                        # Never silently downgrade or reexecute accepted mutating work.
                        raise
                    code = getattr(error, "code", "unclassified_execution_failure")
                    row["failure"] = {"code": code, "message": str(error)}
                    row["finalFailure"] = code not in {"cancelled", "E_CANCELLED", "resource_exhausted", "E_RESOURCE_EXHAUSTED", "resumable_pause", "review_pending"}
                    if not row["finalFailure"]:
                        # The last successfully fsynced observation remains
                        # the resume point; no emergency unbounded snapshot
                        # bypasses cancellation or an exhausted grant.
                        raise
                retained.claim(state)
                save_evaluation_record(self.journal, state, budget)
            if seen != set(expected):
                fail("incomplete_validation", "Actual held-out allocation omitted frozen complete-product trials", missing=sorted(set(expected) - seen))
            impacts = d18_impact_reconcile(d18_allocations, d18_observations, state["tasks"])
            unverified_impact = {identity for identity, outcome in impacts.items() if not outcome["satisfied"]}
            bootstrap = d23_reconcile(d23_allocations, d23_observations, state["tasks"], expected)
            unverified_bootstrap = {identity for identity, outcome in bootstrap.items() if not outcome["satisfied"]}
            # D18's own executed row is genuinely retained. Its worked gate,
            # however, cannot count as complete before its linked independent
            # regression and unaffected-witness requirements have passed.
            actual_d24 = sorted(identity for identity in exact_d24 if exact_d24_succeeded(state["tasks"].get(identity, {})))
            unverified_d24 = {identity for identity, task in expected.items() if "D24" in task.get("fixtures", ())} if not actual_d24 else set()
            from .checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS
            protected_rows, missing_protected, unverified_protected = {}, {}, set()
            for fixture, allocations in protected_worked.items():
                # Frozen exact readers and scoped actual comparator outputs above are
                # necessary. A generic success concerning the same fixture is not a substitute.
                proven = {name: [] for name in REQUIRED_OBSERVATIONS[fixture]}
                for identity, mapping in allocations.items():
                    work = state["tasks"].get(identity, {})
                    if work.get("complete") is not True or work.get("finalFailure") is not False:
                        continue
                    readings = work.get("observations", {})
                    if any(item.get("kind") != "exact" or item.get("verdict") != "true" for item in readings.values()):
                        continue
                    for name, key in mapping.items():
                        if name in proven and key in readings:
                            proven[name].append(identity)
                relevant = {identity for identity, item in expected.items() if fixture in item.get("fixtures", ())}
                missing = sorted(name for name, identities in proven.items() if not identities)
                if relevant and missing:
                    missing_protected[fixture] = missing
                    unverified_protected.update(relevant)
                protected_rows[fixture] = proven
            from .worked_technical_trials import reconcile as reconcile_voice_writing
            reconcile_voice_writing(technical_voice_writing, expected, state["tasks"],
                                    protected_rows, missing_protected, unverified_protected, voice_pins)
            unverified = unverified_impact | unverified_bootstrap | unverified_d24 | unverified_protected
            rows = ({**row, "complete": False} if identity in unverified else row
                    for identity, row in state["tasks"].items())
            review = self.plan.reconcile_observations(rows)
            review["d18ReverseImpact"] = impacts
            review["d23Bootstrap"] = bootstrap
            review["d24ExactNativeTrials"] = actual_d24
            review["protectedWorkedTraceObservations"] = protected_rows
            review["missingProtectedWorkedTraceObservations"] = missing_protected
            review["completedTasks"] = sum(row["complete"] for identity, row in state["tasks"].items() if identity not in unverified)
            review["failedTasks"] = {identity: row["failure"] for identity, row in state["tasks"].items() if "failure" in row}
            review["sourceCompleteness"] = "requires_separate_source_reconciliation"
            review["productAccepted"] = False
            state["review"] = review
            retained.claim(state)
            save_evaluation_record(self.journal, state, budget)
            return review
