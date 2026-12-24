"""Materialize owned intelligence into the actual neutral `.asterion` writer.

Candidate checkpoint directories are acquisition state, never final products.
This adapter transfers real native bytes/graphs/portable bodies/records to the
existing native host API. It does not create another container or service.
"""
from __future__ import annotations

from pathlib import Path
from hashlib import sha256
from copy import deepcopy
import json
import math
import os
import stat
import uuid

from .contracts import OwnedFault, canonical, digest
from .bundle import read_record, source_closure
from .portable import lower, lower_decoder, lower_context, lower_flow, lower_tokenizer
from .resolver_native import native_role


def construct_digest(kind, data):
    domain = b"chunk/v1/" + int(kind).to_bytes(2, "little")
    fingerprint = sha256(b"ASTERION\0SHA256\0" + len(domain).to_bytes(8, "little") + domain + len(data).to_bytes(8, "little"))
    fingerprint.update(data)
    return fingerprint.hexdigest()


def _owned_parameter_spans(path, extent, expected, budget, *, span_bytes=4 << 20):
    """Read the actual acquired parameter exactly once for native staging.

    Whole-file digest and exact range digests are computed from the same
    open file. The native writer still verifies each range on materialization.
    """
    if type(extent) is not int or extent < 0 or type(span_bytes) is not int or not 0 < span_bytes <= 4 << 20:
        raise OwnedFault("corrupt_closure", "Invalid owned parameter extent")
    fingerprint, spans = sha256(), []
    descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
    with os.fdopen(descriptor, "rb", buffering=0) as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size != extent:
            raise OwnedFault("corrupt_closure", "Owned parameter chunk extent is unavailable")
        offset = 0
        while offset < extent:
            count = min(span_bytes, extent - offset)
            budget.charge(work=count, reserve=count + 512)
            try:
                raw = stream.read(count)
                if len(raw) != count:
                    raise OwnedFault("corrupt_closure", "Owned parameter chunk was truncated while reading")
                fingerprint.update(raw)
                spans.append((offset, count, construct_digest(6, raw), sha256(raw).hexdigest()))
                del raw
            finally:
                budget.release(count + 512)
            offset += count
        budget.charge(work=1)
        if stream.read(1):
            raise OwnedFault("corrupt_closure", "Owned parameter chunk grew while reading")
        after = os.fstat(stream.fileno())
        stamp = lambda status: (status.st_dev, status.st_ino, status.st_size, status.st_mtime_ns, status.st_ctime_ns)
        if stamp(before) != stamp(after) or fingerprint.hexdigest() != expected:
            raise OwnedFault("corrupt_closure", "Owned parameter chunk changed or differs from its acquired revision")
    return spans


def _unsigned(value):
    result = bytearray()
    while True:
        byte = value & 127
        value >>= 7
        result.append(byte | (128 if value else 0))
        if not value:
            return bytes(result)


def _signed(value):
    result = bytearray()
    while True:
        byte = value & 127
        value >>= 7
        done = value == 0 and not byte & 64 or value == -1 and bool(byte & 64)
        result.append(byte | (0 if done else 128))
        if done:
            return bytes(result)


def _name(value):
    raw = value.encode("utf-8")
    return _unsigned(len(raw)) + raw


def native_dispatch_body(program_id, *, max_input_bytes, kernel="tensor.program"):
    """Emit a concrete Wasm Core closure binding an immutable graph identity.

    The body constructs a canonical CBOR generic-kernel request using its own graph ID
    and the caller's first native input. It cannot replace the graph through the
    input. Generic host execution obtains all weights from the pinned file.
    """
    if not 0 < max_input_bytes < 2**31 - 1024:
        raise OwnedFault("invalid_budget", "Portable input extent")
    if kernel not in ("tensor.program", "tensor.flow", "tensor.acquire", "native.program", "sequence.encode", "sequence.decode", "media.encode", "media.decode", "media.render", "media.transport", "media.inverse-transport", "signal.program", "mechanics.program", "geometry.ray-query"):
        raise OwnedFault("unsupported_kernel", "Portable dispatcher kernel is not an admitted generic program runtime")
    def cbor_text(value):
        raw = value.encode("utf-8")
        size = len(raw)
        if size < 24:
            head = bytes([0x60 + size])
        elif size <= 255:
            head = b"\x78" + bytes([size])
        elif size <= 65535:
            head = b"\x79" + size.to_bytes(2, "big")
        else:
            head = b"\x7a" + size.to_bytes(4, "big")
        return head + raw
    # Deterministic CBOR key order: six-byte inputs, six-byte kernel,
    # seven-byte program. The input is already a canonical native CBOR value.
    prefix = b"\xa3" + cbor_text("inputs")
    suffix = cbor_text("kernel") + cbor_text(kernel) + cbor_text("program") + cbor_text(program_id)
    # The maximum signed input extent remains the admitted upper bound.
    # Do not commit the entire worst-case linear memory when the caller
    # supplies a small native handle, especially in nested native calls.
    # Keep only the static envelope in the initial page(s), and grow to
    # the actual request length under the existing host memory limiter.
    static_bytes = len(prefix) + len(suffix)
    if static_bytes + max_input_bytes >= 2**31:
        raise OwnedFault("invalid_budget", "Portable envelope and input exceed the signed address extent")
    initial_pages = (static_bytes + 65535) // 65536
    pages = (static_bytes + max_input_bytes + 65535) // 65536
    def section(number, payload):
        return bytes([number]) + _unsigned(len(payload)) + payload
    def type_(parameters, results):
        return b"\x60" + _unsigned(len(parameters)) + bytes(parameters) + _unsigned(len(results)) + bytes(results)
    i32, i64 = 0x7f, 0x7e
    types = [type_([i32], [i64]), type_([i32, i64, i32, i32], [i32]),
             type_([i64], [i32]), type_([i32, i32], [i32]), type_([i32], [i32])]
    imports = [("length", 0), ("read", 1), ("allocate", 2), ("write", 1), ("request", 3)]
    import_data = _unsigned(len(imports)) + b"".join(_name("asterion.native/1") + _name(name) + b"\x00" + _unsigned(index) for name, index in imports)
    const32 = lambda value: b"\x41" + _signed(value)
    const64 = lambda value: b"\x42" + _signed(value)
    call = lambda index: b"\x10" + _unsigned(index)
    get = lambda index: b"\x20" + _unsigned(index)
    set_ = lambda index: b"\x21" + _unsigned(index)
    code = bytearray(b"\x01\x02\x7f")  # two i32 locals after the input-handle-vector parameter
    code += const32(1) + call(0) + const64(max_input_bytes) + b"\x56\x04\x40" + const32(-1) + b"\x0f\x0b"
    code += const32(1) + call(0) + b"\xa7" + set_(1)
    # requiredPages = ceil((actual input + static envelope)/65536).
    # All additions fit unsigned i32 under the checked signed extent.
    code += get(1) + const32(static_bytes + 65535) + b"\x6a" + const32(16) + b"\x76" + set_(2)
    # Grow only if needed. A denied grow returns the invalid native handle,
    # never executes a truncated request and never passes the host limit.
    code += get(2) + b"\x3f\x00\x4b\x04\x40"
    code += get(2) + b"\x3f\x00\x6b\x40\x00" + const32(-1) + b"\x46\x04\x40" + const32(-1) + b"\x0f\x0b\x0b"
    # Move the exact signed kernel/program suffix before reading input over
    # its original position. memory.copy has overlapping move semantics.
    code += const32(len(prefix)) + get(1) + b"\x6a" + const32(len(prefix)) + const32(len(suffix)) + b"\xfc\x0a\x00\x00"
    code += const32(1) + const64(0) + const32(len(prefix)) + get(1) + call(1) + b"\x1a"
    code += get(1) + const32(len(prefix) + len(suffix)) + b"\x6a\xad" + call(2) + set_(2)
    code += get(2) + const64(0) + const32(0) + get(1) + const32(len(prefix) + len(suffix)) + b"\x6a" + call(3) + b"\x1a"
    code += const32(2) + get(2) + call(4) + b"\x0b"
    module = bytearray(b"\x00asm\x01\x00\x00\x00")
    module += section(1, _unsigned(len(types)) + b"".join(types))
    module += section(2, import_data)
    module += section(3, b"\x01\x04")
    module += section(5, b"\x01\x01" + _unsigned(initial_pages) + _unsigned(pages))
    module += section(7, b"\x02" + _name("memory") + b"\x02\x00" + _name("run") + b"\x00\x05")
    module += section(10, b"\x01" + _unsigned(len(code)) + code)
    module += section(11, b"\x02\x00" + const32(0) + b"\x0b" + _unsigned(len(prefix)) + prefix
                      + b"\x00" + const32(len(prefix)) + b"\x0b" + _unsigned(len(suffix)) + suffix)
    return bytes(module)


def tensor_dispatch_body(program_id, *, max_input_bytes):
    return native_dispatch_body(program_id, max_input_bytes=max_input_bytes, kernel="tensor.program")


def native_dispatch_relocation(*, max_input_bytes, kernel):
    """Return the real Core emitter's single immutable semantic-ID relocation.

    E09 carries these actual bytes and fills the 73 ASCII bytes of its newly
    minted program ID in its portable compiler. This never relocates weights
    or executes a model, and the final module still hard-binds the exact ID.
    """
    marker = "00000000-0000-4000-8000-000000000000:00000000-0000-4000-8000-000000000000"
    raw = native_dispatch_body(marker, max_input_bytes=max_input_bytes, kernel=kernel)
    encoded = marker.encode("ascii")
    if len(encoded) != 73 or raw.count(encoded) != 1:
        raise OwnedFault("invalid_compiler", "Portable Core emitter has no unique fixed semantic-ID relocation")
    start = raw.index(encoded)
    return {"prefix": raw[:start], "suffix": raw[start + len(encoded):], "length": len(raw)}


class OwnedNeutralMaterializer:
    """Concrete E09 admission adapter for `NativeLibrary.construct(request)`.

    `publication` is an already authorized host envelope carrying namespace,
    signing-key mechanism, trust roots, destination and capability boundaries.
    It is not inferred from a model path or granted by a clipped file.
    """
    def __init__(self, native_library, publication, association_committer, *, session=None, registration=None, checkpoint=None, budget=None):
        self.library = native_library
        self.publication = dict(publication)
        self.association_committer = association_committer
        self.session = session
        self.registration = None if registration is None else dict(registration)
        self.checkpoint = checkpoint
        self.budget=budget
        if self.registration is not None and (session is None or self.registration.get("registrationGrant") is not True):
            raise OwnedFault("permission_denied", "Constructed-file inspection requires the authorized host registration scope")
        if self.publication.get("construct") is not True or self.publication.get("edit") is not True:
            raise OwnedFault("permission_denied", "Native file construction needs explicit host authorization")
        self.namespace = str(uuid.UUID(self.publication["namespace"]))
        if uuid.UUID(self.namespace).version != 4:
            raise OwnedFault("invalid_namespace", "Canonical file namespace requires UUIDv4")

    def _identity(self):
        return self.namespace + ":" + str(uuid.uuid4())

    def _host(self, method, fallback, request):
        from .native_backend import metered_host_call
        if self.budget is None:
            raise OwnedFault("invalid_budget","Effectful native materialization needs its invoking construction grant")
        if self.session is not None and getattr(self.session,"edit",False):
            return metered_host_call(self.session.request,{**request,"method":method},self.budget)
        return metered_host_call(fallback,request,self.budget)

    def stage(self, item, candidate, witnesses, budget):
        native = deepcopy(candidate.get("native"))
        if not native or not all(key in native for key in ("content", "data", "operations", "records")):
            raise OwnedFault("incomplete_candidate", "Native derivative representations/operations are missing")
        if native.get("namespace") != self.namespace:
            raise OwnedFault("authority_mismatch", "Candidate native identities belong to a different file namespace")
        if native.get("portableClosure") is True:
            return self.stage_portable(item, native, witnesses, budget)
        records = {kind: dict(native["records"].get(kind, {})) for kind in ("objects", "assertions", "relations", "mechanisms")}
        chunks = list(native.get("chunks", ()))
        owned_roots = list(native.get("ownedRoots", ()))
        operations = dict(native["operations"])
        operation_exports = {}
        def inline(data, kind=6):
            budget.charge(work=len(data), output=len(data))
            identity = construct_digest(kind, data)
            chunks.append({"kind": kind, "bytes": list(data), "expectedSha256": sha256(data).hexdigest()})
            owned_roots.append(identity)
            return {"chunk": identity, "kind": kind, "bytes": len(data)}
        def resource(type_, payload, *, identity=None):
            identity = identity or self._identity()
            if identity in records["objects"]:
                raise OwnedFault("identity_collision", "Materialization would replace a native object", identity=identity)
            records["objects"][identity] = {"id": identity, "kind": "Object", "type": type_, "payload": payload}
            return identity

        model_cache = {}
        construction_assets = {}
        def materialize_model(path, revision, expected_profile):
            root = Path(path).resolve()
            manifest = read_record(root / "manifest.json")
            if not revision or digest(manifest) != revision:
                raise OwnedFault("stale_receipt", "Owned candidate manifest is not the exact acquired revision")
            if manifest["origin"] != "asterion-developed" or manifest["architecture"]["profile"] != expected_profile:
                raise OwnedFault("invalid_candidate", "Owned model lineage/derivative mismatch")
            if manifest["state"] not in ("trained_candidate", "accepted") or manifest["steps"] <= 0:
                raise OwnedFault("unacquired", "Initialized weights cannot become an operational derivative")
            if not manifest.get("evidence_roots") or not manifest.get("lineage") or manifest["sources"] != source_closure():
                raise OwnedFault("incompatible_closure", "Owned source/lineage differs from the actual lowering implementation")
            if revision in model_cache:
                return model_cache[revision]
            parameter_descriptors = {}
            for name, descriptor in manifest["parameters"].items():
                if descriptor["dtype"] != "f32le" or descriptor["bytes"] != math.prod(descriptor["shape"]) * 4:
                    raise OwnedFault("corrupt_closure", "Owned parameter representation/extent differs", parameter=name)
                chunk_path = (root / "chunks" / descriptor["sha256"]).resolve()
                if chunk_path.parent != root / "chunks":
                    raise OwnedFault("corrupt_closure", "Parameter path is outside owned closure")
                spans = []
                for offset, length, native_hash, exact in _owned_parameter_spans(
                        chunk_path, descriptor["bytes"], descriptor["sha256"], budget):
                    chunks.append({"kind": 6, "path": str(chunk_path), "offset": offset,
                                   "length": length, "expectedSha256": exact})
                    owned_roots.append(native_hash)
                    spans.append({"chunk": native_hash, "kind": 6, "bytes": length})
                parameter_descriptors[name] = {**descriptor, "dtype": "<f4", "chunks": spans}
            for name, expected in manifest["sources"].items():
                source_path = (root / "sources" / name).resolve()
                if source_path.parent != root / "sources":
                    raise OwnedFault("corrupt_closure", "Source path is outside owned closure")
                raw = source_path.read_bytes()
                if sha256(raw).hexdigest() != expected:
                    raise OwnedFault("corrupt_closure", "Owned program source changed")
                reference = inline(raw)
                resource("owned:source", {"name": name, "mime": "text/x-python", "size": len(raw), "chunks": [reference]})
            specialized = {**manifest, "parameters": parameter_descriptors, "native_model_revision": revision}
            if item.derivative == "E09":
                # The actual E09 file owns these bytes. A portable constructor
                # may transfer only real acquired parameters from this catalog;
                # a generated path/model name never substitutes for weights.
                for name, descriptor in parameter_descriptors.items():
                    acquisition = manifest.get("parameter_acquisition", {}).get(name, {})
                    if not acquisition.get("updates", 0) or not acquisition.get("evidence") or not acquisition.get("objectives"):
                        continue
                    parameter_id = resource("owned:construction-parameter", {
                        "mime": "application/octet-stream", "size": descriptor["bytes"], "sha256": descriptor["sha256"],
                        "chunks": descriptor["chunks"], "dtype": descriptor["dtype"], "shape": descriptor["shape"],
                        "sourceModel": revision, "parameter": name})
                    construction_assets[revision + "/" + name] = {
                        "origin": "asterion-developed", "state": manifest["state"], "model": revision,
                        "profile": expected_profile, "resource": parameter_id, "descriptor": descriptor,
                        "trainable": descriptor.get("trainable", True),
                        "acquisition": acquisition, "lineage": manifest["lineage"], "evidence": manifest["evidence_roots"]}
            model_cache[revision] = specialized
            return specialized

        def mechanism(program, kernel, contract, max_input_bytes, *, acquired=None, identity=None):
            if acquired is not None:
                required = set()
                def collect_parameters(value):
                    if isinstance(value, dict):
                        if "owned_name" in value:
                            required.add(value["owned_name"])
                        for item in value.values():
                            collect_parameters(item)
                    elif isinstance(value, list):
                        for item in value:
                            collect_parameters(item)
                collect_parameters(program)
                acquisition = acquired.get("parameter_acquisition", {})
                missing = [name for name in sorted(required) if not acquisition.get(name, {}).get("updates", 0)
                           or not acquisition[name].get("evidence") or not acquisition[name].get("objectives")]
                if missing:
                    raise OwnedFault("unacquired", "An actual reachable inference parameter has no acquisition evidence", parameters=missing)
            program_id = resource("owned:sequence-program" if kernel == "sequence.decode" else
                                  "owned:native-program" if kernel == "native.program" else "owned:signal-program" if kernel=="signal.program" else
                                  "owned:mechanical-program" if kernel=="mechanics.program" else "owned:inverse-transport-program" if kernel=="media.inverse-transport" else "owned:transport-program" if kernel=="media.transport" else "owned:render-program" if kernel=="media.render" else "owned:tensor-program", program)
            body = native_dispatch_body(program_id, max_input_bytes=max_input_bytes, kernel=kernel)
            body_ref = inline(body)
            identity = identity or self._identity()
            if identity.split(":",1)[0] != self.namespace or uuid.UUID(identity.split(":",1)[1]).version != 4:
                raise OwnedFault("authority_mismatch", "Reserved mechanism identity is not owned by the target namespace")
            if identity in records["mechanisms"]:
                raise OwnedFault("identity_collision", "Materialization would replace a native mechanism")
            payload = {"contract": contract, "entry": "run", "body": body_ref,
                       "bodySha256": sha256(body).hexdigest(), "abi": "asterion.native/1",
                       "imports": ["length", "read", "allocate", "write", "request"],
                       "program": program_id, "numericalPolicy": "strict-reference-v1", "mode": "deterministic",
                       "origin": "asterion-developed", "effects": []}
            if acquired is not None:
                payload.update(parameters=acquired["parameters"], acquisition=acquired["lineage"],
                               acquisitionState=acquired["state"], evidence=acquired["evidence_roots"],
                               parameterAcquisition={name: acquisition[name] for name in sorted(required)},
                               nativeModelRevision=acquired["native_model_revision"])
            records["mechanisms"][identity] = {"id": identity, "kind": "Mechanism", "type": "owned:learned-closure" if acquired else "owned:program-closure",
                                               "payload": payload}
            return identity

        def materialize_entries(specialized, entries):
            if not entries:
                raise OwnedFault("incomplete_candidate", "No actual native inference entries were materialized")
            for entry in entries:
                if entry["operation"] in operations:
                    raise OwnedFault("identity_collision", "Two acquired closures claim the same native operation", operation=entry["operation"])
                if specialized["architecture"].get("kind") == "native-graph":
                    from .graph_contract import GraphArchitecture
                    architecture = GraphArchitecture.from_record(specialized["architecture"])
                    if entry["entry"] != "tensor.program" or entry.get("root") not in architecture.programs:
                        raise OwnedFault("unavailable_native_entry", "A synthesized owned graph needs its actual declared native tensor entry")
                    program = architecture.lower(entry["root"], specialized["parameters"])
                    kernel = "tensor.program"
                elif entry["entry"] in ("sequence.decode", "sequence.encode", "sequence.tokenize"):
                    from .tokenization import ByteTokenizer
                    tokenizer = entry["tokenizer"]
                    if not isinstance(tokenizer, ByteTokenizer):
                        tokenizer = ByteTokenizer(tokenizer["merges"])
                    if entry["entry"] == "sequence.decode":
                        program = lower_decoder(specialized, entry["schema"], entry["policy"], tokenizer,
                            token_capacity=entry["token_capacity"], context_capacity=entry["context_capacity"],
                            sequence_root=entry.get("root", ""), schema_input=entry.get("schema_input"), encode_context=entry.get("encode_context", True))
                    elif entry["entry"]=="sequence.tokenize":
                        program=lower_tokenizer(specialized,tokenizer,token_capacity=entry["token_capacity"],
                            input_name=entry.get("input_name","captured"),text_only=entry.get("text_only",False))
                    else:
                        program = lower_context(specialized, tokenizer, context_capacity=entry["context_capacity"],
                            input_name=entry.get("input_name", "text"), text_only=entry.get("text_only", True))
                    kernel = "sequence.encode" if entry["entry"]=="sequence.tokenize" else entry["entry"]
                elif entry["entry"] == "tensor.flow":
                    program = lower_flow(specialized, entry["input_shapes"], steps=entry["steps"],
                        maximum_steps=entry["maximum_steps"], root=entry.get("root", ""))
                    kernel = "tensor.flow"
                else:
                    program = lower(specialized, entry["entry"], entry["input_shapes"], root=entry.get("root", ""), output_extent=entry.get("output_extent"))
                    kernel = "tensor.program"
                operations[entry["operation"]] = mechanism(program, kernel, entry["contract"], entry["max_input_bytes"],
                    acquired=specialized, identity=entry.get("identity"))
                if entry.get("public"):
                    operation_exports[entry["operation"]] = {"object": operations[entry["operation"]], "contract": entry["contract"],
                        "policy": entry["export_policy"], "closureRoots": [{"table": "mechanisms", "id": operations[entry["operation"]]}]}

        if candidate.get("owned_model"):
            specialized = materialize_model(candidate["owned_model"], candidate.get("owned_model_revision"), item.derivative)
            materialize_entries(specialized, candidate.get("native_entries", native.get("native_entries", item.objective.get("native_entries", ()))))
            native = {**native, "data": {**native["data"], "ownedArchitecture": specialized["architecture"],
                                          "ownedModelState": specialized["state"], "acquisitionSteps": specialized["steps"]}}
        for descriptor in native.get("owned_models", ()):
            # Knowledge files may own domain-specific acquired operators without
            # becoming an Executable derivative. These are copied actual model
            # closures, never references to an ambient producer or fake weights.
            specialized = materialize_model(descriptor["owned_model"], descriptor["revision"], descriptor["profile"])
            materialize_entries(specialized, descriptor["entries"])
        for descriptor in native.get("provider_models", ()):
            if item.derivative != "E09":
                raise OwnedFault("invalid_provider", "An independent construction portfolio belongs to File Creator")
            materialize_model(descriptor["owned_model"], descriptor["revision"], descriptor["profile"])
        for descriptor in native.get("native_codecs", ()):
            operations[descriptor["operation"]] = mechanism(descriptor["program"], descriptor["kernel"],
                descriptor["contract"], descriptor["max_input_bytes"])
        independent_measurements=list(native.get("independent_measurements",()))
        if native.get("worked_fixtures"):
            from .checkpoint19_worked_fixtures import compile_worked_fixture
            worked=native["data"].setdefault("workedFixtureInstruments",{})
            for descriptor in native["worked_fixtures"]:
                compiled=compile_worked_fixture(**descriptor)
                identity=compiled["fixture"]
                if identity in worked:
                    raise OwnedFault("identity_collision","Worked fixture already has an independently owned instrument set")
                independent_measurements.extend(compiled["independent_measurements"])
                worked[identity]={"specificationSha256":compiled["specificationSha256"],
                    "metrics":[item["specification"]["metric"] for item in compiled["independent_measurements"]],
                    "protectedTruthDigest":compiled["protectedTruthDigest"],
                    "requiredIndependentObservations":compiled["requiredIndependentObservations"],
                    "scope":"worked equations only; complete independent scenario and quality observations required"}
        if independent_measurements:
            from .independent_metrics import compile_instrument
            measured = native["data"].setdefault("independentMeasurementOperations", {})
            for descriptor in independent_measurements:
                compiled = compile_instrument(descriptor)
                name, metric = compiled["operation"], compiled["metric"]
                if name in operations or metric in measured:
                    raise OwnedFault("identity_collision", "Two independent instruments claim the same operation or metric")
                identity = mechanism(compiled["program"], "native.program", compiled["contract"], compiled["max_input_bytes"])
                operations[name] = identity
                operation_exports[name] = {"object": identity, "contract": compiled["contract"], "policy": compiled["export_policy"],
                    "closureRoots": [{"table": "mechanisms", "id": identity}]}
                measured[metric] = {"operation": name, "mechanism": identity, "contract": compiled["contract"]["id"],
                    "requestRole": compiled["request_role"], "resultRole": compiled["result_role"], "kind": compiled["kind"],
                    "scope": compiled["observation_scope"], "independence": "requires-separate-owner-and-frozen-truth-binding"}
        if native.get("conformance_suites"):
            from .semantic_conformance import prepare_suite
            suites = native["data"].setdefault("conformanceSuites", {})
            for descriptor in native["conformance_suites"]:
                if descriptor["id"] in suites:
                    raise OwnedFault("identity_collision", "Independent conformance suite identity is already owned")
                payload = prepare_suite(descriptor, native["data"].get("independentMeasurementOperations", {}))
                identity = resource("interop:conformance-suite", payload)
                suites[descriptor["id"]] = {"object": identity, "contract": payload["requiredContract"]["id"],
                    "scope": payload["scope"], "requiresActualIndependentExecution": True}
        if native.get("production_plans"):
            from .production_native import compile_production
            for descriptor in native["production_plans"]:
                if descriptor.get("kind") == "native-neutral-file":
                    descriptor = {**descriptor, "construction_asset_catalog": construction_assets}
                # Continuation bodies bind their own exact entry identity in
                # authenticated taskContext. Allocate it before compilation;
                # never embed an unmaterialized or future revision digest.
                identity = descriptor.get("identity") or self._identity()
                descriptor = {**descriptor, "mechanism_identity": identity}
                program = compile_production(item.derivative, self.namespace, descriptor, operations)
                operations[descriptor["operation"]] = mechanism(program, "native.program", descriptor["contract"], descriptor["max_input_bytes"], identity=identity)
                dependencies=[]
                if descriptor.get("kind")=="native-character-reconstruction":
                    for catalog in ("character_metric","character_standalone_clothing"):
                        for scopes in descriptor.get(catalog,{}).values():
                            for row in scopes.values():
                                if row["operation"] not in native["operations"].values():
                                    raise OwnedFault("incomplete_candidate","Creator Character acquisition operation lacks its exact owned program")
                                dependencies.append({"table":"mechanisms","id":row["operation"]})
                    records["mechanisms"][identity]["payload"]["dependencies"]=[root["id"] for root in dependencies]
                operation_exports[descriptor["operation"]] = {"object": operations[descriptor["operation"]], "contract": descriptor["contract"],
                    "policy": descriptor["export_policy"], "closureRoots": [{"table": "mechanisms", "id": operations[descriptor["operation"]]},*dependencies]}
                records["mechanisms"][operations[descriptor["operation"]]]["payload"]["mode"] = descriptor.get("mode", "creative")
                records["mechanisms"][operations[descriptor["operation"]]]["payload"]["inputDefaults"] = descriptor.get("input_defaults", {})
                if descriptor.get("kind") == "native-neutral-file":
                    # The host discovery input and this actual full-file
                    # compiler consume the same authenticated prior laws.
                    records["mechanisms"][operations[descriptor["operation"]]]["payload"]["cumulativeMechanismDiscovery"] = True
                if descriptor.get("continuation_protocol") is not None:
                    if descriptor["continuation_protocol"] != "asterion.continuation/1":
                        raise OwnedFault("unsupported_protocol", "Owned production task uses an unknown continuation protocol")
                    records["mechanisms"][identity]["payload"]["continuationProtocol"] = descriptor["continuation_protocol"]
                    records["mechanisms"][identity]["payload"]["requestDefaults"] = descriptor.get("request_defaults", {})
                    if descriptor.get("request_contract") is not None:
                        records["mechanisms"][identity]["payload"]["requestContract"] = descriptor["request_contract"]
        if item.derivative == "E09":
            from .preparation_native import source_program, native_record_program, preparation_contract, tokenizer_from_context
            prepared = native["data"].setdefault("nativePreparationOperations", {})
            for descriptor in native.get("production_plans", ()):
                if descriptor.get("kind") != "native-source-observation":
                    continue
                name = "acquire/prepare/" + descriptor["operation"]
                if name in operations:
                    raise OwnedFault("identity_collision", "The actual native source-preparation export already exists")
                extra = {}
                if descriptor["modality"] == "text":
                    context_id = operations[descriptor["entries"]["context"]]
                    context_program = records["objects"][records["mechanisms"][context_id]["payload"]["program"]]["payload"]
                    token_capacity = context_program["encoder"]["inputs"]["tokens"]["shape"][1]
                    tokenizer = tokenizer_from_context(context_program, maximum_tokens=token_capacity)
                    token_contract = {**preparation_contract(name + "/tokens"),
                        "inputs": {"text": native_role("asterion:actual-source-text", "native:text")},
                        "outputs": {key: native_role("asterion:actual-source-" + key, "native:record") for key in ("tokens", "mask", "tokenCount")}}
                    token_id = mechanism(tokenizer, "sequence.encode", token_contract, descriptor["max_input_bytes"])
                    extra = {"tokenizer_operation": token_id, "token_capacity": token_capacity,
                             "tokenizer": digest(context_program["tokenizer"])}
                contract_ = preparation_contract(name)
                program = source_program(self.namespace, descriptor, operations, **extra)
                identity = mechanism(program, "native.program", contract_, descriptor["max_input_bytes"])
                operations[name] = identity
                prepared[name] = {"mechanism": identity, "modality": descriptor["modality"], "canonicalWrite": False}
                if descriptor["modality"]=="geometry" and descriptor.get("geometry_patch") is not None:
                    prepared[name].update(automaticSpatialWindows=True,
                        geometryPatchPolicy=deepcopy(descriptor["geometry_patch"]),
                        geometryVisitSchedule="per-corpus-epoch",
                        fields=["positions","normals","texcoords","topology","faceArea",
                                "positionValid","normalValid","texcoordValid","faceValid"])
                if descriptor["modality"]=="geometry" and descriptor.get("geometry_events") is not None:
                    from .preparation_native import _GEOMETRY_EVENT_FIELDS
                    prepared[name].update(geometryEventPolicy=deepcopy(descriptor["geometry_events"]),
                        geometryVisitSchedule="per-corpus-epoch",geometryEventFields=list(_GEOMETRY_EVENT_FIELDS),
                        geometryEventGrammar="asterion.geometry-events/1")
                if descriptor["modality"]=="geometry" and descriptor.get("geometry_views") is not None:
                    prepared[name].update(geometryViewPolicy=deepcopy(descriptor["geometry_views"]),
                        geometryVisitSchedule="per-corpus-epoch",geometryViewFields=["reference_images","reference_valid","depth_images","depth_valid"],
                        geometryViewEvidence="derived-original-model-not-independent-calibration")
                if descriptor["modality"]=="geometry" and descriptor.get("geometry_surface") is not None:
                    prepared[name].update(geometrySurfacePolicy=deepcopy(descriptor["geometry_surface"]),
                        geometryVisitSchedule="per-corpus-epoch",geometrySurfaceFields=["brief_tokens","tokens","targets"],
                        geometrySurfaceEvidence="derived-original-static-surface-not-rig-or-physical-calibration")
                if descriptor["modality"]=="geometry" and descriptor.get("geometry_texture") is not None:
                    prepared[name].update(geometryTexturePolicy=deepcopy(descriptor["geometry_texture"]),
                        geometryVisitSchedule="per-corpus-epoch",geometryTextureFields=["media","material","brief_tokens"])
                operation_exports[name] = {"object": identity, "contract": contract_, "policy": descriptor["export_policy"],
                    "closureRoots": [{"table": "mechanisms", "id": identity}]}
                if descriptor["modality"]=="image":
                    # E01's actual corpus can learn global composition and
                    # native detail from the same authorized original. This is
                    # a separate operative preparation, not a metadata flag
                    # weakening the existing original-window contract.
                    artwork_name=name+"/artwork-multiscale"
                    artwork_contract=preparation_contract(artwork_name)
                    artwork_program=source_program(self.namespace,{**descriptor,"artwork_multiscale":True},operations)
                    artwork_identity=mechanism(artwork_program,"native.program",artwork_contract,descriptor["max_input_bytes"])
                    operations[artwork_name]=artwork_identity
                    prepared[artwork_name]={"mechanism":artwork_identity,"modality":"image","canonicalWrite":False,
                        "derivative":"E01","artworkScales":["overview","detail","mixed"],"sourceExtent":descriptor["source_extent"],
                        "fields":["media","valid","globalMedia","globalValid","originalShape","windowStart","windowValidExtent"]}
                    operation_exports[artwork_name]={"object":artwork_identity,"contract":artwork_contract,"policy":descriptor["export_policy"],
                        "closureRoots":[{"table":"mechanisms","id":artwork_identity}]}
                    # Distinct signed preparation for the Texturifier's
                    # actual same-source low/high texture supervision. The
                    # earlier multiscale operation retains its exact ABI.
                    texture_name=name+"/artwork-texture"
                    texture_contract=preparation_contract(texture_name)
                    texture_program=source_program(self.namespace,{**descriptor,"artwork_multiscale":True,"artwork_texture":True},operations)
                    texture_identity=mechanism(texture_program,"native.program",texture_contract,descriptor["max_input_bytes"])
                    operations[texture_name]=texture_identity
                    prepared[texture_name]={"mechanism":texture_identity,"modality":"image","canonicalWrite":False,
                        "derivative":"E01","sourceExtent":descriptor["source_extent"],"pairedTextureOriginal":True,
                        "fields":["media","valid","globalMedia","globalValid","originalShape","windowStart","windowValidExtent",
                                  "textureSource","textureResidual","textureValid","textureScale","textureLowShape"]}
                    operation_exports[texture_name]={"object":texture_identity,"contract":texture_contract,"policy":descriptor["export_policy"],
                        "closureRoots":[{"table":"mechanisms","id":texture_identity}]}
            # The full E01 architecture is independent from E09's ordinary
            # observation tile. Enroll a preparation at the precise learned
            # raster grid, not a shallow generic E09 tensor subsequently
            # rejected by the real E01 optimizer. Keep all earlier exports.
            from .preparation_native import artwork_corpus_preparation_profiles
            for operation,descriptor,base,image_profile in artwork_corpus_preparation_profiles(native.get("production_plans",())):
                channels,height,width=descriptor["source_extent"]
                names={}
                for kind,texture in (("artwork-multiscale",False),("artwork-texture",True)):
                    name=base+"/"+kind
                    if name in operations:raise OwnedFault("identity_collision","Artwork corpus preparation already exists")
                    contract_=preparation_contract(name)
                    program=source_program(self.namespace,{**descriptor,"artwork_texture":texture},operations)
                    identity=mechanism(program,"native.program",contract_,descriptor["max_input_bytes"])
                    operations[name]=identity
                    fields=["media","valid","originalShape","windowStart","windowValidExtent"]
                    if texture:fields.extend(["textureSource","textureResidual","textureValid","textureScale","textureLowShape"])
                    prepared[name]={"mechanism":identity,"modality":"image","canonicalWrite":False,"derivative":operation.split("/")[2],
                        "artworkScales":["overview","detail","mixed"],"sourceExtent":[channels,height,width],"architectureOperation":operation,
                        "pairedTextureOriginal":texture,"fields":fields}
                    operation_exports[name]={"object":identity,"contract":contract_,"policy":descriptor["export_policy"],
                        "closureRoots":[{"table":"mechanisms","id":identity}]}
                    names[kind]=name
                native["data"].setdefault("artworkCorpusTrainingProfiles",{})[operation]={
                    "sourceExtent":[channels,height,width],"preparations":names,"metadataPreparation":"acquire/prepare/native-record",
                    "imageProfile":image_profile,"acquisitionPerformed":False}
            from .preparation_native import geometry_corpus_preparation_profiles,_GEOMETRY_EVENT_FIELDS,geometry_role_preparations
            for operation,descriptor,name,geometry_profile in geometry_corpus_preparation_profiles(native.get("production_plans",())):
                if name in operations:raise OwnedFault("identity_collision","Geometry corpus preparation already exists")
                contract_=preparation_contract(name);program=source_program(self.namespace,descriptor,operations)
                identity=mechanism(program,"native.program",contract_,descriptor["max_input_bytes"])
                operations[name]=identity
                prepared[name]={"mechanism":identity,"modality":"geometry","canonicalWrite":False,"derivative":"E03",
                    "architectureOperation":operation,"geometryEventPolicy":descriptor["geometry_events"],"geometryViewPolicy":descriptor["geometry_views"],
                    "geometrySurfacePolicy":descriptor["geometry_surface"],"geometryTexturePolicy":descriptor["geometry_texture"],"geometryVisitSchedule":"per-corpus-epoch",
                    "geometryEventFields":list(_GEOMETRY_EVENT_FIELDS),"geometryViewFields":["reference_images","reference_valid","depth_images","depth_valid"],
                    "geometrySurfaceFields":["brief_tokens","tokens","targets"],"geometryTextureFields":["media","material","brief_tokens"],"geometryViewEvidence":"derived-original-model-not-independent-calibration"}
                operation_exports[name]={"object":identity,"contract":contract_,"policy":descriptor["export_policy"],
                    "closureRoots":[{"table":"mechanisms","id":identity}]}
                native["data"].setdefault("geometryCorpusTrainingProfiles",{})[operation]={
                    "preparation":name,"geometryProfile":geometry_profile,"rolePreparations":geometry_role_preparations(name),"geometryEventPolicy":descriptor["geometry_events"],
                    "geometryViewPolicy":descriptor["geometry_views"],"geometrySurfacePolicy":descriptor["geometry_surface"],"geometryTexturePolicy":descriptor["geometry_texture"],"acquisitionPerformed":False}
            if prepared:
                name = "acquire/prepare/native-record"
                contract_ = preparation_contract(name)
                identity = mechanism(native_record_program(), "native.program", contract_, 4 << 20)
                operations[name] = identity
                prepared[name] = {"mechanism": identity, "modality": "native-record", "canonicalWrite": False}
                operation_exports[name] = {"object": identity, "contract": contract_, "policy": native["profile_export"]["policy"],
                    "closureRoots": [{"table": "mechanisms", "id": identity}]}
        for descriptor in native.get("studies", ()):
            from ..knowledge_providers import native_study
            names = descriptor["operations"]
            if any(name not in operations for name in names):
                raise OwnedFault("unavailable_study_mechanism", "A study references an absent actual owned mechanism")
            payload = native_study(descriptor["payload"], records, mechanisms=[operations[name] for name in names])
            identity = resource("owned:mechanism-study", payload, identity=descriptor["id"])
            native["content"].setdefault("executable.mechanisms", []).append(identity)
        profile_id = native.get("profile_id") or self._identity()
        native["data"]={**native["data"],"constructionIdentityMap":dict(native.get("identities",{}))}
        if "collectionSource" in item.objective:
            native["data"]["collectionSource"]=dict(item.objective["collectionSource"])
        records["objects"][profile_id] = {"id": profile_id, "kind": "Object", "type": "asterion:profile",
            "payload": {"content": native["content"], "data": native["data"], "operations": operations}}
        exports = {**native.get("exports", {}), **operation_exports}
        resolver = native.get("resolver")
        if item.derivative != "K07" and not resolver:
            raise OwnedFault("unacquired", "Human-facing derivative requires its actual owned request resolver closure")
        if resolver:
            from dataclasses import asdict, is_dataclass
            from .tokenization import ByteTokenizer
            from .resolver_native import normalize_catalog, request_program, resolver_contract
            acquired = materialize_model(resolver["owned_model"], resolver.get("revision"), "E07")
            tokenizer = resolver["tokenizer"]
            if not isinstance(tokenizer, ByteTokenizer):
                tokenizer = ByteTokenizer(tokenizer["merges"])
            policy = asdict(resolver["policy"]) if is_dataclass(resolver["policy"]) else dict(resolver["policy"])
            catalog_source = dict(resolver["catalog"])
            if item.derivative == "K07":
                # The ordinary owned resolver reads the actual authority
                # catalog; canonical names and allocated IDs are not copied
                # into a separate human-facing taxonomy application.
                catalog_source["canonical_maintenance"] = True
            catalog = normalize_catalog(catalog_source, self.namespace, records)
            catalog_id = resource("owned:request-catalog", catalog)
            decoder = lower_decoder(acquired, {"type": "null"}, policy, tokenizer,
                token_capacity=resolver["token_capacity"], context_capacity=resolver["context_capacity"], schema_input="value_schema")
            decode_id = mechanism(decoder, "sequence.decode", resolver_contract(decoder=True), resolver["max_input_bytes"], acquired=acquired)
            compiled = request_program(self.namespace, catalog_id, decode_id)
            resolver_id = mechanism(compiled, "native.program", resolver_contract(), resolver["max_input_bytes"])
            operations["asterion.request.resolve"] = resolver_id
            export_policy = resolver.get("export_policy")
            if not isinstance(export_policy, dict):
                raise OwnedFault("incomplete_candidate", "Request resolver export requires actual policy")
            exports["asterion.request.resolve"] = {"object": resolver_id, "contract": resolver_contract(), "policy": export_policy,
                "closureRoots": [{"table": "mechanisms", "id": resolver_id}, {"table": "mechanisms", "id": decode_id},
                                 {"table": "objects", "id": catalog_id}]}
        export_descriptor = native.get("profile_export")
        if not export_descriptor or not all(key in export_descriptor for key in ("contract", "policy")):
            raise OwnedFault("incomplete_candidate", "Actual derivative export contract and policy are required")
        # All actual acquired graphs, including the owned request interpreter,
        # retain a separately granted native fitting route in the same file.
        # Construction emits source only; ordinary invocation remains pure.
        from .portable_acquisition import compile_acquisition, compile_architecture_acquisition
        acquisition = compile_acquisition(records, model_cache, numerical_policy=native.get("acquisition_policy"))
        if acquisition is not None:
            name = acquisition["operation"]
            if name in operations or name in exports:
                raise OwnedFault("identity_collision", "The file already defines its native parameter-acquisition operation")
            identity = mechanism(acquisition["program"], "tensor.acquire", acquisition["contract"], acquisition["maximumInputBytes"])
            body = records["mechanisms"][identity]["payload"]
            body["acquisitionGrantRequired"] = True
            body["effects"] = ["candidate:parameters"]
            operations[name] = identity
            native["data"].setdefault("nativeAcquisitionOperations", {})[name] = {
                "mechanism": identity, "program": body["program"], "source": "authenticated-operational-episodes",
                "graphs": sorted(acquisition["program"]["graphs"]), "parameters": sorted(acquisition["program"]["parameters"]),
                "canonicalWrite": False, "independentReleaseRequired": True}
            exports[name] = {"object": identity, "contract": acquisition["contract"], "policy": deepcopy(export_descriptor["policy"]),
                "closureRoots": [{"table": "mechanisms", "id": identity}]}
        structural = compile_architecture_acquisition(native.get("production_plans", ()), numerical_policy=native.get("acquisition_policy")) if item.derivative == "E09" else None
        if structural is not None:
            name = structural["operation"]
            if name in operations or name in exports:
                raise OwnedFault("identity_collision", "The file already defines its native architecture-acquisition operation")
            identity = mechanism(structural["program"], "tensor.acquire", structural["contract"], structural["maximumInputBytes"])
            body = records["mechanisms"][identity]["payload"]
            body.update(acquisitionGrantRequired=True, effects=["candidate:parameters"])
            operations[name] = identity
            native["data"].setdefault("nativeAcquisitionOperations", {})[name] = {"mechanism": identity, "program": body["program"],
                "source": "owned-architecture-corpus", "derivatives": structural["program"]["derivatives"],
                "canonicalWrite": False, "independentReleaseRequired": True}
            exports[name] = {"object": identity, "contract": structural["contract"], "policy": deepcopy(export_descriptor["policy"]),
                "closureRoots": [{"table": "mechanisms", "id": identity}]}
        # The writer builds the closure only after all new records have actual
        # hashes, recursively including the profile's operation/program roots.
        roots = list(export_descriptor.get("closureRoots", ()))
        roots.append({"table": "objects", "id": profile_id})
        roots.extend({"table": "mechanisms", "id": identity} for identity in operations.values())
        exports["asterion.profile"] = {**export_descriptor, "object": profile_id, "closureRoots": roots}
        request = {**self.publication, "profile": item.derivative, "records": records, "chunks": chunks,
                   "exports": exports, "ownedRoots": sorted(set(owned_roots)), "evidenceRoots": list(item.evidence_roots),
                   "validationReceipts": native.get("validationReceipts", []), "dependencies": native.get("dependencies", []),
                   "discovery": native.get("discovery", {})}
        if item.expected_revision:
            request["expectedRevision"] = item.expected_revision
        profile_witness = witnesses.get("witnesses", {}).get("profile_valid", {})
        return {"request": request, "materialized_closure": True,
                "native_profile_valid": witnesses.get("profile_valid") is True or profile_witness.get("verdict") == "true",
                "independent_witnesses": witnesses, "work_item": asdict_work(item)}

    def stage_portable(self, item, native, witnesses, budget):
        """Use actual file-owned emitted records/bodies without rebuilding them."""
        if native.get("assetTransfers"):
            raise OwnedFault("unmaterialized_closure", "Scoped source chunks must be copied before candidate staging")
        forbidden = {"native_entries", "native_codecs", "production_plans", "owned_models", "provider_models", "resolver"}
        if forbidden & native.keys():
            raise OwnedFault("incomplete_candidate", "A portable constructor output cannot defer an implementation to host domain builders")
        records, exports = native["records"], native["exports"]
        if set(records) != {"objects", "assertions", "relations", "mechanisms"}:
            raise OwnedFault("invalid_candidate", "Portable construction lacks its four actual native tables")
        profile_id = native["profile_id"]
        profile = records["objects"].get(profile_id)
        if not profile or profile.get("type") != "asterion:profile" or profile["payload"] != {"content":native["content"], "data":native["data"], "operations":native["operations"]}:
            raise OwnedFault("invalid_candidate", "Portable profile projection differs from its actual native object")
        if exports.get("asterion.profile", {}).get("object") != profile_id:
            raise OwnedFault("invalid_candidate", "Portable export does not reach the actual target profile")
        if item.derivative != "K07" and exports.get("asterion.request.resolve", {}).get("object") not in records["mechanisms"]:
            raise OwnedFault("unacquired", "Human-facing portable candidate has no actual request resolver mechanism")
        chunks = []
        for descriptor in native.get("chunks", ()):
            if "path" in descriptor and descriptor.get("hostMaterialized") is not True:
                raise OwnedFault("permission_denied", "An emitted file cannot name an ambient host chunk path")
            chunk = {key:value for key,value in descriptor.items() if key != "hostMaterialized"}
            if isinstance(chunk.get("bytes"), dict) and set(chunk["bytes"]) == {"nativeBytes"}:
                chunk["bytes"] = chunk["bytes"]["nativeBytes"]
            chunks.append(chunk)
        request = {**self.publication, "profile":item.derivative, "records":records, "chunks":chunks,
                   "exports":exports, "ownedRoots":native["ownedRoots"], "evidenceRoots":list(item.evidence_roots),
                   "validationReceipts":[], "dependencies":native.get("dependencies", []), "discovery":native.get("discovery", {})}
        if item.expected_revision:
            request["expectedRevision"] = item.expected_revision
        budget.charge(work=sum(len(table) for table in records.values()))
        return {"request":request, "materialized_closure":True, "native_profile_valid":False,
                "independent_witnesses":witnesses, "work_item":asdict_work(item)}

    def prepare(self, item, candidate, budget):
        """Materialize an actual private signed candidate before evaluation."""
        if self.budget is not None and self.budget is not budget:
            raise OwnedFault("invalid_scope","Materializer cannot switch the live construction grant")
        self.budget=budget
        prepared = self.stage(item, candidate, {}, budget)
        public = {key: prepared["request"][key] for key in ("namespace", "profile", "records", "exports", "ownedRoots", "evidenceRoots", "dependencies")}
        public["chunks"] = [{key: value for key, value in chunk.items() if key not in ("path", "bytes")}
                            for chunk in prepared["request"]["chunks"]]
        prepared["candidateDigest"] = digest(public)
        if not self.publication.get("stagingPath"):
            raise OwnedFault("unavailable_authority", "Construction requires an explicit private candidate staging destination")
        stage_request={**prepared["request"],"stagingPath":self.publication["stagingPath"]}
        if item.expected_revision:
            stage_request["baseFile"]=self.publication["path"]
        actual=self._host("nativeStageCandidate",self.library.stage_candidate,stage_request)
        if actual.get("state")!="private_unpublished_candidate" or actual.get("published") is not False:
            raise OwnedFault("invalid_staging", "Native host did not retain an actual private unpublished candidate")
        if any(not actual.get(key) for key in ("candidateFile","candidateSha256","namespace","revision","object","manifestChunk")):
            raise OwnedFault("invalid_staging", "Native candidate omitted its actual signed closure and byte identity")
        prepared["candidate"]=actual
        prepared["candidateMetadata"]={"owned_model_revision":candidate.get("owned_model_revision"),
            "evidence":candidate.get("evidence",list(item.evidence_roots)),"uncertainty":candidate.get("uncertainty",[]),
            "identities":candidate.get("native",{}).get("identities",{}),"status":candidate.get("status"),
            "construction":candidate.get("native",{}).get("construction"),"repair_attempts":candidate.get("repair_attempts",0)}
        from .creator import construction_status
        prepared["candidateMetadata"]["publicationStatus"]=construction_status(candidate.get("uncertainty",[]))
        if self.checkpoint is not None:
            self.checkpoint("prepared",prepared)
        return prepared

    def admit(self, prepared, verification):
        if verification.get("candidateDigest") != prepared["candidateDigest"]:
            raise OwnedFault("stale_receipt", "Independent construction witness does not bind the actual lowered candidate")
        if verification.get("candidateSha256")!=prepared["candidate"]["candidateSha256"] or verification.get("candidateRevision")!=prepared["candidate"]["revision"]:
            raise OwnedFault("stale_receipt", "Independent witness does not bind the actually executed private candidate bytes")
        witnesses = verification.get("witnesses", {})
        if verification.get("independent") is not True or witnesses.get("profile_valid", {}).get("verdict") != "true":
            raise OwnedFault("unaccepted_candidate", "Actual native profile has no independent admitted witness")
        admitted={**prepared,"independent_witnesses":verification,"native_profile_valid":True}
        if self.checkpoint is not None:
            self.checkpoint("admitted",admitted)
        return admitted

    def commit(self, staged, expected_revision, authority, grant):
        item = staged["work_item"]
        if item["authority"] != authority or item["grant"] != grant or item["expected_revision"] != expected_revision:
            raise OwnedFault("permission_denied", "Construction promotion differs from admitted owner scope")
        # Native host validates closure, profile, expected head and signing scope
        # again before the actual appendable neutral container is published.
        candidate=staged["candidate"]
        published = self._host("nativePublishCandidate",self.library.publish_candidate,{**self.publication,
            **{key:candidate[key] for key in ("candidateFile","candidateSha256","namespace","revision","manifestChunk")},
            "expectedRevision":expected_revision,"review":staged["independent_witnesses"]})
        required = ("namespace", "revision", "object", "manifestChunk")
        if any(not published.get(key) for key in required):
            raise OwnedFault("invalid_publication", "Native writer omitted the actual constructed-file identity")
        result = {key: value for key, value in published.items() if key not in ("signingKeyFile", "trustedKeys", "revokedKeys", "minimumEpochs")}
        if published.get("byteIdenticalToReviewedCandidate") is not True or published["revision"]!=candidate["revision"]:
            raise OwnedFault("stale_receipt", "Publication did not preserve the independently admitted exact candidate")
        result["independentReview"]=staged["independent_witnesses"]
        result["targetFile"] = {key: published[key] for key in required}
        if self.registration is not None:
            # Registration is a host-authorized step after actual publication.
            # No path, signing-key mechanism or owner capability comes from an
            # owned executable or is returned in a file's display state.
            envelope = {**self.publication, **self.registration, **{key: published[key] for key in required},
                        "method": "nativeRegisterConstructed", "path": staged["request"]["path"]}
            registered = self._host("nativeRegisterConstructed",self.session.request,envelope)
            handle = registered.get("targetFile", registered)
            if any(handle.get(key) != published[key] for key in required):
                raise OwnedFault("stale_receipt", "Constructed-file registration returned a different pinned target")
            result["targetFile"] = {key: handle[key] for key in (*required, "lease", "lease_epoch", "generation", "selector", "native_type") if key in handle}
            result["inspection"] = "registered"
        else:
            result["inspection"] = "unregistered"
        if self.checkpoint is not None:
            self.checkpoint("published",{**staged,"published":result})
        return result

    def associate(self, taxonomy, expected_revision, entry, character_revision, receipt):
        return self.association_committer(taxonomy=taxonomy, expected_revision=expected_revision,
                                          entry=entry, character_revision=character_revision, receipt=receipt)


def asdict_work(item):
    from dataclasses import asdict
    return asdict(item)
