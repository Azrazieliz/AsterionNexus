"""D18's existing E04 contact producer executes on actual portable signed files."""
from __future__ import annotations

from contextlib import ExitStack
from dataclasses import dataclass
import os
from pathlib import Path
from uuid import UUID

from .contracts import OwnedFault, digest
from .d18_impact_gate import _producer_rows
from .d18_projector_native import OPERATION
from .independent_package import IndependentPackageReader, Limits
from .native_experiments import ExperimentFile, NativeExperimentSession
from .ownership import MemoryOwner
from .wp04_d19_rejected_activation import _file_pin


KEY = "D18PortableContact"
OUTPUT = "d18-portable-contact-production"
SCHEMA = "asterion.d18-portable-contact/1"
ROLES = {"mechanics": "E04", "projector": "E09"}
PINS = {"namespace", "revision", "signedManifestChunk", "closureDigest", "size", "sha256"}
MATERIALIZE = "nativeMaterializePortable"


def fail(message):
    raise OwnedFault("incomplete_d18_portable", message)


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def route(experiments, scope, impact):
    if impact is None or impact["role"] != "portable":
        if scope is not None:
            fail("D18 portable contact authority cannot be borrowed by an unrelated gate")
        return None
    if (not isinstance(scope, dict) or set(scope) != {"schema", "files", "lease", "leaseEpoch"}
            or scope["schema"] != SCHEMA or not isinstance(scope["files"], dict) or set(scope["files"]) != set(ROLES)
            or not isinstance(scope["lease"], str) or not scope["lease"] or len(scope["lease"]) > 256
            or type(scope["leaseEpoch"]) is not int or scope["leaseEpoch"] < 0):
        fail("D18 portable gate needs exact signed E04/E09 input files and the original live lease")
    for pin in scope["files"].values():
        if (not isinstance(pin, dict) or set(pin) != PINS or not isinstance(pin["namespace"], str) or not pin["namespace"]
                or any(not _pin(pin[k]) for k in ("revision", "signedManifestChunk", "closureDigest", "sha256"))
                or type(pin["size"]) is not int or not 1 <= pin["size"] <= (1 << 53)):
            fail("D18 materialized package bytes and independently signed closure pins must be frozen before replay")
    motion, projector = (scope["files"][role] for role in ROLES)
    if (motion["namespace"] == projector["namespace"] or any(motion[k] != impact[k] for k in ("namespace", "revision"))
            or impact["kind"] != "g06Task"):
        fail("D18 portable route must exercise the actual ordinary E04 durable contact producer")
    candidate = experiments["candidate"]
    roster = candidate["steps"]
    reader = {"id": "d18-portable-contact-readers", "kind": "threeReaders", "file": impact["producer"],
              "includeReplay": False, "includeOptional": False}
    selected = next(i for i, step in enumerate(roster) if step.get("id") == impact["step"])
    recipe = roster[selected].get("recipe", {})
    spec = recipe.get("spec", {})
    authored = spec.get("request", {})
    source = authored.get("affineProjectorSource", {})
    motion_control = authored.get("nativeDynamics", {}).get("affineProjectorConstraints", {})
    captured = spec.get("pins", ())
    if (reader not in roster[:selected] or impact["producer"] not in candidate.get("immutableReceivers", ())
            or not isinstance(source, dict) or any(source.get(k) != projector[k] for k in ("namespace", "revision"))
            or source.get("lease") != scope["lease"] or source.get("lease_epoch") != scope["leaseEpoch"]
            or not isinstance(motion_control, dict) or motion_control.get("schema") != "asterion.spatial-hard-affine-contact-projection/1"
            or not any(isinstance(pin, dict) and (pin.get("namespace"), pin.get("revision"), pin.get("manifest")) ==
                       (projector["namespace"], projector["revision"], projector["signedManifestChunk"]) for pin in captured)):
        fail("D18 portable task must capture and use the exact original leased projector, after the three-reader physical reopening")
    return scope


def _read(path, options, pin, budget, limit, required=None):
    if _file_pin(path, limit, budget) != (pin["sha256"], pin["size"]):
        fail("D18 reopened package is not the exact physically materialized transport")
    with path.open("rb") as source, IndependentPackageReader(source, budget,
            limits=Limits(read_bytes=limit, closure_bytes=limit), revision=pin["revision"],
            trusted_keys=options["trustedKeys"], revoked_keys=options.get("revokedKeys", ()),
            minimum_epoch=options.get("minimumEpochs", {})) as reader:
        manifest = reader.report()
        closed = reader.closure(include_replay=False, include_optional=False)
        if (manifest["authority"] != "authorized-for-observation" or not closed["complete"]
                or any(manifest[k] != pin[k] for k in ("namespace", "revision", "signedManifestChunk"))
                or closed["closureDigest"] != pin["closureDigest"]):
            fail("D18 physical transfer changed the independently authenticated signed source or its operative closure")
        if required is not None:
            dependency = (UUID(required["namespace"]).bytes, bytes.fromhex(required["revision"]),
                          bytes.fromhex(required["signedManifestChunk"]))
            if not any(row[:3] == dependency and row[3] in (0, 2) for row in reader.selected.info["dependencies"]):
                fail("D18 portable E04 must contain the actual required signed E09 revision, not an ambient stand-in")
        reader.unchanged_source()


@dataclass(frozen=True)
class D18PortableHost:
    library: object
    donor_files: dict
    grant: object

    def prepare(self, scope, budget, grants, *, store, prior=None):
        """Actual separately authorized physical export; no producer execution or file replacement."""
        if "portable_materialization" not in grants or set(self.donor_files) != set(ROLES):
            fail("D18 portable generation needs the distinct host-authorized native materialization phase")
        targets, inputs = {}, {}
        for role, file in self.donor_files.items():
            pin = scope["files"][role]
            if (not isinstance(file, ExperimentFile) or file.profile != ROLES[role] or file.allowed_effects
                    or file.options.get("edit") or (file.namespace, file.revision) != (pin["namespace"], pin["revision"])):
                fail("D18 donor authority is not the exact read-only signed source")
            inputs[role] = file.validate()
            capability = file.operation_capabilities.get("d18-materialize-" + role)
            if (capability is None or capability.method != MATERIALIZE or capability.maximum_calls != 1
                    or capability.bindings.get("/maximumPortableBytes", 0) < pin["size"]):
                fail("D18 donor needs its separately authorized bounded portable destination")
            output = Path(capability.bindings["/path"])
            if prior is None and os.path.lexists(output):
                fail("An existing file cannot impersonate the current actual native D18 materialization")
            targets[role] = output
        if len(set(targets.values())) != 2 or set(targets.values()) & set(inputs.values()):
            fail("D18 portable materializer must copy two distinct real files away from both donor sources")
        steps = [{"id": role, "kind": "request", "file": role, "request": {"method": MATERIALIZE,
                 "hostBinding": "d18-materialize-" + role, "revision": scope["files"][role]["revision"]}}
                 for role in ROLES]
        recipe = {"schema": "asterion.native-experiment/1", "immutableReceivers": list(ROLES), "steps": steps}
        proof = {}
        with ExitStack() as lifetime:
            if prior is None:
                native = lifetime.enter_context(NativeExperimentSession(self.library, self.donor_files, primary="mechanics",
                    grant=self.grant, budget=budget, phase_grants=grants))
                outcome = lifetime.enter_context(native.run(recipe))
                evidence = store.capture(outcome, recipe, budget)
            else:
                owner = lifetime.enter_context(MemoryOwner(budget))
                outcome = store.restore(prior, recipe, budget, owner)
                evidence = prior
            for role, target in targets.items():
                pin = scope["files"][role]
                row = outcome.native_state["steps"][role]
                value, receipt = row["result"], row["observation"]
                if (target.samefile(inputs[role]) or receipt.get("operation") != MATERIALIZE
                        or receipt.get("hostBinding") != "d18-materialize-" + role or receipt.get("resultDigest") != digest(value)
                        or value.get("state") != "native_portable_materialization" or value.get("bytes") != pin["size"]
                        or value.get("sourceUnchanged") is not True or value.get("includedReplay") is not True
                        or value.get("includedOptional") is not False or value.get("manifestChunk") != pin["signedManifestChunk"]
                        or any(value.get(k) != pin[k] for k in ("namespace", "revision"))):
                    fail("D18 native materialization failed to preserve the exact signed donor")
                _read(target, self.donor_files[role].options, pin, budget, self.grant.read_bytes,
                      required=scope["files"]["projector"] if role == "mechanics" else None)
                proof[role] = {"physicalCopy": True, "nativeReceipt": receipt["resultDigest"], **pin}
        return {"schema": SCHEMA, "scope": digest(scope), "files": proof}, evidence


def admit(session, scope, impact, host, transport, budget):
    role = impact["producer"]
    pin, projector = (scope["files"][key] for key in ROLES)
    if session.primary != role or role not in session.files or session.files[role].profile != "E04":
        fail("D18 portable reopened source must be the actual primary ordinary E04 dependency producer")
    file = session.files[role]
    options = session.options[role]
    dependencies = options.get("dependencies", ())
    if (options.get("edit") or file.allowed_effects or not isinstance(dependencies, (list, tuple))
            or len(dependencies) != 1 or not isinstance(dependencies[0], dict)
            or dependencies[0].get("revision") != projector["revision"] or not isinstance(dependencies[0].get("path"), str)):
        fail("D18 portable runtime must reopen the one exact transported E09 dependency")
    source = Path(dependencies[0]["path"])
    if (not source.is_absolute() or source.resolve(strict=True) != source
            or file.path.samefile(host.donor_files["mechanics"].path)
            or source.samefile(host.donor_files["projector"].path) or source.samefile(file.path)):
        fail("D18 portable execution must open physical receiver copies, never the active donor paths")
    known = {(str(file.path.resolve(strict=True)), pin["revision"]): pin["namespace"],
             (str(source), projector["revision"]): projector["namespace"]}
    for capability in file.operation_capabilities.values():
        if capability.method != "nativeTask":
            continue
        rows = capability.bindings.get("/files", ())
        if (not isinstance(rows, (list, tuple)) or any(not isinstance(row, dict)
                or known.get((row.get("path"), row.get("revision"))) != row.get("namespace")
                or (row.get("path"), row.get("revision")) not in known for row in rows)):
            fail("D18 native durable tasks cannot borrow original donor paths or another mounted revision")
        if capability.operation in {"run", "submit"} and not any(
                row.get("namespace") == projector["namespace"] for row in rows):
            fail("D18 native task grant must retain the exact transported leased projector")
    if transport.get("scope") != digest(scope):
        fail("D18 actual materialization belongs to another independently frozen transfer")
    _read(file.path, options, pin, budget, session.grant.read_bytes, required=projector)
    _read(source, options, projector, budget, session.grant.read_bytes)
    return transport


def observe(outcome, scope, impact, budget):
    state = outcome.native_state
    witness = state.get("d18PortableTransport", {})
    if witness.get("schema") != SCHEMA or witness.get("scope") != digest(scope) or set(witness.get("files", {})) != set(ROLES):
        fail("D18 requires the actual separately authorized portable materialization on this trial")
    for role, proof in witness["files"].items():
        if proof.get("physicalCopy") is not True or not _pin(proof.get("nativeReceipt")) or any(
                proof.get(k) != value for k, value in scope["files"][role].items()):
            fail("D18 retained portable proof differs from its actual exact transferred input")
    reader = state.get("steps", {}).get("d18-portable-contact-readers", {})
    pin = scope["files"]["mechanics"]
    value = reader.get("result", {})
    if (reader.get("observation", {}).get("operation") != "actual_three_independent_readers"
            or value.get("comparison", {}).get("verdict") != "true" or len(value.get("observations", ())) != 3):
        fail("D18 actual E04 portable runtime must use the exact package reopened by three independent readers")
    for observation in value["observations"]:
        if (any(observation["report"].get(k) != pin[k] for k in ("namespace", "revision", "signedManifestChunk"))
                or observation["closure"].get("closureDigest") != pin["closureDigest"]):
            fail("D18 independent portable readers did not reopen the actual E04 mechanism used")
    operator = scope["files"]["projector"]
    leases = [row for row in _producer_rows(outcome, impact, budget) if row.get("operation") == OPERATION]
    if not leases or any((row.get("namespace"), row.get("revision"), row.get("lease"), row.get("lease_epoch")) !=
                      (operator["namespace"], operator["revision"], scope["lease"], scope["leaseEpoch"]) for row in leases):
        fail("D18 actual transported E04 production must use the exact retained live E09 lease, not a local fallback")
    return {"schema": SCHEMA, "files": witness["files"], "threeIndependentReopens": True,
            "actualPortableContactProduced": True, "sameExactProjectorLease": True}
