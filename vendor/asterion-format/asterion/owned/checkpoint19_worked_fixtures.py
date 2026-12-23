"""Independent numerical instruments for the controlling worked traces.

These are executable instrument constructors, not populated demonstration
files. They compile ordinary file-owned measurement programs using the
independent native numerical/clock/set algorithms. Actual product observations
must be selected from a frozen NativeExperimentSession result; the separately
returned truth belongs in the evaluator's protected truth allocation.

The worked arithmetic establishes only its stated equations. Every fixture
also retains its full product/evidence obligations in REQUIRED_OBSERVATIONS;
no scalar pass establishes trained quality, interface quality or completeness.
Nothing is opened, acquired, executed or published when this module is read.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math

from .contracts import OwnedFault, digest
from .independent_metrics import compile_instrument, pointer


SPECIFICATION_SHA256 = "42c47ae74ee097d78acc11ea1df98fc6637c768477fa0d8eccc6cf2e06e742b8"

# Actual independent observations required in addition to the hand-calculated
# coordinates. These identify evidence obligations, never expected pass flags.
REQUIRED_OBSERVATIONS = {
    "D01": ("native_deformation", "independent_study_correspondence", "posed_visibility", "pixel_palette_attribution", "immutable_receiver"),
    "D02": ("cage_edit", "protected_anchors", "curve_gating", "material_bands", "actual_raster", "immutable_receiver"),
    "D03": ("role_binding", "contact_ik", "visibility_ray", "lighting_occluder_branch", "complete_versions", "actual_render"),
    "D04": ("complete_form", "modal_motif", "development", "instrument_assignment", "decoded_stems_mix", "heldout_novelty"),
    "D05": ("two_native_motion_calls", "coupled_root_force", "continuous_contact", "appearance_seam", "third_source_conflict"),
    "D06": ("three_native_knowledge_calls", "contact_repair", "occlusion_repair", "mark_raster", "independent_png", "no_methodology_grant"),
    "D07": ("three_carrier_topologies", "all_subsets_same_seed", "joint_constraint_response", "whole_population", "native_realization", "blinded_integration"),
    "D08": ("canonical_edit", "mesh_chart", "independent_clinical_path", "clothed_occlusion", "mirror_rejection", "atomic_publication", "retained_history"),
    "D09": ("new_editable_geometry", "independent_depth_fit", "hidden_alternatives", "uv_surface_seams", "rig_reimport_edit", "independent_geometry"),
    "D10": ("coupled_periodic_state", "continuous_contact", "surface_highlight", "decoded_apng", "decoded_ugoira", "decoded_video", "exact_clock"),
    "D11": ("general_composition", "motif_development", "independent_acoustics", "nonmusic_impulse", "aligned_stems", "decoded_audio", "measured_true_peak"),
    "D12": ("actual_phones_alignment", "speech_singing", "native_character_call", "independent_identity", "decoded_audio", "immutable_receiver"),
    "D13": ("semantic_event_graph", "causal_preconditions", "scoped_beliefs", "licensed_narration", "incremental_repair", "decoded_document"),
    "D14": ("actual_subject_masks", "all_applicable_families", "canonical_order", "indexed_candidate_sets", "native_graph_matching", "calibrated_abstention", "swapped_crop_attribution"),
    "D15": ("authorized_multiview_evidence", "owned_operator_fit", "heldout_phase", "force_uncertainty", "complete_k06", "new_receiver_retarget"),
    "D16": ("original_complete_theme", "independent_versions", "role_gaze_contact", "changed_roles", "native_studies", "canonical_publication"),
    "D17": ("actual_experience_records", "abstraction_induction", "owned_new_mechanism", "independent_optimality", "heldout_execution", "promotion"),
    "D18": ("rank_drop_rejection", "guarded_fallback", "protected_strata", "independent_paired_cost", "insufficient_evidence_deferral", "historical_replay", "guarded_rollback"),
    "D19": ("new_executable_revision", "unchanged_motion_file", "positions_velocities", "new_unfamiliar_motion", "incompatibility_rejection", "immutable_receiver_during_consumption"),
    "D20": ("actual_deleted_disposable_state", "reconstructed_postings", "unchanged_graph_calls", "owned_weight_deletion_rejected", "empty_store_closure"),
    "D21": ("actual_portable_materialization", "three_readers", "network_confinement", "cpu_only", "native_knowledge_calls", "decoded_png", "unclipped_generation", "essential_missing_rejection"),
    "D22": ("actual_joint_prepare", "durable_common_decision", "crash_recovery", "unresolved_prepare", "independent_authority_conflict", "retained_history", "missing_bytes_unavailable", "joint_rollback"),
    "D23": ("precreator_seed", "independent_seed_witness", "all_derivative_seeds", "initial_creator", "actual_successor", "predecessor_absence", "new_heldout_production"),
    "D24": ("native_flat_creation", "local_edit", "exact_protected_pixels", "two_native_motion_calls", "region_occlusion", "inferred_disocclusion", "decoded_apng_ugoira", "no_3d_dependency"),
    "D25": ("nonphysical_joint_form", "all_subsets_same_seed", "unequal_expression", "whole_population", "blinded_integration", "actual_specialist_realization", "canonical_taxonomy_unchanged"),
    "D26": ("owned_global_learned_closure", "actual_parameters", "unfamiliar_knowledge", "immutable_receiver", "owned_weight_deletion_rejected", "cache_deletion_survives", "all_general_domains", "trainable_creator_output", "heldout_quality"),
    "D27": ("two_complete_resolved_versions", "independent_local_edit", "shared_impact_closure", "mandatory_visibility", "atomic_propagation", "failed_candidate_retains_head", "historical_versions", "actual_system_inspection"),
    "D28": ("captured_complete_context", "actual_grounded_answer", "unknown_alloy", "explicit_ambiguity", "same_canonical_patch", "stale_revision_rejection", "creative_variants", "retained_creative_replay", "scheduling_cache_repetition"),
    "D29": ("all_derivative_native_interfaces", "equipment_content_selection", "per_plate_palette", "playable_attributed_voice", "actual_conversational_edit", "theme_version_system_selection", "decoded_comparison", "conventional_roundtrip", "target_device_interaction", "independent_owner_review", "machine_only_k07"),
}


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def numerical_references(identity):
    """Independent reference equations, recomputed from the specified inputs.

    Units are part of each field name and observation scope. Rounded display
    numbers from the prose are not silently treated as exact computational
    answers. Tolerances are supplied by the independently frozen evaluator.
    """
    if identity not in REQUIRED_OBSERVATIONS:
        fail("Unknown controlling worked trace", fixture=identity)
    if identity == "D01":
        vertices = ((-.08, .14, .02), (-.04, .14, .02), (-.08, .20, .02))
        barycentric = (.25, .50, .25)
        point = [sum(weight * vertex[axis] for weight, vertex in zip(barycentric, vertices)) for axis in range(3)]
        return {"anchor_metres": point, "posed_anchor_metres": [point[2] + .05, point[1], -point[0]]}
    if identity == "D02":
        jaw = .080 * .85
        return {"jaw_controls_metres": [-jaw, jaw], "stroke_width_pixels": [1.2 * (1 - .4 * .5) * (.8 + .2 * math.sin(math.pi * .25))],
            "admitted_curve_count": [3], "rough_palette_band_index": [int(.34 >= .25) + int(.34 >= .65)]}
    if identity == "D03":
        return {"horizontal_projection": [1.2 * x / 3 for x in (-1, 1)],
            "contact_corrections_metres": [-.02 - (-.10), .02 - .08], "key_fill_ratio": [2]}
    if identity == "D04":
        return {"phrase_bars": [2, 4, 2], "onsets_seconds": [float(Fraction(beat) * Fraction(60, 96)) for beat in (0, Fraction(3, 4), 2, Fraction(7, 2))],
            "modal_midi_notes": [62, 65, 69, 65], "delay_seconds_gain": [.1875, .15]}
    if identity == "D05":
        omega = 2 * math.pi / 3
        extension = lambda time: .12 * (2 * math.sin(omega * time) - omega * math.cos(omega * time)) / (4 + omega * omega)
        velocity = lambda time: .12 * omega * (2 * math.cos(omega * time) + omega * math.sin(omega * time)) / (4 + omega * omega)
        return {"period_seconds_and_cycles": [6, 3, 2], "root_relative_world_at_1_5_metres": [-.008, extension(1.5), -.008 + extension(1.5)],
            "relative_endpoint_state": [extension(0), velocity(0), extension(6), velocity(6)],
            "root_endpoint_state": [0, .008 * math.pi, 0, .008 * math.pi]}
    if identity == "D06":
        return {"initial_contact_error_metres": [.24 - .22], "projected_mark_pixels": [528 + 1100 * x / 2 for x in (-.032, -.022, -.014)]}
    if identity == "D07":
        return {"three_carrier_flex_radians": [sum((.10, .12, .15, .13)), .8 * .40 - .7 * (-.30), .06 / .12],
            "directional_stage_travel_metres": [6 / 120, 6 / 65], "paw_phases": [0, .5, .75, .25]}
    if identity == "D08":
        return {"corrected_chart_and_barycentric": [.32, (.32 - .1) / (.5 - .1)], "clinical_anchor_pixels": [100 + 60 * .32]}
    if identity == "D09":
        crossing = .06 + (.5 - .8) / (.2 - .8) * (.08 - .06)
        return {"radial_clearances_metres": [.014 - .010, .012 - .010], "depth_point_metres": [(372 - 320) * .80 / 400, 0, .80],
            "surface_crossing_metres": [crossing]}
    if identity == "D10":
        frequency = math.pi
        amplitude = 2 / math.hypot(40 - frequency * frequency, .7 * frequency)
        phase = math.atan2(.7 * frequency, 40 - frequency * frequency)
        position, velocity = amplitude * math.cos(phase), amplitude * frequency * math.sin(phase)
        return {"linear_mode_amplitude_phase": [amplitude, phase], "mode_endpoint_state": [position, velocity, position, velocity],
            "brightness_endpoint_state": [.68, 0, .68, 0], "period_frame_count": [6, 180]}
    if identity == "D11":
        return {"motif_onsets_seconds": [0, 60 / 96, 1.5 * 60 / 96], "inverted_midi_notes": [64, 62, 59],
            "pluck_period_samples": [48000 / 440], "knock_first_sample": [.4 * math.exp(-1 / (48000 * .08)) * math.sin(2 * math.pi * 340 / 48000)],
            "reflection_seconds": [3.43 / 343]}
    if identity == "D12":
        return {"selected_phone_duration_seconds": [.070, .115], "speech_frequency_endpoints_hz": [155, 172],
            "singing_frequency_hz": [440, 523.25], "singing_period_samples": [48000 / 440, 48000 / 523.25],
            "tract_reflection_coefficient": [(3 - 1.5) / (3 + 1.5)]}
    if identity == "D13":
        # Minutes after midnight; the ferry cannot depart before 16:17.
        clue, travel, crossing, retrieval = 16 * 60 + 12, 4, 7, 6
        departure = max(clue + travel, 16 * 60 + 17)
        return {"engineer_timeline_minutes": [clue, clue + travel, departure, departure + crossing, departure + crossing + retrieval],
            "rival_knowledge_minutes": [16 * 60 + 28], "changed_clue_earliest_finish_minutes": [16 * 60 + 18 + travel + crossing + retrieval]}
    if identity == "D14":
        # Illustrative shortlist counts only. The actual authoritative IDs,
        # calibrated probabilities and evidence states are independent inputs.
        return {"knownness_shortlist_counts": [3, 7]}
    if identity == "D15":
        phases = [0, .25, .5, .75, 1]
        angles = [.10 * math.sin(2 * math.pi * phase) for phase in phases]
        hidden_phase = 1 / 16
        q = .10 * math.sin(2 * math.pi * hidden_phase)
        alternate = q + .025 * math.sin(8 * math.pi * hidden_phase)
        return {"observed_quarter_angles_radians": angles, "periodic_coefficients": [0, 0, .10],
            "heldout_angle_alternatives_radians": [q, alternate],
            "heldout_tip_metres": [.30 + .30 * math.cos(q), .30 * math.sin(q)]}
    if identity == "D16":
        return {"guide_scene_illuminance_lux": [120, 10]}
    if identity == "D17":
        initial = [.03, .01]
        violation = initial[0] - initial[1] - .01
        multiplier = violation / (1 / 4 + 1)
        solved = [initial[0] - multiplier / 4, initial[1] + multiplier]
        cost = .5 * sum(weight * (after - before) ** 2 for weight, after, before in zip((4, 1), solved, initial))
        return {"weighted_contact_solution_metres": solved, "weighted_change_cost": [cost]}
    if identity == "D18":
        # Elimination in exact rational arithmetic is independent of the
        # candidate's normal-equation/QR/SVD implementation and rank heuristic.
        x = Fraction(1, 10**9) / Fraction(1, 10**8)
        return {"near_singular_solution_metres": [float(x), float(x)], "rank_drop_position_error_metres": [float(x), float(x)]}
    if identity == "D19":
        q = .10 * math.sin(math.pi / 4)
        qdot = .10 * math.pi * math.cos(math.pi / 4)
        return {"retargeted_tip_metres": [.40 * math.cos(q), .40 * math.sin(q), 0],
            "retargeted_tip_velocity_metres_per_second": [-.40 * math.sin(q) * qdot, .40 * math.cos(q) * qdot, 0]}
    if identity == "D20":
        return {"knownness_posting_union": [1, 0, 1, 1]}
    if identity == "D21":
        return {"composited_linear_rgb": [(1 - .25) * source + .25 * .1 for source in (.4, .2, .1)]}
    if identity == "D22":
        return {"historical_and_joint_buckle_metres": [.18, .23], "unreconciled_reach_violation_metres": [.28 - .24]}
    if identity == "D23":
        return {"seed_tip_endpoint_metres": [.30 + .30, 0, .30 + .30, 0],
            "seed_tip_endpoint_velocity_metres_per_second": [0, .30 * .10 * math.pi, 0, .30 * .10 * math.pi]}
    if identity == "D24":
        return {"plate_extent_pixels": [1600, 2400], "protected_pixel_rgba": [28, 44, 72, 255],
            "period_frame_count": [6, 120], "frame_milliseconds": [50] * 120,
            "hair_tip_root_at_half_second_pixels": [6, 0], "hair_ribbon_endpoint_velocity_pixels_per_second": [6 * math.pi, 8 * math.pi / 3]}
    if identity == "D25":
        return {"all_subset_factor_masks": list(range(8)), "minimum_distinct_carrier_count": [3]}
    if identity == "D26":
        latent, noise, time = Fraction(4, 5), Fraction(-1, 5), Fraction(1, 4)
        return {"flow_training_coordinate_velocity": [float((1 - time) * noise + time * latent), float(latent - noise)]}
    if identity == "D27":
        return {"initial_local_light_ratios": [2.5, 3.5], "locally_updated_light_ratios": [2.5, 3], "shared_ratio_interval": [2, 3]}
    if identity == "D28":
        return {"ambiguity_antecedent_count": [2], "requested_creative_studies": [4]}
    if identity == "D29":
        return {"independent_equipment_assets": [2], "required_knowledge_executable_counts": [7, 9]}
    raise AssertionError("Every registered trace has its independently authored reference equations")


def compile_worked_fixture(identity, *, selectors, tolerances, export_policy, max_input_bytes,
                          maximum_elements, maximum_checks, equations=None):
    """Build real owned instruments and separate protected numerical truth.

    A selector addresses actual candidate experiment/decoded artifact state.
    It cannot select the producer's request, an expected-output record or the
    separately held truth. The caller must additionally freeze and supply all
    REQUIRED_OBSERVATIONS using independent instruments for the complete D/G
    trial; these numerical instruments do not authorize omitting them.
    """
    reference = numerical_references(identity)
    if equations is not None:
        if not isinstance(equations, (list, tuple)) or not equations or len(set(equations)) != len(equations) or not set(equations) <= set(reference):
            fail("A partial worked fixture must name its exact independently allocated equation subset")
        reference = {name: reference[name] for name in equations}
    if not isinstance(selectors, dict) or set(selectors) != set(reference) or not isinstance(tolerances, dict) or set(tolerances) != set(reference):
        fail("Every worked equation needs its exact actual-state selector and independent error allowance", fixture=identity)
    for bound in (maximum_elements, maximum_checks, max_input_bytes):
        if type(bound) is not int or bound <= 0:
            fail("Worked instruments need complete positive resource grants")
    instruments = []
    for name in sorted(reference):
        selected = selectors[name]
        if identity == "D25":
            # Both D25 equations must read the real specialist population,
            # never an integer carrier count assigned by its producer.
            if not isinstance(selected, dict) or set(selected) != {"population", "formal"} or any(
                    selected != selectors[key] for key in reference):
                fail("Bind D25 to one actual population, three independent formal probes and their exact PNG roles")
            selected = selected["population"]
        components = selected if isinstance(selected, list) else None
        if components is None:
            pointer(selected)
            if not selected.startswith(("/native_state/steps/", "/conventional/", "/independentVisual/")):
                fail("Worked numerical truth must be compared with actual executed native or independently decoded state", observable=name)
            if selected.startswith("/native_state/steps/") and (len(selected.split("/"))<5 or selected.split("/")[4]!="result"):
                fail("A worked native selector must read an actual step result", observable=name)
        elif not components or name == "all_subset_factor_masks":
            fail("Numeric component projections require actual mathematical observations", observable=name)
        tolerance = tolerances[name]
        if type(tolerance) not in (int, float) or not math.isfinite(tolerance) or tolerance < 0:
            fail("A worked equation's tolerance must be independently frozen and finite", observable=name)
        if len(reference[name]) > maximum_elements:
            fail("The complete numerical reference exceeds its frozen instrument grant", observable=name)
        metric = identity + "/" + name
        descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes,
            "specification": {"schema": "asterion.independent-measurement/1", "metric": metric, "measure": "numeric", "kind": "exact",
                "actual": selected if components is None else "", "truth": "/worked/" + identity + "/" + name, "maximumElements": maximum_elements,
                "maximumChecks": maximum_checks, "maximumLoss": tolerance, "scale": 1, "aggregation": "maximum",
                "observationScope": "Checkpoint19 " + identity + " actual " + name + "; independent equation only, no empirical quality claim"}}
        if components is not None:
            descriptor["specification"]["actualComponents"] = deepcopy(components)
        if identity == "D25":
            descriptor["specification"].update(measure="d25-intervention-lattice", maximumLoss=0,
                d25Reference="masks" if name == "all_subset_factor_masks" else "carriers",
                d25Formal=deepcopy(selectors[name]["formal"]))
            descriptor["specification"].pop("scale");descriptor["specification"].pop("aggregation")
        compile_instrument(descriptor)  # Source construction validates and connects the real algorithm, without running it.
        instruments.append(descriptor)
    truth = {"worked": {identity: reference}}
    return {"schema": "asterion.worked-fixture-instruments/1", "specificationSha256": SPECIFICATION_SHA256,
        "fixture": identity, "independent_measurements": instruments, "protectedTruth": truth, "protectedTruthDigest": digest(truth),
        "requiredIndependentObservations": list(REQUIRED_OBSERVATIONS[identity]), "fixtureExecuted": False,
        "fixtureAcceptance": "requires-complete-native-scenario-and-independent-observations"}


def d25_blind_population_observed(row, intervention):
    # This detail comes from the independently pinned owner-review instrument
    # only after the actual allocation, artifact binding and approved display.
    detail = row.get("measurementDetail" if row.get("kind") == "exact" else "candidateDetail")
    measured = intervention.get("measurementDetail") if isinstance(intervention, dict) else None
    reviewed = detail.get("d25PngBindings") if isinstance(detail, dict) else None
    return (row.get("measurement") == "owner-review" and isinstance(detail, dict) and detail.get("blinded") is True
            and detail.get("d25DistinctExactPngRoles") == 3 and detail.get("d25DistinctDecodedPngRoles") == 3
            and isinstance(reviewed, list) and len(reviewed) == 3 and isinstance(measured, dict)
            and reviewed == measured.get("d25PngBindings") and bool(detail.get("judgmentDigest")))


def d26_quality_observed(row, policy=None):
    if row.get("measurement")!="owner-review" or row.get("metric")!="D26/heldout_quality":
        return False
    keys=("candidateDetail","baselineDetail") if row.get("kind")=="empirical" else ("measurementDetail",)
    details=[row.get(key) for key in keys]
    return (all(isinstance(item,dict) and item.get("blinded") is True and item.get("judgmentDigest")
                and item.get("policyDigest") and item.get("criterion") for item in details)
            and len({item["judgmentDigest"] for item in details})==len(details)
            and all(item["policyDigest"]==(details[0]["policyDigest"] if policy is None else policy) for item in details))


def d27_focal_observed(row):
    detail = row.get("measurementDetail")
    return (row.get("kind") == "exact" and isinstance(detail, dict)
            and detail.get("d27FocalReviewedVersions") == 2 and bool(detail.get("judgmentDigest")))


def require_complete_worked_observations(identity, observations):
    """Admit actual separately governed observations, never a coverage label.

    Invoked by the complete-product reducer after actual native instruments
    return their receipts. Unknown, absent, false, empirical-but-unadmitted or
    mismatched evidence stays an explicit unresolved worked-trace obligation.
    """
    if identity not in REQUIRED_OBSERVATIONS or not isinstance(observations, dict):
        fail("A controlling trace needs its actual independent observation map", fixture=identity)
    missing, rejected, empirical = [], [], []
    for name in REQUIRED_OBSERVATIONS[identity]:
        row = observations.get(name)
        if not isinstance(row, dict) or not row.get("receipt") or not row.get("inputDigest") or not row.get("instrumentOwner") or not row.get("instrumentRevision"):
            missing.append(name)
        elif identity == "D25" and name == "all_subsets_same_seed" and (
                row.get("kind") != "exact" or row.get("measurement") != "d25-intervention-lattice"
                or not isinstance(row.get("measurementDetail"), dict)
                or row["measurementDetail"].get("d25SameSeedLattice") is not True
                or row["measurementDetail"].get("d25FormalRemovals") != 9
                or row["measurementDetail"].get("d25DistinctNativeCarriers") != 3):
            rejected.append({"observation": name, "verdict": "missing-exact-native-same-seed-role-interventions"})
        elif identity == "D07" and name == "blinded_integration" and (
                row.get("measurement") != "owner-review" or row.get("kind") != "exact"
                or (detail := row.get("measurementDetail")) is None or not isinstance(detail, dict)
                or detail.get("blinded") is not True or detail.get("d25DistinctExactPngRoles") != 3
                or detail.get("d25DistinctDecodedPngRoles") != 3 or not detail.get("judgmentDigest")):
            rejected.append({"observation": name, "verdict": "missing-exact-three-carrier-blind-review"})
        elif identity == "D25" and name == "blinded_integration" and not d25_blind_population_observed(row, observations.get("all_subsets_same_seed")):
            rejected.append({"observation": name, "verdict": "missing-exact-three-blinded-png-observations"})
        elif identity == "D26" and name == "heldout_quality" and not d26_quality_observed(row):
            rejected.append({"observation":name,"verdict":"missing-authenticated-blinded-held-out-quality"})
        elif identity == "D27" and name == "mandatory_visibility" and not d27_focal_observed(row):
            rejected.append({"observation": name, "verdict": "missing-two-reviewed-theme-focal-realizations"})
        elif row.get("kind") == "exact":
            if row.get("verdict") != "true":
                rejected.append({"observation": name, "verdict": row.get("verdict", "unknown")})
        elif row.get("kind") == "empirical":
            empirical.append({"observation": name, "measurement": row})
        else:
            rejected.append({"observation": name, "verdict": "unclassified-independent-observation"})
    extras = sorted(set(observations) - set(REQUIRED_OBSERVATIONS[identity]))
    if extras:
        fail("A worked-trace result contains undeclared independent observations", fixture=identity, observations=extras)
    return {"fixture": identity, "exactComplete": not missing and not rejected, "missing": missing, "rejected": rejected,
        "empiricalObservations": empirical, "releaseAcceptance": "requires-independent-policy-and-owner-review"}
