"""Join ordinary first-roster, motion, Theme and succession evidence for D23.

A direct K06 trial remains useful in isolation. It cannot satisfy the global
bootstrap claim. The combined claim uses exact retained product outputs and
the receiver's independently reopened sixteen-file baseline, not a manifest
assertion supplied by a Creator. This join does not infer a wall-clock ordering
from revision identifiers or independent scope exclusion.
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from .contracts import OwnedFault
from .native_evaluation import observed_fingerprint
from .d23_ordered_bootstrap import SCHEMA as ORDERED
from .initial_seed import pin, reopen_initial_baselines

KEY = "d23Bootstrap"
GLOBAL = frozenset({"all_derivative_seeds", "initial_creator", "actual_successor",
                    "predecessor_absence", "new_heldout_production"})
TASKS = {"seed": ("G11", "K06", "D23"), "motion": ("G06", "K06", "D15"),
         "theme": ("G11", "K03", "D16")}


def fail(message):
    raise OwnedFault("incomplete_d23_bootstrap", message)


@dataclass(frozen=True)
class D23BaselineHost:
    """Receiver-selected local paths and exact read-only grants, not frozen truth."""

    observations: dict
    ordered_proof: dict


def requirements(truth, frozen, known, created):
    claims = set(frozen.get("workedObservations", {}).get("D23", {})) & GLOBAL
    raw = truth.get(KEY)
    if not claims:
        if raw is not None:
            fail("An unrelated trial cannot borrow the first-assembly D23 scope")
        return None
    if (frozen["gate"] != "G11" or frozen["profile"] != "E09" or not created or "successor" not in created
            or not isinstance(raw, dict) or set(raw) != {"manifest", "manifestDigest", "orderedProofDigest", "tasks"}
            or not pin(raw["manifestDigest"]) or not pin(raw["orderedProofDigest"]) or not isinstance(raw["tasks"], dict) or set(raw["tasks"]) != set(TASKS)
            or any(not isinstance(value, str) or not 1 <= len(value) <= 256 for value in raw["tasks"].values())
            or len(set(raw["tasks"].values()) | {frozen["identity"]}) != 4):
        fail("Global D23 needs the actual clean successor and one exact independent first-roster, seed, motion and Theme scope")
    for role, (gate, profile, fixture) in TASKS.items():
        linked = known.get(raw["tasks"][role], {})
        worked = linked.get("workedObservations", {}).get(fixture, {})
        required = {"seed": {"precreator_seed", "independent_seed_witness"},
                    "motion": {"owned_operator_fit", "complete_k06"},
                    "theme": {"original_complete_theme", "independent_versions", "canonical_publication"}}[role]
        if ((linked.get("gate"), linked.get("profile")) != (gate, profile)
                or fixture not in linked.get("fixtures", ()) or not required <= set(worked)):
            fail("Global D23 must link the actual independently allocated native seed, complete D15 and fresh D16 rows")
        if any(linked["instruments"].get(worked[key], {}).get("kind") != "exact" for key in required):
            fail("A pending empirical artistic evaluation cannot replace exact construction evidence")
    if len({known[k]["evidence"] for k in (*raw["tasks"].values(), frozen["identity"])}) != 4:
        fail("D23 requires distinct independent source cases, not reused evidence identities")
    return raw


def reopen(scope, host, known, budget, grants):
    if not isinstance(host, D23BaselineHost):
        fail("No receiver-owned first-roster file grants were allocated")
    ordered = host.ordered_proof
    seed = known[scope["tasks"]["seed"]]
    if (not isinstance(ordered, dict) or set(ordered) != {"schema", "manifestDigest", "seedObservation"}
            or ordered["schema"] != ORDERED or ordered["manifestDigest"] != scope["manifestDigest"]):
        fail("No independently retained pre-E09 measurement binds this exact first roster")
    early = ordered["seedObservation"]
    if (not isinstance(early, dict) or set(early) != {"task", "requestDigest", "truthDigest",
            "observedSeedDigest", "instruments"} or early["task"] != seed["identity"]
            or any(early[name] != seed[name] for name in ("requestDigest", "truthDigest"))
            or not pin(early["observedSeedDigest"]) or not isinstance(early["instruments"], dict)
            or set(early["instruments"]) != set(seed["instruments"])):
        fail("Ordering evidence cannot borrow a different sealed K06 task or checker")
    for name, result in early["instruments"].items():
        authority = seed["instruments"][name]
        budget.charge(work=64)
        if (not isinstance(result, dict) or set(result) != {"owner", "revision", "receipt", "inputDigest"}
                or (result["owner"], result["revision"]) != (authority["owner"], authority["revision"])
                or not isinstance(result["receipt"], (dict, str)) or not result["receipt"]
                or len(result["receipt"]) > 256
                or not pin(result["inputDigest"])):
            fail("Missing actual bounded earlier receipt from this exact independent K06 instrument")
    if observed_fingerprint(ordered, budget) != scope["orderedProofDigest"]:
        fail("The chronology record does not match the independently frozen proof pin")
    reopened = reopen_initial_baselines(scope["manifest"], scope["manifestDigest"], host.observations,
                                        budget=budget, phase_grants=grants)
    return {profile: {"namespace": file.namespace, "revision": file.revision,
                      "closureDigest": closure["closureDigest"], "sha256": file.preserved_baseline_sha256}
            for profile, (file, closure) in reopened.items()}, early["observedSeedDigest"]


def _identity(row):
    return row.get("namespace"), row.get("revision")


def admit_fresh_theme_host(session, route, budget):
    """No old Theme file or signed required closure may supply this original.

    Optional mounted providers must resolve to separately declared exact
    native experiment roles. A digest or an undeclared file path is not a
    substitute for the independent signed provider profile read.
    """
    if session.primary != route["producer"] or len(session.files) > 18:
        fail("The fresh D16 Theme requires a bounded separately declared Creator host")
    mounted = {(path, session.revisions[role]) for role, path in session.paths.items()}
    for role, file in session.files.items():
        budget.charge(work=64)
        if file.profile == "K03":
            fail("First E09 cannot look up a previously created Theme project")
        observation = session.closure_observation(role, include_manifest_profiles=True)
        profiles = observation["requiredManifestProfiles"]
        if (observation["authority"] != "authorized-for-observation" or observation["materialized"] is not True
                or any(item["profile"] == "K03" for item in profiles)):
            fail("A required signed Theme project already enters this fresh construction closure")
        dependencies = session.options[role].get("dependencies", [])
        if not isinstance(dependencies, list) or len(dependencies) > 18:
            fail("Fresh Theme hosts require bounded separately admitted dependency mounts")
        for mount in dependencies:
            budget.charge(work=64)
            if (not isinstance(mount, dict) or set(mount) != {"path", "revision"}
                    or not isinstance(mount["path"], str)
                    or (Path(mount["path"]).resolve(strict=True), mount["revision"]) not in mounted):
                fail("An undeclared optional file cannot stand in for observed fresh-Theme provenance")
    return {"schema": "asterion.d23-fresh-theme-host/1", "producer": route["producer"],
            "namespace": session.files[route["producer"]].namespace,
            "revision": session.revisions[route["producer"]]}


def observe(frozen, outputs, budget):
    """Project only source fields from already independently inspected native results."""
    conventional = outputs.conventional
    fixture = frozen.get("workedObservations", {})
    worked = conventional.get("wp04-worked-observation", {})
    value = {}
    if "D23" in fixture and worked.get("actualIndependentSeed") is True:
        value["seed"] = {"pin": {**worked["actualSeedScope"], "sha256": worked["actualSeedFileSha256"]},
                         "originals": worked["actualSeedOriginals"], "reportDigest": observed_fingerprint(worked, budget)}
    portable = worked.get("actualPreparedMotion")
    if ("D15" in fixture and isinstance(portable, dict) and worked.get("actualCompleteMotion")
            and portable.get("actualCreatorSessionRetired") is True
            and portable.get("actualCreatorRequiredByReceivers") is False
            and worked.get("independentSourceWorksDisjoint") is True):
        value["motion"] = {"namespace": portable.get("actualCreatorNamespace"),
                           "revision": portable.get("actualCreatorRevision"),
                           "outputNamespace": outputs.native_state.get("files", {}).get("motion", {}).get("namespace"),
                           "outputSha256": worked["actualCompleteMotion"]["actualGeneratedLoopSha256"],
                           "sourceRoots": worked["actualVerifiedFitCaptureRoots"] + worked["actualVerifiedSelectionCaptureRoots"]
                               + worked["actualVerifiedHeldoutCaptureRoots"]}
    from .d16_original_publication import OUTPUT as PUBLICATION
    from .d16_theme_trials import OUTPUT as STUDY
    from .g11_created_trials import OUTPUT as CREATED
    from .g11_clean_creator import OUTPUT as SUCCESSOR
    created = conventional.get(CREATED, {})
    original, study = conventional.get(PUBLICATION, {}), conventional.get(STUDY, {})
    theme_host = outputs.native_state.get("d23FreshThemeHost", {})
    if ("D16" in fixture and theme_host.get("schema") == "asterion.d23-fresh-theme-host/1"
            and _identity(theme_host) == (created.get("producerNamespace"), created.get("producerRevision"))
            and original.get("actualFreshCompleteThemeOriginal") is True
            and original.get("actualCanonicalNativePublication") is True
            and study.get("sameOriginalLaterStudyEstablished") is True
            and study.get("actualStudySource") == original.get("actualOriginalSource")
            and created.get("producerRequired") is False):
        value["theme"] = {"namespace": created["producerNamespace"], "revision": created["producerRevision"],
                          "outputNamespace": created["namespace"], "outputSha256": original["physicalSha256"]}
    successor = conventional.get(SUCCESSOR, {})
    if ("D23" in fixture and successor.get("independentSuccessionAndBehaviorReplayEstablished") is True
            and successor.get("heldOutNativeCallTraceObserved") is True and created.get("producerRequired") is False):
        from uuid import UUID

        detail = successor["successorObservation"]
        child = detail["child"]
        projector = detail.get("workedProjector", {})
        from .d18_projector_native import OPERATION
        guarded = (projector.get("operation") == OPERATION and projector.get("guard") == "adaptive-schur-rank-aware"
                   and pin(projector.get("exportClosure"))
                   and isinstance(projector.get("program"), str)
                   and projector["program"].startswith(successor["namespace"] + ":"))
        mounts, roots = detail.get("actualRegisteredSources"), detail.get("heldOutOriginalRootClosure")
        if (not isinstance(mounts, list) or len(mounts) > 1024 or not isinstance(roots, list)
                or not 1 <= len(roots) <= 8192 or not all(pin(root) for root in roots)):
            fail("D23 needs actual registered native sources and the held-out raw original root closure")
        references = []
        for mount in [*mounts, *detail["productionTrace"]["foreignCalls"]]:
            budget.charge(work=64)
            if not isinstance(mount, dict) or not pin(mount.get("revision")):
                fail("D23 clean successor used an unbound actual source")
            namespace = mount.get("namespace")
            try:
                if not isinstance(namespace, str) or str(UUID(namespace)) != namespace:
                    fail("D23 clean successor source authority is not canonical")
            except ValueError:
                fail("D23 clean successor source authority is not canonical")
            references.append(namespace)
        value["successor"] = {"namespace": created["producerNamespace"], "revision": created["producerRevision"],
                              "outputNamespace": successor["namespace"], "childNamespace": child["namespace"],
                              "childSha256": child["sha256"], "actualSourceNamespaces": sorted(set(references)),
                              "heldOutRoots": roots, "ownedGuardedProjector": guarded}
    return value


def reconcile(allocations, actual, rows, known):
    outcomes = {}
    claimed = {"seed": ("D23", ("precreator_seed", "independent_seed_witness")),
               "motion": ("D15", ("owned_operator_fit", "complete_k06")),
               "theme": ("D16", ("original_complete_theme", "independent_versions", "canonical_publication"))}
    for identity, (scope, (roster, ordered_seed_digest)) in allocations.items():
        def exact(task, facet):
            row = rows.get(task, {})
            if row.get("complete") is not True:
                return False
            if facet is None:
                mapping = known[task]["workedObservations"]["D23"]
                names = [name for key, name in mapping.items() if key in GLOBAL]
            else:
                fixture, keys = claimed[facet]
                mapping = known[task]["workedObservations"][fixture]
                names = [mapping[key] for key in keys]
            return all(row["observations"].get(name, {}).get("verdict") == "true" for name in names)

        seed, motion, theme = (actual.get(scope["tasks"][role], {}).get(role, {}) for role in TASKS)
        successor = actual.get(identity, {}).get("successor", {})
        owned = {entry["namespace"] for entry in roster.values()}
        prefix = _identity(roster["E09"])
        distinct_outputs = {motion.get("outputNamespace"), theme.get("outputNamespace"),
                            successor.get("outputNamespace"), successor.get("childNamespace")}
        reasons = []
        if not exact(identity, None) or any(not exact(scope["tasks"][role], role) for role in TASKS):
            reasons.append("independent_exact_observations_incomplete")
        if seed.get("pin") != roster["K06"] or seed.get("reportDigest") != ordered_seed_digest:
            reasons.append("independent_garment_seed_is_not_the_exact_initial_K06")
        if any(_identity(entry) != prefix for entry in (motion, theme, successor)):
            reasons.append("D15_D16_and_succession_must_use_the_exact_initial_E09")
        if len(distinct_outputs) != 4 or None in distinct_outputs or owned & distinct_outputs:
            reasons.append("held_out_outputs_must_be_distinct_from_the_first_roster")
        if successor.get("ownedGuardedProjector") is not True:
            reasons.append("exact_owned_D17_projector_with_D18_guard_not_observed")
        if owned & set(successor.get("actualSourceNamespaces", ())):
            reasons.append("predecessor_or_first_seed_in_clean_successor_sources")
        heldout_roots = set(successor.get("heldOutRoots", ()))
        if (not heldout_roots or heldout_roots & (set(seed.get("originals", ())) | set(motion.get("sourceRoots", ())))):
            reasons.append("successor_original_work_is_not_separately_held_out")
        if (not pin(motion.get("outputSha256")) or not pin(theme.get("outputSha256")) or not pin(successor.get("childSha256"))
                or set(seed.get("originals", ())) & set(motion.get("sourceRoots", ()))
                or roster["K03"]["sha256"] == theme.get("outputSha256")):
            reasons.append("no_exact_distinct_held_out_production")
        outcomes[identity] = {"satisfied": not reasons, "tasks": dict(scope["tasks"]),
                              "manifestDigest": scope["manifestDigest"], "failures": reasons}
    return outcomes
