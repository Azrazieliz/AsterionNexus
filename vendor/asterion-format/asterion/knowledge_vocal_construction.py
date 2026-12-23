"""Bind actual E09 acoustic evidence and fitted state into an independent K01.

Construction proposals select retained observations; they cannot supply new
phone measurements, source bytes, speaker facts or a successful fit. The host
invokes the exact owned E09 fitter under the current evidence and work grant.
Returned sample bytes and coefficients become actual independently owned
Character resources. Missing suitable recordings preserve existing knowledge.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256

from .owned.contracts import OwnedFault, digest
from .knowledge_providers import fail, character_voice_contract
from .knowledge_vocal_acquisition import compile_vocal_identity
from .knowledge_vocal_nasal import nasal_resource_descriptor


def _observed_recording(record, observation_index, identity, roots, *, name, partition=None, channel=None, interval=None, all_records=None):
    native = record.get("native") or {}
    observations = native.get("observations", ())
    if type(observation_index) is not int or not 0 <= observation_index < len(observations):
        fail("unavailable_vocal_observation", "Vocal selection has no actual retained source observation")
    observation = observations[observation_index]
    observed = observation.get("native")
    evidence = observed.get("vocalEvidence") if isinstance(observed, dict) else None
    if not isinstance(evidence, dict) or observation.get("claimsCanonicalTruth") is not False \
            or observation.get("epistemic") != "owned-inferred-from-observed-source":
        fail("unavailable_vocal_observation", "Vocal fitting requires actual owned acoustic observations with explicit inferred status")
    attribution, alignment = evidence.get("attribution"), evidence.get("alignment")
    if not isinstance(attribution, dict) or not isinstance(alignment, dict) or attribution.get("canonicalIdentity") != identity:
        fail("unavailable_vocal_observation", "The observed recording has no supported attribution to this exact Character")
    if attribution.get("status") not in ("supported", "inferred") or not attribution.get("speaker") or not attribution.get("releaseScope"):
        fail("unavailable_vocal_observation", "The recording's speaker and release scope remain unresolved")
    if alignment.get("schema") != "asterion.aligned-vocal-evidence/1" or alignment.get("sourceSha256") != record["sha256"] \
            or type(alignment.get("sampleRate")) is not int or alignment["sampleRate"] <= 0 or not alignment.get("units"):
        fail("unavailable_vocal_observation", "The actual source lacks retained phonetic alignment on its original sample clock")
    if alignment.get("epistemic") not in ("inferred", "independently-observed") or "uncertainty" not in alignment:
        fail("unavailable_vocal_observation", "Acoustic alignment must retain its actual inference/evidence distinction")
    selection = observation.get("selection", {})
    source = observation.get("source", {})
    raw = native.get("nativeResource", {})
    handle, descriptor = raw.get("source"), raw.get("descriptor", {})
    if not isinstance(handle, dict) or descriptor.get("sha256") != record["sha256"] or source.get("sha256") != record["sha256"] \
            or source.get("handle") != handle or selection.get("coordinateSystem") != "original-source-index" \
            or selection.get("paddingIsObserved") is not False or selection.get("sampleRate") != alignment["sampleRate"]:
        fail("stale_receipt", "Vocal observations do not bind the exact retained original audio and selected clock")
    start, extent = selection.get("start"), selection.get("validExtent")
    if not isinstance(start, list) or not isinstance(extent, list) or len(start) != 2 or len(extent) != 2 \
            or any(type(value) is not int or value < 0 for value in start) or any(type(value) is not int or value <= 0 for value in extent):
        fail("unavailable_vocal_observation", "Vocal acquisition requires actual audio channel/sample observation extents")
    observed_channel = evidence.get("channel")
    if type(observed_channel) is not int or not start[0] <= observed_channel < start[0]+extent[0]:
        fail("unavailable_vocal_observation", "An attributed voice has no unambiguous actual observed source channel")
    if channel is not None and channel != observed_channel:
        fail("conflicting_vocal_selection", "A construction selector cannot change the measured speaker's source channel")
    units = alignment["units"]
    if not isinstance(units, list) or not units:
        fail("unavailable_vocal_observation", "No actual aligned phonetic units are retained in this recording window")
    required = {"symbol", "language", "features", "startSample", "endSample", "confidence", "effort", "register"}
    previous = start[1]
    for unit in units:
        if not isinstance(unit, dict) or not required <= unit.keys() or type(unit["startSample"]) is not int or type(unit["endSample"]) is not int \
                or not previous <= unit["startSample"] < unit["endSample"] <= start[1]+extent[1] \
                or type(unit["confidence"]) not in (int, float) or not 0 <= unit["confidence"] <= 1 \
                or type(unit["effort"]) not in (int,float) or not 0 <= unit["effort"] <= 1 \
                or any(not isinstance(unit[field],str) or not unit[field] for field in ("symbol","language","register")) \
                or not isinstance(unit["features"],(dict,list)) or not unit["features"]:
            fail("unavailable_vocal_observation", "Actual vocal phone observations are incomplete, overlapping or outside observed samples")
        previous = unit["endSample"]
    if interval is None:
        interval = [units[0]["startSample"], units[-1]["endSample"]]
    if not isinstance(interval, list) or len(interval) != 2 or any(type(value) is not int for value in interval) \
            or not start[1] <= interval[0] < interval[1] <= start[1]+extent[1]:
        fail("conflicting_vocal_selection", "A vocal sample cannot enlarge its actual observed source interval")
    selected_units = [unit for unit in units if interval[0] <= unit["startSample"] and unit["endSample"] <= interval[1]]
    if not selected_units:
        fail("unavailable_vocal_observation", "The selected recording window has no complete observed phonetic units")
    used = {record["root"]}
    for row in (attribution, alignment):
        if not isinstance(row.get("evidence"), list) or not row["evidence"] or not set(row["evidence"]) <= roots:
            fail("permission_denied", "Vocal attribution/alignment cannot introduce unadmitted evidence")
        used.update(row["evidence"])
    provenance = record.get("provenance")
    if not isinstance(provenance, dict) or any(not isinstance(provenance.get(key),str) or not provenance[key] for key in ("source_group","work_group")):
        fail("unavailable_vocal_observation", "Independent vocal fitting needs actual source/work provenance")
    if partition is not None and partition not in ("fit", "heldout"):
        fail("invalid_vocal_selection", "Actual vocal work partitions must distinguish fit and held-out evidence")
    selected_alignment = {**deepcopy(alignment), "units":deepcopy(selected_units)}
    selected_alignment.pop("nasalProbe",None)
    if attribution["status"]=="supported" and all_records is not None and evidence.get("nasalProbe") is not None:
        try:
            probe=nasal_resource_descriptor(record,evidence["nasalProbe"],all_records,roots)
        except OwnedFault as error:
            if error.code!="unavailable_nasal_probe":
                raise
        else:
            used.add(probe["sourceRoot"])
            selected_alignment.update(nasalProbe=deepcopy(probe),evidence=sorted(set(alignment["evidence"])|{probe["sourceRoot"]}))
    first, last = units.index(selected_units[0]), units.index(selected_units[-1])
    if first:
        selected_alignment["previousFeatures"] = deepcopy(units[first-1]["features"])
    if last+1<len(units):
        selected_alignment["nextFeatures"] = deepcopy(units[last+1]["features"])
    return {"name":name, "sourceRoot":record["root"], "sha256":record["sha256"], "resource":deepcopy(handle),
        "provenance":deepcopy(provenance), "attribution":deepcopy(attribution), "alignment":selected_alignment,
        "partition":partition, "channel":observed_channel, "sampleInterval":interval, "evidence":sorted(used)}


def _partitions(recordings, seed):
    """Split connected source/work groups without using their fit outcomes."""
    groups = []
    for recording in recordings:
        keys = {("sha256",recording["sha256"]), ("source",recording["provenance"]["source_group"]), ("work",recording["provenance"]["work_group"])}
        if probe:=recording["alignment"].get("nasalProbe"):
            keys.update({("sha256",probe["sha256"]),("source",probe["sourceGroup"]),("work",probe["sourceWork"])})
        connected = [index for index, group in enumerate(groups) if keys & group[0]]
        members = [recording]
        for index in reversed(connected):
            old_keys, old_members = groups.pop(index)
            keys.update(old_keys)
            members.extend(old_members)
        groups.append((keys,members))
    groups.sort(key=lambda group:digest({"seed":seed,"groups":sorted(group[0])}))
    for index, (_, members) in enumerate(groups):
        declared = {row["partition"] for row in members if row["partition"] is not None}
        if len(declared) > 1:
            fail("evidence_leakage", "Related source/work recordings cannot fit and independently evaluate the same vocal model")
        partition = next(iter(declared)) if declared else "heldout" if len(groups)>1 and index % 2 else "fit"
        for row in members:
            row["partition"] = partition
    return recordings


def _retained_sample_payload(assembly, descriptors, name, *, domain="character"):
    """Resolve the actual immutable sample, including its original file bytes pin.

    A retained selector is not a new sample. Recover its original record from
    the existing revision rather than assigning a second identity to the same
    acoustic observation every time the owner continues Character acquisition.
    """
    label = "voice/" + name
    descriptor = descriptors.get(label)
    retained = assembly.retained
    if isinstance(descriptor, dict) and "retainedObject" not in descriptor:
        return descriptor
    if retained is None:
        return None
    original_label = domain+"/" + label
    object_id = retained.identities.get(original_label)
    if object_id is None:
        return None
    # Ensure this is the predecessor's recorded voice sample role, not an
    # unrelated record selected via an arbitrary object identifier.
    role = retained.body.get("content", {}).get(domain+".voice.samples", [])
    if object_id not in role:
        return None
    selector = {"namespace": retained.handle.namespace,
                "revision": retained.handle.revision, "object": object_id}
    if descriptor is not None:
        retained.descriptor(descriptor)
        if descriptor.get("retainedObject") != selector:
            return None
    payload = retained.read("objects", object_id).get("payload", {})
    if not isinstance(payload, dict):
        return None
    return payload


def _sample_pin(payload):
    # Compare exact encoded bytes and original observed attribution/window;
    # identical audio from a different source is not equivalent provenance.
    if not isinstance(payload, dict) or not all(key in payload for key in ("sha256","mime","source","attribution","evidence")):
        return None
    return digest({"sha256":payload["sha256"], "mime":payload["mime"], "source":payload["source"],
                   "attribution":payload["attribution"], "evidence":sorted(set(payload["evidence"]))})


def _reuse_sample(assembly, descriptors, name, sample, *, domain="character"):
    payload = _retained_sample_payload(assembly, descriptors, name,domain=domain)
    if _sample_pin(payload) != _sample_pin(sample):
        return False
    label = "voice/" + name
    if label not in descriptors:
        retained = assembly.retained
        descriptors[label] = {"retainedObject": {
            "namespace": retained.handle.namespace, "revision": retained.handle.revision,
            "object": retained.identities[domain+"/" + label]}}
    return True


def acquire_character_voice(provider, assembly, voice, descriptors, item, evidence, context, budget, *, domain="character"):
    """Continue one Character using only actually observed source selectors."""
    result = deepcopy(voice)
    acquisition = result.get("acquisition", {})
    if not isinstance(acquisition,dict):
        fail("invalid_vocal_selection", "Vocal acquisition must identify actual retained recording selectors")
    selectors = acquisition.get("recordings")
    explicit = selectors is not None
    if not explicit and result.get("samples") and result.get("identityOperation"):
        return result
    if explicit and (not isinstance(selectors, list) or any(not isinstance(row, dict) for row in selectors)):
        fail("invalid_vocal_selection", "Vocal acquisition selectors must be actual source observation selections")
    records = {record["root"]:record for record in evidence}
    recordings, absent = [], []
    if not explicit:
        selectors = [{"sourceRoot":root,"observation":index,"name":"acquired-"+digest([root,index])[:24]}
            for root,record in sorted(records.items()) for index,observation in enumerate((record.get("native") or {}).get("observations", ()))
            if isinstance(observation.get("native"), dict) and observation["native"].get("vocalEvidence") is not None]
    roots = set(item.evidence_roots)
    for selector in selectors:
        budget.charge(work=1)
        if set(selector)-{"name","sourceRoot","observation","partition","channel","sampleInterval"} or not isinstance(selector.get("name"), str) or not selector["name"]:
            fail("invalid_vocal_selection", "Vocal proposals select original observation records; they cannot supply new measurements")
        root = selector.get("sourceRoot")
        if root not in roots or root not in records:
            fail("permission_denied", "Vocal recording selection is outside admitted original evidence")
        try:
            recording = _observed_recording(records[root], selector.get("observation"), item.identity, roots, name=selector["name"],
                partition=selector.get("partition"), channel=selector.get("channel"), interval=selector.get("sampleInterval"),all_records=records)
        except OwnedFault as error:
            if error.code != "unavailable_vocal_observation":
                raise
            absent.append({"sourceRoot":root,"observation":selector.get("observation"),"reason":str(error),"state":error.code})
            continue
        recordings.append(recording)
    if len({row["name"] for row in recordings}) != len(recordings):
        fail("identity_collision", "Distinct acquired recording windows need distinct retained sample names")
    if not recordings or provider.vocal_acquirer is None:
        result["acquisitionStatus"] = {"state":"missing-suitable-recordings" if not recordings else "unavailable-owned-vocal-acquisition",
            "observations":absent,"evidence":sorted({root for row in recordings for root in row["evidence"]}), "canonicalFactsAdded":False}
        return result
    request = {"canonicalIdentity":item.identity,"recordings":_partitions(recordings,item.seed),"seed":item.seed}
    try:
        acquired = provider.vocal_acquirer(item, context, request, budget)
    except OwnedFault as error:
        if error.code not in ("unavailable_owned_vocal_acquisition", "ambiguous_owned_vocal_acquisition"):
            raise
        result["acquisitionStatus"] = {"state":error.code,"reason":str(error),"observations":absent,"canonicalFactsAdded":False}
        return result
    receipt = acquired.get("_nativeAcquisitionReceipt")
    expected_roots = {root for row in recordings for root in row["evidence"]}
    if not isinstance(receipt, dict) or receipt.get("kind") != "owned-vocal-acquisition" or receipt.get("canonicalIdentity") != item.identity \
            or receipt.get("revision") != acquired.get("sourceRevision") or set(receipt.get("evidence", ())) != expected_roots \
            or not receipt.get("receipt") or acquired.get("canonicalWrite") is not False:
        fail("invalid_vocal_result", "Acquired identity state lacks its actual same-context native fitting receipt")
    names = {row["name"]:row for row in recordings}
    samples = acquired.get("samples")
    if not isinstance(samples,list) or len(samples) != len(names) or {row.get("name") for row in samples} != set(names):
        fail("invalid_vocal_result", "Acquisition lost an attributed recording or introduced an unobserved one")
    result["samples"] = list(result.get("samples", ()))
    reused, added = [], []
    prior_pins = {}
    for prior in result["samples"]:
        budget.charge(work=1)
        pin = _sample_pin(_retained_sample_payload(assembly, descriptors, prior,domain=domain))
        if pin is not None:
            prior_pins.setdefault(pin, prior)
    for sample in samples:
        name, original = sample["name"], names[sample["name"]]
        raw = sample["bytes"]
        raw = raw["nativeBytes"] if isinstance(raw,dict) and set(raw)=={"nativeBytes"} else raw
        if not isinstance(raw,list) or any(type(value) is not int or not 0<=value<=255 for value in raw):
            fail("invalid_vocal_result", "An attributed voice sample must retain actual native encoded bytes")
        budget.charge(work=len(raw), reserve=len(raw))
        try:
            actual_hash = sha256(bytes(raw)).hexdigest()
        finally:
            budget.release(len(raw))
        if actual_hash != sample.get("sha256") or sample.get("mime") != "audio/wav" \
                or sample.get("attribution") != original["attribution"] or set(sample.get("evidence",())) != set(original["evidence"]) \
                or sample.get("source",{}).get("sha256") != original["sha256"] or sample["source"].get("interval") != original["sampleInterval"]:
            fail("invalid_vocal_result", "Playable sample bytes or provenance differ from their actual acoustic acquisition")
        # Reopening an already acquired source must not duplicate the pack.
        # When a label has been used for more than one observation, inspect
        # retained alternatives for an exact byte-and-provenance match.
        pin = _sample_pin(sample)
        exact = prior_pins.get(pin)
        if exact is not None and _reuse_sample(assembly, descriptors, exact, sample,domain=domain):
            reused.append(exact)
            continue
        label = "voice/"+name
        if label in descriptors or name in result["samples"] or _retained_sample_payload(assembly, descriptors, name,domain=domain) is not None:
            # Distinct recordings of the same Character keep separate native
            # identities, even when their audio bytes happen to be identical.
            # The source interval and independent attribution disambiguate them.
            name += "-" + pin[:24]
            label = "voice/"+name
        if label in descriptors or name in result["samples"] or _retained_sample_payload(assembly, descriptors, name,domain=domain) is not None:
            fail("identity_collision", "Acquisition cannot overwrite a retained independent voice sample")
        descriptors[label] = {"bytesData":raw,"sha256":sample["sha256"],"mime":sample["mime"],"evidence":sample["evidence"],
            "attribution":sample["attribution"],"source":sample["source"],"title":name,
            "provenance":{"acquisition":deepcopy(receipt),"derivation":sample["derivation"],"original":original["provenance"]}}
        result["samples"].append(name)
        added.append(name)
        prior_pins[pin] = name
    model = acquired.get("identityModel")
    if model is not None:
        if acquired.get("state") != "fitted-unaccepted-native-identity" or acquired.get("acquisitionPerformed") is not True \
                or model.get("canonicalIdentity") != item.identity or model.get("acquisition",{}).get("sourceRevision") != acquired["sourceRevision"] \
                or set(model["acquisition"].get("evidence",())) != expected_roots:
            fail("invalid_vocal_result", "Vocal coefficients cannot be detached from actual same-identity recorded evidence")
        old = result.get("identityOperation")
        if old is not None and not assembly.has_operation(old):
            fail("unavailable_retained_voice", "Vocal enrichment cannot erase an unbound previously acquired identity")
        name = domain+".voice.acquired-"+digest(model)[:24]
        if name == old and result.get("nativeIdentityModel") == model:
            # Exact reacquisition already owns this operation. Retaining it is
            # preferable to installing the identical closure with itself as a
            # fallback dependency, which creates a collision/cycle.
            operation = assembly.operation(old)
        else:
            operation = assembly.program(name, compile_vocal_identity(model, fallback_operation=assembly.operation(old) if old else None),
                character_voice_contract(), dependencies=[assembly.operation(old)] if old else [])
        result["identityOperation"] = name
        result["mechanisms"] = list(dict.fromkeys([*result.get("mechanisms",()),name]))
        result["nativeIdentityModel"] = model
        result["acquiredIdentityOperation"] = operation
    result.pop("state", None)
    result["evidence"] = sorted(set(result.get("evidence",())) | expected_roots)
    prior_coverage = deepcopy(result.get("coverage"))
    result["coverage"] = acquired["coverage"]
    if prior_coverage is not None and result.get("nativeIdentityModel") and result.get("mechanisms"):
        result["retainedVocalCoverage"] = prior_coverage
    result["acquisitionStatus"] = {"state":acquired["state"],"receipt":receipt,"unsupportedObservations":absent,
        "retainedSamplesReused":reused,"newSampleIdentities":added,
        "independentIdentityAndIntelligibilityAcceptance":"required","canonicalFactsAdded":False}
    result["acquisitionMeasurements"] = acquired["measurements"]
    result["acquisitionUncertainty"] = acquired["uncertainty"]
    assembly.uncertainty.extend(deepcopy(acquired["uncertainty"]))
    return result
