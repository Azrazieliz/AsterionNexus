"""Turn independently checked native mix measurements into Artist gain controls.

This fitter never makes or reconstructs audio. Original mix and component PCM
are observed by Sound; this path fits transferable scalar amplitude controls
from attributable evidence and modifies only already present gain stages.
"""
from collections import defaultdict
from copy import deepcopy
from math import hypot, sqrt


def _digest(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def _evidence_by_root(evidence, budget):
    from .knowledge_providers import fail

    index = {}
    for entry in evidence:
        budget.charge(work=1)
        for key in ("root", "id", "source_hash", "sha256", "revision"):
            address = entry.get(key)
            if isinstance(address, str) and address:
                if address in index and index[address] is not entry and index[address] != entry:
                    fail("ambiguous_artist_mix_evidence", "An original audio selector names conflicting evidence")
                index[address] = entry
    return index


def _original_fields(entry):
    native = entry.get("native") or {}
    resource = ((native.get("nativeResource") or {}).get("descriptor") or {})
    return {entry.get("sha256"), entry.get("source_hash"), resource.get("sha256")}


def _gain_stage(chain, selection, role):
    from .knowledge_providers import fail, finite
    if not isinstance(chain, list):
        fail("invalid_artist_mix_chain", "Artist role effects must retain their exact ordered stages", role=role)
    candidates = [i for i, stage in enumerate(chain) if stage.get("operation") == "gain"]
    if selection is None:
        return candidates[0] if len(candidates) == 1 else None
    if type(selection) is int and selection in candidates:
        return selection
    matches = [i for i in candidates if isinstance(selection, str) and selection and chain[i].get("id") == selection]
    if len(matches) != 1:
        fail("invalid_artist_mix_stage", "A measured gain must name an actual unambiguous Artist gain stage", role=role)
    # Access the value now to fail closed before using the stage as a baseline.
    finite(chain[matches[0]]["gain"])
    return matches[0]


def _median(values):
    ordered = sorted(values)
    centre, odd = divmod(len(ordered), 2)
    return ordered[centre] if odd else ordered[centre] / 2 + ordered[centre - 1] / 2


def _work_loss(prediction, observed):
    # Equal weight across original works, not across repeated windows or stems.
    total = 0.0
    for rows in observed.values():
        work = 0.0
        scale = sqrt(len(rows)) * sqrt(len(observed))
        for gain in rows:
            work = hypot(work, (prediction - gain) / scale)
        total = hypot(total, work)
    return total


def fit_artist_mix(artist, observations, evidence, *, budget):
    from .knowledge_providers import fail, finite, keyed
    if not observations:
        return {}
    policy = artist.get("mixFitPolicy", {})
    minimum_fit = policy.get("minimumFitWorks", 2)
    minimum_selection = policy.get("minimumSelectionWorks", 1)
    margin = finite(policy.get("minimumHeldOutGainRmsImprovement", 0.0))
    sample_margin = finite(policy.get("minimumWithheldSampleRmsImprovement", 0.0))
    limits = policy.get("gainBounds")
    stage_selection = policy.get("gainStages", {})
    if (type(minimum_fit) is not int or minimum_fit <= 0 or type(minimum_selection) is not int or minimum_selection <= 0
            or margin < 0 or sample_margin < 0 or not isinstance(stage_selection, dict)):
        fail("invalid_artist_mix_fit_policy", "Artist gain acquisition requires positive fit and independent-work evidence bounds")
    if limits is not None:
        if not isinstance(limits, list) or len(limits) != 2 or not 0 <= finite(limits[0]) <= finite(limits[1]):
            fail("invalid_artist_mix_fit_policy", "Declared linear amplitude range must be ordered and nonnegative")
    eras = artist["eras"]
    observations_by_key = defaultdict(lambda: {"fit": defaultdict(list), "selection": defaultdict(list)})
    scope = defaultdict(list)
    work_split, session_split, source_split = {}, {}, {}
    admitted = _evidence_by_root(evidence, budget)
    reserved = 0
    try:
        for observation in observations:
            budget.charge(work=1)
            era_id = observation["era"]
            if era_id not in eras:
                fail("unscoped_artist_mix_era", "Measured mix has no actual creative-era scope", era=era_id)
            partition, work, session = (observation.get(name) for name in ("partition", "sourceWork", "session"))
            if partition not in ("fit", "selection") or any(not isinstance(value, str) or not value for value in (work, session)):
                fail("unscoped_artist_mix_observation", "Mix fitting requires actual declared work and recording-session partitions")
            if work_split.setdefault(work, partition) != partition or session_split.setdefault(session, partition) != partition:
                fail("artist_evidence_leakage", "One musical work or recording session cannot cross Artist mix fit and selection")
            pin = observation.get("measurementProvenance", {})
            if not isinstance(pin, dict) or not all(isinstance(pin.get(name), str) and pin[name]
                for name in ("sourceRoot", "nativeObject", "extractorRevision")) or not observation.get("evidence"):
                fail("unbound_artist_mix_observation", "Mix fitting needs its actual retained native measurement and selected original media")
            by_digest = defaultdict(list)
            for root in observation["evidence"]:
                budget.charge(work=1)
                entry = admitted.get(root)
                if entry is None:
                    fail("unbound_artist_mix_source", "A selected mix evidence root is not admitted", root=root)
                for digest in _original_fields(entry):
                    if _digest(digest):
                        by_digest[digest].append(root)
            if observation["measurementProvenance"].get("sourceRoot") not in observation["evidence"]:
                fail("unbound_artist_mix_observation", "The actual mix measurement's source is outside the selected evidence")

            source = observation.get("source")
            if not isinstance(source, dict) or not isinstance(source.get("mix"), dict):
                fail("invalid_artist_mix_observation", "Mix fitting requires the actual decoded original media identity")
            mix, stems = source["mix"], source.get("stems")
            if not isinstance(stems, list) or not stems or any(not isinstance(stem, dict) for stem in stems):
                fail("invalid_artist_mix_observation", "A measured mix requires actual isolated stems")
            rate, frames, channels = mix.get("sampleRate"), mix.get("frames"), mix.get("channels")
            if any(type(value) is not int or value <= 0 for value in (frames, rate, channels)):
                fail("invalid_artist_mix_clock", "Original mix must retain its exact sample rate and frame extent")
            measurement = observation.get("measurement")
            if not isinstance(measurement, dict):
                fail("unqualified_artist_mix_measurement", "Only actual aligned PCM fits can inform an Artist gain")
            fit_frames, selection_frames = measurement.get("fitFrames"), measurement.get("selectionFrames")
            if (measurement.get("state") != "measured" or measurement.get("scope") != "aligned-original-mix-and-isolated-stems"
                    or measurement.get("sampleRate") != rate or type(fit_frames) is not int or type(selection_frames) is not int
                    or fit_frames <= 0 or selection_frames <= 0 or fit_frames + selection_frames > frames):
                fail("unqualified_artist_mix_measurement", "Only actual aligned PCM fits with disjoint held-out sample windows may inform a gain")
            after, before = (finite(measurement[name]) for name in ("selectionNormalizedRms", "baselineNormalizedRms"))
            if not 0 <= after < before or before - after < sample_margin:
                fail("unqualified_artist_mix_measurement", "Measured stem gains must improve the actual unit-gain mix on withheld PCM")
            window_totals = {"fit": 0, "selection": 0}
            past_end = 0
            windows = source.get("windows")
            if not isinstance(windows, list) or any(not isinstance(window, dict) for window in windows):
                fail("invalid_artist_mix_windows", "Gain calibration is missing its exact original time windows")
            for window in windows:
                budget.charge(work=1)
                start, end, kind = window.get("startSample"), window.get("endSample"), window.get("partition")
                if type(start) is not int or type(end) is not int or not past_end <= start < end <= frames or kind not in ("fit", "selection"):
                    fail("invalid_artist_mix_windows", "Gain calibration must retain disjoint exact original time windows")
                window_totals[kind] += end - start
                past_end = end
            if window_totals != {"fit": fit_frames, "selection": selection_frames}:
                fail("invalid_artist_mix_windows", "Recorded waveform results must cover the exact independently split sample intervals")

            def original(row):
                digest = row.get("sha256")
                if (not _digest(digest) or not by_digest[digest] or row.get("sampleRate") != rate or row.get("frames") != frames
                        or row.get("channels") != channels or row.get("startSample", 0) != 0):
                    fail("unbound_artist_mix_source", "A mix/stem digest or sample clock differs from selected actual original evidence")
                if source_split.setdefault(digest, partition) != partition:
                    fail("artist_evidence_leakage", "The same exact mix or stem original cannot cross partitions")
                return digest

            mix_digest = original(mix)
            own_roles = keyed(eras[era_id]["arrangement"]["roles"])
            by_role = {}
            seen_digests = set()
            for stem in stems:
                budget.charge(work=1)
                role = stem.get("role")
                digest = original(stem)
                if role not in own_roles or role in by_role or digest in seen_digests:
                    fail("unbound_artist_mix_role", "Each isolated component must bind one actual unique native role", role=role)
                by_role[role] = digest
                seen_digests.add(digest)

            gains = {}
            measured_gains = observation.get("gains")
            if not isinstance(measured_gains, list) or any(not isinstance(row, dict) for row in measured_gains):
                fail("invalid_artist_mix_gain", "Measured gains must address the actual isolated role observations")
            for row in measured_gains:
                budget.charge(work=1)
                role, gain = row.get("role"), finite(row["gain"])
                if role not in by_role or role in gains or gain < 0 or limits is not None and not limits[0] <= gain <= limits[1]:
                    fail("invalid_artist_mix_gain", "Measured gain must bind a unique admitted original role and declared linear gain range", role=role)
                gains[role] = gain
            if gains.keys() != by_role.keys():
                fail("invalid_artist_mix_gain", "Every measured component needs its actual fitted role gain")
            for role, gain in gains.items():
                key = (era_id, role)
                proposed = observations_by_key[key][partition][work]
                amount = 1024 + 8 * (len(era_id) + len(role) + len(work) + len(session)) + 128 * len(observation["evidence"])
                budget.charge(work=1, reserve=amount)
                reserved += amount
                proposed.append(gain)
                scope[key].append({"observation": observation["id"], "partition": partition, "work": work, "session": session,
                    "mixSha256": mix_digest, "stemSha256": by_role[role], "sampleRate": rate, "frames": frames,
                    "heldOutSampleRms": after, "unitGainSampleRms": before, "sourceRoots": list(observation["evidence"]),
                    "measurementProvenance": {name: observation["measurementProvenance"][name]
                        for name in ("sourceRoot", "nativeObject", "extractorRevision")}})

        updated = {}
        for (era_id, role), rows in sorted(observations_by_key.items()):
            source_chains = eras[era_id]["signalChains"]
            if (source_chains.get("schema") != "asterion.signal-chains/1" or type(source_chains.get("sampleRate")) is not int
                    or source_chains["sampleRate"] <= 0):
                fail("invalid_artist_mix_chain", "Learned gain requires the Artist's actual portable signal-chain contract", era=era_id)
            chain = source_chains["roles"].get(role)
            selected = _gain_stage(chain, stage_selection.get(role), role) if chain is not None else None
            if selected is None or len(rows["fit"]) < minimum_fit or len(rows["selection"]) < minimum_selection:
                continue
            authored = finite(chain[selected]["gain"])
            if authored < 0:
                # A nonnegative amplitude observation cannot authorize a
                # change to intentionally polarity-inverted signal treatment.
                continue
            budget.charge(work=sum(len(work) for group in rows.values() for work in group.values()) * 4)
            # Fixed robust estimator of a transferable work-level gain. The
            # independent selection work never contributes to this estimate.
            chosen = _median([_median(gains) for gains in rows["fit"].values()])
            baseline = _work_loss(authored, rows["selection"])
            improved = _work_loss(chosen, rows["selection"])
            if not improved + margin < baseline:
                continue
            if era_id not in updated:
                updated[era_id] = deepcopy(source_chains)
            effects = updated[era_id]["roles"][role]
            effects[selected]["gain"] = chosen
            updated[era_id].setdefault("mixAcquisition", {})[role] = {
                "schema": "asterion.artist-measured-gain-application/1", "stageIndex": selected,
                "gainUnit": "linear-amplitude", "priorGain": authored, "appliedGain": chosen,
                "heldOutWorkGainRms": improved, "priorHeldOutWorkGainRms": baseline,
                "fitWorks": sorted(rows["fit"]), "selectionWorks": sorted(rows["selection"]),
                "sourceMeasurements": scope[(era_id, role)], "preservedOtherStages": True,
                "independentRenderedProductionAcceptance": "pending"}
        return updated
    finally:
        budget.release(reserved)
