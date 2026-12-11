"""Operator-side transport of a genuine Files lowering into Nexus.

Import from a trusted host with the exact vendor/asterion-format checkout on
its isolated import path. There is deliberately no CLI that imports executable
callables or grants from an untrusted document. No file is staged, opened as
intelligence, signed as a package, acquired, trained, or published here.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
import json
import os
from pathlib import Path
import stat
from types import SimpleNamespace


def _candidate(item, evidence, resolver, budget, registry, selector):
    from asterion.knowledge_providers import AcquiredModelResolver, FileEvidenceResolver, KnowledgeProvider
    from asterion.owned import initial_seed as seeds
    from asterion.owned.contracts import Architecture, digest
    from asterion.owned.executable_providers import ExecutableNativeConstructor

    if type(evidence) is not FileEvidenceResolver or item.derivative not in seeds.INITIAL_SEED_ORDER:
        raise ValueError("The authorized ordinary evidence resolver and one exact initial profile are required")
    if item.derivative.startswith("K"):
        if selector is not None:
            raise ValueError("Knowledge requires direct authoring, never an executable substitute")
        candidate = KnowledgeProvider(item.derivative, evidence, resolver=deepcopy(resolver),
            model_resolver=seeds._initial_knowledge_resolver(registry)).construct(item, None, budget)
        native = candidate["native"]
        specialists = {}
        for descriptor in native.get("owned_models", ()):
            revision = descriptor["revision"]
            if descriptor["profile"] not in seeds.INITIAL_SEED_ORDER[7:-1] or not seeds.pin(revision):
                raise ValueError("No initial Knowledge may require an existing Creator")
            for name in seeds._initial_primary_operations({"native_entries": descriptor["entries"]}):
                if name in specialists:
                    raise ValueError("Ambiguous specialist identity")
                specialists[name] = revision
        if "initialOwnedSpecialists" in native["data"]:
            raise ValueError("Specialist lineage is writer-owned")
        if specialists:
            native["data"]["initialOwnedSpecialists"] = specialists
        return candidate
    if type(registry) is not AcquiredModelResolver:
        raise ValueError("An independently acquired and authorized model registry is required")
    found = registry.initial_executable(seeds._primary_selector(selector), item, budget)
    spec = Architecture.from_record(found["architecture"])
    native = ExecutableNativeConstructor(resolver=deepcopy(resolver), evidence_resolver=evidence)(
        item, SimpleNamespace(spec=spec), None, budget)
    tokenizer = seeds._initial_executable_tokenizer(native, found["registeredTokenizer"], spec.vocabulary, budget)
    seeds._verify_primary_declarations(native, selector, found["registeredTokenizer"], budget)
    if "initialOwnedAcquisition" in native["data"]:
        raise ValueError("Executable lineage is writer-owned")
    native["data"]["initialOwnedAcquisition"] = {
        "profile": item.derivative, "modelRevision": found["revision"], "selectorDigest": digest(selector),
        "tokenizerRevision": tokenizer, "qualityAccepted": False,
        "primaryOperations": seeds._initial_primary_operations(native),
    }
    return {"derivative": item.derivative, "native": native, "owned_model": found["owned_model"],
            "owned_model_revision": found["revision"], "evidence": list(item.evidence_roots),
            "status": "trained_candidate", "uncertainty": native.get("uncertainty", [])}


def _pack_span(row, stream, budget, remaining, permitted_files):
    from asterion.owned.conformance import reserved
    from asterion.owned.initial_seed import open_regular, stamp
    from asterion.owned.package import construct_digest

    if ("path" in row) == ("bytes" in row):
        raise ValueError("Exactly one concrete source per span is required")
    source = "path" in row
    length = row.get("length") if source else len(row["bytes"])
    if type(length) is not int or not 0 < length <= remaining:
        raise ValueError("Empty, unbounded or excessive source span")
    kind = row["kind"]
    if type(kind) is not int or not 1 <= kind <= 65535:
        raise ValueError("Chunk kind")
    with reserved(budget, 2 * length + 4096):
        budget.charge(work=length * 3, output=length)
        if source:
            path = Path(row["path"])
            offset = row.get("offset", 0)
            if path not in permitted_files or path.resolve(strict=True) != path or type(offset) is not int or offset < 0:
                raise ValueError("The operator did not independently admit this exact source")
            with open_regular(path) as handle:
                before = os.fstat(handle.fileno())
                if not stat.S_ISREG(before.st_mode) or offset + length > before.st_size:
                    raise ValueError("Incomplete original span")
                handle.seek(offset)
                data = handle.read(length)
                if len(data) != length or stamp(before) != stamp(os.fstat(handle.fileno())):
                    raise ValueError("Original changed")
        else:
            data = bytes(row["bytes"])
        exact = sha256(data).hexdigest()
        native = construct_digest(kind, data)
        if exact != row["expectedSha256"] or row.get("expectedDigest", native) != native:
            raise ValueError("Original chunk no longer matches the authorized lowering")
        base = stream.tell()
        if stream.write(data) != length:
            raise OSError("Short chunk-pack write")
        return {"kind": kind, "offset": base, "length": length, "expectedSha256": exact, "expectedDigest": native}


def _private_output(path):
    return os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600), "wb")


def prepare(item, evidence, materializer, *, resolver, maximum_signed_bytes, maximum_source_bytes,
            open_options, phase_grants, budget, permitted_files, output_directory, sign_operator,
            model_registry=None, acquired_model=None, pre_creator=None):
    """Create a raw signed plan and its contiguous binary image, not a .asterion.

    sign_operator is the trusted operator's detached SHA-256/ECDSA P-256
    signing function: raw plan bytes in, DER signature bytes out. No package
    key is needed. Return pins and observed sizes, never issue an owner grant.
    """
    from asterion.owned import initial_seed as seeds

    seeds._validate_scope(item, materializer, maximum_signed_bytes, open_options, phase_grants)
    if type(maximum_source_bytes) is not int or not 0 < maximum_source_bytes < 1 << 63:
        raise ValueError("Independent positive source-pack ceiling required")
    if materializer.budget is not None and materializer.budget is not budget:
        raise ValueError("Cannot switch a live materializer's budget")
    epoch = materializer.publication["authorityEpoch"]
    if type(epoch) is not int or not 0 <= epoch < 1 << 63:
        raise ValueError("Exact owner epoch required")
    permitted = frozenset(Path(value).resolve(strict=True) for value in permitted_files)
    if item.derivative == "E09":
        if type(pre_creator) is not str:
            raise ValueError("Obtain the sealed standalone K06 observation before preparing first Creator")
        observation = json.loads(pre_creator)
        if (observation.get("schema") != "nexus.pre-creator-observation/1"
                or observation.get("creatorNamespace") != item.authority
                or observation.get("seed", {}).get("profile") != "K06"
                or not observation.get("seedObservation", {}).get("instruments")):
            raise ValueError("The measurement is not the pre-Creator K06 observation")
    elif pre_creator is not None:
        raise ValueError("A pre-Creator observation is specific to E09")
    candidate = _candidate(item, evidence, resolver, budget, model_registry, acquired_model)
    prepared = materializer.stage(item, candidate, {}, budget)
    request = prepared["request"]
    if (not prepared.get("materialized_closure") or request.get("expectedRevision") is not None
            or request.get("validationReceipts") or request.get("dependencies")
            or request["namespace"] != item.authority or request["profile"] != item.derivative):
        raise ValueError("Only a self-contained original lowering with no imported acceptance is admitted")
    plan = {name: request[name] for name in ("profile", "namespace", "records", "exports", "ownedRoots",
                                             "evidenceRoots", "dependencies", "discovery")}
    plan.update(schema="nexus.first-file-plan/1", authorityEpoch=epoch, chunks=[])
    if item.derivative == "E09":
        plan["seedObservationSha256"] = sha256(pre_creator.encode("utf-8")).hexdigest()
    directory = Path(output_directory).absolute()
    if directory.parent.resolve(strict=True) != directory.parent:
        raise ValueError("Choose an exact private operator destination")
    directory.mkdir(mode=0o700, exist_ok=False)
    # Create-only private directory. A failure never replaces an earlier
    # transport; no plan is committed until all original spans are synced.
    with _private_output(directory / "originals.bin") as image:
        for row in request["chunks"]:
            if len(plan["chunks"]) >= 100000:
                raise ValueError("First-file control span limit exceeded")
            plan["chunks"].append(_pack_span(row, image, budget, maximum_source_bytes - image.tell(), permitted))
        source_bytes = image.tell()
        if not source_bytes:
            raise ValueError("No actual first-file mechanism bodies")
        image.flush()
        os.fsync(image.fileno())
    plan_hash = sha256()
    raw = bytearray()
    for part in json.JSONEncoder(ensure_ascii=False, separators=(",", ":"), allow_nan=False).iterencode(plan):
        text = part.encode("utf-8")
        if len(raw) + len(text) > 6 << 20:
            raise ValueError("Lowered control exceeds the Android first-file envelope bound")
        budget.charge(work=len(text), output=len(text))
        plan_hash.update(text)
        raw.extend(text)
    signature = sign_operator(bytes(raw))
    if type(signature) is not bytes or not 8 <= len(signature) <= 72:
        raise ValueError("A real detached P-256 DER signature is required")
    with _private_output(directory / "lowering.json") as control:
        if control.write(raw) != len(raw):
            raise OSError("Incomplete plan")
        control.flush()
        os.fsync(control.fileno())
    return {"namespace": item.authority, "profile": item.derivative, "planSha256": plan_hash.hexdigest(),
            "signatureDerHex": signature.hex(), "authorityEpoch": epoch, "sourceBytes": source_bytes}


def measure_before_creator(item, seed_row, seed_path, *, creator_namespace, frozen, task,
                           seed_session, instruments, budget, maximum_signed_bytes, open_options,
                           phase_grants, sign_checker, authorities=None, scratch_root=None):
    """Protected checker only. Observe the exact exported K06, not a self-score.

    seed_session(file) opens the separately authorized, frozen two-file trial
    using the exact ExperimentFile handed in. sign_checker receives only the
    exact observed evidence envelope. No final E09 or final proof is needed.
    """
    from asterion.owned import initial_seed as seeds
    from asterion.owned.d23_ordered_bootstrap import measure_seed_before_e09

    if (not {"product_execution", "independent_evaluation"} <= set(phase_grants)
            or type(item) is not seeds.WorkItem or item.derivative != "K06" or item.mode != "original"
            or item.expected_revision is not None or not creator_namespace or item.authority == creator_namespace
            or not open_options.get("trustedKeys") or not set(open_options) <= {"trustedKeys", "revokedKeys", "minimumEpochs"}
            or type(maximum_signed_bytes) is not int or maximum_signed_bytes <= 0):
        raise ValueError("Independent pre-Creator K06 execution and observation grants are required")
    if (set(seed_row) != {"profile", "namespace", "revision", "manifestChunk", "candidateSha256", "closureDigest"}
            or seed_row["profile"] != "K06" or seed_row["namespace"] != item.authority
            or not all(seeds.pin(seed_row[key]) for key in seeds._INITIAL_BASELINE_PINS)):
        raise ValueError("Exact immutable first-edition K06 roster row required")
    path = Path(seed_path).resolve(strict=True)
    closure = seeds._inspect_initial_seed(path, item, seed_row, maximum_signed_bytes, open_options, budget)
    if closure["closureDigest"] != seed_row["closureDigest"]:
        raise ValueError("K06 closure differs from the preserved first edition")
    file = seeds.ExperimentFile(path, item.authority, seed_row["revision"], "K06", deepcopy(open_options),
                                preserved_baseline_sha256=seed_row["candidateSha256"])
    with seed_session(file) as session:
        measurement = measure_seed_before_e09(SimpleNamespace(file=file, closure=closure),
            frozen=frozen, task=task, session=session, instruments=instruments, budget=budget,
            authorities=authorities, scratch_root=scratch_root)
    signed = json.dumps({"schema": "nexus.pre-creator-observation/1", "creatorNamespace": creator_namespace,
                         "seed": seed_row, "seedObservation": measurement},
                        ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    wire = signed.encode("utf-8")
    if len(wire) > 96 << 10:
        raise ValueError("Pre-Creator observation exceeds the protected transfer bound")
    budget.charge(work=len(wire), output=len(wire))
    signature = sign_checker(wire)
    if type(signature) is not bytes or not 8 <= len(signature) <= 72:
        raise ValueError("A detached signature from the independent checker is required")
    return {"signed": signed, "signatureDerHex": signature.hex()}
