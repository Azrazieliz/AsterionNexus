"""Selective reconstruction from an actual retained independent Knowledge file.

Only the existing host's owner-issued query lease can supply prior state. A
proposal selects exact observed objects/operations; it cannot provide their
bytes, policies, revision or replacement identity. The guarded native writer
materializes the existing baseFile, so unchanged media and model chunks stay
owned and byte-identical without copying a corpus or rebuilding a mechanism.
Current independent construction/quality obligations remain unchanged.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import asdict, replace
import uuid

from .owned.contracts import OwnedFault, canonical, digest


DOMAINS = {"K01": "character", "K02": "methodology", "K03": "theme", "K04": "style", "K05": "artist", "K06": "motion", "K07": "taxonomy"}
_PRESENTATION = ("title", "name", "palette", "legend", "dimensions", "duration", "mime", "frame", "units", "viewModes",
    "semanticRegions", "cyclic", "framesPerSecond", "attribution", "source", "evidence", "provenance")


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def _references(value):
    if isinstance(value, str):
        return (value,)
    if isinstance(value, list):
        return tuple(identity for child in value for identity in _references(child))
    return ()


class RetainedKnowledge:
    @classmethod
    def open(cls, item, context, budget):
        handles = () if context is None else getattr(context, "handles", ())
        selected = [handle for handle in handles if handle.role == "retained-knowledge" and handle.namespace == item.authority
            and handle.revision == item.expected_revision]
        if not selected:
            if item.objective.get("retainedCharacter") or item.objective.get("existingFile", {}).get("scope") == "read-only-retained-knowledge":
                fail("unavailable_retained_knowledge", "Existing Knowledge reconstruction has no exact owner-issued retained query capability")
            return None
        if len(selected) != 1 or item.expected_revision is None:
            fail("ambiguous_retained_knowledge", "Reconstruction must pin one exact independently owned predecessor")
        return cls(item, context, budget, selected[0])

    def __init__(self, item, context, budget, handle):
        self.item, self.context, self.budget, self.handle = item, context, budget, handle
        if handle not in context.handles or not context.is_pinned(handle.namespace, handle.revision) or handle.selector:
            fail("permission_denied", "Prior Knowledge needs its actual full-file query lease, exact revision and root selector")
        if not callable(getattr(context.backend, "_request", None)):
            fail("incompatible_host", "Retained native state requires the existing metered native host's exact JSON query boundary")
        self.records, self.asset_pins, self.operation_pins, self.pending_operations, self.protected = {}, {}, {}, set(), {}
        self.uncertainty_sources = set()
        self.profile = self.read("objects", handle.object_id)
        if self.profile.get("type") != "asterion:profile" or not isinstance(self.profile.get("payload"), dict):
            fail("incompatible_retained_knowledge", "The retained root is not its actual native computational profile")
        self.body = self.profile["payload"]
        domain = DOMAINS[item.derivative]
        if not isinstance(self.body.get("data", {}).get(domain), dict):
            fail("incompatible_retained_knowledge", "The predecessor has no actual requested native Knowledge domain")
        if item.derivative == "K01" and self.body["data"][domain].get("identity", {}).get("canonicalForm") != item.identity:
            fail("identity_scope", "The retained Character belongs to another established canonical identity")
        self.manifest = self.request({"operation": "manifestMetadata"}, handle.object_id)
        if self.manifest.get("schema") != "asterion.native-manifest-metadata/1" or self.manifest.get("complete") is not True \
                or self.manifest.get("canonicalMutation") is not False or self.manifest.get("profile") != item.derivative \
                or self.manifest.get("exports", {}).get("asterion.profile", {}).get("object") != handle.object_id:
            fail("incompatible_retained_manifest", "Prior closure policies must come from the actual complete signed manifest")
        expected = item.objective.get("retainedCharacter", {})
        if expected.get("manifestChunk", self.manifest["manifestChunk"]) != self.manifest["manifestChunk"]:
            fail("stale_receipt", "Retained Knowledge manifest changed after canonical association selection")
        self.identities = self.body["data"].get("constructionIdentityMap", {})
        self.operations = self.body.get("operations", {})
        if not isinstance(self.identities, dict) or not isinstance(self.operations, dict):
            fail("invalid_retained_knowledge", "Prior construction identities and operations must retain their actual native maps")
        for label, identity in (*self.identities.items(), *self.operations.items()):
            if not isinstance(label, str) or not label or not self.owned(identity):
                fail("foreign_identity", "A retained construction selector crosses its actual independent native namespace")
        self.allowed = {handle.object_id, *self.identities.values(), *self.operations.values()}
        for references in self.body.get("content", {}).values():
            for identity in _references(references):
                if not self.owned(identity):
                    fail("foreign_identity", "The actual retained content role has no independently owned native object")
                self.allowed.add(identity)
        pending = [self.body]
        while pending:
            value = pending.pop()
            self.budget.charge(work=1)
            if self.owned(value):
                self.allowed.add(value)
            elif isinstance(value, dict):
                pending.extend(value.values())
            elif isinstance(value, list):
                pending.extend(value)
        self.profile_digest = digest(self.profile)

    def owned(self, identity):
        if not isinstance(identity, str) or not identity.startswith(self.handle.namespace + ":"):
            return False
        try:
            return uuid.UUID(identity.split(":", 1)[1]).version == 4
        except ValueError:
            return False

    def request(self, selector, identity):
        if not self.owned(identity):
            fail("permission_denied", "A retained query cannot widen the source namespace")
        child = replace(self.handle, object_id=identity)
        # NativeContext's original handle is the registered profile. This is
        # an attenuation of its actual wildcard, query-only owner lease. The
        # native host rechecks that lease on every selected child read. Raw JSON
        # is essential: tensor_values conversion would change retained types.
        reply = self.context.backend._request({**selector, "method": "nativeQuery", "namespace": child.namespace,
            "revision": child.revision, "id": child.object_id, "lease": child.lease, "lease_epoch": child.lease_epoch,
            "generation": child.generation, "selector": child.selector}, self.budget)
        if reply.get("namespace") != child.namespace or reply.get("revision") != child.revision:
            fail("stale_receipt", "Actual retained native query returned another owner or revision")
        self.context.receipts.append({"kind": "retained-query", "parent": asdict(self.handle), "handle": asdict(child),
            "selector": selector, "receipt": reply.get("budget", reply.get("receipt"))})
        return reply

    def read(self, table, identity):
        if table not in ("objects", "assertions", "relations", "mechanisms"):
            fail("invalid_retained_record", "Retained knowledge uses the existing four native foundation kinds")
        key = (table, identity)
        if key not in self.records:
            reply = self.request({"operation": "get", "kind": table, "pointer": "", "limit": 1}, identity)
            records = reply.get("records", ())
            if reply.get("complete") is not True or len(records) != 1 or records[0].get("id") != identity:
                fail("unavailable_retained_record", "The actual selected predecessor record is absent or not completely observed", table=table, object=identity)
            self.budget.charge(reserve=len(identity) * 2 + 256, work=1)
            self.records[key] = records[0]
        return self.records[key]

    def selector(self, value, *, operation=None):
        allowed = {"namespace", "revision", "object"} | ({"operation"} if operation is not None else set())
        if not isinstance(value, dict) or set(value) != allowed or value.get("namespace") != self.handle.namespace \
                or value.get("revision") != self.handle.revision or value.get("object") not in self.allowed:
            fail("permission_denied", "Retained content must select one actual observed object under the exact predecessor capability")
        if operation is not None and (value.get("operation") != operation or self.operations.get(operation) != value["object"]):
            fail("unbound_retained_operation", "A retained operation must preserve its actual original name and mechanism identity")
        return value["object"]

    def catalog(self):
        operations = []
        for name, identity in sorted(self.operations.items()):
            reply = self.request({"operation": "get", "kind": "mechanisms", "pointer": "/payload/contract", "limit": 1}, identity)
            rows = reply.get("records", ())
            if reply.get("complete") is not True or len(rows) != 1 or rows[0].get("id") != identity or rows[0].get("present") is not True \
                    or not isinstance(rows[0].get("value"), dict):
                fail("unavailable_retained_contract", "The prior native operation has no actual fully observed typed contract", operation=name)
            operations.append({"operation": name, "namespace": self.handle.namespace, "revision": self.handle.revision,
                "object": identity, "contract": rows[0]["value"], "publicExport": name in self.manifest["exports"]})
        return {"schema": "asterion.retained-knowledge-input/1", "namespace": self.handle.namespace, "revision": self.handle.revision,
            "object": self.handle.object_id, "manifestChunk": self.manifest["manifestChunk"], "profile": self.item.derivative,
            "content": self.body.get("content", {}), "identities": self.identities, "operations": operations,
            "evidenceRoots": self.manifest["evidenceRoots"],
            "scope": "actual-read-only-predecessor", "currentIndependentAcceptance": "required"}

    def work_item(self):
        objective = dict(self.item.objective)
        identities = dict(self.identities)
        for label, identity in objective.get("identities", {}).items():
            if label in identities and identities[label] != identity:
                fail("identity_scope", "Current construction would replace a retained independent native identity", label=label)
            if not self.owned(identity):
                fail("foreign_identity", "Current construction identity map crosses its retained native namespace")
            identities[label] = identity
        objective["identities"] = identities
        objective["retainedKnowledge"] = self.catalog()
        objective["retained_native_state"] = self.body["data"]
        if not objective.get("counterexamples"):
            # A caller-supplied description cannot impersonate an actual prior
            # canonical file. Repair attempts separately retain their failed
            # candidate as previous_native_state and this exact canonical base.
            objective["previous_native_state"] = self.body["data"]
        return replace(self.item, objective=objective)

    def descriptor(self, descriptor):
        selector = descriptor.get("retainedObject")
        identity = self.selector(selector)
        record = self.read("objects", identity)
        payload = record.get("payload", {})
        if not isinstance(payload, dict) or record.get("kind", "Object") != "Object":
            fail("invalid_retained_representation", "The retained selection is not actual native Object content")
        observed = {"retainedObject": dict(selector), **{key: payload[key] for key in _PRESENTATION if key in payload}}
        # Hydrated metadata can be presented to role-specific constructors, but
        # neither that metadata nor a producer can replace the observed record.
        if set(descriptor) != {"retainedObject"} and descriptor != observed:
            fail("conflicting_retained_representation", "An unchanged representation cannot also supply edited native data, bytes or authority")
        return observed

    def _install(self, assembly, table, record):
        identity = record["id"]
        old = assembly.records[table].get(identity)
        if old is not None and old != record:
            fail("retained_content_conflict", "An explicitly retained native record was also reconstructed differently", object=identity)
        assembly.records[table][identity] = record
        self.budget.charge(work=1, output=len(canonical(record)))
        if identity not in self.uncertainty_sources:
            uncertainties = {key: value for key, value in (("record", record.get("uncertainty")),
                ("native", record.get("payload", {}).get("uncertainty"))) if value is not None}
            if uncertainties:
                assembly.uncertainty.append({"scope": "retained-native-record", "object": identity,
                    "source": {"namespace": self.handle.namespace, "revision": self.handle.revision},
                    "uncertainty": deepcopy(uncertainties), "independentCurrentAcceptance": "required"})
                self.uncertainty_sources.add(identity)

    def asset(self, assembly, label, descriptor, role):
        observed = self.descriptor(descriptor)
        identity = observed["retainedObject"]["object"]
        expected = self.identities.get(label)
        if expected is not None and expected != identity or label in assembly.identities and assembly.identities[label] != identity:
            fail("identity_scope", "Retained representation selection changes the established role's independent native identity", label=label)
        if expected is None and role is None:
            fail("unbound_retained_role", "An unchanged nested representation must retain its actual original construction label", label=label)
        if role is not None and identity not in _references(self.body.get("content", {}).get(role)):
            fail("incompatible_retained_role", "An unchanged representation must retain its actual prescribed content role", role=role)
        record = self.read("objects", identity)
        assembly.identities[label] = identity
        self._install(assembly, "objects", record)
        if role is not None and identity not in assembly.content.setdefault(role, []):
            assembly.content[role].append(identity)
        self.asset_pins[identity] = {"object": identity, "recordDigest": digest(record), "role": role, "label": label}
        self.protected[("objects", identity)] = record
        pending = [record["payload"]]
        while pending:
            value = pending.pop()
            self.budget.charge(work=1)
            if isinstance(value, dict):
                for name, child in value.items():
                    if name in ("operation", "taskOperation", "encoder") and isinstance(child, str) and child in self.operations:
                        self.pending_operations.add(child)
                    if name in ("resource", "palette", "legend") and self.owned(child):
                        resource = self.read("objects", child)
                        self.protected[("objects", child)] = resource
                    pending.append(child)
            elif isinstance(value, list):
                pending.extend(value)
        return identity

    def operation(self, assembly, specification):
        name = specification.get("operation")
        if not isinstance(name, str) or not name:
            fail("unbound_retained_operation", "Retaining an operation requires its actual source name")
        identity = self.selector(specification, operation=name)
        if assembly.has_operation(name):
            if assembly.operation(name) != identity:
                fail("identity_scope", "Reconstruction changed an explicitly retained operation identity", operation=name)
            return identity
        record = self.read("mechanisms", identity)
        payload = record.get("payload", {})
        if not isinstance(payload.get("contract"), dict) or not payload.get("body") or not payload.get("bodySha256") or not self.owned(payload.get("program")):
            fail("unavailable_retained_closure", "Retained intelligence needs its actual owned body, typed contract and native program")
        if record.get("type") == "owned:learned-closure" and (payload.get("acquisitionState") not in ("trained_candidate", "accepted")
                or not payload.get("acquisition") or not payload.get("evidence")):
            fail("unacquired_retained_intelligence", "A retained learned operation must preserve its actual acquired lineage, not initialized or undescribed parameters")
        program = self.read("objects", payload["program"])
        self._install(assembly, "mechanisms", record)
        self._install(assembly, "objects", program)
        if self.owned(payload.get("contractObject")):
            self._install(assembly, "objects", self.read("objects", payload["contractObject"]))
        label = "mechanism/" + name
        if label in assembly.identities and assembly.identities[label] != identity:
            fail("identity_scope", "A retained mechanism cannot be rebound to a replacement internal UUID")
        assembly.identities[label] = identity
        assembly.operations[name] = identity
        exported = self.manifest["exports"].get(name)
        if exported is not None:
            if exported["object"] != identity:
                fail("incompatible_retained_export", "Prior profile operation and actual signed export identify different native mechanisms")
            # Omit the old closureHash: the native writer resolves these actual
            # retained roots against the current candidate/profile. Policy and
            # contract bytes stay exactly those of the prior signed authority.
            assembly.exports[name] = {"object": identity, "contract": exported["contractHash"], "policy": exported["policy"],
                "closureRoots": [{"table": "mechanisms", "id": identity}, {"table": "objects", "id": program["id"]}]}
        self.operation_pins[name] = {"operation": name, "object": identity, "recordDigest": digest(record),
            "program": program["id"], "programDigest": digest(program), "export": exported}
        return identity

    def reconciliation(self, assembly, knowledge):
        """Keep actual old records needed by the selected native repair graph."""
        specification = knowledge.get("nativeReconciliation", {})
        rules = specification.get("rules", {})
        rules = rules.values() if isinstance(rules, dict) else rules
        for rule in rules:
            for reference in (*rule.get("reads", ()), *rule.get("writes", ())):
                self.budget.charge(work=1)
                table = reference.get("table")
                identity = assembly.identities.get(reference.get("id"), reference.get("id"))
                if table not in assembly.records or identity in assembly.records[table]:
                    continue
                if identity not in self.allowed:
                    fail("unbound_retained_reconciliation", "The reconstruction graph refers to no actual prior or newly constructed native record", object=identity)
                self._install(assembly, table, self.read(table, identity))

    def finish(self, assembly):
        for name in sorted(self.pending_operations):
            if not assembly.has_operation(name):
                self.operation(assembly, {"operation": name, "namespace": self.handle.namespace, "revision": self.handle.revision,
                    "object": self.operations[name]})
        for (table, identity), record in self.protected.items():
            if identity in assembly.records[table] and assembly.records[table][identity] != record:
                fail("retained_content_conflict", "A supposedly unchanged representation's actual native resource was replaced", object=identity)
        if digest(self.profile) != self.profile_digest:
            fail("stale_receipt", "Prior source knowledge was mutated while constructing its independent successor")
        assembly.data["retainedKnowledgeSource"] = {"schema": "asterion.retained-knowledge-construction/1",
            "namespace": self.handle.namespace, "revision": self.handle.revision, "object": self.handle.object_id,
            "manifestChunk": self.manifest["manifestChunk"], "representations": list(self.asset_pins.values()),
            "operations": list(self.operation_pins.values()), "currentIndependentAcceptance": "required",
            "historicalSourceUncertainty": self.body["data"].get("constructionUncertainty", []),
            "historicalUncertaintyScope": "pinned-prior-revision-not-a-current-completeness-witness"}
