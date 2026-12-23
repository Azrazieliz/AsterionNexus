"""Ordinary first-generation materialization without a running File Creator.

Authoring and acquisition are separate. This adapter can lower supplied,
authored mechanisms and already acquired exact bundles, but never initializes
parameters, runs a curriculum, makes a final publication or accepts quality.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
import os
from pathlib import Path
import stat
from types import SimpleNamespace
from uuid import UUID

from .conformance import reserved
from .contracts import Architecture, OwnedFault, digest
from .creator import WorkItem
from .independent_package import IndependentPackageReader, Limits, chunk_ref, expect, uint
from .native_experiments import ExperimentFile
from .package import OwnedNeutralMaterializer


def fail(message):
    raise OwnedFault("invalid_initial_seed", message)


def pin(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def stamp(row):
    return row.st_dev, row.st_ino, row.st_size, row.st_mtime_ns, row.st_ctime_ns


def open_regular(path):
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
    return os.fdopen(fd, "rb", buffering=0)


@dataclass(frozen=True)
class PreparedInitialSeed:
    file: ExperimentFile
    candidate: dict
    candidate_digest: str
    closure: dict


def _validate_scope(item, materializer, maximum_signed_bytes, open_options, phase_grants):
    if not {"private_fixture_construction", "product_execution", "independent_evaluation"} <= set(phase_grants):
        raise OwnedFault("execution_not_authorized", "Private initial seed materialization requires separate authorization")
    if (type(item) is not WorkItem or item.mode != "original" or item.expected_revision is not None
            or type(materializer) is not OwnedNeutralMaterializer or materializer.session is not None
            or materializer.namespace != item.authority
            or materializer.registration is not None or materializer.checkpoint is not None
            or materializer.association_committer is not None or not materializer.publication.get("stagingPath")
            or type(maximum_signed_bytes) is not int or maximum_signed_bytes <= 0
            or not isinstance(open_options, dict) or not open_options.get("trustedKeys")
            or any(open_options.get(k) for k in ("inspectUntrusted", "construct", "edit", "dependencies",
                                                   "publication", "signingKeyFile", "taskRuntime"))):
        fail("Exact new ordinary file, private neutral writer and independently read-only authority required")


def _initial_primary_operations(native):
    entries = native.get("native_entries")
    if type(entries) is not list or not entries or any(type(row) is not dict for row in entries):
        fail("The initial executable must name its actual lowered primary operations")
    names = [entry.get("operation") for entry in entries]
    if (any(type(name) is not str or not 0 < len(name) <= 4096 for name in names)
            or len(set(names)) != len(names)):
        fail("The initial executable has absent or repeated primary operations")
    return sorted(names)


def _same_initial_parameter(left, right, budget):
    extent = uint(left.field("bytes"))
    sha = expect(left.field("sha256"), "text")
    dtype = expect(left.field("dtype"), "text")
    shape = expect(left.field("shape"), "array")
    expected_shape = expect(right.field("shape"), "array")
    spans = expect(left.field("chunks"), "array")
    expected_spans = expect(right.field("chunks"), "array")
    budget.charge(work=len(shape) + len(spans) + 1)
    if (not extent or extent != uint(right.field("bytes")) or not pin(sha)
            or sha != expect(right.field("sha256"), "text") or dtype != "<f4"
            or dtype != expect(right.field("dtype"), "text") or len(shape) != len(expected_shape)
            or not spans or len(spans) != len(expected_spans)):
        return False
    elements = 1
    for axis, expected in zip(shape, expected_shape):
        width = uint(axis)
        if not width or width != uint(expected) or elements > extent // (4 * width):
            return False
        elements *= width
    if extent != elements * 4:
        return False
    covered = 0
    for actual, expected in zip(spans, expected_spans):
        reference = chunk_ref(actual)
        _, kind, length = reference
        if reference != chunk_ref(expected) or kind != 6 or not length:
            return False
        covered += length
    return covered == extent


def _initial_program_parameters(program, parameters, budget):
    # The existing lowerers put parameter tables at the program root or
    # inside the concrete decoder/encoder/flow entry, never in user metadata.
    fields = expect(program, "map")
    budget.charge(work=len(fields))
    children = tuple(value for key, value in fields if expect(key, "text") in (
        "forward", "encoder", "field"))
    actual = set()
    for part in (program, *children):
        for top_key, table in expect(part, "map"):
            if expect(top_key, "text") != "parameters":
                continue
            for _, row in expect(table, "map"):
                name = expect(row.field("owned_name"), "text")
                if name not in parameters or not _same_initial_parameter(row, parameters[name], budget):
                    fail("Initial executable program substitutes an acquired parameter or its byte spans")
                actual.add(name)
    return actual


def _verify_initial_learned_route(reader, identity, revision, budget):
    budget.charge(work=1)
    with reader.semantic_record("mechanisms", identity) as mechanism:
        if mechanism is None or expect(mechanism.field("type"), "text") != "owned:learned-closure":
            fail("Initial owned operation is not an actual learned mechanism")
        body = mechanism.field("payload")
        if (expect(body.field("nativeModelRevision"), "text") != revision
                or expect(body.field("acquisitionState"), "text") not in {"trained_candidate", "accepted"}
                or expect(body.field("origin"), "text") != "asterion-developed"
                or not expect(body.field("evidence"), "array")):
            fail("Initial owned mechanism lacks its exact acquired source and evidence")
        history = expect(body.field("parameterAcquisition"), "map")
        descriptors = expect(body.field("parameters"), "map")
        with reserved(budget, (len(history) + len(descriptors) + 1) * 512):
            parameters = {expect(key, "text"): value for key, value in descriptors}
            acquired = set()
            for key, value in history:
                budget.charge(work=1)
                parameter = expect(key, "text")
                if (parameter not in parameters or not uint(value.field("updates"))
                        or not expect(value.field("evidence"), "array")
                        or not expect(value.field("objectives"), "array")):
                    fail("Initial owned inference parameter has no real acquisition evidence")
                acquired.add(parameter)
            program_id = expect(body.field("program"), "text")
            with reader.semantic_record("objects", program_id) as program:
                if program is None or expect(program.field("type"), "text") not in {
                        "owned:sequence-program", "owned:tensor-program"}:
                    fail("Initial owned operation lacks its actual owned inference program")
                actual = _initial_program_parameters(program.field("payload"), parameters, budget)
            if actual != acquired:
                fail("Initial owned acquired parameter evidence differs from its actual inference program")
            return bool(actual)


# Ordinary direct-authoring entry guaranteed by each Knowledge builder. This
# is a structural witness, not a substitute for actually calling the file.
_INITIAL_KNOWLEDGE_ENTRY = {
    "K01": "character.correspondence", "K02": "methodology.produce",
    "K03": "theme.construct", "K04": "style.apply", "K05": "artist.develop",
    "K06": "motion.evaluate", "K07": "taxonomy.traverse",
}


def _verify_initial_knowledge(reader, profile, profile_object, budget, expected_specialists):
    name = _INITIAL_KNOWLEDGE_ENTRY[profile]
    with reader.semantic_record("objects", profile_object) as root:
        if root is None or expect(root.field("type"), "text") != "asterion:profile":
            fail("Initial Knowledge requires the actual signed profile object")
        payload = root.field("payload")
        data = payload.field("data")
        if not expect(data.field(name.partition(".")[0]), "map"):
            fail("Initial Knowledge has no native domain content")
        operations = payload.field("operations")
        identity = expect(operations.field(name), "text")
        export = reader.selected.info["exports"].get(name)
        if export is None or identity != f"{UUID(bytes=export[0][:16])}:{UUID(bytes=export[0][16:])}":
            fail("Initial Knowledge domain operation differs from its signed public export")
        with reader.semantic_record("mechanisms", identity) as mechanism:
            if mechanism is None or expect(mechanism.field("type"), "text") != "owned:knowledge-closure":
                fail("Initial Knowledge domain operation lacks its file-owned mechanism")
            body = mechanism.field("payload")
            chunk, kind, size = chunk_ref(body.field("body"))
            if (expect(body.field("contract").field("id"), "text") != f"asterion.{name}/1"
                    or expect(body.field("origin"), "text") != "asterion-developed"
                    or expect(body.field("abi"), "text") != "asterion.native/1"
                    or kind != 6 or not size):
                fail("Initial Knowledge has no operative body for the requested native contract")
            with reader.chunk(chunk) as actual:
                budget.charge(work=len(actual.data))
                if (actual.kind != kind or len(actual.data) != size
                        or sha256(actual.data).hexdigest() != expect(body.field("bodySha256"), "text")):
                    fail("Initial Knowledge dispatch bytes differ from the actual signed mechanism")
            with reader.semantic_record("objects", expect(body.field("program"), "text")) as program:
                if (program is None or expect(program.field("type"), "text") != "owned:native-program"
                        or expect(program.field("payload").field("schema"), "text") != "asterion.program/1"
                        or not expect(program.field("payload").field("body"), "map")):
                    fail("Initial Knowledge has no actual domain program")
        rows = next((expect(value, "map") for key, value in expect(data, "map")
                     if expect(key, "text") == "initialOwnedSpecialists"), ())
        with reserved(budget, (len(rows) + 1) * 512):
            budget.charge(work=(len(rows) + 1) * (1 + len(expect(operations, "map"))))
            declared = {expect(key, "text"): expect(value, "text") for key, value in rows}
            if expected_specialists is not None and declared != expected_specialists:
                fail("The signed Knowledge operations differ from the selected acquired specialists")
            weighted, seen = set(), set()
            for operation, revision in declared.items():
                target = expect(operations.field(operation), "text")
                if not pin(revision) or target in seen:
                    fail("Initial Knowledge specialist identity or acquired revision is not exact")
                seen.add(target)
                if _verify_initial_learned_route(reader, target, revision, budget):
                    weighted.add(revision)
            if set(declared.values()) != weighted:
                fail("Each initial Knowledge specialist needs actual acquired inference parameters")
            return {"domainOperation": name, "specialistOperations": len(declared),
                    "weightedSpecialists": len(weighted), "qualityAccepted": False}


def _verify_initial_executable(reader, profile, profile_object, budget, expected_model):
    with reader.semantic_record("objects", profile_object) as root:
        if root is None or expect(root.field("type"), "text") != "asterion:profile":
            fail("Initial executable's signed profile export is not its actual profile object")
        payload = root.field("payload")
        bound = payload.field("data").field("initialOwnedAcquisition")
        revision = expect(bound.field("modelRevision"), "text")
        selector = expect(bound.field("selectorDigest"), "text")
        if (expect(bound.field("profile"), "text") != profile or not pin(revision)
                or expected_model is not None and (revision, selector) != expected_model
                or not pin(selector)
                or expect(bound.field("qualityAccepted"), "bool") is not False):
            fail("Initial executable differs from its admitted acquired model or claims unobserved quality")
        enrolled = expect(bound.field("primaryOperations"), "array")
        operations = expect(payload.field("operations"), "map")
        with reserved(budget, (len(enrolled) + len(operations) + 1) * 256):
            names = [expect(name, "text") for name in enrolled]
            routes = {expect(name, "text"): expect(identity, "text") for name, identity in operations}
            budget.charge(work=len(names) + len(routes))
            if not names or names != sorted(set(names)) or any(name not in routes for name in names):
                fail("Initial executable primary operations are absent from its actual signed profile")
            if len({routes[name] for name in names}) != len(names):
                fail("Initial executable primary operations cannot share a substituted mechanism")
            weighted = 0
            for name in names:
                weighted += _verify_initial_learned_route(reader, routes[name], revision, budget)
            if not weighted:
                fail("Initial executable has no operative owned inference parameters")
            return {"modelRevision": revision, "checkedPrimaryOperations": len(names),
                    "weightedPrimaryOperations": weighted, "qualityAccepted": False}


def _inspect_initial_seed(path, item, signed, maximum_signed_bytes, open_options, budget, *,
                          expected_model=None, expected_specialists=None):
    with open_regular(path) as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= maximum_signed_bytes:
            fail("Signed initial seed exceeds its ordinary private file extent")
        with reserved(budget, min(before.st_size, 1 << 20) + 1):
            fingerprint, remaining = sha256(), before.st_size
            while remaining:
                amount = min(remaining, 1 << 20)
                budget.charge(work=amount)
                raw = stream.read(amount)
                if len(raw) != amount:
                    fail("Signed initial seed ended before its declared extent")
                remaining -= amount
                fingerprint.update(raw)
                del raw
            if stream.read(1) or stamp(before) != stamp(os.fstat(stream.fileno())) or fingerprint.hexdigest() != signed["candidateSha256"]:
                fail("Signed initial seed changed or differs from its exact whole-file digest")
        limits = Limits(read_bytes=maximum_signed_bytes * 4, closure_bytes=maximum_signed_bytes)
        with IndependentPackageReader(stream, budget, limits=limits, revision=signed["revision"],
                trusted_keys=open_options["trustedKeys"], revoked_keys=open_options.get("revokedKeys", ()),
                minimum_epoch=open_options.get("minimumEpochs", {})) as reader:
            header = reader.report()
            # A complete immutable checkpoint is not necessarily a first
            # revision. Reject both a later physical commit and a rewrapped
            # revision declaring logical ancestry, even if its digest and
            # complete signed closure match the supplied observation pin.
            if (header["retainedLogicalRevision"] or reader.selected.commit.previous is not None
                    or reader.selected.info["parents"]):
                fail("An initial baseline must be the first physical and signed logical revision")
            closure = reader.closure(include_manifest_profiles=True)
            reader.verify_semantic_tables()
            reader.unchanged_source()
            profile_export = reader.selected.info["exports"].get("asterion.profile")
            if profile_export is None:
                fail("The independently reopened package has no operative profile export")
            raw_identity = profile_export[0]
            profile_object = f"{UUID(bytes=raw_identity[:16])}:{UUID(bytes=raw_identity[16:])}"
            if signed.get("object") is not None and signed["object"] != profile_object:
                fail("Initial profile export does not match the exact retained candidate object")
            if item.derivative.startswith("E"):
                closure["initialOwnedExecutable"] = _verify_initial_executable(
                    reader, item.derivative, profile_object, budget, expected_model)
            else:
                closure["initialOwnedKnowledge"] = _verify_initial_knowledge(
                    reader, item.derivative, profile_object, budget, expected_specialists)
        if (header["profile"] != item.derivative or header["authority"] != "authorized-for-observation"
                or header["namespace"] != item.authority or header["signedManifestChunk"] != signed["manifestChunk"]
                or header["ignoredTailBytes"] != 0 or closure.get("complete") is not True):
            fail("The independently reopened ordinary file lacks its exact signed and materialized seed closure")
    profiles = closure["reachableManifestProfiles"]
    own = (item.authority, signed["revision"])
    required_foreign_executables = {row["profile"] for row in profiles
        if isinstance(row["profile"], str) and row["profile"].startswith("E")
        and (row["namespace"], row["revision"]) != own}
    if "E09" in required_foreign_executables or item.derivative == "E09" and required_foreign_executables:
        fail("An initial seed cannot require a completed Creator or use foreign seed executables as its Creator competence")
    return closure


def stage_authored_initial_seed(item, candidate, materializer, *, maximum_signed_bytes,
                                open_options, budget, phase_grants):
    """Use the neutral private writer and reopen the same actual signed bytes."""
    _validate_scope(item, materializer, maximum_signed_bytes, open_options, phase_grants)
    native = candidate.get("native") if isinstance(candidate, dict) else None
    if not isinstance(native, dict) or not isinstance(native.get("profile_id"), str):
        fail("The direct author must provide actual native profile content and operations")
    model, specialists = None, None
    if item.derivative.startswith("E"):
        model = candidate.get("owned_model_revision")
        acquisition = native.get("data", {}).get("initialOwnedAcquisition")
        if (not pin(model) or not isinstance(acquisition, dict) or acquisition.get("modelRevision") != model
                or not pin(acquisition.get("selectorDigest"))
                or acquisition.get("primaryOperations") != _initial_primary_operations(native)):
            fail("Private executable staging requires the admitted primary model and its exact lowered operations")
        model = (model, acquisition["selectorDigest"])
    else:
        specialists = {}
        for descriptor in native.get("owned_models", ()):
            if descriptor.get("profile") not in INITIAL_SEED_ORDER[7:-1] or not pin(descriptor.get("revision")):
                fail("A directly authored Knowledge file cannot import Creator competence")
            for operation in _initial_primary_operations({"native_entries": descriptor["entries"]}):
                if operation in specialists:
                    fail("Multiple acquired specialists cannot replace the same Knowledge operation")
                specialists[operation] = descriptor["revision"]
        if "initialOwnedSpecialists" in native["data"]:
            fail("Only the initial writer may bind acquired Knowledge operations")
        if specialists:
            native = {**native, "data": {**native["data"], "initialOwnedSpecialists": specialists}}
            candidate = {**candidate, "native": native}
    prepared = materializer.prepare(item, candidate, budget)
    signed = prepared["candidate"]
    path = Path(signed["candidateFile"])
    if (path.resolve(strict=True) != Path(materializer.publication["stagingPath"]).resolve(strict=True)
            or signed.get("namespace") != item.authority or signed.get("object") != native["profile_id"]
            or signed.get("published") is not False
            or not all(pin(signed.get(k)) for k in ("revision", "manifestChunk", "candidateSha256"))):
        fail("The private initial seed write did not retain the exact new owned candidate")
    closure = _inspect_initial_seed(path, item, signed, maximum_signed_bytes, open_options, budget,
                                    expected_model=model, expected_specialists=specialists)
    return PreparedInitialSeed(ExperimentFile(path, item.authority, signed["revision"], item.derivative, deepcopy(open_options),
                                               preserved_baseline_sha256=signed["candidateSha256"]),
                               signed, prepared["candidateDigest"], closure)


def _initial_executable_tokenizer(native, registered, vocabulary, budget):
    """Match the actual emitted primary model adapter, not selector metadata."""
    from .tokenization import ByteTokenizer
    entries = native.get("native_entries")
    if type(entries) is not list or not entries or any(type(entry) is not dict for entry in entries):
        fail("The initial executable must lower actual owned learned entries")
    sequence = [entry for entry in entries if entry.get("entry") in
                {"sequence.encode", "sequence.decode", "sequence.tokenize"}]
    if not sequence:
        return None

    def merges(descriptor):
        values = descriptor.merges if isinstance(descriptor, ByteTokenizer) else (
            descriptor.get("merges") if type(descriptor) is dict else None)
        maximum = vocabulary - ByteTokenizer.BYTE_OFFSET - 256
        if not isinstance(values, (tuple, list)) or not 0 <= len(values) <= maximum:
            fail("Sequence-backed initial executable requires the actual registered acquired tokenizer")
        with reserved(budget, (len(values) + 1) * 128):
            result, seen = [], set()
            for ordinal, pair in enumerate(values):
                ceiling = ByteTokenizer.BYTE_OFFSET + 256 + ordinal
                if (not isinstance(pair, (tuple, list)) or len(pair) != 2
                        or any(type(token) is not int or not ByteTokenizer.BYTE_OFFSET <= token < ceiling for token in pair)):
                    fail("Acquired tokenizer has an invalid exact merge definition")
                normalized = tuple(pair)
                if normalized in seen:
                    fail("Acquired tokenizer repeats a merge")
                budget.charge(work=1)
                result.append(normalized)
                seen.add(normalized)
            return tuple(result)

    expected = merges(registered)
    with reserved(budget, (len(expected) + 1) * 128):
        for entry in sequence:
            if merges(entry.get("tokenizer")) != expected:
                fail("File-owned sequence adapter changed the exact registered acquired tokenizer")
        return digest({"version": 1, "kind": "literal-byte-bpe", "merges": expected})


def _initial_knowledge_resolver(registry):
    """Allow owned acquired specialist components, never a Creator or a host model path."""
    from ..knowledge_providers import AcquiredModelResolver
    if registry is None:
        return None
    if type(registry) is not AcquiredModelResolver:
        fail("Initial Knowledge requires the authorized immutable specialist registry")

    def resolve(selector, item, context, budget):
        if (type(selector) is not dict or set(selector) != {"model", "revision", "entries"}
                or type(selector["model"]) is not str or not pin(selector["revision"])
                or not isinstance(selector["entries"], (list, tuple)) or not selector["entries"]):
            fail("Initial Knowledge must name an exact specialist revision and its inference entries")
        admitted = registry.models.get(selector["model"])
        if (not admitted or admitted.get("profile") not in INITIAL_SEED_ORDER[7:-1]
                or admitted.get("revision") != selector["revision"]):
            fail("Initial Knowledge cannot depend on E09 or a substituted specialist revision")
        if admitted.get("entries") is not None and digest(admitted["entries"]) != digest(selector["entries"]):
            fail("Initial Knowledge cannot replace the registered specialist operation contracts")
        result = registry(selector, item, context, budget, include_registered_tokenizer=True)
        tokenizer = result.pop("registeredTokenizer")
        for entry in result["entries"]:
            if entry["entry"] == "sequence.tokenize":
                if not tokenizer or entry.get("tokenizer", tokenizer) != tokenizer:
                    fail("Initial Knowledge tokenizer differs from the registered specialist")
                entry["tokenizer"] = deepcopy(tokenizer)
        return result

    return resolve


def _primary_selector(selector):
    if (type(selector) is not dict or set(selector) not in ({"model", "revision"}, {"model", "revision", "entries"})
            or type(selector["model"]) is not str or not selector["model"] or not pin(selector["revision"])
            or "entries" in selector and (not isinstance(selector["entries"], (list, tuple)) or not selector["entries"])):
        fail("An initial executable requires an exact primary model identity and revision")
    return {"model": selector["model"], "revision": selector["revision"]}


def _verify_primary_declarations(native, selector, registered_tokenizer, budget):
    # Older plans supplied Knowledge-style entry descriptors just to pass
    # registry admission. Never invoke, invent or silently ignore them.
    if "entries" not in selector:
        return
    entries = native["native_entries"]
    if len(selector["entries"]) > len(entries):
        fail("Initial executable declares more entries than the actual owned constructor emitted")
    with reserved(budget, (len(entries) + 1) * 256):
        budget.charge(work=len(entries))
        actual = {entry["operation"]: entry for entry in entries}
        for declaration in selector["entries"]:
            if (type(declaration) is not dict or type(declaration.get("operation")) is not str
                    or "entry" not in declaration or declaration["operation"] not in actual):
                fail("Initial executable selector names a missing or repeated operation")
            entry = actual.pop(declaration["operation"])
            for key, requested in declaration.items():
                budget.charge(work=1)
                emitted = registered_tokenizer if key == "tokenizer" else entry.get(key)
                if key not in entry or digest(requested) != digest(emitted):
                    fail("Initial executable entry declaration differs from actual constructor output")


def prepare_initial_owned_seed(item, evidence, materializer, *, resolver, maximum_signed_bytes,
                               open_options, budget, phase_grants, model_registry=None, acquired_model=None):
    """Direct K01..K07 / E01..E09 authoring through existing owner mechanisms.

    Executables require a genuine acquired bundle from the existing authorized
    registry. Knowledge may be independently authored without invoking an E09
    package. Materialization of either path remains private and unaccepted.
    """
    _validate_scope(item, materializer, maximum_signed_bytes, open_options, phase_grants)

    from ..knowledge_providers import AcquiredModelResolver, FileEvidenceResolver, KnowledgeProvider
    from .executable_providers import ExecutableNativeConstructor
    if type(evidence) is not FileEvidenceResolver:
        fail("Ordinary seed creation requires the exact host-authorized local evidence resolver")
    if item.derivative.startswith("K"):
        if acquired_model is not None:
            fail("Direct Knowledge must be explicitly authored, not substituted with a foreign executable")
        candidate = KnowledgeProvider(item.derivative, evidence, resolver=deepcopy(resolver),
            model_resolver=_initial_knowledge_resolver(model_registry)).construct(item, None, budget)
    else:
        if type(model_registry) is not AcquiredModelResolver:
            fail("An initial executable requires an exact independently acquired model registry revision")
        acquired = model_registry.initial_executable(_primary_selector(acquired_model), item, budget)
        spec = Architecture.from_record(acquired["architecture"])
        native = ExecutableNativeConstructor(resolver=deepcopy(resolver), evidence_resolver=evidence)(
            item, SimpleNamespace(spec=spec), None, budget)
        tokenizer_revision = _initial_executable_tokenizer(native, acquired["registeredTokenizer"], spec.vocabulary, budget)
        _verify_primary_declarations(native, acquired_model, acquired["registeredTokenizer"], budget)
        if "initialOwnedAcquisition" in native["data"]:
            fail("Initial acquisition lineage can only be bound by the exact private staging entry")
        native["data"]["initialOwnedAcquisition"] = {
            "profile": item.derivative, "modelRevision": acquired["revision"],
            "selectorDigest": digest(acquired_model),
            "tokenizerRevision": tokenizer_revision, "qualityAccepted": False,
            "primaryOperations": _initial_primary_operations(native),
        }
        candidate = {"derivative": item.derivative, "native": native,
                     "owned_model": acquired["owned_model"], "owned_model_revision": acquired["revision"],
                     "evidence": list(item.evidence_roots), "status": "trained_candidate",
                     "uncertainty": native.get("uncertainty", [])}
    return stage_authored_initial_seed(item, candidate, materializer, maximum_signed_bytes=maximum_signed_bytes,
                                       open_options=open_options, budget=budget, phase_grants=phase_grants)

INITIAL_SEED_ORDER = tuple(f"K{i:02}" for i in range(1, 8)) + tuple(f"E{i:02}" for i in range(1, 10))

_INITIAL_BASELINE_SCHEMA = "asterion.initial-owned-baselines/1"
_INITIAL_BASELINE_PINS = ("revision", "manifestChunk", "candidateSha256", "closureDigest")


@dataclass(frozen=True)
class InitialBaselineObservation:
    """Receiver's separately selected file, trusted owner and extent."""
    path: Path
    namespace: str
    maximum_signed_bytes: int
    open_options: dict


def _validate_baseline_manifest(manifest):
    if (type(manifest) is not dict or set(manifest) != {"schema", "files"}
            or manifest["schema"] != _INITIAL_BASELINE_SCHEMA
            or type(manifest["files"]) is not list or len(manifest["files"]) != len(INITIAL_SEED_ORDER)):
        fail("The portable baseline manifest must contain exactly the existing sixteen initial profiles")
    owners = set()
    for profile, row in zip(INITIAL_SEED_ORDER, manifest["files"]):
        if (type(row) is not dict or set(row) != {"profile", "namespace", *_INITIAL_BASELINE_PINS}
                or row["profile"] != profile or type(row["namespace"]) is not str
                or not 1 <= len(row["namespace"]) <= 128 or row["namespace"] in owners
                or not all(pin(row[key]) for key in _INITIAL_BASELINE_PINS)):
            fail("Portable baselines require distinct exact owners, immutable package pins and bootstrap order")
        owners.add(row["namespace"])


def initial_baseline_manifest(prepared):
    """Describe the already staged roster without exporting paths or open grants.

    Deliver its digest through the trusted handoff separately. This manifest
    is not an owner grant, a fresh observation, or a release authorization.
    """
    if type(prepared) is not dict or set(prepared) != set(INITIAL_SEED_ORDER):
        fail("A portable initial baseline manifest needs the complete prepared roster")
    rows = []
    for profile in INITIAL_SEED_ORDER:
        seed = prepared[profile]
        if (type(seed) is not PreparedInitialSeed or type(seed.file) is not ExperimentFile
                or type(seed.candidate) is not dict or type(seed.closure) is not dict
                or seed.file.profile != profile or seed.candidate.get("namespace") != seed.file.namespace
                or seed.candidate.get("revision") != seed.file.revision
                or seed.candidate.get("published") is not False or seed.closure.get("complete") is not True):
            fail("Only independently reopened private initial packages can be described")
        rows.append({"profile": profile, "namespace": seed.file.namespace, "revision": seed.file.revision,
                     "manifestChunk": seed.candidate.get("manifestChunk"),
                     "candidateSha256": seed.candidate.get("candidateSha256"),
                     "closureDigest": seed.closure.get("closureDigest")})
    manifest = {"schema": _INITIAL_BASELINE_SCHEMA, "files": rows}
    _validate_baseline_manifest(manifest)
    return manifest, digest(manifest)


def reopen_initial_baselines(manifest, expected_manifest_digest, observations, *, budget, phase_grants):
    """Independently reopen the portable roster at receiver-selected paths.

    Matching a manifest pin never authorizes reading a path, executing a file
    or writing a canonical revision. Both the independently delivered pin and
    separate local owner observation authority are required.
    """
    if "independent_evaluation" not in set(phase_grants):
        raise OwnedFault("execution_not_authorized", "Portable initial baselines require independent observation authority")
    _validate_baseline_manifest(manifest)
    if not pin(expected_manifest_digest) or digest(manifest) != expected_manifest_digest:
        fail("The portable baseline manifest does not match the independently supplied handoff pin")
    if type(observations) is not dict or set(observations) != set(INITIAL_SEED_ORDER):
        fail("The receiver must independently bind every exact baseline file and ownership grant")
    grants = {}
    paths = set()
    for row in manifest["files"]:
        profile = row["profile"]
        selected = observations[profile]
        if (type(selected) is not InitialBaselineObservation or not isinstance(selected.path, Path)
                or not selected.path.is_absolute() or selected.namespace != row["namespace"]
                or type(selected.maximum_signed_bytes) is not int or selected.maximum_signed_bytes <= 0
                or type(selected.open_options) is not dict
                or set(selected.open_options) - {"trustedKeys", "revokedKeys", "minimumEpochs"}
                or not selected.open_options.get("trustedKeys")):
            fail("Portable readback requires separate exact file, owner, extent and read-only trust bindings")
        target = selected.path.resolve(strict=True)
        if target != selected.path or target in paths:
            fail("The receiver must select distinct ordinary baseline paths without aliases")
        paths.add(target)
        grants[profile] = (target, selected.maximum_signed_bytes, deepcopy(selected.open_options))
    result = {}
    for row in manifest["files"]:
        profile = row["profile"]
        target, extent, options = grants[profile]
        identity = SimpleNamespace(derivative=profile, authority=row["namespace"])
        closure = _inspect_initial_seed(target, identity, row, extent, options, budget)
        if closure.get("closureDigest") != row["closureDigest"]:
            fail("The portable baseline closure differs from the original handoff")
        result[profile] = (ExperimentFile(target, identity.authority, row["revision"], profile, options,
                                          preserved_baseline_sha256=row["candidateSha256"]), closure)
    return result


def _independent_initial_targets(plans, retained_profiles=frozenset()):
    """Check that the complete roster cannot overwrite or borrow a seed file."""
    if not isinstance(plans, dict) or set(plans) != set(INITIAL_SEED_ORDER):
        fail("The first-generation roster requires one independent path for every existing derivative")
    if not set(retained_profiles) <= set(plans):
        fail("The retained initial roster cannot name another derivative")
    owners, paths = set(), set()
    destinations = {plans[profile][2] for profile in INITIAL_SEED_ORDER}
    if len(destinations) != len(INITIAL_SEED_ORDER):
        fail("The first-generation roster cannot share a publication target")
    for profile in INITIAL_SEED_ORDER:
        item, target, _ = plans[profile]
        if (type(item) is not WorkItem or item.derivative != profile or not isinstance(item.authority, str)
                or not item.authority or item.authority in owners
                or target in paths or target in destinations or target.is_symlink()
                or target.exists() != (profile in retained_profiles)):
            fail("First-generation derivatives require distinct immutable owner and fresh private target identities")
        owners.add(item.authority)
        paths.add(target)
    return INITIAL_SEED_ORDER


_INITIAL_SEED_CHECKPOINT_SCHEMA = "asterion.initial-owned-seed-checkpoint/1"


@dataclass(frozen=True)
class InitialSeedCheckpoint:
    """One path-free prepublication record plus its separately retained pin."""
    record: dict
    expected_digest: str


def initial_seed_checkpoint(seed):
    """Export a privately prepared seed's recoverable exact identity, not its grants."""
    if (type(seed) is not PreparedInitialSeed or type(seed.file) is not ExperimentFile
            or type(seed.candidate) is not dict or type(seed.closure) is not dict
            or seed.candidate.get("published") is not False or seed.closure.get("complete") is not True):
        fail("Only independently observed private seed bytes can make a recovery checkpoint")
    record = {"schema": _INITIAL_SEED_CHECKPOINT_SCHEMA, "profile": seed.file.profile,
              "namespace": seed.file.namespace, "revision": seed.file.revision,
              "manifestChunk": seed.candidate.get("manifestChunk"), "object": seed.candidate.get("object"),
              "candidateSha256": seed.candidate.get("candidateSha256"), "candidateDigest": seed.candidate_digest,
              "closureDigest": seed.closure.get("closureDigest")}
    if (seed.candidate.get("namespace") != record["namespace"] or seed.candidate.get("revision") != record["revision"]
            or not _bounded_initial_checkpoint_record(record)):
        fail("The private seed checkpoint does not identify an exact complete issued candidate")
    return InitialSeedCheckpoint(record, digest(record))


def _bounded_initial_checkpoint_record(record):
    return (type(record) is dict and set(record) == {"schema", "profile", "namespace", "object",
            "candidateDigest", *_INITIAL_BASELINE_PINS} and record["schema"] == _INITIAL_SEED_CHECKPOINT_SCHEMA
            and record["profile"] in INITIAL_SEED_ORDER and type(record["namespace"]) is str
            and 1 <= len(record["namespace"]) <= 128 and type(record["object"]) is str
            and 1 <= len(record["object"]) <= 160
            and all(pin(record[key]) for key in ("candidateDigest", *_INITIAL_BASELINE_PINS)))


def _reopen_retained_initial_seed(item, retained, target, maximum_signed_bytes, open_options, budget, *, expected_model=None):
    if type(retained) is InitialSeedCheckpoint:
        record = retained.record
        if (not _bounded_initial_checkpoint_record(record) or not pin(retained.expected_digest)
                or digest(record) != retained.expected_digest
                or (record["namespace"], record["profile"]) != (item.authority, item.derivative)):
            fail("Retained seed checkpoint differs from its trusted pin or the exact current authoring plan")
        signed = {"namespace": record["namespace"], "revision": record["revision"], "manifestChunk": record["manifestChunk"],
                  "object": record["object"], "candidateSha256": record["candidateSha256"],
                  "candidateFile": str(target), "published": False}
        closure = _inspect_initial_seed(target, item, signed, maximum_signed_bytes, open_options, budget,
                                        expected_model=expected_model)
        if closure.get("closureDigest") != record["closureDigest"]:
            fail("The retained checkpoint does not reopen the originally observed complete seed")
        return PreparedInitialSeed(ExperimentFile(target, item.authority, signed["revision"], item.derivative,
                                                   deepcopy(open_options), preserved_baseline_sha256=signed["candidateSha256"]),
                                   signed, record["candidateDigest"], closure)
    if (type(retained) is not PreparedInitialSeed or type(retained.file) is not ExperimentFile
            or not isinstance(retained.closure, dict) or not pin(retained.candidate_digest)
            or (retained.file.namespace, retained.file.profile) != (item.authority, item.derivative)
            or retained.file.path.resolve(strict=True) != target):
        fail("Already materialized initial seed differs from the exact declared owner, profile or target")
    signed = retained.candidate
    if (not isinstance(signed, dict) or signed.get("namespace") != item.authority
            or signed.get("revision") != retained.file.revision or signed.get("published") is not False
            or not all(pin(signed.get(key)) for key in ("revision", "manifestChunk", "candidateSha256"))
            or not isinstance(signed.get("candidateFile"), str)
            or Path(signed["candidateFile"]).resolve(strict=True) != target):
        fail("Retained initial seed has no exact initial private candidate binding")
    closure = _inspect_initial_seed(target, item, signed, maximum_signed_bytes, open_options, budget,
                                    expected_model=expected_model)
    if closure.get("closureDigest") != retained.closure.get("closureDigest"):
        fail("Retained initial seed closure differs from the earlier immutable revision")
    return PreparedInitialSeed(ExperimentFile(target, item.authority, signed["revision"], item.derivative,
                                               deepcopy(open_options), preserved_baseline_sha256=signed["candidateSha256"]),
                               deepcopy(signed), retained.candidate_digest, closure)


def prepare_initial_owned_roster(plans, *, budget, phase_grants, retained=None):
    """Return all sixteen independently observed private initial files."""
    return dict(iter_prepared_initial_owned_roster(plans, budget=budget, phase_grants=phase_grants, retained=retained))


def iter_prepared_initial_owned_roster(plans, *, budget, phase_grants, retained=None):
    """Yield each verified private file before attempting the next derivative.

    A caller can persist its initial_seed_checkpoint before advancing the
    iterator, so a failed later profile cannot strand all earlier receipts in
    a discarded result map. On resume supply those independently pinned
    records, or exact PreparedInitialSeed objects, by derivative. Reopen all
    declared retained files before any fresh write. Uncheckpointed existing
    bytes still fail closed; this entry never silently adopts or replaces one.
    This entry does not fit, evaluate, publish, or enable any file.
    """
    if not {"private_fixture_construction", "product_execution", "independent_evaluation"} <= set(phase_grants):
        raise OwnedFault("execution_not_authorized", "Private initial seed roster requires separate authorization")
    if not isinstance(plans, dict) or set(plans) != set(INITIAL_SEED_ORDER):
        fail("The first-generation roster requires all sixteen existing derivative authoring plans")
    from ..knowledge_providers import AcquiredModelResolver, FileEvidenceResolver

    if retained is None:
        retained = {}
    if not isinstance(retained, dict) or not set(retained) <= set(plans):
        fail("Existing private seeds require a declared exact retained profile roster")
    fields = {"item", "evidence", "materializer", "resolver", "maximum_signed_bytes", "open_options"}
    checked = {}
    for profile in INITIAL_SEED_ORDER:
        budget.charge(work=1)
        plan = plans[profile]
        expected = fields | {"model_registry", "acquired_model"}
        if profile.startswith("K"):
            expected = fields
            if isinstance(plan, dict) and "model_registry" in plan:
                _initial_knowledge_resolver(plan["model_registry"])
                expected = fields | {"model_registry"}
        if not isinstance(plan, dict) or set(plan) != expected or type(plan["evidence"]) is not FileEvidenceResolver:
            fail("The roster requires exact per-derivative recognized authoring, evidence and output plans")
        if profile.startswith("E"):
            if type(plan["model_registry"]) is not AcquiredModelResolver:
                fail("Every initial executable needs its actual acquired owned registry revision")
            _primary_selector(plan["acquired_model"])
        writer = plan["materializer"]
        item = plan["item"]
        _validate_scope(item, writer, plan["maximum_signed_bytes"], plan["open_options"], phase_grants)
        target = Path(writer.publication["stagingPath"])
        if target.is_symlink() or not writer.publication.get("path"):
            fail("The direct seed writer requires an ordinary private staging and distinct publication target")
        checked[profile] = item, target.resolve(), Path(writer.publication["path"]).resolve()

    order = _independent_initial_targets(checked, retained)
    verified = {}
    for profile in order:
        if profile in retained:
            item, target, _ = checked[profile]
            plan = plans[profile]
            verified[profile] = _reopen_retained_initial_seed(item, retained[profile], target,
                    plan["maximum_signed_bytes"], plan["open_options"], budget,
                    expected_model=(plan["acquired_model"]["revision"], digest(plan["acquired_model"]))
                    if profile.startswith("E") else None)
    for profile in order:
        budget.charge(work=1)
        if profile in verified:
            seed = verified[profile]
        else:
            seed = prepare_initial_owned_seed(**plans[profile], budget=budget, phase_grants=phase_grants)
        yield profile, seed
