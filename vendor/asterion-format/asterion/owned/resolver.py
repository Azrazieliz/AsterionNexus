"""Deterministic owned linguistic resolution into actual guarded native operations.

Every file may own the same lawful immutable resolver chunks while retaining its
own authority, language contract and native catalog. A resolver is learned from
authorized aligned request/operation evidence, not supplied by an external LLM.
"""
from __future__ import annotations

from dataclasses import asdict
from fractions import Fraction
import json
from hashlib import sha256
import unicodedata

from .contracts import OwnedFault, canonical, digest
from .resolver_native import object_schema
from .structured import DecodePolicy, decode_values, validate
from .tokenization import ByteTokenizer


def selected_native_catalog(context, catalog, native_query, budget):
    """Ground actual selected native content without granting canonical editing."""
    selected = context.get("text_selection")
    handle = context.get("selection")
    if handle is None:
        return catalog
    if native_query is None or handle.get("namespace") != catalog["namespace"] or handle.get("revision") != catalog["revision"]:
        raise OwnedFault("unavailable_scope", "Selected content requires its exact owner and actual native read capability")
    if selected is not None and handle.get("selector") != selected.get("path"):
        raise OwnedFault("invalid_selection", "The literal range differs from its exact native field")
    response = native_query({"operation": "get", "namespace": handle["namespace"], "revision": handle["revision"],
        "kind": "objects", "id": handle["object"], "pointer": "", "limit": 1}, budget)
    records = response.get("records", [])
    if len(records) != 1 or records[0].get("id") != handle["object"]:
        raise OwnedFault("unavailable_scope", "The selected authored native object is unavailable")
    actual = records[0]

    def at(path):
        if not isinstance(path, str) or (path and not path.startswith("/")) or len(path) > 4096:
            raise OwnedFault("invalid_selection", "The native content pointer is invalid")
        if path == "":
            return actual
        value = actual
        try:
            for component in path[1:].split("/"):
                component = component.replace("~1", "/").replace("~0", "~")
                value = value[int(component)] if isinstance(value, list) else value[component]
        except (KeyError, IndexError, ValueError, TypeError) as error:
            raise OwnedFault("stale_receipt", "The selected native binding is no longer present") from error
        return value

    path = handle.get("selector", "")
    value = at(path)
    links = []
    if selected is not None:
        literal = value
        start, end = selected.get("start"), selected.get("end")
        if not isinstance(literal, str) or type(start) is not int or type(end) is not int or not 0 <= start < end <= len(literal):
            raise OwnedFault("invalid_selection", "The literal native Unicode text interval is invalid")
        encoded = literal.encode("utf-8")
        budget.charge(work=len(encoded) * 4 + len(literal))
        if sha256(encoded).hexdigest() != selected.get("sha256") or literal[start:end] != selected.get("text"):
            raise OwnedFault("stale_receipt", "The actual text differs from the selected source or quotation")
        links = selected.get("links")
        if not isinstance(links, list) or len(links) > 1024:
            raise OwnedFault("invalid_selection", "The selected native semantic context is unbounded")
        for link in links:
            budget.charge(work=1)
            if at(link["path"]) != link.get("native"):
                raise OwnedFault("stale_receipt", "The retained semantic context differs from its actual native source")
        value = selected
    objects = list(catalog["records"].get("objects", []))
    if not any(record["id"] == handle["object"] for record in objects):
        objects.append({"id": handle["object"], "queryable": True, "type": actual["type"]})
    return {**catalog, "records": {**catalog["records"], "objects": objects},
        "query_pointers": sorted(set(catalog["query_pointers"]) | {path} | {link["path"] for link in links}),
        "selected_native": {"object": handle["object"], "type": actual["type"], "path": path, "value": value}}


# Retained source callers use the same complete implementation.
selected_text_catalog = selected_native_catalog


def proposal_schema(context, catalog):
    """Derive syntax/permissions from the real pinned file, never from utterance keywords."""
    namespace = catalog["namespace"]
    if context["revisions"].get(namespace) != catalog["revision"]:
        raise OwnedFault("stale_receipt", "Resolver catalog differs from captured revision vector")
    queries = []
    for kind in ("objects", "assertions", "relations", "mechanisms"):
        ids = sorted(record["id"] for record in catalog["records"].get(kind, ()) if record.get("queryable", True))
        if ids:
            query = object_schema({"operation": {"const": "get"}, "kind": {"const": kind},
                                   "id": {"enum": ids}, "pointer": {"enum": catalog.get("query_pointers", [""])}})
            queries.append(object_schema({"kind": {"const": "query"}, "query": query}))
    if catalog.get("traversal_roles"):
        ids = sorted({record["id"] for records in catalog["records"].values() for record in records})
        if ids:
            query = object_schema({"operation": {"const": "traverse"}, "kind": {"const": "relations"},
                "id": {"enum": ids}, "role": {"enum": sorted(catalog["traversal_roles"])},
                "depth": {"type": "integer", "minimum": 1, "maximum": catalog["max_query_depth"], "maxDigits": 4}})
            queries.append(object_schema({"kind": {"const": "query"}, "query": query}))
    fields = catalog.get("editable_fields", {})
    if fields:
        changes = []
        for field, descriptor in sorted(fields.items()):
            changes.append(object_schema({"field": {"const": field}, "replacement": descriptor["schema"]}))
        queries.append(object_schema({"kind": {"const": "edit"}, "changes": {
            "type": "array", "items": {"oneOf": changes}, "minItems": 1, "maxItems": catalog["max_patch_changes"]}}))
    if context.get("creative_authorization") is not None:
        for operation, signature in sorted(catalog.get("creative_operations", {}).items()):
            queries.append(object_schema({"kind": {"const": "creative"}, "operation": {"const": operation},
                                          "inputs": signature["input_schema"]}))
    if catalog.get("canonical_maintenance"):
        canonical_catalog = catalog.get("canonical", {})
        if canonical_catalog.get("revision") != catalog["revision"] or canonical_catalog.get("complete") is not True:
            raise OwnedFault("stale_receipt", "Canonical syntax must come from the complete pinned native authority catalog")
        queries.extend(canonical_catalog["schemas"])
    for action, descriptor in sorted(context.get("construction_actions", {}).items()):
        queries.append(object_schema({"kind": {"const": "construction"}, "action": {"const": action},
                                      "parameters": descriptor["input_schema"]}))
    if not queries:
        raise OwnedFault("unavailable_scope", "No native operation is available in this captured scope")
    return {"oneOf": queries}


def compile_operation(proposal, context, catalog):
    namespace, revision = catalog["namespace"], catalog["revision"]
    if context["revisions"].get(namespace) != revision:
        raise OwnedFault("stale_receipt", "Captured native state changed")
    if proposal["kind"] == "query":
        query = {**proposal["query"], "revision": revision, "limit": catalog["query_limit"]}
        known = {record["id"] for records in catalog["records"].values() for record in records}
        if query["id"] not in known:
            raise OwnedFault("unavailable_referent", "Linguistic result references an unavailable native object")
        return {"kind": "query", "namespace": namespace, "query": query, "referents": [query["id"]]}
    if proposal["kind"] == "creative":
        if context.get("creative_authorization") is None:
            raise OwnedFault("permission_denied", "An open creative interpretation was not authorized")
        descriptor = catalog["creative_operations"].get(proposal["operation"])
        if not descriptor or not validate(proposal["inputs"], descriptor["input_schema"]):
            raise OwnedFault("semantic_incompatibility", "Creative input does not match the actual native operation")
        return {"kind": "creative", "namespace": namespace, "operation": proposal["operation"],
                "inputs": proposal["inputs"], "referents": sorted(descriptor.get("referents", []))}
    if proposal["kind"] == "construction":
        descriptor = context.get("construction_actions", {}).get(proposal["action"])
        if not descriptor or not validate(proposal["parameters"], descriptor["input_schema"]) or proposal["parameters"].get("instruction") != context["utterance"]:
            raise OwnedFault("permission_denied", "Construction differs from the actual captured signed action and semantic host choices")
        return {"kind": "construction", "namespace": namespace, "action": proposal["action"],
                "parameters": proposal["parameters"], "referents": sorted(descriptor["referents"])}
    if proposal["kind"] != "edit":
        raise OwnedFault("invalid_interpretation", "Unknown typed linguistic result")
    targets, seen, effects, reconciliation, preconditions = [], set(), set(), set(), []
    for change in proposal["changes"]:
        field = catalog["editable_fields"].get(change["field"])
        if field is None or not validate(change["replacement"], field["schema"]):
            raise OwnedFault("permission_denied", "Native edit field/type is outside captured authority")
        identity = (field["kind"], field["id"], field["pointer"])
        if identity in seen:
            raise OwnedFault("conflicting_interpretation", "A patch changes the same native field twice")
        seen.add(identity)
        effects.update(field["effects"])
        reconciliation.update(field["reconciliation"])
        preconditions.extend(field.get("preconditions", []))
        replacement = change["replacement"]
        if "unit_conversion" in field:
            selected = replacement["unit"]
            scale = field["unit_conversion"].get(selected)
            if scale is None:
                raise OwnedFault("semantic_incompatibility", "Requested unit is not convertible under the native contract")
            value = Fraction(str(replacement["value"])) * Fraction(scale["numerator"], scale["denominator"])
            replacement = float(value) if field.get("floating") else {"numerator": value.numerator, "denominator": value.denominator}
        targets.append({"kind": field["kind"], "id": field["id"], "pointer": field["pointer"],
                        "expected": field["current"], "replacement": replacement,
                        "authority": field["authority"], "evidence": sorted(field.get("evidence", []))})
    if not effects <= set(catalog["permitted_effects"]):
        raise OwnedFault("permission_denied", "Patch exceeds captured effect grant")
    return {"kind": "edit", "patch": {"namespace": namespace, "expected_revision": revision,
            "targets": sorted(targets, key=lambda x: (x["kind"], x["id"], x["pointer"])),
            "preconditions": sorted(preconditions, key=canonical), "protected": catalog.get("protected", {}),
            "reconciliation": sorted(reconciliation), "effects": sorted(effects), "retention": catalog["retention"],
            "interpreted_intent": context["utterance"]}}


def compile_interpretations(proposal, context, catalog, native_query, budget):
    """Use the same indexed canonical compiler as the portable native closure.

    The bridge is an existing native query capability, not a local ID allocator
    or a second canonical store. It returns all grounded alternatives, including
    alias and relationship ambiguity, before any owner-authorized publication.
    """
    if proposal.get("kind") != "canonical":
        return [compile_operation(proposal, context, catalog)]
    if not catalog.get("canonical_maintenance") or native_query is None or budget is None:
        raise OwnedFault("unavailable_scope", "Canonical interpretation requires the actual pinned native query capability")
    result = native_query({"operation": "canonicalCatalog", "namespace": catalog["namespace"],
                          "revision": catalog["revision"], "mode": "prepare",
                          "context": context, "action": proposal["action"]}, budget)
    if result.get("complete") is not True or result.get("revision") != catalog["revision"]:
        raise OwnedFault("resumable_pause", "Canonical native resolution is incomplete or changed revision")
    interpretations = result.get("interpretations")
    if not isinstance(interpretations, list) or len(interpretations) > 1024:
        raise OwnedFault("invalid_interpretation", "Canonical native compiler returned an invalid alternative set")
    return interpretations


class RequestResolver:
    def __init__(self, bundle, tokenizer, policy, catalog_reader, *, native_query=None):
        self.bundle, self.tokenizer, self.policy, self.catalog_reader = bundle, tokenizer, policy, catalog_reader
        self.native_query = native_query
        if bundle.model.spec.profile != "E07":
            raise OwnedFault("incompatible_resolver", "Resolver must own an acquired native language architecture")

    def resolve(self, context, budget):
        captured = dict(context)
        captured["utterance"] = unicodedata.normalize("NFC", captured["utterance"])
        if captured["numeric_policy"] != "strict-reference-v1" or captured["resolver_revision"] != self.bundle.revision:
            raise OwnedFault("stale_receipt", "Resolver or numerical policy differs from captured context")
        catalog = self.catalog_reader(captured, budget)
        catalog = selected_native_catalog(captured, catalog, self.native_query, budget)
        if catalog.get("canonical_maintenance"):
            if self.native_query is None:
                raise OwnedFault("unavailable_scope", "Canonical language resolution requires the existing native query capability")
            catalog = {**catalog, "canonical": self.native_query({"operation": "canonicalCatalog",
                "namespace": catalog["namespace"], "revision": catalog["revision"], "mode": "conversationSchema"}, budget)}
        schema = proposal_schema(captured, catalog)
        # Full context is retained and encoded; a capacity failure is explicit.
        # It is neither summarized by an external model nor silently truncated.
        input_record = {"context": captured, "native_catalog": catalog}
        tokens = self.tokenizer.encode(canonical(input_record).decode("utf-8"), bos=True, eos=True)
        budget.charge(work=len(tokens), reserve=len(tokens) * self.bundle.model.spec.context_width * 4)
        before = self.bundle.parameter_digest()
        try:
            import torch
            torch.use_deterministic_algorithms(True)
            with torch.inference_mode():
                native = self.bundle.model.intent(torch.tensor([tokens], dtype=torch.long))
                decoded = decode_values(self.bundle.model, self.tokenizer, native, schema, self.policy, budget)
        finally:
            budget.release(len(tokens) * self.bundle.model.spec.context_width * 4)
        if before != self.bundle.parameter_digest():
            raise OwnedFault("receiver_adaptation", "Conversational resolution changed owned mechanism parameters")
        interpretations, rejected = {}, []
        for candidate in decoded["values"]:
            try:
                for operation in compile_interpretations(candidate["value"], captured, catalog, self.native_query, budget):
                    interpretations[canonical(operation)] = operation
            except OwnedFault as failure:
                rejected.append({"code": failure.code, "details": failure.details})
        return {"complete": decoded["complete"], "interpretations": [v for _, v in sorted(interpretations.items())],
                "context_hash": digest(captured), "catalog_hash": digest(catalog), "resolver": self.bundle.revision,
                "policy": self.policy.revision, "decode": decoded.get("bounded_search"), "rejected": rejected}

    def acquisition_example(self, context, catalog, proposal, *, native_budget=None):
        """Aligned request→typed-operation supervision for authorized acquisition."""
        schema = proposal_schema(context, catalog)
        if not validate(proposal, schema):
            raise OwnedFault("invalid_evidence", "Annotated operation violates the actual native schema")
        compile_interpretations(proposal, context, catalog, self.native_query, native_budget)
        brief = self.tokenizer.encode(canonical({"context": context, "native_catalog": catalog}).decode("utf-8"), bos=True, eos=True)
        target = self.tokenizer.encode(canonical(proposal).decode("utf-8"), bos=True, eos=True)
        return {"brief_tokens": [brief], "tokens": [target[:-1]], "targets": [target[1:]],
                "lineage": {"context": digest(context), "catalog": digest(catalog), "operation": digest(proposal)}}


def infer_knowledge(bundle, context, request, schema, tokenizer, policy, *, native_validator):
    """E09 evidence→typed native state, then independent domain construction checks.

    Real media/owned operators are subsequently built by the matching provider.
    A generated textual description is not returned as operational knowledge.
    """
    if bundle.model.spec.profile != "E09":
        raise OwnedFault("incompatible_provider", "Knowledge induction needs actual E09 acquired reasoning")
    evidence = {"derivative": request["derivative"], "identity": request["identity"], "mode": request["mode"],
                "evidence": request["evidence"], "objective": request["objective"], "seed": request["seed"],
                "model_catalog": request.get("model_catalog")}
    tokens = tokenizer.encode(canonical(evidence).decode("utf-8"), bos=True, eos=True)
    import torch
    with torch.inference_mode():
        encoded = bundle.model.intent(torch.tensor([tokens], dtype=torch.long))
        proposals = decode_values(bundle.model.program, tokenizer, encoded, schema, policy, context.budget)
    if not proposals["complete"]:
        raise OwnedFault("resumable_pause", "Native knowledge construction frontier is incomplete", decode=proposals)
    accepted, unresolved = [], []
    for item in proposals["values"]:
        result = native_validator(request, item["value"], context)
        if result.get("complete") and result.get("operational_native_state"):
            accepted.append(result)
        else:
            unresolved.append(result)
    if len(accepted) != 1:
        raise OwnedFault("ambiguous" if accepted else "incomplete_candidate", "Native knowledge induction has unresolved operational alternatives", candidates=accepted, unresolved=unresolved)
    return accepted[0]
