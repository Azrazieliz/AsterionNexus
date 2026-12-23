"""Ordered first-roster construction for the independent D23 qualification.

This path is for an explicitly authorized protected trial, not source
verification. It invokes only the already enrolled K06 standalone checker
before allowing the ordinary direct-authoring iterator to stage first E09.
"""
from pathlib import Path

from .contracts import OwnedFault
from .initial_seed import (INITIAL_SEED_ORDER, initial_baseline_manifest, initial_seed_checkpoint,
                           iter_prepared_initial_owned_roster)
from .native_evaluation import observed_fingerprint

SCHEMA = "asterion.d23-ordered-first-roster/1"


def fail(message):
    raise OwnedFault("incomplete_d23_bootstrap", message)


def measure_seed_before_e09(prepared, *, frozen, task, session, instruments, budget, authorities=None,
                            scratch_root=None):
    """Run the same sealed, stand-alone native/independent path used by G11."""
    from .checkpoint19_wp04_scenarios import validate_worked_request, observe_worked_scenario
    from .conformance import NativeIndependentInstrument
    from .conventional_observation import observe_outputs
    from .full_product_validation import ObservedProduct, require_observation_binding
    from .native_experiments import NativeExperimentSession
    from .wp04_d23_qualification import d23_measurement_input, SCHEMA as SEED
    from .wp04_instrument_enrollment import verify_wp04_request_enrollment, verify_wp04_runtime_independence

    request, truth = task["request"], task["truth"]
    if (type(session) is not NativeExperimentSession or session.budget is not budget
            or session.primary != "motion" or request.get("wp04Qualification") != SEED
            or task["identity"] != frozen["identity"] or any(task.get(k) != frozen[k] for k in
                ("evidence", "independent_group", "profile", "stratum"))
            or observed_fingerprint(request, budget) != frozen["requestDigest"]
            or observed_fingerprint(truth, budget) != frozen["truthDigest"]
            or set(request.get("experiments", {})) != {"candidate"}):
        fail("Ordered bootstrap requires the exact separately enrolled standalone K06 trial")
    motion = session.files.get("motion")
    if motion is None or (motion.namespace, motion.revision) != (prepared.file.namespace, prepared.file.revision):
        fail("The pre-assembly checker must invoke the exact directly authored initial K06")
    verify_wp04_request_enrollment(request, frozen, instruments)
    verify_wp04_runtime_independence(frozen, session.files)
    binding = validate_worked_request(request, frozen, truth=truth)
    if not binding or (binding["fixture"], binding["primary"]) != ("D23", "motion"):
        fail("An alternate sampling driver or standalone fixture cannot stand in for the sealed D23 check")
    names = {row["identity"] for row in frozen["instruments"].values()}
    if set(instruments) != names:
        fail("The ordered seed check requires every independently pinned signed measurement")
    with session.run(request["experiments"]["candidate"]) as executed, observe_outputs(
            executed, request["outputObservations"]["candidate"], budget, authorities=authorities,
            scratch_root=scratch_root) as decoded:
        report = observe_worked_scenario("D23", executed.native_state, decoded.records, budget,
                                         truth=truth, sources=executed.sources)
        scope = report["actualSeedScope"]
        if ((scope["namespace"], scope["revision"], scope["closureDigest"], report["actualSeedFileSha256"])
                != (motion.namespace, motion.revision, prepared.closure["closureDigest"], prepared.file.preserved_baseline_sha256)):
            fail("The actual seed check did not reopen the exact first-roster K06 bytes")
        observed = ObservedProduct("K06", executed.native_state, executed.outputs, executed.receipts,
                                   {"wp04-worked-observation": report})
        projected, observed = d23_measurement_input(task, frozen, observed)
        receipts = {}
        for observable, selection in frozen["instruments"].items():
            instrument = instruments[selection["identity"]]
            if (not isinstance(instrument, NativeIndependentInstrument)
                    or (instrument.metric, instrument.owner, instrument.revision)
                    != (selection["identity"], selection["owner"], selection["revision"])):
                fail("The first-roster checker cannot substitute an evaluator")
            measurement = instrument.measure(projected, None, observed, budget)
            require_observation_binding(measurement, frozen, selection)
            if measurement.get("kind") != "exact" or measurement.get("verdict") != "true":
                fail("First E09 cannot be assembled until the independent K06 source check passes")
            receipts[observable] = {"owner": instrument.owner, "revision": instrument.revision,
                                    "receipt": measurement["receipt"], "inputDigest": measurement["inputDigest"]}
        return {"task": task["identity"], "requestDigest": frozen["requestDigest"],
                "truthDigest": frozen["truthDigest"], "observedSeedDigest": observed_fingerprint(report, budget),
                "instruments": receipts}


def prepare_ordered_roster(plans, *, frozen, task, seed_session, instruments, budget, grants,
                           retained=None, record_seed=None, authorities=None, scratch_root=None):
    """Yield checkpoints through record_seed and independently measure before first E09.

    The protected caller creates only the two allowed native seed handles in
    seed_session(prepared_K06) and retains the returned proof pin separately.
    An interrupted pass may reopen exact K01–E08 checkpoints, but a pre-existing
    E09 is never adopted as evidence of ordering. Recover that attempt with a
    clean independently controlled E09 staging target or reopen the preexisting
    independent proof; do not silently relabel a later test.
    """
    retained = {} if retained is None else retained
    if not isinstance(retained, dict) or "E09" in retained or not callable(seed_session):
        fail("A first-Creator chronology must not reuse an already materialized E09")
    if not isinstance(plans, dict) or set(plans) != set(INITIAL_SEED_ORDER):
        fail("The protected roster must have the complete ordinary derivative authoring plans")
    publication = plans["E09"]["materializer"].publication
    initial_paths = tuple(Path(publication[key]) for key in ("stagingPath", "path")
                          if isinstance(publication.get(key), str) and publication[key])

    def no_creator_file():
        if len(initial_paths) != 2 or any(path.exists() or path.is_symlink() for path in initial_paths):
            fail("The separately controlled first E09 staging and publication targets must be unoccupied")

    no_creator_file()
    sequence = iter_prepared_initial_owned_roster(plans, budget=budget, phase_grants=grants, retained=retained)
    prepared = {}
    for expected in INITIAL_SEED_ORDER[:-1]:
        profile, value = next(sequence)
        if profile != expected:
            fail("An out-of-order direct seed cannot be admitted as a first-roster predecessor")
        prepared[profile] = value
        if record_seed is not None:
            record_seed(profile, initial_seed_checkpoint(value))
    no_creator_file()
    with seed_session(prepared["K06"]) as session:
        measurement = measure_seed_before_e09(prepared["K06"], frozen=frozen, task=task, session=session,
                                             instruments=instruments, budget=budget, authorities=authorities,
                                             scratch_root=scratch_root)
    no_creator_file()
    profile, value = next(sequence)
    if profile != "E09" or next(sequence, None) is not None:
        fail("The ordinary roster must stage first E09 last and only once")
    prepared[profile] = value
    manifest, manifest_pin = initial_baseline_manifest(prepared)
    proof = {"schema": SCHEMA, "manifestDigest": manifest_pin, "seedObservation": measurement}
    proof_pin = observed_fingerprint(proof, budget)
    if record_seed is not None:
        record_seed(profile, initial_seed_checkpoint(value))
    return prepared, manifest, manifest_pin, proof, proof_pin
