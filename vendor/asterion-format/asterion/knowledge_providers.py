"""Owned Knowledge acquisition, native construction and portable operations.

Nothing is acquired, fitted, generated, or written when this module is imported.
Construction is an E09 provider operation under pinned evidence, native offers,
resource limits and an independent admission verifier. Source text remains
evidence: it is never promoted to operational knowledge merely by being stored.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import asdict
from hashlib import sha256
from pathlib import Path
from typing import Any, Mapping
import json
import math
import os
import re
import stat
import uuid

from .owned.contracts import OwnedFault, canonical, digest
from .owned.creator import WorkItem
from .owned.package import construct_digest, native_dispatch_body


KNOWLEDGE = {f"K{i:02}" for i in range(1, 8)}
DOMAIN = dict(zip(sorted(KNOWLEDGE), ("character", "methodology", "theme", "style", "artist", "motion", "taxonomy")))
SUBJECT_ORDER = ("SX", "HC", "HL", "HS", "EC", "ET", "BH", "SC", "BT", "BS", "BY", "AG", "SA", "SP")
IMAGE_ORDER = ("AC", "GE", "PO", "OF", "WP", "FR", "OR", "CA", "EN", "WE", "LI", "RT")
SCENERY_ORDER = ("EN", "WE", "LI", "FR", "OR", "CA")


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def keyed(values):
    if isinstance(values, dict):
        return deepcopy(values)
    result = {}
    for value in values:
        identity = value["id"]
        if identity in result:
            fail("duplicate_identity", "Native knowledge contains a duplicate identity", identity=identity)
        result[identity] = deepcopy(value)
    return result


def finite(value):
    if type(value) not in (int, float) or not math.isfinite(value):
        fail("invalid_numeric_content", "Native knowledge requires a finite quantity")
    return value


def pointer_segment(value):
    return str(value).replace("~", "~0").replace("/", "~1")


def source_pin(record):
    if not record.get("source") or not record.get("revision") or not record.get("rights"):
        fail("unavailable_evidence", "Knowledge evidence lacks source, exact revision or rights")
    return {key: record[key] for key in ("source", "revision", "rights")}


def native_study(study, records, *, mechanisms=()):
    """Bind a real study to retained native artifacts and owned mechanisms.

    Both Knowledge and Executable constructors use this payload. The UI resolves
    each referenced object through the same authoritative native selection path
    used by machine consumption. Evidence is retained with its actual admission
    state; constructing a study never confers a quality verdict.
    """
    result = deepcopy(study)
    objects = records.get("objects", {})
    declared = records.get("mechanisms", {})
    references = []
    for field in ("comparisons", "renderPasses", "boundaryComparisons"):
        for pair in result.get(field, ()):
            left, right = pair.get("reference", pair.get("before")), pair.get("generated", pair.get("after"))
            if left is None or right is None and field != "renderPasses":
                fail("incomplete_study", "A comparison needs actual retained source and construction artifacts", field=field)
            references.append(left)
            if right is not None:
                references.append(right)
            registration = pair.get("alignment", {}).get("imageRegistration")
            if registration is not None:
                if right is None or registration.get("schema") != "asterion.study-image-registration/1" \
                        or registration.get("coordinateSpace") != "pixel-centers":
                    fail("invalid_study_registration", "Registered studies require the actual paired image coordinate contract")
                for name, reference in (("reference", left), ("generated", right)):
                    expected = {"object": reference} if isinstance(reference, str) else reference
                    actual = registration.get(name, {})
                    if any(actual.get(key) != expected.get(key) for key in ("object", "nativePath", "projection")):
                        fail("stale_study_registration", "Registered comparisons must bind the exact retained source and rendering pass", side=name)
                matrix = registration.get("homography")
                if not isinstance(matrix, list) or len(matrix) != 3 or any(not isinstance(row, list) or len(row) != 3 for row in matrix):
                    fail("invalid_study_registration", "Actual native projective image map required")
                for row in matrix:
                    for coefficient in row:
                        finite(coefficient)
                for field in ("referenceExtent", "generatedExtent"):
                    extent = registration.get(field)
                    if not isinstance(extent, list) or len(extent) != 2 or any(type(n) is not int or not 0 < n <= 0xffffffff for n in extent):
                        fail("invalid_study_registration", "Registered images need their actual positive pixel extents", field=field)
                if finite(registration["maximumErrorPixels"]) < 0:
                    fail("invalid_study_registration", "The registration error tolerance cannot be negative")
                landmarks = registration.get("landmarks", ())
                if sum(row.get("partition") == "fit" for row in landmarks) < 4 or not any(row.get("partition") == "evaluation" for row in landmarks):
                    fail("unverified_study_registration", "Actual fit and separate evaluation landmark selectors are required")
                if any(row.get("partition") not in ("fit", "evaluation") for row in landmarks):
                    fail("invalid_study_registration", "Every registration landmark needs its actual fit or evaluation partition")
                for side in ("reference", "generated"):
                    reference = registration[side]
                    identity = reference["object"]
                    if identity not in objects:
                        fail("unavailable_study_artifact", "Registered source object is not retained", object=identity)
                    source = objects[identity].get("payload", {})
                    selectors = set()
                    for landmark in landmarks:
                        path = landmark.get(side + "Path")
                        if not isinstance(path, str) or not path.startswith("/") or path in selectors:
                            fail("invalid_study_registration", "Registration selects distinct actual source landmarks")
                        selectors.add(path)
                        selected = source
                        try:
                            for part in path[1:].split("/"):
                                key = part.replace("~1", "/").replace("~0", "~")
                                selected = selected[int(key)] if isinstance(selected, list) else selected[key]
                        except (KeyError, IndexError, ValueError, TypeError):
                            fail("unbound_study_registration", "Registration landmark is absent from the actual source", path=path)
                        if not isinstance(selected, list) or len(selected) != 2:
                            fail("invalid_study_registration", "Native registration landmark must contain its actual pixel coordinates", path=path)
                        for coordinate in selected:
                            finite(coordinate)
    references.extend(result.get("demonstrations", result.get("examples", ())))
    if not references:
        fail("unmaterialized_study", "A study must contain actual native demonstration or comparison artifacts")
    for reference in references:
        identity = reference if isinstance(reference, str) else reference.get("object")
        if identity not in objects:
            fail("unavailable_study_artifact", "Study references an absent independently retained native object", object=identity)
        payload = objects[identity].get("payload", {})
        if not any(payload.get(key) for key in ("resource", "paths", "layers", "regions", "vertices", "controls", "events", "drivers", "frames", "samples", "blocks", "text", "targetFile", "observations")):
            fail("unmaterialized_study", "Study artifact contains no actual native content", object=identity)
        if isinstance(reference, dict) and reference.get("nativePath") is not None:
            path = reference["nativePath"]
            if not isinstance(path, str) or not path.startswith("/layers/") or reference.get("projection", "isolate") not in ("isolate", "cumulative"):
                fail("unbound_rendering_pass", "Rendering passes select actual native layer stacks and preserve their construction order")
            selected = payload
            try:
                for part in path[len("/layers/"):].split("/layers/"):
                    if not part.isdecimal() or str(int(part)) != part:
                        raise ValueError("exact layer index")
                    selected = selected["layers"][int(part)]
            except (KeyError, IndexError, ValueError, TypeError):
                fail("unbound_rendering_pass", "Selected rendering pass is absent from the native construction", path=path)
    for mechanism in mechanisms:
        if mechanism not in declared or not declared[mechanism].get("payload", {}).get("program"):
            fail("unavailable_study_mechanism", "Study mechanism lacks its actual owned program", mechanism=mechanism)
    if mechanisms:
        result["mechanism"] = list(mechanisms)
    if not result.get("evidence"):
        fail("unsupported_study", "A study needs its exact source or production evidence")
    if result.get("status") in ("accepted", "validated") and not result.get("acceptanceWitness"):
        fail("unsupported_study_acceptance", "An accepted study requires its independent actual acceptance witness")
    return result


def _local_source_stamp(status):
    return status.st_dev, status.st_ino, status.st_size, status.st_mtime_ns, status.st_ctime_ns


def _pinned_local_evidence(path, size, expected, budget, *, retained):
    """Authenticate ordinary binary evidence without retaining original bytes.

    Original media paths are still carried for independently authenticated
    native reads. Text and native descriptors keep their existing projections.
    """
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
    with os.fdopen(fd, "rb", buffering=0) as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size != size:
            fail("invalid_evidence", "Construction source extent differs from its manifest")
        fingerprint, raw = sha256(), None
        if retained:
            budget.charge(work=size)
            raw = stream.read(size)
            if len(raw) != size:
                fail("corrupt_evidence", "Construction source ended before its pinned extent")
            fingerprint.update(raw)
        else:
            remaining = size
            while remaining:
                amount = min(remaining, 64 << 10)
                budget.charge(work=amount)
                block = stream.read(amount)
                if len(block) != amount:
                    fail("corrupt_evidence", "Construction original ended before its pinned extent")
                fingerprint.update(block)
                remaining -= amount
                del block
        budget.charge(work=1)
        if stream.read(1):
            fail("corrupt_evidence", "Construction source grew while reading")
        after = os.fstat(stream.fileno())
        if _local_source_stamp(before) != _local_source_stamp(after) or fingerprint.hexdigest() != expected:
            fail("corrupt_evidence", "Construction source changed or differs from its hash pin")
    return raw


class FileEvidenceResolver:
    """Resolve only explicit, already acquired evidence manifests.

    `authorize` is the host's current grant validator. Acquisition itself uses
    owned.data.acquire; this resolver cannot select an external source or obtain
    credentials. Byte identity is checked before decoding any native record.
    """
    def __init__(self, manifests, authorize, *, maximum_bytes):
        self.manifests = dict(manifests)
        self.authorize = authorize
        self.maximum_bytes = maximum_bytes

    def describe(self, roots, grant, budget):
        """Return authorized immutable input pins without reading source bytes.

        Source/provenance paths belong to their original canonical authority;
        the top-level local resolver paths and host access capabilities are
        excluded. A pin is input identity, never an observation, current byte
        check or acceptance witness. Normal resolution still verifies bytes.
        """
        host_only = {"path", "native", "text", "raw", "bytesData", "hostPath", "localPath", "cachePath",
            "fileDescriptor", "stream", "streamHandle", "accessToken", "headers", "credentials", "credentialRef",
            "signedUrl", "temporaryUrl", "downloadUrl"}
        rows, seen = [], set()
        for root in roots:
            budget.charge(work=1)
            if not isinstance(root, str) or not root or root in seen or root not in self.manifests:
                fail("unavailable_evidence", "An input descriptor needs unique exact authorized source roots", root=root)
            seen.add(root)
        for root in sorted(seen):
            record = self.manifests[root]
            self.authorize(grant, record, "knowledge-construction")
            source_pin(record)
            if record.get("root", root) != root or not isinstance(record.get("sha256"), str) \
                    or not re.fullmatch(r"[0-9a-f]{64}", record["sha256"]) or type(record.get("bytes")) is not int \
                    or not 0 <= record["bytes"] <= self.maximum_bytes or not isinstance(record.get("mime"), str) \
                    or "/" not in record["mime"] or any(character.isspace() for character in record["mime"]):
                fail("invalid_evidence", "An input descriptor must retain the actual root, content hash, bounded extent and MIME")
            manifest = {key: deepcopy(value) for key, value in record.items() if key not in host_only and key != "root"}
            row = {"root": root, "manifest": manifest, "revision": digest(manifest),
                "scope": "authorized-input-metadata-only", "byteVerificationRequired": True}
            budget.charge(output=len(canonical(row)))
            rows.append(row)
        return rows

    def __call__(self, roots, grant, budget):
        output = []
        for root in roots:
            if root not in self.manifests:
                fail("unavailable_evidence", "An exact construction source is unavailable", root=root)
            record = deepcopy(self.manifests[root])
            self.authorize(grant, record, "knowledge-construction")
            source_pin(record)
            path = Path(record["path"]).resolve(strict=True)
            size = record["bytes"]
            if type(size) is not int or not 0 <= size <= self.maximum_bytes:
                fail("invalid_evidence", "Construction source extent differs from its manifest", root=root)
            retained = record["mime"] in ("application/asterion-native+json", "text/markdown", "text/plain", "application/json")
            working = size if retained else min(size, 64 << 10)
            budget.charge(reserve=working + 1)
            try:
                raw = _pinned_local_evidence(path, size, record["sha256"], budget, retained=retained)
                record["root"] = root
                if record["mime"] == "application/asterion-native+json":
                    record["native"] = json.loads(raw)
                    canonical(record["native"])
                elif record["mime"] in ("text/markdown", "text/plain", "application/json"):
                    record["text"] = raw.decode("utf-8")
                output.append(record)
            finally:
                budget.release(working + 1)
        return output


class AcquiredModelResolver:
    """Resolve an owned model only through an authorized immutable registry.

    A creator-produced path is data, never access authority. The materializer
    subsequently rechecks every actual parameter/source chunk before lowering
    the model into the independent target file's portable closure.
    """
    def __init__(self, models, authorize, *, maximum_manifest_bytes=8 << 20):
        self.models, self.authorize = deepcopy(dict(models)), authorize
        self.maximum_manifest_bytes = maximum_manifest_bytes

    def context_descriptor(self):
        """Immutable registry identity for captured execution/recovery context."""
        models = [{"model": model, "revision": admitted["revision"], "profile": admitted["profile"],
            "entriesDigest": digest(admitted["entries"]) if "entries" in admitted else None,
            "tokenizerDigest": digest(admitted["tokenizer"]) if "tokenizer" in admitted else None}
            for model, admitted in sorted(self.models.items())]
        return {"schema": "asterion.knowledge-model-registry/1", "models": models, "revision": digest(models)}

    def catalog(self, item, budget):
        """Expose exact authorized registry selectors without host filesystem authority.

        These are the registry's actual offered model revisions and optional
        entry declarations. The normal resolver still verifies acquired state,
        complete lineage and immutable manifest bytes when a closure is selected.
        Catalog membership alone never proves competence or quality acceptance.
        """
        rows = []
        entry_fields = {"operation", "entry", "root", "contract", "native_adapter", "encode_context", "schema", "schema_input",
            "policy", "token_capacity", "context_capacity", "input_name", "text_only", "input_shapes", "output_extent",
            "steps", "maximum_steps", "max_input_bytes", "public", "export_policy"}
        for model, admitted in sorted(self.models.items()):
            budget.charge(work=1)
            self.authorize(item.grant, admitted, "knowledge-owned-intelligence")
            if not isinstance(model, str) or not model or admitted.get("profile") not in {f"E{index:02}" for index in range(1, 10)} \
                    or not isinstance(admitted.get("revision"), str) or not re.fullmatch(r"[0-9a-f]{64}", admitted["revision"]):
                fail("invalid_model_registry", "The authorized model catalog must retain actual immutable registry identities, profiles and revisions")
            row = {"model": model, "revision": admitted["revision"], "profile": admitted["profile"]}
            if admitted.get("entries") is not None:
                if not isinstance(admitted["entries"], (list, tuple)):
                    fail("invalid_model_registry", "Actual native entry descriptors must be declared by the authorized registry")
                row["entries"] = [{key: deepcopy(entry[key]) for key in entry_fields if key in entry} for entry in admitted["entries"]]
            budget.charge(output=len(canonical(row)))
            rows.append(row)
        return {"schema": "asterion.knowledge-model-catalog/1", "models": rows, "revision": digest(rows),
            "scope": "authorized-immutable-registry-selectors", "acquisitionVerificationRequired": True}

    def _verified_source(self, specification, item, budget):
        """One authorized manifest read shared by direct executable and Knowledge lowering."""
        model = specification.get("model")
        if model not in self.models or "owned_model" in specification:
            fail("permission_denied", "Native acquisition must select an actual authorized model registry identity")
        admitted = self.models[model]
        self.authorize(item.grant, admitted, "knowledge-owned-intelligence")
        root = Path(admitted["owned_model"]).resolve()
        path = root / "manifest.json"
        # This is the actual admitted authored/acquired topology. Bind the
        # extent, contents and canonical revision on one regular descriptor.
        fd = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
        with os.fdopen(fd, "rb", buffering=0) as stream:
            before = os.fstat(stream.fileno())
            size = before.st_size
            if not stat.S_ISREG(before.st_mode) or not 0 < size <= self.maximum_manifest_bytes:
                fail("resource_exhausted", "Owned model manifest exceeds its declared regular-file inspection extent")
            budget.charge(work=size, reserve=size + 1)
            try:
                raw = stream.read(size + 1)
                if len(raw) != size or _local_source_stamp(before) != _local_source_stamp(os.fstat(stream.fileno())):
                    fail("stale_receipt", "Owned model manifest changed during inspection")
                manifest = json.loads(raw)
                del raw
            finally:
                budget.release(size + 1)
        revision = digest(manifest)
        if revision != admitted["revision"] or specification.get("revision", revision) != revision:
            fail("stale_receipt", "Owned Knowledge model differs from its exact admitted manifest revision")
        profile = admitted["profile"]
        if manifest.get("origin") != "asterion-developed" or manifest.get("architecture", {}).get("profile") != profile:
            fail("incompatible_closure", "Knowledge model lineage/profile differs from its actual owned source")
        if manifest.get("state") not in ("trained_candidate", "accepted") or manifest.get("steps", 0) <= 0:
            fail("unacquired", "Initialized or absent parameters cannot become Knowledge intelligence")
        if not manifest.get("parameters") or not manifest.get("lineage") or not manifest.get("evidence_roots"):
            fail("incomplete_closure", "Knowledge intelligence lacks actual acquired parameters and source lineage")
        return model, admitted, root, manifest, revision, profile

    def initial_executable(self, specification, item, budget):
        """An executable's owned constructor, not a Knowledge clip, emits its operations."""
        if (type(specification) is not dict or set(specification) != {"model", "revision"}
                or type(specification["model"]) is not str or not specification["model"]
                or not isinstance(specification["revision"], str)
                or not re.fullmatch(r"[a-f0-9]{64}", specification["revision"])):
            fail("invalid_model_registry", "Initial executable requires the exact admitted model identity and revision")
        model, admitted, root, manifest, revision, profile = self._verified_source(specification, item, budget)
        if profile != item.derivative or profile not in {f"E{i:02}" for i in range(1, 10)}:
            fail("incompatible_closure", "Acquired seed topology and requested executable differ")
        return {"owned_model": str(root), "revision": revision, "profile": profile,
                "registryIdentity": model, "architecture": manifest["architecture"],
                "registeredTokenizer": deepcopy(admitted.get("tokenizer"))}

    def __call__(self, specification, item, context, budget, *, include_registered_tokenizer=False):
        model, admitted, root, manifest, revision, profile = self._verified_source(specification, item, budget)
        entries = deepcopy(specification.get("entries", ()))
        if not entries:
            fail("incomplete_closure", "Owned Knowledge model declares no actual inference entry")
        for entry in entries:
            if entry.get("entry") in ("sequence.decode", "sequence.encode"):
                if not admitted.get("tokenizer") or entry.get("tokenizer", admitted["tokenizer"]) != admitted["tokenizer"]:
                    fail("incompatible_tokenizer", "Knowledge decoder tokenizer must match actual acquired model lineage")
                entry["tokenizer"] = deepcopy(admitted["tokenizer"])
                if entry["entry"] == "sequence.decode" and profile == "E09" and entry.get("root", "program") != "program":
                    fail("incompatible_closure", "E09 Knowledge decoding must bind its actual native program sequence")
                if entry["entry"] == "sequence.decode" and profile == "E09":
                    entry["root"] = "program"
            if entry.get("public") and entry.get("export_policy") != item.objective["export_policy"]:
                fail("permission_denied", "Knowledge inference export differs from its actual owner policy")
        result = {"owned_model": str(root), "revision": revision, "profile": profile, "entries": entries,
                  "registryIdentity": model, "lineage": deepcopy(manifest["lineage"])}
        if include_registered_tokenizer:
            result["registeredTokenizer"] = deepcopy(admitted.get("tokenizer"))
        return result


def parse_concept_source(text, pin):
    """Recover the entire canonical selector and every SC source body.

    This compiler preserves the source's branch-plus-direct-leaf structure,
    immutable identifiers, aliases and disjoint authority. Extracted prose is
    explicitly acquisition evidence until an owned construction program is fit.
    """
    marker = re.search(r"^##\s+4\.\s+Canonical recursive selector hierarchy\s*$", text, re.M)
    if marker is None:
        fail("incompatible_source", "Canonical recursive selector section is absent")
    block = re.search(r"```json\s*\n(.*?)\n```", text[marker.end():], re.S)
    if block is None:
        fail("incompatible_source", "Canonical selector JSON is absent")
    taxonomy = json.loads(block.group(1))
    headings = list(re.finditer(r"^###\s+(SC\d+)\s+[—–-]\s+(.+?)\s*$", text, re.M))
    if not headings:
        fail("incompatible_source", "Canonical selectable SC entry registry is absent")
    section_end = re.search(r"^##\s+6\.", text[headings[-1].end():], re.M)
    final = headings[-1].end() + section_end.start() if section_end else len(text)
    entries = {}
    for index, heading in enumerate(headings):
        identity, name = heading.group(1), heading.group(2).strip()
        if identity in entries:
            fail("duplicate_identity", "SC identity occurs twice in the authoritative source", identity=identity)
        end = headings[index + 1].start() if index + 1 < len(headings) else final
        body = text[heading.end():end].strip()
        entries[identity] = {"id": identity, "name": name, "kind": "leaf", "canonical": True,
                             "sourceBody": body, "source": pin, "acquisitionState": "source-evidence"}
    taxonomy["entries"] = entries
    taxonomy["source"] = pin
    taxonomy["canonicalPaths"] = validate_taxonomy(taxonomy)
    taxonomy["selectionPolicy"] = {"uniformOverEligibleLeaves": True, "replacementAcrossCandidates": True,
                                    "unknownLiteralAdmission": "temporary-scoped-record",
                                    "crossCuttingViewsCreateCanonicalPaths": False}
    return taxonomy


def validate_taxonomy(taxonomy):
    nodes, entries = keyed(taxonomy["nodes"]), keyed(taxonomy["entries"])
    paths = {}
    active = set()
    # Iterative DFS keeps deep authored hierarchies independent of Python's
    # recursion limit, and materializes paths only for actual canonical leaves.
    route = []
    stack = [(root, False) for root in reversed(taxonomy["roots"])]
    while stack:
        identity, leaving = stack.pop()
        if leaving:
            route.pop()
            active.remove(identity)
            continue
        if identity in active:
            fail("cyclic_taxonomy", "Canonical hierarchy contains a cycle", identity=identity)
        if identity not in nodes:
            fail("unavailable_taxonomy_node", "Canonical branch is absent", identity=identity)
        active.add(identity)
        route.append(identity)
        node = nodes[identity]
        for leaf in node.get("leaves", ()):
            if leaf not in entries:
                fail("unavailable_taxonomy_leaf", "Canonical leaf body is absent", identity=leaf)
            if leaf in paths:
                fail("multiple_canonical_paths", "An SC identity has multiple canonical paths", identity=leaf)
            paths[leaf] = list(route)
        stack.append((identity, True))
        stack.extend((child, False) for child in reversed(node.get("children", ())))
    if set(paths) != set(entries):
        fail("taxonomy_registry_mismatch", "Canonical hierarchy and complete entry registry differ",
             absent=sorted(set(entries) - paths.keys()), unregistered=sorted(paths.keys() - entries.keys()))
    for alias in (*taxonomy.get("aliases", ()), *taxonomy.get("domains", ())):
        if not alias.get("targets") or any(target not in nodes and target not in entries for target in alias["targets"]):
            fail("invalid_alias", "A taxonomy alias points outside canonical content")
    return paths


def pools_for_taxonomy(taxonomy):
    nodes, entries = keyed(taxonomy["nodes"]), keyed(taxonomy["entries"])
    excluded = set(taxonomy.get("excludedLeaves", ()))
    # A shared branch must not expand once per path. Use iterative postorder
    # and reuse the exact eligible set for both the compiler and aliases.
    # This also diagnoses malformed cycles without relying on Python's stack.
    fixed_pool = {identity: ([] if identity in excluded or any(entry.get(key) is False
        for key in ("eligible", "canonical", "selectable")) else [identity])
        for identity, entry in entries.items()}
    # Exact variants stay independently addressable, but do not inflate
    # a delegated canonical population unless the source explicitly permits it.
    cache = {identity: ([] if entry.get("delegatedEligible") is False else fixed_pool[identity])
        for identity, entry in entries.items()}
    if set(nodes) & set(entries):
        fail("invalid_taxonomy", "A taxonomy branch and leaf share an identity")
    def pool(identity):
        active, stack = set(), [(identity, False)]
        while stack:
            current, leaving = stack.pop()
            if current in cache:
                continue
            if current not in nodes:
                fail("invalid_taxonomy", "Unknown Methodology branch or leaf", identity=current)
            targets = (*nodes[current].get("leaves", ()), *nodes[current].get("children", ()))
            if leaving:
                cache[current] = sorted({leaf for target in targets for leaf in cache[target]})
                active.remove(current)
                continue
            if current in active:
                fail("invalid_taxonomy", "Cyclic Methodology branch", identity=current)
            active.add(current)
            stack.append((current, True))
            stack.extend((target, False) for target in reversed(targets) if target not in cache)
        return cache[identity]
    branches, leaves = {}, {}
    precedence = {}
    def register(table, name, ids, rank=0):
        name = " ".join(name.casefold().split())
        key = (table is branches, name)
        if rank > precedence.get(key, rank):
            return
        if rank < precedence.get(key, rank):
            table.pop(name, None)
        precedence[key] = rank
        choices = table.setdefault(name, [])
        if ids not in choices:
            choices.append(ids)
    for identity, entry in entries.items():
        register(leaves, identity, fixed_pool[identity], -1)
        register(leaves, entry["name"], fixed_pool[identity])
    for identity, node in nodes.items():
        register(branches, identity, pool(identity), -1)
        register(branches, node["name"], pool(identity))
    # Canonical names outrank aliases/views, then owned semantic readings.
    # Preserve ambiguity within one level; never widen an empty exact pool.
    for field, rank in (("aliases", 1), ("domains", 1), ("semanticLexicon", 2)):
        for alias in taxonomy.get(field, ()):
            exact_leaf = alias.get("kind") == "leaf"
            ids = sorted(set(leaf for target in alias["targets"] for leaf in
                (fixed_pool[target] if exact_leaf and target in fixed_pool else pool(target))))
            table = leaves if exact_leaf else branches
            # A signed view ID is not a new canonical parent or selectable
            # leaf. Its scope is the union of the exact referenced pools.
            if alias.get("id"):
                register(table,alias["id"],ids,rank)
            for name in (*alias.get("terms", ()), *([alias["name"]] if alias.get("name") else [])):
                register(table, name, ids, rank)
    return {"all": sorted(set(leaf for root in taxonomy["roots"] for leaf in pool(root))),
            "branches": branches, "leaves": leaves}


class Assembly:
    def __init__(self, item, budget, namespace, *, source_records=(), observed_media_assets=None, retained=None):
        parsed = uuid.UUID(namespace)
        if parsed.version != 4:
            fail("invalid_namespace", "A Knowledge file requires an independently allocated UUIDv4 namespace")
        self.item, self.budget, self.namespace = item, budget, str(parsed)
        if item.authority != self.namespace:
            fail("authority_mismatch", "Canonical construction authority must equal the independently allocated target namespace; provenance is separate",
                 namespace=self.namespace, declared_authority=item.authority)
        self.identities = dict(item.objective.get("identities", {}))
        if any(not value.startswith(self.namespace + ":") for value in self.identities.values()):
            fail("foreign_identity", "Update identity registry crosses an independent file namespace")
        self.records = {kind: {} for kind in ("objects", "assertions", "relations", "mechanisms")}
        self.content, self.data, self.operations = {}, {}, {}
        self.pending_operations, self.owned_models = {}, []
        self.native_bindings = []
        self.chunks, self.owned_roots, self.exports = [], set(), {}
        self.uncertainty, self.dependencies = [], []
        self.source_records = {record["root"]: record for record in source_records}
        self.observed_media_assets = {} if observed_media_assets is None else observed_media_assets
        self.retained = retained
        if retained is not None:
            self.dependencies = deepcopy(retained.manifest["dependencies"])

    def source_label(self, prefix, value):
        """Keep an already materialized native identity's original source key."""
        if not isinstance(value, str) or not value.startswith(self.namespace + ":"):
            return prefix + value
        matches = [label for label, identity in self.identities.items() if identity == value and label.startswith(prefix)]
        if len(matches) != 1:
            fail("ambiguous_retained_identity", "An existing native identity has no unique original construction key", object=value, role=prefix)
        return matches[0]

    def identity(self, label):
        if label not in self.identities:
            self.identities[label] = self.namespace + ":" + str(uuid.uuid4())
        return self.identities[label]

    def has_operation(self, name):
        return name in self.operations or name in self.pending_operations

    def operation(self, name):
        if name in self.operations:
            return self.operations[name]
        if name in self.pending_operations:
            return self.pending_operations[name]
        fail("unavailable_operation", "Knowledge has no owned native operation", operation=name)

    def operation_contract(self, name):
        if name in self.operations:
            return self.records["mechanisms"][self.operations[name]]["payload"]["contract"]
        for descriptor in self.owned_models:
            for entry in descriptor["entries"]:
                if entry["operation"] == name:
                    return entry["contract"]
        fail("unacquired_operation", "Knowledge operation has no actual native role contract", operation=name)

    def record(self, table, label, type_, payload, *, evidence=()):
        identity = self.identity(label)
        record = {"id": identity, "kind": {"objects": "Object", "assertions": "Assertion",
                  "relations": "Relation", "mechanisms": "Mechanism"}[table], "type": type_,
                  "payload": payload, "authority": self.item.authority, "evidence": list(evidence)}
        self.budget.charge(work=1, output=len(canonical(record)))
        if identity in self.records[table] and self.records[table][identity] != record:
            fail("identity_collision", "Construction attempted two different records under one identity", identity=identity)
        self.records[table][identity] = record
        return identity

    def object(self, label, type_, payload, *, role=None, evidence=(), binding=None, target_pointer="/payload", preserve=()):
        identity = self.record("objects", label, type_, payload, evidence=evidence)
        if role:
            if identity not in self.content.setdefault(role, []):
                self.content[role].append(identity)
        if binding is not None:
            self.native_bindings.append({"table": "objects", "id": identity, "source": binding,
                "target": target_pointer, "preserve": list(preserve)})
        return identity

    def bytes(self, raw, *, kind=6):
        raw = bytes(raw)
        self.budget.charge(work=len(raw), output=len(raw))
        native_hash = construct_digest(kind, raw)
        if native_hash not in self.owned_roots:
            self.chunks.append({"kind": kind, "bytes": list(raw), "expectedSha256": sha256(raw).hexdigest()})
            self.owned_roots.add(native_hash)
        return {"chunk": native_hash, "kind": kind, "bytes": len(raw)}

    def asset(self, label, descriptor, *, role=None):
        """Copy actual bytes or actual native buffers into this independent file."""
        if "retainedObject" in descriptor:
            if self.retained is None:
                fail("unavailable_retained_knowledge", "An unchanged representation has no actual retained predecessor capability")
            return self.retained.asset(self, label, descriptor, role)
        if "observedMedia" in descriptor:
            name = descriptor["observedMedia"]
            actual = self.observed_media_assets.get(name)
            if actual is None or actual.get("origin") != "observed-input" or actual.get("state") != "materialized-evidence" \
                    or actual.get("claimsCanonicalTruth") is not False or any(field in descriptor for field in ("path", "bytesData")):
                fail("permission_denied", "An observed representation must select an actual admitted original media resource without adding host authority")
            roots, original = actual["evidence"], actual["descriptor"]
            if not roots or not set(roots) <= set(self.item.evidence_roots):
                fail("permission_denied", "Observed media cannot widen the independent file's authorized evidence")
            matches = [record for root, record in self.source_records.items() if root in roots and record.get("sha256") == original["sha256"]
                and record.get("bytes") == original["bytes"] and record.get("mime") == original["mime"] and record.get("path")]
            if len(matches) != 1:
                fail("unavailable_representation", "The observed media has no unique actual authorized original source to copy")
            source = matches[0]
            # The path is minted here from the already authorized source
            # resolver, never from a generated descriptor. The ordinary copy
            # below rechecks all original bytes before owning their chunks.
            for field in ("mime", "sha256", "bytes"):
                if field in descriptor and descriptor[field] != source[field]:
                    fail("stale_receipt", "Observed representation metadata differs from its actual source", field=field)
            descriptor = {**descriptor, **{key: source[key] for key in ("path", "mime", "sha256", "bytes")}, "evidence": list(roots),
                "provenance": {"declared": deepcopy(descriptor.get("provenance")),
                    "observedMedia": {"name": name, "source": deepcopy(actual["resource"]), "sha256": source["sha256"],
                        "mode": "copied-original-evidence", "claimsIndependentConstruction": False, "claimsCanonicalTruth": False}}}
        payload = deepcopy(descriptor.get("native", {}))
        evidence = descriptor.get("evidence", ())
        if descriptor.get("path"):
            path = Path(descriptor["path"])
            size = path.stat().st_size
            if size != descriptor["bytes"]:
                fail("corrupt_representation", "Native representation byte extent changed")
            source_hash = sha256()
            references = []
            with path.open("rb") as stream:
                while raw := stream.read(4 << 20):
                    source_hash.update(raw)
                    references.append(self.bytes(raw))
            if source_hash.hexdigest() != descriptor["sha256"]:
                fail("corrupt_representation", "Native representation bytes changed")
            resource = self.object(label + "/resource", "native:resource", {"mime": descriptor["mime"], "size": size,
                "sha256": descriptor["sha256"], "chunks": references, "filename": descriptor.get("filename", path.name)})
            payload.update(resource=resource, mime=descriptor["mime"], bytes=size, sha256=descriptor["sha256"])
        elif "bytesData" in descriptor:
            raw = bytes(descriptor["bytesData"])
            if not raw or sha256(raw).hexdigest() != descriptor["sha256"]:
                fail("corrupt_representation", "Inline representation lacks actual checked bytes")
            resource = self.object(label + "/resource", "native:resource", {"mime": descriptor["mime"], "size": len(raw),
                "sha256": descriptor["sha256"], "chunks": [self.bytes(raw)]})
            payload.update(resource=resource, mime=descriptor["mime"], bytes=len(raw), sha256=descriptor["sha256"])
        elif not any(payload.get(field) for field in ("paths", "layers", "regions", "vertices", "controls", "events", "drivers", "blocks", "samples", "frames", "pixels")):
            fail("unmaterialized_representation", "An asset descriptor contains no native buffers or bytes", label=label)
        payload.update({key: deepcopy(descriptor[key]) for key in ("title", "palette", "legend", "dimensions", "duration",
                        "semanticRegions", "viewModes", "frame", "units", "actions", "provenance", "exports", "score", "alignment",
                        "frames", "framesPerSecond", "cyclic", "stems", "attribution", "source") if key in descriptor})
        payload["evidence"] = list(evidence)
        if payload.get("vertices") is not None and payload.get("faces") is not None:
            vertices, faces = payload["vertices"], payload["faces"]
            if not vertices or not faces or any(len(vertex) != 3 for vertex in vertices):
                fail("invalid_native_topology", "Native mesh requires actual three-dimensional vertices and faces", label=label)
            adjacency = [[] for _ in vertices]
            for face_index, face in enumerate(faces):
                if len(face) != 3 or len(set(face)) != 3 or any(type(index) is not int or not 0 <= index < len(vertices) for index in face):
                    fail("invalid_native_topology", "Native triangulated surface has an invalid incidence", label=label, face=face_index)
                for index in face:
                    adjacency[index].append(face_index)
            if payload.get("vertexFaces") is not None and payload["vertexFaces"] != adjacency:
                fail("invalid_native_topology", "Stored native incidence index disagrees with actual faces", label=label)
            payload["vertexFaces"] = adjacency
        source_id = self.identity(label)
        if payload.get("resource") and not payload.get("exports"):
            formats = {"image/png": "png", "image/apng": "apng", "image/jpeg": "jpg", "image/webp": "webp",
                       "audio/wav": "wav", "audio/x-wav": "wav", "audio/flac": "flac", "audio/mpeg": "mp3",
                       "audio/ogg": "ogg", "video/mp4": "mp4", "video/webm": "webm", "model/gltf-binary": "glb",
                       "text/plain": "txt", "text/markdown": "markdown", "image/svg+xml": "svg"}
            if payload.get("mime") in formats:
                format_ = formats[payload["mime"]]
                filename = re.sub(r"[^A-Za-z0-9._-]+", "_", label)[:80] + "." + format_
                payload["exports"] = [{"format": format_, "label": format_.upper(), "resource": payload["resource"], "filename": filename}]
        if not payload.get("exports"):
            codec = None
            if payload.get("paths") or payload.get("layers"):
                codec = {"schema": "asterion.codec/1", "format": "png", "input": "media", "layout": "native-illustration"}
                media = V("sourceNative")
            elif payload.get("pixels"):
                codec = {"schema": "asterion.codec/1", "format": "png", "input": "media", "layout": "NCHW", "sampleDomain": "signed-unit"}
                media = G(V("sourceNative"), "/pixels")
            elif payload.get("vertices") and (payload.get("faces") or payload.get("triangles")):
                codec = {"schema": "asterion.codec/1", "format": "glb", "input": "media"}
                # Give the codec the signed flat native authority, not a legacy
                # part projection that silently changes modern skin and morphs.
                media = Obj(Filter(Entries(V("sourceNative")),
                    Q("in", At(V("item"), C(0)), C(["id", "name", "vertices", "faces", "triangles", "normals", "tangents",
                        "uv", "uvSets", "texcoords", "colors", "material", "materials", "faceMaterials", "joints", "joint_indices",
                        "weights", "skeleton", "inverse_bind_matrices", "matrixConvention", "morphTargets", "morph_targets",
                        "morphWeights", "morph_weights", "transform", "space", "deformation"]))))
            elif payload.get("samples") and payload.get("sampleRate"):
                codec = {"schema": "asterion.codec/1", "format": "wav", "input": "media", "layout": "TC",
                         "sampleRate": payload["sampleRate"], "bitDepth": payload.get("bitDepth", 24), "sampleDomain": "signed-unit"}
                samples = G(V("sourceNative"), "/samples")
                multichannel = G({"op": "match", "value": At(samples, C(0)), "pattern": {"$var": "sample", "$type": "array"}}, "/matched")
                channels = T(multichannel, Len(At(samples, C(0))), C(1))
                media = Require(Q("eq", G(V("sourceNative"), "/sampleRate"), C(payload["sampleRate"])),
                    R(shape=List(Len(samples), channels), values=Fold(samples, C([]),
                        Concat(V("acc"), T(multichannel, V("item"), List(V("item")))))), "owned-audio-codec-rate-binding")
            if codec:
                format_ = codec["format"]
                codec_operation = "encode/" + label + "/" + format_
                self.program(codec_operation, codec, ordinary_contract("codec", format_, ["media"], ["bytes", "mime", "sha256", "format"]))
                filename = re.sub(r"[^A-Za-z0-9._-]+", "_", label)[:80] + "." + format_
                operation = "export/" + label + "/" + format_
                construction = R(source=C(source_id), revision=I("/revision"), format=C(format_), nativeStateRetained=C(True))
                query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=I("/revision"), id=C(source_id), limit=C(1))}
                encoded = G({"op": "native.invoke", "request": R(operation=C(codec_operation), revision=C("self"), inputs=R(media=media))}, "/result")
                seed = R(revision=I("/revision"), source=C(source_id), format=C(format_), nativeHash={"op": "digest", "domain": "native-export-source/v1", "value": V("sourceNative")})
                wrapper = Program(Require(Both(Q("eq", I("/object"), C(source_id)), Q("eq", I("/format"), C(format_))), L([
                    ("sourcePage", query),
                    ("sourceNative", Require(Q("eq", Len(G(V("sourcePage"), "/records")), C(1)), G(At(G(V("sourcePage"), "/records"), C(0)), "/payload"), "current-native-export-source")),
                    ("exportID", {"op": "identity", "namespace": C(self.namespace), "seed": seed, "stream": "export-resource/" + label + "/" + format_}),
                    ("previewID", {"op": "identity", "namespace": C(self.namespace), "seed": seed, "stream": "export-view/" + label + "/" + format_}),
                    ("encoded", encoded)],
                    R(artifacts=List(R(id=V("exportID"), bytes=G(V("encoded"), "/bytes"), mime=G(V("encoded"), "/mime"),
                                      sha256=G(V("encoded"), "/sha256"), filename=C(filename), construction=construction)),
                      objects=List(R(id=V("previewID"), kind=C("Object"), type=C("native:export-projection"), authority=C(self.item.authority),
                        payload=R(resource=V("exportID"), mime=G(V("encoded"), "/mime"), title=G(V("sourceNative"), "/title", C(label)),
                                  source=C(source_id), construction=construction))),
                      previewObject=V("previewID"), resource=V("exportID"), mime=G(V("encoded"), "/mime"), filename=C(filename), construction=construction)),
                    "export-bound-native-source"))
                self.program(operation, wrapper, ordinary_contract("export", format_, ["object", "format", "revision"],
                    ["artifacts", "objects", "previewObject", "resource", "mime", "filename", "construction"]), dependencies=[source_id])
                payload["exports"] = [{"format": format_, "label": format_.upper(), "operation": operation, "filename": filename}]
        return self.object(label, descriptor.get("type", "native:representation"), payload, role=role, evidence=evidence)

    def program(self, name, program, contract, *, dependencies=(), effects=(), role=None, creative=False, kernel=None):
        if self.has_operation(name):
            fail("identity_collision", "Two Knowledge closures claim the same operation", operation=name)
        if program.get("schema") not in ("asterion.program/1", "asterion.codec/1", "asterion.mechanics/1", "asterion.transport/1", "asterion.inverse-transport/1") and program.get("version") != 1:
            fail("invalid_owned_program", "A Knowledge operation requires an actual portable program", operation=name)
        contract = deepcopy(contract)
        if effects and contract.get("effects") and set(effects) != set(contract["effects"]):
            fail("effect_contract_mismatch", "Owned operation effects differ from its actual native contract", operation=name)
        effects = tuple(effects or contract.get("effects", ()))
        contract["effects"] = list(effects)
        inferred = {"asterion.program/1": "native.program", "asterion.codec/1": "media.encode", "asterion.mechanics/1": "mechanics.program",
                    "asterion.transport/1": "media.transport", "asterion.inverse-transport/1": "media.inverse-transport"}.get(program.get("schema"), "tensor.program")
        kernel = kernel or inferred
        if kernel != inferred and not (inferred == "media.encode" and kernel == "media.decode"):
            fail("invalid_owned_kernel", "Owned program kind does not match the declared generic kernel", operation=name)
        program_id = self.object("program/" + name, {"native.program": "owned:native-program", "media.encode": "native:codec-program", "media.decode": "native:codec-program", "tensor.program": "owned:tensor-program", "mechanics.program": "owned:mechanical-program",
            "media.transport": "owned:transport-program", "media.inverse-transport": "owned:inverse-transport-program"}[kernel], program)
        body = native_dispatch_body(program_id, max_input_bytes=self.item.objective.get("maximum_input_bytes", 8 << 20), kernel=kernel)
        contract_id = self.object("contract/" + name, "native:contract", contract)
        dependencies = list(dependencies)
        dependency_roots = []
        for dependency in dependencies:
            if isinstance(dependency, dict):
                if dependency.get("table") not in self.records or not dependency.get("id"):
                    fail("invalid_owned_dependency", "Owned closure roots require an actual typed semantic reference", operation=name)
                dependency_roots.append(deepcopy(dependency))
            else:
                tables = [table for table, rows in self.records.items() if dependency in rows]
                if len(tables) > 1:
                    fail("ambiguous_owned_dependency", "A closure dependency requires its exact semantic table", dependency=dependency)
                # Forward object references include the independently written
                # profile and an asset's own retained source. The writer checks
                # that all such references actually exist before admission.
                table = tables[0] if tables else "mechanisms" if dependency in self.pending_operations.values() else "objects"
                dependency_roots.append({"table": table, "id": dependency})
        mechanism = self.record("mechanisms", "mechanism/" + name, "owned:knowledge-closure", {
            "contract": contract, "contractObject": contract_id, "program": program_id, "body": self.bytes(body), "bodySha256": sha256(body).hexdigest(),
            "abi": "asterion.native/1", "imports": ["length", "read", "allocate", "write", "request"], "entry": "run",
            "mode": "creative" if creative else "deterministic", "effects": list(effects), "dependencies": list(dependencies),
            "origin": "asterion-developed", "acquisitionState": "constructed-native-operator",
            "evidence": list(self.item.evidence_roots)})
        self.operations[name] = mechanism
        self.exports[name] = {"object": mechanism, "contract": contract, "policy": self.item.objective["export_policy"],
            "closureRoots": [{"table": "mechanisms", "id": mechanism}, {"table": "objects", "id": program_id},
                             {"table": "objects", "id": contract_id}, *dependency_roots]}
        if role:
            self.content.setdefault(role, []).append(program_id)
        return mechanism

    def finish(self):
        self.data["constructionUncertainty"] = deepcopy(self.uncertainty)
        # Assembly is also the native executable provider's shared writer.
        # A supplied profile contract is authoritative; Python's eager
        # dict.get default must not try the Knowledge-only DOMAIN table for
        # E01–E09 even when that explicit contract exists.
        profile_contract = self.item.objective.get("profile_contract")
        if profile_contract is None:
            derivative = self.item.derivative
            if derivative in DOMAIN:
                domain = DOMAIN[derivative]
            elif derivative in {f"E{i:02}" for i in range(1, 10)}:
                domain = derivative.lower()
            else:
                fail("unknown_derivative", "No profile contract domain for this Asterion derivative", derivative=derivative)
            profile_contract = ordinary_contract(domain, "profile", [], ["native"])
        return {"namespace": self.namespace, "content": self.content, "data": self.data,
                "operations": self.operations, "records": self.records, "chunks": self.chunks,
                "ownedRoots": sorted(self.owned_roots), "exports": self.exports, "identities": self.identities,
                "dependencies": self.dependencies, "uncertainty": self.uncertainty,
                "owned_models": self.owned_models, "pending_owned_operations": self.pending_operations,
                "profile_export": {"contract": profile_contract,
                                   "policy": self.item.objective["export_policy"],
                                   "closureRoots": [{"table": kind, "id": identity} for kind, records in self.records.items() for identity in records]}}


# These expression constructors compile owned algorithms; they do not execute
# the product or hide domain decisions in a receiver-side kernel.
def C(value): return {"op": "const", "value": value}
def V(name): return {"op": "var", "name": name}
def I(path=""): return {"op": "input", "path": path}
def G(value, path, default=None):
    result = {"op": "get", "value": value, "path": path}
    if default is not None:
        result["default"] = default
    return result
def A(operator, *args): return {"op": "arithmetic", "operator": operator, "args": list(args)}
def Z(operator, left, right): return {"op": "integer", "operator": operator, "args": [left, right]}
def Q(operator, left, right):
    # Relational native mathematics compares the actual represented integers,
    # rationals and binary64 numbers exactly. Equality remains canonical typed
    # identity; no integer is silently rounded through a floating conversion.
    return {"op": "compare", "operator": operator, "args": [left, right],
            **({"numeric": "exact-real"} if operator in ("lt", "le", "gt", "ge") else {})}
def R(**fields): return {"op": "record", "fields": fields}
def L(bindings, body): return {"op": "let", "bindings": [{"name": name, "value": value} for name, value in bindings], "body": body}
def T(condition, yes, no): return {"op": "if", "condition": condition, "then": yes, "else": no}
def At(value, key): return {"op": "at", "value": value, "key": key}
def List(*items): return {"op": "array", "items": list(items)}
def Call(name, *args): return {"op": "call", "name": name, "args": list(args)}
# The runtime preserves historical signed explicit aliases. Newly compiled
# source that calls its iteration VALUE "index" must not shadow it with
# the default enumeration ordinal (in particular Range(1,n) is not Range(0,n)).
def _collection_item(name):
    return {"itemName": name, **({"indexName": "$asterion-ordinal"} if name == "index" else {})}
def Map(value, body, name="item"): return {"op": "map", "value": value, "body": body, **_collection_item(name)}
def Filter(value, body, name="item"): return {"op": "filter", "value": value, "body": body, **_collection_item(name)}
def Fold(value, initial, body, name="item", accumulator="acc"):
    return {"op": "fold", "value": value, "initial": initial, "body": body, **_collection_item(name), "accumulatorName": accumulator}
def Len(value): return {"op": "length", "value": value}
def Merge(*args): return {"op": "merge", "args": list(args), "replace": True}
def Concat(*args): return {"op": "concat", "args": list(args)}
def Both(*items): return {"op": "and", "items": list(items)}
def Either(*items): return {"op": "or", "items": list(items)}
def Require(condition, value, code): return {"op": "assert", "condition": condition, "value": value, "code": code}
def native_request_scope(handle, *, required=("namespace", "revision", "operation")):
    """Copy actual optional scope assertions without inventing null assertions."""
    return Merge(R(**{name: G(handle, "/" + name) for name in required}), Obj(Filter(Entries(handle), Both(
        Q("in", At(V("item"), C(0)), C(["lease", "lease_epoch", "generation", "binding"])), Q("ne", At(V("item"), C(1)), C(None))))))
def Range(start, end): return {"op": "range", "start": start, "end": end}
def Entries(value): return {"op": "entries", "value": value}
def Obj(entries): return {"op": "object", "entries": entries}
def Program(body, functions=None):
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "body": body, "functions": functions or {}}


def compile_native_model_adapter(decoder, adapter):
    """Lower an acquired owned decoder into its actual native domain contract.

    Structured values retain their representation-specific fields and identities.
    The serialization tree is decoded exactly; no model description, generated
    prompt or claimed implementation is returned as operational content.
    """
    from .owned.production_native import value_functions
    if adapter.get("kind") != "native-value":
        fail("unsupported_native_adapter", "Acquired Knowledge decoder needs an implemented native-value adapter")
    functions = value_functions()
    child = Require(Both(Q("gt", V("child"), V("current")), Q("lt", V("child"), V("count"))),
        At(V("completed"), Z("sub", Z("sub", V("child"), V("current")), C(1))), "ordered-native-value-reference")
    functions["knowledge.child"] = {"parameters": ["child", "current", "count", "completed"], "body": child}
    kind, row = G(V("row"), "/kind"), V("row")
    body = T(Q("eq", kind, C("null")), C(None), T(Q("in", kind, C(["boolean", "integer", "number", "string"])), G(row, "/value"),
        T(Q("eq", kind, C("array")), Map(G(row, "/items"), Call("knowledge.child", V("item"), V("current"), V("count"), V("completed"))),
            Require(Q("eq", kind, C("object")), Obj(Map(G(row, "/entries"), List(G(V("item"), "/key"),
                Call("knowledge.child", G(V("item"), "/value"), V("current"), V("count"), V("completed"))))), "typed-native-value-kind"))))
    functions["knowledge.node"] = {"parameters": ["row", "current", "count", "completed"],
        "body": Require(Q("eq", G(row, "/id"), V("current")), body, "native-value-order")}
    child_ids = Fold(V("nodes"), C([]), Concat(V("acc"), T(Q("eq", G(V("row"), "/kind"), C("array")), G(V("row"), "/items"),
        T(Q("eq", G(V("row"), "/kind"), C("object")), Map(G(V("row"), "/entries"), G(V("item"), "/value")), C([])))), "row")
    decoded_values = Fold(Range(C(0), V("count")), C([]), L([("current", Z("sub", Z("sub", V("count"), C(1)), V("offset")))],
        Concat(List(Call("knowledge.node", At(V("nodes"), V("current")), V("current"), V("count"), V("acc"))), V("acc"))), "offset")
    outputs = {}
    constants = adapter.get("constant_metadata", {})
    for role, pointer in adapter["outputs"].items():
        if not isinstance(pointer, str) or pointer and not pointer.startswith("/"):
            fail("invalid_native_adapter", "Native output must select an actual decoded value with a scoped pointer", role=role)
        outputs[role] = G(V("result"), pointer)
    for role, value in constants.items():
        if role not in ("receiverModified", "canonicalMutation", "canonicalAdmission", "acquisitionPerformed") or value is not False or role in outputs:
            fail("invalid_native_adapter", "Only actual unchanged-source metadata may be supplied independently of the decoded native content", role=role)
        outputs[role] = C(False)
    if set(outputs) != set(adapter["contract"]["outputs"]):
        fail("invalid_native_adapter", "Owned native adapter outputs differ from their exact native role contract")
    result = R(**outputs)
    for predicate in reversed(adapter.get("postconditions", ())):
        if not predicate.get("condition") or not predicate.get("code"):
            fail("invalid_native_adapter", "Native output verification requires an actual owned predicate")
        result = Require(predicate["condition"], result, predicate["code"])
    return Program(L([
        ("seed", G(I(), adapter.get("seedPath", "/seed"), {"op": "digest", "domain": "grounded-native-decoding/v1", "value": I()})),
        ("call", {"op": "native.invoke", "request": R(operation=C(decoder), revision=C("self"), inputs=R(captured_context=I()))}),
        ("proposal", G(Call("choose", G(V("call"), "/result"), V("seed"), C(adapter.get("deterministic", False))), "/value")),
        ("nodes", G(V("proposal"), "/nodes")), ("count", Len(V("nodes"))), ("children", child_ids)],
        Require(Both(Q("gt", V("count"), C(0)), Q("eq", G(V("proposal"), "/root"), C(0)),
            Q("eq", Len(V("children")), Z("sub", V("count"), C(1))), Q("eq", Len({"op": "unique", "value": V("children")}), Len(V("children")))),
            L([("values", decoded_values), ("result", At(V("values"), C(0)))], result), "complete-native-serialization-tree")), functions)


def compile_knowledge_reconciliation(namespace, domain, profile_id, bindings, specification, operations):
    """Reconcile canonical objects and dependent native content in one candidate.

    Each reconstruction rule executes real owned code, receives scoped source
    objects and reserved new identities, and is followed by a separately owned
    validator. New binary content is returned as checked native chunks for the
    host's atomic publication, never through an ambient filesystem path.
    """
    rules = keyed(specification["rules"])
    ordered = dependency_order(rules)
    functions = {}
    def read(snapshot, table, identity):
        return T(Q("in", identity, {"op": "keys", "value": Call("reconcile.table", snapshot, table)}), At(Call("reconcile.table", snapshot, table), identity),
            L([("page", {"op": "native.query", "request": R(operation=C("get"), kind=table, id=identity, revision=C("self"), limit=C(1))})],
                Require(Q("eq", Len(G(V("page"), "/records")), C(1)), At(G(V("page"), "/records"), C(0)), "reconciliation-native-record-unavailable")))
    def invoke(operation, inputs):
        return {"op": "native.invoke", "request": R(operation=C(operations[operation]), revision=C("self"), inputs=inputs)}
    def insert(snapshot, table, record):
        return Merge(snapshot, Obj(List(List(table, Merge(Call("reconcile.table", snapshot, table), Obj(List(List(G(record, "/id"), record))))))))
    functions["reconcile.table"] = {"parameters": ["snapshot", "table"], "body": L([("rows", At(V("snapshot"), V("table")))],
        T(G({"op": "match", "value": V("rows"), "pattern": {"$var": "rows", "$type": "array"}}, "/matched"),
            Obj(Map(V("rows"), List(G(V("item"), "/id"), V("item")))), V("rows")))}
    functions["reconcile.read"] = {"parameters": ["snapshot", "table", "identity"], "body": read(V("snapshot"), V("table"), V("identity"))}
    functions["reconcile.insert"] = {"parameters": ["snapshot", "table", "record"], "body": insert(V("snapshot"), V("table"), V("record"))}
    # patch paths in the VM are static. A binding-specific function retains each
    # exact native target path and dispatches by the owned binding index.
    bind_dispatch = Require(C(False), C(None), "unknown-native-binding")
    for index, binding in reversed(list(enumerate(bindings))):
        body = L([("record", Call("reconcile.read", V("snapshot"), C(binding["table"]), C(binding["id"]))),
            ("source", G(V("knowledge"), binding["source"])), ("old", G(V("record"), binding["target"])),
            ("replacement", Merge(Obj(Filter(Entries(V("old")), Q("in", At(V("item"), C(0)), C(binding["preserve"])))), V("source")) if binding["preserve"] else V("source")),
            ("record", {"op": "patch", "value": V("record"), "changes": [{"path": binding["target"], "expected": V("old"), "replacement": V("replacement")}]})],
            Call("reconcile.insert", V("snapshot"), C(binding["table"]), V("record")))
        bind_dispatch = T(Q("eq", V("index"), C(index)), body, bind_dispatch)
    functions["reconcile.binding"] = {"parameters": ["snapshot", "knowledge", "index"], "body": bind_dispatch}
    functions["reconcile.project"] = {"parameters": ["candidate", "knowledge"], "body":
        Fold(Range(C(0), C(len(bindings))), V("candidate"), Call("reconcile.binding", V("acc"), V("knowledge"), V("item")))}
    state = R(candidate=V("candidate"), knowledge=V("knowledge"), chunks=G(I("/candidate"), "/chunks", C([])), witnesses=C([]), changed=C([]))
    for identity in ordered:
        rule = rules[identity]
        if not rule.get("triggerPaths") or not rule.get("operation") or not rule.get("validator") or rule["operation"] == rule["validator"]:
            fail("incomplete_native_reconciliation", "Every dependency rule needs actual triggers, construction and independent native verification", rule=identity)
        if any(not isinstance(path, str) or not path.startswith("/") for path in rule["triggerPaths"]):
            fail("invalid_native_reconciliation", "Reconciliation trigger must address native domain state", rule=identity)
        reads, writes = rule.get("reads", []), rule.get("writes", [])
        if any(row.get("table") not in ("objects", "assertions", "relations", "mechanisms") for row in [*reads, *writes]):
            fail("invalid_native_reconciliation", "Reconstruction cannot write outside native semantic tables", rule=identity)
        new_ids = {name: {"op": "identity", "namespace": C(namespace), "seed": R(revision=G(I("/before"), "/revision"),
            requested=V("knowledge"), rule=C(identity), role=C(name)), "stream": "knowledge-native-reconciliation/" + identity + "/" + name}
            for name in sorted(rule.get("newRoles", {}))}
        trigger = Either(*[Q("ne", G(V("beforeKnowledge"), path, C(None)), G(G(V("state"), "/knowledge"), path, C(None))) for path in rule["triggerPaths"]],
            *[Q("in", C(dependency), G(V("state"), "/changed")) for dependency in rule.get("dependencies", [])])
        consumed = List(*[Call("reconcile.read", G(V("state"), "/candidate"), C(row["table"]), C(row["id"])) for row in reads])
        proposed = invoke(rule["operation"], R(before=V("beforeKnowledge"), candidate=G(V("state"), "/knowledge"),
            records=V("consumed"), affected=I("/affected"), allocated=V("allocated"),
            seed=R(revision=G(I("/before"), "/revision"), requested=V("knowledge"), rule=C(identity))))
        updated = G(V("state"), "/candidate")
        for table in ("objects", "assertions", "relations", "mechanisms"):
            allowed = Concat(C([row["id"] for row in writes if row["table"] == table]), List(*[
                At(V("allocated"), C(role)) for role, declaration in sorted(rule.get("newRoles", {}).items()) if declaration["table"] == table]))
            originals = [row["id"] for row in writes if row["table"] == table]
            new_guard = Either(*[Both(Q("eq", G(V("record"), "/id"), At(V("allocated"), C(role))),
                Q("eq", G(V("record"), "/type"), C(declaration["type"])))
                for role, declaration in sorted(rule.get("newRoles", {}).items()) if declaration["table"] == table])
            guard = Both(Q("in", G(V("record"), "/id"), allowed), Q("eq", G(V("record"), "/authority"), C(namespace)),
                Q("eq", G(V("record"), "/kind"), C({"objects": "Object", "assertions": "Assertion", "relations": "Relation", "mechanisms": "Mechanism"}[table])),
                T(Q("in", G(V("record"), "/id"), C(originals)), L([("original", Call("reconcile.read", V("acc"), C(table), G(V("record"), "/id")))],
                    Both(Q("eq", G(V("original"), "/kind"), G(V("record"), "/kind")), Q("eq", G(V("original"), "/type"), G(V("record"), "/type")),
                         Q("eq", G(V("original"), "/authority"), G(V("record"), "/authority")))), new_guard))
            updated = Fold(Map(Entries(G(V("proposal"), "/records/" + table, C({}))), At(V("item"), C(1))), updated,
                Require(guard, Call("reconcile.insert", V("acc"), C(table), V("record")), "native-reconstruction-write-footprint"), "record")
        step = L([("allocated", R(**new_ids)), ("consumed", consumed), ("construction", proposed), ("proposal", G(V("construction"), "/result")),
            ("nextKnowledge", G(V("proposal"), "/knowledge")), ("candidate", updated),
            ("validation", invoke(rule["validator"], R(before=G(V("state"), "/candidate"), candidate=V("candidate"),
                knowledge=V("nextKnowledge"), affected=I("/affected"), witnesses=G(V("proposal"), "/witnesses"))))],
            Require(Both(Q("eq", G(V("validation"), "/result/complete"), C(True)), Q("eq", G(V("validation"), "/result/valid"), C(True))),
                R(candidate=V("candidate"), knowledge=V("nextKnowledge"), chunks=Concat(G(V("state"), "/chunks"), G(V("proposal"), "/chunks", C([]))),
                  changed=Concat(G(V("state"), "/changed"), List(C(identity))),
                  witnesses=Concat(G(V("state"), "/witnesses"), List(R(rule=C(identity), construction=G(V("construction"), "/receipt"),
                    validation=V("validation"), uncertainty=G(V("proposal"), "/uncertainty", C([])))))), "dependent-native-reconstruction-not-verified"))
        state = L([("state", state)], T(trigger, step, V("state")))
    profile = Call("reconcile.read", I("/candidate"), C("objects"), C(profile_id))
    knowledge = G(V("profile"), "/payload/data/" + domain)
    final = L([("state", state), ("candidate", Call("reconcile.project", G(V("state"), "/candidate"), G(V("state"), "/knowledge"))),
        ("profile", Call("reconcile.read", V("candidate"), C("objects"), C(profile_id))),
        ("profile", {"op": "patch", "value": V("profile"), "changes": [{"path": "/payload/data/" + domain,
            "expected": G(V("profile"), "/payload/data/" + domain), "replacement": G(V("state"), "/knowledge")}]}),
        ("candidate", Call("reconcile.insert", V("candidate"), C("objects"), V("profile"))),
        ("candidate", Merge(V("candidate"), R(chunks=G(V("state"), "/chunks"), data=G(V("profile"), "/payload/data")),
            G(V("profile"), "/payload/data"))),
        ("verification", invoke(specification["validator"], R(before=I("/before"), candidate=V("candidate"), affected=I("/affected"))))],
        Require(Both(Q("eq", G(V("verification"), "/result/complete"), C(True)), Q("eq", G(V("verification"), "/result/valid"), C(True))),
            R(complete=C(True), valid=C(True), candidate=V("candidate"), witnesses=Concat(G(V("state"), "/witnesses"), List(V("verification"))),
              constructionAuthority=C(namespace), scope=C("same-independent-file-atomic-native-reconciliation")), "complete-native-file-reconciliation-unproven"))
    return Program(Require(Both(Q("eq", G(I("/before"), "/namespace"), C(namespace)), Q("eq", G(I("/candidate"), "/namespace"), C(namespace))),
        L([("profile", profile), ("knowledge", knowledge),
           ("beforeKnowledge", G(Call("reconcile.read", I("/before"), C("objects"), C(profile_id)), "/payload/data/" + domain)),
           ("candidate", Call("reconcile.project", I("/candidate"), V("knowledge")))], final), "independent-native-reconciliation-authority"), functions)


def random_functions():
    """Unbiased bounded rejection from a pinned seed and owned domain hash."""
    word = Fold(C(list(range(8))), C(0), Z("or", Z("shl", V("acc"), C(8)), At(V("bytes"), V("item"))))
    body = Require(Both(Q("gt", V("count"), C(0)), Q("le", V("count"), C(2**64 - 1))), L([
        ("bytes", {"op": "digest", "domain": "knowledge-native-uniform/v1", "bytes": True,
                   "value": R(seed=V("seed"), attempt=V("attempt"))}),
        ("word", word), ("threshold", Z("rem", Z("add", Z("rem", C(2**64 - 1), V("count")), C(1)), V("count")))],
        T(Q("ge", V("word"), V("threshold")), Z("rem", V("word"), V("count")),
          Require(Q("lt", V("attempt"), C(128)), Call("drawIndex", V("count"), V("seed"), Z("add", V("attempt"), C(1))), "bounded-random-rejection"))),
        "nonempty-uniform-pool")
    weighted = L([
        ("total", Fold(V("choices"), C(0), Z("add", V("acc"), G(V("item"), "/weight")))),
        ("rank", Call("drawIndex", V("total"), V("seed"), C(0))),
        ("selection", Fold(V("choices"), R(total=C(0), found=C(False), value=C(None)), L([
            ("end", Z("add", G(V("acc"), "/total"), G(V("item"), "/weight")))],
            T(G(V("acc"), "/found"), V("acc"), R(total=V("end"), found=Q("lt", V("rank"), V("end")),
                value=T(Q("lt", V("rank"), V("end")), G(V("item"), "/value"), C(None)))))))],
        Require(G(V("selection"), "/found"), G(V("selection"), "/value"), "nonempty-weighted-knowledge-distribution"))
    return {"drawIndex": {"parameters": ["count", "seed", "attempt"], "body": body},
            "draw": {"parameters": ["pool", "seed", "attempt"], "body": At(V("pool"), Call("drawIndex", Len(V("pool")), V("seed"), V("attempt")))},
            "weighted": {"parameters": ["choices", "seed"], "body": weighted}}


def ordinary_contract(domain, operation, input_roles, output_roles, *, nullable=()):
    """The concrete shape and predicates accompany, rather than replace, code."""
    def role(name):
        return {"semantic_id": f"asterion:{domain}/{name}", "native_type": f"{domain}:{name}",
                "schema_revision": "asterion.native/1", "shape": [], "unit": None, "frame": None,
                "orientation": None, "range": {"lower": None, "upper": None},
                "statuses": ["known", "unknown", "conflicted", "inapplicable"]}
    return {"id": f"asterion.{domain}.{operation}/1", "version": 1, "owner_revision": "self",
            "inputs": {name: role(name) for name in input_roles}, "outputs": {name: role(name) for name in output_roles},
            "effects": [], "preconditions": [{"op": "present", "value": {"path": "/" + name}} for name in input_roles if name not in nullable],
            "postconditions": [], "numeric_policy": "strict-reference-v1", "fidelity": {},
            "reference_checks": [], "applicability": f"owned-{domain}-{operation}"}


def confirmed_knowledge_evolution_program(namespace):
    """Portable baseline for typed corrections, not a learned domain estimator."""
    observed = I("/observations")
    rows = T(Q("eq", G(observed, "/schema"), C("asterion.knowledge-owner-correction/1")),
        T(Q("eq", G(observed, "/namespace", C(None)), C(namespace)),
            G(observed, "/corrections", C([])), C([])),
        T(Q("eq", G(observed, "/schema"), C("nexus.knowledge-production-observation/1")),
            Filter(G(observed, "/receipt/nativeResult/knowledgeCorrections", C([])),
                Both(Q("eq", G(V("item"), "/namespace", C(None)), C(namespace)),
                    Q("eq", G(V("item"), "/revision", C(None)), G(observed, "/knowledgeRevision")),
                    Q("eq", G(V("item"), "/state", C(None)), C("independently-observed-correction")))), C([])))
    typed = Map(rows, R(field=G(V("item"), "/field"), expected=G(V("item"), "/expected"),
        replacement=G(V("item"), "/replacement")))
    return Program(R(changes=typed, observedEvidence=I("/evidence"), receiverModified=C(False)))


def confirmed_knowledge_evolution_contract():
    return ordinary_contract("knowledge", "confirmed-correction", ["observations", "evidence"],
        ["changes", "observedEvidence", "receiverModified"])


def confirmed_knowledge_evolution_declaration():
    return {"operation": "knowledge.evolve.confirmed-corrections", "observationRole": "retained-production-receipt",
        "sourceProfiles": [f"E{i:02}" for i in range(1, 9)], "acceptsHistoricalEvidence": False}


# Typed domain measurement contract. An authored/learned field owns its
# actual unit, observation kind, accumulated sources and operative estimate.
# This is a separate numerical law, not another host-supplied correction.
MEASURED_EVOLUTION_ROLES = {
    "K01": ["character-proportion", "character-appearance", "character-attribute"],
    "K02": ["methodology-outcome"],
    "K03": ["theme-relation", "theme-relationship-distribution"],
    "K04": ["style-contour", "style-morphometry", "style-material"],
    "K05": ["artist-acoustics", "artist-vocal-acoustics", "artist-performance-event"],
    "K06": ["motion-phase", "motion-trajectory", "motion-period"],
}


def measured_knowledge_evolution_program(derivative, profile_object):
    domain = DOMAIN[derivative]
    query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"),
        id=C(profile_object), revision=C("self"), pointer=C("/payload/data/" + domain))}
    return Program(L([("read", query), ("knowledge", G(At(Require(Both(
        Q("eq", G(V("read"), "/complete"), C(True)), Q("eq", Len(G(V("read"), "/records")), C(1))),
        G(V("read"), "/records"), "exact-own-measurement-target"), C(0)), "/value"))],
        R(changes={"op": "knowledge.fit-domain", "profile": C(derivative), "knowledge": V("knowledge"),
            "observations": I("/observations"), "evidence": I("/evidence")},
            observedEvidence=I("/evidence"), receiverModified=C(False))))


def measured_knowledge_evolution_contract():
    return ordinary_contract("knowledge", "domain-measurement-refit", ["observations", "evidence"],
        ["changes", "observedEvidence", "receiverModified"])


def measured_knowledge_evolution_declaration(derivative):
    producers = {"K01": ["E01", "E02", "E03", "E06", "E08"], "K02": ["E01", "E02", "E03", "E04", "E05", "E06", "E07", "E08"],
        "K03": ["E01", "E02", "E03", "E04"], "K04": ["E01", "E02", "E03", "E04"],
        "K05": ["E05", "E06"], "K06": ["E03", "E04"]}[derivative]
    declaration = {"operation": "knowledge.evolve.measured-domain", "observationRole": "retained-production-receipt",
        "sourceProfiles": producers, "acceptsHistoricalEvidence": False,
        "measurementKinds": MEASURED_EVOLUTION_ROLES[derivative],
        "fieldDeclaration": {"measurementLearning": {"kind": "one measured domain kind", "units": "actual unit",
            "reportPointer": "exact actual native specialist report observation; optional lossPointer for methodology outcome"},
            "value": {"estimate": "operative native estimate", "measurements": "exact independently measured source rows"}}}
    if derivative == "K04":
        # Optional field-level enrollment only: the owner must actually
        # reserve a distinct independently verified original. Never fill
        # these values from a producer's self-description or an example.
        declaration["fieldDeclaration"]["optionalProductionWitness"] = {
            "location": "measurementLearning.productionWitness",
            "kind": "style-contour", "units": "normalized-luma-code-gradient-energy",
            "schema": "asterion.k04-production-raster-witness/1",
            "metric": "cell-luma-gradient-energy", "controlRole": "independent-held-out",
            "controlSha256": "exact independently reserved original SHA-256",
            "teachingRoots": "actual independent teaching source digests excluding control",
            "maximumAbsoluteDifference": "owner-declared comparison tolerance in the measured units",
        }
    return declaration


def character_voice_contract():
    contract = ordinary_contract("character", "voice", ["performance"], ["vocalState"])
    contract["inputs"]["performance"].update(semantic_id="asterion:voice/performance", native_type="asterion:vocal-performance")
    contract["outputs"]["vocalState"].update(semantic_id="asterion:voice/realization", native_type="asterion:vocal-realization")
    return contract


def artist_articulation_contract():
    contract = ordinary_contract("artist", "articulate", ["performance"], ["waveform"])
    contract["inputs"]["performance"].update(semantic_id="asterion:sound/performance", native_type="asterion:instrument-performance")
    contract["outputs"]["waveform"].update(semantic_id="asterion:audio/waveform", native_type="asterion:audio-waveform")
    return contract


def artist_development_contract(*, audition=False, prepared=False):
    """Native material from a selection/study; no written prompt required."""
    operation = "prepare-development" if prepared else "audition-development" if audition else "develop"
    inputs = ["era", "bars", "tonic", "ticksPerBeat", "seed", "motif"]
    outputs = ["era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"]
    if prepared or audition:
        inputs += ["tempoBeatsPerMinute", "producer"]
        outputs = ["nativeScore", "outputs", "objects", "scoreObject", "constructionReceipt", "scope", "receiverModified"]
    if prepared:
        outputs = ["nativeScore", "constructionReceipt", "scope", "receiverModified"]
    contract = ordinary_contract("artist", operation, inputs, outputs)
    contract["inputs"]["motif"].update(semantic_id="asterion:sound/relative-motif", native_type="asterion:relative-motif")
    if "nativeScore" in contract["outputs"]:
        contract["outputs"]["nativeScore"].update(semantic_id="asterion:sound/score", native_type="asterion:native-score")
    return contract


def compile_character_voice(identity_operation):
    """Use owned vocal intelligence without a receiver-specific speaker latent."""
    call = {"op": "native.invoke", "request": R(operation=C(identity_operation), revision=C("self"), inputs=R(performance=I("/performance")))}
    state = V("vocalState")
    frame_valid = Both(Q("ge", G(V("frame"), "/sample"), C(0)), Q("lt", G(V("frame"), "/sample"), G(state, "/sampleCount")),
        Q("eq", Len(G(V("frame"), "/areas")), G(state, "/sectionCount")),
        Q("eq", Len(Filter(G(V("frame"), "/areas"), Q("gt", V("item"), C(0.0)))), G(state, "/sectionCount")),
        Q("ge", G(V("frame"), "/frequencyHz"), C(0.0)), Q("ge", G(V("frame"), "/voiced"), C(0.0)), Q("le", G(V("frame"), "/voiced"), C(1.0)),
        Q("gt", G(V("frame"), "/glottal/openQuotient"), C(0.0)), Q("lt", G(V("frame"), "/glottal/openQuotient"), C(1.0)),
        Q("gt", Len(G(V("frame"), "/glottal/pulseShape")), C(0)), Q("ge", A("abs", G(V("frame"), "/glottal/spectralTilt")), C(0.0)),
        Q("ge", G(V("frame"), "/glottal/amplitude"), C(0.0)), Q("ge", G(V("frame"), "/noise/amplitude"), C(0.0)),
        Q("ge", G(V("frame"), "/noise/location"), C(0)), Q("lt", G(V("frame"), "/noise/location"), G(state, "/sectionCount")),
        Q("le", A("abs", G(V("frame"), "/lipReflection")), C(1.0)), Q("le", A("abs", G(V("frame"), "/glottalReflection")), C(1.0)),
        Q("eq", Len(G(V("frame"), "/loss")), G(state, "/sectionCount")),
        Q("eq", Len(Filter(G(V("frame"), "/loss"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0))))), G(state, "/sectionCount")))
    articulated = Both(Q("gt", G(state, "/sectionCount"), C(1)), Q("eq", Len(G(state, "/sectionLengths")), G(state, "/sectionCount")),
        Q("eq", G(state, "/sectionLengthUnit"), C("m")), Q("in", G(state, "/areaUnit"), C(["m2", "cm2"])), Q("gt", G(state, "/propagationSpeed"), C(0.0)),
        Q("eq", Len(Filter(G(state, "/sectionLengths"), Q("gt", V("item"), C(0.0)))), G(state, "/sectionCount")),
        Q("ge", Len(G(state, "/frames")), C(2)),
        Q("eq", Len(Filter(G(state, "/frames"), frame_valid, "frame")), Len(G(state, "/frames"))),
        Q("eq", G(At(G(state, "/frames"), C(0)), "/sample"), C(0)),
        Q("eq", G(At(G(state, "/frames"), Z("sub", Len(G(state, "/frames")), C(1))), "/sample"), Z("sub", G(state, "/sampleCount"), C(1))),
        Q("eq", Len(Filter(Range(C(1), Len(G(state, "/frames"))), Q("gt", G(At(G(state, "/frames"), V("item")), "/sample"),
            G(At(G(state, "/frames"), Z("sub", V("item"), C(1))), "/sample")))), Z("sub", Len(G(state, "/frames")), C(1))))
    waveform = Either(Both(Q("ne", G(state, "/resource/namespace", C(None)), C(None)), Q("ne", G(state, "/resource/revision", C(None)), C(None)),
                          Q("ne", G(state, "/resource/object", C(None)), C(None))),
        Both(Q("gt", G(state, "/channels", C(0)), C(0)),
            T(Q("eq", G(state, "/layout", C(None)), C("mono")), Both(Q("eq", G(state, "/channels"), C(1)), Q("eq", Len(G(state, "/samples")), G(state, "/sampleCount"))),
              Both(Q("eq", Len(G(state, "/samples/values")), Z("mul", G(state, "/sampleCount"), G(state, "/channels"))),
                T(Q("eq", G(state, "/layout"), C("NCT")), Q("eq", G(state, "/samples/shape"), List(C(1), G(state, "/channels"), G(state, "/sampleCount"))),
                  Both(Q("eq", G(state, "/layout"), C("TC")), Q("eq", G(state, "/samples/shape"), List(G(state, "/sampleCount"), G(state, "/channels")))))))))
    return Program(L([("realization", call), ("vocalState", G(V("realization"), "/result/vocalState"))],
        Require(Both(Q("eq", G(state, "/sampleRate"), G(I("/performance"), "/sampleRate")),
            Q("eq", G(state, "/sampleCount"), G(I("/performance"), "/sampleCount")),
            Q("eq", G(state, "/clock/sampleRate"), G(state, "/sampleRate")), Q("eq", G(state, "/clock/sampleCount"), G(state, "/sampleCount")),
            Q("gt", G(state, "/sampleRate"), C(0)), Q("gt", G(state, "/sampleCount"), C(0)),
            Q("ne", G(state, "/identity", C(None)), C(None)), Q("ne", G(state, "/coverage", C(None)), C(None)),
            T(Q("eq", G(state, "/mode"), C("articulatory-source-filter")), articulated,
                Both(Q("eq", G(state, "/mode"), C("waveform")), waveform))), R(vocalState=V("vocalState")),
            "actual-owned-vocal-realization-clock-and-controls")))


def compile_correspondence(character, profile_id=None, *, retained_study_reader=None):
    own = V("character") if profile_id is not None else C(character)
    records = G(own, "/correspondences")
    selection=G(I(), "/representation", C(None))
    matches = Filter(records, Both(Q("eq", G(V("edge"), "/feature"), I("/feature")),
        Either(Q("eq", selection, C(None)),Q("eq", G(V("edge"), "/representation"), selection))), "edge")
    if retained_study_reader is not None:
        from .owned.production_native import native_invocation
        namespace,reader,target_roles=retained_study_reader
        observed=G(native_invocation(namespace,reader,R(request=R(mode=C("study-view"),
            studySource=R(namespace=C(namespace),revision=C("self"),object=selection)))),"/result")
        pair=V("observedStudyPair")
        register=V("registeredStudyViews")
        active=Filter(G(register,"/matches"),Q("eq",G(V("item"),"/feature"),I("/feature")))
        selected=T(Q("eq",G(pair,"/studies/fit/studySource/object"),selection),
            G(pair,"/studies/fit"),G(pair,"/studies/heldout"))
        verified=Map(active,L([("activeStudy",selected)],R(feature=I("/feature"),representation=selection,
            locator=R(kind=C("observed-editable-study-landmark"),path=G(V("activeStudy"),"/studyPath"),
                nativeBodyLocator=G(pair,"/nativeBodyLocator"),nativeBarycentricEnclosure=G(pair,"/nativeBarycentricEnclosure")),
            scope=C("same-confirmed-original-landmark-in-independent-editable-study-views"),
            state=G(pair,"/state"),crossViewEvidence=pair,frozenNativeBody=G(register,"/source"),canonicalFact=C(False))),"observedStudyPair")
        matches=Concat(matches,T(Q("in",selection,C(target_roles)),L([("registeredStudyViews",observed)],verified),C([])))
    result = R(feature=At(G(own, "/features"), I("/feature")), correspondences=matches,
               receiverModified=C(False), authority=G(own, "/authority"))
    return Program(L([("character", owned_profile_domain(profile_id, "character"))], result) if profile_id is not None else result)


def compile_character_graph_match(profile_id, *, task_operation=None, projection_operation=None):
    """Owned attributed graph matching with a mathematical assignment bound.

    Character role compatibility, quantity uncertainty, relation closure and
    open-world absence are native owned semantics. The host supplies only the
    rectangular assignment algorithm and scalar/collection primitives. A
    truncated frontier is retained as unaccepted computation state; arbitrary
    caller state never confers a claim of exhaustive search.
    """
    functions = {}
    unknown_states = C(["unknown", "conflicted", "unavailable", "missing-evidence", "inapplicable",
                        "occluded", "not-visible", "unsupported", "deferred-review"])
    known = lambda value: Both(Q("ne", value, C(None)), {"op": "not", "value": Q("in", G(value, "/status", C("known")), unknown_states)})
    role_compatible = Q("eq", Len(Filter(C(["role", "type", "side"]), L([
        ("observedRole", G(V("observed"), Concat(C("/"), V("field")), C(None))),
        ("canonicalRole", G(V("canonical"), Concat(C("/"), V("field")), C(None)))],
        Either(Q("eq", V("observedRole"), C(None)), Q("eq", V("canonicalRole"), C(None)), Q("eq", V("observedRole"), V("canonicalRole")))), "field")), C(3))
    expected = T(Q("in", At(V("quantityEntry"), C(0)), {"op": "keys", "value": V("quantities")}),
                 At(V("quantities"), At(V("quantityEntry"), C(0))), C(None))
    comparable = Both(known(V("observedQuantity")), known(V("expected")),
        Q("ne", G(V("observedQuantity"), "/units", C(None)), C(None)),
        Q("ne", G(V("observedQuantity"), "/frame", C(None)), C(None)),
        Q("eq", G(V("observedQuantity"), "/units", C(None)), G(V("expected"), "/units", C(None))),
        Q("eq", G(V("observedQuantity"), "/frame", C(None)), G(V("expected"), "/frame", C(None))))
    functions["graph.quantities"] = {"parameters": ["observed", "canonical"], "body":
        L([("quantities", G(V("canonical"), "/quantities", C({})))],
            Map(Entries(G(V("observed"), "/quantities", C({}))), L([
                ("expected", expected), ("observedQuantity", At(V("quantityEntry"), C(1)))],
                T(comparable, Require(Q("gt", G(V("observedQuantity"), "/uncertainty"), C(0.0)),
                    R(id=At(V("quantityEntry"), C(0)), comparable=C(True),
                      cost=A("pow", A("div", A("sub", G(V("observedQuantity"), "/value"), G(V("expected"), "/value")),
                          G(V("observedQuantity"), "/uncertainty")), C(2))), "positive-observed-quantity-uncertainty"),
                    R(id=At(V("quantityEntry"), C(0)), comparable=C(False), cost=C(0.0)))), "quantityEntry"))}
    functions["graph.quantity-support"] = {"parameters": ["observed", "canonical"], "body":
        L([("rows", Call("graph.quantities", V("observed"), V("canonical"))),
           ("compared", Len(Filter(V("rows"), G(V("item"), "/comparable"))))],
          R(compared=V("compared"), unresolved=Z("sub", Len(V("rows")), V("compared")),
            state=T(Q("gt", V("compared"), C(0)), C("measured"), C("structural-only"))))}
    functions["graph.role-cost"] = {"parameters": ["observed", "canonical"], "body": T(role_compatible,
        Fold(Call("graph.quantities", V("observed"), V("canonical")), C(0.0), A("add", V("acc"), G(V("item"), "/cost"))), C(None))}
    ports = G(V("edge"), "/ports")
    settled = Q("eq", Len(Filter(Entries(ports), Q("in", At(V("port"), C(1)), {"op": "keys", "value": V("mapping")}), "port")), Len(ports))
    mapped_ports = Obj(Map(Entries(ports), List(At(V("port"), C(0)), At(V("mapping"), At(V("port"), C(1)))), "port"))
    matched_edges = Filter(Entries(V("canonicalRelations")), Both(Q("eq", G(At(V("candidate"), C(1)), "/type"), G(V("edge"), "/type")),
        Q("eq", G(At(V("candidate"), C(1)), "/ports"), V("mapped"))), "candidate")
    scored_edges = Map(V("matches"), L([("cost", Call("graph.role-cost", V("edge"), At(V("candidate"), C(1))))],
        R(canonical=At(V("candidate"), C(0)), cost=T(Q("eq", V("cost"), C(None)), V("mismatchCost"), V("cost")),
          quantitySupport=Call("graph.quantity-support", V("edge"), At(V("candidate"), C(1))))), "candidate")
    minimum_edge = Fold(V("scored"), C(None), T(Either(Q("eq", V("best"), C(None)), Q("lt", G(V("candidate"), "/cost"), G(V("best"), "/cost"))),
        V("candidate"), V("best")), "candidate", "best")
    relation_row = L([("edge", At(V("entry"), C(1)))], T(settled, L([("mapped", mapped_ports)],
        T(Q("in", C(None), Map(Entries(V("mapped")), At(V("item"), C(1)))),
            R(observed=At(V("entry"), C(0)), state=C("unmatched-role"), cost=V("unknownCost")),
            L([("matches", matched_edges)], T(Q("gt", Len(V("matches")), C(0)), L([("scored", scored_edges), ("minimum", minimum_edge)],
                Merge(V("minimum"), R(observed=At(V("entry"), C(0)), state=C("corresponds")))),
                L([("closed", Q("in", G(V("edge"), "/type"), V("closedTypes")))],
                    R(observed=At(V("entry"), C(0)), state=T(V("closed"), C("closed-graph-disagreement"), C("unresolved-relation")),
                      cost=T(V("closed"), V("mismatchCost"), V("unknownCost")))))))), C(None)))
    functions["graph.relations"] = {"parameters": ["mapping", "observedRelations", "canonicalRelations", "closedTypes", "mismatchCost", "unknownCost"],
        "body": L([("rows", Filter(Map(Entries(V("observedRelations")), relation_row, "entry"), Q("ne", V("item"), C(None))))],
            R(cost=Fold(V("rows"), C(0.0), A("add", V("acc"), G(V("item"), "/cost"))), details=V("rows")))}
    functions["graph.mapping"] = {"parameters": ["chosen", "position", "observations", "candidates"],
        "body": Obj(Map(Range(C(0), V("position")), List(At(At(V("observations"), V("row")), C(0)),
            T(Q("eq", At(V("chosen"), V("row")), C(None)), C(None), At(At(V("candidates"), At(V("chosen"), V("row"))), C(0)))), "row"))}
    relations_for = lambda chosen, position: Call("graph.relations", Call("graph.mapping", chosen, position, V("observations"), V("candidates")),
        V("observedRelations"), V("canonicalRelations"), V("closedTypes"), I("/relationMismatchCost"), I("/unmatchedRelationCost"))
    exact_sum = lambda values: {"op": "numeric.sum", "values": values}
    exact_compare = lambda left, right: {"op": "numeric.compare-sums", "left": left, "right": right}
    initial_chosen = Map(G(V("assignment"), "/columns"), T(Q("lt", V("item"), Len(V("candidates"))), V("item"), C(None)))
    used = Filter(G(V("current"), "/chosen"), Q("ne", V("item"), C(None)))
    available = lambda row: Filter(Range(C(0), Len(V("candidates"))), Both(
        {"op": "not", "value": Q("in", V("column"), V("used"))},
        Q("ne", At(At(V("costs"), row), V("column")), C(None))), "column")
    remaining_bound = Map(Range(G(V("current"), "/position"), Len(V("observations"))),
        Fold(available(V("row")), I("/unmatchedCost"), A("min", V("acc"), At(At(V("costs"), V("row")), V("column"))), "column"), "row")
    choices = Concat(Map(available(G(V("current"), "/position")), R(column=V("column"), cost=At(At(V("costs"), G(V("current"), "/position")), V("column"))), "column"),
        List(R(column=C(None), cost=I("/unmatchedCost"))))
    children = Map(V("choices"), R(position=Z("add", G(V("current"), "/position"), C(1)),
        chosen=Map(Range(C(0), Len(V("observations"))), T(Q("eq", V("row"), G(V("current"), "/position")), G(V("choice"), "/column"), At(G(V("current"), "/chosen"), V("row"))), "row"),
        unaryFactors=Concat(G(V("current"), "/unaryFactors"), List(G(V("choice"), "/cost")))), "choice")
    # Equal-cost alternatives are material for intrinsic Character
    # correspondence. Never treat stable solver tie order as evidence of a
    # unique anatomical correspondence. Do not retain duplicate dummy
    # columns or enumerate every equivalent mapping just to prove ambiguity.
    empty_alternatives = Map(V("observations"), C(None))
    alternative_rows = G(V("search"), "/alternate")
    settled_difference = Q("ne", At(G(V("current"), "/chosen"), V("row")), At(G(V("search"), "/best"), V("row")))
    can_differ = Q("gt", Len(Filter(Range(C(0), Len(V("observations"))), Both(
        Q("eq", At(alternative_rows, V("row")), C(None)),
        T(Q("lt", V("row"), G(V("current"), "/position")), settled_difference,
            Either(Q("ne", At(G(V("search"), "/best"), V("row")), C(None)),
                   Q("gt", Len(Filter(available(V("row")), Q("ne", V("column"),
                       At(G(V("search"), "/best"), V("row"))), "column")), C(0))))), "row")), C(0))
    collect_alternatives = Map(Range(C(0), Len(V("observations"))), T(
        Both(Q("eq", At(alternative_rows, V("row")), C(None)), settled_difference),
        R(column=At(G(V("current"), "/chosen"), V("row"))), At(alternative_rows, V("row"))), "row")
    step = L([("frontier", G(V("search"), "/frontier")),
        ("current", At(V("frontier"), Z("sub", Len(V("frontier")), C(1)))),
        ("rest", Map(Range(C(0), Z("sub", Len(V("frontier")), C(1))), At(V("frontier"), V("item")))),
        ("used", used), ("relations", relations_for(G(V("current"), "/chosen"), G(V("current"), "/position"))),
        ("factors", Concat(G(V("current"), "/unaryFactors"), Map(G(V("relations"), "/details"), G(V("item"), "/cost")))),
        ("bound", Concat(V("factors"), remaining_bound)),
        ("rank", exact_compare(V("bound"), G(V("search"), "/bestFactors"))),
        ("next", Merge(V("search"), R(frontier=V("rest"), work=Z("add", G(V("search"), "/work"), C(1)))))],
        T(Either(Q("gt", V("rank"), C(0)), Both(Q("eq", V("rank"), C(0)), {"op":"not","value":can_differ})), V("next"),
            T(Q("eq", G(V("current"), "/position"), Len(V("observations"))),
                T(Q("lt", V("rank"), C(0)),
                    Merge(V("next"), R(best=G(V("current"), "/chosen"), bestFactors=V("factors"), alternate=empty_alternatives)),
                    Merge(V("next"), R(alternate=collect_alternatives))),
                L([("choices", choices)], T(Q("le", Z("add", Len(V("rest")), Len(V("choices"))), I("/maximumFrontierStates")),
                    Merge(V("next"), R(frontier=Concat(V("rest"), children))),
                    Merge(V("search"), R(resourceBound=C(True), work=Z("add", G(V("search"), "/work"), C(1)))))))))
    context_digest = {"op": "digest", "domain": "owned-character-graph-context/v3", "value": R(graph=V("graph"), observed=I("/observed"),
        source=R(profile=C(profile_id), revision=G(V("graphPage"), "/revision")),
        unmatched=I("/unmatchedCost"), relationMismatch=I("/relationMismatchCost"), unmatchedRelation=I("/unmatchedRelationCost"))}
    initial_search = R(best=V("initial"), bestFactors=V("initialFactors"), alternate=empty_alternatives, work=C(0), resourceBound=C(False),
        frontier=T(Q("eq", Len(V("observations")), C(0)), C([]),
            List(R(position=C(0), chosen=Map(V("observations"), C(None)), unaryFactors=C([])))))
    if task_operation is not None:
        initial_search = T(Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0)), initial_search,
            L([("retained", G(V("taskContext"), "/continuation"))], Require(Q("eq", G(V("retained"), "/context"), context_digest),
                R(best=G(V("retained"), "/best"), bestFactors=G(V("retained"), "/bestFactors"), frontier=G(V("retained"), "/frontier"),
                  alternate=G(V("retained"), "/alternate"), work=C(0), resourceBound=C(False)), "authenticated-graph-frontier-context")))
    else:
        # A Character called inside another file's task receives only a narrow
        # host continuation capability. Its parent cannot supply this state or
        # obtain the Character's other retained work. Ordinary calls receive
        # available=false and compute a fresh bounded comparison as before.
        initial_search = T(Both(G(V("mechanismWork"), "/available"), G(V("mechanismWork"), "/authenticated"),
            Q("ne", G(V("mechanismWork"), "/state"), C(None))),
            L([("retained", G(V("mechanismWork"), "/state"))], Require(Q("eq", G(V("retained"), "/context"), context_digest),
                R(best=G(V("retained"), "/best"), bestFactors=G(V("retained"), "/bestFactors"), frontier=G(V("retained"), "/frontier"),
                    alternate=G(V("retained"), "/alternate"), work=C(0), resourceBound=C(False)), "host-retained-owned-graph-frontier-context")), initial_search)
    search = Fold(Range(C(0), I("/maximumSearchWork")), initial_search,
        T(Both(Q("gt", Len(G(V("search"), "/frontier")), C(0)), {"op": "not", "value": G(V("search"), "/resourceBound")}), step, V("search")), "iteration", "search")
    costs = Map(V("observations"), Concat(Map(V("candidates"), Call("graph.role-cost", At(V("observed"), C(1)), At(V("canonical"), C(1))), "canonical"),
        Map(V("observations"), I("/unmatchedCost"))), "observed")
    complete = Q("eq", Len(G(V("search"), "/frontier")), C(0))
    canonical_for = lambda column: T(Q("eq", column, C(None)), C(None), At(At(V("candidates"), column), C(0)))
    assignment_rows = Map(Range(C(0), Len(V("observations"))), L([
        ("column", At(G(V("search"), "/best"), V("row"))),
        ("alternative", At(alternative_rows, V("row"))),
        ("uncertain", Both(complete, Q("ne", V("alternative"), C(None))))],
        R(observed=At(At(V("observations"), V("row")), C(0)),
          canonical=T(V("uncertain"), C(None), canonical_for(V("column"))),
          cost=T(Q("eq", V("column"), C(None)), I("/unmatchedCost"), At(At(V("costs"), V("row")), V("column"))),
          state=T(V("uncertain"), C("ambiguous-minimum-correspondence"),
            T(Q("eq", V("column"), C(None)), C("unmatched-observation"), C("assigned"))),
          alternatives=T(V("uncertain"), List(canonical_for(V("column")), canonical_for(G(V("alternative"), "/column"))), C([])),
          quantitySupport=Call("graph.quantity-support", At(At(V("observations"), V("row")), C(1)),
              T(Either(V("uncertain"), Q("eq", V("column"), C(None))), C({}), At(At(V("candidates"), V("column")), C(1)))))), "row")
    ambiguous_rows=Map(Filter(Range(C(0), Len(V("observations"))),
        Q("ne", At(alternative_rows, V("row")), C(None)), "row"), At(At(V("observations"), V("row")), C(0)), "row")
    ambiguous=Q("gt", Len(ambiguous_rows), C(0))
    relation_rows=Map(G(relations_for(G(V("search"), "/best"), Len(V("observations"))), "/details"), L([
        ("targets", Entries(G(At(V("observedRelations"), G(V("report"), "/observed")), "/ports"))),
        ("ambiguous", Both(complete, Q("gt", Len(Filter(V("targets"), Q("in", At(V("item"), C(1)), ambiguous_rows))), C(0))))],
        T(V("ambiguous"), Merge(V("report"), R(canonical=C(None), state=C("ambiguous-minimum-correspondence"),
            quantitySupport=R(compared=C(0), unresolved=Z("add", G(V("report"), "/quantitySupport/unresolved", C(0)),
                G(V("report"), "/quantitySupport/compared", C(0))), state=C("unresolved-correspondence")))),
            V("report"))), "report")
    result = R(assignments=assignment_rows, relations=relation_rows,
        unaryLowerBound=G(V("assignment"), "/lowerBound"), bestCost=G(V("bestSum"), "/value"), costBounds=R(lower=G(V("bestSum"), "/lowerBound"), upper=G(V("bestSum"), "/upperBound")),
        exactCost=G(V("bestSum"), "/exactCost"), searchWork=G(V("search"), "/work"),
        unexpandedStates=Len(G(V("search"), "/frontier")), state=T(complete, C("minimum-cost-native-graph-correspondence"), C("bounded-partial-correspondence")),
        identityEstablished=C(False), equivalentMappingsEnumerated=C(False), globalOptimumWithinTolerance=complete, numericTolerance=C(0.0),
        completeness=T(complete, C("complete-under-owned-scalar-cost-and-exact-dyadic-sum-policy"), C("resource-bound-frontier-retained")),
        resourceLimit=T(complete, C(None), T(G(V("search"), "/resourceBound"), C("frontier-capacity"), C("search-work-slice"))),
        continuation=T(complete, C(None), R(context=context_digest,
            best=G(V("search"), "/best"), bestFactors=G(V("search"), "/bestFactors"), frontier=G(V("search"), "/frontier"),
            alternate=alternative_rows,
            coverage=C("authenticated-durable-task-state") if task_operation is not None else
                T(G(V("mechanismWork"), "/authenticated"), C("authenticated-durable-owner-mechanism-state"), C("requires-authorized-pinned-task-state")))),
        source=R(profile=C(profile_id), revision=G(V("graphPage"), "/revision"),
            projection=G(V("projected"), "/projection"), quantityPolicy=C("common-frame-evidence/v2"),
            nodeMinimumUniqueness=T(complete,T(ambiguous,C("exact-equivalent-node-mappings-found"),C("unique-under-signed-cost")),
                C("not-yet-proved"))), receiverModified=C(False))
    graph_valid = Both(Q("ge", I("/unmatchedCost"), C(0.0)), Q("ge", I("/relationMismatchCost"), C(0.0)), Q("ge", I("/unmatchedRelationCost"), C(0.0)),
        Q("gt", I("/maximumSearchWork"), C(0)), Q("gt", I("/maximumFrontierStates"), C(0)),
        Q("eq", Len(Filter(Entries(V("observedRelations")), Q("eq", Len(Filter(Entries(G(At(V("edge"), C(1)), "/ports")),
            Q("in", At(V("item"), C(1)), {"op": "keys", "value": G(I("/observed"), "/nodes")}))), Len(G(At(V("edge"), C(1)), "/ports"))), "edge")), Len(V("observedRelations"))))
    projection = R(graph=V("canonicalGraph"), projection=C(None))
    if projection_operation is not None:
        projection = T(Q("ne", G(I("/observed"), "/projectionPolicy", C(None)), C(None)),
            G({"op": "native.invoke", "request": R(operation=C(projection_operation), revision=C("self"),
                inputs=R(observed=I("/observed"), policy=G(I("/observed"), "/projectionPolicy")))}, "/result"), projection)
    mechanism_work = C({"available": False, "authenticated": False, "state": None}) if task_operation is not None else {
        "op": "native.query", "request": R(operation=C("mechanismContinuation"), action=C("read"), context=context_digest)}
    if task_operation is None:
        result = L([("result", result), ("retainedWork", {"op": "native.query", "request": R(operation=C("mechanismContinuation"),
            action=C("retain"), context=context_digest, state=G(V("result"), "/continuation"))})], V("result"))
    program = Program(L([("graphPage", {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}),
        ("canonicalGraph", Require(Q("eq", Len(G(V("graphPage"), "/records")), C(1)), G(At(G(V("graphPage"), "/records"), C(0)), "/payload/data/character/graph"), "owned-Character-graph-authority")),
        ("projected", projection), ("graph", G(V("projected"), "/graph")),
        ("observations", Entries(G(I("/observed"), "/nodes"))), ("candidates", Entries(G(V("graph"), "/nodes"))),
        ("observedRelations", G(I("/observed"), "/relations", C({}))), ("canonicalRelations", G(V("graph"), "/relations")),
        ("closedTypes", G(V("graph"), "/closedRelationTypes", C([])))], Require(graph_valid, L([
            ("costs", costs), ("assignment", T(Q("eq", Len(V("observations")), C(0)), R(columns=C([]), cost=C(0.0), lowerBound=C(0.0)), {"op": "linear.assign", "costs": V("costs")})),
            ("initial", initial_chosen), ("initialUnary", Map(Range(C(0), Len(V("observations"))), At(At(V("costs"), V("row")), At(G(V("assignment"), "/columns"), V("row"))), "row")),
            ("initialFactors", Concat(V("initialUnary"), Map(G(relations_for(V("initial"), Len(V("observations"))), "/details"), G(V("item"), "/cost")))),
            ("mechanismWork", mechanism_work), ("search", search), ("bestSum", exact_sum(G(V("search"), "/bestFactors")))], result), "native-graph-role-incidence-and-resource-scope")), functions)
    if task_operation is None:
        return program
    def task_input(value):
        if isinstance(value, list):
            return [task_input(child) for child in value]
        if not isinstance(value, dict) or value.get("op") == "const":
            return value
        if value.get("op") == "input":
            return G(I("/request"), value.get("path", ""))
        return {key: task_input(child) for key, child in value.items()}
    program = task_input(program)
    program["body"] = L([("taskContext", {"op": "native.query", "request": C({"operation": "taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")), Q("eq", G(V("taskContext"), "/authenticated"), C(True)),
            Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation)),
            Q("eq", G(V("taskContext"), "/request"), I("/request"))), L([("result", program["body"])],
                R(protocol=C("asterion.continuation/1"), status=T(G(V("result"), "/globalOptimumWithinTolerance"), C("completed"),
                    T(Q("eq", G(V("result"), "/resourceLimit"), C("frontier-capacity")), C("paused"), C("yielded"))),
                  phase=G(V("result"), "/state"), nativeState=V("result"), continuation=G(V("result"), "/continuation"), retainedArtifacts=C([]))),
            "live-host-authenticated-graph-task"))
    return program


def compile_character_fit(completion=None):
    """File-owned calibrated triangulation and robust multiview refinement.

    This constructs measured landmark candidates only. Independent illustration,
    silhouette, surface and appearance construction remain actual separate
    native operators rather than inferred hidden anatomy from this fit.
    """
    functions = {}
    dot = Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"), A("mul", At(V("left"), V("item")), At(V("right"), V("item")))))
    functions["character.dot3"] = {"parameters": ["left", "right"], "body": dot}
    row = Map(C([0, 1, 2]), A("sub", At(At(G(V("view"), "/projection"), V("axis")), V("coordinate")),
        A("mul", At(G(V("view"), "/pixel"), V("axis")), At(At(G(V("view"), "/projection"), C(2)), V("coordinate")))), "coordinate")
    initial_rows = Fold(V("views"), C([]), Concat(V("acc"), Map(C([0, 1]), L([("row", row)],
        R(a=V("row"), b=A("sub", A("mul", At(G(V("view"), "/pixel"), V("axis")), At(At(G(V("view"), "/projection"), C(2)), C(3))),
                    At(At(G(V("view"), "/projection"), V("axis")), C(3))),
          weight=A("div", C(1.0), A("mul", A("max", Call("character.dot3", V("row"), V("row")), C(4.930380657631324e-32)),
                G(V("view"), "/sigmaPixels"), G(V("view"), "/sigmaPixels"))))), "axis")), "view")
    initial_matrix = Map(C([0, 1, 2]), Map(C([0, 1, 2]), Fold(V("rows"), C(0.0),
        A("add", V("acc"), A("mul", G(V("row"), "/weight"), At(G(V("row"), "/a"), V("i")), At(G(V("row"), "/a"), V("j")))), "row"), "j"), "i")
    initial_right = Map(C([0, 1, 2]), Fold(V("rows"), C(0.0), A("add", V("acc"),
        A("mul", G(V("row"), "/weight"), At(G(V("row"), "/a"), V("i")), G(V("row"), "/b"))), "row"), "i")
    functions["character.initial"] = {"parameters": ["views"], "body": L([("rows", initial_rows)],
        {"op": "linear.solve", "matrix": initial_matrix, "right": initial_right})}
    projected = Map(C([0, 1, 2]), A("add", At(At(G(V("view"), "/projection"), V("axis")), C(3)),
        Call("character.dot3", At(G(V("view"), "/projection"), V("axis")), V("point"))), "axis")
    residual = Map(C([0, 1]), A("sub", A("div", At(V("projected"), V("axis")), At(V("projected"), C(2))),
        At(G(V("view"), "/pixel"), V("axis"))), "axis")
    jacobian = Map(C([0, 1]), Map(C([0, 1, 2]), A("div", A("sub",
        A("mul", At(At(G(V("view"), "/projection"), V("axis")), V("coordinate")), At(V("projected"), C(2))),
        A("mul", At(V("projected"), V("axis")), At(At(G(V("view"), "/projection"), C(2)), V("coordinate")))),
        A("mul", At(V("projected"), C(2)), At(V("projected"), C(2)))), "coordinate"), "axis")
    observations = Map(V("views"), L([("projected", projected)], Require(Q("gt", A("mul", At(V("projected"), C(2)), G(V("view"), "/depthSign")), C(1e-12)), L([
        ("residual", residual), ("normalized", A("div", A("sqrt", Fold(V("residual"), C(0.0), A("add", V("acc"), A("mul", V("item"), V("item"))))), G(V("view"), "/sigmaPixels"))),
        ("robust", A("min", C(1.0), A("div", V("threshold"), A("max", V("normalized"), V("threshold")))))],
        R(evidence=G(V("view"), "/evidence"), pixels=V("residual"), normalized=V("normalized"), robustWeight=V("robust"),
          weight=A("div", V("robust"), A("mul", G(V("view"), "/sigmaPixels"), G(V("view"), "/sigmaPixels"))), jacobian=jacobian)),
        "observed-landmark-must-be-in-declared-camera-halfspace")), "view")
    information = Map(C([0, 1, 2]), Map(C([0, 1, 2]), Fold(V("observations"), C(0.0),
        Fold(C([0, 1]), V("sum"), A("add", V("acc"), A("mul", G(V("observation"), "/weight"),
            At(At(G(V("observation"), "/jacobian"), V("axis")), V("i")), At(At(G(V("observation"), "/jacobian"), V("axis")), V("j")))), "axis"), "observation", "sum"), "j"), "i")
    gradient = Map(C([0, 1, 2]), Fold(V("observations"), C(0.0), Fold(C([0, 1]), V("sum"), A("sub", V("acc"),
        A("mul", G(V("observation"), "/weight"), At(At(G(V("observation"), "/jacobian"), V("axis")), V("i")),
            At(G(V("observation"), "/pixels"), V("axis")))), "axis"), "observation", "sum"), "i")
    functions["character.information"] = {"parameters": ["views", "point", "threshold"], "body": L([("observations", observations)],
        R(matrix=information, right=gradient, observations=V("observations")))}
    iteration = L([("statistics", Call("character.information", V("views"), G(V("acc"), "/point"), I("/robustThreshold"))),
        ("delta", {"op": "linear.solve", "matrix": G(V("statistics"), "/matrix"), "right": G(V("statistics"), "/right")}),
        ("point", Map(C([0, 1, 2]), A("add", At(G(V("acc"), "/point"), V("item")), At(V("delta"), V("item")))))],
        R(point=V("point"), iterations=Z("add", G(V("acc"), "/iterations"), C(1)),
          converged=Q("le", A("sqrt", Call("character.dot3", V("delta"), V("delta"))), I("/tolerance"))))
    view_shape = Both(Q("gt", G(V("view"), "/sigmaPixels"), C(0.0)),
        Q("in", G(V("view"), "/depthSign"), C([-1, 1])), Q("eq", Len(G(V("view"), "/projection")), C(3)),
        Q("eq", Len(Filter(G(V("view"), "/projection"), Q("eq", Len(V("item")), C(4)))), C(3)),
        Q("eq", Len(G(V("view"), "/pixel")), C(2)),
        Q("ne", G(V("view"), "/evidence/revision", C(None)), C(None)))
    features = {"op": "unique", "value": Map(I("/observations"), G(V("item"), "/feature"))}
    fit = Map(features, L([("allViews", Filter(I("/observations"), Q("eq", G(V("item"), "/feature"), V("feature")))),
        ("views", Filter(V("allViews"), Q("eq", G(V("item"), "/visibility"), C("visible"))))],
        T(Q("lt", Len(V("views")), C(2)), R(feature=V("feature"), state=C("underdetermined"), reason=C("fewer-than-two-visible-views"), observations=V("allViews")),
            Require(Both(Q("eq", Len({"op": "unique", "value": Map(V("views"), G(V("item"), "/frame"))}), C(1)),
                Q("eq", Len(Filter(V("views"), view_shape, "view")), Len(V("views")))), L([
                ("initial", Call("character.initial", V("views"))),
                ("fit", Fold(Range(C(0), I("/iterations")), R(point=V("initial"), iterations=C(0), converged=C(False)),
                    T(G(V("acc"), "/converged"), V("acc"), iteration))),
                ("final", Call("character.information", V("views"), G(V("fit"), "/point"), I("/robustThreshold")))],
                R(feature=V("feature"), position=G(V("fit"), "/point"), frame=G(At(V("views"), C(0)), "/frame"),
                  information=G(V("final"), "/matrix"), residuals=G(V("final"), "/observations"), iterations=G(V("fit"), "/iterations"),
                  state=T(G(V("fit"), "/converged"), C("fitted"), C("iteration-bound")), observations=V("allViews"))),
                "calibrated-native-camera-frame-and-evidence"))), "feature")
    constructed = R(features=fit, scope=C("candidate-native-correspondence"), canonicalMutation=C(False), hiddenFeaturesInferred=C(False))
    if completion:
        from .knowledge_character_occlusion import completion_functions
        complete = completion_functions(functions, completion)
        constructed = L([("measured", fit), ("completed", complete(V("measured")))],
            R(features=V("completed"), scope=C("candidate-native-correspondence-with-optional-occlusion-completion"),
              canonicalMutation=C(False),
              hiddenFeaturesInferred=Q("gt", Len(Filter(V("completed"),
                  Q("in", G(V("item"), "/state"), C(["inferred-occluded","occluded-alternatives"])))), C(0))))
    return Program(Require(Both(Q("ge", I("/iterations"), C(0)), Q("gt", I("/tolerance"), C(0.0)), Q("gt", I("/robustThreshold"), C(0.0))),
        constructed, "native-landmark-fit-policy"), functions)


def compile_character_deform(profile_id, articulation):
    """Apply actual owned skin weights and check the file's intrinsic rules."""
    from .knowledge_character import intrinsic_functions
    functions = intrinsic_functions(articulation)
    source = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=I("/mesh"), limit=C(1))}
    transform = At(I("/transforms"), G(V("influence"), "/joint"))
    matrix = G(transform, "/matrix", transform)
    weighted = Fold(V("influences"), C([0.0, 0.0, 0.0]), L([("matrix", matrix), ("weight", G(V("influence"), "/weight"))],
        Require(Both(Q("ge", V("weight"), C(0.0)), Q("le", V("weight"), C(1.0)), Q("eq", Len(V("matrix")), C(4)),
            Q("eq", Len(Filter(V("matrix"), Q("eq", Len(V("item")), C(4)))), C(4)),
            Q("eq", Len(Filter(C([0, 1, 2, 3]), Q("le", A("abs", A("sub", At(At(V("matrix"), C(3)), V("item")),
                T(Q("eq", V("item"), C(3)), C(1.0), C(0.0)))), C(0.0)))), C(4))),
            Map(C([0, 1, 2]), A("add", At(V("acc"), V("dimension")), A("mul", V("weight"),
                A("add", At(At(V("matrix"), V("dimension")), C(3)), Fold(C([0, 1, 2]), C(0.0), A("add", V("total"),
                    A("mul", At(At(V("matrix"), V("dimension")), V("coordinate")), At(V("vertex"), V("coordinate")))), "coordinate", "total")))), "dimension"),
            "native-skin-weight-and-affine-frame")), "influence")
    vertices = Map(G(V("mesh"), "/vertices"), L([("influences", At(G(V("mesh"), "/skinWeights"), V("index")))],
        Require(Both(Q("eq", Len(V("vertex")), C(3)), Q("gt", Len(V("influences")), C(0)),
            Q("le", A("abs", A("sub", Fold(V("influences"), C(0.0), A("add", V("acc"), G(V("item"), "/weight"))), C(1.0))), C(1e-8))),
            weighted, "normalized-native-skin-weights")), "vertex")
    anchors = Map(Filter(G(V("character"), "/correspondences"), Both(Q("eq", G(V("item"), "/representation"), I("/mesh")),
        Q("eq", G(V("item"), "/locator/kind"), C("triangle-barycentric")))), L([
        ("face", At(G(V("mesh"), "/faces"), G(V("edge"), "/locator/triangle"))),
        ("weights", G(V("edge"), "/locator/barycentric"))], Require(Both(Q("eq", Len(V("face")), C(3)), Q("eq", Len(V("weights")), C(3)),
            Q("eq", Len(Filter(V("weights"), Q("ge", V("item"), C(0.0)))), C(3)),
            Q("le", A("abs", A("sub", Fold(V("weights"), C(0.0), A("add", V("acc"), V("item"))), C(1.0))), C(1e-8))),
            R(feature=G(V("edge"), "/feature"), frame=I("/frame"), source=V("edge"),
              position=Map(C([0, 1, 2]), Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"), A("mul", At(V("weights"), V("corner")),
                  At(At(V("vertices"), At(V("face"), V("corner"))), V("dimension")))), "corner"), "dimension")), "native-barycentric-correspondence")), "edge")
    face_vectors = Map(G(V("mesh"), "/faces"), L([
        ("a", At(V("vertices"), At(V("face"), C(0)))), ("b", At(V("vertices"), At(V("face"), C(1)))), ("c", At(V("vertices"), At(V("face"), C(2)))),
        ("u", Map(C([0, 1, 2]), A("sub", At(V("b"), V("item")), At(V("a"), V("item"))))),
        ("v", Map(C([0, 1, 2]), A("sub", At(V("c"), V("item")), At(V("a"), V("item")))))],
        List(*[A("sub", A("mul", At(V("u"), C(a)), At(V("v"), C(b))), A("mul", At(V("u"), C(b)), At(V("v"), C(a))))
            for a, b in ((1, 2), (2, 0), (0, 1))])), "face")
    normal = L([("length", A("sqrt", Fold(V("vector"), C(0.0), A("add", V("acc"), A("mul", V("item"), V("item"))))))],
        Require(Q("gt", V("length"), C(0.0)), Map(V("vector"), A("div", V("item"), V("length"))), "nondegenerate-deformed-native-surface"))
    vertex_normals = Map(G(V("mesh"), "/vertexFaces"), L([("vertexIndex", V("index"))],
        Require(Both(Q("gt", Len(V("incident")), C(0)), Q("eq", Len({"op": "unique", "value": V("incident")}), Len(V("incident"))),
            Q("eq", Len(Filter(V("incident"), Q("in", V("vertexIndex"), At(G(V("mesh"), "/faces"), V("item"))))), Len(V("incident")))), L([
            ("vector", Fold(V("incident"), C([0.0, 0.0, 0.0]), Map(C([0, 1, 2]),
                A("add", At(V("acc"), V("dimension")), At(At(V("faceVectors"), V("faceIndex")), V("dimension"))), "dimension"), "faceIndex"))], normal),
            "exact-native-vertex-incidence")), "incident")
    native = Merge(V("mesh"), R(vertices=V("vertices"), normals=vertex_normals, faceNormals=Map(V("faceVectors"), normal, "vector"),
        deformation=R(operation=C("linear-blend-skinning"), sourceRevision=G(V("page"), "/revision"), transforms=I("/transforms")),
        normalPolicy=C("derived-area-weighted-native-surface")))
    return Program(L([("character", owned_profile_domain(profile_id, "character")), ("page", source),
        ("mesh", G(At(G(V("page"), "/records"), C(0)), "/payload"))],
        Require(Both(Q("eq", Len(G(V("page"), "/records")), C(1)), Q("eq", Len(G(V("mesh"), "/skinWeights")), Len(G(V("mesh"), "/vertices"))),
            Q("eq", G(V("character"), "/articulation"), C(articulation)),
            Q("eq", Len(G(V("mesh"), "/vertexFaces")), Len(G(V("mesh"), "/vertices"))), Q("eq", G(V("mesh"), "/frame"), I("/frame"))),
            L([("vertices", vertices), ("faceVectors", face_vectors), ("native", native),
                ("verification", Call("character.native.verify", I("/mesh"), V("native"), V("mesh"), I("/transforms"), V("character")))],
                Require(G(V("verification"), "/valid"), R(mesh=I("/mesh"), native=Merge(V("native"), R(intrinsicVerification=V("verification"))),
                    anchors=anchors, scope=C("task-state"), receiverModified=C(False)), "Character-owned-intrinsic-native-envelope")),
            "actual-owned-native-mesh-frame-and-skin")), functions)


def compile_character_geometry(namespace, decoder_operation):
    """Expose actual owned mesh buffers or fully decoded original GLB content."""
    from .owned.production_native import resource_functions
    functions = resource_functions()
    query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=I("/mesh"), limit=C(1))}
    decoded = L([("resource", Call("read_resource", R(namespace=C(namespace), revision=G(V("page"), "/revision"), object=G(V("native"), "/resource"))))],
        G({"op": "native.invoke", "request": R(operation=C(decoder_operation), revision=C("self"), inputs=R(bytes=G(V("resource"), "/bytes")))}, "/result"))
    return Program(L([("page", query)], Require(Q("eq", Len(G(V("page"), "/records")), C(1)), L([
        ("native", G(At(G(V("page"), "/records"), C(0)), "/payload")),
        ("geometry", T(Q("ne", G(V("native"), "/vertices", C(None)), C(None)), V("native"),
            Require(Q("eq", G(V("native"), "/mime"), C("model/gltf-binary")), decoded, "actual-owned-mesh-or-self-contained-glb")))],
        R(mesh=I("/mesh"), native=Merge(V("geometry"), R(frame=G(V("native"), "/frame", C(None)), units=G(V("native"), "/units", C(None)))), semanticBindings=G(V("native"), "/semanticBindings", C([])),
          source=R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=I("/mesh")), canonicalMutation=C(False))),
        "actual-character-mesh-object")), functions)


def compile_selection(methodology):
    """Compile complete source pools and actual unbiased multi-slot sampling."""
    policy = methodology.get("selectionPolicy", {})
    taxonomy = methodology["taxonomy"]
    broad = policy.get("phaseOnePopulation") == 15
    minimum = policy.get("minimumTerms", 2 if broad else 0 if "grandConvergence" in policy else 1)
    if type(minimum) is not int or minimum < 0 or broad and minimum < 2:
        fail("invalid_selection_limit", "Signed minimum concept multiplicity must be nonnegative and preserve authored phase-one requirements")
    excluded = set(taxonomy.get("excludedLeaves", ())) | set(policy.get("excludedLeaves", ()))
    pools = pools_for_taxonomy({**taxonomy, "excludedLeaves": sorted(excluded)})
    functions = random_functions()
    automatic = policy.get("automaticDraw")
    if automatic is not None:
        # A file-authored automatic sampler is separate from selecting
        # primary concepts. No outside instruction, score, or reference
        # participates in the pinned draw's seed or eligible population.
        if (not isinstance(automatic,dict) or set(automatic)!={"minimumAtoms","maximumAtoms","population"} or
                any(type(automatic.get(k)) is not int or automatic[k]<1 for k in automatic) or
                automatic["maximumAtoms"]<automatic["minimumAtoms"] or len(pools["all"])<automatic["maximumAtoms"] or
                policy.get("fixedCount")!=automatic["population"] or policy.get("allowedKinds")!=[] or
                minimum!=0 or policy.get("maximumTerms")!=0):
            fail("invalid_automatic_draw","An automatic sampler needs a pinned positive extent, exact population and no manual selections")
        lo,hi=automatic["minimumAtoms"],automatic["maximumAtoms"]
        extent=Z("add",C(lo),Call("drawIndex",C(hi-lo+1),R(seed=I("/seed"),candidate=V("candidate"),role=C("extent")),C(0)))
        available=Filter(C(pools["all"]), Q("ne",Q("in",V("item"),Map(V("prior"),G(V("item"),"/identity"))),C(True)))
        next_binding=L([("pool",available),("identity",Call("draw",V("pool"),R(seed=I("/seed"),candidate=V("candidate"),slot=V("slot")),C(0)))],
            R(slot=V("slot"),identity=V("identity"),selection=R(kind=C("canonical"),state=C("bound"),pool=List(V("identity")),
                requested=R(kind=C("automatic-draw"))),native=At(C(keyed(taxonomy["entries"])),V("identity"))))
        bindings=Fold(Range(C(0),extent),C([]),Concat(V("prior"),List(next_binding)), "slot","prior")
        candidates=Map(Range(C(0),I("/count")),R(index=V("candidate"),group=C(None),bindings=bindings,frozen=C(True)),"candidate")
        return Program(Require(Both(Q("eq",I("/count"),C(automatic["population"])),Q("eq",Len(I("/selections")),C(0))),
            R(state=C("bound-selection"),candidates=candidates,seed=I("/seed"),replacementAcrossCandidates=C(True),
                taxonomyUnchanged=C(True),producedArtwork=C(False),selections=C([])),"owned-internal-automatic-draw"),functions)
    normalized = {"op": "normalize", "value": G(V("selection"), "/value", C("")), "lowercase": True, "trim": True}
    # `at` is evaluated only after membership, preserving an absent literal as
    # an explicitly scoped TLCR rather than converting it to a canonical SC.
    def named(table):
        return T(Q("in", V("query"), C(list(table))), At(C(table), V("query")), C([]))
    branch_choice, leaf_choice = named(pools["branches"]), named(pools["leaves"])
    ordinary = T(Q("gt", Len(V("leafPools")), C(0)), V("leafPools"), V("branchPools"))
    constrained = T(Q("gt", Len(V("branchPools")), C(0)), V("branchPools"), V("leafPools"))
    declared_kinds = methodology.get("selectionPolicy", {}).get("allowedKinds")
    if "allowedKinds" in policy and (not isinstance(declared_kinds, list) or
            any(not isinstance(kind, str) or kind not in {"fixed", "constrained", "wildcard", "literal"} for kind in declared_kinds) or
            len(set(declared_kinds)) != len(declared_kinds)):
        fail("invalid_selection_kind", "Signed selection kinds must be a distinct subset of fixed, constrained, wildcard and literal")
    kind = G(V("selection"), "/kind", C(""))
    clarification = R(state=C("clarification-required"), query=G(V("selection"), "/value", C("")), alternatives=V("choices"))
    canonical = R(state=C("bound"), kind=C("canonical"), pool=At(V("choices"), C(0)))
    temporary = R(state=C("bound"), kind=C("temporary-literal"), pool=List(G(V("selection"), "/value")),
        literal=G(V("selection"), "/value"), operativeFragment=G(V("selection"), "/operativeFragment", C(None)),
        canonicalAdmission=C(False), constructionRequired=Q("eq", G(V("selection"), "/operativeFragment", C(None)), C(None)))
    if declared_kinds is None:
        # Preserve the actual semantics of historical open-literal studies.
        choice = T(Q("in", kind, C(["constrained", "branch"])), constrained, ordinary)
        body = T(Q("eq", kind, C("wildcard")),
            R(state=C("bound"), kind=C("canonical"), pool=C(pools["all"])),
            T(Q("eq", Len(V("choices")), C(1)), canonical,
                T(Both(Q("eq", Len(V("choices")), C(0)), Q("gt", Len(V("query")), C(0)), Q("eq", kind, C("fixed"))),
                    temporary, clarification)))
        bindings = [("query", normalized), ("branchPools", branch_choice), ("leafPools", leaf_choice), ("choices", choice)]
    elif declared_kinds == ["fixed"]:
        # A fixed-only source has neither wildcard, literal nor branch draw.
        # Do not freeze an unreachable branch hierarchy in its signed VM
        # and do not spend a random draw to resolve a known singleton.
        body = T(Both(Q("eq", kind, C("fixed")), Q("ne", G(V("selection"), "/openLiteral", C(False)), C(True)),
            Q("eq", Len(V("choices")), C(1)), Q("eq", Len(At(V("choices"), C(0))), C(1))), canonical, clarification)
        bindings = [("query", normalized), ("choices", leaf_choice)]
    else:
        # An explicit policy is authoritative: a fixed choice cannot secretly
        # become a random draw from a branch or an unrecognised temporary term.
        effective_kind = T(Both(Q("eq", kind, C("fixed")), Q("eq", G(V("selection"), "/openLiteral", C(False)), C(True))),
            C("literal"), T(Q("eq", kind, C("branch")), C("constrained"), kind))
        choice = T(Q("eq", V("choiceKind"), C("fixed")), V("leafPools"),
            T(Q("eq", V("choiceKind"), C("constrained")), V("branchPools"), C([])))
        # A fixed leaf alias can itself refer ambiguously to several leaves;
        # requiring a singleton prevents a hidden random selection. Literal
        # admission must not bypass a known but excluded taxonomy identity.
        canonical_ready = Both(Q("eq", Len(V("choices")), C(1)),
            T(Q("eq", V("choiceKind"), C("fixed")), Q("eq", Len(At(V("choices"), C(0))), C(1)), C(True)))
        body = T(Q("in", V("choiceKind"), C(declared_kinds)),
            T(Q("eq", V("choiceKind"), C("wildcard")), R(state=C("bound"), kind=C("canonical"), pool=C(pools["all"])),
                T(Q("eq", V("choiceKind"), C("literal")),
                    T(Both(Q("gt", Len(V("query")), C(0)), Q("eq", Len(V("leafPools")), C(0)), Q("eq", Len(V("branchPools")), C(0))), temporary, clarification),
                    T(canonical_ready, canonical, clarification))),
            R(state=C("clarification-required"), query=G(V("selection"), "/value", C("")), alternatives=C([]), reason=C("selection-kind-not-declared")))
        bindings = [("query", normalized), ("branchPools", branch_choice), ("leafPools", leaf_choice), ("choiceKind", effective_kind), ("choices", choice)]
    functions["resolve"] = {"parameters": ["selection"], "body": L(bindings, body)}
    resolved = Map(I("/selections"), Merge(Call("resolve", V("item")), R(requested=V("item"))))
    ready = Q("eq", Len(Filter(V("resolved"), Both(Q("eq", G(V("item"), "/state"), C("bound")),
        Q("gt", Len(G(V("item"), "/pool", C([]))), C(0))))), Len(V("resolved")))
    distinct = policy.get("distinctWithinCandidate") is True
    if distinct:
        from .knowledge_methodology import distinct_slot_pools
        distinct_slot_pools(functions)
        # Feasibility is identical before each candidate's independent first draw.
        suffix = Filter(V("resolved"), Q("gt", V("index"), V("slot")))
        eligible = Call("methodology.selection.eligible", G(V("choice"), "/pool"), suffix,
            Map(V("prior"), G(V("item"), "/identity")))
        possible = Call("methodology.selection.eligible", G(At(V("resolved"), C(0)), "/pool"),
            Filter(V("resolved"), Q("gt", V("index"), C(0))), C([]))
        ready = Both(ready, T(Q("eq", Len(V("resolved")), C(0)), C(True), Q("gt", Len(possible), C(0))) if minimum==0 else Q("gt", Len(possible), C(0)))
    else:
        eligible = G(V("choice"), "/pool")
    binding = L([("slot", V("index")), ("eligible", eligible),
        ("identity", At(V("eligible"), C(0)) if declared_kinds == ["fixed"] else
                    T(Q("eq",Len(V("eligible")),C(1)),At(V("eligible"),C(0)),
                        Call("draw", V("eligible"), R(seed=I("/seed"), candidate=V("candidate"), slot=V("slot")), C(0))))],
        R(slot=V("slot"), identity=V("identity"),
          selection=Merge(V("choice"), R(eligiblePool=V("eligible"))) if distinct else V("choice"),
          native=T(Q("eq", G(V("choice"), "/kind"), C("canonical")),
                   At(C(keyed(methodology["taxonomy"]["entries"])), V("identity")), G(V("choice"), "/operativeFragment", C(None)))))
    bindings = Fold(V("resolved"), C([]), Concat(V("prior"), List(binding)), "choice", "prior") if distinct else Map(V("resolved"), binding, "choice")
    candidates = Map(Range(C(0), I("/count")), R(index=V("candidate"),
        group=Z("div", V("candidate"), C(5)) if broad else C(None), bindings=bindings, frozen=C(True)), "candidate")
    main = L([("resolved", resolved)], T(ready,
        R(state=C("bound-selection"), candidates=candidates, seed=I("/seed"), replacementAcrossCandidates=C(True),
          taxonomyUnchanged=C(True), producedArtwork=C(False), selections=V("resolved")),
        R(state=C("clarification-required"), candidates=C([]), seed=I("/seed"), replacementAcrossCandidates=C(True),
          taxonomyUnchanged=C(True), producedArtwork=C(False), selections=V("resolved"))))
    if broad:
        main = Require(Both(Q("eq", I("/count"), C(15)), Q("ge", Len(I("/selections")), C(2))),
                       main, "source-phase-one-fifteen-candidates-two-or-more-explicit-primaries")
    if "maximumTerms" in policy:
        if type(policy["maximumTerms"]) is not int or policy["maximumTerms"] < minimum:
            fail("invalid_selection_limit", "Signed maximum concept multiplicity must admit its minimum")
        main = Require(Q("le", Len(I("/selections")), C(policy["maximumTerms"])), main, "owned-methodology-concept-multiplicity")
    if "fixedCount" in policy:
        fixed = policy["fixedCount"]
        if type(fixed) is not int or fixed <= 0 or broad and fixed != 15:
            fail("invalid_selection_limit", "Signed fixed population must be positive and preserve historical phase-one policy")
        main = Require(Q("eq", I("/count"), C(fixed)), main, "owned-methodology-fixed-population")
    if "allowedCounts" in policy:
        counts=policy["allowedCounts"]
        if not isinstance(counts,list) or not counts or len(counts)!=len(set(counts)) or any(type(n) is not int or n<=0 for n in counts):
            fail("invalid_selection_limit","Allowed populations must be distinct positive counts")
        main=Require(Q("in",I("/count"),C(counts)),main,"owned-methodology-allowed-populations")
    if "minimumTerms" in policy or minimum==0:
        main = Require(Both(Q("gt", I("/count"), C(0)), Q("ge", Len(I("/selections")), C(minimum))), main, "owned-methodology-minimum-concepts")
    else:
        main = Require(Both(Q("gt", I("/count"), C(0)), Q("gt", Len(I("/selections")), C(0))), main, "nonempty-population-and-concept-selection")
    from .knowledge_methodology_concepts import with_predecessors
    return Program(with_predecessors(methodology, main), functions)


def methodology_control_domain(control):
    lower, upper = finite(control.get("minimum", -100.0)), finite(control.get("maximum", 100.0))
    if lower > upper or not math.isfinite(upper - lower):
        fail("invalid_creative_domain", "Signed creative score interval is invalid")
    return lower, upper


def methodology_control_entries(methodology):
    """X is no imposed target, not a random number or an implicit zero.

    Preserve an existing explicit default (including retention=70). The
    file-owned proposal sees each unconstrained property alongside its actual
    selected bindings, inherited native design and context on every replay.
    """
    defaults = {}
    for identity, control in keyed(methodology.get("controls", {})).items():
        lower, upper = methodology_control_domain(control)
        autonomous = control.get("autonomous", True) is not False
        value = control.get("default", "X" if autonomous else max(lower, min(upper, 0.0)))
        if (value == "X" and not autonomous) or (value != "X" and not lower <= finite(value) <= upper):
            fail("invalid_creative_default", "A signed creative default is X or its exact local score", control=identity)
        defaults[identity] = value
    return Entries(Merge(C(defaults), I("/controls")))


def control_calibration_rules(controls):
    """Purpose & rules: mathematical anchors, not historical or executed trials."""
    rows = {}
    for identity, control in keyed(controls).items():
        calibration = control.get("calibration", {})
        kind = calibration.get("kind", "signed-parabolic")
        lower, upper = methodology_control_domain(control)
        scores = sorted(set([lower, lower + (upper-lower)*0.25, lower + (upper-lower)*0.5,
            lower + (upper-lower)*0.75, upper] + ([0.] if lower <= 0 <= upper else [])))
        if kind == "signed-parabolic":
            # Keep the independent anchors explicit. Do not copy the portable
            # forward expression into the answer key used to check it.
            anchors = list(zip(scores, (-100., -25., 0., 25., 100.))) if (lower,upper)==(-100.,100.) else [(s,s*abs(s)/100.0) for s in scores]
            tests = [{"score": s, "expected": y, "inverseScores": [s]} for s, y in anchors]
            law = {"kind": kind, "origin": "checkpoint19-symmetric-default",
                   "forward": "s*abs(s)/100", "inverse": "sign(y)*10*sqrt(abs(y))"}
        elif kind == "source-polynomial" and calibration.get("sourceRevision"):
            coeff = calibration.get("coefficients")
            if not isinstance(coeff, (list, tuple)) or len(coeff) != 3:
                fail("invalid_calibration", "A source polynomial requires its three verified coefficients", control=identity)
            a, b, c = map(finite, coeff)
            law = {"kind": kind, "origin": "source-pinned", "sourceRevision": calibration["sourceRevision"],
                   "forward": "a*s*s+b*s+c", "coefficients": [a, b, c],
                   "inverse": ("all real solutions of a*s*s+b*s+c=y in [-100,100]" if (lower,upper)==(-100.,100.) else f"all real solutions of a*s*s+b*s+c=y in [{lower},{upper}]")}
            if a and lower < -0.5 * b / a < upper:
                scores = sorted(set([*scores, -0.5 * b / a]))
            tests = []
            for score in scores:
                row = {"score": score, "expected": finite((a * score + b) * score + c)}
                # The second root follows independently from the sum of
                # roots. A many-to-one calibration must not choose a score.
                if not a and not b:
                    row["inverseInterval"] = [lower, upper]
                else:
                    roots = {score}
                    if a:
                        other = -b / a - score
                        if lower <= other <= upper:
                            roots.add(other)
                    row["inverseScores"] = sorted(roots)
                tests.append(row)
        else:
            fail("unrecovered_calibration", "Creative-control calibration has no recovered authority", control=identity)
        rows[identity] = {**law, "units": control.get("units"), "domain": [lower, upper],
            "operation": "methodology.controls", "tests": tests, "autonomousInput": "X",
            "autonomousOutput": "X", "scope": "declared-checks-not-observations"}
    return rows


def compile_controls(controls):
    records = keyed(controls)
    rules = control_calibration_rules(controls)
    functions = {}
    for identity, control in records.items():
        calibration = rules[identity]
        origin = calibration["origin"]
        if calibration["kind"] == "signed-parabolic":
            forward = A("div", A("mul", V("score"), A("abs", V("score"))), C(100.0))
            inverse = A("mul", T(Q("lt", V("y"), C(0.0)), C(-10.0), C(10.0)), A("sqrt", A("abs", V("y"))))
            inverse_roundoff = A("mul", A("abs", V("score")), C(8 * 2.220446049250313e-16))
            value = L([("y", forward)], Require(Q("le", A("abs", A("sub", V("score"), inverse)),
                T(Q("gt", inverse_roundoff, C(1e-10)), inverse_roundoff, C(1e-10))),
                V("y"), "signed-parabolic-inverse-score"))
        else:
            a, b, c = calibration["coefficients"]
            value = A("add", A("mul", C(a), V("score"), V("score")), A("mul", C(b), V("score")), C(c))
        # An unconstrained property is a distinct typed choice delivered to
        # the same owned constructor, never fed through the numeric curve.
        free = R(value=C("X"), input=C("X"), units=C(control.get("units")),
            calibrationOrigin=C("autonomous-native-construction"), historicalCalibrationRecovered=C(False))
        lower, upper = calibration["domain"]
        numeric = Require(Both(Q("ge", A("add", V("score"), C(0.0)), C(lower)), Q("le", A("add", V("score"), C(0.0)), C(upper))),
            R(value=value, input=V("score"), units=C(control.get("units")), calibrationOrigin=C(origin),
              historicalCalibrationRecovered=C(origin == "source-pinned")), "signed-creative-control-domain")
        functions[identity] = {"parameters": ["score"], "body": T(Q("eq", V("score"), C("X")), free if control.get("autonomous",True) is not False else Require(C(False), C(None), "fixed-signed-creative-control"), numeric)}
    # Entry dispatch is compiled with exact own control names, never a dynamic
    # ambient function name or a silently shared calibration for all methods.
    body = Require(C(False), C(None), "unknown-methodology-control")
    for identity in sorted(records, reverse=True):
        body = T(Q("eq", I("/control"), C(identity)), Call(identity, I("/score")), body)
    return Program(body, functions)


def methodology_measurements(descriptors):
    """Lower the file's actual native scalar/vector/categorical measurements."""
    values, distances, weights = {}, {}, {}
    for identity, descriptor in sorted(descriptors.items()):
        weights[identity] = finite(descriptor.get("weight", 1))
        if weights[identity] < 0:
            fail("invalid_differentiation", "Native measurement weight cannot be negative", descriptor=identity)
        if descriptor.get("path"):
            if not descriptor["path"].startswith("/"):
                fail("invalid_native_measurement", "Native descriptor path is not a scoped JSON pointer", descriptor=identity)
            values[identity] = G(G(V("candidate"), "/native"), descriptor["path"], C(None))
        elif descriptor.get("measure") in ("node-count", "relation-count"):
            field = "/nodes" if descriptor["measure"] == "node-count" else "/relations"
            values[identity] = Len(Entries(G(G(V("candidate"), "/native"), descriptor.get("graphPath", "/graph") + field)))
        else:
            fail("unacquired_native_measurement", "A descriptor requires an actual native path or structural measurement", descriptor=identity)
        left, right = At(G(V("left"), "/values"), C(identity)), At(G(V("right"), "/values"), C(identity))
        if descriptor["metric"] == "categorical":
            distance = T(Q("eq", left, right), C(0.0), C(1.0))
        elif descriptor["metric"] == "normalized-l2":
            scale = finite(descriptor["scale"])
            if scale <= 0:
                fail("invalid_differentiation", "Native vector distance needs a positive declared scale", descriptor=identity)
            distance = Require(Both(Q("eq", Len(left), Len(right)), Q("gt", Len(left), C(0))), A("div", A("sqrt",
                Fold(Range(C(0), Len(left)), C(0.0), A("add", V("acc"), A("pow", A("sub", At(left, V("item")), At(right, V("item"))), C(2.0))))), C(scale)), "native-diversity-vector-shape")
        elif descriptor["metric"] == "normalized-absolute":
            scale = finite(descriptor["scale"])
            if scale <= 0:
                fail("invalid_differentiation", "Native scalar distance needs a positive declared scale", descriptor=identity)
            distance = A("div", A("abs", A("sub", left, right)), C(scale))
        elif descriptor["metric"] == "set-jaccard":
            distance = L([("union", {"op": "unique", "value": Concat(left, right)}),
                ("intersection", {"op": "unique", "value": Filter(left, Q("in", V("item"), right))})],
                T(Q("eq", Len(V("union")), C(0)), C(0.0), A("sub", C(1.0), A("div", Len(V("intersection")), Len(V("union"))))))
        else:
            fail("invalid_differentiation", "Native differentiation metric has no owned implementation", descriptor=identity)
        distances[identity] = T(Both(Q("ne", left, C(None)), Q("ne", right, C(None))), distance, C(None))
    return values, distances, weights


def compile_methodology_population(methodology):
    """Measure every candidate pair and the complete native design population."""
    from .knowledge_methodology_direct import direct_methodology, direct_population_methodology, direct_count_constraint
    if direct_population_methodology(methodology):
        # Integrity-only independent outputs. The file's actual predicates,
        # not a generic aggregate creative score, decide each construction.
        rows=I("/candidates")
        valid=Filter(rows,Both(Q("ne",G(V("item"),"/native",C(None)),C(None)),
            Q("eq",G(V("item"),"/validation/valid",C(None)),C(True)),
            Q("eq",G(V("item"),"/integrationEvidence/valid",C(None)),C(True))))
        fixed=methodology["selectionPolicy"].get("fixedCount")
        index=Map(rows,G(V("item"),"/index"))
        ready=Both(Q("ge",I("/requested"),C(1)),Q("eq", Len(rows),I("/requested")),
            Q("eq",Len(valid),Len(rows)),Q("eq",index,Range(C(0),I("/requested"))))
        if fixed is not None: ready=Both(ready,Q("eq",I("/requested"),C(fixed)))
        return Program(L([("ready",ready)],R(state=T(V("ready"),C("native-predicates-satisfied"),C("incomplete")),
            pairs=C([]), dimensions=C([]), failures=T(V("ready"),C([]),List(R(code=C("authored-population-unvalidated")))),
            accepted=C(False),artisticDifferentiation=C("independent-evaluation-required"))))
    if direct_methodology(methodology):
        # Single construction does not have a diversity cohort. Retain the
        # native validation decision, not a fictional pair comparison.
        rows = I("/candidates")
        actual = T(Q("eq", Len(rows), C(1)), At(rows, C(0)), C({}))
        ready = Both(Q("eq", I("/requested"), C(1)), Q("eq", Len(rows), C(1)),
            Q("ne", G(V("candidate"), "/native", C(None)), C(None)),
            Q("eq", G(V("candidate"), "/validation/valid", C(None)), C(True)),
            Q("eq", G(V("candidate"), "/integrationEvidence/valid", C(None)), C(True)))
        return Program(L([("candidate", actual), ("ready", ready)],
            R(state=T(V("ready"), C("native-predicates-satisfied"), C("incomplete")), pairs=C([]), dimensions=C([]),
              failures=T(V("ready"), C([]), List(R(code=C("authored-construction-unvalidated")))), accepted=C(False),
              artisticDifferentiation=C("not-a-population-study"))))
    descriptors = keyed(methodology["differentiation"]["descriptors"])
    if not descriptors:
        fail("unacquired_differentiation", "A Methodology must own actual native differentiation measurements")
    minimum = finite(methodology["differentiation"]["minimumDistance"])
    if minimum < 0:
        fail("invalid_differentiation", "Native differentiation threshold must be nonnegative")
    values, distances, weights = methodology_measurements(descriptors)
    total_weight = sum(weights.values())
    if total_weight <= 0:
        fail("invalid_differentiation", "At least one actual native measurement must contribute")
    values = {name: T(Q("eq", G(V("candidate"), "/native", C(None)), C(None)), C(None), value) for name, value in values.items()}
    broad = methodology.get("selectionPolicy", {}).get("phaseOnePopulation") == 15
    matrix = {"slots": Len(G(V("candidate"), "/bindings", C([]))),
              "effects": Len(G(V("candidate"), "/integrationEvidence/effects", C([])))} if broad else {}
    # Repeated pair comparisons need the native observations, not a copy of
    # every successful candidate's complete intervention lattice and receipts.
    # Preserve the actual failing witnesses for targeted repair.
    def evidence(path):
        actual = G(V("candidate"), path, C(None))
        return T(Q("eq", G(V("candidate"), path + "/valid", C(None)), C(True)), R(valid=C(True)), actual)
    measured = Map(I("/candidates"), R(index=V("index"), values=R(**values), **matrix,
        nativeStateDigest={"op": "digest", "domain": "Methodology-archive-native-state/1",
            "value": G(V("candidate"), "/native", C(None))},
        invariantValidation=evidence("/validation"), integrationEvidence=evidence("/integrationEvidence")), "candidate")
    if broad:
        from .knowledge_methodology_phase_one import phase_one_pair, phase_one_groups, phase_one_history
    floor = T(Q("eq", Z("div", V("i"), C(5)), Z("div", V("j"), C(5))), C(minimum), C(0.0)) if broad else C(minimum)
    pair = R(pair=List(V("i"), V("j")), values=V("distances"), distance=V("distance"), minimum=floor,
        state=T(V("observed"), T(Both(
            Q("ne", G(V("left"), "/nativeStateDigest"), G(V("right"), "/nativeStateDigest")),
            Q("gt", V("distance"), C(0.0)), Q("ge", V("distance"), floor)),
            C("distinct-under-native-metric"), C("native-population-collision")), C("unobserved-native-diversity")))
    distance_body = L([("distances", R(**distances)),
            ("observed", Q("eq", Len(Filter(Entries(V("distances")), Q("ne", At(V("item"), C(1)), C(None)))), C(len(descriptors)))),
            ("distance", T(V("observed"), A("div", A("add", *[A("mul", C(weight), At(V("distances"), C(identity))) for identity, weight in weights.items()]), C(total_weight)), C(None)))],
            phase_one_pair(descriptors, pair) if broad else pair)
    functions = {}
    if broad:
        functions["methodology.phase-one-distance"] = {"parameters": ["i", "j", "left", "right"], "body": distance_body}
        compare = Call("methodology.phase-one-distance", V("i"), V("j"), At(V("measured"), V("i")), At(V("measured"), V("j")))
    else:
        compare = L([("left", At(V("measured"), V("i"))), ("right", At(V("measured"), V("j")))], distance_body)
    pairs = Fold(Range(C(0), Len(V("measured"))), C([]), Concat(V("acc"), Map(
        Range(Z("add", V("i"), C(1)), Len(V("measured"))), compare, "j")), "i")
    dimensions = List(*[L([("values", Map(V("measured"), At(G(V("item"), "/values"), C(identity))))],
        R(descriptor=C(identity), count=Len({"op": "unique", "value": Filter(V("values"), Q("ne", V("item"), C(None)))}),
          required=C(descriptor.get("minimumDistinct", 1)), observations=Len(Filter(V("values"), Q("ne", V("item"), C(None)))),
          state=T(Both(Q("eq", Len(Filter(V("values"), Q("ne", V("item"), C(None)))), Len(V("measured"))),
               Q("ge", Len({"op": "unique", "value": Filter(V("values"), Q("ne", V("item"), C(None)))}), C(descriptor.get("minimumDistinct", 1)))),
               C("native-coverage-satisfied"), C("insufficient-native-coverage")))) for identity, descriptor in sorted(descriptors.items())])
    failures = Concat(
        Map(Filter(V("pairs"), Q("ne", G(V("item"), "/state"), C("distinct-under-native-metric"))), R(code=G(V("item"), "/state"), pair=G(V("item"), "/pair"), witness=V("item"))),
        Map(Filter(V("dimensions"), Q("ne", G(V("item"), "/state"), C("native-coverage-satisfied"))), R(code=G(V("item"), "/state"), descriptor=G(V("item"), "/descriptor"), witness=V("item"))),
        Map(Filter(V("measured"), Q("ne", G(V("item"), "/invariantValidation/valid", C(None)), C(True))),
            R(code=C("native-invariant-unproven"), candidate=G(V("item"), "/index"), witness=G(V("item"), "/invariantValidation"))),
        Map(Filter(V("measured"), Q("ne", G(V("item"), "/integrationEvidence/valid", C(None)), C(True))),
            R(code=C("joint-integration-unproven"), candidate=G(V("item"), "/index"), witness=G(V("item"), "/integrationEvidence"))),
        T(Q("eq", Len(V("measured")), I("/requested")), C([]), List(R(code=C("incomplete-population"), requested=I("/requested"), available=Len(V("measured"))))))
    checks = [("measured", measured), ("pairs", pairs), ("dimensions", dimensions), ("failures", failures)]
    if broad:
        checks.extend([("review", phase_one_groups()), ("related", phase_one_history()),
            ("dimensions", Concat(V("dimensions"), G(V("related"), "/dimensions"), G(V("review"), "/dimensions"))),
            ("failures", Concat(V("failures"), G(V("review"), "/failures"), G(V("related"), "/failures")))])
    return Program(L(checks,
        R(state=T(Q("eq", Len(V("failures")), C(0)), C("native-predicates-satisfied"), C("incomplete")), pairs=V("pairs"), dimensions=V("dimensions"), failures=V("failures"),
          accepted=C(False), artisticDifferentiation=C("requires-independent-comparison"))), functions)


def compile_methodology_validation(methodology):
    """Compile acquired native predicates rather than trust generated flags."""
    predicates = keyed(methodology["invariants"])
    if not predicates:
        fail("unacquired_native_predicates", "A Methodology needs actual file-owned construction predicates")
    rows = []
    for identity, predicate in sorted(predicates.items()):
        expression = predicate.get("predicate")
        if not isinstance(expression, dict) or not expression.get("op"):
            fail("unacquired_native_predicate", "A constraint description is not an implemented native predicate", predicate=identity)
        rows.append(R(id=C(identity), valid=expression, scope=C(predicate["scope"]), authority=C(predicate["authority"]),
                      evidence=C(predicate.get("evidence", []))))
    bindings = [("predicates", List(*rows))]
    valid = Q("eq", Len(Filter(V("predicates"), Q("eq", G(V("item"), "/valid"), C(True)))), Len(V("predicates")))
    extra = {}
    if "writtenPolicy" in methodology:
        from .knowledge_written_methodology import compile_written_evaluation
        bindings.append(("writtenEvaluation", compile_written_evaluation(methodology["writtenPolicy"])))
        valid = Both(valid, G(V("writtenEvaluation"), "/constraintsSatisfied"))
        extra["writtenEvaluation"] = V("writtenEvaluation")
    return Program(L(bindings, R(valid=valid, predicates=V("predicates"),
        authority=C(methodology["authority"]), independentArtisticEvaluation=C("required"), **extra)),
        methodology.get("predicateFunctions", {}))


def compile_methodology_integration(methodology):
    """Evaluate the complete intervention lattice and actual exclusion witnesses.

    Missing counterfactuals are never zero measurements. An exact native role
    incompatibility remains a scoped infeasibility result and can be consumed
    by an owned effect/joint predicate; it is not silently assigned a statistic.
    Both numeric interaction and nonphysical typed witnesses remain usable.
    """
    from .knowledge_methodology_direct import direct_methodology, compile_direct_integration
    if direct_methodology(methodology):
        return compile_direct_integration(methodology)
    integration = methodology["integration"]
    threshold = finite(integration["minimumEffect"])
    mixed_threshold = finite(integration["minimumMixedInteraction"])
    if min(threshold, mixed_threshold) <= 0 or not integration["statisticPath"].startswith("/"):
        fail("unacquired_integration_predicate", "Joint integration requires a native statistic and positive admitted thresholds")
    joint = integration.get("jointPredicate")
    if joint is not None and (not isinstance(joint, dict) or joint.get("op") == "const"):
        fail("unimplemented_joint_predicate", "A joint integration witness requires an actual native predicate")
    effect = integration.get("effectPredicate")
    if effect is not None and (not isinstance(effect, dict) or not effect.get("op") or effect.get("op") == "const"):
        fail("unimplemented_effect_predicate", "A nonnumeric intervention effect needs its actual native comparison")
    explicit_infeasibility = Both(
        Q("eq", G(V("row"), "/construction/state", C(None)), C("incompatible-native-role-incidence")),
        Q("eq", G(V("row"), "/construction/fit/feasibility/feasible", C(None)), C(False)),
        Q("gt", Len(G(V("row"), "/construction/fit/feasibility/deficiency/roles", C([]))),
            Len(G(V("row"), "/construction/fit/feasibility/deficiency/targets", C([])))))
    rows = Map(I("/counterfactuals"), R(mask=G(V("row"), "/mask"), active=G(V("row"), "/active"),
        state=G(V("row"), "/state"), native=G(V("row"), "/native"), receipt=G(V("row"), "/receipt"), seed=G(V("row"), "/seed"),
        subsetValidation=G(V("row"), "/subsetValidation", C(None)), fullConjunctionValidation=G(V("row"), "/fullConjunctionValidation", C(None)),
        verificationReceipts=G(V("row"), "/verificationReceipts", C([])),
        scopedInfeasibility=explicit_infeasibility, infeasibilityEvidence=G(V("row"), "/construction/fit/feasibility", C(None)),
        statistic=T(Q("eq", G(V("row"), "/state"), C("constructed")), G(G(V("row"), "/native"), integration["statisticPath"], C(None)), C(None))), "row")
    numeric = lambda term: G({"op": "match", "value": term, "pattern": {"$var": "statistic", "$type": "number"}}, "/matched")
    # The full mixed difference alone cannot distinguish a connected coalition
    # of interacting concepts from independent additive groups. Decompose the
    # same authenticated native intervention lattice by a fast Boolean-lattice
    # Mobius transform (one pass per concept). A missing or infeasible
    # observation propagates as unknown rather than being imputed as zero.
    functions = deepcopy(integration.get("functions", {}))
    spectrum_name = "methodology.integration.spectrum"
    if spectrum_name in functions:
        fail("native_function_collision", "Owned integration cannot shadow the native interaction transform")
    known = lambda value: T(numeric(value), value, C(None))
    bit = Z("shl", C(1), V("bitIndex"))
    current = At(V("coefficients"), V("mask"))
    prior = At(V("coefficients"), Z("xor", V("mask"), bit))
    transform = Fold(Range(C(0), Len(V("concepts"))),
        Map(V("measurements"), known(V("item"))),
        Map(Range(C(0), Len(V("coefficients"))),
            T(Q("eq", Z("and", V("mask"), bit), C(0)), current,
                T(Both(numeric(current), numeric(prior)), A("sub", current, prior), C(None))), "mask"),
        "bitIndex", "coefficients")
    members = Filter(Range(C(0), Len(V("concepts"))),
        Q("ne", Z("and", V("mask"), Z("shl", C(1), V("item"))), C(0)))
    terms = Map(Range(C(0), Len(V("coefficients"))),
        L([("members", members), ("coefficient", At(V("coefficients"), V("mask")))],
            R(mask=V("mask"), order=Len(V("members")), slots=V("members"),
                concepts=Map(V("members"), At(V("concepts"), V("item"))), coefficient=V("coefficient"),
                observed=numeric(V("coefficient")),
                coupled=T(Both(Q("ge", Len(V("members")), C(2)), numeric(V("coefficient"))),
                    Q("ge", A("abs", V("coefficient")), V("minimumMixedInteraction")), C(False)))), "mask")
    effects_for_measurement = Map(Range(C(0), Len(V("concepts"))),
        L([("full", At(V("measurements"), Z("sub", Len(V("measurements")), C(1)))),
            ("without", At(V("measurements"), Z("xor", Z("sub", Len(V("measurements")), C(1)), Z("shl", C(1), V("slot"))))),
            ("change", T(Both(numeric(V("full")), numeric(V("without"))), A("abs", A("sub", V("full"), V("without"))), C(None)))],
            R(slot=V("slot"), concept=At(V("concepts"), V("slot")), change=V("change"),
                influential=T(numeric(V("change")), Q("ge", V("change"), V("minimumEffect")), C(False)))), "slot")
    functions[spectrum_name] = {"parameters": ["concepts", "measurements", "minimumEffect", "minimumMixedInteraction"], "body":
        L([("coefficients", transform), ("terms", terms)],
            R(allObserved=Q("eq", Len(Filter(V("measurements"), numeric(V("item")))), Len(V("measurements"))),
                terms=V("terms"), effects=effects_for_measurement,
                coupledMasks=Map(Filter(V("terms"), G(V("item"), "/coupled")), G(V("item"), "/mask"))))}
    # Further channels are authored file-owned observations of native output,
    # not inferred taxonomy attributes or a weighted artistic score.
    channels = [("primary", integration["statisticPath"], threshold, mixed_threshold, {})]
    for identity, channel in sorted(keyed(integration.get("interactionMeasurements", {})).items()):
        path = channel.get("statisticPath")
        if identity == "primary" or not isinstance(path, str) or not path.startswith("/") or not all(channel.get(key) for key in ("scope", "units", "authority")):
            fail("unscoped_native_interaction_measurement", "Each additional interaction channel needs an actual native path, units, scope and authority", channel=identity)
        channel_effect, channel_mixed_effect = finite(channel["minimumEffect"]), finite(channel["minimumMixedInteraction"])
        if min(channel_effect, channel_mixed_effect) <= 0:
            fail("invalid_native_interaction_threshold", "Native interaction thresholds must be strictly positive", channel=identity)
        channels.append((identity, path, channel_effect, channel_mixed_effect, {key: channel[key] for key in ("scope", "units", "authority")}))
    channel_rows = []
    for identity, path, channel_effect, channel_mixed_effect, authority in channels:
        measurements = Map(V("rows"), T(Both(Q("eq", G(V("row"), "/state"), C("constructed")),
            Q("eq", G(V("row"), "/subsetValidation/valid", C(None)), C(True))),
            G(G(V("row"), "/native"), path, C(None)), C(None)), "row")
        channel_rows.append(Merge(R(id=C(identity), path=C(path), scope=C(authority),
            minimumEffect=C(channel_effect), minimumMixedInteraction=C(channel_mixed_effect)),
            Call(spectrum_name, I("/requiredConcepts"), measurements, C(channel_effect), C(channel_mixed_effect))))
    # Discover native fields outside the pre-authored measurement channels.
    # This is an examination of actual interventions, not a new taxonomy,
    # scoring rule, or authorization to change the Methodology.
    variable_page = integration.get("variableDiscoveryPageSize", 128)
    if type(variable_page) is not int or variable_page < 1:
        fail("invalid_variable_discovery_page", "Native variable search needs a positive bounded page")
    variable_discovery = {"op": "intervention.discover", "rows": I("/counterfactuals"),
        "concepts": I("/requiredConcepts"), "declared": C([path for _, path, _, _, _ in channels]),
        "policy": R(maximumPaths=C(variable_page), after=C(None), observePaths=C(methodology_observed_parameter_paths(methodology)),
            observeParameters=C(methodology_observed_alignments(methodology)))}
    all_masks = Fold(Filter(V("spectra"), G(V("item"), "/allObserved")), C([]),
        Concat(V("acc"), G(V("item"), "/coupledMasks")))
    # Significant hyperedges from complete independently scoped channels give
    # an exact connected-component witness at their declared tolerances.
    # This proves nonseparability of the observed statistics, not artistic
    # quality or an unmeasured physical/semantic relationship.
    reach = Fold(Range(C(0), Len(I("/requiredConcepts"))), C(1),
        Fold(V("coupledMasks"), V("reachable"),
            T(Q("ne", Z("and", V("component"), V("edge")), C(0)), Z("or", V("component"), V("edge")), V("component")),
            "edge", "component"), "pass", "reachable")
    spectrum = L([("spectra", List(*channel_rows)), ("coupledMasks", {"op": "unique", "value": all_masks}),
        ("reachable", reach)],
        R(channels=V("spectra"), coupledMasks=V("coupledMasks"), reachableMask=V("reachable"),
            fullyConnected=Both(Q("gt", Len(I("/requiredConcepts")), C(1)), Q("eq", V("reachable"), Z("sub", V("count"), C(1)))),
            independentlyAccepted=C(False)))
    observed = Both(Q("eq", G(V("row"), "/state"), C("constructed")), Q("ne", G(V("row"), "/native"), C(None)),
        Q("eq", G(V("row"), "/subsetValidation/valid", C(None)), C(True)))
    complete = Q("eq", Len(Filter(V("rows"), Either(observed, G(V("row"), "/scopedInfeasibility")), "row")), V("count"))
    measured = Q("eq", Len(Filter(V("rows"), numeric(G(V("item"), "/statistic")))), V("count"))
    expected_active = Map(Filter(Range(C(0), Len(I("/requiredConcepts"))),
        Q("ne", Z("and", G(V("row"), "/mask"), Z("shl", C(1), V("item"))), C(0))), At(I("/requiredConcepts"), V("item")))
    integrity = Both(Q("eq", Len(V("rows")), V("count")),
        Q("eq", Len(Filter(V("rows"), Both(Q("eq", G(V("row"), "/mask"), V("index")), Q("eq", G(V("row"), "/active"), expected_active),
            Q("eq", G(V("row"), "/seed"), G(At(V("rows"), Z("sub", V("count"), C(1))), "/seed"))), "row")), V("count")),
        Q("eq", G(At(V("rows"), Z("sub", V("count"), C(1))), "/native"), I("/native")))
    effects = Map(Range(C(0), Len(I("/requiredConcepts"))), L([
        ("mask", Z("xor", Z("sub", V("count"), C(1)), Z("shl", C(1), V("concept")))),
        ("without", At(V("rows"), V("mask"))),
        ("change", T(Both(numeric(V("statistic")), numeric(G(V("without"), "/statistic"))),
            A("abs", A("sub", V("statistic"), G(V("without"), "/statistic"))), C(None))),
        ("witness", effect if effect is not None else C(False))],
        R(concept=At(I("/requiredConcepts"), V("concept")), counterfactual=V("without"),
          change=V("change"), typedWitness=V("witness"),
          nativeChannels=Map(G(V("spectrum"), "/channels"), R(channel=G(V("item"), "/id"),
              effect=At(G(V("item"), "/effects"), V("concept")))),
          influential=Either(
            Both(Q("ne", V("change"), C(None)), Q("ge", V("change"), C(threshold))), Q("eq", V("witness"), C(True)),
            Q("gt", Len(Filter(G(V("spectrum"), "/channels"),
                Both(G(V("item"), "/allObserved"), G(At(G(V("item"), "/effects"), V("concept")), "/influential")))), C(0))))), "concept")
    mixed = T(Both(V("complete"), V("measured")), Fold(V("rows"), C(0.0), A("add", V("acc"), A("mul",
        T(Q("eq", Z("rem", Z("sub", Len(I("/requiredConcepts")), Len(G(V("row"), "/active"))), C(2)), C(0)), C(1.0), C(-1.0)),
        G(V("row"), "/statistic"))), "row"), C(None))
    exclusions = Filter(V("rows"), Both(Q("lt", G(V("row"), "/mask"), Z("sub", V("count"), C(1))), observed,
        Q("eq", G(V("row"), "/fullConjunctionValidation/valid", C(None)), C(False))), "row")
    body = L([("statistic", G(I("/native"), integration["statisticPath"], C(None))), ("complete", complete), ("measured", measured),
        ("spectrum", spectrum), ("effects", effects), ("mixed", mixed), ("exclusions", exclusions),
        ("joint", joint if joint is not None else C(False)),
        ("allEffects", Q("eq", Len(Filter(V("effects"), Q("eq", G(V("item"), "/influential"), C(True)))), Len(I("/requiredConcepts"))))],
        R(valid=Both(V("complete"), V("allEffects"), Q("eq", G(At(V("rows"), Z("sub", V("count"), C(1))), "/subsetValidation/valid", C(None)), C(True)),
            Either(Q("le", Len(I("/requiredConcepts")), C(1)), Both(Q("gt", Len(V("exclusions")), C(0)), Either(
                Both(Q("ne", V("mixed"), C(None)), Q("ge", A("abs", V("mixed")), C(mixed_threshold))),
                G(V("spectrum"), "/fullyConnected"), Q("eq", V("joint"), C(True)))))),
          effects=V("effects"), mixedInteraction=V("mixed"), jointWitness=V("joint"), interactionSpectrum=V("spectrum"), counterfactuals=V("rows"),
          incompleteCounterfactuals=Filter(V("rows"), {"op": "not", "value": Either(observed, G(V("row"), "/scopedInfeasibility"))}, "row"),
          allSubsetsResolved=V("complete"), counterfactualIntegrity=C(True), properSubsetExclusions=V("exclusions"),
          variableDiscovery=variable_discovery, independentArtisticEvaluation=C("required")))
    return Program(Require(Both(Q("gt", Len(I("/requiredConcepts")), C(0)), Q("lt", Len(I("/requiredConcepts")), C(64))),
        L([("rows", rows), ("count", Z("shl", C(1), Len(I("/requiredConcepts"))))], Require(integrity, body,
            "complete-same-seed-ordered-native-intervention-lattice")), "finite-nonempty-native-intervention-domain"), functions)


def methodology_observed_parameter_paths(methodology):
    # Invariant measured parameters are useful negative evidence; they
    # are not promoted to newly discovered variable candidates.
    paths = []
    for parameter in methodology.get("archiveSearch",{}).get("mutations",{}).get("parameters",()):
        if parameter.get("semanticAlignment"):
            paths.extend(row["path"] for row in parameter["semanticAlignment"]["variants"])
        else:
            paths.append(parameter["path"])
    return sorted(set(paths))


def methodology_observed_alignments(methodology):
    return [parameter for parameter in methodology.get("archiveSearch",{}).get("mutations",{}).get("parameters",())
            if parameter.get("semanticAlignment")]


def compile_methodology_variable_discovery(methodology):
    integration = methodology["integration"]
    page = integration.get("variableDiscoveryPageSize", 128)
    if type(page) is not int or page < 1:
        fail("invalid_variable_discovery_page", "Native variable search needs a positive bounded page")
    paths = [integration["statisticPath"]] + [
        channel["statisticPath"] for _, channel in sorted(keyed(integration.get("interactionMeasurements", {})).items())]
    return Program({"op": "intervention.discover", "rows": I("/counterfactuals"), "concepts": I("/requiredConcepts"),
        "declared": C(paths), "policy": R(maximumPaths=C(page), after=G(I("/cursor"), "/after", C(None)),
            observePaths=C(methodology_observed_parameter_paths(methodology)),
            observeParameters=C(methodology_observed_alignments(methodology)),
            latticeDigest=G(I("/cursor"), "/latticeDigest", C(None)))})


def compile_methodology_learning(methodology, profile_id, namespace):
    """Learn a reusable allocation policy, not a new artistic score.

    The actual signed experiment memories are supplied by experience_learning.
    The owned operation returns an exact portable profile delta; the existing
    private candidate and independent release cycle must admit that delta
    before another invocation can consume it. No receiver-side adaptation.
    """
    parameters = methodology["archiveSearch"]["mutations"]["parameters"]
    page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"),
        revision=C("self"), id=C(profile_id), limit=C(1))}
    root = Require(Q("eq", Len(G(V("page"), "/records")), C(1)),
        At(G(V("page"), "/records"), C(0)), "actual-Methodology-learning-owner")
    previous = G(V("root"), "/payload/data/methodology/learnedVariableSearch", C(None))
    policy = {"op": "intervention.learn", "evidence": I("/evidence"), "parameters": C(parameters),
        "owner": C(namespace), "previous": previous}
    new_method = Merge(G(V("root"), "/payload/data/methodology"), R(learnedVariableSearch=V("learned")))
    new_root = {"op": "patch", "value": V("root"), "changes": [{
        "path": "/payload/data/methodology", "expected": G(V("root"), "/payload/data/methodology"),
        "replacement": new_method}]}
    candidate = R(schema=C("asterion.native-learning-profile-delta/1"), namespace=C(namespace),
        derivative=C("K02"), profile_id=C(profile_id), portableClosure=C(True),
        baseline=I("/revision"), previous=V("root"), replacement=new_root,
        independentAcceptance=C(False), canonicalMutation=C(False))
    body = L([("page", page), ("root", root), ("learned", policy)],
        Require(Both(Q("eq", G(V("root"), "/id"), C(profile_id)),
            Q("eq", G(V("root"), "/type"), C("asterion:profile")),
            Q("eq", G(V("root"), "/authority"), C(namespace)),
            Q("eq", G(V("root"), "/payload/data/methodology/archiveSearch/mutations/parameters"), C(parameters))),
            R(sourceRevision=I("/revision"), derivative=C("K02"), canonicalWrite=C(False),
                acquisitionPerformed=C(False), independentAcceptance=C(False), observation=V("learned"),
                nativeCandidate=T(Q("eq", G(V("learned"), "/state"), C("candidate-search-allocation")),
                    candidate, C(None))),
            "learning-cannot-change-authored-Methodology-parameter-authority"))
    return Program(body)


def methodology_literal_bindings(invoke):
    """Retain the actual temporary-concept invocation in both production paths."""
    literal = invoke("methodology.literal", R(literal=G(V("binding"), "/identity"), context=I("/context"),
        seed=R(seed=I("/seed"), slot=G(V("binding"), "/slot"), candidate=V("candidateIndex"))))
    return Map(V("bindings"), T(Q("eq", G(V("binding"), "/native", C(None)), C(None)),
        L([("literalCall", literal), ("literal", G(V("literalCall"), "/result"))],
            Require(Both(Q("eq", G(V("literal"), "/canonicalAdmission"), C(False)),
                Q("ne", G(V("literal"), "/fragment", C(None)), C(None)),
                Q("ne", G(V("literalCall"), "/receipt", C(None)), C(None))),
                Merge(V("binding"), R(native=G(V("literal"), "/fragment"), temporary=C(True),
                    literalEvidence=G(V("literal"), "/evidence"), literalReceipt=G(V("literalCall"), "/receipt"))),
                "unresolved-or-unreceipted-literal-cannot-become-operative-knowledge")), V("binding")), "binding")


def compile_methodology_production(methodology, operation_ids, namespace=None, profile_id=None):
    """A complete native specialist task, including all-population repair.

    Construction and literal understanding execute their actual file-owned
    closures. All semantic state is supplied directly to the compatible media
    producer under its declared construction role. No knowledge is converted
    into a prompt, receiver adaptation or a transient substitute knowledge file.
    """
    from .knowledge_methodology_direct import direct_methodology, compile_direct_production
    if direct_methodology(methodology):
        return compile_direct_production(methodology, operation_ids)
    def invoke(operation, inputs):
        # A standalone construction starts its own population. Only the
        # retained Laboratory can extend a signed, related task family.
        if operation == "methodology.population" and methodology["selectionPolicy"].get("phaseOnePopulation") == 15:
            inputs = Merge(inputs, R(comparisonHistory=C([])))
        return {"op": "native.invoke", "request": R(operation=C(operation_ids[operation]), revision=C("self"), inputs=inputs,
            seed={"op": "digest", "domain": "Methodology-native-call-seed/v1", "bytes": True,
                "value": R(operation=C(operation_ids[operation]), seed=G(inputs, "/state/seed", G(inputs, "/seed", I("/seed"))))})}
    from .knowledge_methodology_archive import archive_functions
    functions = archive_functions(methodology, namespace, invoke, profile_id=profile_id)
    archive = lambda name, *args: Call("methodology.archive." + name, *args)
    from .knowledge_methodology_concepts import selection_inputs
    control_values = Obj(Map(methodology_control_entries(methodology), List(At(V("entry"), C(0)),
        G(invoke("methodology.controls", R(control=At(V("entry"), C(0)), score=At(V("entry"), C(1)))), "/result")), "entry"))
    bound = methodology_literal_bindings(invoke)
    functions["methodology.bind-literals"] = {"parameters": ["bindings", "candidateIndex"], "body": bound}
    native_context = Merge(I("/context"), R(instruction=I("/instruction"), selectedBindings=V("active"), controls=V("controls"),
        seed=V("constructionSeed"), frozenSlots=Map(V("bindings"), G(V("item"), "/slot")), previousNative=V("previous"), counterexamples=V("counterexamples"),
        variationScope=C(methodology["selectionPolicy"].get("variationScope", "owned-native-construction"))))
    broad = methodology["selectionPolicy"].get("phaseOnePopulation") == 15
    if broad:
        native_context = Merge(native_context, R(replayDirection=V("replayDirection")))
    construct = invoke("methodology.construct", R(state=native_context))
    active = Filter(V("bindings"), Q("ne", Z("and", V("mask"), Z("shl", C(1), V("index"))), C(0)), "binding")
    subset_context = Merge(I("/context"), R(bindings=V("active"), controls=V("controls"),
        intervention=R(required=Map(V("bindings"), G(V("item"), "/identity")), active=Map(V("active"), G(V("item"), "/identity")),
            mask=V("mask"), seed=V("constructionSeed"))))
    subset_validation = invoke("methodology.validate", R(native=V("native"), context=subset_context))
    full_validation = T(Q("eq", Len(V("active")), Len(V("bindings"))), V("subset"),
        invoke("methodology.validate", R(native=V("native"), context=Merge(subset_context, R(bindings=V("bindings"))))))
    observed_subset = L([("subset", subset_validation), ("full", full_validation)],
        R(mask=V("mask"), active=Map(V("active"), G(V("item"), "/identity")), seed=V("constructionSeed"),
            native=V("native"), receipt=G(V("call"), "/receipt"), construction=G(V("call"), "/result"),
            subsetValidation=G(V("subset"), "/result"), fullConjunctionValidation=G(V("full"), "/result"),
            verificationReceipts=List(G(V("subset"), "/receipt"), G(V("full"), "/receipt")),
            state=T(Q("eq", G(V("subset"), "/result/valid"), C(True)), C("constructed"), C("invalid-subset-construction"))))
    subset_row = L([("active", active), ("call", construct),
        ("native", G(V("call"), "/result/native", C(None)))],
        T(Q("eq", V("native"), C(None)), R(mask=V("mask"), active=Map(V("active"), G(V("item"), "/identity")),
            native=C(None), receipt=G(V("call"), "/receipt"), seed=V("constructionSeed"), construction=G(V("call"), "/result"), state=C("unresolved-construction")),
            observed_subset))
    extent = Z("shl", C(1), Len(V("bindings")))
    if broad:
        arguments = ["mask", "bindings", "controls", "constructionSeed", "previous", "counterexamples", "replayDirection"]
        functions["methodology.construct-intervention"] = {"parameters": arguments, "body": subset_row}
        examine = lambda mask, replay: Call("methodology.construct-intervention", mask,
            *(V(name) for name in arguments[1:-1]), replay)
        # Decide only on the complete, frozen design. Preserve numeric mask
        # order at the integration boundary despite evaluating full first.
        counterfactuals = L([("completeMask", Z("sub", extent, C(1))),
            ("completeRow", examine(V("completeMask"), C(None))),
            ("winner", G(V("completeRow"), "/construction/preparation/direction", C(None)))],
            Concat(Map(Range(C(0), V("completeMask")), examine(V("mask"), V("winner")), "mask"), List(V("completeRow"))))
    else:
        counterfactuals = Map(Range(C(0), extent), subset_row, "mask")
    preparation = {"preparation": G(V("full"), "/construction/preparation", C(None))} if broad else {}
    functions["methodology.candidate"] = {"parameters": ["bindings", "candidateIndex", "controls", "repairIndex", "previous", "counterexamples"], "body": L([
        ("constructionSeed", R(seed=I("/seed"), candidate=V("candidateIndex"), repair=V("repairIndex"))),
        ("counterfactuals", counterfactuals), ("full", At(V("counterfactuals"), Z("sub", Len(V("counterfactuals")), C(1)))),
        ("native", G(V("full"), "/native")), ("concepts", Map(V("bindings"), G(V("item"), "/identity")))],
        T(Q("ne", V("native"), C(None)), L([
            ("integration", invoke("methodology.integration", R(native=V("native"), counterfactuals=V("counterfactuals"), requiredConcepts=V("concepts"))))],
            R(index=V("candidateIndex"), native=V("native"), bindings=V("bindings"), controls=V("controls"), seed=V("constructionSeed"),
              validation=G(V("full"), "/subsetValidation"), integrationEvidence=G(V("integration"), "/result"), **preparation,
              receipts=Concat(G(V("full"), "/verificationReceipts"), List(G(V("integration"), "/receipt"), G(V("full"), "/receipt"))))),
            R(index=V("candidateIndex"), native=C(None), bindings=V("bindings"), controls=V("controls"), seed=V("constructionSeed"),
                validation=R(valid=C(False), state=C("native-construction-unavailable"), performed=C(False), source=V("full")), **preparation,
                integrationEvidence=R(valid=C(False), state=C("native-construction-unavailable"), performed=C(False), counterfactuals=V("counterfactuals")),
                receipts=List(G(V("full"), "/receipt")))))}
    initial = Map(G(V("selection"), "/candidates"), L([("bindings", Call("methodology.bind-literals", G(V("candidate"), "/bindings"), V("index")))],
        Call("methodology.candidate", V("bindings"), V("index"), V("controls"), C(0), C(None), C([]))), "candidate")
    population_call = lambda candidates: invoke("methodology.population", R(candidates=candidates, requested=I("/count")))
    # Allocate from actual underexplored feasible bins, cross compatible native
    # interiors, then run the same constructor and all subset interventions.
    # Mutation alone never establishes joint artistic integration.
    reproduction_seed = R(seed=I("/seed"), generation=Z("add", V("repair"), C(1)), candidate=G(V("candidate"), "/index"))
    offspring = L([
        ("allocation", archive("allocate", G(V("generation"), "/archive"), V("candidate"), reproduction_seed)),
        ("reproduction", archive("reproduce", G(V("allocation"), "/parent"), G(V("allocation"), "/donor"),
            G(V("allocation"), "/target"), reproduction_seed, I("/context"))),
        ("proposal", T(G(V("reproduction"), "/available"), G(V("reproduction"), "/native"), G(V("candidate"), "/native"))),
        ("child", Call("methodology.candidate", G(V("candidate"), "/bindings"), G(V("candidate"), "/index"), V("controls"),
            Z("add", V("repair"), C(1)), V("proposal"),
            R(population=V("population"), failures=V("failures"), archiveReproduction=V("reproduction"),
                observedVariableFrontier=G(V("candidate"), "/integrationEvidence/variableDiscovery", C(None))))),
        ("child", Merge(V("child"), R(reproduction=V("reproduction")))),
        ("archive", archive("observe", G(V("allocation"), "/archive"), V("child"), I("/context")))],
        R(archive=V("archive"), population=Concat(G(V("generation"), "/population"), List(V("child")))))
    generation = Fold(V("population"), R(archive=G(V("prior"), "/archive"), population=C([])), offspring, "candidate", "generation")
    selected_population = T(Q("eq", G(V("selectionSearch"), "/best"), C(None)), V("population"), G(V("selectionSearch"), "/best/population"))
    functions["methodology.choose-population"] = {"parameters": ["archive", "population", "incumbent"], "body": L([
        ("selectionSearch", archive("select-batch", archive("select-initial", V("archive"), V("population"), I("/context"), V("incumbent"))))],
        R(population=selected_population, search=V("selectionSearch")))}
    repair = L([("prior", V("acc")), ("population", G(V("prior"), "/population")),
        ("failures", G(V("prior"), "/validation/failures")), ("generation", generation),
        ("chosen", Call("methodology.choose-population", G(V("generation"), "/archive"), G(V("generation"), "/population"),
            G(V("prior"), "/selectionSearch/best", C(None)))),
        ("population", G(V("chosen"), "/population")), ("validationCall", population_call(V("population")))],
        R(population=V("population"), validation=G(V("validationCall"), "/result"), archive=G(V("generation"), "/archive"),
          generation=Z("add", V("repair"), C(2)), selectionSearch=G(V("chosen"), "/search"),
          journal=Concat(G(V("prior"), "/journal"), List(R(repair=Z("add", V("repair"), C(1)), failures=V("failures"),
            receipt=G(V("validationCall"), "/receipt"), archive=G(V("generation"), "/archive"), selectionSearch=G(V("chosen"), "/search"),
            nativeDigest={"op": "digest", "domain": "methodology-population/v1", "value": V("population")})))))
    producer = I("/producer")
    production_inputs = Merge(G(producer, "/inputs"), Obj(List(List(G(producer, "/constructionRole"),
        R(native=G(V("candidate"), "/native"), constraints=G(V("candidate"), "/validation"), integration=G(V("candidate"), "/integrationEvidence"),
          source=R(authority=C(methodology["authority"]), operation=C(operation_ids["methodology.construct"])),
          retainedBindings=G(V("candidate"), "/bindings"))))), R(seed=G(V("candidate"), "/seed"), revision=G(producer, "/revision"), instruction=I("/instruction")))
    outputs = Map(G(V("final"), "/population"), R(index=G(V("candidate"), "/index"),
        production={"op": "native.invoke", "request": Merge(native_request_scope(producer), R(inputs=production_inputs,
            seed={"op": "digest", "domain": "Methodology-native-realization-seed/v1", "bytes": True, "value": G(V("candidate"), "/seed")}))}), "candidate")
    return Program(Require(Both(Q("ge", I("/maximumRepairs"), C(0)), Q("gt", I("/count"), C(0))), L([
        ("selectionCall", invoke("methodology.select", selection_inputs(methodology))),
        ("selection", G(V("selectionCall"), "/result"))],
        T(Q("ne", G(V("selection"), "/state"), C("bound-selection")),
            R(state=C("clarification-required"), population=C([]), validation=V("selection"), outputs=C([]), journal=List(V("selectionCall")), receiverModified=C(False), empiricalAcceptance=C("pending")),
            L([("controls", control_values), ("population", initial),
                ("archive", archive("observe-population", archive("initial"), V("population"), I("/context"))),
                ("chosen", Call("methodology.choose-population", V("archive"), V("population"), C(None))),
                ("population", G(V("chosen"), "/population")), ("validationCall", population_call(V("population"))),
                ("initial", R(population=V("population"), validation=G(V("validationCall"), "/result"), archive=V("archive"),
                    generation=C(1), selectionSearch=G(V("chosen"), "/search"),
                    journal=List(V("selectionCall"), V("validationCall"), R(kind=C("native-archive-selection"), archive=V("archive"), search=G(V("chosen"), "/search"))))),
                ("final", G({"op": "iterate", "initial": V("initial"),
                    "condition": Either(Q("ne", G(V("acc"), "/validation/state"), C("native-predicates-satisfied")),
                        Q("lt", G(V("acc"), "/generation"), C(methodology["archiveSearch"]["bounds"]["minimumGenerations"]))), "body": repair,
                    "maximum": I("/maximumRepairs"), "stateName": "acc", "indexName": "repair"}, "/state")),
                ("ready", Both(Q("eq", G(V("final"), "/validation/state"), C("native-predicates-satisfied")),
                    Q("ge", G(V("final"), "/generation"), C(methodology["archiveSearch"]["bounds"]["minimumGenerations"]))))],
                R(state=T(V("ready"), C("constructed-native-population"), C("native-population-repair-bound")), population=G(V("final"), "/population"),
                  validation=G(V("final"), "/validation"), outputs=T(V("ready"), outputs, C([])), journal=G(V("final"), "/journal"),
                  receiverModified=C(False), empiricalAcceptance=C("pending-independent-finished-work-evaluation"))))), "native-specialist-population-budget"), functions)


def compile_dpo(methodology, namespace, *, profile_id=None):
    """Compile automatic typed graph matching and owned DPO productions.

    Roles, incidence, protected interface, structural right-hand constructions
    and higher-order witnesses are file-owned data. The receiver supplies only
    bounded generic matching, arithmetic and collection primitives.
    """
    rules = {name: rule for name, rule in keyed(methodology["rules"]).items() if "left" in rule and "right" in rule}
    if not rules:
        fail("unacquired_graph_productions", "Methodology has no actual typed native graph productions")
    functions = random_functions()
    dispatch = Require(C(False), C(None), "unknown-owned-native-production")
    for rule_id in reversed(sorted(rules)):
        rule = rules[rule_id]
        left, right = keyed(rule["left"]["nodes"]), keyed(rule["right"]["nodes"])
        left_edges, right_edges = keyed(rule["left"].get("relations", {})), keyed(rule["right"].get("relations", {}))
        removed = set(rule.get("removeNodes", ()))
        removed_edges = set(rule.get("removeRelations", ()))
        if not removed <= left.keys() or not removed_edges <= left_edges.keys() or removed & right.keys() or removed_edges & right_edges.keys():
            fail("invalid_graph_interface", "Owned production deletion/interface does not match its actual left and right graphs", rule=rule_id)
        if rule.get("scale") not in ("macro", "meso", "micro"):
            fail("invalid_graph_scale", "Native production has no actual construction scale", rule=rule_id)
        for name in sorted(left.keys() & right.keys()):
            for field in ("type", "role", "units", "frame"):
                if field in left[name] and field in right[name] and left[name][field] != right[name][field]:
                    fail("incompatible_graph_interface", "A preserved typed interface cannot silently change role/unit/frame", rule=rule_id, node=name, field=field)
        maps = C([{"nodes": {}, "relations": {}, "values": {}}])
        for table, patterns in (("nodes", left), ("relations", left_edges)):
            for variable, expected in sorted(patterns.items()):
                pattern = {"$subset": True, **{key: value for key, value in expected.items() if key not in ("id", "ports", "variables")}}
                matches = {"op": "match", "value": At(V("entry"), C(1)), "pattern": pattern}
                captured_agree = Q("eq", Len(Filter(Entries(G(V("matched"), "/bindings")),
                    Either({"op": "not", "value": Q("in", At(V("pair"), C(0)), {"op": "keys", "value": G(V("mapping"), "/values")})},
                           Q("eq", At(G(V("mapping"), "/values"), At(V("pair"), C(0))), At(V("pair"), C(1)))), "pair")),
                    Len(Entries(G(V("matched"), "/bindings"))))
                available = {"op": "not", "value": Q("in", At(V("entry"), C(0)),
                    Map(Entries(G(V("mapping"), "/" + table)), At(V("pair"), C(1)), "pair"))}
                conditions = [G(V("matched"), "/matched"), available, captured_agree]
                if table == "relations":
                    ports = expected.get("ports", {})
                    if not ports or any(target not in left for target in ports.values()):
                        fail("unbound_graph_pattern", "Production relation references an absent left role", rule=rule_id)
                    conditions.append(Q("eq", Len({"op": "keys", "value": G(At(V("entry"), C(1)), "/ports")}), C(len(ports))))
                    for role, target in ports.items():
                        actual = At(G(At(V("entry"), C(1)), "/ports"), C(role))
                        conditions.append(Q("eq", G(actual, "/object", actual), At(G(V("mapping"), "/nodes"), C(target))))
                extend = L([("matched", matches)], T(Both(*conditions),
                    Merge(V("mapping"), R(**{
                        table: Merge(G(V("mapping"), "/" + table), R(**{variable: At(V("entry"), C(0))})),
                        "values": Merge(G(V("mapping"), "/values"), G(V("matched"), "/bindings"))})), C(None)))
                maps = Fold(maps, C([]), Concat(V("collected"),
                    Filter(Map(Entries(G(I("/state"), "/" + table)), extend, "entry"), Q("ne", V("item"), C(None)))),
                    name="mapping", accumulator="collected")
        remove_nodes = Map(C(sorted(removed)), At(G(V("mapping"), "/nodes"), V("item")))
        remove_relations = Map(C(sorted(removed_edges)), At(G(V("mapping"), "/relations"), V("item")))
        surviving = Filter(Entries(G(I("/state"), "/relations")), {"op": "not", "value": Q("in", At(V("edge"), C(0)), remove_relations)}, "edge")
        dangling_free = Q("eq", Len(Filter(surviving,
            Q("eq", Len(Filter(Entries(G(At(V("edge"), C(1)), "/ports")),
                Q("in", G(At(V("port"), C(1)), "/object", At(V("port"), C(1))), remove_nodes), "port")), C(0)), "edge")), Len(surviving))
        valid_maps = Filter(maps, dangling_free, "mapping")
        source_hash = {"op": "digest", "domain": "methodology-native-graph/v1", "value": I("/state")}
        def fresh(variable, kind):
            return {"op": "identity", "namespace": C(namespace), "seed": R(seed=I("/seed"), graph=source_hash, rule=C(rule_id), role=C(variable)),
                    "stream": "methodology-" + kind + "/" + rule_id + "/" + variable}
        def instantiate(value):
            if isinstance(value, dict):
                if set(value) <= {"$var", "$type"} and "$var" in value:
                    return At(G(V("mapping"), "/values"), C(value["$var"]))
                if set(value) == {"$expr"}:
                    return deepcopy(value["$expr"])
                return R(**{key: instantiate(child) for key, child in value.items()})
            if isinstance(value, list):
                return List(*(instantiate(child) for child in value))
            return C(value)
        node_ids = {name: At(G(V("mapping"), "/nodes"), C(name)) if name in left else fresh(name, "node") for name in right}
        new_nodes = {}
        for name, node in right.items():
            base = At(G(I("/state"), "/nodes"), node_ids[name]) if name in left else C({})
            new_nodes[name] = Merge(base, instantiate(node), R(id=node_ids[name]))
        generated_nodes = Obj(List(*(List(node_ids[name], new_nodes[name]) for name in sorted(right))))
        generated_edges = []
        for name, edge in sorted(right_edges.items()):
            ports = edge.get("ports", {})
            if not ports or any(target not in right and target not in left.keys() - removed for target in ports.values()):
                fail("unbound_graph_construction", "Owned right relation refers to no preserved or new role", rule=rule_id, relation=name)
            identity = At(G(V("mapping"), "/relations"), C(name)) if name in left_edges else fresh(name, "relation")
            bound_ports = R(**{role: node_ids[target] if target in node_ids else At(G(V("mapping"), "/nodes"), C(target)) for role, target in ports.items()})
            base = At(G(I("/state"), "/relations"), identity) if name in left_edges else C({})
            generated_edges.append(List(identity, Merge(base, instantiate(edge), R(id=identity, ports=bound_ports))))
        retained_nodes = Obj(Filter(Entries(G(I("/state"), "/nodes")), {"op": "not", "value": Q("in", At(V("item"), C(0)), remove_nodes)}))
        retained_edges = Obj(surviving)
        required = I("/requiredConcepts")
        concept_check = Q("eq", Len(Filter(required, Q("in", V("item"), C(rule.get("jointConcepts", []))))), Len(required))
        if "practiceWitness" in rule:
            # A mutation learned from more concepts cannot silently reactivate
            # a removed factor in a counterfactual or introduce a new leaf.
            concept_check = Both(concept_check, Q("eq", Len(required), C(len(rule["jointConcepts"]))),
                Q("eq", Len({"op": "unique", "value": required}), Len(required)))
        fresh_checks = [
            *[{"op": "not", "value": Q("in", node_ids[name], {"op": "keys", "value": G(I("/state"), "/nodes")})} for name in sorted(right.keys() - left.keys())],
            *[{"op": "not", "value": Q("in", fresh(name, "relation"), {"op": "keys", "value": G(I("/state"), "/relations")})} for name in sorted(right_edges.keys() - left_edges.keys())],
        ]
        body = Require(Both(concept_check, Either(Q("le", Len(required), C(1)), C(bool(rule.get("nonfactorizationEvidence"))))),
            L([("matches", valid_maps)], Require(Q("gt", Len(V("matches")), C(0)),
                L([("mapping", Call("draw", V("matches"), R(seed=I("/seed"), rule=C(rule_id)), C(0)))], Require(Both(*fresh_checks),
                    R(native=Merge(I("/state"), R(nodes=Merge(retained_nodes, generated_nodes), relations=Merge(retained_edges, Obj(List(*generated_edges))))),
                      rule=C(rule_id), bindings=V("mapping"), receiverModified=C(False),
                      witness=R(type=C("typed-native-graph-production"), scale=C(rule["scale"]), requiredConcepts=required,
                        jointConcepts=C(rule.get("jointConcepts", [])), nonfactorizationEvidence=C(rule.get("nonfactorizationEvidence")),
                        removedNodes=remove_nodes, removedRelations=remove_relations,
                        **({"practice": C(rule["practiceWitness"])} if "practiceWitness" in rule else {})),
                      acceptance=C("requires-native-invariants-and-independent-artistic-evaluation")), "new-native-identity-cannot-overwrite-existing-role")), "no-legal-typed-graph-match")),
            "native-production-must-exercise-actual-selected-concepts")
        dispatch = T(Q("eq", I("/rule"), C(rule_id)), body, dispatch)
    if profile_id is not None and any("practiceWitness" in rule for rule in rules.values()):
        dispatch = Require(Q("eq", G(owned_profile_domain(profile_id, "methodology"), "/rules"),
                                C(methodology["rules"])), dispatch, "current-owned-induced-production")
    return Program(dispatch, functions)


def compile_motion(motion, profile_id=None):
    """Compile file-owned periodic field evaluation, including exact derivative."""
    from .knowledge_motion_temporal import CYCLIC, validate_temporal_driver,temporal_functions
    owned=keyed(motion["drivers"])
    if any(driver.get("basis") not in CYCLIC for driver in owned.values()):
        owned={identity:validate_temporal_driver(driver) for identity,driver in owned.items()}
        functions=temporal_functions()
        source=G(owned_profile_domain(profile_id,"motion"),"/drivers") if profile_id is not None else C(owned)
        values=Map(Entries(source),L([("driver",At(V("entry"),C(1)))],
            Merge(V("driver"),R(id=At(V("entry"),C(0))),Call("temporal.sample",V("driver"),I("/time")))),"entry")
        return Program(R(time=I("/time"),drivers=values,scope=C("task-state"),receiverModified=C(False)),functions)
    rows = []
    for identity, driver in owned.items():
        numerator, denominator = driver["period"]
        if type(numerator) is not int or type(denominator) is not int or min(numerator, denominator) <= 0:
            fail("invalid_period", "Motion period must be an exact positive rational")
        duration = numerator / denominator
        phase_value = A("add", A("div", I("/time"), C(duration)), C(finite(driver.get("phase", 0))))
        phase = A("sub", phase_value, A("floor", phase_value))
        if driver["basis"] == "harmonic":
            dimensions = len(driver["offset"])
            values, velocities = [], []
            for dimension in range(dimensions):
                position, velocity = C(finite(driver["offset"][dimension])), C(0)
                for term in driver["harmonics"]:
                    order = term["order"]
                    if type(order) is not int or order <= 0:
                        fail("invalid_harmonic", "Motion harmonic order must be a positive integer")
                    omega = math.tau * order / duration
                    theta = A("mul", C(math.tau * order), V("phase"))
                    sine, cosine = finite(term["sin"][dimension]), finite(term["cos"][dimension])
                    position = A("add", position, A("mul", C(sine), A("sin", theta)), A("mul", C(cosine), A("cos", theta)))
                    velocity = A("add", velocity, A("mul", C(omega), A("sub", A("mul", C(sine), A("cos", theta)), A("mul", C(cosine), A("sin", theta)))))
                values.append(position)
                velocities.append(velocity)
            field = L([("phase", phase)], R(value=List(*values), derivative=List(*velocities)))
        elif driver["basis"] == "periodic-cubic":
            controls = driver["controls"]
            if len(controls) < 4 or any(len(row) != len(controls[0]) for row in controls):
                fail("invalid_spline", "A cyclic cubic field requires four or more consistent native controls")
            n, dimensions = len(controls), len(controls[0])
            for point in controls:
                for value in point:
                    finite(value)
            # Array indexing expects exact integers. The segment is selected by
            # an owned finite comparison, avoiding lossy float-to-index coercion.
            field = Require(C(False), C(None), "periodic-phase-outside-domain")
            for segment in reversed(range(n)):
                points = [controls[(segment + delta) % n] for delta in (-1, 0, 1, 2)]
                values, velocities = [], []
                for d in range(dimensions):
                    a, b, c, e = (point[d] for point in points)
                    coefficients = (2 * b, -a + c, 2 * a - 5 * b + 4 * c - e, -a + 3 * b - 3 * c + e)
                    values.append(A("mul", C(.5), A("add", C(coefficients[0]), A("mul", C(coefficients[1]), V("t")),
                        A("mul", C(coefficients[2]), V("t"), V("t")), A("mul", C(coefficients[3]), V("t"), V("t"), V("t")))))
                    velocities.append(A("mul", C(.5 * n / duration), A("add", C(coefficients[1]),
                        A("mul", C(2 * coefficients[2]), V("t")), A("mul", C(3 * coefficients[3]), V("t"), V("t")))))
                value = L([("t", A("sub", A("mul", V("phase"), C(n)), C(segment)))], R(value=List(*values), derivative=List(*velocities)))
                field = T(Q("lt", V("phase"), C((segment + 1) / n)), value, field)
            field = L([("phase", phase)], field)
        else:
            fail("unknown_motion_basis", "Motion field basis requires its actual owned portable evaluator", basis=driver["basis"])
        rows.append(Merge(C({key: driver[key] for key in ("target", "effect", "frame", "units")}), C({"id": identity}), field))
    # Live native fields are read from the pinned revision when the file is
    # constructed. A canonical edit cannot leave an older copied phase or
    # amplitude hidden inside an otherwise current executable closure.
    if profile_id is not None:
        functions = motion_program_functions()
        drivers = Map(Entries(G(V("motion"), "/drivers")), L([
            ("driver", At(V("entry"), C(1)))], Merge(V("driver"), R(id=At(V("entry"), C(0))),
                Call("motion.field", V("driver"), I("/time")))), "entry")
        return Program(L([("motion", owned_profile_domain(profile_id, "motion"))],
            R(time=I("/time"), drivers=drivers, scope=C("task-state"), receiverModified=C(False))), functions)
    return Program(R(time=I("/time"), drivers=List(*rows), scope=C("task-state"), receiverModified=C(False)))


def motion_rational_phase_function():
    """The source evaluator and receiving observation use the same phase law."""
    period = V("sourcePeriod")
    rational_period = R(numerator=At(period, C(0)), denominator=At(period, C(1)))
    return {"parameters": ["sourcePeriod", "sourceTime", "ownPhase"], "body": L([
        ("durationPhase", {"op": "rational", "value": V("sourceTime"), "phasePeriod": rational_period, "float": True}),
        ("cycle", A("add", V("durationPhase"), A("sub", V("ownPhase"), A("floor", V("ownPhase"))))),
    ], A("sub", V("cycle"), A("floor", V("cycle"))))}


def motion_program_functions():
    """Owned time-field and periodic boundary algebra for native 2D and 3D.

    The VM executes only generic arithmetic, iteration and a bounded linear
    solve. Driver meaning, temporal basis, response equation, contact handling
    and residual witnesses remain code and data in the owning Motion file.
    """
    functions = {}
    functions["motion.gcd"] = {"parameters": ["a", "b"], "body": T(Q("eq", V("b"), C(0)), V("a"),
        Call("motion.gcd", V("b"), Z("rem", V("a"), V("b"))))}
    reduced = L([("g", Call("motion.gcd", At(V("period"), C(0)), At(V("period"), C(1))))],
        List(Z("div", At(V("period"), C(0)), V("g")), Z("div", At(V("period"), C(1)), V("g"))))
    functions["motion.period"] = {"parameters": ["period"], "body": Require(Both(Q("eq", Len(V("period")), C(2)),
        Q("gt", At(V("period"), C(0)), C(0)), Q("gt", At(V("period"), C(1)), C(0))), reduced, "positive-exact-motion-period")}
    functions["motion.common"] = {"parameters": ["left", "right"], "body": L([
        ("a", Call("motion.period", V("left"))), ("b", Call("motion.period", V("right")))],
        List(Z("mul", Z("div", At(V("a"), C(0)), Call("motion.gcd", At(V("a"), C(0)), At(V("b"), C(0)))), At(V("b"), C(0))),
             Call("motion.gcd", At(V("a"), C(1)), At(V("b"), C(1)))))}
    theta = A("mul", C(math.tau), G(V("term"), "/order"), V("phase"))
    sine, cosine = At(G(V("term"), "/sin"), V("dimension")), At(G(V("term"), "/cos"), V("dimension"))
    harmonic_value = Fold(G(V("driver"), "/harmonics"), At(G(V("driver"), "/offset"), V("dimension")),
        A("add", V("acc"), A("mul", sine, A("sin", theta)), A("mul", cosine, A("cos", theta))), "term")
    harmonic_velocity = Fold(G(V("driver"), "/harmonics"), C(0.0), A("add", V("acc"),
        A("mul", A("div", A("mul", C(math.tau), G(V("term"), "/order")), V("duration")),
            A("sub", A("mul", sine, A("cos", theta)), A("mul", cosine, A("sin", theta))))), "term")
    valid_terms = Q("eq", Len(Filter(G(V("driver"), "/harmonics"), Both(
        Q("gt", G(V("term"), "/order"), C(0)), Q("eq", Z("rem", G(V("term"), "/order"), C(1)), C(0)),
        Q("eq", Len(G(V("term"), "/sin")), V("dimensions")), Q("eq", Len(G(V("term"), "/cos")), V("dimensions"))), "term")), Len(G(V("driver"), "/harmonics")))
    harmonic = L([("dimensions", Len(G(V("driver"), "/offset")))], Require(Both(Q("gt", V("dimensions"), C(0)), valid_terms),
        R(value=Map(Range(C(0), V("dimensions")), harmonic_value, "dimension"),
          derivative=Map(Range(C(0), V("dimensions")), harmonic_velocity, "dimension")), "native-harmonic-shape"))
    def control(delta):
        return At(At(V("controls"), Z("rem", Z("add", V("segment"), C(delta)), Len(V("controls")))), V("dimension"))
    coefficients = [("a", control(-1)), ("b", control(0)), ("c", control(1)), ("d", control(2)),
        ("c0", A("mul", C(2), V("b"))), ("c1", A("sub", V("c"), V("a"))),
        ("c2", A("add", A("mul", C(2), V("a")), A("mul", C(-5), V("b")), A("mul", C(4), V("c")), A("neg", V("d")))),
        ("c3", A("add", A("neg", V("a")), A("mul", C(3), V("b")), A("mul", C(-3), V("c")), V("d")))]
    cubic_value = L(coefficients, A("mul", C(0.5), A("add", V("c0"), A("mul", V("c1"), V("t")),
        A("mul", V("c2"), V("t"), V("t")), A("mul", V("c3"), V("t"), V("t"), V("t")))))
    cubic_velocity = L(coefficients, A("mul", A("div", A("mul", C(0.5), Len(V("controls"))), V("duration")),
        A("add", V("c1"), A("mul", C(2), V("c2"), V("t")), A("mul", C(3), V("c3"), V("t"), V("t")))))
    cubic = L([("controls", G(V("driver"), "/controls"))], Require(Q("ge", Len(V("controls")), C(4)), L([
        ("dimensions", Len(At(V("controls"), C(0)))),
        ("segment", Fold(Range(C(0), Len(V("controls"))), C(0), T(Q("ge", V("phase"), A("div", V("item"), Len(V("controls")))), V("item"), V("acc")))),
        ("t", A("sub", A("mul", V("phase"), Len(V("controls"))), V("segment")))],
        Require(Both(Q("gt", V("dimensions"), C(0)), Q("eq", Len(Filter(V("controls"), Q("eq", Len(V("item")), V("dimensions")))), Len(V("controls")))),
            R(value=Map(Range(C(0), V("dimensions")), cubic_value, "dimension"),
              derivative=Map(Range(C(0), V("dimensions")), cubic_velocity, "dimension")), "native-periodic-control-shape")), "native-periodic-control-count"))
    functions["motion.field-by-phase"] = {"parameters":["driver","duration","phase"],
        "body":T(Q("eq", G(V("driver"), "/basis"), C("harmonic")), harmonic,
              T(Q("eq", G(V("driver"), "/basis"), C("periodic-cubic")), cubic,
                Require(C(False), C(None), "unsupported-owned-motion-basis")))}
    functions["motion.field"] = {"parameters": ["driver", "time"], "body": L([
        ("period", Call("motion.period", G(V("driver"), "/period"))),
        ("duration", A("div", At(V("period"), C(0)), At(V("period"), C(1)))),
        ("cycle", A("add", A("div", V("time"), V("duration")), G(V("driver"), "/phase", C(0.0)))),
        ("phase", A("sub", V("cycle"), A("floor", V("cycle"))))],
        Call("motion.field-by-phase",V("driver"),V("duration"),V("phase")))}
    phase_period=R(numerator=At(V("period"),C(0)),denominator=At(V("period"),C(1)))
    functions["motion.phase-rational"] = motion_rational_phase_function()
    functions["motion.field-rational"] = {"parameters":["driver","time"],"body":L([
        ("period", Call("motion.period", G(V("driver"), "/period"))),
        ("duration", {"op":"rational","value":phase_period,"float":True}),
        ("phase", Call("motion.phase-rational", V("period"), V("time"), G(V("driver"),"/phase",C(0.0))))],
        Call("motion.field-by-phase",V("driver"),V("duration"),V("phase")))}
    functions["motion.channel"] = {"parameters": ["driver", "channel"], "body": Fold(
        Range(C(0), Len(G(V("driver"), "/channels"))), C(-1), T(Q("eq", At(G(V("driver"), "/channels"), V("item")), V("channel")), V("item"), V("acc")))}
    functions["motion.dft"] = {"parameters": ["values", "frequency"], "body": R(
        real=Fold(Range(C(0), Len(V("values"))), C(0.0), A("add", V("acc"), A("mul", At(V("values"), V("sample")),
            A("div", A("cos", A("div", A("mul", C(math.tau), V("frequency"), V("sample")), Len(V("values")))), Len(V("values"))))), "sample"),
        imag=Fold(Range(C(0), Len(V("values"))), C(0.0), A("sub", V("acc"), A("mul", At(V("values"), V("sample")),
            A("div", A("sin", A("div", A("mul", C(math.tau), V("frequency"), V("sample")), Len(V("values")))), Len(V("values"))))), "sample"))}
    # Every physical channel declares the state and load units separately. Force
    # and displacement are never silently grouped because their units happen to
    # match, nor are unlike frames made compatible by a shared target label.
    bound_drivers = Map(V("drivers"), L([("channels", G(V("driver"), "/channels", Range(C(0), V("n"))))],
        Require(Both(Q("eq", G(V("driver"), "/frame"), G(V("system"), "/frame")),
            Q("eq", G(V("driver"), "/units"), T(Q("eq", G(V("driver"), "/effect"), C("force")), G(V("system"), "/forceUnits"), G(V("system"), "/stateUnits"))),
            Q("eq", Len({"op": "unique", "value": V("channels")}), Len(V("channels"))),
            Q("eq", Len(Filter(V("channels"), Both(Q("ge", V("item"), C(0)), Q("lt", V("item"), V("n")), Q("eq", Z("rem", V("item"), C(1)), C(0))))), Len(V("channels")))),
            Merge(V("driver"), R(channels=V("channels"))), "motion-response-frame-unit-channel-compatibility")), "driver")
    sample_fields = Map(Range(C(0), V("frames")), Map(V("bound"), L([
        ("field", Call("motion.field", V("driver"), A("div", A("mul", V("sample"), V("duration")), V("frames"))))],
        Require(Q("eq", Len(G(V("field"), "/value")), Len(G(V("driver"), "/channels"))), Merge(V("driver"), V("field")), "motion-response-dimensionality")), "driver"), "sample")
    channel_drivers = Filter(V("bound"), Q("in", V("dimension"), G(V("driver"), "/channels")), "driver")
    contacts = Filter(channel_drivers, Q("eq", G(V("driver"), "/effect"), C("hard-contact")), "driver")
    fixed = Map(Range(C(0), V("n")), Q("gt", Len(contacts), C(0)), "dimension")
    def effective_matrix(name, property_name):
        return Map(Range(C(0), V("n")), Map(Range(C(0), V("n")), A("add", At(At(G(V("system"), "/" + name), V("row")), V("column")),
            T(Q("eq", V("row"), V("column")), Fold(V("bound"), C(0.0), T(Both(Q("eq", G(V("driver"), "/effect"), C("soft-trajectory")),
                Q("in", V("row"), G(V("driver"), "/channels"))), Require(Q("ge", G(V("driver"), "/" + property_name), C(0.0)),
                    A("add", V("acc"), G(V("driver"), "/" + property_name)), "passive-native-response"), V("acc")), "driver"), C(0.0))), "column"), "row")
    force_component = Fold(V("sampleFields"), C(0.0), L([("channel", Call("motion.channel", V("driver"), V("dimension")))],
        T(Q("lt", V("channel"), C(0)), V("acc"),
            T(Q("eq", G(V("driver"), "/effect"), C("force")), A("add", V("acc"), At(G(V("driver"), "/value"), V("channel"))),
                T(Q("eq", G(V("driver"), "/effect"), C("soft-trajectory")), A("add", V("acc"),
                    A("mul", G(V("driver"), "/stiffness"), A("sub", At(G(V("driver"), "/value"), V("channel")), At(V("rest"), V("dimension")))),
                    A("mul", G(V("driver"), "/damping"), At(G(V("driver"), "/derivative"), V("channel")))), V("acc"))))), "driver")
    forcing = Map(V("fields"), Map(Range(C(0), V("n")), force_component, "dimension"), "sampleFields")
    contact_values = Filter(V("sampleFields"), Both(Q("eq", G(V("driver"), "/effect"), C("hard-contact")),
        Q("in", V("dimension"), G(V("driver"), "/channels"))), "driver")
    prescribed = Map(V("fields"), Map(Range(C(0), V("n")), L([("contacts", contact_values)], T(Q("eq", Len(V("contacts")), C(0)), C(0.0), L([
        ("values", Map(V("contacts"), At(G(V("driver"), "/value"), Call("motion.channel", V("driver"), V("dimension"))), "driver"))],
        Require(Q("eq", Len(Filter(V("values"), Q("le", A("abs", A("sub", V("item"), At(V("values"), C(0)))), V("tolerance")))), Len(V("values"))),
            A("sub", At(V("values"), C(0)), At(V("rest"), V("dimension"))), "contradictory-periodic-native-contact")))), "dimension"), "sampleFields")
    z_real = A("sub", At(At(V("stiffness"), V("d")), V("e")), A("mul", V("omega"), V("omega"), At(At(G(V("system"), "/mass"), V("d")), V("e"))))
    z_imag = A("mul", V("omega"), At(At(V("damping"), V("d")), V("e")))
    matrix = Map(Range(C(0), Z("mul", C(2), V("n"))), L([("d", Z("rem", V("row"), V("n")))],
        Map(Range(C(0), Z("mul", C(2), V("n"))), L([("e", Z("rem", V("column"), V("n")))],
            T(At(V("fixed"), V("d")), T(Q("eq", V("row"), V("column")), C(1.0), C(0.0)),
                T(Q("eq", Q("lt", V("row"), V("n")), Q("lt", V("column"), V("n"))), z_real,
                    T(Q("lt", V("row"), V("n")), A("neg", z_imag), z_imag)))), "column")), "row")
    right = Map(Range(C(0), Z("mul", C(2), V("n"))), L([("d", Z("rem", V("row"), V("n"))),
        ("source", T(At(V("fixed"), V("d")), At(V("prescribedSpectrum"), V("d")), At(V("forceSpectrum"), V("d"))))],
        T(Q("lt", V("row"), V("n")), G(V("source"), "/real"), G(V("source"), "/imag"))), "row")
    residual_real = Fold(Range(C(0), V("n")), A("neg", G(At(V("forceSpectrum"), V("d")), "/real")),
        A("add", V("acc"), A("mul", z_real, G(At(V("positions"), V("e")), "/real")), A("neg", A("mul", z_imag, G(At(V("positions"), V("e")), "/imag")))), "e")
    residual_imag = Fold(Range(C(0), V("n")), A("neg", G(At(V("forceSpectrum"), V("d")), "/imag")),
        A("add", V("acc"), A("mul", z_real, G(At(V("positions"), V("e")), "/imag")), A("mul", z_imag, G(At(V("positions"), V("e")), "/real"))), "e")
    spectrum = Map(Range(C(0), V("frames")), L([
        ("signed", T(Q("le", V("frequency"), Z("div", V("frames"), C(2))), V("frequency"), Z("sub", V("frequency"), V("frames")))),
        ("omega", A("div", A("mul", C(math.tau), V("signed")), V("duration"))),
        ("forceSpectrum", Map(Range(C(0), V("n")), Call("motion.dft", Map(V("forcing"), At(V("item"), V("dimension"))), V("frequency")), "dimension")),
        ("prescribedSpectrum", Map(Range(C(0), V("n")), Call("motion.dft", Map(V("prescribed"), At(V("item"), V("dimension"))), V("frequency")), "dimension")),
        ("solution", {"op": "linear.solve", "matrix": matrix, "right": right}),
        ("positions", Map(Range(C(0), V("n")), R(real=At(V("solution"), V("dimension")), imag=At(V("solution"), Z("add", V("dimension"), V("n")))), "dimension")),
        ("residual", Map(Range(C(0), V("n")), R(real=residual_real, imag=residual_imag), "d"))],
        R(omega=V("omega"), frequency=V("frequency"), positions=V("positions"), residual=V("residual"))), "frequency")
    def reconstruct(quantity):
        theta = A("div", A("mul", C(math.tau), G(V("frequency"), "/frequency"), V("sample")), V("frames"))
        component = At(G(V("frequency"), "/residual" if quantity == "contactReaction" else "/positions"), V("dimension"))
        real, imag = G(component, "/real"), G(component, "/imag")
        displacement = A("sub", A("mul", real, A("cos", theta)), A("mul", imag, A("sin", theta)))
        if quantity == "derivative":
            value = A("neg", A("mul", G(V("frequency"), "/omega"), A("add", A("mul", real, A("sin", theta)), A("mul", imag, A("cos", theta)))))
        elif quantity == "acceleration":
            value = A("neg", A("mul", G(V("frequency"), "/omega"), G(V("frequency"), "/omega"), displacement))
        else:
            value = displacement
        initial = At(V("rest"), V("dimension")) if quantity == "value" else C(0.0)
        result = Fold(V("spectrum"), initial, A("add", V("acc"), value), "frequency")
        return T(At(V("fixed"), V("dimension")), result, C(0.0)) if quantity == "contactReaction" else result
    trajectory = Map(Range(C(0), V("frames")), R(**{name: Map(Range(C(0), V("n")), reconstruct(name), "dimension")
        for name in ("value", "derivative", "acceleration", "contactReaction")}), "sample")
    residual = Fold(V("spectrum"), C(0.0), Fold(Range(C(0), V("n")), V("maximum"),
        T(At(V("fixed"), V("dimension")), V("acc"), L([("r", At(G(V("frequency"), "/residual"), V("dimension")))],
            A("max", V("acc"), A("sqrt", A("add", A("mul", G(V("r"), "/real"), G(V("r"), "/real")), A("mul", G(V("r"), "/imag"), G(V("r"), "/imag"))))))), "dimension"), "frequency", "maximum")
    imaginary = Fold(Filter(V("spectrum"), Either(Q("eq", G(V("item"), "/frequency"), C(0)),
        Both(Q("eq", Z("rem", V("frames"), C(2)), C(0)), Q("eq", G(V("item"), "/frequency"), Z("div", V("frames"), C(2)))))), C(0.0),
        Fold(G(V("frequency"), "/positions"), V("maximum"), A("max", V("acc"), A("abs", G(V("item"), "/imag")))), "frequency", "maximum")
    shape_valid = Both(*[Q("eq", Len(G(V("system"), "/" + name)), V("n")) for name in ("mass", "damping", "stiffness")],
        *[Q("eq", Len(Filter(G(V("system"), "/" + name), Q("eq", Len(V("item")), V("n")))), V("n")) for name in ("mass", "damping", "stiffness")])
    functions["motion.periodic-response"] = {"parameters": ["system", "drivers", "frames", "duration"], "body": L([
        ("rest", G(V("system"), "/rest")), ("n", Len(V("rest"))), ("tolerance", G(V("system"), "/residualTolerance"))],
        Require(Both(Q("gt", V("n"), C(0)), Q("ge", V("frames"), C(3)), Q("gt", V("tolerance"), C(0.0)), shape_valid), L([
            ("bound", bound_drivers), ("fixed", fixed), ("fields", sample_fields), ("forcing", forcing), ("prescribed", prescribed),
            ("stiffness", effective_matrix("stiffness", "stiffness")), ("damping", effective_matrix("damping", "damping")),
            ("spectrum", spectrum), ("residual", residual), ("imaginary", imaginary)],
            R(trajectory=trajectory, basis=C("periodic-discrete-fourier"), samples=V("frames"), period=V("duration"),
              equation=C("M q'' + C q' + K(q-rest) = force + contact-reaction"), dynamicResidual=V("residual"), unpairedImaginaryResidual=V("imaginary"),
              tolerance=V("tolerance"), state=T(Both(Q("le", V("residual"), V("tolerance")), Q("le", V("imaginary"), V("tolerance"))), C("periodic-boundary-solved"), C("residual-outside-tolerance")),
              systemAuthority=G(V("system"), "/authority"), frame=G(V("system"), "/frame"), stateUnits=G(V("system"), "/stateUnits"), forceUnits=G(V("system"), "/forceUnits"),
              continuousAppearanceVerification=C("required"))), "native-periodic-response-shape-and-tolerance"))}
    return functions


def compile_motion_compose(motion, profile_id, mechanical_operation=None):
    """Bind actual clipped Motion revisions and solve overlapping response fields."""
    from .knowledge_motion import period_functions, nonlinear_functions
    functions = motion_program_functions()
    from .knowledge_motion_harmonic_response import harmonic_response_functions
    functions.update(harmonic_response_functions())
    period_functions(functions)
    if mechanical_operation is not None:
        nonlinear_functions(functions, mechanical_operation)
    source = V("source")
    queried = {"op": "native.query", "request": Merge(native_request_scope(source, required=("namespace", "revision")),
        R(operation=C("get"), kind=C("objects"), id=G(source, "/object"), limit=C(1)))}
    peer = L([("page", queried)], Require(Both(Q("eq", Len(G(V("page"), "/records")), C(1)),
        Q("eq", G(V("page"), "/namespace"), G(source, "/namespace")), Q("eq", G(V("page"), "/revision"), G(source, "/revision"))),
        L([("record", At(G(V("page"), "/records"), C(0)))], Require(Q("eq", G(V("record"), "/type"), C("asterion:profile")),
            R(source=source, motion=G(V("record"), "/payload/data/motion")), "clipped-source-must-own-native-motion")), "motion-source-pin-not-readable"))
    all_drivers = Fold(V("motions"), C([]), Concat(V("acc"), Map(Entries(G(V("owned"), "/motion/drivers")),
        Merge(At(V("entry"), C(1)), R(id=At(V("entry"), C(0)), source=G(V("owned"), "/source"))), "entry")), "owned")
    physical = Filter(V("drivers"), Q("in", G(V("item"), "/effect"), C(["force", "soft-trajectory", "hard-contact"])))
    targets = {"op": "unique", "value": Map(V("physical"), G(V("item"), "/target"))}
    offered=At(I("/systems"),V("target"))
    response = T(Q("eq", G(offered, "/nativeDynamics", C(None)), C(None)),
        T(Q("eq",G(offered,"/periodicBasis",C(None)),C("exact-native-harmonic")),
            Call("harmonic.response",offered,V("members"),V("frames"),V("period")),
            Call("motion.periodic-response",offered,V("members"),V("frames"),V("duration"))),
        Call("motion.nonlinear-response", At(I("/systems"), V("target")), V("members"), V("frames"), V("period"))
        if mechanical_operation is not None else Require(C(False), C(None), "nonlinear-response-needs-the-file-owned-mechanical-policy-and-closure"))
    coupled = Map(V("targets"), L([("members", Filter(V("physical"), Q("eq", G(V("item"), "/target"), V("target"))))],
        R(target=V("target"), sources={"op": "unique", "value": Map(V("members"), G(V("item"), "/source"))},
          solution=response)), "target")
    kinematic = Map(Filter(V("drivers"), {"op": "not", "value": Q("in", G(V("item"), "/effect"), C(["force", "soft-trajectory", "hard-contact"]))}),
        R(source=G(V("driver"), "/source"), id=G(V("driver"), "/id"), target=G(V("driver"), "/target"), effect=G(V("driver"), "/effect"),
          frame=G(V("driver"), "/frame"), units=G(V("driver"), "/units"),
          samples=Map(Range(C(0), V("frames")), Call("motion.field", V("driver"), A("div", A("mul", V("sample"), V("duration")), V("frames"))), "sample")), "driver")
    seams = Map(V("drivers"), L([("a", Call("motion.field", V("driver"), C(0.0))), ("b", Call("motion.field", V("driver"), V("duration"))),
        ("tolerance", G(V("driver"), "/closureTolerance"))], R(id=G(V("driver"), "/id"), source=G(V("driver"), "/source"), tolerance=V("tolerance"),
            positionError=Fold(Range(C(0), Len(G(V("a"), "/value"))), C(0.0), A("max", V("acc"), A("abs", A("sub", At(G(V("a"), "/value"), V("item")), At(G(V("b"), "/value"), V("item")))))),
            derivativeError=Fold(Range(C(0), Len(G(V("a"), "/derivative"))), C(0.0), A("max", V("acc"), A("abs", A("sub", At(G(V("a"), "/derivative"), V("item")), At(G(V("b"), "/derivative"), V("item")))))))), "driver")
    self_query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    verification = C(["appearance-seam", "occlusion-and-contact", "protected-unaffected-content", "declared-discrete-event-closure"])
    conflicts = Concat(Map(Filter(V("coupled"), Q("ne", G(V("item"), "/solution/state"), C("periodic-boundary-solved"))),
        R(code=C("periodic-response-residual"), target=G(V("item"), "/target"), witness=G(V("item"), "/solution"))),
        Map(Filter(V("seams"), Either(Q("gt", G(V("item"), "/positionError"), G(V("item"), "/tolerance")),
            Q("gt", G(V("item"), "/derivativeError"), G(V("item"), "/tolerance")))), R(code=C("native-motion-seam"), witness=V("item"))))
    composed = L([("drivers", G(V("schedule"), "/drivers")), ("period", G(V("schedule"), "/period")),
        ("duration", A("div", At(V("period"), C(0)), At(V("period"), C(1)))), ("frames", G(V("schedule"), "/frames")),
        ("physical", physical), ("targets", targets), ("coupled", coupled), ("kinematic", kinematic), ("seams", seams), ("conflicts", conflicts)],
        Require(Q("gt", V("frames"), C(0)), R(period=V("period"), frameCount=V("frames"), framesPerSecond=I("/framesPerSecond"),
            periodSchedule=V("schedule"), physical=V("coupled"), kinematic=V("kinematic"), seams=V("seams"), conflicts=V("conflicts"),
            state=T(Q("eq", Len(V("conflicts")), C(0)), C("native-periodic-candidate"), C("unclosed-candidate")),
            duplicateEndpointFrame=C(False), requiredVerification=verification), "positive-native-frame-count"))
    unclosed = R(period=C(None), frameCount=C(0), framesPerSecond=I("/framesPerSecond"), periodSchedule=V("schedule"),
        physical=C([]), kinematic=C([]), seams=C([]), conflicts=List(R(code=C("no-admitted-period-schedule"), witness=V("schedule"))),
        state=C("unclosed-candidate"), duplicateEndpointFrame=C(False), requiredVerification=verification)
    return Program(L([("selfPage", self_query), ("own", G(At(G(V("selfPage"), "/records"), C(0)), "/payload/data/motion")),
        ("motions", Concat(List(R(source=R(namespace=G(V("selfPage"), "/namespace"), revision=G(V("selfPage"), "/revision"), object=C(profile_id)), motion=V("own"))), Map(I("/sources"), peer, "source"))),
        ("drivers", all_drivers)], Require(Both(Q("gt", Len(V("drivers")), C(0)),
            Q("eq", G(V("own"), "/compositionPolicy/mechanics", C(None)), C(motion.get("compositionPolicy", {}).get("mechanics"))),
            Q("eq", Len({"op": "unique", "value": Map(V("motions"), R(namespace=G(V("item"), "/source/namespace"),
                revision=G(V("item"), "/source/revision"), object=G(V("item"), "/source/object")))}), Len(V("motions")))), L([
        ("schedule", Call("motion.schedule", V("drivers"), I("/framesPerSecond"), I("/maximumDuration"), G(V("own"), "/compositionPolicy/periodSearch", C(None))))],
        T(G(V("schedule"), "/found"), composed, unclosed)), "nonempty-native-motion-composition")), functions)


def compile_motion_trace(profile_id):
    from .knowledge_motion import _rational
    # Inspect the exact same native phase law as a clipped receiver. Float
    # display timestamps are only a projection and may coincide at very
    # large offsets; the original observation clock remains selectable.
    points = Map(Range(C(0), I("/samples")), L([
        ("sourceTime", _rational(V("interval"),
            scale=R(numerator=V("sample"),denominator=Z("sub",I("/samples"),C(1))),offset=V("start"))),
        ("time", _rational(V("sourceTime"),floating=True))],
        Merge(R(time=V("time"),sourceTime=V("sourceTime")),
              Call("motion.field-rational",V("driver"),V("sourceTime")))), "sample")
    return Program(L([("start",_rational(I("/start"))),("end",_rational(I("/end"))),
        ("interval",_rational(V("end"),offset=_rational(V("start"),scale=C(-1))))],
        Require(Both(Q("ge",I("/samples"),C(2)),Q("gt",V("end"),V("start"))),L([
            ("motion",owned_profile_domain(profile_id,"motion")),
            ("driver",At(G(V("motion"),"/drivers"),I("/driver")))],
            R(driver=I("/driver"),period=G(V("driver"),"/period"),points=points,
              frame=G(V("driver"),"/frame"),units=G(V("driver"),"/units"),
              scope=C("native-field-inspection"),includesInspectionEndpoint=C(True))),
        "native-temporal-inspection-range")), motion_program_functions())


def compile_style(style, profile_id=None, operation_bindings=None):
    """Emit the actual independently owned morphology and drawing closure."""
    from .knowledge_style import compile_style_program
    return compile_style_program(style, profile_id, operation_bindings)


def compile_style_study(namespace, operation, encoder, *, experiment=None):
    from .knowledge_style_study import compile_study
    return compile_study(namespace, operation, encoder, experiment=experiment)


def dependency_order(records):
    remaining = set(records)
    order = []
    while remaining:
        ready = sorted(identity for identity in remaining if set(records[identity].get("dependencies", ())) <= set(order))
        if not ready:
            fail("invalid_dependency_graph", "Owned native dependencies are cyclic or absent", unresolved=sorted(remaining))
        order.extend(ready)
        remaining.difference_update(ready)
    return order


def at_pointer(value, pointer):
    if not pointer:
        return value
    if not pointer.startswith("/"):
        fail("invalid_path", "Native scope must be a JSON pointer")
    try:
        for component in pointer[1:].split("/"):
            component = component.replace("~1", "/").replace("~0", "~")
            value = value[int(component)] if isinstance(value, list) else value[component]
        return value
    except (KeyError, IndexError, ValueError, TypeError):
        fail("unknown_applicability", "A native applicability operand is absent", pointer=pointer)


def merge_theme_components(shared, local, *, version, kind):
    """Preserve semantic identity when resolving shared Theme components.

    Local systems and relations have their own identities. The same shared
    identity may be retained verbatim; changing its meaning requires the
    existing shared-rule/reconciliation transaction, not a local map overwrite.
    Rule-bound variation is represented by the resolved rule values and the
    version's construction, without replacing the source system's authority.
    """
    shared, local = keyed(shared), keyed(local)
    for identity, value in local.items():
        if identity in shared and shared[identity] != value:
            fail("shared_Theme_component_collision", "Version-local content conflicts with a shared native identity",
                version=version, kind=kind, identity=identity)
    return {**shared, **local}


def resolve_theme(theme):
    """Materialize every complete version under the same authoritative root."""
    rules = keyed(theme["shared"]["rules"])
    sequence = dependency_order(rules)
    versions = {}
    for identity, version in keyed(theme["versions"]).items():
        resolved, origins = {}, {}
        refinements = keyed(version.get("delta", {}).get("refinements", {}))
        overrides = keyed(version.get("delta", {}).get("overrides", {}))
        if (set(refinements) | set(overrides)) - rules.keys():
            fail("unknown_shared_rule", "A Theme version modifies an absent shared rule", version=identity)
        for name in sequence:
            shared = rules[name]
            applies, unknown = True, False
            for condition in shared.get("conditions", ()):
                try:
                    actual = at_pointer(version, condition["path"])
                except OwnedFault as failure:
                    if failure.code != "unknown_applicability":
                        raise
                    unknown = True
                    continue
                if actual is None or isinstance(actual, dict) and actual.get("status") in ("unknown", "conflicted", "missing-evidence", "unavailable"):
                    unknown = True
                    continue
                operation = condition["operator"]
                if operation == "equals":
                    applies &= actual == condition["value"]
                elif operation == "contains":
                    applies &= isinstance(actual, list) and condition["value"] in actual
                elif operation == "range":
                    applies &= finite(condition["minimum"]) <= finite(actual) <= finite(condition["maximum"])
                else:
                    fail("unknown_condition", "Theme applicability has no actual predicate", rule=name)
                if not applies:
                    break
            if not applies:
                origins[name] = {"origin": "shared", "state": "inapplicable"}
                continue
            if unknown:
                fail("unknown_applicability", "Theme conditional rule remains unresolved for this complete version", version=identity, rule=name)
            result = deepcopy(shared)
            origins[name] = {"origin": "shared", "rule": name}
            if name in refinements:
                local = refinements[name]
                if local.get("obligation", shared.get("obligation")) != shared.get("obligation"):
                    fail("weakened_shared_obligation", "Version refinement changes shared obligation", version=identity, rule=name)
                policy = shared.get("variation", {"mode": "fixed"})
                mode = policy.get("mode", "fixed")
                if any(key in local and local[key] != shared.get(key) for key in ("scope", "dependencies", "verification", "authority")):
                    fail("illegal_refinement", "Version changes shared scope, dependency, verification or authority", version=identity, rule=name)
                if mode != "extend-role" and "roles" in local and local["roles"] != shared.get("roles"):
                    fail("illegal_refinement", "Version changes shared roles outside the permitted envelope", version=identity, rule=name)
                for parameter, value in local.get("parameters", {}).items():
                    if value == shared.get("parameters", {}).get(parameter):
                        continue
                    variation = policy.get("parameters", {}).get(parameter, {})
                    allowed = (variation.get("mode") == "range" and finite(variation["minimum"]) <= finite(value) <= finite(variation["maximum"]) or
                               variation.get("mode") == "alternatives" and value in variation["values"])
                    if not allowed:
                        fail("illegal_refinement", "Version parameter changes an unlicensed shared constraint", version=identity, rule=name, parameter=parameter)
                inherited_value = local.get("value", shared.get("value"))
                permitted = (mode == "fixed" and inherited_value == shared.get("value") or
                             mode == "range" and finite(policy["minimum"]) <= finite(inherited_value) <= finite(policy["maximum"]) or
                             mode == "alternatives" and inherited_value in policy["values"] or
                             mode == "extend-role" and set(local.get("roles", ())) <= set(policy["roles"]) and local.get("value", shared.get("value")) == shared.get("value"))
                if not permitted:
                    fail("illegal_refinement", "Version refinement exceeds shared permitted variation", version=identity, rule=name)
                result.update({key: local[key] for key in ("value", "roles") if key in local})
                if mode == "extend-role" and "roles" in local:
                    result["roles"] = list(dict.fromkeys([*shared.get("roles", ()), *local["roles"]]))
                if "parameters" in local:
                    result["parameters"] = {**shared.get("parameters", {}), **local["parameters"]}
                origins[name] = {"origin": "shared-with-permitted-refinement", "rule": name}
            if name in overrides:
                local = overrides[name]
                if shared.get("obligation") not in ("preferred", "preference") or not shared.get("variation", {}).get("allowOverridePreference", shared.get("overrideAllowed", False)) or not local.get("authority") or not local.get("rationale"):
                    fail("illegal_override", "Shared Theme obligation cannot be overridden", version=identity, rule=name)
                if local.get("obligation", shared.get("obligation")) != shared.get("obligation"):
                    fail("illegal_override", "Preference override changes obligation class", version=identity, rule=name)
                result.update({key: local[key] for key in ("value", "roles") if key in local})
                if "parameters" in local:
                    result["parameters"] = {**result.get("parameters", {}), **local["parameters"]}
                origins[name] = {"origin": "explicit-local-preference-override", "rule": name, "authority": local["authority"]}
            resolved[name] = result
        for name, local in keyed(version.get("delta", {}).get("additions", {})).items():
            if name in rules:
                fail("identity_collision", "Version-local rule collides with shared authority", version=identity, rule=name)
            resolved[name] = local
            origins[name] = {"origin": "local"}
        resolved_order = dependency_order(resolved)
        content = deepcopy(theme["shared"].get("content", {}))
        content.update(deepcopy(version.get("content", {})))
        objects = deepcopy(theme["shared"].get("objects", {}))
        for key, value in version.get("objects", {}).items():
            if key in objects and objects[key] != value:
                fail("shared_object_collision", "Version changes an independently shared native object", version=identity, object=key)
            objects[key] = deepcopy(value)
        versions[identity] = {"version": identity, "identity": deepcopy(version.get("identity", {})),
                              "rules": resolved, "origins": origins, "order": resolved_order, "content": content, "objects": objects,
                              "systems": merge_theme_components(theme.get("systems", {}), version.get("systems", {}), version=identity, kind="systems"),
                              "relations": merge_theme_components(theme.get("relations", {}), version.get("relations", {}), version=identity, kind="relations"),
                              "source": version.get("source"), "state": "resolved"}
    if not versions:
        fail("empty_theme", "A Theme file requires actual complete internal versions")
    return versions


def theme_program_functions():
    """The Theme owns its current constraint graph, inheritance and resolver.

    These algorithms read native values at the pinned revision. They do not embed
    a stale resolved Theme copy in a program or infer visual acceptance from a
    successful constraint calculation.
    """
    functions = {}
    def function(parameters, body):
        return {"parameters": parameters, "body": body}
    def has(value, key):
        return Q("in", key if isinstance(key, dict) else C(key), {"op": "keys", "value": value})
    def every(items, condition, name="item"):
        return Q("eq", Len(Filter(items, condition, name)), Len(items))
    def same(local, shared, key):
        return Either({"op": "not", "value": has(local, key)}, Q("eq", G(local, "/" + key), G(shared, "/" + key, C(None))))
    # Kahn traversal is owned code. Missing dependencies and cycles produce an
    # explicit failure, never an arbitrarily reordered "complete" version.
    dependency_valid = every({"op": "keys", "value": V("rules")},
        every(G(At(V("rules"), V("ruleID")), "/dependencies", C([])), has(V("rules"), V("dependency")), "dependency"), "ruleID")
    ready = Filter(G(V("orderState"), "/pending"),
        every(G(At(V("rules"), V("ruleID")), "/dependencies", C([])),
              {"op": "not", "value": Q("in", V("dependency"), G(V("orderState"), "/pending"))}, "dependency"), "ruleID")
    order_step = T(Q("eq", Len(G(V("orderState"), "/pending")), C(0)), V("orderState"),
        L([("ready", ready)], Require(Q("gt", Len(V("ready")), C(0)),
            R(pending=Filter(G(V("orderState"), "/pending"), {"op": "not", "value": Q("in", V("item"), V("ready"))}),
              order=Concat(G(V("orderState"), "/order"), V("ready"))), "Theme-dependency-cycle")))
    functions["theme_order"] = function(["rules"], Require(dependency_valid,
        G(Fold(Range(C(0), Len({"op": "keys", "value": V("rules")})),
            R(pending={"op": "keys", "value": V("rules")}, order=C([])), order_step, accumulator="orderState"), "/order"),
        "Theme-dependency-must-resolve"))
    condition_value = {"op": "get", "value": V("version"), "path": G(V("condition"), "/path"), "default": C(None)}
    condition_test = T(Q("eq", G(V("condition"), "/operator"), C("equals")), Q("eq", V("actual"), G(V("condition"), "/value")),
          T(Q("eq", G(V("condition"), "/operator"), C("contains")), Q("in", G(V("condition"), "/value"), V("actual")),
            Require(Q("eq", G(V("condition"), "/operator"), C("range")),
                Both(Q("ge", A("add", V("actual"), C(0.0)), A("add", G(V("condition"), "/minimum"), C(0.0))),
                     Q("le", A("add", V("actual"), C(0.0)), A("add", G(V("condition"), "/maximum"), C(0.0)))),
                "known-Theme-applicability-operator")))
    condition = L([("actual", condition_value)],
        T(Either(Q("eq", V("actual"), C(None)),
                 Q("in", G(V("actual"), "/status", C("known")), C(["unknown", "conflicted", "missing-evidence", "unavailable"]))),
          C("unknown"), T(condition_test, C("true"), C("false"))))
    conditions = Fold(G(V("rule"), "/conditions", C([])), C("true"),
        T(Q("eq", V("truth"), C("false")), V("truth"), L([("next", condition)],
          T(Q("eq", V("next"), C("false")), C("false"),
            T(Both(Q("eq", V("truth"), C("true")), Q("eq", V("next"), C("true"))), C("true"), C("unknown"))))),
        name="condition", accumulator="truth")
    functions["theme_applies"] = function(["rule", "version"], L([("truth", conditions)],
        Require(Q("ne", V("truth"), C("unknown")), Q("eq", V("truth"), C("true")), "Theme-applicability-evidence-required")))
    parameter = L([("name", At(V("parameter"), C(0))), ("value", At(V("parameter"), C(1))),
        ("variation", T(has(G(V("policy"), "/parameters", C({})), V("name")), At(G(V("policy"), "/parameters"), V("name")), C({})))],
        Either(Both(has(G(V("shared"), "/parameters", C({})), V("name")), Q("eq", At(G(V("shared"), "/parameters"), V("name")), V("value"))),
          T(Q("eq", G(V("variation"), "/mode", C(None)), C("range")),
            Both(Q("ge", A("add", V("value"), C(0.0)), A("add", G(V("variation"), "/minimum"), C(0.0))),
                 Q("le", A("add", V("value"), C(0.0)), A("add", G(V("variation"), "/maximum"), C(0.0)))),
            Both(Q("eq", G(V("variation"), "/mode", C(None)), C("alternatives")), Q("in", V("value"), G(V("variation"), "/values", C([])))))))
    local_value = G(V("local"), "/value", G(V("shared"), "/value", C(None)))
    shared_value = G(V("shared"), "/value", C(None))
    envelope = T(Q("eq", V("mode"), C("fixed")), Q("eq", local_value, shared_value),
        T(Q("eq", V("mode"), C("range")),
          Both(Q("ge", A("add", local_value, C(0.0)), A("add", G(V("policy"), "/minimum"), C(0.0))),
               Q("le", A("add", local_value, C(0.0)), A("add", G(V("policy"), "/maximum"), C(0.0)))),
          T(Q("eq", V("mode"), C("alternatives")), Q("in", local_value, G(V("policy"), "/values")),
            Both(Q("eq", V("mode"), C("extend-role")), Q("eq", local_value, shared_value),
              every(G(V("local"), "/roles", C([])), Q("in", V("item"), G(V("policy"), "/roles", C([]))))))))
    permitted = Both(*[same(V("local"), V("shared"), key) for key in ("obligation", "scope", "dependencies", "verification", "authority")],
        Either(Q("eq", V("mode"), C("extend-role")), same(V("local"), V("shared"), "roles")),
        every(Entries(G(V("local"), "/parameters", C({}))), parameter, "parameter"), envelope)
    changes = Merge(Obj(Filter(Entries(V("local")), Q("in", At(V("item"), C(0)), C(["value", "roles"])))),
        T(has(V("local"), "parameters"), R(parameters=Merge(G(V("shared"), "/parameters", C({})), G(V("local"), "/parameters"))), C({})))
    refined_changes = Merge(changes, T(Both(Q("eq", V("mode"), C("extend-role")), has(V("local"), "roles")),
        R(roles={"op": "unique", "value": Concat(G(V("shared"), "/roles", C([])), G(V("local"), "/roles"))}), C({})))
    functions["theme_refine"] = function(["shared", "local"], L([
        ("policy", G(V("shared"), "/variation", C({"mode": "fixed"}))),
        ("mode", G(V("policy"), "/mode", C("fixed")))],
        Require(permitted, Merge(V("shared"), refined_changes), "Theme-refinement-exceeds-shared-envelope")))
    functions["theme_override"] = function(["shared", "local"], Require(Both(
        Q("in", G(V("shared"), "/obligation", C(None)), C(["preferred", "preference"])),
        Either(G(V("shared"), "/variation/allowOverridePreference", C(False)), G(V("shared"), "/overrideAllowed", C(False))),
        Q("gt", Len(G(V("local"), "/authority", C(""))), C(0)),
        Q("gt", Len(G(V("local"), "/rationale", C(""))), C(0)), same(V("local"), V("shared"), "obligation")),
        Merge(V("shared"), changes), "Theme-local-override-needs-explicit-preference-authority"))
    resolved_rule = L([("shared", At(V("sharedRules"), V("ruleID"))),
        ("refined", T(has(V("refinements"), V("ruleID")), Call("theme_refine", V("shared"), At(V("refinements"), V("ruleID"))), V("shared"))),
        ("result", T(has(V("overrides"), V("ruleID")), Call("theme_override", V("refined"), At(V("overrides"), V("ruleID"))), V("refined")))],
        List(V("ruleID"), V("result")))
    origin = List(V("ruleID"), T(has(V("overrides"), V("ruleID")),
        R(origin=C("explicit-local-preference-override"), rule=V("ruleID"), authority=G(At(V("overrides"), V("ruleID")), "/authority")),
        T(has(V("refinements"), V("ruleID")), R(origin=C("shared-with-permitted-refinement"), rule=V("ruleID")),
          R(origin=C("shared"), rule=V("ruleID")))))
    functions["theme_components"] = function(["shared", "local"], Require(
        every(Entries(V("local")), Either({"op": "not", "value": has(V("shared"), At(V("item"), C(0)))},
            Q("eq", At(V("shared"), At(V("item"), C(0))), At(V("item"), C(1))))),
        Merge(V("shared"), V("local")), "Theme-shared-system-or-relation-identity-conflict"))
    functions["theme_resolve"] = function(["theme", "versionID"], L([
        ("version", At(G(V("theme"), "/versions"), V("versionID"))),
        ("sharedRules", G(V("theme"), "/shared/rules")),
        ("sourceOrder", Call("theme_order", V("sharedRules"))),
        ("refinements", G(V("version"), "/delta/refinements", C({}))),
        ("overrides", G(V("version"), "/delta/overrides", C({}))),
        ("additions", G(V("version"), "/delta/additions", C({}))),
        ("active", Filter(V("sourceOrder"), Call("theme_applies", At(V("sharedRules"), V("ruleID")), V("version")), "ruleID")),
        ("rules", Merge(Obj(Map(V("active"), resolved_rule, "ruleID")), V("additions"))),
        ("order", Call("theme_order", V("rules"))),
        ("sharedObjects", G(V("theme"), "/shared/objects", C({}))),
        ("localObjects", G(V("version"), "/objects", C({})))],
        Require(Both(
            every(Concat({"op": "keys", "value": V("refinements")}, {"op": "keys", "value": V("overrides")}), has(V("sharedRules"), V("item"))),
            every({"op": "keys", "value": V("additions")}, {"op": "not", "value": has(V("sharedRules"), V("item"))}),
            every(Entries(V("localObjects")), Either({"op": "not", "value": has(V("sharedObjects"), At(V("item"), C(0)))},
                Q("eq", At(V("sharedObjects"), At(V("item"), C(0))), At(V("item"), C(1)))))),
            R(version=V("versionID"), identity=G(V("version"), "/identity"), rules=V("rules"),
              origins=Merge(Obj(Map(V("sourceOrder"), T(Q("in", V("ruleID"), V("active")), origin,
                  List(V("ruleID"), R(origin=C("shared"), rule=V("ruleID"), state=C("inapplicable")))), "ruleID")),
                  Obj(Map({"op": "keys", "value": V("additions")}, List(V("item"), R(origin=C("local")))))),
              order=V("order"), content=Merge(G(V("theme"), "/shared/content", C({})), G(V("version"), "/content", C({}))),
              objects=Merge(V("sharedObjects"), V("localObjects")),
              systems=Call("theme_components", G(V("theme"), "/systems", C({})), G(V("version"), "/systems", C({}))),
              relations=Call("theme_components", G(V("theme"), "/relations", C({})), G(V("version"), "/relations", C({}))),
              source=G(V("version"), "/source", C(None)), state=C("resolved")),
            "Theme-shared-identity-and-local-constraint-authority")))
    return functions


def owned_profile_domain(profile_id, domain):
    page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    return L([("profilePage", page)], Require(Q("eq", Len(G(V("profilePage"), "/records")), C(1)),
        G(At(G(V("profilePage"), "/records"), C(0)), "/payload/data/" + domain), "owned-profile-domain-must-resolve"))


def compile_theme(theme, profile_id=None):
    # Construction validates the source candidate; invocation resolves the live
    # pinned graph so native edits cannot leave an old baked version cache.
    resolve_theme(theme)
    source = owned_profile_domain(profile_id, "theme") if profile_id else C(theme)
    checks = []
    for role in ("theme.identity", "theme.representations", "theme.systems", "theme.relations", "theme.versions"):
        selectors = G(V("view"), "/content/" + role)
        if role != "theme.relations":
            checks.append(Q("gt", Len(selectors), C(0)))
        checks.extend((
            Q("eq", Len(selectors), Len({"op": "unique", "value": selectors})),
            Q("eq", Len(selectors), Len(Filter(selectors,
                Q("gt", {"op": "text.byte-length", "value": V("selector")}, C(0)), "selector"))),
        ))
    functions = theme_program_functions()
    functions["theme.require_complete_view"] = {"parameters": ["view"], "body":
        Require(Both(*checks), V("view"), "selected-Theme-version-needs-actual-content-selectors")}
    resolved = Call("theme_resolve", source, I("/version"))
    # Before native packaging, the authoring specification may describe
    # not-yet-materialized versions. Only the live owned file may present
    # a resolved version as a complete display.
    return Program(Call("theme.require_complete_view", resolved) if profile_id else resolved, functions)


def compile_artist(artist, profile_id=None, *, search_only=False, task_operation=None, supplied_motif=False):
    """Owned semi-Markov form search and native score construction.

    Form, pitch, rhythm and instrument roles come from the Artist's acquired
    parameters. Backtracking is bounded by the native VM, and musical/acoustic
    admission remains independent of this construction path.
    """
    eras = keyed(artist["eras"])
    functions = random_functions()
    entry = Require(C(False), C(None), "unknown-Artist-era")
    for era_id in reversed(sorted(eras)):
        era = eras[era_id]
        from .knowledge_music import compile_era_material, compile_whole_form_search
        attempt = compile_era_material(era_id, era, functions, artist["sourceFingerprints"], artist["originality"],
            attempt=True, supplied_motif=supplied_motif)
        search = compile_whole_form_search(era_id, era, functions, attempt, authenticated_task=task_operation is not None)
        composed = R(era=C(era_id), sections=G(V("score"), "/sections"),
            events=G(V("score"), "/events"), ticksPerBeat=I("/ticksPerBeat"), metre=C(era["metre"]),
            arrangement=Merge(G(V("score"), "/arrangement"), R(wholeFormRepair=Obj(Filter(Entries(V("search")),
                {"op": "not", "value": Q("in", At(V("item"), C(0)), C(["score", "frontier", "seenForms"]))})))), signalChains=C(era["signalChains"]),
            seed=I("/seed"), sourceFingerprints=C(artist["sourceFingerprints"]),
            acceptance=C("requires-independent-originality-musical-and-acoustic-verification"))
        body = search if search_only or task_operation is not None else L([("search", search)],
            Require(G(V("search"), "/found"), L([("score", G(V("search"), "/score"))], composed), "bounded-whole-form-and-material-search-needs-further-work"))
        if profile_id is not None:
            body = L([("currentArtist", owned_profile_domain(profile_id, "artist"))],
                Require(Both(Q("eq", At(G(V("currentArtist"), "/eras"), C(era_id)), C(era)),
                    Q("eq", G(V("currentArtist"), "/sourceFingerprints"), C(artist["sourceFingerprints"])),
                    Q("eq", G(V("currentArtist"), "/originality"), C(artist["originality"]))), body,
                    "current-owned-Artist-grammar-and-construction"))
        body = Require(Both(Q("gt", I("/bars"), C(0)), Q("gt", I("/ticksPerBeat"), C(0))), body, "positive-musical-time-domain")
        entry = T(Q("eq", I("/era"), C(era_id)), body, entry)
    program = Program(entry, functions)
    if task_operation is None:
        return program
    def task_input(value):
        if isinstance(value, list):
            return [task_input(child) for child in value]
        if not isinstance(value, dict) or value.get("op") == "const":
            return value
        if value.get("op") == "input":
            return G(I("/request"), value.get("path", ""))
        return {key: task_input(child) for key, child in value.items()}
    program = task_input(program)
    program["body"] = L([("taskContext", {"op": "native.query", "request": C({"operation": "taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")), Q("eq", G(V("taskContext"), "/authenticated"), C(True)),
            Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation)), Q("eq", G(V("taskContext"), "/request"), I("/request"))),
            L([("result", program["body"])], R(protocol=C("asterion.continuation/1"),
                status=T(G(V("result"), "/found"), C("completed"), T(G(V("result"), "/wholeFormGraphExhausted"), C("completed"),
                    T(Q("eq", G(V("result"), "/resourceLimit"), C("frontier-capacity")), C("paused"), C("yielded")))),
                phase=T(G(V("result"), "/found"), C("original-score-constructed"), C("bounded-whole-form-repair")),
                nativeState=V("result"), continuation=G(V("result"), "/continuation"), retainedArtifacts=C([]))),
            "live-host-authenticated-Artist-construction-task"))
    return program


def compile_artist_audition(namespace, profile_id, compose_operation, extent_operation, *, supplied_motif=False, prepare_only=False):
    """Cooperate with a scoped Sound file using the actual original score."""
    page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    compose = {"op": "native.invoke", "request": R(operation=C(compose_operation), revision=C("self"), inputs=R(
        era=I("/era"), bars=I("/bars"), tonic=I("/tonic"), ticksPerBeat=I("/ticksPerBeat"), seed=I("/seed"),
        **({"motif": I("/motif")} if supplied_motif else {})))}
    extent = {"op": "native.invoke", "request": R(operation=C(extent_operation), revision=C("self"), inputs=R(era=I("/era")))}
    callback = {"op": "native.query", "request": R(operation=C("callbackOffers"), revision=C("self"),
        recipient=R(namespace=G(I("/producer"), "/namespace"), revision=G(I("/producer"), "/revision")), exports=C(["artist.articulate"]))}
    offer = L([("offers", G(V("callbacks"), "/offers"))], Require(Q("eq", Len(V("offers")), C(1)), At(V("offers"), C(0)), "unambiguous-admitted-Artist-source-callback"))
    source_operator = Require(Both(Q("eq", G(V("sourceOffer"), "/bindingStatus"), C("bound")),
        Q("eq", G(V("sourceOffer"), "/namespace"), C(namespace)), Q("eq", G(V("sourceOffer"), "/revision"), G(V("page"), "/revision")),
        Q("eq", G(V("sourceOffer"), "/contract/inputs/performance/semantic_id"), C("asterion:sound/performance")),
        Q("eq", G(V("sourceOffer"), "/contract/outputs/waveform/semantic_id"), C("asterion:audio/waveform"))),
        Merge(native_request_scope(V("sourceOffer")), R(performanceRole=C("performance"), signalRole=C("waveform"))),
        "actual-independently-bound-Artist-instrument-contract")
    realized_score = Merge(V("compositionScore"), R(arrangement=Merge(G(V("compositionScore"), "/arrangement"),
        R(sourceOperators=Obj(Map(G(V("compositionScore"), "/arrangement/voices"), List(G(V("item"), "/role"), V("sourceOperator"))))))))
    native_score = R(score=V("score"), clock=R(tempoBeatsPerMinute=I("/tempoBeatsPerMinute"), beatUnit=G(V("era"), "/metre/beatUnit"),
        ticksPerBeat=I("/ticksPerBeat"), renderTailSeconds=G(V("sourceExtent"), "/result/renderTailSeconds")), pitch=G(V("era"), "/pitch/tuning"),
        source=R(namespace=C(namespace), revision=G(V("page"), "/revision"), era=I("/era"), mechanism=C(compose_operation)), authority=C(namespace))
    duration = A("div", A("mul", C(60.0), I("/bars"), G(V("era"), "/metre/beatsPerBar")), I("/tempoBeatsPerMinute"))
    inputs = Merge(G(I("/producer"), "/inputs"), R(instruction=C(""), duration=duration, seed=I("/seed")),
        Obj(List(List(G(I("/producer"), "/constructionRole"), native_score))))
    produce = {"op": "native.invoke", "request": Merge(native_request_scope(I("/producer")), R(inputs=inputs))}
    bindings = [
            ("artist", G(At(G(V("page"), "/records"), C(0)), "/payload/data/artist")), ("era", At(G(V("artist"), "/eras"), I("/era"))),
            ("composition", compose), ("compositionScore", G(V("composition"), "/result")), ("sourceExtent", extent), ("callbacks", callback),
            ("sourceOffer", offer), ("sourceOperator", source_operator), ("score", realized_score)]
    receipt = G(V("composition"), "/receipt")
    if prepare_only:
        result = R(nativeScore=native_score, constructionReceipt=receipt, scope=C("native-score-with-bound-instrument-callbacks"), receiverModified=C(False))
    else:
        bindings += [("production", produce), ("scoreID", {"op": "identity", "namespace": C(namespace),
            "seed": R(score=native_score, seed=I("/seed")), "stream": "artist-original-score"})]
        result = R(nativeScore=native_score, outputs=List(R(index=C(0), production=V("production"))),
              objects=List(R(id=V("scoreID"), kind=C("Object"), type=C("artist:constructed-score"), authority=C(namespace),
                payload=Merge(native_score, R(title=C("Development of supplied musical material" if supplied_motif else "Original native musical construction"),
                    constructionReceipt=receipt)))), scoreObject=V("scoreID"),
              constructionReceipt=receipt, scope=C("task-state"), receiverModified=C(False))
    return Program(Require(Both(Q("gt", I("/tempoBeatsPerMinute"), C(0.0)), Q("gt", I("/ticksPerBeat"), C(0)), Q("gt", I("/bars"), C(0))),
        L([("page", page)], Require(Q("eq", Len(G(V("page"), "/records")), C(1)), L(bindings, result),
            "actual-owned-Artist-grammar")), "explicit-positive-Artist-musical-clock"))


def _taxonomy_interval(value):
    """Check the same finite closed interval admitted by the native K07 reader."""
    if value is None:
        return False
    def endpoint(n):
        return type(n) is int and abs(n) <= 2**53 or type(n) is float and math.isfinite(n)
    if (not isinstance(value, dict) or not all(endpoint(value.get(k)) for k in ("lower", "upper"))
            or value["lower"] > value["upper"] or not all(isinstance(value.get(k), str) and
                0 < len(value[k].encode("utf-8")) <= 4096 for k in ("unit", "frame"))):
        fail("invalid_canonical_interval", "A canonical range requires ordered finite bounds, unit and frame")
    return True


def taxonomy_order(taxonomy, *, scenery=False):
    """Stable topological traversal, constrained by the owner's recognition slots."""
    families = keyed(taxonomy["families"])
    subject_slots = []
    for name in SUBJECT_ORDER:
        if name == "SA":
            subject_slots.append(sorted(n for n, f in families.items()
                if f["scope"] == "subject" and n not in set(SUBJECT_ORDER) | {"EA"}))
        subject_slots.append([name])
        if name == "ET":
            subject_slots.append(["EA"])
    def slots_for(primary):
        return [[n] for n in primary] + [sorted(n for n, f in families.items()
            if f["scope"] == "image" and n not in primary)]
    fixed_subject = set(SUBJECT_ORDER) | {"EA"}
    fixed_image = set(IMAGE_ORDER) | set(SCENERY_ORDER) | {"EY", "MO", "EX"}
    for name, family in families.items():
        scope = family.get("scope")
        if scope not in ("subject", "image") or (name in fixed_subject and scope != "subject") or (name in fixed_image and scope != "image"):
            fail("invalid_canonical_scope", "Family conflicts with canonical recognition scope", family=name)
        deps = family.get("dependencies", [])
        if not isinstance(deps, (list, tuple)) or any(not isinstance(d, str) or d not in families for d in deps):
            fail("unknown_family_dependency", "Family prerequisite is not registered", family=name)
        if len(set(deps)) != len(deps) or name in deps:
            fail("invalid_family_dependency", "Repeated or self-referential family prerequisite", family=name)
        order = family.get("order", math.inf)
        if order != math.inf and (type(order) is not int or order < 0):
            fail("invalid_order", "Family order must be a nonnegative integer", family=name)
    def traverse(slots):
        ranks = {name: index for index, slot in enumerate(slots) for name in slot if name in families}
        remaining = set(ranks)
        for name in remaining:
            for dep in families[name].get("dependencies", []):
                if dep in ranks and ranks[dep] > ranks[name]:
                    fail("contradictory_family_order", "Prerequisite contradicts owner recognition order", family=name, dependency=dep)
        result = []
        while remaining:
            available = [n for n in remaining if not any(d in remaining for d in families[n].get("dependencies", []))]
            if not available:
                fail("cyclic_family_dependency", "Canonical family prerequisites contain a cycle")
            name = min(available, key=lambda n: (ranks[n], families[n].get("order", math.inf), n))
            remaining.remove(name)
            result.append(name)
        return result
    full = traverse(subject_slots + slots_for(IMAGE_ORDER))
    if len(full) != len(families):
        fail("invalid_order", "Canonical traversal omitted a registered family")
    return traverse(slots_for(SCENERY_ORDER)) if scenery else full


def _taxonomy_observation_guard(families, terms, family, observation, subject, *, live=None):
    """Compile the same evidence admission for traversal and comparison."""
    statuses = ["accepted", "missing-evidence", "unsupported", "deferred-review", "inapplicable", "not-visible"]
    values = G(observation, "/values", C([]))
    if live is None:
        allowed = At(C({name: sorted(t for t, term in terms.items() if term["family"] == name and term.get("lifecycle") != "retired")
                        for name in families}), family)
    else:
        allowed = Map(Filter({"op": "entries", "value": G(live, "/terms")}, Both(
            Q("eq", G(At(V("termPair"), C(1)), "/family"), family),
            Q("ne", G(At(V("termPair"), C(1)), "/lifecycle", C("active")), C("retired"))), "termPair"), At(V("termPair"), C(0)), "termPair")
    return Both(
        Q("in", G(observation, "/status"), C(statuses)),
        Either(Q("eq", G(observation, "/status"), C("missing-evidence")),
               Q("eq", G(observation, "/subject", C(None)), subject)),
        Q("eq", G(observation, "/family", family), family),
        Q("eq", Len(Filter(values, Q("in", V("term"), allowed), "term")), Len(values)),
        Either(Q("ne", G(observation, "/status"), C("accepted")),
               Both(Q("gt", Len(values), C(0)),
                    Q("ne", G(observation, "/source", C(None)), C(None)),
                    Q("ne", G(observation, "/support", C(None)), C(None)),
                    Q("eq", G(observation, "/visibility", C(None)), C("visible")),
                    Q("eq", G(observation, "/applicability", C(None)), C("applicable")))))


def _with_live_taxonomy(body, profile_id):
    if profile_id is None:
        return body
    page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    pending = Filter({"op": "entries", "value": G(V("liveTaxonomy"), "/canonicalIndex/namespaces", C({}))}, Both(
        Q("eq", G(At(V("admission"), C(1)), "/definition/kind"), C("tag")),
        Q("ne", G(At(V("admission"), C(1)), "/state"), C("active"))), "admission")
    return L([("taxonomyPage", page), ("liveTaxonomy", G(At(G(V("taxonomyPage"), "/records"), C(0)), "/payload/data/taxonomy"))],
        Require(Q("eq", Len(pending), C(0)), body, "canonical-family-source-admission-incomplete"))


def compile_taxonomy(taxonomy, profile_id=None):
    families, terms = keyed(taxonomy["families"]), keyed(taxonomy["terms"])
    full = taxonomy_order(taxonomy)
    subject_order = [name for name in full if families[name]["scope"] == "subject"]
    image_order = [name for name in full if families[name]["scope"] == "image"]
    order = T(G(I(), "/sceneryOnly", C(False)), C(taxonomy_order(taxonomy, scenery=True)),
              T(Q("eq", I("/subject"), C(None)), C(image_order), C(subject_order)))
    live = V("liveTaxonomy") if profile_id is not None else None
    if live is not None:
        ordinary = Filter(G(live, "/subjectOrder"), Q("eq", G(At(G(live, "/families"), V("item")), "/scope"),
            T(Q("eq", I("/subject"), C(None)), C("image"), C("subject"))))
        order = T(G(I(), "/sceneryOnly", C(False)), G(live, "/sceneryOrder"), ordinary)
    row = L([("family", At(G(live, "/families") if live is not None else C(families), V("familyID"))),
             ("observation", T(Q("in", V("familyID"), {"op": "keys", "value": I("/observations")}),
                               At(I("/observations"), V("familyID")), R(status=C("missing-evidence"),family=V("familyID"),subject=I("/subject"),values=C([]))))],
        Require(_taxonomy_observation_guard(families, terms, V("familyID"), V("observation"), I("/subject"), live=live),
                R(family=V("familyID"), authority=V("family"), observation=V("observation"), subject=I("/subject")),
                "canonical-family-observation-evidence"))
    return Program(_with_live_taxonomy(Require(Both(
        Either(Q("eq", I("/subject"), C(None)), Q("eq", G(I(), "/sceneryOnly", C(False)), C(False))),
        Q("eq", Len(Filter({"op": "keys", "value": I("/observations")}, Q("in", V("item"), order))),
          Len({"op": "keys", "value": I("/observations")}))),
        R(rows=Map(order, row, "familyID"), canonicalFactsAssertedVisible=C(False),
          subject=I("/subject"), state=C("traversed")), "recognition-traversal-scope"), profile_id))


def compile_taxonomy_page(taxonomy, profile_id=None, *, include_retired=False):
    # Canonical semantic-map cursors pin revision, query plan and lease. The
    # program owns the query and never loads all Character comparison graphs.
    request = R(operation=C("scan"), kind=C("objects"), revision=I("/revision"),
                cursor=G(I(), "/cursor", C(None)), limit=I("/limit"),
                filter=C({"op": "eq", "left": {"path": "/type"}, "right": {"literal": "taxonomy:candidate"}}))
    records = G(V("page"), "/records")
    selected = records if include_retired else Filter(records, Q("ne", G(V("item"), "/payload/lifecycle", C("active")), C("retired")))
    body = L([("page", {"op": "native.query", "request": request})],
        R(entries=Map(selected, Merge(G(V("item"), "/payload"), R(object=G(V("item"), "/id")))),
          next_cursor=G(V("page"), "/next"), revision=G(V("page"), "/revision"), complete=G(V("page"), "/complete"),
          count=G(V("liveTaxonomy"), "/candidateObjects/count") if profile_id is not None else C(taxonomy["candidateObjects"]["count"]), canonical_order=C(True)))
    if profile_id is not None:
        canonical_page = L([("page", {"op": "native.query", "request": R(operation=C("canonicalCatalog"), mode=C("page"), canonicalNamespace=C("CH"),
            revision=I("/revision"), cursor=G(I(), "/cursor", C(None)), limit=I("/limit"))})],
            R(entries=G(V("page"), "/entries") if include_retired else Filter(G(V("page"), "/entries"), Q("ne", G(V("item"), "/lifecycle", C("active")), C("retired"))),
              next_cursor=G(V("page"), "/next"), revision=G(V("page"), "/revision"), complete=G(V("page"), "/complete"),
              count=G(V("page"), "/count"), canonical_order=C(True)))
        body = T(Q("ne", G(V("liveTaxonomy"), "/canonicalIndex/namespaces/CH", C(None)), C(None)), canonical_page, body)
    return Program(_with_live_taxonomy(Require(Q("gt", I("/limit"), C(0)), body, "valid-canonical-page"), profile_id))


def compile_taxonomy_compare(taxonomy, profile_id=None):
    """Evidence-preserving page comparison with explicit per-family unknowns."""
    family_records, terms = keyed(taxonomy["families"]), keyed(taxonomy["terms"])
    overlap = Q("in", V("family"), At(G(V("frontier"), "/rangeSupport"),
        G(V("candidate"), "/identity"))) if profile_id is not None else C(False)
    canonical_values = T(Q("eq", G(V("canonical"), "/values", C(None)), C(None)),
                         C([]), G(V("canonical"), "/values"))
    families = [name for name in taxonomy_order(taxonomy) if family_records[name]["scope"] == "subject"]
    live = V("liveTaxonomy") if profile_id is not None else None
    family_ids = Filter(G(live, "/subjectOrder"), Q("eq", G(At(G(live, "/families"), V("item")), "/scope"), C("subject"))) if live is not None else C(families)
    # A disputed or withdrawn association may retain its previous target
    # for audit. Neither that graph nor its derived postings are evidence
    # for this identity until the canonical authority resolves the link.
    association = G(V("candidate"), "/associationStatus", C("unknown"))
    linked = Both(Q("eq", association, C("associated")), Q("ne", G(V("candidate"), "/character", C(None)), C(None)))
    row = L([
        ("observed", T(Q("in", V("family"), {"op": "keys", "value": I("/observations")}), At(I("/observations"), V("family")), R(status=C("missing-evidence"),family=V("family"),subject=I("/subject"),values=C([])))),
        ("canonical", T(Both(Q("ne", association, C("conflicted")), Q("in", V("family"), {"op": "keys", "value": G(V("candidate"), "/attributes", C({}))})),
                        At(G(V("candidate"), "/attributes"), V("family")), C({"status": "unknown"})))],
        Require(_taxonomy_observation_guard(family_records, terms, V("family"), V("observed"), I("/subject"), live=live),
            R(family=V("family"), observed=V("observed"), canonical=V("canonical"), rangeOverlap=overlap,
              state=T(Both(Q("eq", G(V("observed"), "/status"), C("accepted")),
                           Q("eq", G(V("canonical"), "/status"), C("known"))),
                      T(Q("gt", Len(Filter(G(V("observed"), "/values"), Q("in", V("item"), canonical_values))), C(0)),
                        C("supported-alternative"), T(overlap, C("supported-range-overlap"),
                            T(Q("gt", Len(canonical_values), C(0)),
                              C("unresolved-disagreement"), C("unknown-preserved")))), C("unknown-preserved"))), "no-cross-subject-comparison"))
    # Current E08 observations share a subject aperture. Their individually
    # calibrated observation-support values are not candidate-conditioned
    # likelihoods and must not be added as independent evidence.
    cue = V("cue")
    probability = G(cue, "/observed/support/probability", C(0.0))
    def is_kind(value, kind):
        return G({"op":"match","value":value,"pattern":{"$var":"typed","$type":kind}}, "/matched")
    eligible = T(Both(Q("in", G(cue, "/state"), C(["supported-alternative", "supported-range-overlap"])),
        Q("eq", G(cue, "/canonical/applicability", C(None)), C("applicable")),
        is_kind(G(cue, "/canonical/evidence", C([])), "array"),
        is_kind(G(cue, "/observed/support/mask", C([])), "array"),
        Q("eq", G(cue, "/observed/support/epistemic", C(None)), C("inferred-observation")),
        is_kind(G(cue, "/observed/calibration", C(None)), "string"),
        is_kind(G(cue, "/observed/evidenceGroup", C(None)), "string"),
        is_kind(probability, "number")), Both(Q("gt", Len(G(cue, "/canonical/evidence")), C(0)),
            Q("gt", Len(G(cue, "/observed/support/mask")), C(0)),
            Q("gt", Len(G(cue, "/observed/calibration")), C(0)),
            Q("gt", Len(G(cue, "/observed/evidenceGroup")), C(0)),
            Q("ge", probability, C(0.0)), Q("le", probability, C(1.0))), C(False))
    priority = L([("eligibleCues", Filter(V("evidence"), eligible, "cue"))],
        R(scope=C("same-subject-calibrated-positive-cue-priority-only"),
            maximumObservationSupport=Fold(V("eligibleCues"), C(0.0), A("max", V("acc"), probability), "cue"),
            familyCount=Len(V("eligibleCues")), posterior=C(False), exclusionAuthority=C(False)))
    compared=Require(Both(Q("ne", I("/subject"), C(None)),
        Q("eq", Len(Filter({"op": "keys", "value": I("/observations")}, Q("in", V("item"), family_ids))),
          Len({"op": "keys", "value": I("/observations")}))),
        R(subject=I("/subject"), candidates=Map(I("/candidates"),
          L([("evidence", Map(family_ids, row, "family"))],
            R(identity=G(V("candidate"), "/identity"), associationStatus=association,
                character=T(linked, G(V("candidate"), "/character"), C(None)),
                evidence=V("evidence"), preGraphCuePriority=priority, state=C("possible"), graphComparisonRequired=C(True))), "candidate"),
          eliminated=C([]), identity=C(None), completion=C("page-comparison"),
          unknownKnowledgeDoesNotEliminate=C(True)), "canonical-subject-comparison-scope")
    if live is not None:
        frontier={"op":"native.query","request":R(operation=C("candidatePostings"),revision=C("self"),
            subject=I("/subject"),observations=I("/observations"),candidates=I("/candidates"),appearanceVariant=C(True))}
        compared=L([("frontier",frontier),("compared",compared)],Merge(V("compared"),R(
            candidates=Filter(G(V("compared"),"/candidates"),Q("in",G(V("item"),"/identity"),G(V("frontier"),"/frontier"))),
            eliminated=G(V("frontier"),"/eliminated"))))
    return Program(_with_live_taxonomy(compared,profile_id))


def compile_taxonomy_update(taxonomy, namespace, authority):
    """Produce a guarded entry patch from one exact indexed native record."""
    allowed = ["character", "attributes", "associationStatus", "uncertainty", "status", "evidence", "maintenance"]
    queried = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"),
        namespace=C(namespace), revision=I("/revision"), id=I("/object"), limit=C(1))}
    without_revision = {"op": "object", "entries": Filter({"op": "entries", "value": V("next")},
        Q("ne", At(V("item"), C(0)), C("revision")))}
    body = L([("page", queried)], Require(Q("eq", Len(G(V("page"), "/records")), C(1)), L([
        ("record", At(G(V("page"), "/records"), C(0))),
        ("current", G(V("record"), "/payload")),
        ("next", Merge(V("current"), I("/changes"))),
        ("base", without_revision),
        ("replacement", Merge(V("base"), R(revision={"op": "digest", "domain": "taxonomy-entry/v1", "value": V("base")})))],
        Require(Both(Q("eq", G(V("record"), "/type"), C("taxonomy:candidate")),
                     Q("eq", G(V("record"), "/authority"), C(authority)),
                     Q("eq", G(V("current"), "/revision"), I("/expectedEntryRevision")),
                     Q("gt", Len({"op": "keys", "value": I("/changes")}), C(0)),
                     Q("eq", Len(Filter({"op": "keys", "value": I("/changes")}, Q("in", V("item"), C(allowed)))), Len({"op": "keys", "value": I("/changes")}))),
            R(state=C("guarded-native-proposal"), entry=I("/object"),
              patch=R(namespace=C(namespace), expected_revision=I("/revision"),
                targets=List(R(kind=C("objects"), id=I("/object"), pointer=C("/payload"), expected=V("current"),
                    replacement=V("replacement"), authority=C(authority), evidence=I("/evidence"))),
                preconditions=C([]), protected=C({}), reconciliation=C(["taxonomy.reconcile"]),
                effects=C(["taxonomy:entry-maintenance"]), retention=I("/retention"), interpreted_intent=I("/intent")),
              published=C(False), characterAuthorityUnchanged=C(True), candidateRevision=G(V("replacement"), "/revision")),
            "exact-taxonomy-entry-update-scope")), "one-indexed-taxonomy-entry"))
    return Program(body)


def compile_taxonomy_reconciliation(taxonomy, namespace, authority, profile_id=None):
    """Check only affected canonical entries and their pinned Character roots."""
    families, terms = keyed(taxonomy["families"]), keyed(taxonomy["terms"])
    live = V("liveTaxonomy") if profile_id is not None else None
    term_records = G(live, "/terms") if live is not None else C(terms)
    family_ids = Filter({"op": "keys", "value": G(live, "/families")}, Q("eq", G(At(G(live, "/families"), V("item")), "/scope"), C("subject"))) if live is not None else C(sorted(n for n, f in families.items() if f["scope"] == "subject"))
    check_attribute = L([("family", At(V("attributePair"), C(0))), ("attribute", At(V("attributePair"), C(1)))],
        Require(Both(Q("in", V("family"), family_ids),
                     Q("in", G(V("attribute"), "/status"), C(["known", "unknown", "conflicted", "inapplicable"])),
                     Q("eq", Len(Filter(G(V("attribute"), "/values", C([])),
                        Both(Q("in", V("term"), {"op": "keys", "value": term_records}),
                             Q("eq", G(At(term_records, V("term")), "/family"), V("family")),
                             Q("ne", G(At(term_records, V("term")), "/lifecycle", C("active")), C("retired"))), "term")),
                        Len(G(V("attribute"), "/values", C([])))),
                     Either(Q("ne", G(V("attribute"), "/status"), C("known")),
                            Q("gt", Len(G(V("attribute"), "/evidence", C([]))), C(0)))),
            R(family=V("family"), valid=C(True)), "canonical-family-evidence-and-term-membership"))
    association = G(V("after"), "/character", C(None))
    character_page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"),
        namespace=G(V("character"), "/namespace"), revision=G(V("character"), "/revision"),
        id=G(V("character"), "/object"), limit=C(1))}
    check_character = L([("character", association)],
        T(Q("eq", V("character"), C(None)),
          Require(Q("ne", G(V("after"), "/associationStatus", C("unassociated")), C("associated")),
                  R(state=C("unassociated"), verifiedIdentity=C(False)), "honest-unassociated-candidate"),
          Require(Both(Q("ne", G(V("character"), "/namespace"), C(namespace)),
                       Q("eq", Len(G(V("character"), "/revision")), C(64))),
              L([("page", character_page)], Require(Q("eq", Len(G(V("page"), "/records")), C(1)),
                L([("record", At(G(V("page"), "/records"), C(0)))],
                  Require(Q("eq", G(V("record"), "/payload/data/character/identity/canonicalForm",
                                     G(V("record"), "/payload/canonicalForm", C(None))), G(V("character"), "/localIdentity", G(V("after"), "/identity"))),
                    R(state=C("pinned-Character-association"), namespace=G(V("page"), "/namespace"),
                      revision=G(V("page"), "/revision"), object=G(V("record"), "/id"),
                      independentAuthority=C(True)), "exact-canonical-Character-identity")), "one-pinned-Character-root")),
              "independent-pinned-Character-authority")))
    without_revision = {"op": "object", "entries": Filter({"op": "entries", "value": V("after")},
        Q("ne", At(V("item"), C(0)), C("revision")))}
    checked_entry = L([
        ("oldRecord", At(G(I("/before"), "/objects"), V("identity"))),
        ("newRecord", At(G(I("/candidate"), "/objects"), V("identity"))),
        ("before", G(V("oldRecord"), "/payload")), ("after", G(V("newRecord"), "/payload"))],
        Require(Both(Q("eq", G(V("oldRecord"), "/type"), C("taxonomy:candidate")),
                     Q("eq", G(V("newRecord"), "/type"), C("taxonomy:candidate")),
                     Q("eq", G(V("newRecord"), "/authority"), C(authority)),
                     Q("eq", G(V("before"), "/identity"), G(V("after"), "/identity")),
                     Q("in", G(V("after"), "/associationStatus"), C(["unassociated", "associated", "conflicted", "unknown"])),
                     Q("eq", G(V("after"), "/revision"), {"op": "digest", "domain": "taxonomy-entry/v1", "value": without_revision})),
            R(object=V("identity"), attributes=Map({"op": "entries", "value": G(V("after"), "/attributes", C({}))}, check_attribute, "attributePair"),
              association=check_character, complete=C(True), valid=C(True)), "immutable-taxonomy-identity-and-guarded-entry-revision"))
    return Program(_with_live_taxonomy(Require(Both(Q("eq", G(I("/before"), "/namespace"), C(namespace)),
                               Q("eq", G(I("/candidate"), "/namespace"), C(namespace))),
        R(complete=C(True), valid=C(True), witnesses=Map(I("/affected"), checked_entry, "identity"),
          validationScope=C("entry-identity-canonical-terms-source-status-and-pinned-Character-association"),
          empiricalIdentityRecognition=C("requires-independent-E08-evidence")), "taxonomy-reconciliation-authority"), profile_id))


def fit_periodic_observations(observations, *, period, order, regularization, budget):
    """Fit actual cyclic native tracks, retaining residuals and source support."""
    import numpy as np
    numerator, denominator = period
    if min(numerator, denominator) <= 0 or type(order) is not int or order <= 0 or regularization < 0:
        fail("invalid_fit", "Cyclic fitting domain is invalid")
    visible = [row for row in observations if row.get("status") == "observed"]
    if not visible or len(visible) < 1 + 2 * order:
        fail("underdetermined", "Actual cyclic observations do not constrain the requested native basis")
    dimensions = len(visible[0]["value"])
    if any(len(row["value"]) != dimensions or not row.get("evidence") for row in visible):
        fail("invalid_observation", "Cyclic observations require consistent dimensions and evidence")
    duration = numerator / denominator
    times = np.asarray([finite(row["time"]) for row in visible], dtype=np.float64)
    deviations = [finite(row["sigma"]) for row in visible]
    if any(value <= 0 for value in deviations):
        fail("invalid_observation", "Cyclic observation uncertainty must be strictly positive")
    weights = np.asarray([1 / value ** 2 for value in deviations], dtype=np.float64)
    if not np.isfinite(weights).all() or (weights <= 0).any():
        fail("invalid_observation", "Cyclic observation uncertainty must be positive")
    design = np.stack([np.ones_like(times), *[value for k in range(1, order + 1)
        for value in (np.sin(math.tau * k * times / duration), np.cos(math.tau * k * times / duration))]], axis=1)
    target = np.asarray([[finite(v) for v in row["value"]] for row in visible], dtype=np.float64)
    budget.charge(work=len(visible) * (1 + 2 * order) ** 2 * dimensions,
                  reserve=design.nbytes + target.nbytes + weights.nbytes)
    try:
        root_weight = np.sqrt(weights)[:, None]
        weighted = design * root_weight
        penalty = np.diag([0, *[float(k**4) for k in range(1, order + 1) for _ in range(2)]]) * regularization
        information = weighted.T @ weighted + penalty
        coefficients = np.linalg.solve(information, weighted.T @ (target * root_weight))
        residual = design @ coefficients - target
        if not np.isfinite(coefficients).all():
            fail("numeric_failure", "Cyclic fit produced nonfinite field coefficients")
        return {"basis": "harmonic", "period": list(period), "offset": coefficients[0].tolist(),
                "harmonics": [{"order": k, "sin": coefficients[2*k-1].tolist(), "cos": coefficients[2*k].tolist()} for k in range(1, order + 1)],
                "fit": {"residuals": residual.tolist(), "information": information.tolist(), "regularization": regularization,
                        "evidence": [row["evidence"] for row in visible], "heldoutValidation": "required"}}
    finally:
        budget.release(design.nbytes + target.nbytes + weights.nbytes)


def fit_artist_observations(examples, *, budget, era_policies=None):
    """Acquire native musical distributions from attributed scores and stems.

    Full source sections and transitions remain distinct; no style or era is
    silently averaged with another. This is one analytic acquisition path, used
    together with the owned learned perceptual and generative programs.
    """
    from collections import Counter, defaultdict
    from .knowledge_music_form import fit_form_history
    eras = defaultdict(list)
    for example in examples:
        if not example.get("source") or not example.get("audio") or not example.get("events") or not example.get("sections"):
            fail("incomplete_music_evidence", "Artist acquisition requires actual audio, score, section and source alignment")
        eras[example["era"]].append(example)
    acquired = {}
    for era, sources in sorted(eras.items()):
        durations, transitions, rhythms, intervals = defaultdict(Counter), defaultdict(Counter), Counter(), Counter()
        articulations, velocities = Counter(), Counter()
        starts, ends, pitches, functions = Counter(), Counter(), [], defaultdict(set)
        metre = sources[0]["metre"]
        ticks_per_beat = sources[0].get("ticksPerBeat")
        if type(ticks_per_beat) is not int or ticks_per_beat <= 0:
            fail("unavailable_score_clock", "Artist acquisition requires the actual observed rhythm tick unit", era=era)
        for example in sources:
            if example["metre"] != metre or example.get("ticksPerBeat") != ticks_per_beat or example["scale"] != sources[0]["scale"]:
                fail("scope_partition_required", "Incompatible metre, rhythm clock or pitch scale needs an explicit conversion or separate Artist subgrammar", era=era)
            sections = example["sections"]
            starts[sections[0]["function"]] += 1
            ends[sections[-1]["function"]] += 1
            for section in sections:
                durations[section["function"]][section["bars"]] += 1
                functions[section["function"]].update(section.get("roles", ()))
            for a, b in zip(sections, sections[1:]):
                transitions[a["function"]][b["function"]] += 1
            if not example.get("primaryMelodyRole"):
                fail("unavailable_musical_role", "Native acquisition needs the actual annotated melodic role, not an assumed universal role name", era=era)
            melody = sorted((event for event in example["events"] if event["role"] == example["primaryMelodyRole"]), key=lambda event: event["startTick"])
            for event in melody:
                rhythms[event["durationTicks"]] += 1
                pitches.append(event["pitch"])
                articulations[event["articulation"]] += 1
                velocities[finite(event["velocity"])] += 1
            for a, b in zip(melody, melody[1:]):
                # Scale-degree annotations are native evidence; semitone
                # intervals are never silently relabelled as scale steps.
                intervals[b["degree"] - a["degree"]] += 1
            budget.charge(work=len(example["events"]) + len(sections))
        if not pitches or not intervals:
            fail("insufficient_music_evidence", "Artist melodic distributions are unconstrained", era=era)
        policy = {} if era_policies is None else era_policies.get(era, {})
        learned = fit_form_history(sources, maximum_order=policy.get("maximumLearnedHistory", 6), budget=budget)
        acquired[era] = {"form": {"states": {name: {"id": name, "durations": sorted(values),
            "durationWeights": {str(value): count for value, count in sorted(values.items())},
            "next": sorted(transitions[name]), "nextWeights": dict(transitions[name]),
            "functions": sorted(functions[name])} for name, values in durations.items()},
            "startStates": sorted(starts), "startWeights": dict(starts), "endStates": sorted(ends),
            "requiredFunctions": [], "sampling": "acquired-counts-conditioned-on-feasibility",
            **({"learnedHistory": learned} if learned else {})},
            "metre": metre, "rhythmTicksPerBeat": ticks_per_beat, "rhythms": [{"value": value, "weight": count} for value, count in sorted(rhythms.items())],
            "articulations": [{"value": value, "weight": count} for value, count in sorted(articulations.items())],
            "velocities": [{"value": value, "weight": count} for value, count in sorted(velocities.items())],
            "pitch": {"minimum": min(pitches), "maximum": max(pitches), "scale": sources[0]["scale"],
                      "intervals": [{"value": value, "weight": count} for value, count in sorted(intervals.items())]},
            "evidence": [source["source"] for source in sources], "acquisitionState": "fitted-analytic-grammar"}
    return acquired


def _validate_program(program, allowed_references):
    if program.get("schema") == "asterion.program/1":
        if not isinstance(program.get("body"), dict) or not isinstance(program.get("functions", {}), dict):
            fail("invalid_owned_program", "Native operation has no actual executable term body")
        allowed = {"input", "const", "var", "let", "if", "array", "record", "object", "entries", "get", "at", "map", "filter", "fold",
                   "call", "native.query", "native.invoke", "arithmetic", "integer", "compare", "and", "or", "not", "assert", "match", "rewrite",
                   "patch", "length", "keys", "normalize", "digest", "chunk.digest", "concat", "sort", "unique", "merge", "range", "identity", "random", "rational",
                   "linear.solve", "linear.assign", "numeric.sum", "numeric.compare-sums", "numeric.bound-motion-curve", "signal.fit-acoustics", "signal.fit-room-decay", "signal.gesture-trajectory", "signal.fit-gesture-targets", "geometry.ray-query", "geometry.same-planar-material", "geometry.planar-ray-weights", "geometry.fit-affine", "geometry.fit-camera", "geometry.estimate-camera", "geometry.fit-surface", "geometry.prepare-surface", "geometry.verify-export", "geometry.verify-radial-interfaces", "geometry.bind-radial-hinges", "geometry.fit-skin", "geometry.verify-skin", "geometry.isolate-element", "media.verify-independent-element-plate", "geometry.observe-independent-element-links", "media.splice-animation", "media.observe-plate-contours", "media.verify-plate-coverage", "geometry.verify-spatial-edit", "geometry.complete-character-surface", "geometry.infer-character-hull", "geometry.measure-character-metric-appearance", "geometry.extract-character-metric-equipment", "geometry.bind-character-element-rig",
                   "geometry.bind-character-metric-rig", "geometry.combine-character-metric-body", "geometry.verify-character-metric-preview",
                   "geometry.evaluate-character-reflectance", "geometry.compare-character-hulls", "geometry.triangulate-character-landmarks", "geometry.observe-stereo-motion-hinge", "geometry.scope-surface-edit", "geometry.bind-render-trajectory", "geometry.prepare-retained-surface", "geometry.construct-axis-assembly", "geometry.edit-original-glb", "geometry.prepare-style-cage", "geometry.apply-style-cage", "geometry.assemble-attached-material", "geometry.reconstruct-solid", "geometry.assemble-depth-task", "geometry.plan-depth-surface", "geometry.observe-reopened-depth-color", "geometry.recover-depth-bearing", "geometry.recover-depth-color", "geometry.acquire-volume-absorption", "geometry.acquire-volume-affine", "geometry.acquire-thin-sheet", "geometry.acquire-uv-conductor", "geometry.acquire-ideal-mirror", "geometry.acquire-dielectric-slab", "geometry.acquire-participating-medium", "geometry.prepare-metered-clip-lighting", "geometry.depth-features", "geometry.projected-footprint", "group", "iterate", "attempt",
                   "bytes.sha256", "bytes.length", "bytes.concat", "text.length", "text.chars", "text.slice", "text.byte-length", "text.realize-grammar", "text.acquire-grammar", "text.acquire-morphology", "text.apply-morphology"}
        stack = [program["body"], *[function["body"] for function in program.get("functions", {}).values()]]
        while stack:
            value = stack.pop()
            if not isinstance(value, dict):
                continue
            if "op" in value:
                if value["op"] not in allowed:
                    fail("invalid_owned_program", "Native operation contains an unknown generic instruction", operation=value["op"])
                if value["op"] == "const":
                    continue
            for child in value.values():
                if isinstance(child, dict):
                    stack.append(child)
                elif isinstance(child, list):
                    stack.extend(item for item in child if isinstance(item, dict))
    elif program.get("schema") == "asterion.mechanics/1":
        if program.get("numericPolicy") != "strict-reference-v1" or program.get("operation") not in ("constrained-step", "periodic-cycle", "expression-gradient", "observe-path",
                "observe-original-algebraic-coulomb-branches"):
            fail("invalid_owned_program", "Native mechanics has no supported actual numerical operation")
        for field in ("maximumExpressionNodes", "maximumExpressionDepth"):
            if type(program.get(field)) is not int or program[field] <= 0:
                fail("invalid_owned_program", "Native mechanical expression evaluation needs its actual bounded policy", field=field)
        if program["operation"] not in ("expression-gradient","observe-path"):
            if type(program.get("maximumIterations")) is not int or program["maximumIterations"] <= 0 or finite(program["residualTolerance"]) <= 0:
                fail("invalid_owned_program", "Native constrained mechanics needs explicit residual/iteration bounds")
        if program["operation"] == "periodic-cycle":
            from .knowledge_motion import mechanics_program
            mechanics_program(program)
        if program["operation"] == "observe-path":
            continuous=program.get("continuous",{})
            if (type(continuous.get("maximumIntervals")) is not int or continuous["maximumIntervals"]<=0
                    or type(continuous.get("maximumDepth")) is not int or not 1<=continuous["maximumDepth"]<=53
                    or not 0<finite(continuous["minimumParameterWidth"])<=1 or finite(continuous["scaledTolerance"])<0):
                fail("invalid_owned_program","Actual path/flow/event observation needs bounded complete interval enclosures")
    elif program.get("version") == 1 and program.get("origin") == "asterion-developed":
        if not program.get("nodes") or not program.get("outputs"):
            fail("invalid_owned_program", "Learned native program has no actual topology")
        for parameter in program.get("parameters", {}).values():
            if not parameter.get("chunks") or any(chunk["chunk"] not in allowed_references for chunk in parameter["chunks"]):
                fail("unacquired", "Knowledge learned closure lacks its actual owned parameter chunks")
    else:
        fail("invalid_owned_program", "Unknown native operator representation")


def native_candidate_schema(derivative, *, maximum_nodes=65536, maximum_items=65536, maximum_string_bytes=1 << 20):
    """Finite grammar for lossless native values emitted by the owned creator.

    A flat typed table avoids exponentially expanded recursive decoding grammars.
    It is only a serialization of the candidate's actual native structures, never
    a common learned latent or a replacement for independently owned media.
    Limits are invocation resources and may be raised by an authorized host.
    """
    if derivative not in KNOWLEDGE or min(maximum_nodes, maximum_items, maximum_string_bytes) <= 0:
        fail("invalid_schema", "Knowledge decoding requires a known derivative and positive resource bounds")
    index = {"type": "integer", "minimum": 0, "maximum": maximum_nodes - 1}
    string = {"type": "string", "maxLength": maximum_string_bytes}
    def object_(**fields):
        return {"type": "object", "properties": fields}
    def node(kind, **fields):
        return object_(id=index, kind={"const": kind}, **fields)
    nodes = [node("null"), node("boolean", value={"type": "boolean"}),
             node("integer", value={"type": "integer"}), node("number", value={"type": "number"}),
             node("string", value=string),
             node("array", items={"type": "array", "maxItems": maximum_items, "items": index}),
             node("object", entries={"type": "array", "maxItems": maximum_items,
                                     "items": object_(key=string, value=index)})]
    return object_(derivative={"const": derivative}, root=index,
                   nodes={"type": "array", "minItems": 1, "maxItems": maximum_nodes, "items": {"oneOf": nodes}})


def encode_native_candidate(candidate, budget, *, maximum_depth=256):
    """Create a paired-training target from actual authorized native knowledge."""
    nodes, active = [], set()
    def visit(value, depth):
        if depth > maximum_depth:
            fail("resource_exhausted", "Native target exceeds its declared structural depth")
        budget.charge(work=1)
        identity = len(nodes)
        node = {"id": identity}
        nodes.append(node)
        if value is None:
            node["kind"] = "null"
        elif type(value) is bool:
            node.update(kind="boolean", value=value)
        elif type(value) is int:
            node.update(kind="integer", value=value)
        elif type(value) is float:
            node.update(kind="number", value=finite(value))
        elif isinstance(value, str):
            node.update(kind="string", value=value)
        elif isinstance(value, (list, dict)):
            pointer = id(value)
            if pointer in active:
                fail("invalid_native_value", "A cyclic in-memory value has no finite canonical JSON projection")
            active.add(pointer)
            if isinstance(value, list):
                node.update(kind="array", items=[visit(child, depth + 1) for child in value])
            else:
                if any(not isinstance(key, str) for key in value):
                    fail("invalid_native_value", "Native object keys must be exact strings")
                node.update(kind="object", entries=[{"key": key, "value": visit(value[key], depth + 1)} for key in sorted(value)])
            active.remove(pointer)
        else:
            fail("invalid_native_value", "Native training target contains an unserializable value")
        return identity
    root = visit(candidate, 0)
    result = {"derivative": candidate["derivative"], "root": root, "nodes": nodes}
    budget.charge(output=len(canonical(result)))
    return result


def decode_native_candidate(encoded, budget, *, maximum_depth=256):
    """Reconstruct the exact native value, rejecting cycles and hidden extras."""
    if encoded.get("derivative") not in KNOWLEDGE or not isinstance(encoded.get("nodes"), list):
        fail("invalid_acquisition", "Owned candidate lacks its typed native decoding envelope")
    nodes = {}
    for row in encoded["nodes"]:
        identity = row.get("id")
        if type(identity) is not int or identity < 0 or identity in nodes:
            fail("duplicate_identity", "Decoded native value node has an invalid or repeated identity")
        nodes[identity] = row
    root = encoded.get("root")
    if root not in nodes:
        fail("unbound_native_value", "Decoded native root is absent")
    incoming = {identity: 0 for identity in nodes}
    for row in nodes.values():
        references = row.get("items", ()) if row.get("kind") == "array" else [entry["value"] for entry in row.get("entries", ())] if row.get("kind") == "object" else ()
        for identity in references:
            if type(identity) is not int or identity not in nodes:
                fail("unbound_native_value", "Decoded native value has an absent child")
            incoming[identity] += 1
    if incoming[root] != 0 or any(count != 1 for identity, count in incoming.items() if identity != root):
        fail("invalid_native_value", "Native decoding envelope must be one finite tree; semantic graph edges use their actual native IDs")
    decoded, visiting = {}, set()
    stack = [(root, 0, False)]
    while stack:
        identity, depth, finishing = stack.pop()
        budget.charge(work=1)
        if depth > maximum_depth:
            fail("resource_exhausted", "Decoded native candidate exceeds declared structural depth")
        row, kind = nodes[identity], nodes[identity].get("kind")
        if not finishing:
            if identity in visiting:
                fail("invalid_native_value", "Decoded native value has a structural cycle")
            visiting.add(identity)
            stack.append((identity, depth, True))
            references = row.get("items", ()) if kind == "array" else [entry["value"] for entry in row.get("entries", ())] if kind == "object" else ()
            stack.extend((child, depth + 1, False) for child in reversed(references))
            continue
        if kind == "null":
            value = None
        elif kind == "boolean" and type(row.get("value")) is bool:
            value = row["value"]
        elif kind == "integer" and type(row.get("value")) is int:
            value = row["value"]
        elif kind == "number":
            value = finite(row["value"])
        elif kind == "string" and isinstance(row.get("value"), str):
            value = row["value"]
        elif kind == "array":
            value = [decoded[child] for child in row["items"]]
        elif kind == "object":
            value = {}
            for entry in row["entries"]:
                if not isinstance(entry["key"], str) or entry["key"] in value:
                    fail("duplicate_identity", "Decoded native object has duplicate or invalid keys")
                value[entry["key"]] = decoded[entry["value"]]
        else:
            fail("invalid_native_value", "Decoded native value kind does not match its actual payload")
        decoded[identity] = value
        visiting.remove(identity)
    if len(decoded) != len(nodes):
        fail("invalid_native_value", "Decoded candidate contains unreachable structural records")
    candidate = decoded[root]
    if not isinstance(candidate, dict) or candidate.get("derivative") != encoded["derivative"]:
        fail("invalid_acquisition", "Native candidate derivative differs from its owned decoding contract")
    budget.charge(output=len(canonical(candidate)))
    return candidate


def validate_native_candidate(request, value, context):
    """Validate actual typed source construction obligations before assembly.

    This admission is a candidate construction check. Evidence-grounded domain
    quality, rendered usability and learned competence remain independent E09
    verifier obligations after the actual native artifact has been constructed.
    """
    try:
        candidate = decode_native_candidate(value, context.budget) if "nodes" in value and "root" in value else deepcopy(value)
        if candidate.get("derivative") != request["derivative"] or not isinstance(candidate.get("knowledge"), dict):
            fail("invalid_acquisition", "Knowledge proposal is outside the exact requested derivative")
        knowledge = candidate["knowledge"]
        roots = {record["root"] for record in request["evidence"]}
        for assertion in candidate.get("assertions", ()):
            if assertion.get("status") not in ("supported", "authored", "unknown", "conflicted", "inapplicable"):
                fail("invalid_epistemic_state", "Native proposal does not distinguish truth and unknown evidence")
            if assertion["status"] == "supported" and (not assertion.get("evidence") or not set(assertion["evidence"]) <= roots):
                fail("unsupported_canonical_fact", "Native proposal asserts support outside authorized evidence")
            if assertion["status"] == "authored" and request["mode"] != "original":
                fail("unsupported_canonical_fact", "Native reconstruction proposes invented canonical truth")
        profile = request["derivative"]
        if profile=="K06":
            knowledge.setdefault("loops",[])
            knowledge.setdefault("interactions",{})
            knowledge.setdefault("variation",{})
            knowledge.setdefault("retargeting",{})
            knowledge.setdefault("closure",{})
        required = {
            "K01": ("identity", "features", "graph", "voice", "correspondences", "detailRoles"),
            "K02": ("purpose", "rules", "controls", "taxonomy", "selectionPolicy", "differentiation", "invariants", "integration"),
            "K03": ("shared", "versions"),
            "K04": ("identity", "illustrations", "rules", "studies", "variation"),
            "K05": ("identity", "examples", "demonstrations", "eras", "studies", "variation"),
            "K06": ("identity", "drivers", "loops", "interactions", "variation", "retargeting", "closure"),
            "K07": ("families", "terms", "candidates"),
        }[profile]
        if profile == "K02":
            from .knowledge_methodology_direct import direct_methodology
            if direct_methodology(knowledge):
                knowledge.setdefault("differentiation", {})
        missing = [field for field in required if field not in knowledge]
        if missing:
            fail("incomplete_native_knowledge", "Native proposal omits binding domain construction paths", fields=missing)
        if profile == "K01":
            if knowledge["identity"].get("canonicalForm") != request["identity"] or not knowledge["features"] or not knowledge["detailRoles"]:
                fail("identity_scope", "Character proposal lacks its exact independent canonical form and native features")
            features = keyed(knowledge["features"])
            nodes = keyed(knowledge["graph"]["nodes"])
            for relation in keyed(knowledge["graph"]["relations"]).values():
                if not relation.get("type") or not relation.get("ports") or not set(relation["ports"].values()) <= set(nodes):
                    fail("unbound_character_graph", "Character relation does not bind actual typed native participants")
            if any(not feature.get("native") or not feature.get("role") for feature in features.values()):
                fail("unmaterialized_character", "Character features must carry actual native role knowledge")
            from .knowledge_voice import vocal_plan
            prior_evidence = request.get("objective", {}).get("retainedKnowledge", {}).get("evidenceRoots", ())
            knowledge["voice"] = vocal_plan(knowledge["voice"], request["identity"], roots | set(prior_evidence))
        elif profile == "K02":
            from .knowledge_written_methodology import bind_written_source, ordered_leaf_operations
            bind_written_source(knowledge, request["evidence"], budget=context.budget)
            validate_taxonomy(knowledge["taxonomy"])
            if "writtenPolicy" in knowledge:
                compile_methodology_validation(knowledge)
                ordered_leaf_operations(knowledge, keyed(knowledge["taxonomy"]["entries"]))
            for entry in keyed(knowledge["taxonomy"]["entries"]).values():
                if not entry.get("fragment") or not entry.get("constructionOperations"):
                    fail("unacquired_concept", "Methodology leaf is descriptive rather than operative native construction knowledge")
            for rule in keyed(knowledge["rules"]).values():
                if len(rule.get("jointConcepts", ())) > 1 and not rule.get("nonfactorizationEvidence"):
                    fail("unsupported_higher_order_claim", "Joint Methodology production lacks its actual coupled structural witness")
            compile_selection(knowledge)
            compile_controls(knowledge["controls"])
            compile_methodology_population(knowledge)
        elif profile == "K03":
            resolve_theme(knowledge)
            for version in keyed(knowledge["versions"]).values():
                if not version.get("identity") or not version.get("representations"):
                    fail("incomplete_theme", "Every Theme version needs complete identity and actual representations")
        elif profile == "K04":
            from .knowledge_style_evidence import proposed_style_bindings
            compile_style(knowledge, operation_bindings=proposed_style_bindings(candidate,
                retained_catalog=request.get("objective", {}).get("retainedKnowledge")))
        elif profile == "K05":
            if not knowledge.get("scoreObservations"):
                compile_artist(knowledge)
        elif profile == "K06":
            if not (knowledge["loops"] or knowledge.get("sequences")):
                fail("incomplete_motion", "Motion needs an actual representative sequence or cycle")
            if not any(driver.get("observations") for driver in keyed(knowledge["drivers"]).values()):
                compile_motion(knowledge)
        else:
            taxonomy_order(knowledge)
            families, terms = keyed(knowledge["families"]), keyed(knowledge["terms"])
            for identity, term in terms.items():
                if term.get("canonicalID", identity) != identity or term["family"] not in families:
                    fail("invalid_canonical_term", "Native taxonomy changes original code authority")
            for item in keyed(knowledge["candidates"]).values():
                if item.get("comparisonSource") == "sheet":
                    fail("discontinued_authority", "Identification knowledge must compare independent Character files")
        context.budget.charge(work=len(canonical(candidate)))
        return {"complete": True, "operational_native_state": candidate,
                "admission": "native-construction-candidate", "independentQualityAcceptance": "required"}
    except OwnedFault as failure:
        if failure.code in ("resource_exhausted", "cancelled", "resumable_pause"):
            raise
        return {"complete": False, "code": failure.code, "reason": str(failure), "details": failure.details}
    except (KeyError, TypeError, ValueError, IndexError) as failure:
        return {"complete": False, "code": "invalid_native_candidate", "reason": str(failure)}


class E09KnowledgeAcquirer:
    """Bind the actual owned E09 inference path to bounded native record schemas."""
    def __init__(self, bundle, tokenizer, policy, schemas=None, validator=None, *, decode_limits=None, model_catalog=None):
        self.bundle, self.tokenizer, self.policy = bundle, tokenizer, policy
        self.schemas = dict(schemas) if schemas is not None else {derivative: native_candidate_schema(derivative, **(decode_limits or {})) for derivative in sorted(KNOWLEDGE)}
        self.validator = validator or validate_native_candidate
        self.model_catalog = model_catalog

    def __call__(self, item, evidence, context, budget):
        if item.derivative not in self.schemas:
            fail("unavailable_contract", "The owned acquirer lacks this derivative's native decoding contract", derivative=item.derivative)
        if any(record.get("native") is None and "text" not in record for record in evidence):
            fail("unobserved_knowledge_source", "Ordinary native reconstruction needs actual owned observations of its original media before knowledge induction")
        request = {"derivative": item.derivative, "identity": item.identity, "mode": item.mode,
                   "evidence": evidence, "objective": dict(item.objective), "seed": item.seed,
                   "model_catalog": self.model_catalog(item, budget) if self.model_catalog is not None else None}
        from .owned.resolver import infer_knowledge
        result = infer_knowledge(self.bundle, context, request, self.schemas[item.derivative], self.tokenizer,
                                 self.policy, native_validator=self.validator)
        return result["operational_native_state"]


class KnowledgeProvider:
    """Construct an independent K01–K07 native file through ordinary E09 work."""
    def __init__(self, derivative, evidence_resolver, *, acquirer=None, namespace_resolver=None, representation_producers=None,
                 resolver=None, representation_resolver=None, model_resolver=None, evidence_observer=None, vocal_acquirer=None):
        if derivative not in KNOWLEDGE:
            fail("invalid_provider", "Unknown Knowledge derivative")
        self.derivative, self.evidence_resolver = derivative, evidence_resolver
        self.acquirer = acquirer
        self.namespace_resolver = namespace_resolver or (lambda item: item.objective["namespace"])
        self.representation_producers = dict(representation_producers or {})
        self.resolver = resolver
        self.representation_resolver = representation_resolver
        self.model_resolver = model_resolver
        self.evidence_observer = evidence_observer
        self.vocal_acquirer = vocal_acquirer

    def _checked_representation(self, descriptor, item, context, budget, *, retained=None):
        descriptor = deepcopy(descriptor)
        if "retainedObject" in descriptor:
            if retained is None:
                fail("unavailable_retained_knowledge", "A retained representation selector is not a native source capability")
            return retained.descriptor(descriptor)
        if not descriptor.get("path"):
            return descriptor
        # A model-produced string is never filesystem authority. Native producer
        # handles may be resolved by a separately scoped host capability; otherwise
        # only an exact already-authorized evidence manifest path is accepted.
        if self.representation_resolver is not None:
            return self.representation_resolver(descriptor, item, context, budget)
        manifests = getattr(self.evidence_resolver, "manifests", {})
        resolved = Path(descriptor["path"]).resolve()
        for root in item.evidence_roots:
            manifest = manifests.get(root)
            if manifest and Path(manifest["path"]).resolve() == resolved and manifest["sha256"] == descriptor.get("sha256"):
                self.evidence_resolver.authorize(item.grant, manifest, "knowledge-construction")
                if manifest["bytes"] != descriptor.get("bytes"):
                    fail("corrupt_representation", "Authorized representation extent changed")
                return descriptor
        fail("permission_denied", "A representation path has no explicit evidence or native resource capability")

    def _proposal(self, item, evidence, context, budget):
        candidates = [record["native"] for record in evidence if record.get("role") != "methodology-comparative-practice"
                      and record.get("native", {}).get("derivative") == item.derivative]
        if "native_knowledge" in item.objective:
            if item.mode != "original":
                fail("unsupported_canonical_fact", "Reconstruction cannot treat an objective as canonical source evidence")
            candidates.append(item.objective["native_knowledge"])
        unique = {digest(candidate): candidate for candidate in candidates}
        if len(unique) == 1:
            proposal = deepcopy(next(iter(unique.values())))
        elif self.acquirer is not None:
            proposal = self.acquirer(item, evidence, context, budget)
        else:
            fail("unavailable_dependency", "Knowledge construction needs an acquired owned E09 native reasoning closure",
                 derivative=item.derivative, source_alternatives=len(unique))
        if item.derivative == "K04" and item.objective.get("counterexamples"):
            from .knowledge_style_evidence import correction_scope
            corrected = correction_scope(proposal, item.objective["counterexamples"], evidence,
                item.objective.get("previous_native_state"), budget)
            if corrected is not None:
                proposal = corrected
            elif len(unique) == 1:
                # The old source proposal alone cannot correct a reproduced
                # failure. Let the actual owned Creator reconstruct from the
                # new independent evidence and its retained native predecessor.
                if self.acquirer is None:
                    fail("unacquired_style_correction", "Structural Style correction requires the actual owned reconstruction mechanism or independently bound numerical correction evidence")
                proposal = self.acquirer(item, evidence, context, budget)
        elif item.objective.get("counterexamples") and len(unique) == 1:
            if self.acquirer is None:
                fail("unacquired_knowledge_correction", "An independently reproduced failure requires actual owned reconstruction from the counterexample and retained native state")
            proposal = self.acquirer(item, evidence, context, budget)
        if proposal.get("derivative") != item.derivative or not isinstance(proposal.get("knowledge"), dict):
            fail("invalid_acquisition", "Owned inference did not produce the requested actual native domain state")
        actual_roots = set(item.evidence_roots)
        for assertion in proposal.get("assertions", ()):
            status = assertion.get("status")
            if status not in ("supported", "authored", "unknown", "conflicted", "inapplicable"):
                fail("invalid_epistemic_state", "Knowledge assertion has no honest support state")
            if status == "supported" and (not assertion.get("evidence") or not set(assertion["evidence"]) <= actual_roots):
                fail("unsupported_canonical_fact", "An assertion claims evidence outside this construction's pinned sources")
            if status == "authored" and item.mode != "original":
                fail("unsupported_canonical_fact", "An original invention cannot silently become reconstruction truth")
        return proposal

    def _represent(self, label, descriptors, item, knowledge, context, budget, *, retained=None):
        if label in descriptors:
            return self._checked_representation(descriptors[label], item, context, budget, retained=retained)
        binding = self.representation_producers.get(label) or self.representation_producers.get(label.split("/")[0])
        if binding is None:
            fail("unavailable_dependency", "A required independent native representation has no bound owned producer", representation=label)
        contract = binding["contract"]
        request = {"identity": item.identity, "role": label, "knowledge": knowledge, "seed": item.seed,
                   "mode": item.mode, "protected": item.objective.get("protected", {}), "evidence": list(item.evidence_roots)}
        outputs = context.invoke(contract, {binding.get("input_role", "request"): request})
        result = outputs[binding.get("output_role", "representation")]
        if not isinstance(result, dict) or not any(key in result for key in ("native", "path", "bytesData", "observedMedia", "retainedObject")):
            fail("unmaterialized_representation", "Owned producer returned no actual native representation", representation=label)
        result = self._checked_representation(result, item, context, budget, retained=retained)
        descriptors[label] = result
        return result

    def _owned_programs(self, assembly, proposal):
        for blob in proposal.get("owned_blobs", ()):
            raw = bytes(blob["bytes"])
            if sha256(raw).hexdigest() != blob["sha256"]:
                fail("corrupt_closure", "Acquired Knowledge program/parameter chunk changed")
            reference = assembly.bytes(raw, kind=blob.get("kind", 6))
            if blob.get("nativeChunk") and reference["chunk"] != blob["nativeChunk"]:
                fail("corrupt_closure", "Acquired native chunk identity differs from actual bytes")
        for specification in proposal.get("programs", ()):
            _validate_program(specification["program"], assembly.owned_roots)
            assembly.program(specification["name"], specification["program"], specification["contract"],
                             dependencies=specification.get("dependencies", ()), effects=specification.get("effects", ()),
                             creative=specification.get("mode") == "creative")

    def _owned_models(self, assembly, proposal, item, context, budget):
        for requested in proposal.get("owned_models", ()):
            if self.model_resolver is None:
                fail("unavailable_dependency", "Knowledge model acquisition requires the actual authorized immutable model registry")
            descriptor = self.model_resolver(requested, item, context, budget)
            for entry in descriptor["entries"]:
                name = entry["operation"]
                if assembly.has_operation(name):
                    fail("identity_collision", "Two acquired Knowledge closures declare the same native operation", operation=name)
                identity = assembly.identity("mechanism/" + name)
                if entry.get("identity", identity) != identity:
                    fail("foreign_identity", "Acquired Knowledge operation attempts to replace an independent mechanism identity")
                entry["identity"] = identity
                assembly.pending_operations[name] = identity
                adapter = entry.get("native_adapter")
                if adapter is not None:
                    if entry["entry"] != "sequence.decode" or not entry.get("encode_context", True) or set(entry["contract"]["inputs"]) != {"captured_context"}:
                        fail("incompatible_native_adapter", "Native Knowledge adapter must invoke the actual captured-context decoder entry")
                    if entry.get("schema", {}).get("properties", {}).get("derivative", {}).get("const") != item.derivative:
                        fail("incompatible_native_adapter", "Native Knowledge decoder must retain its exact derivative-specific structured value grammar")
                    assembly.program(adapter["operation"], compile_native_model_adapter(identity, adapter), adapter["contract"],
                        creative=adapter.get("deterministic", False) is False)
            assembly.owned_models.append(descriptor)

    def _reconciliation(self, assembly, knowledge):
        if self.derivative == "K07":
            return
        specification = knowledge.get("nativeReconciliation")
        if not specification or not specification.get("validator"):
            fail("unacquired_reconciliation", "Human-facing Knowledge requires its actual owned native edit reconstruction and whole-file validator")
        rules = keyed(specification["rules"])
        required = {specification["validator"], *[rule[key] for rule in rules.values() for key in ("operation", "validator")]}
        if any(not assembly.has_operation(name) for name in required):
            fail("unacquired_reconciliation", "Canonical edits reference absent owned construction or verification intelligence",
                operations=sorted(name for name in required if not assembly.has_operation(name)))
        for rule in rules.values():
            for entry in [*rule.get("reads", ()), *rule.get("writes", ())]:
                label = entry["id"]
                entry["id"] = assembly.identities.get(label, label)
                if entry["id"] not in assembly.records[entry["table"]]:
                    fail("unavailable_reconciliation_target", "Canonical reconstruction refers to an absent actual native record", target=label)
            for declaration in rule.get("newRoles", {}).values():
                if declaration.get("table") not in assembly.records or not declaration.get("type"):
                    fail("unbound_native_identity", "Reconstruction allocation requires an actual native kind and type")
        specification["rules"] = rules
        fields = knowledge.get("editableFields", {})
        if not fields:
            fail("incomplete_native_interaction", "Human-facing Knowledge requires actual conversational modification fields")
        for name, field in fields.items():
            path = field["pointer"]
            matching = [identity for identity, rule in rules.items() if any(path == prefix or path.startswith(prefix + "/") or prefix.startswith(path + "/")
                for prefix in rule["triggerPaths"])]
            projected = any(path == binding["source"] or path.startswith(binding["source"] + "/") for binding in assembly.native_bindings)
            if not matching and not (field.get("projectionOnly") is True and projected):
                fail("unreconciled_native_field", "Editable native knowledge has no complete dependent reconstruction route", field=name)
            field["reconciliation"] = sorted(set([*field.get("reconciliation", ()), "knowledge.reconcile"]))
        # A file may declare observation-driven update laws alongside its
        # direct edit fields. The ordinary local runtime invokes these after
        # creation without a new File Creator. Bind actual native operations,
        # not host-proposed field names or invented learning closures.
        for name, declaration in knowledge.get("evolutionOperations", {}).items():
            operation = declaration.get("operation")
            if not operation or not assembly.has_operation(operation):
                fail("unacquired_evolution_law", "Knowledge evolution must name an actual owned native operation", law=name)
            contract = assembly.operation_contract(operation)
            if set(contract["inputs"]) != {"observations", "evidence"} or not {"changes", "observedEvidence", "receiverModified"} <= set(contract["outputs"]):
                fail("incompatible_evolution_law", "Knowledge evolution must return typed field updates bound to the exact observations", law=name)
        knowledge["nativeBindings"] = deepcopy(assembly.native_bindings)
        profile_id = assembly.identity("asterion.profile")
        operations = {name: assembly.operation(name) for name in required}
        assembly.program("knowledge.reconcile", compile_knowledge_reconciliation(assembly.namespace, DOMAIN[self.derivative], profile_id,
            assembly.native_bindings, specification, operations), ordinary_contract("knowledge", "reconcile", ["before", "candidate", "affected"],
            ["complete", "valid", "candidate", "witnesses", "constructionAuthority", "scope"]), dependencies=[profile_id])
        assembly.data["mandatoryReconciliation"] = sorted(set([*assembly.data.get("mandatoryReconciliation", ()), "knowledge.reconcile"]))
        # Every complete human-facing Knowledge has a baseline file-owned
        # correction law, independent of E09. It can act on verified typed
        # field observations, not infer arbitrary changes from a rating or an
        # unqualified production. Specialist learning laws may additionally
        # fit morphology, motion, voice and other measured domain mechanisms.
        confirmed = "knowledge.evolve.confirmed-corrections"
        if not assembly.has_operation(confirmed):
            assembly.program(confirmed, confirmed_knowledge_evolution_program(assembly.namespace),
                confirmed_knowledge_evolution_contract(), dependencies=[profile_id])
            knowledge.setdefault("evolutionOperations", {})["confirmed-corrections"] = confirmed_knowledge_evolution_declaration()
        measured = "knowledge.evolve.measured-domain"
        if not assembly.has_operation(measured):
            assembly.program(measured, measured_knowledge_evolution_program(self.derivative, profile_id),
                measured_knowledge_evolution_contract(), dependencies=[profile_id])
            knowledge.setdefault("evolutionOperations", {})["measured-domain"] = measured_knowledge_evolution_declaration(self.derivative)


    def construct(self, item, context, budget):
        if item.derivative != self.derivative:
            fail("invalid_provider", "Knowledge provider and WorkItem derivative differ")
        from .knowledge_retention import RetainedKnowledge
        retained = RetainedKnowledge.open(item, context, budget)
        if retained is not None:
            item = retained.work_item()
        evidence = self.evidence_resolver(item.evidence_roots, item.grant, budget)
        media_assets = {}
        if self.evidence_observer is not None:
            def source_authority(records):
                # The observer may append actual perception, never mutate the
                # resolver's path/rights or other exact source authority. Hash
                # before calling it so an in-place nested mutation cannot also
                # change the supposedly frozen comparison value.
                def fixed(record):
                    keys = ("sha256", "revision", "source", "rights", "rights_receipt", "path", "bytes", "mime", "provenance")
                    if record.get("role") == "methodology-comparative-practice":
                        keys += ("role", "partition", "native")
                    if record.get("role") == "written-methodology":
                        keys += ("role", "text")
                    return digest({key: record.get(key) for key in keys})
                return {record["root"]: fixed(record) for record in records}
            source_pins = source_authority(evidence)
            if len(source_pins) != len(evidence):
                fail("conflicting_evidence", "Knowledge construction source roots must be unique before actual perception")
            evidence, media_assets = self.evidence_observer(item, evidence, context, budget)
            if len(evidence) != len(source_pins) or source_authority(evidence) != source_pins:
                fail("stale_receipt", "Owned source perception changed the exact authorized construction evidence")
        proposal = self._proposal(item, evidence, context, budget)
        assembly = Assembly(item, budget, self.namespace_resolver(item), source_records=evidence, observed_media_assets=media_assets, retained=retained)
        if media_assets:
            assembly.data["observedMediaAssets"] = deepcopy(media_assets)
        assembly.uncertainty.extend(deepcopy(proposal.get("uncertainty", ())))
        assembly.uncertainty.extend({"assertion": row["id"], "state": row["status"], "evidence": row.get("evidence", [])}
                                    for row in proposal.get("assertions", ()) if row["status"] in ("unknown", "conflicted"))
        for record in evidence:
            assembly.object("evidence/" + record["root"], "evidence:source", {"pin": source_pin(record),
                "sha256": record["sha256"], "mime": record["mime"], "use": "construction-evidence"}, evidence=[record["root"]])
        for selected in proposal.get("retainedOperations", ()):
            if retained is None:
                fail("unavailable_retained_knowledge", "Retained intelligence requires the actual previous owned closure")
            retained.operation(assembly, selected)
        self._owned_programs(assembly, proposal)
        self._owned_models(assembly, proposal, item, context, budget)
        knowledge = deepcopy(proposal["knowledge"])
        knowledge["authority"] = item.authority
        descriptors = keyed(proposal.get("representations", {}))
        builder = getattr(self, "_" + DOMAIN[self.derivative])
        builder(assembly, knowledge, descriptors, item, evidence, context, budget)
        local_identities = knowledge.get("localIdentities", {})
        def bind_reference(value, field=None):
            if isinstance(value, list):
                return [bind_reference(child, field) for child in value]
            if isinstance(value, dict):
                return {key: bind_reference(child, key) for key, child in value.items()}
            if isinstance(value, str) and field in ("subject", "object", "feature", "target", "sourceObject"):
                return local_identities.get(value, value)
            return value
        for row in proposal.get("assertions", ()):
            bound = bind_reference(row)
            identity = assembly.record("assertions", "assertion/" + row["id"], row.get("type", "knowledge:assertion"), bound, evidence=row.get("evidence", ()))
            knowledge.setdefault("assertionObjects", []).append(identity)
        for row in proposal.get("relations", ()):
            bound = bind_reference(row)
            bound["ports"] = {role: local_identities.get(target, target) for role, target in row.get("ports", {}).items()}
            identity = assembly.record("relations", "relation/" + row["id"], row["type"], bound, evidence=row.get("evidence", ()))
            knowledge.setdefault("relationObjects", []).append(identity)
        if retained is not None:
            retained.reconciliation(assembly, knowledge)
        self._reconciliation(assembly, knowledge)
        assembly.data[DOMAIN[self.derivative]] = knowledge
        if retained is not None:
            retained.finish(assembly)
        native = assembly.finish()
        native["profile_id"] = assembly.identity("asterion.profile")
        if self.derivative != "K07":
            resolver = self.resolver(item, native, context) if callable(self.resolver) else deepcopy(self.resolver)
            if not resolver or not resolver.get("owned_model"):
                fail("unacquired", "Human-facing Knowledge requires its actual file-owned acquired request resolver", derivative=self.derivative)
            fields = {}
            for name, declaration in knowledge.get("editableFields", {}).items():
                pointer = declaration["pointer"]
                current = at_pointer(knowledge, pointer)
                if declaration["authority"] != item.authority:
                    fail("foreign_authority", "Conversational edit metadata crosses independent Knowledge authority", field=name)
                fields[name] = {**declaration, "kind": "objects", "id": native["profile_id"],
                    "pointer": "/payload/data/" + DOMAIN[self.derivative] + pointer, "current": current}
            resolver["catalog"] = {**resolver.get("catalog", {}), "namespace": native["namespace"],
                "records": {kind: [{"id": identity, "type": row["type"], "queryable": True} for identity, row in records.items()]
                            for kind, records in native["records"].items()}, "editable_fields": fields,
                "permitted_effects": sorted({effect for row in fields.values() for effect in row["effects"]}),
                "protected": item.objective.get("protected", {}), "retention": item.objective["retention"],
                "query_limit": item.objective.get("query_limit", 128), "max_query_depth": item.objective.get("max_query_depth", 8),
                "max_patch_changes": item.objective.get("max_patch_changes", 64),
                "traversal_roles": sorted({row["payload"].get("role", row["type"]) for row in native["records"]["relations"].values()}),
                "creative_operations": deepcopy(knowledge.get("creativeOperations", {}))}
            resolver["catalog"]["records"]["mechanisms"].extend({"id": identity, "type": "owned:learned-closure", "queryable": True}
                for identity in assembly.pending_operations.values())
            native["resolver"] = resolver
        return {"derivative": self.derivative, "native": native, "evidence": list(item.evidence_roots),
                "uncertainty": native["uncertainty"], "status": "constructed-native-candidate",
                "closureMaterializationRequired": bool(assembly.pending_operations),
                "admission": "requires-independent-complete-profile-and-quality-witnesses"}

    def repair(self, candidate, counterexamples, item, context, budget):
        if not counterexamples or any(not row.get("independently_reproduced") or not row.get("source_hash") for row in counterexamples):
            fail("unavailable_evidence", "Knowledge correction requires independently reproduced counterexamples")
        objective = {**item.objective, "counterexamples": deepcopy(counterexamples),
                     "identities": candidate["native"]["identities"], "previous_native_state": candidate["native"]["data"]}
        return self.construct(WorkItem(item.identity, item.derivative, item.mode, item.expected_revision,
            tuple(dict.fromkeys((*item.evidence_roots, *(row["source_hash"] for row in counterexamples)))),
            item.authority, item.grant, item.obligations, objective, item.seed), context, budget)

    def _character(self, assembly, character, descriptors, item, evidence, context, budget):
        identity = character["identity"]
        if identity.get("canonicalForm") != item.identity:
            fail("identity_scope", "Character construction must target one exact canonical identity/form")
        features = keyed(character["features"])
        feature_labels = {name: assembly.source_label("character/feature/", name) for name in features}
        feature_ids = {name: assembly.identity(label) for name, label in feature_labels.items()}
        def rebind_features(value, *, field=None):
            if isinstance(value, list):
                return [rebind_features(child, field=field) for child in value]
            if isinstance(value, dict):
                return {key: rebind_features(child, field=key) for key, child in value.items()}
            if isinstance(value, str) and field in ("feature", "featureId", "parentFeature", "anchorFeature", "protectedFeatures"):
                return feature_ids.get(value, value)
            return value
        for label in list(descriptors):
            descriptors[label] = rebind_features(descriptors[label])
        for name, feature in features.items():
            if not feature.get("role") or not feature.get("native"):
                fail("incomplete_character_feature", "Character feature lacks actual role-specific native knowledge", feature=name)
            assembly.object(feature_labels[name], "character:feature", {**feature, "canonicalLabel": feature_labels[name][len("character/feature/"):]},
                            evidence=feature.get("evidence", ()), binding="/features/" + pointer_segment(feature_ids[name]), preserve=["canonicalLabel"])
        character["features"] = {feature_ids[name]: {**feature, "id": feature_ids[name], "canonicalLabel": feature_labels[name][len("character/feature/"):]} for name, feature in features.items()}
        representations = {}
        retained = assembly.retained
        # A biography/identity enrichment is not a request to reconstruct the
        # already authored visual assets. Recover the exact prior canonical
        # model and independent illustration when the newly acquired evidence
        # is exclusively textual and the producer did not propose a replacement.
        # Existing visual corrections or new visual evidence follow the normal
        # producer route. The separate clinical representation is untouched.
        if retained is not None and not item.objective.get("counterexamples"):
            prior_roots = set(retained.manifest["evidenceRoots"])
            new_sources = [record for record in evidence if record["root"] not in prior_roots]
            textual = bool(new_sources) and all(
                isinstance(record.get("mime"), str) and record["mime"].startswith("text/")
                for record in new_sources)
            if textual:
                for label, role in (("model", "character.model"), ("canonical", "character.canonical")):
                    if label in descriptors:
                        continue
                    previous = retained.identities.get("character/" + label)
                    references = retained.body.get("content", {}).get(role)
                    if previous is not None and references in (previous, [previous]):
                        descriptors[label] = {"retainedObject": {
                            "namespace": retained.handle.namespace,
                            "revision": retained.handle.revision, "object": previous}}
        for label, role in (("model", "character.model"), ("canonical", "character.canonical"), ("clinical", "character.clinical")):
            descriptor = rebind_features(self._represent(label, descriptors, item, character, context, budget, retained=assembly.retained))
            if label != "model" and (not descriptor.get("palette") or not descriptor.get("legend")):
                fail("incomplete_illustration", "Every independent Character illustration requires its actual palette and legend", role=role)
            representations[label] = assembly.asset("character/" + label, descriptor, role=role)
            if label == "model" and (not assembly.records["objects"][representations[label]]["payload"].get("frame") or
                                      not assembly.records["objects"][representations[label]]["payload"].get("units")):
                fail("unscoped_Character_geometry", "The actual Character model must retain its authored coordinate frame and spatial units")
        if not character.get("detailRoles"):
            fail("incomplete_character", "Character native detail knowledge is absent")
        for name in character["detailRoles"]:
            descriptor = rebind_features(self._represent("detail/" + name, descriptors, item, character, context, budget, retained=assembly.retained))
            if not descriptor.get("palette") or not descriptor.get("legend"):
                fail("incomplete_illustration", "A Character detail plate lacks its native palette/legend", detail=name)
            representations["detail/" + name] = assembly.asset("character/detail/" + name, descriptor, role="character.details")
        for kind in ("clothing", "weapons", "equipment"):
            character[kind]=keyed(character.get(kind, {}))
            for name, asset in character[kind].items():
                from .knowledge_character_isolation import isolate_descriptor,remap_correspondences,retained_clothing_witness
                two = rebind_features(self._represent(f"{kind}/{name}/2d", descriptors, item, character, context, budget, retained=assembly.retained))
                three = rebind_features(self._represent(f"{kind}/{name}/3d", descriptors, item, character, context, budget, retained=assembly.retained))
                if not two.get("palette") or not two.get("legend"):
                    fail("incomplete_independent_asset", "Outfit/weapon/equipment must retain its actual independent 2D palette and legend")
                def materialize_element(descriptor, dimension):
                    label = f"{kind}/{name}/{dimension}"
                    if kind == "clothing" and "retainedObject" in descriptor:
                        # The previous K01 already owns the isolated native
                        # primitives and their local feature indices. Preserve
                        # those bytes and local locators across enrichment.
                        return descriptor, retained_clothing_witness(assembly.retained, descriptor,
                            asset.get("elementIdentity"), label, dimension, budget)
                    descriptor, witness = isolate_descriptor(descriptor, asset.get("elementIdentity"), label, budget)
                    remap_correspondences(character, label, witness)
                    return descriptor, witness
                two,two_isolation=materialize_element(two,"2d")
                three,three_isolation=materialize_element(three,"3d")
                asset["independentConsumption"]={"state":"actual-native-primitives-extracted","2d":two_isolation,"3d":three_isolation}
                two_id = assembly.asset(f"character/{kind}/{name}/2d", two)
                three_id = assembly.asset(f"character/{kind}/{name}/3d", three)
                asset["representations"] = {"2d": two_id, "3d": three_id}
                representations[f"{kind}/{name}/2d"] = two_id
                representations[f"{kind}/{name}/3d"] = three_id
                representations[f"{kind}/{name}"] = assembly.object(f"character/{kind}/{name}", "character:independent-asset", asset, role="character." + kind)
        from .knowledge_character_isolation import compile_element_consumption
        assembly.program("character.element",compile_element_consumption(assembly.identity("asterion.profile")),
            ordinary_contract("character","element",["element","dimension"],["native","source","bodyRequired","receiverTrainingRequired","canonicalMutation"]),
            dependencies=[assembly.identity("asterion.profile"),*[identity for name,identity in representations.items() if name.split("/")[0] in ("clothing","weapons","equipment")]])
        from .knowledge_voice import vocal_plan, attributed_sample, vocal_availability, compile_vocal_status
        from .knowledge_vocal_construction import acquire_character_voice
        vocal_evidence = set(item.evidence_roots) | (set(assembly.retained.manifest["evidenceRoots"]) if assembly.retained is not None else set())
        acquired_voice = acquire_character_voice(self, assembly, character["voice"], descriptors, item, evidence, context, budget)
        voice = vocal_plan(acquired_voice, item.identity, vocal_evidence)
        if assembly.has_operation("character.voice") or assembly.has_operation("character.voice.status"):
            fail("unbound_vocal_identity", "Public Character voice operations are bound only from its actual acquired identity and retained acquisition state")
        sample_objects, mechanism_objects = [], []
        assembly.content.setdefault("character.voice.samples", [])
        assembly.content.setdefault("character.voice.mechanisms", [])
        for name in voice["samples"]:
            descriptor = self._represent("voice/" + name, descriptors, item, character, context, budget, retained=assembly.retained)
            sample = assembly.asset("character/voice/" + name, descriptor, role="character.voice.samples")
            attributed_sample(assembly.records["objects"][sample]["payload"], item.identity,
                vocal_evidence if "retainedObject" in descriptor else item.evidence_roots)
            sample_objects.append(sample)
            representations["voice/" + name] = sample
        for name in voice["mechanisms"]:
            if not assembly.has_operation(name):
                fail("unacquired_voice", "Character lacks actual owned vocal mechanism", operation=name)
            mechanism = assembly.operation(name)
            mechanism_objects.append(mechanism)
            assembly.content["character.voice.mechanisms"].append(mechanism)
        identity_operation = voice.get("identityOperation")
        public_operation = None
        if identity_operation is not None:
            vocal_contract = assembly.operation_contract(identity_operation)
            if set(vocal_contract["inputs"]) != {"performance"} or set(vocal_contract["outputs"]) != {"vocalState"}:
                fail("incompatible_vocal_contract", "Character identity intelligence must consume native performance and return actual vocal state")
            expected = character_voice_contract()
            for direction, role in (("inputs", "performance"), ("outputs", "vocalState")):
                if any(vocal_contract[direction][role].get(field) != expected[direction][role].get(field)
                        for field in ("semantic_id", "native_type", "schema_revision", "shape", "unit", "frame", "orientation")):
                    fail("incompatible_vocal_contract", "The acquired identity's actual native role meanings differ from the Character vocal contract", role=role)
            assembly.program("character.voice", compile_character_voice(assembly.operation(identity_operation)), character_voice_contract(),
                dependencies=[assembly.operation(identity_operation)])
            public_operation = voice["publicOperation"] = assembly.operation("character.voice")
            mechanism_objects.append(public_operation)
            assembly.content["character.voice.mechanisms"].append(public_operation)
        voice["availability"] = vocal_availability(voice, sample_objects=sample_objects, mechanism_objects=mechanism_objects,
            public_operation=public_operation, evidence_roots=sorted(vocal_evidence))
        profile_id = assembly.identity("asterion.profile")
        voice["statusOperation"] = assembly.program("character.voice.status", compile_vocal_status(profile_id),
            ordinary_contract("character", "voice-status", [], ["availability"]), dependencies=[profile_id])
        if voice["availability"]["missingObligations"]:
            assembly.uncertainty.append({"scope": "character.voice", "canonicalIdentity": item.identity,
                "state": voice["availability"]["state"], "missingObligations": deepcopy(voice["availability"]["missingObligations"]),
                "evidenceScope": list(item.evidence_roots), "independentVocalAcceptance": "incomplete"})
        character["voice"] = voice
        identity["voice"] = voice
        identity["voiceStatus"] = voice["availability"]["summary"]
        identity["representations"] = representations
        assembly.object("character/identity", "character:identity", identity, role="character.identity", evidence=item.evidence_roots, binding="/identity")
        for edge in character["correspondences"]:
            if edge["representation"] not in representations and edge["representation"] not in representations.values():
                fail("unavailable_correspondence", "Character correspondence does not resolve an independent native representation")
            edge["representation"] = representations.get(edge["representation"], edge["representation"])
            edge["feature"] = feature_ids.get(edge["feature"], edge["feature"])
            if edge["feature"] not in character["features"] or not edge.get("locator") or not edge.get("evidence"):
                fail("unsupported_correspondence", "Character semantic link lacks actual feature locator and support")
            assembly.record("relations", "character/correspondence/" + digest(edge), "character:semantic-correspondence",
                {"ports": {"feature": edge["feature"], "representation": edge["representation"]},
                 "locator": edge["locator"], "frame": edge.get("frame"), "tolerance": edge.get("tolerance"),
                 "visibility": edge.get("visibility"), "scope": edge.get("scope")}, evidence=edge["evidence"])
        graph = character["graph"]
        nodes = keyed(graph["nodes"])
        graph_labels = {name: assembly.source_label("character/graph-node/", name) for name in nodes if name not in feature_ids}
        graph_ids = {name: feature_ids[name] if name in feature_ids else assembly.identity(graph_labels[name]) for name in nodes}
        graph_nodes = {}
        for name, node in nodes.items():
            canonical_label = feature_labels[name][len("character/feature/"):] if name in feature_ids else graph_labels[name][len("character/graph-node/"):]
            bound = {**rebind_features(node), "id": graph_ids[name], "canonicalLabel": canonical_label}
            if name not in feature_ids:
                assembly.object(graph_labels[name], node.get("type", "character:native-node"), bound,
                                evidence=node.get("evidence", ()))
            graph_nodes[graph_ids[name]] = bound
        graph_relations = {}
        for name, relation in keyed(graph["relations"]).items():
            if any(target not in graph_ids for target in relation["ports"].values()):
                fail("unbound_character_graph", "Character graph relation has an absent native participant", relation=name)
            bound = {**relation, "ports": {role: graph_ids[target] for role, target in relation["ports"].items()}}
            relation_id = assembly.record("relations", assembly.source_label("character/graph-relation/", name),
                relation["type"], bound, evidence=relation.get("evidence", ()))
            graph_relations[relation_id] = {**bound, "id": relation_id}
        graph["nodes"], graph["relations"] = graph_nodes, graph_relations
        character["localIdentities"] = {**{feature_labels[name][len("character/feature/"):]: identity for name, identity in feature_ids.items()},
            **{graph_labels[name][len("character/graph-node/"):]: graph_ids[name] for name in graph_labels},
            **feature_ids, **graph_ids, **representations}
        character["representations"] = representations
        articulation = character["articulation"]
        if not 0 <= finite(articulation["quaternionLinearThreshold"]) < 1 or finite(articulation["barycentricSumTolerance"]) < 0:
            fail("invalid_Character_numeric_policy", "Character articulation requires explicit finite native interpolation/correspondence tolerances")
        articulation["rules"] = keyed(articulation["rules"])
        for rule_id, rule in articulation["rules"].items():
            representation = rule["representation"]
            if representation not in representations and representation not in representations.values():
                fail("unbound_Character_articulation", "An intrinsic articulation rule references no actual independently retained representation", rule=rule_id)
            rule["representation"] = representations.get(representation, representation)
            if rule.get("kind") == "feature-distance":
                for side in ("left", "right"):
                    rule[side] = feature_ids.get(rule[side], rule[side])
            if rule["authority"] != assembly.namespace:
                fail("foreign_Character_articulation", "Intrinsic Character articulation cannot assert another file's canonical authority", rule=rule_id)
        if character.get("nativeShape"):
            from .knowledge_character import compile_shape_reconstruction, compile_shape_verification, validate_shape_models
            shape = character["nativeShape"]
            shape["models"] = keyed(shape["models"])
            native_reads, native_writes, triggers = [], [], set()
            for name, model in shape["models"].items():
                representation = representations.get(model["representation"], model["representation"])
                if representation not in representations.values():
                    fail("unbound_native_shape", "The shape model must address an actual independent Character representation", model=name)
                target = assembly.records["objects"][representation]
                if target["payload"].get("resource") or not target["payload"].get("vertices") or not target["payload"].get("faces"):
                    fail("incompatible_native_shape", "A buffer shape model requires retained editable native geometry; resource-backed geometry needs its actual separate reconstruction route", model=name)
                base_native = model.pop("baseNative", None)
                if base_native is None and assembly.retained is not None:
                    previous = assembly.retained.body["data"]["character"].get("nativeShape", {}).get("models", {}).get(name, {})
                    if model.get("baseObject") and model.get("baseObject") == previous.get("baseObject"):
                        base_native = assembly.retained.read("objects", model["baseObject"])["payload"]
                if not isinstance(base_native, dict) or not base_native.get("vertices") or not base_native.get("faces") or base_native.get("resource"):
                    fail("unacquired_native_shape", "An editable shape requires its actual acquired native reference buffers", model=name)
                base = {**deepcopy(target["payload"]), **deepcopy(base_native)}
                if base["faces"] != target["payload"]["faces"] or len(base["vertices"]) != len(target["payload"]["vertices"]):
                    fail("incompatible_shape_topology", "A native corrective basis must preserve its actual independently represented topology", model=name)
                model["representation"] = representation
                model["baseObject"] = assembly.object("character/shape/" + name + "/base", target["type"], base, evidence=model["evidence"])
                model["controls"] = keyed(model["controls"])
                for control in model["controls"].values():
                    path = control["path"].split("/")
                    if len(path) > 2 and path[1] == "features":
                        local = path[2].replace("~1", "/").replace("~0", "~")
                        path[2] = pointer_segment(feature_ids.get(local, local))
                        control["path"] = "/".join(path)
                    triggers.add(control["path"])
                native_reads.extend([{"table": "objects", "id": model["baseObject"]}, {"table": "objects", "id": representation}])
                native_writes.append({"table": "objects", "id": representation})
            validate_shape_models(shape)
            assembly.program("character.shape.reconstruct", compile_shape_reconstruction(assembly.namespace, shape, articulation),
                ordinary_contract("character", "shape-reconstruct", ["before", "candidate", "records", "affected", "allocated", "seed"],
                    ["knowledge", "records", "chunks", "witnesses", "uncertainty"]), dependencies=[row["id"] for row in native_reads])
            assembly.program("character.shape.verify", compile_shape_verification(assembly.namespace, shape, articulation),
                ordinary_contract("character", "shape-verify", ["before", "candidate", "knowledge", "affected", "witnesses"],
                    ["complete", "valid", "checks", "scope", "empiricalIdentityAccepted"]), dependencies=[row["id"] for row in native_reads])
            specification = character.get("nativeReconciliation")
            if not specification or not specification.get("validator"):
                fail("unacquired_reconciliation", "Native mesh reconstruction does not replace the independently owned whole-Character validator")
            specification["rules"] = keyed(specification["rules"])
            rule_name = "native-buffer-shape"
            rule = {"triggerPaths": sorted(triggers), "operation": "character.shape.reconstruct", "validator": "character.shape.verify",
                "reads": native_reads, "writes": native_writes, "dependencies": []}
            if rule_name in specification["rules"] and specification["rules"][rule_name] != rule:
                fail("native_reconciliation_collision", "The acquired reconciliation graph already assigns a different native shape rule")
            specification["rules"][rule_name] = rule
        from .knowledge_character_marking import install_attachment_charts
        install_attachment_charts(assembly, character, representations, feature_ids, vocal_evidence)
        from .knowledge_character_studies import install_studies
        install_studies(assembly, character, representations, feature_ids, vocal_evidence)
        from .knowledge_character_plate_fit import install_plate_fit
        install_plate_fit(assembly, character, vocal_evidence, representations, feature_ids)
        from .knowledge_character_surface_completion import install_surface_completion
        install_surface_completion(assembly, character, vocal_evidence)
        from .knowledge_character_metric_surface import install_metric_surface
        install_metric_surface(assembly, character, vocal_evidence)
        from .knowledge_character_hull import install_silhouette_hull
        install_silhouette_hull(assembly, character, vocal_evidence)
        from .knowledge_character_triangulation import install_metric_triangulation
        install_metric_triangulation(assembly, character, vocal_evidence)
        profile_id = assembly.identity("asterion.profile")
        semantic_observation=(character.get("nativeSilhouetteHull") or {}).get("editableSemanticSurface") or {}
        registered_study_reader=None
        required_correspondence_sources=[profile_id,*representations.values()]
        if semantic_observation.get("independentStudyViews") is not None:
            from .knowledge_character_semantic_publication import READ
            target_roles=sorted({pair[side]["studySource"]["object"] for pair in
                semantic_observation["independentStudyViews"]["pairs"].values() for side in ("fit","heldout")})
            registered_study_reader=(assembly.namespace,assembly.operation(READ),target_roles)
            required_correspondence_sources.append({"table":"mechanisms","id":registered_study_reader[1]})
        assembly.program("character.correspondence",
                         compile_correspondence(character,profile_id,retained_study_reader=registered_study_reader),
                         ordinary_contract("character", "correspondence", ["feature", "representation"],
                             ["feature", "correspondences", "receiverModified", "authority"], nullable=["representation"]),
                         dependencies=required_correspondence_sources)
        completion = None
        if character.get("occlusionCompletion") is not None:
            from .knowledge_character_occlusion import prepare_completion
            completion = prepare_completion(character["occlusionCompletion"], character["features"],
                feature_ids, vocal_evidence, budget)
        assembly.program("character.fit", compile_character_fit(completion), ordinary_contract("character", "fit",
            ["observations", "iterations", "tolerance", "robustThreshold"], ["features", "scope", "canonicalMutation", "hiddenFeaturesInferred"]))
        assembly.program("character.deform", compile_character_deform(profile_id, articulation), ordinary_contract("character", "deform",
            ["mesh", "transforms", "frame"], ["mesh", "native", "anchors", "scope", "receiverModified"]), dependencies=[profile_id, *representations.values()])
        decoder = "character.geometry.decode-glb"
        assembly.program(decoder, {"schema": "asterion.codec/1", "format": "glb"}, ordinary_contract("character", "decode-glb", ["bytes"],
            ["parts", "nodes", "skins", "animations", "images", "document", "nativeBytes", "sourceSha256"]), kernel="media.decode")
        assembly.program("character.geometry", compile_character_geometry(assembly.namespace, assembly.operation(decoder)),
            ordinary_contract("character", "geometry", ["mesh"], ["mesh", "native", "semanticBindings", "source", "canonicalMutation"]), dependencies=representations.values())
        from .knowledge_geometry import compile_character_pose
        assembly.program("character.pose-glb", compile_character_pose(profile_id, assembly.operation("character.geometry"), articulation),
            ordinary_contract("character", "pose-glb", ["mesh", "pose"], ["mesh", "valid", "native", "anchors", "verification", "source", "scope", "canonicalMutation"]),
            dependencies=[profile_id, assembly.operation("character.geometry")])
        from .knowledge_character_attachment import install_rigid_attachment
        install_rigid_attachment(assembly, character, representations, vocal_evidence)

        from .knowledge_projection import compile_character_project_graph
        assembly.program("character.project-graph",
            compile_character_project_graph(profile_id, assembly.operation("character.geometry"), assembly.operation("character.pose-glb"), articulation),
            ordinary_contract("character", "project-graph", ["observed", "policy"], ["graph", "projection"]),
            dependencies=[profile_id, assembly.operation("character.geometry"), assembly.operation("character.pose-glb")])
        projection_id = assembly.operation("character.project-graph")
        assembly.program("character.graph-match", compile_character_graph_match(profile_id, projection_operation=projection_id), ordinary_contract("character", "graph-match",
            ["observed", "unmatchedCost", "relationMismatchCost", "unmatchedRelationCost", "maximumSearchWork", "maximumFrontierStates"],
            ["assignments", "relations", "unaryLowerBound", "bestCost", "costBounds", "exactCost", "searchWork", "unexpandedStates", "state", "identityEstablished",
             "equivalentMappingsEnumerated", "globalOptimumWithinTolerance", "numericTolerance", "completeness", "resourceLimit", "continuation", "source", "receiverModified"]),
            dependencies=[profile_id, projection_id])
        graph_task_id = assembly.identity("mechanism/character.graph-task")
        assembly.program("character.graph-task", compile_character_graph_match(profile_id, task_operation=graph_task_id, projection_operation=projection_id),
            ordinary_contract("character", "graph-task", ["protocol", "request", "context", "task", "nativeState", "continuation", "streams", "artifacts", "operationSeed"],
                ["protocol", "status", "phase", "nativeState", "continuation", "retainedArtifacts"], nullable=["nativeState", "continuation"]), dependencies=[profile_id, projection_id])

    def _methodology(self, assembly, method, descriptors, item, evidence, context, budget):
        from .knowledge_laboratory import compile_laboratory, TASK_INPUTS, TASK_OUTPUTS, REQUEST_INPUTS, ROLE_OUTPUTS
        from .knowledge_methodology_direct import direct_methodology, direct_population_methodology
        direct = direct_methodology(method)
        direct_population = direct_population_methodology(method)
        if direct:
            method.setdefault("differentiation", {})
        profile_id = assembly.identity("asterion.profile")
        laboratory_task = assembly.identity("mechanism/methodology.produce-task")
        from .knowledge_written_methodology import bind_written_source
        bind_written_source(method, evidence, budget=budget)
        if "writtenPolicy" in method and assembly.has_operation("methodology.validate"):
            fail("ambiguous_written_validation", "Written rules cannot be bypassed by a replacement validation closure")
        source = next((record for record in evidence if record.get("role") == "canonical-concept-taxonomy"), None)
        if source is not None:
            source_taxonomy = parse_concept_source(source["text"], source_pin(source))
            actual_entries = keyed(method["taxonomy"]["entries"])
            if set(actual_entries) != set(source_taxonomy["entries"]):
                fail("incomplete_local_taxonomy", "Operational Methodology must cover every canonical source leaf")
            for identity, entry in actual_entries.items():
                entry["sourceBody"] = source_taxonomy["entries"][identity]["sourceBody"]
                entry["source"] = source_pin(source)
            method["taxonomy"] = {**source_taxonomy, "entries": actual_entries}
        validate_taxonomy(method["taxonomy"])
        from .knowledge_methodology_concepts import induce_practice_rules
        induce_practice_rules(method, evidence, item, budget)
        if method.get("roleFitting") is not None:
            from .knowledge_methodology import compile_role_fitting, compile_fitted_constructor
            if assembly.has_operation("methodology.construct"):
                fail("ambiguous_methodology_constructor", "A Methodology with separate joint fitting must expose its actual raw proposal as a distinct owned operation before the complete constructor is bound")
            assembly.program("methodology.fit-roles", compile_role_fitting(method, profile_id),
                ordinary_contract("methodology", "fit-roles", ["state", "native", "context"],
                    ROLE_OUTPUTS), dependencies=[profile_id])
            role_task = assembly.identity("mechanism/methodology.fit-roles-task")
            assembly.program("methodology.fit-roles-task", compile_role_fitting(method, profile_id, task_operation=role_task),
                ordinary_contract("methodology", "fit-roles-task", TASK_INPUTS, TASK_OUTPUTS, nullable=["nativeState", "continuation"]),
                dependencies=[profile_id])
            assembly.records["mechanisms"][role_task]["payload"].update(continuationProtocol="asterion.continuation/1",
                requestContract=ordinary_contract("methodology", "fit-roles-request", ["state", "native", "context", "maximumSteps"],
                    [*ROLE_OUTPUTS, "terminal", "resourceLimit", "continuation"]),
                requestDefaults={"maximumSteps": min(64, method["roleFitting"]["search"]["maximumAssignments"] + method["roleFitting"]["search"]["maximumPartitionNodes"])})
            assembly.program("methodology.fit-roles-stage", compile_role_fitting(method, profile_id, parent_task={
                "entry": laboratory_task, "requestPath": "/continuation/search/current/fitRequest",
                "continuationPath": "/continuation/search/current/fitting", "maximumStepsPath": "/request/maximumStageSteps"}),
                ordinary_contract("methodology", "fit-roles-stage", ["state", "native", "context"],
                    [*ROLE_OUTPUTS, "terminal", "resourceLimit", "continuation"]), dependencies=[profile_id])
            proposal = method["roleFitting"].get("proposalOperation")
            if proposal is None and method.get("symbolicProductions"):
                proposal = "methodology.propose-native"
                assembly.program(proposal, Program(R(native={"op": "rewrite", "value": I("/state"), "rules": C(method["symbolicProductions"]),
                    "maxPasses": method["maximumRewritePasses"]}, receiverModified=C(False))),
                    ordinary_contract("methodology", "propose-native", ["state"], ["native", "receiverModified"]), creative=True)
            if proposal is None or not assembly.has_operation(proposal):
                fail("unacquired_methodology_proposal", "Joint native fitting requires the Methodology's actual owned design proposal intelligence")
            contract = assembly.operation_contract(proposal)
            if set(contract["inputs"]) != {"state"} or set(contract["outputs"]) != {"native", "receiverModified"}:
                fail("incompatible_methodology_proposal", "The owned design proposal must retain its exact native construction boundary")
            assembly.program("methodology.construct", compile_fitted_constructor(assembly.operation(proposal), assembly.operation("methodology.fit-roles")),
                ordinary_contract("methodology", "construct", ["state"], ["native", "receiverModified"]), creative=True,
                dependencies=[profile_id, assembly.operation(proposal), assembly.operation("methodology.fit-roles")])
        if not assembly.has_operation("methodology.construct"):
            if not method.get("symbolicProductions"):
                fail("unacquired_methodology", "Methodology lacks actual higher-order construction productions")
            program = Program(R(native={"op": "rewrite", "value": I("/state"), "rules": C(method["symbolicProductions"]),
                                        "maxPasses": method["maximumRewritePasses"]}, receiverModified=C(False)))
            assembly.program("methodology.construct", program, ordinary_contract("methodology", "construct", ["state"], ["native", "receiverModified"]), creative=True)
        for identity, entry in method["taxonomy"]["entries"].items():
            if not entry.get("fragment") or not entry.get("constructionOperations"):
                fail("unacquired_concept", "A Methodology leaf has no operative body-materialization knowledge", leaf=identity)
            if any(not assembly.has_operation(name) for name in entry["constructionOperations"]):
                fail("unacquired_concept", "A Methodology leaf references absent owned construction intelligence", leaf=identity)
        from .knowledge_methodology_concepts import compile_concept_materialization, compile_specialist_constructor, methodology_source_slots, predecessor_slots
        sources = methodology_source_slots(method)
        source_inputs = [slot["id"] for slot in sources]
        optional_sources = [slot["id"] for slot in sources if not slot["required"]]
        extra_parameters=[row for row in method.get("laboratory",{}).get("parameterControls",[])
            if row.get("bindToConstruction") is True and row.get("id") not in REQUEST_INPUTS and row.get("id") not in source_inputs]
        parameter_inputs=[row["id"] for row in extra_parameters]
        feature_roster=method.get("sourceRequirements",{}).get("featureRoster")
        if feature_roster:
            input_id=feature_roster["input"]
            if input_id in REQUEST_INPUTS or input_id in source_inputs or input_id in parameter_inputs:
                fail("invalid_feature_roster","Feature roster must bind its own exact lock input")
            parameter_inputs.append(input_id)
        original_alternative=method.get("sourceRequirements",{}).get("originalAlternative")
        if original_alternative:
            if not any(row["id"]==original_alternative["inputRole"] for row in method["laboratoryInputs"]):
                fail("invalid_original_source","A source alternative requires its declared native import slot")
            parameter_inputs.append("nativeInputs")
        cooperation = {"cooperationSlots": sources} if sources else {}
        leaf_names = sorted({name for entry in method["taxonomy"]["entries"].values() for name in entry["constructionOperations"]})
        leaf_operations = {name: (assembly.operation(name), assembly.operation_contract(name)) for name in leaf_names}
        activation = assembly.program("methodology.activate-concepts", compile_concept_materialization(method, profile_id, leaf_operations),
            ordinary_contract("methodology", "activate-concepts", ["state"],
                ["state", "available", "contributions", "unavailable", "taxonomyUnchanged", "canonicalMutation"]),
            dependencies=[profile_id, *[operation for operation, _ in leaf_operations.values()]])
        broad = method["selectionPolicy"].get("phaseOnePopulation") == 15
        core = assembly.operation("methodology.construct")
        if broad:
            from .knowledge_methodology_phase_one import compile_phase_one_preparation
            raw = assembly.operation(proposal) if method.get("roleFitting") is not None else core
            prepared_outputs = ["native", "receiverModified", "preparation"]
            prepared = assembly.program("methodology.prepare-character", compile_phase_one_preparation(method, raw, profile_id),
                ordinary_contract("methodology", "prepare-character", ["state"], prepared_outputs),
                dependencies=[profile_id, raw], creative=True)
            core = prepared
            if method.get("roleFitting") is not None:
                # The ordinary and checkpointed search share the same actual
                # proposal, before their respective joint-fitting boundaries.
                fitting = assembly.operation("methodology.fit-roles")
                core = assembly.program("methodology.prepare-fit", compile_fitted_constructor(prepared, fitting, prepared=True),
                    ordinary_contract("methodology", "prepare-fit", ["state"], prepared_outputs),
                    dependencies=[profile_id, prepared, fitting], creative=True)
        from .knowledge_written_methodology import owned_procedure_leaves
        specialist = assembly.program("methodology.specialist-construct",
            compile_specialist_constructor(activation, core, prepared=broad, written_leaves=owned_procedure_leaves(method)),
            ordinary_contract("methodology", "specialist-construct", ["state"],
                ["native", "receiverModified", "concepts"] + (["preparation"] if broad else [])), creative=True,
            dependencies=[profile_id, activation, core])
        # The existing core constructor remains independently owned. The full
        # specialist route invokes every selected leaf before using that core.
        method["specialistConstructionOperation"] = "methodology.specialist-construct"
        assembly.program("methodology.select", compile_selection(method), ordinary_contract("methodology", "select", ["selections", "count", "seed", *[slot["id"] for slot in predecessor_slots(method)]],
            ["state", "candidates", "seed", "replacementAcrossCandidates", "taxonomyUnchanged", "producedArtwork", "selections"]), creative=True)
        assembly.program("methodology.controls", compile_controls(method["controls"]), ordinary_contract("methodology", "controls", ["control", "score"],
            ["value", "input", "units", "calibrationOrigin", "historicalCalibrationRecovered"]))
        if any("left" in rule and "right" in rule for rule in keyed(method["rules"]).values()):
            assembly.program("methodology.rewrite", compile_dpo(method, assembly.namespace, profile_id=profile_id),
                ordinary_contract("methodology", "rewrite", ["state", "rule", "seed", "requiredConcepts"],
                    ["native", "rule", "bindings", "receiverModified", "witness", "acceptance"]), creative=True, dependencies=[profile_id])
        literal_enabled = "allowedKinds" not in method["selectionPolicy"] or "literal" in method["selectionPolicy"]["allowedKinds"]
        if not assembly.has_operation("methodology.literal") and (not direct or literal_enabled):
            fail("unacquired_literal_intelligence", "A Methodology permitting literal concepts requires its actual owned literal concept constructor")
        if not assembly.has_operation("methodology.validate"):
            validation_roles = ["valid", "predicates", "authority", "independentArtisticEvaluation"]
            if "writtenPolicy" in method:
                validation_roles.append("writtenEvaluation")
            assembly.program("methodology.validate", compile_methodology_validation(method), ordinary_contract("methodology", "validate", ["native", "context"],
                validation_roles))
        if "writtenPolicy" in method:
            # Other signed construction engines can invoke the same pure
            # authored evaluator with their actual produced observations
            # and bound reference context, without having to impersonate
            # this Methodology's own constructor or invariant algebra.
            from .knowledge_written_methodology import compile_written_evaluation
            assembly.program("methodology.evaluate-written", Program(compile_written_evaluation(method["writtenPolicy"])),
                ordinary_contract("methodology", "evaluate-written", ["native", "context"],
                    ["schema", "constraintsSatisfied", "trace"]), dependencies=[profile_id])
        if not assembly.has_operation("methodology.integration"):
            assembly.program("methodology.integration", compile_methodology_integration(method), ordinary_contract("methodology", "integration", ["native", "counterfactuals", "requiredConcepts"],
                ["valid", "effects", "mixedInteraction", "jointWitness", "interactionSpectrum", "counterfactuals", "incompleteCounterfactuals", "allSubsetsResolved",
                    "counterfactualIntegrity", "properSubsetExclusions", "variableDiscovery", "independentArtisticEvaluation"]))
        if not direct:
            assembly.program("methodology.discover-variables", compile_methodology_variable_discovery(method),
                ordinary_contract("methodology", "discover-variables", ["counterfactuals", "requiredConcepts", "cursor"],
                    ["schema", "latticeDigest", "variables", "unmeasuredCandidates", "examinedPaths", "nextAfter", "complete",
                     "independentAcceptance", "canonicalMutation", "meaning"], nullable=["cursor"]))
        comparison_roles = ["candidates", "requested"] + (["comparisonHistory"] if broad else [])
        assembly.program("methodology.population", compile_methodology_population(method), ordinary_contract("methodology", "population", comparison_roles,
            ["state", "pairs", "dimensions", "failures", "accepted", "artisticDifferentiation"]))
        operation_names = ["methodology.construct", "methodology.controls", "methodology.select", "methodology.validate", "methodology.integration", "methodology.population"]
        if assembly.has_operation("methodology.literal"):
            operation_names.append("methodology.literal")
        if not direct:
            operation_names.append("methodology.discover-variables")
        operation_ids = {name: assembly.operation(name) for name in operation_names}
        operation_ids["methodology.construct"] = specialist
        operation_ids["methodology.activate-concepts"] = activation
        if method.get("roleFitting") is not None:
            operation_ids["methodology.propose-native"] = prepared if broad else assembly.operation(proposal)
            operation_ids["methodology.fit-roles-stage"] = assembly.operation("methodology.fit-roles-stage")
        # A reusable experimental allocation program is only applicable to a
        # file that actually declares the intervention and archive mechanisms.
        if not direct:
            method.setdefault("learnedVariableSearch", None)
            assembly.program("methodology.learn-variables", compile_methodology_learning(method, profile_id, assembly.namespace),
                ordinary_contract("methodology", "learn-variables", ["evidence", "revision"],
                    ["sourceRevision", "derivative", "canonicalWrite", "acquisitionPerformed", "independentAcceptance", "observation", "nativeCandidate"]),
                dependencies=[profile_id])
            assembly.data.setdefault("learningOperations", {}).setdefault("variable-discovery", []).append("methodology.learn-variables")
        assembly.program("methodology.produce", compile_methodology_production(method, operation_ids, assembly.namespace, profile_id), ordinary_contract("methodology", "produce",
            ["instruction", "selections", "controls", "count", "context", "producer", "maximumRepairs", "seed", *source_inputs, *parameter_inputs],
            ["state", "population", "validation", "outputs", "journal", "receiverModified", "empiricalAcceptance"], nullable=optional_sources), creative=True,
                dependencies=[profile_id, *operation_ids.values()])
        assembly.program("methodology.produce-task", compile_laboratory(method, operation_ids, profile_id, laboratory_task, assembly.namespace),
            ordinary_contract("methodology", "produce-task", TASK_INPUTS, TASK_OUTPUTS, nullable=["nativeState", "continuation"]),
            dependencies=[profile_id, *operation_ids.values()])
        stage_steps = min(64, method["roleFitting"]["search"]["maximumAssignments"] + method["roleFitting"]["search"]["maximumPartitionNodes"]) if method.get("roleFitting") else 64
        defaults = {"context": method["taskContext"], "count": method["selectionPolicy"].get("defaultPopulation",1) if direct else method["selectionPolicy"]["defaultPopulation"],
            "maximumRepairs": 0 if direct else method["selectionPolicy"]["maximumRepairs"], "maximumStageSteps": stage_steps, "instruction": ""}
        for row in extra_parameters:
            defaults[row["id"]]=deepcopy(row["default"])
        if original_alternative:defaults["nativeInputs"]={}
        if feature_roster:defaults[feature_roster["input"]]=[]
        if sources:
            defaults["selections"] = []
            defaults.update({slot["id"]: [] if slot["multiple"] else None for slot in sources if not slot["required"]})
        request_contract = ordinary_contract("methodology", "produce-request", [*REQUEST_INPUTS, *source_inputs, *parameter_inputs],
            ["state", "population", "validation", "outputs", "journal", "receiverModified", "empiricalAcceptance"], nullable=optional_sources)
        assembly.records["mechanisms"][laboratory_task]["payload"].update(continuationProtocol="asterion.continuation/1",
            creativeInputPolicy="asterion.methodology-creative-input/1",
            requestDefaults=defaults, requestContract=request_contract)
        if broad:
            assembly.records["mechanisms"][laboratory_task]["payload"]["populationHistory"] = "asterion.character-broad-history/1"
        task_action = {"operation": "methodology.produce", "taskOperation": "methodology.produce-task",
            "continuationProtocol": "asterion.continuation/1", "mode": "creative", "requestDefaults": defaults,
            "requestContract": request_contract, "destination": "laboratory"}
        only_create = method.get("laboratory", {}).get("onlyCreationAction") is True
        purpose = {**method["purpose"], **cooperation, "actions": {} if only_create else {"Use methodology": deepcopy(task_action)}}
        assembly.object("methodology/purpose", "methodology:purpose", purpose, role="methodology.purpose", binding="/purpose", preserve=["actions"])
        for identity, rule in keyed(method["rules"]).items():
            if len(rule.get("jointConcepts", ())) > 1 and not rule.get("nonfactorizationEvidence"):
                fail("unsupported_higher_order_claim", "Joint construction must identify its actual coupled structural witness", rule=identity)
            assembly.object("methodology/rule/" + identity, "methodology:production", {**rule, **cooperation,
                "mechanism": specialist, "actions": {} if only_create else {"Construct": deepcopy(task_action)}}, role="methodology.rules",
                binding="/rules/" + pointer_segment(identity), preserve=["mechanism", "actions"])
        if "writtenPolicy" in method:
            # The actual authored policy belongs to Purpose & rules rather
            # than remaining hidden in the machine profile. Project its
            # exact source and anchored clauses into the same signed file.
            # Editing a source clause requires a new compiled revision, not
            # a display-only modification disconnected from the evaluator.
            policy = method["writtenPolicy"]
            raw = policy["source"].encode("utf-8")
            from .knowledge_written_document import DocumentIndex
            index = DocumentIndex(policy["source"], budget=budget)
            source_sha = index.document["sourceSha256"]
            evidence_roots = [row["root"] for row in evidence if row.get("role") == "written-methodology"]
            # A large source can contain thousands of concepts. Only the
            # authored document's root card belongs to the initial view;
            # section and rule records are independently addressed on demand.
            section_ids = {row["id"]: assembly.identity("methodology/written-section/" + row["id"])
                           for row in index.sections}
            child_links = {row["id"]: [] for row in index.sections}
            rule_links = {row["id"]: [] for row in index.sections}
            # All navigation targets use the same signed operation and its
            # mechanism-owned request contract/defaults. Avoid serializing a
            # full Methodology context into thousands of document cards.
            source_action = {key: task_action[key] for key in
                ("operation", "taskOperation", "continuationProtocol", "mode", "destination")}
            for section in index.sections:
                if section["parent"] is not None:
                    child_links[section["parent"]].append({"object": section_ids[section["id"]], "title": section["title"]})
            for rule in policy["rules"]:
                span = rule["span"]
                quote = raw[span["startByte"]:span["endByte"]].decode("utf-8")
                section = index.at(span["startByte"])
                label = "methodology/written-rule/" + rule["id"]
                identity = assembly.object(label, "methodology:written-rule",
                    {"title": quote, "text": quote, "rule": rule, "sourceSha256": source_sha,
                     "sourceSection": {"object": section_ids[section["id"]], "title": section["title"]},
                     "actions": {} if only_create else {"Use in Laboratory": deepcopy(source_action)}},
                    evidence=evidence_roots)
                rule_links[section["id"]].append({"object": identity,
                    "title": ("Preference" if rule["kind"] == "preference" else "Requirement") + " · " + rule["id"]})
            for section in index.sections:
                key = section["id"]
                span = section["content"]
                parent = index.by_id.get(section["parent"])
                payload = {"title": section["title"], "text": raw[span["startByte"]:span["endByte"]].decode("utf-8"),
                           "section": section, "sourceSha256": source_sha, "children": child_links[key], "rules": rule_links[key],
                           "actions": {} if only_create else {"Use in Laboratory": deepcopy(source_action)}}
                if parent is not None:
                    payload["parentSection"] = {"object": section_ids[parent["id"]], "title": parent["title"]}
                assembly.object("methodology/written-section/" + key, "methodology:written-section", payload,
                    evidence=evidence_roots)
            assembly.object("methodology/written-source", "methodology:written-source",
                {"title": "Authored Methodology", "text": "The original writing is retained in this signed Methodology.",
                 "sourceSha256": source_sha, "schema": policy["schema"], "ruleCount": len(policy["rules"]),
                 "sectionCount": len(index.sections), "sourceSections": [{"object": section_ids["document"], "title": "Read the Methodology"}],
                 "actions": {} if only_create else {"Use in Laboratory": deepcopy(source_action)}},
                role="methodology.rules", evidence=evidence_roots)
        assembly.object("methodology/controls", "methodology:controls", {"controls": method["controls"],
            "calibrationChecks": control_calibration_rules(method["controls"]),
            "creativeInputPolicy": "asterion.methodology-creative-input/1", "actions": {} if only_create else {"Apply controls": "methodology.controls"}},
            role="methodology.controls", binding="/controls", target_pointer="/payload/controls")
        assembly.object("methodology/taxonomy", "methodology:taxonomy", {**method["taxonomy"], **cooperation, "actions": {} if only_create else {"Resolve selection": "methodology.select"}}, role="methodology.taxonomy", binding="/taxonomy", preserve=["actions"])
        # The file owns the Laboratory controls, including parameters
        # passed to the selected compatible native producer. Existing files
        # that omit a declaration retain their original two controls.
        laboratory = method.get("laboratory", {})
        if not isinstance(laboratory, dict):
            fail("invalid_methodology_laboratory", "The owned Laboratory declaration must be a record")
        producer_role = laboratory.get("producerRole", "asterion:native/construction")
        if not isinstance(producer_role, str) or not producer_role:
            fail("invalid_methodology_laboratory", "A Laboratory must name a supported signed native producer role")
        parameters = {} if direct else {row["id"]: row for row in [
            {"id": "count", "label": "Candidates", "type": "integer", "minimum": 1, "default": method["selectionPolicy"]["defaultPopulation"]},
            {"id": "maximumRepairs", "label": "Maximum repair passes", "type": "integer", "minimum": 0, "default": method["selectionPolicy"]["maximumRepairs"]}]}
        if direct_population and method["selectionPolicy"].get("fixedCount") is None:
            parameters["count"]={"id":"count","label":"Population","type":"integer","minimum":1,
                "default":method["selectionPolicy"]["defaultPopulation"]}
        declared = laboratory.get("parameterControls", [])
        if not isinstance(declared, list):
            fail("invalid_methodology_laboratory", "Laboratory controls must be declared in order")
        seen = set()
        for row in declared:
            identity = row.get("id") if isinstance(row, dict) else None
            if (not isinstance(identity, str) or not identity or identity in seen or
                    identity in {"producer", "seed", "revision", "namespace", "controls", "selections", "context", "nativeInputs"} or
                    (direct and identity == "maximumRepairs") or
                    (direct and identity == "count" and (not direct_population or method["selectionPolicy"].get("fixedCount") is not None)) or
                    row.get("type") not in {"integer","number","choice","text","boolean"}):
                fail("invalid_methodology_laboratory", "A Laboratory control must bind one distinct task or native producer input")
            seen.add(identity)
            parameters[identity] = deepcopy(row)
        fixed_direct={"maximumRepairs":0} if direct else {}
        if direct and method["selectionPolicy"].get("fixedCount") is not None:
            fixed_direct["count"]=method["selectionPolicy"]["fixedCount"]
        if direct and method["selectionPolicy"].get("selectionOnly") is True:
            fixed_direct["instruction"]=""
        assembly.object("methodology/laboratory", "methodology:laboratory", {**cooperation, "title": laboratory.get("title",method["purpose"].get("title", "Construction")),
            "selectionPolicy": method["selectionPolicy"], "differentiation": method["differentiation"],
            "producerRole": producer_role, "producerProfile":laboratory.get("producerProfile"), "producerOperation":laboratory.get("producerOperation"), "inputSlots": method["laboratoryInputs"],
            "hideInstruction": laboratory.get("hideInstruction", True),
            "parameterControls": list(parameters.values()),
            "presentation": laboratory.get("presentation"),
            "actions": {} if laboratory.get("presentation")=="theme-plan" else {"Create" if direct else "Construct": {**task_action, "inputs": {"context": method["taskContext"], **fixed_direct}}}}, role="methodology.laboratory")
        for identity in method.get("experiments", ()):
            assembly.asset("methodology/experiment/" + identity, self._represent(identity, descriptors, item, method, context, budget, retained=assembly.retained), role="methodology.experiments")

    def _theme(self, assembly, theme, descriptors, item, evidence, context, budget):
        versions = keyed(theme["versions"])
        if not versions:
            fail("incomplete_theme", "Theme has no actual complete internal versions")
        from .knowledge_theme_composition import authored_composition
        for version in versions.values():
            if version.get("composition") is not None:
                version["composition"] = authored_composition(version["composition"])
        theme["shared"]["rules"] = keyed(theme["shared"]["rules"])
        for field in ("systems", "relations"):
            theme[field] = keyed(theme.get(field, {}))
        shared_objects = keyed(theme["shared"].get("objects", {}))
        shared_ids = {name: assembly.identity("theme/object/shared/" + name) for name in shared_objects}
        shared_ids.update({name: assembly.identity("theme/system/shared/" + name) for name in theme["systems"]})
        if len(shared_ids) != len(shared_objects) + len(theme["systems"]):
            fail("ambiguous_theme_role", "A shared native object and constitutive system have the same unresolved local identity")
        all_ids = set(shared_ids.values())
        local_ids = {}
        for version in versions.values():
            for field in ("systems", "relations", "objects"):
                version[field] = keyed(version.get(field, {}))
            delta = version.setdefault("delta", {})
            for field in ("refinements", "overrides", "additions"):
                delta[field] = keyed(delta.get(field, {}))
        for identity, version in versions.items():
            for field in ("systems", "relations"):
                merge_theme_components(theme[field], version[field], version=identity, kind=field)
                # Identical shared entries retain their actual shared identity
                # and binding. A copied payload is not a new local authority.
                version[field] = {name: value for name, value in version[field].items() if name not in theme[field]}
            if set(version["objects"]) & set(shared_objects):
                fail("shared_object_shadow", "A complete Theme version cannot silently replace an independently retained shared object", version=identity)
            ids = {**shared_ids, **{name: assembly.identity(f"theme/object/{identity}/{name}") for name in version["objects"]}}
            for name in version["systems"]:
                if name in version["objects"] or name in shared_objects:
                    fail("ambiguous_theme_role", "A version object and system have the same local identity", version=identity, role=name)
                ids[name] = assembly.identity(f"theme/system/{identity}/{name}")
            ids["$identity"] = assembly.identity("theme/identity/" + identity)
            local_ids[identity] = ids
            all_ids.update(ids.values())
        def bind_reference(target, identities, *, version):
            if isinstance(target, str):
                if target in identities:
                    return identities[target]
                if target in all_ids:
                    return target
                fail("unbound_theme_participant", "Theme relation references no actual owned native participant", version=version, participant=target)
            if isinstance(target, dict) and target.get("object"):
                bound = deepcopy(target)
                if bound.get("namespace", assembly.namespace) != assembly.namespace:
                    if not bound.get("revision") or not bound.get("authority"):
                        fail("unversioned_theme_dependency", "A foreign Theme participant needs its independent revision and authority", version=version)
                    return bound
                bound["object"] = bind_reference(bound["object"], identities, version=version)
                return bound
            fail("invalid_theme_port", "A Theme relation port must reference an actual native object", version=version)
        def bind_payload(payload, identities, *, version):
            if isinstance(payload, list):
                return [bind_payload(value, identities, version=version) for value in payload]
            if not isinstance(payload, dict):
                return payload
            if isinstance(payload.get("op"), str):
                # Owned source terms are code, not an untyped tree of native
                # references. Their explicit constants retain their meaning.
                return deepcopy(payload)
            if payload.get("namespace") and payload.get("object"):
                return bind_reference(payload, identities, version=version)
            result = {}
            for key, value in payload.items():
                if key == "ports":
                    if not isinstance(value, dict):
                        fail("invalid_theme_relation", "Typed Theme participant ports must be a named native record", version=version)
                    result[key] = {role: bind_reference(target, identities, version=version) for role, target in value.items()}
                elif key in ("object", "sourceObject", "participant", "anchorObject"):
                    result[key] = bind_reference(value, identities, version=version)
                else:
                    result[key] = bind_payload(value, identities, version=version)
            return result
        def materialize_objects(source, identities, prefix, source_path, version):
            records = {}
            for name, row in source.items():
                payload = row.get("payload", row.get("native"))
                if not row.get("type") or not isinstance(payload, dict) or not payload:
                    fail("unmaterialized_theme_object", "Theme participant has no actual typed native state", version=version, object=name)
                payload = bind_payload(payload, identities, version=version)
                object_id = assembly.object(prefix + name, row["type"], payload, evidence=row.get("evidence", ()),
                    binding=source_path + "/" + pointer_segment(identities[name]) + "/payload")
                records[object_id] = assembly.records["objects"][object_id]
            return records
        def materialize_system(system, identities, *, scope, name):
            native = bind_payload({key: value for key, value in system.items() if key != "representations"}, identities, version=scope)
            representations = []
            for index, representation in enumerate(system.get("representations", ())):
                reference = representation if isinstance(representation, str) else representation.get("object")
                if reference in assembly.records["objects"]:
                    representations.append(representation)
                elif isinstance(representation, str):
                    representations.append(assembly.asset(f"theme/system/{scope}/{name}/representation/{index}",
                        self._represent(representation, descriptors, item, theme, context, budget, retained=assembly.retained)))
                elif isinstance(representation, dict) and representation.get("namespace") and representation.get("revision"):
                    representations.append(bind_reference(representation, identities, version=scope))
                else:
                    fail("unbound_theme_system_representation", "Theme contextual inspection has no actual native representation", system=name, version=scope)
            if representations:
                native["representations"] = representations
            return native
        theme["shared"]["objects"] = materialize_objects(shared_objects, shared_ids, "theme/object/shared/", "/shared/objects", "shared")
        for identity, version in versions.items():
            version["objects"] = materialize_objects(version["objects"], local_ids[identity], f"theme/object/{identity}/", "/versions/" + pointer_segment(identity) + "/objects", identity)
            if not theme["shared"]["objects"] and not version["objects"]:
                fail("unmaterialized_theme_version", "A complete Theme version requires actual owned scene or constitutive native objects", version=identity)
            version["localIdentities"] = local_ids[identity]
        for name, system in list(theme["systems"].items()):
            theme["systems"][name] = materialize_system(system, shared_ids, scope="shared", name=name)
        for name, relation in list(theme["relations"].items()):
            theme["relations"][name] = bind_payload(relation, shared_ids, version="shared")
        version_ids = {}
        for identity, version in versions.items():
            version_ids[identity] = assembly.object("theme/version/" + identity, "theme:version", {
                "id": identity, "title": version["identity"]["title"], "identity": version["identity"],
                "sharedInheritance": version.get("inherits", "shared"), "delta": version.get("delta", {}),
                "actions": {"Open complete version": {"operation": "theme.resolve", "inputs": {"version": identity}}}}, role="theme.versions")
            from .knowledge_theme_physical import enroll
            if enroll(theme, identity, version, item.authority):
                # Preserve the actual independently authored physical source in
                # its version record. Existing signed versions without one are
                # unchanged; this does not add a scene requirement.
                assembly.records["objects"][version_ids[identity]]["payload"]["physicalScene"] = deepcopy(version["physicalScene"])
                assembly.native_bindings.append({"table": "objects", "id": version_ids[identity],
                    "source": "/versions/" + pointer_segment(identity) + "/physicalScene", "target": "/payload/physicalScene", "preserve": []})
            for field in ("identity", "delta"):
                assembly.native_bindings.append({"table": "objects", "id": version_ids[identity],
                    "source": "/versions/" + pointer_segment(identity) + "/" + field, "target": "/payload/" + field, "preserve": []})
            assembly.native_bindings.append({"table": "objects", "id": version_ids[identity],
                "source": "/versions/" + pointer_segment(identity) + "/identity/title", "target": "/payload/title", "preserve": []})
        for identity, version in versions.items():
            content = {"theme.versions": list(version_ids.values())}
            version_path = "/versions/" + pointer_segment(identity)
            identity_id = assembly.object("theme/identity/" + identity, "theme:identity", version["identity"], binding=version_path + "/identity")
            content["theme.identity"] = [identity_id]
            plates = version["representations"]
            if not plates:
                fail("incomplete_theme", "Each Theme version needs complete independent visual works", version=identity)
            content["theme.representations"] = [assembly.asset("theme/representation/" + identity + "/" + label,
                self._represent("version/" + identity + "/" + label, descriptors, item, theme, context, budget, retained=assembly.retained)) for label in plates]
            content["theme.systems"], content["theme.relations"] = [], []
            for name, system in list(version["systems"].items()):
                version["systems"][name] = materialize_system(system, local_ids[identity], scope=identity, name=name)
            for name, relation in list(version["relations"].items()):
                version["relations"][name] = bind_payload(relation, local_ids[identity], version=identity)
            systems = {**theme["systems"], **version["systems"]}
            for name, system in systems.items():
                if any(field not in system for field in ("requirements", "dependencies", "variation", "interaction", "verification")):
                    fail("incomplete_theme_system", "Theme contextual system lacks a required operational dimension", version=identity, system=name)
                source_path = version_path + "/systems/" + pointer_segment(name) if name in version.get("systems", {}) else "/systems/" + pointer_segment(name)
                label = f"theme/system/{identity}/{name}" if name in version["systems"] else "theme/system/shared/" + name
                if assembly.identity(label) not in assembly.records["objects"]:
                    assembly.object(label, "theme:system", system, binding=source_path)
                content["theme.systems"].append(assembly.identity(label))
            if not content["theme.systems"]:
                fail("incomplete_theme_system", "Theme version has no constitutive native systems", version=identity)
            relationships = {**theme["relations"], **version["relations"]}
            for name, relation in relationships.items():
                if not relation.get("ports") or not relation.get("type"):
                    fail("incomplete_theme_relation", "Theme relation is not bound to native typed participants")
                source_path = version_path + "/relations/" + pointer_segment(name) if name in version.get("relations", {}) else "/relations/" + pointer_segment(name)
                relation_id = assembly.object(f"theme/relation/{identity}/{name}", "theme:relation", relation, binding=source_path)
                content["theme.relations"].append(relation_id)
                native_id = assembly.record("relations", f"theme/native-relation/{identity}/{name}", relation["type"], relation)
                assembly.native_bindings.append({"table": "relations", "id": native_id, "source": source_path, "target": "/payload", "preserve": []})
            if version.get("composition") is not None:
                composition_id = assembly.object(f"theme/composition/{identity}", "theme:composition",
                    {"title": "Frozen thematic composition", **deepcopy(version["composition"])},
                    binding=version_path + "/composition", preserve=["title"])
                content.setdefault("theme.variation", []).append(composition_id)
            for name in version.get("variationStudies", ()):
                content.setdefault("theme.variation", []).append(assembly.asset(f"theme/variation/{identity}/{name}",
                    self._represent(f"version/{identity}/variation/{name}", descriptors, item, theme, context, budget, retained=assembly.retained)))
            version["content"] = content
        theme["versions"] = versions
        theme["localIdentities"] = {**shared_ids, **{"version/" + name: object_id for name, object_id in version_ids.items()}}
        resolved = resolve_theme(theme)
        default = theme.get("defaultVersion", next(iter(versions)))
        if default not in versions:
            fail("unknown_theme_version", "Default Theme version is absent")
        theme["defaultVersion"] = default
        assembly.content.update(resolved[default]["content"])
        profile_id = assembly.identity("asterion.profile")
        assembly.program("theme.resolve", compile_theme(theme, profile_id), ordinary_contract("theme", "resolve", ["version"],
            ["version", "identity", "rules", "origins", "order", "content", "objects", "systems", "relations", "source", "state"]), dependencies=[profile_id])
        from .knowledge_scene import compile_theme_construction, compile_theme_production, compile_theme_study, compile_theme_realization_task
        construction_inputs = ["version", "context", "seed", "maximumBranches", "maximumSolutions", "maximumFrontierStates"]
        construction_outputs = ["version", "solutions", "unresolved", "rejected", "explored", "remainingBranches", "completeDiscreteSearch",
            "requestedSolutionsReached", "globalContinuousInfeasibilityProved", "state", "source", "receiverModified", "resourceLimit", "continuation", "requiredAcceptance"]
        assembly.program("theme.construct", compile_theme_construction(theme, profile_id),
            ordinary_contract("theme", "construct", construction_inputs, construction_outputs), dependencies=[profile_id], creative=True)
        task_operation = assembly.identity("mechanism/theme.construct-task")
        assembly.program("theme.construct-task", compile_theme_construction(theme, profile_id, task_operation=task_operation),
            ordinary_contract("theme", "construct-task", ["protocol", "request", "context", "task", "nativeState", "continuation", "streams", "artifacts", "operationSeed"],
                ["protocol", "status", "phase", "nativeState", "continuation", "retainedArtifacts"], nullable=["nativeState", "continuation"]), dependencies=[profile_id])
        construction_contract=ordinary_contract("theme", "construct-request", construction_inputs, construction_outputs)
        assembly.records["mechanisms"][task_operation]["payload"].update(
            continuationProtocol="asterion.continuation/1", requestContract=construction_contract)
        assembly.program("theme.produce", compile_theme_production(assembly.namespace, assembly.operation("theme.construct")),
            ordinary_contract("theme", "produce", [*construction_inputs, "instruction", "producer"],
                ["construction", "outputs", "objects", "constructionReceipt", "scope", "receiverModified"]),
            dependencies=[assembly.operation("theme.construct")], creative=True)
        study_inputs=["title","sides","controlledPaths","changedPaths","seed","maximumBranches","maximumSolutions","maximumFrontierStates","instruction","producer"]
        assembly.program("theme.study",compile_theme_study(assembly.namespace,assembly.operation("theme.produce")),
            ordinary_contract("theme","study",study_inputs,["artifacts","objects","outputs","realizations","scope","receiverModified"]),
            dependencies=[assembly.operation("theme.produce"),assembly.operation("theme.construct")],creative=True)
        production_contract=ordinary_contract("theme","produce-request",[*construction_inputs,"instruction","producer"],
            ["construction","outputs","objects","constructionReceipt","scope","receiverModified"])
        study_contract=ordinary_contract("theme","study-request",study_inputs,
            ["artifacts","objects","outputs","realizations","scope","receiverModified"])
        from .knowledge_scene import compile_theme_visual_cooperation
        from .owned.visual_knowledge_native import visual_knowledge_slots, visual_knowledge_controls
        visual_inputs=[*construction_inputs,"instruction","producer","characterSources","characterSelections","styleKnowledgeSource","styleSelection"]
        visual_outputs=["construction","outputs","objects","constructionReceipt","scope","receiverModified"]
        visual_contract=ordinary_contract("theme","produce-with-knowledge-request",visual_inputs,visual_outputs,
            nullable=["styleKnowledgeSource","styleSelection"])
        assembly.program("theme.produce-with-knowledge",
            compile_theme_visual_cooperation(assembly.namespace,assembly.operation("theme.produce")),
            ordinary_contract("theme","produce-with-knowledge",visual_inputs,visual_outputs,nullable=["styleKnowledgeSource","styleSelection"]),
            dependencies=[assembly.operation("theme.produce")],creative=True)
        visual_slots=[slot for slot in visual_knowledge_slots() if slot["id"]!="themeSource"]
        visual_controls={key:value for key,value in visual_knowledge_controls().items() if key!="themeSelection"}
        continuation_inputs=["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"]
        continuation_outputs=["protocol","status","phase","nativeState","continuation","retainedArtifacts"]
        for operation,contract in [("theme.produce",production_contract),("theme.study",study_contract),
                                    ("theme.produce-with-knowledge",visual_contract)]:
            task_name=operation+"-task"
            task_id=assembly.identity("mechanism/"+task_name)
            assembly.program(task_name,compile_theme_realization_task(assembly.namespace,assembly.operation(operation),task_id),
                ordinary_contract("theme",task_name,continuation_inputs,continuation_outputs,nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation(operation)])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",requestContract=contract)
        # Each version has an actual construction workspace and a
        # producer-backed realization workspace. They share the version's
        # native grammar and authored context, not a shallow RGB study.
        from .knowledge_theme_workspaces import context_controls
        workspaces={}
        contexts={}
        for identity, version in versions.items():
            context = deepcopy(version.get("taskContext", version["construction"].get("contextDefaults", {})))
            contexts[identity]=context
            search = version["construction"].get("search", {})
            defaults={"version":identity, "context":context, "seed":0,
                "maximumBranches":search.get("maximumBranches",64),
                "maximumSolutions":search.get("maximumSolutions",1),
                "maximumFrontierStates":search.get("maximumFrontierStates",1024)}
            parameters=[{"id":key,"type":"integer","minimum":1,"label":label,"default":defaults[key]}
                for key,label in (("maximumBranches","Search work per slice"),("maximumSolutions","Number of constructions"),
                                  ("maximumFrontierStates","Retained search frontier"))]
            parameters += context_controls(context, version.get("contextControls", ()))
            # No prompt is required: the version, its authored context and
            # the selected producer define the construction.
            workspace=assembly.object(f"theme/workspace/{identity}/construct","theme:construction-workspace",{
                "title":"Construct "+version["identity"]["title"],"inputDefaults":defaults,"parameterControls":parameters,
                "hideInstruction":True,
                "actions":{"Construct native scene":{"operation":"theme.construct","taskOperation":"theme.construct-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative","requestDefaults":defaults,
                    "requestContract":construction_contract,"inputs":{"version":identity}}}})
            realization=assembly.object(f"theme/workspace/{identity}/produce","theme:realization-workspace",{
                "title":"Realize "+version["identity"]["title"],"inputDefaults":{**defaults,"instruction":""},
                "parameterControls":parameters,
                "producerRole":"asterion:native/construction","hideInstruction":True,
                "actions":{"Produce thematic work":{"operation":"theme.produce","taskOperation":"theme.produce-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative","inputs":{"version":identity}}}})
            visual_realization=assembly.object(f"theme/workspace/{identity}/artwork","theme:artwork-workspace",{
                "title":"Artwork · "+version["identity"]["title"],
                "inputDefaults":{**defaults,"instruction":"","characterSources":[],"characterSelections":[],
                    "styleKnowledgeSource":None,"styleSelection":None},
                "parameterControls":parameters,"producerRole":"asterion:native/construction","hideInstruction":True,
                "cooperationSlots":visual_slots,"contextualOperations":visual_controls,
                "actions":{"Create artwork with independent Knowledge":{"operation":"theme.produce-with-knowledge",
                    "taskOperation":"theme.produce-with-knowledge-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs":{"version":identity}}}})
            version["content"].setdefault("theme.variation",[]).extend([workspace,realization,visual_realization])
            workspaces[identity]=[workspace,realization,visual_realization]
            assembly.records["objects"][version_ids[identity]]["payload"]["workspaces"]=[
                {"object":workspace,"title":"Native construction"},{"object":realization,"title":"Theme realization"},
                {"object":visual_realization,"title":"Artwork with independent Character and Style"}]
        # A single comparison workspace selects any two complete versions
        # on demand. Do not duplicate every context into N² paired cards.
        if len(versions)>1:
            comparison=assembly.object("theme/workspace/compare","theme:comparison-workspace",{
                "title":"Compare complete thematic versions","producerRole":"asterion:native/construction","hideInstruction":True,
                "themeComparisonVersions":[{"id":identity,"title":version["identity"]["title"],"context":contexts[identity]}
                    for identity,version in versions.items()],
                "inputDefaults":{"title":"Controlled Theme realization","seed":0,"maximumBranches":64,
                    "maximumSolutions":1,"maximumFrontierStates":1024,"instruction":""},
                "parameterControls":[{"id":"maximumBranches","type":"integer","minimum":1,"label":"Search work","default":64}],
                "actions":{"Compare actual realizations":{"operation":"theme.study","taskOperation":"theme.study-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative"}}})
            for version in versions.values():
                version["content"]["theme.variation"].append(comparison)
        # Refresh the default projected roster after adding actual workspace
        # records. Every version can independently expose its own operations.
        assembly.content.update(resolve_theme(theme)[default]["content"])

    def _studies(self, assembly, knowledge, descriptors, item, context, budget, domain, name):
        values = keyed(knowledge[name])
        if not values:
            fail("incomplete_studies", "Knowledge requires actual native studies and counterexamples", domain=domain, study=name)
        for identity, study in values.items():
            native = deepcopy(study)
            examples = study.get("examples", ())
            if not examples and not any(study.get(field) for field in ("comparisons", "renderPasses", "boundaryComparisons")):
                fail("unmaterialized_study", "A study requires actual comparable native examples or retained paired constructions", study=identity)
            native["examples"] = []
            materialized = {}
            def reference(value):
                if isinstance(value, str) and value in assembly.records["objects"]:
                    return value
                if isinstance(value, dict) and value.get("object") in assembly.records["objects"]:
                    return deepcopy(value)
                label = value.get("representation") if isinstance(value, dict) else value
                if not isinstance(label, str) or not label:
                    fail("unavailable_study_artifact", "Study source needs an exact retained object or acquired representation", study=identity)
                if label not in materialized:
                    descriptor = self._represent(label, descriptors, item, knowledge, context, budget, retained=assembly.retained)
                    materialized[label] = assembly.asset(f"{domain}/{name}/{identity}/{label}", descriptor)
                return {**(deepcopy(value) if isinstance(value, dict) else {}), "object": materialized[label]}
            for example in examples:
                native["examples"].append(reference(example))
            for field in ("comparisons", "renderPasses", "boundaryComparisons"):
                for pair in native.get(field, ()):
                    for side, alias in (("reference", "before"), ("generated", "after")):
                        key = side if side in pair else alias if alias in pair else None
                        if key is not None:
                            pair[key] = reference(pair[key])
                            registration = pair.get("alignment", {}).get("imageRegistration")
                            if registration is not None:
                                registration[side] = reference(registration[side])
            values[identity] = native_study(native, assembly.records)
            assembly.object(f"{domain}/{name}/{identity}", f"{domain}:study", values[identity], role=f"{domain}.{name}", binding="/" + name + "/" + pointer_segment(identity))
        knowledge[name] = values

    def _style(self, assembly, style, descriptors, item, evidence, context, budget):
        if style.get("measurementPlans") is not None:
            from .knowledge_style_evidence import extract_style_evidence
            from .knowledge_style_acquisition import acquire_style_rules
            with extract_style_evidence(style, evidence, context=context, budget=budget, identity=assembly.identity) as measured:
                observations = [*style.get("observations", ()), *measured["observations"]]
                acquired = acquire_style_rules({**style, "observations": observations}, measured["evidence"], context=context, budget=budget,
                    only_fits=style.get("nativeCorrection", {}).get("fits"))
                observation_objects = []
                for row in measured["observations"]:
                    if row["partition"] == "test":
                        continue
                    identity = row["measurementProvenance"]["nativeObject"]
                    actual = assembly.object("style/measurement/" + row["id"], "style:measured-native-evidence", measured["objects"][identity],
                        evidence=row["evidence"])
                    if actual != identity:
                        fail("identity_scope", "The observed Style measurement changed identity during native materialization")
                    observation_objects.append(actual)
                acquired["observationObjects"] = observation_objects
                acquired["nativeAcquisition"]["extractorRevision"] = measured["extractorRevision"]
                # Actual measured values now live in independently addressable
                # native Objects, not another copied profile-sized array.
                acquired.pop("observations", None)
            style.clear()
            style.update(acquired)
        elif style.get("observations") is not None:
            from .knowledge_style_acquisition import acquire_style_rules
            acquired = acquire_style_rules(style, evidence, context=context, budget=budget,
                only_fits=style.get("nativeCorrection", {}).get("fits"))
            style.clear()
            style.update(acquired)
        assembly.object("style/identity", "style:identity", style["identity"], role="style.identity", binding="/identity")
        if not style.get("illustrations"):
            fail("incomplete_style", "Art Style must contain actual independent complete illustrations")
        illustrations = {}
        for name in style["illustrations"]:
            illustrations[name] = assembly.asset("style/illustration/" + name, self._represent(name, descriptors, item, style, context, budget, retained=assembly.retained), role="style.illustrations")
        style["illustrationObjects"] = illustrations
        rules = keyed(style["rules"])
        if not rules:
            fail("unacquired_style", "Art Style has no operative visual grammar")
        for name, rule in rules.items():
            if rule["kind"] == "owned-learned" and not assembly.has_operation(rule["mechanism"]):
                fail("unacquired_style", "Art Style learned operator is absent", rule=name)
            examples = []
            for label in rule.get("examples", ()):
                if label in illustrations:
                    examples.append(illustrations[label])
                else:
                    examples.append(assembly.asset(f"style/grammar/{name}/example/{label}", self._represent(label, descriptors, item, style, context, budget, retained=assembly.retained)))
            rule["examples"] = examples or list(illustrations.values())
            study_source=rule["examples"][0]
            study_protected=assembly.records["objects"][study_source]["payload"].get("protectedFeatures",[])
            assembly.object("style/grammar/" + name, "style:grammar", {**rule, "actions": {"Construct study": {
                "operation":"style.study","taskOperation":"style.study-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs":{"source":study_source,"protectedFeatures":study_protected}}},
                "inputDefaults":{"seed":0},"hideInstruction":True}, role="style.grammar",
                binding="/rules/" + pointer_segment(name), preserve=["actions","hideInstruction","inputDefaults"])
        style["rules"] = rules
        self._studies(assembly, style, descriptors, item, context, budget, "style", "studies")
        self._studies(assembly, style, descriptors, item, context, budget, "style", "variation")
        profile_id = assembly.identity("asterion.profile")
        bindings, dependencies = {}, [profile_id]
        for rule in rules.values():
            if rule["kind"] == "owned-learned":
                contract = assembly.operation_contract(rule["mechanism"])
                operation = assembly.operation(rule["mechanism"])
                bindings[rule["mechanism"]] = {"operation": operation, "inputs": list(contract["inputs"]), "outputs": list(contract["outputs"])}
                dependencies.append(operation)
        from .owned.spatial_style_visibility_native import style_highlight_program
        for name,rule in rules.items():
            if rule["kind"]=="contour-extraction":
                operation="style.highlight-visibility/"+name
                assembly.program(operation,style_highlight_program(rule,name,profile_id),
                    ordinary_contract("style","highlight-visibility/"+name,["native","target"],
                        ["sourceClock","sourceComponent","role","authoredRule","triangle","nativeRenderedFace","posedAnchors",
                         "actualProbePositionMetres","projectedProbe","probeParameter","visibleIntervals","occludedIntervals",
                         "probeVisibility","receiverModified"]),dependencies=[profile_id])
        assembly.program("style.apply", compile_style(style, profile_id, bindings), ordinary_contract("style", "apply", ["native", "protectedFeatures", "seed"],
            ["native", "protectedFeatures", "receiverModified"], nullable=["seed"]), dependencies=dependencies)
        from .knowledge_style import compile_style_program
        from .knowledge_style_study import (prepare_experiments,compile_variant,compile_cross_style_study,
            compile_style_task,compile_style_production,_pointer)
        def retained_task(name, request_contract):
            task=name+"-task"
            task_id=assembly.identity("mechanism/"+task)
            assembly.program(task,compile_style_task(assembly.namespace,assembly.operation(name),task_id),
                ordinary_contract("style",task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation(name)])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",
                requestContract=request_contract)
            return task
        style_apply_contract=ordinary_contract("style","apply",["native","protectedFeatures","seed"],
            ["native","protectedFeatures","receiverModified"],nullable=["seed"])
        pass_operation=assembly.program("style.construct-passes",compile_style_program(style,profile_id,bindings,record_passes=True),
            ordinary_contract("style","construct-passes",["native","protectedFeatures","seed"],["native","passes","protectedFeatures","receiverModified"],nullable=["seed"]),
            dependencies=dependencies)
        assembly.program("style.study.encode", {"schema": "asterion.codec/1", "format": "png", "input": "media", "layout": "native-illustration"},
            ordinary_contract("style", "study-encode", ["media"], ["bytes", "mime", "sha256", "format"]))
        assembly.program("style.study", compile_style_study(assembly.namespace, pass_operation, assembly.operation("style.study.encode")),
            ordinary_contract("style", "study", ["source", "protectedFeatures", "seed"], ["artifacts", "objects", "outputs", "source", "protectedFeatures", "scope", "receiverModified"], nullable=["seed"]),
            creative=True, dependencies=[*sorted(set([*illustrations.values(),*[example for rule in rules.values() for example in rule["examples"]]])),
                pass_operation,assembly.operation("style.study.encode")])
        study_outputs=["artifacts","objects","outputs","source","protectedFeatures","scope","receiverModified"]
        retained_task("style.study",ordinary_contract("style","study-request",["source","protectedFeatures","seed"],study_outputs,nullable=["seed"]))
        production_outputs=["outputs","source","construction","styleReceipt","scope","receiverModified"]
        production_inputs=["source","protectedFeatures","seed","instruction","producer"]
        assembly.program("style.produce",compile_style_production(assembly.namespace,assembly.operation("style.apply")),
            ordinary_contract("style","produce",production_inputs,production_outputs),creative=True,dependencies=[assembly.operation("style.apply")])
        retained_task("style.produce",ordinary_contract("style","produce-request",production_inputs,production_outputs))
        experiments=prepare_experiments(style)
        for name,experiment in experiments.items():
            label=experiment["source"]
            if label in illustrations:
                experiment["source"]=illustrations[label]
            elif label not in assembly.records["objects"]:
                experiment["source"]=assembly.asset("style/study-subject/"+name,
                    self._represent(label,descriptors,item,style,context,budget,retained=assembly.retained))
            subject_payload=assembly.records["objects"][experiment["source"]]["payload"]
            for path in experiment["controlledPaths"]:
                _pointer(subject_payload,path)
            if experiment.get("registration"):
                for landmark in experiment["registration"]["landmarks"]:
                    _pointer(subject_payload,landmark["referencePath"])
            experiment_dependencies=[profile_id,experiment["source"],pass_operation,assembly.operation("style.study.encode")]
            for variant_name,variant in experiment["variants"].items():
                program,edits=compile_variant(style,experiment,variant,profile_id,bindings)
                variant["operation"]=assembly.program("style.experiment/"+name+"/variant/"+variant_name,program,
                    ordinary_contract("style","experiment-variant",["native","protectedFeatures","seed"],["native","passes","protectedFeatures","receiverModified"],nullable=["seed"]),
                    dependencies=dependencies)
                variant["edits"]=edits
                experiment_dependencies.append(variant["operation"])
            operation="style.experiment/"+name
            program=compile_style_study(assembly.namespace,pass_operation,assembly.operation("style.study.encode"),experiment=experiment)
            program["body"]=L([("current",owned_profile_domain(profile_id,"style"))],Require(
                Q("eq",G(V("current"),"/studyConstruction/experiments/"+pointer_segment(name)),C(experiment)),program["body"],
                "actual-current-owned-comparative-experiment"))
            assembly.program(operation,program,ordinary_contract("style","construct-experiment",["seed"],
                ["artifacts","objects","outputs","source","protectedFeatures","scope","receiverModified"],nullable=["seed"]),
                creative=True,dependencies=experiment_dependencies)
            cross_operation="style/compare-standardized/"+name
            assembly.program(cross_operation,compile_cross_style_study(assembly.namespace,assembly.operation("style.apply"),
                assembly.operation("style.study.encode"),experiment,profile_id,name),
                ordinary_contract("style","compare-standardized",["otherStyle","seed"],
                    ["artifacts","objects","outputs","source","scope","receiverModified"],nullable=["seed"]),
                dependencies=[profile_id,experiment["source"],assembly.operation("style.apply"),assembly.operation("style.study.encode")],creative=True)
            retained_task(operation,ordinary_contract("style","experiment-request",["seed"],study_outputs,nullable=["seed"]))
            cross_task=retained_task(cross_operation,ordinary_contract("style","compare-standardized-request",
                ["otherStyle","seed"],["artifacts","objects","outputs","source","scope","receiverModified"],nullable=["seed"]))
            comparison=assembly.object("style/study-constructor/"+name,"style:study-constructor",{
                **experiment,"title":experiment.get("title",name),"hideInstruction":True,"inputDefaults":{"seed":0},
                "actions":{"Construct comparison":{"operation":operation,"taskOperation":operation+"-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                "independentArtisticAcceptance":"pending"},role="style.grammar",
                binding="/studyConstruction/experiments/"+pointer_segment(name),
                preserve=["actions","independentArtisticAcceptance","hideInstruction","inputDefaults"])
            assembly.content.setdefault("style.studies",[]).append(comparison)
            if any(variant.get("expectedBoundary")!="undetermined" for variant in experiment["variants"].values()):
                assembly.content.setdefault("style.variation",[]).append(comparison)
            assembly.object("style/cross-style/"+name,"style:comparison-workspace",{
                "title":"Compare Art Styles · "+str(experiment.get("title",name)),"hideInstruction":True,
                "inputDefaults":{"seed":0},
                "cooperationSlots":[{"id":"otherStyle","label":"Independent Art Style","semanticRole":"asterion:style/native",
                    "requiredProfile":"K04","requiredOperation":"style.apply","multiple":False,"required":True,
                    "requiredContract":style_apply_contract}],
                "actions":{"Compare independently owned Style":{"operation":cross_operation,"taskOperation":cross_task,
                    "continuationProtocol":"asterion.continuation/1","mode":"creative"}}},
                role="style.studies")
            assembly.object("style/production/"+name,"style:realization-workspace",{
                "title":"Produce artwork · "+str(experiment.get("title",name)),"hideInstruction":True,
                "producerRole":"asterion:native/construction","inputDefaults":{"instruction":"","seed":0},
                "actions":{"Produce with complete Art Style":{"operation":"style.produce","taskOperation":"style.produce-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative",
                    "inputs":{"source":experiment["source"],"protectedFeatures":experiment["protectedFeatures"]}}}},
                role="style.studies")
        if experiments:
            style.setdefault("studyConstruction",{})["experiments"]=experiments

    def _artist(self, assembly, artist, descriptors, item, evidence, context, budget):
        from .knowledge_music_evidence import grounded_artist_observations
        artist.update(grounded_artist_observations(artist, evidence, context=context, budget=budget))
        artist["eras"] = keyed(artist["eras"])
        if artist.get("scoreObservations"):
            fitted = fit_artist_observations([row for row in artist["scoreObservations"] if row["partition"] == "fit"], budget=budget,
                era_policies={key: era["form"] for key, era in artist["eras"].items()})
            for era, grammar in fitted.items():
                existing = artist["eras"].get(era)
                if existing is None:
                    fail("unscoped_artist_era", "Observed musical grammar has no explicitly scoped creative era", era=era)
                fitted_states = {}
                original_states = keyed(existing["form"]["states"])
                for state, values in grammar["form"]["states"].items():
                    if state not in original_states:
                        fail("unacquired_phrase_scope", "An observed form function has no acquired phrase construction", era=era, function=state)
                    fitted_states[state] = {**original_states[state], **values}
                base_form = {key: value for key, value in existing["form"].items() if key != "learnedHistory"}
                fitted_form = {**base_form, **grammar["form"], "states": fitted_states,
                    "requiredFunctions": existing["form"]["requiredFunctions"]}
                artist["eras"][era] = {**existing, **grammar, "form": fitted_form, "pitch": {**existing["pitch"], **grammar["pitch"]},
                    "arrangement": existing["arrangement"], "signalChains": existing["signalChains"]}
        if artist.get("structureObservations"):
            from .knowledge_music import fit_artist_native_structure
            observations = [row for row in artist["structureObservations"] if row["partition"] == "fit"]
            scopes = {observation["era"] for observation in observations}
            for era in scopes:
                if era not in artist["eras"]:
                    fail("unscoped_artist_era", "Aligned musical construction evidence has no actual era scope", era=era)
                artist["eras"][era] = fit_artist_native_structure(observations, era, artist["eras"][era], budget=budget,
                    selection=[row for row in artist["structureObservations"] if row["partition"] == "selection"])
        if artist.get("instrumentObservations"):
            from .knowledge_music import fit_native_articulations
            for era in {observation["era"] for observation in artist["instrumentObservations"]}:
                if era not in artist["eras"]:
                    fail("unscoped_artist_era", "Acoustic acquisition evidence has no actual creative-era scope", era=era)
                artist["eras"][era] = fit_native_articulations([row for row in artist["instrumentObservations"] if row["partition"] == "fit"], era, artist["eras"][era], artist["instrumentFitPolicy"], budget=budget)
        if artist.get("fingerprintObservations"):
            from .knowledge_music import acquire_score_fingerprints
            acquired = acquire_score_fingerprints(artist["fingerprintObservations"], artist["originality"].get("scorePolicies", {}),
                sample_policies=artist["originality"].get("samplePolicies"), budget=budget)
            existing = {record["id"]: record for record in artist["sourceFingerprints"]}
            for record in acquired:
                previous = existing.get(record["id"])
                if previous is not None and previous != record:
                    fail("conflicting_originality_calibration", "A native source fingerprint has conflicting calibration or evidence", fingerprint=record["id"])
                existing[record["id"]] = record
            artist["sourceFingerprints"] = [existing[identity] for identity in sorted(existing)]
        if artist.get("mixObservations"):
            from .knowledge_music_mix import fit_artist_mix
            revised = fit_artist_mix(artist, artist["mixObservations"], evidence, budget=budget)
            for era, chains in revised.items():
                artist["eras"][era]["signalChains"] = chains
        from .knowledge_artist_voice import materialize_artist_voice
        materialize_artist_voice(self,assembly,artist,descriptors,item,evidence,context,budget)
        assembly.object("artist/identity", "artist:identity", artist["identity"], role="artist.identity", binding="/identity")
        for role, labels in (("artist.examples", artist["examples"]), ("artist.demonstrations", artist["demonstrations"])):
            if not labels:
                fail("incomplete_artist_audio", "Artist knowledge requires actual audible examples and demonstrations", role=role)
            for name in labels:
                descriptor = self._represent(name, descriptors, item, artist, context, budget, retained=assembly.retained)
                if not descriptor.get("mime", "").startswith("audio/"):
                    fail("incomplete_artist_audio", "Artist example must be independently playable audio", example=name)
                native = deepcopy(descriptor.get("native", {}))
                if descriptor.get("stems"):
                    native["stems"] = []
                    for stem in descriptor["stems"]:
                        stem_descriptor = self._represent(stem, descriptors, item, artist, context, budget, retained=assembly.retained)
                        stem_id = assembly.asset("artist/stem/" + name + "/" + stem, stem_descriptor)
                        native["stems"].append({"name": stem, "object": stem_id})
                assembly.asset("artist/audio/" + name, {**descriptor, "native": native,
                    **({"stems": native["stems"]} if "stems" in native else {})}, role=role)
        for name, era in artist["eras"].items():
            beat = era["metre"].get("beatUnit")
            tuning = era["pitch"].get("tuning", {})
            if not isinstance(beat, list) or len(beat) != 2 or any(type(v) is not int or v <= 0 for v in beat) or math.gcd(*beat) != 1:
                fail("unavailable_musical_clock", "Artist tempo beat must be an explicit reduced positive whole-note fraction", era=name)
            if type(tuning.get("referencePitch")) is not int or type(tuning.get("semitonesPerOctave")) is not int or tuning["semitonesPerOctave"] <= 0 or finite(tuning.get("referenceFrequencyHz")) <= 0:
                fail("unavailable_musical_tuning", "Artist note realization requires its explicit actual native pitch reference", era=name)
            controls = [{"id": "bars", "label": "Length in bars", "type": "integer", "minimum": 1,
                **({"default": era["form"]["defaultBars"]} if "defaultBars" in era["form"] else {})},
                {"id": "tonic", "label": "Tonic in native pitch units", "type": "integer", **era["pitch"].get("tonicControl", {})},
                {"id": "ticksPerBeat", "label": "Ticks per tempo beat", "type": "integer", "minimum": 1,
                 **({"default": era["rhythmTicksPerBeat"]} if "rhythmTicksPerBeat" in era else {})},
                {"id": "tempoBeatsPerMinute", "label": "Tempo", "type": "number", "units": "beats/min", "minimum": 0,
                 **era.get("tempoControl", {})}]
            assembly.object("artist/grammar/" + name, "artist:musical-grammar", {**era, "id": name,
                "producerRole": "asterion:sound/score", "parameterControls": controls,
                "hideInstruction":True,"inputDefaults":{"seed":0},
                "actions": {"Audition composition": {"operation": "artist.audition",
                    "taskOperation":"artist.audition-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs": {"era": name}}}}, role="artist.grammar",
                binding="/eras/" + pointer_segment(name), preserve=["id", "actions", "producerRole", "parameterControls","hideInstruction","inputDefaults"])
        self._studies(assembly, artist, descriptors, item, context, budget, "artist", "studies")
        self._studies(assembly, artist, descriptors, item, context, budget, "artist", "variation")
        profile_id = assembly.identity("asterion.profile")
        if not assembly.has_operation("artist.articulate"):
            from .knowledge_music import compile_artist_articulate
            assembly.program("artist.articulate", compile_artist_articulate(artist, profile_id), artist_articulation_contract(), dependencies=[profile_id])
        if not assembly.has_operation("artist.source-extent"):
            from .knowledge_music import compile_artist_source_extent
            assembly.program("artist.source-extent", compile_artist_source_extent(artist, profile_id),
                ordinary_contract("artist", "source-extent", ["era"], ["renderTailSeconds", "evidence", "scope"]), dependencies=[profile_id])
        extent_contract = assembly.operation_contract("artist.source-extent")
        if set(extent_contract["inputs"]) != {"era"} or set(extent_contract["outputs"]) != {"renderTailSeconds", "evidence", "scope"}:
            fail("incompatible_Artist_source_extent", "Owned source support must retain its exact tail, evidence and scope boundary")
        articulation_contract = assembly.operation_contract("artist.articulate")
        if set(articulation_contract["inputs"]) != {"performance"} or set(articulation_contract["outputs"]) != {"waveform"} or \
                articulation_contract["inputs"]["performance"]["semantic_id"] != "asterion:sound/performance" or \
                articulation_contract["outputs"]["waveform"]["semantic_id"] != "asterion:audio/waveform":
            fail("incompatible_Artist_source", "Owned Artist source must retain the actual performance and waveform boundary")
        if not assembly.has_operation("artist.compose"):
            assembly.program("artist.compose", compile_artist(artist, profile_id), ordinary_contract("artist", "compose", ["era", "bars", "tonic", "ticksPerBeat", "seed"],
                ["era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"]), creative=True, dependencies=[profile_id])
        assembly.program("artist.develop", compile_artist(artist, profile_id, supplied_motif=True),
            artist_development_contract(), creative=True, dependencies=[profile_id])
        if not assembly.has_operation("artist.search"):
            assembly.program("artist.search", compile_artist(artist, profile_id, search_only=True),
                ordinary_contract("artist", "search", ["era", "bars", "tonic", "ticksPerBeat", "seed"],
                    ["found", "score", "winningForm", "attempts", "candidates", "branches", "wholeFormGraphExhausted", "globalMaterialInfeasibilityProved",
                     "resourceLimit", "frontier", "seenForms", "retainedFormStates", "sourcePolicy", "scope", "continuation"]), creative=True, dependencies=[profile_id])
        if not assembly.has_operation("artist.compose-task"):
            task_operation = assembly.identity("mechanism/artist.compose-task")
            assembly.program("artist.compose-task", compile_artist(artist, profile_id, task_operation=task_operation),
                ordinary_contract("artist", "compose-task", ["protocol", "request", "context", "task", "nativeState", "continuation", "streams", "artifacts", "operationSeed"],
                    ["protocol", "status", "phase", "nativeState", "continuation", "retainedArtifacts"], nullable=["nativeState", "continuation"]), dependencies=[profile_id])
        compose_contract = assembly.operation_contract("artist.compose")
        if set(compose_contract["inputs"]) != {"era", "bars", "tonic", "ticksPerBeat", "seed"} or set(compose_contract["outputs"]) != {
                "era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"}:
            fail("incompatible_Artist_construction", "Owned Artist composition must preserve its exact native score and retained structure contract")
        profile_id = assembly.identity("asterion.profile")
        assembly.program("artist.audition", compile_artist_audition(assembly.namespace, profile_id, assembly.operation("artist.compose"), assembly.operation("artist.source-extent")),
            ordinary_contract("artist", "audition", ["era", "bars", "tonic", "ticksPerBeat", "tempoBeatsPerMinute", "producer", "seed"],
                ["nativeScore", "outputs", "objects", "scoreObject", "constructionReceipt", "scope", "receiverModified"]), creative=True,
            dependencies=[profile_id, assembly.operation("artist.compose"), assembly.operation("artist.source-extent"), assembly.operation("artist.articulate")])
        assembly.program("artist.audition-development",
            compile_artist_audition(assembly.namespace, profile_id, assembly.operation("artist.develop"),
                assembly.operation("artist.source-extent"), supplied_motif=True),
            artist_development_contract(audition=True), creative=True,
            dependencies=[profile_id, assembly.operation("artist.develop"), assembly.operation("artist.source-extent"), assembly.operation("artist.articulate")])
        assembly.program("artist.prepare-development",
            compile_artist_audition(assembly.namespace, profile_id, assembly.operation("artist.develop"),
                assembly.operation("artist.source-extent"), supplied_motif=True, prepare_only=True),
            artist_development_contract(prepared=True), creative=True,
            dependencies=[profile_id, assembly.operation("artist.develop"), assembly.operation("artist.source-extent"), assembly.operation("artist.articulate")])

        from .knowledge_artist_study import compile_artist_task, compile_artist_era_study
        for operation in ("artist.audition","artist.audition-development"):
            task=operation+"-task"
            task_id=assembly.identity("mechanism/"+task)
            assembly.program(task,compile_artist_task(assembly.namespace,assembly.operation(operation),task_id),
                ordinary_contract("artist",task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation(operation)])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",
                requestContract=assembly.operation_contract(operation))
        for identity,study in keyed(artist.get("studyConstruction",{}).get("experiments",{})).items():
            if not study.get("motif") or not study.get("evidence") or any(key not in study for key in
                    ("bars","tonic","ticksPerBeat","tempoBeatsPerMinute")):
                continue
            choices=[{"value":key,"label":era.get("title",key)} for key,era in artist["eras"].items()]
            controls=[{"id":"era","label":"Creative era","type":"choice","options":choices,"default":choices[0]["value"]}]
            controls += [{"id":key,"label":label,"type":"number" if key=="tempoBeatsPerMinute" else "integer","default":study[key]}
                for key,label in (("bars","Bars"),("tonic","Tonic"),("ticksPerBeat","Ticks per beat"),("tempoBeatsPerMinute","Tempo"))]
            assembly.object("artist/motif-development/"+identity,"artist:development-workspace",{
                "title":study.get("title","Develop equivalent musical material"),"producerRole":"asterion:sound/score","hideInstruction":True,
                "inputDefaults":{"seed":0,**{control["id"]:control["default"] for control in controls}},"parameterControls":controls,
                "evidence":study["evidence"],"actions":{"Develop retained motif":{"operation":"artist.audition-development",
                    "taskOperation":"artist.audition-development-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs":{"motif":study["motif"]}}}},role="artist.studies")
        if len(artist["eras"])>1:
            contract=ordinary_contract("artist","compare-eras",["firstEra","secondEra","bars","tonic","ticksPerBeat",
                "tempoBeatsPerMinute","motif","producer","seed"],["objects","outputs","leftScore","rightScore","scope","receiverModified"])
            assembly.program("artist.compare-eras",compile_artist_era_study(assembly.namespace,assembly.operation("artist.audition-development")),
                contract,dependencies=[assembly.operation("artist.audition-development")],creative=True)
            task="artist.compare-eras-task"
            task_id=assembly.identity("mechanism/"+task)
            assembly.program(task,compile_artist_task(assembly.namespace,assembly.operation("artist.compare-eras"),task_id),
                ordinary_contract("artist",task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation("artist.compare-eras")])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",requestContract=contract)
            for identity,study in keyed(artist.get("studyConstruction",{}).get("experiments",{})).items():
                if not study.get("motif") or not study.get("evidence") or any(key not in study for key in
                        ("bars","tonic","ticksPerBeat","tempoBeatsPerMinute")):
                    continue
                choices=[{"value":key,"label":era.get("title",key)} for key,era in artist["eras"].items()]
                controls=[{"id":key,"label":label,"type":"choice","options":choices,"default":default}
                    for key,label,default in (("firstEra","First era",choices[0]["value"]),("secondEra","Second era",choices[1]["value"]))]
                controls += [{"id":key,"label":label,"type":"number" if key=="tempoBeatsPerMinute" else "integer","default":study[key]}
                    for key,label in (("bars","Bars"),("tonic","Tonic"),("ticksPerBeat","Ticks per beat"),("tempoBeatsPerMinute","Tempo")) if key in study]
                assembly.object("artist/era-comparison/"+identity,"artist:comparison-workspace",{
                    "title":study.get("title","Matched musical material"),"producerRole":"asterion:sound/score","hideInstruction":True,
                    "inputDefaults":{"seed":0,**{control["id"]:control["default"] for control in controls}},"parameterControls":controls,
                    "evidence":study["evidence"],"actions":{"Compare creative eras":{"operation":"artist.compare-eras",
                        "taskOperation":task,"continuationProtocol":"asterion.continuation/1","mode":"creative","inputs":{"motif":study["motif"]}}}},
                    role="artist.variation")

    def _motion(self, assembly, motion, descriptors, item, evidence, context, budget):
        from .knowledge_motion_force_envelope import (PORT as FORCE_ENVELOPE, SOFT_PORT as SOFT_ENVELOPE,
            owned_force_envelope, owned_soft_target_envelope)
        from .knowledge_motion_temporal import (CYCLIC,FINITE,RESPONSIVE,validate_temporal_driver,validate_context_timeline,
            temporal_sample_program,temporal_sample_contract,response_program,response_contract,remap_program,remap_contract,
            timeline_study_program,timeline_study_contract,retained_motion_task,
            composite_timeline_program,composite_timeline_contract,file_physical_operations)
        validate_context_timeline(motion)
        drivers = keyed(motion["drivers"])
        if not drivers:
            fail("unacquired_motion", "Motion has no actual native time field")
        for identity, driver in drivers.items():
            if driver.get("acquisition") is not None:
                from .knowledge_motion_acquisition import acquire_motion_driver
                source = driver["acquisition"]
                acquired = acquire_motion_driver(source["tracks"], source["basis"], source["policy"], evidence=evidence, context=context, budget=budget)
                if acquired["native"] is None:
                    fail("unresolved_motion_acquisition", "Actual source evidence retains competing or unidentified native Motion readings", driver=identity, acquisition=acquired)
                driver.update(acquired["native"])
                driver["acquisitionRecord"] = acquired
            elif driver.get("observations"):
                from .knowledge_motion_acquisition import grounded_motion_evidence
                grounded, untouched = grounded_motion_evidence(driver["observations"], evidence,
                    schema="asterion.motion-observation/1", context=context, budget=budget)
                fit = fit_periodic_observations([row for row in grounded if row["partition"] == "fit"], period=driver["period"], order=driver["fitOrder"],
                    regularization=driver.get("regularization", 0), budget=budget)
                fit["fit"]["untouchedTestWorks"] = untouched
                driver.update(fit)
            if driver.get("physicalAcquisition") is not None:
                from .knowledge_motion_acquisition import grounded_motion_evidence, fit_motion_physical_parameters, observe_heldout_motion_physics
                source = driver["physicalAcquisition"]
                grounded, untouched = grounded_motion_evidence(source["observations"], evidence,
                    schema="asterion.motion-physical-measurement/1", context=context, budget=budget)
                fitting = [row for row in grounded if row["partition"] == "fit"]
                selection = [row for row in grounded if row["partition"] == "selection"]
                fitted = fit_motion_physical_parameters(fitting, source["model"], source["policy"], budget=budget)
                fitted["untouchedTestWorks"] = untouched
                if fitted["state"] != "native-physical-parameters-fitted":
                    fail("unresolved_motion_physics", "Actual force and response evidence does not identify a unique native physical interpretation", driver=identity, acquisition=fitted)
                heldout = observe_heldout_motion_physics(fitted, fitting, selection, source["policy"], budget=budget)
                fitted["independentObservations"] = heldout
                if heldout["state"] != "verified-heldout-force-equations":
                    fail("unverified_motion_physics", "Actual disjoint observed force equations must support physical parameter binding", driver=identity, acquisition=fitted)
                bindings = source["bindings"]
                if set(bindings) != set(fitted["parameters"]):
                    fail("incomplete_motion_physical_binding", "Every acquired physical parameter needs its actual native operative destination", driver=identity)
                assigned = set()
                for parameter, destinations in bindings.items():
                    if not isinstance(destinations, list) or not destinations:
                        fail("incomplete_motion_physical_binding", "An acquired parameter has no actual operative destination", parameter=parameter)
                    for destination in destinations:
                        pointer = destination["pointer"]
                        if pointer in assigned or not pointer.startswith("/") or pointer.split("/")[1] not in (
                                "stiffness", "damping", "contactResidualScale", "compliance", "stateLaw", "materialResponse"):
                            fail("invalid_motion_physical_binding", "Acquired physical values may bind only their declared actual driver response fields", pointer=pointer)
                        assigned.add(pointer)
                        if canonical(at_pointer(driver, pointer)) != canonical(destination["expected"]):
                            fail("stale_motion_physical_binding", "The actual native parameter destination changed before acquisition assembly", pointer=pointer)
                        value = fitted["parameters"][parameter]
                        if value["units"] != destination["units"]:
                            fail("incompatible_motion_physical_binding", "Actual parameter units differ from their native destination", pointer=pointer)
                        parent_pointer, component = pointer.rsplit("/", 1)
                        parent = at_pointer(driver, parent_pointer)
                        component = component.replace("~1", "/").replace("~0", "~")
                        if isinstance(parent, list):
                            parent[int(component)] = value["value"]
                        else:
                            parent[component] = value["value"]
                driver["physicalAcquisitionRecord"] = fitted
            driver=validate_temporal_driver(driver)
            drivers[identity]=driver
            if driver.get("representation") not in ("native-2d", "native-3d", "appearance"):
                fail("incomplete_motion", "Motion driver must retain its actual native representation domain", driver=identity)
            variation = driver.get("intensityVariation")
            if variation is not None:
                interval = variation.get("interval") if isinstance(variation, dict) else None
                if (not isinstance(interval, list) or len(interval) != 2 or
                        variation.get("mode") != "harmonic-amplitude" or driver.get("basis") != "harmonic" or
                        driver.get("effect") not in ("displacement", "soft-trajectory", "opacity", "flow", "pigment") or
                        driver.get("stateLaw") is not None or any(type(value) not in (int, float) for value in interval) or
                        not 0 <= finite(interval[0]) <= 1 <= finite(interval[1])):
                    fail("invalid_motion_intensity", "A task amplitude interval must be authored for an actual admissible harmonic field", driver=identity)
            if driver.get(FORCE_ENVELOPE) is not None:
                driver[FORCE_ENVELOPE] = owned_force_envelope(driver, evidence)
            if driver.get(SOFT_ENVELOPE) is not None:
                driver[SOFT_ENVELOPE] = owned_soft_target_envelope(driver, evidence)
            actions={"Evaluate field":"motion.evaluate"}
            if driver["timeDomain"]=="cyclic":
                actions["Inspect trajectory"]="motion.trace"
            elif driver["timeDomain"]=="finite":
                actions["Inspect native interval"]={"operation":"motion.sample-timeline",
                    "inputs":{"times":sorted(set([v for segment in driver["segments"] for v in (segment["start"],segment["end"])]))}}
            variation={}
            if "variationBounds" in driver:
                from .knowledge_motion_variation import OPERATION,validate_variation
                bounds=validate_variation(driver["variationBounds"])
                if driver.get("units") not in ("rad",["rad"]):
                    fail("invalid_motion_variation","Signed angle variation belongs to one native radian field",driver=identity)
                actions["Inspect permitted amplitude variation"]=OPERATION
                variation={"amplitudeControl":{"operation":OPERATION,"driver":identity,"minimum":bounds["minimumAmplitudeScale"],
                    "maximum":bounds["maximumAmplitudeScale"],"default":1.0,"requiresExactObservationClock":True}}
            assembly.object("motion/dynamics/" + identity, ("motion:periodic-field" if driver["timeDomain"]=="cyclic" else "motion:"+driver["timeDomain"]+"-field"), {**driver, "id": identity,
                "actions":actions,**variation}, role="motion.dynamics", binding="/drivers/" + pointer_segment(identity),
                preserve=["id","actions","demonstrations","amplitudeControl"])
        motion["drivers"] = drivers
        retargeting = motion.get("retargeting",{})
        prototypes = keyed(retargeting.get("prototypes",{}))
        if set(prototypes)-set(drivers):
            fail("incomplete_motion_correspondence", "A source prototype must belong to an actual Motion driver")
        all_cyclic=all(driver["timeDomain"]=="cyclic" for driver in drivers.values())
        full_retarget=bool(retargeting) and set(prototypes)==set(drivers) and all_cyclic
        prototype_objects = {}
        for identity, descriptor_name in prototypes.items():
            if not isinstance(descriptor_name, str) or not descriptor_name:
                fail("unacquired_motion_prototype", "A Motion prototype must resolve an actual owned native representation", driver=identity)
            descriptor = self._represent(descriptor_name, descriptors, item, motion, context, budget, retained=assembly.retained)
            native = descriptor.get("native", {})
            if not any(native.get(field) for field in ("paths", "regions", "vertices", "layers", "controls")):
                fail("unacquired_motion_prototype", "Retargeting needs actual native source construction and anchors, not only a rendered loop", driver=identity)
            prototype_objects[identity] = assembly.asset("motion/prototype/" + identity, descriptor)
            rule = drivers[identity].get("retarget")
            if not isinstance(rule, dict) or type(rule.get("required")) is not bool:
                fail("unacquired_motion_correspondence", "A driver must own its actual required-role and retargeting scope", driver=identity)
        retargeting["prototypes"] = prototype_objects
        assembly.object("motion/identity", "motion:identity", motion["identity"], role="motion.identity", binding="/identity")
        examples=list(dict.fromkeys([*motion.get("loops",()),*motion.get("sequences",())]))
        if not examples:
            fail("incomplete_motion_examples", "Motion needs one actual representative cycle or sequence")
        loop_objects = {}
        for name in examples:
            loop_objects[name] = assembly.asset("motion/loop/" + name, self._represent(name, descriptors, item, motion, context, budget, retained=assembly.retained), role="motion.loops")
        motion["loopObjects"] = loop_objects
        for identity, driver in drivers.items():
            examples = driver.get("exampleLoops", list(loop_objects))
            if any(example not in loop_objects for example in examples):
                fail("unavailable_motion_example", "Native phase inspection references no actual owned cyclic work", driver=identity)
            assembly.records["objects"][assembly.identity("motion/dynamics/" + identity)]["payload"]["demonstrations"] = [loop_objects[name] for name in examples]
        motion["interactions"] = keyed(motion.get("interactions",{}))
        for identity, interaction in motion["interactions"].items():
            if not interaction.get("ports") or not interaction.get("type"):
                fail("incomplete_motion_interaction", "Motion interaction must name actual native region/field participants")
            assembly.object("motion/interaction/" + identity, "motion:interaction", interaction, role="motion.interactions", binding="/interactions/" + pointer_segment(identity))
            relation_id = assembly.record("relations", "motion/relation/" + identity, interaction["type"], interaction)
            assembly.native_bindings.append({"table": "relations", "id": relation_id, "source": "/interactions/" + pointer_segment(identity), "target": "/payload", "preserve": []})
        if motion.get("variation"):
            self._studies(assembly, motion, descriptors, item, context, budget, "motion", "variation")
        profile_id = assembly.identity("asterion.profile")
        mechanical_operation = None
        mechanical_policy = motion.get("compositionPolicy", {}).get("mechanics")
        file_physical_operations(assembly,motion,profile_id)
        if mechanical_policy is not None and all_cyclic:
            from .knowledge_motion import mechanics_program, MECHANICAL_CYCLE_OUTPUTS
            mechanical_operation = assembly.program("motion.mechanical-cycle", mechanics_program(mechanical_policy),
                ordinary_contract("motion", "mechanical-cycle", ["initial", "stateScale", "fixed", "steps"], MECHANICAL_CYCLE_OUTPUTS))
        assembly.program("motion.evaluate", compile_motion(motion, profile_id), ordinary_contract("motion", "evaluate", ["time"], ["time", "drivers", "scope", "receiverModified"]),
            dependencies=[profile_id])
        assembly.program("motion.sample-timeline",temporal_sample_program(profile_id),temporal_sample_contract(),dependencies=[profile_id])
        assembly.program("motion.remap-fields",remap_program(profile_id),remap_contract(),dependencies=[profile_id])
        if any(driver["timeDomain"]=="responsive" for driver in drivers.values()):
            assembly.program("motion.respond",response_program(motion,profile_id),response_contract(),dependencies=[profile_id])
            assembly.program("motion.composite-timeline",
                composite_timeline_program(assembly.namespace,assembly.operation("motion.respond"),assembly.operation("motion.sample-timeline"),drivers),
                composite_timeline_contract(),dependencies=[profile_id,assembly.operation("motion.respond"),assembly.operation("motion.sample-timeline")])
        if all_cyclic:
            assembly.program("motion.compose", compile_motion_compose(motion, profile_id, mechanical_operation), ordinary_contract("motion", "compose",
                ["sources", "systems", "framesPerSecond", "maximumDuration"],
                ["period", "frameCount", "framesPerSecond", "periodSchedule", "physical", "kinematic", "seams", "conflicts", "state", "duplicateEndpointFrame", "requiredVerification"]),
                dependencies=[profile_id, *([mechanical_operation] if mechanical_operation is not None else [])])
        if any(driver["timeDomain"]=="cyclic" for driver in drivers.values()):
            assembly.program("motion.trace", compile_motion_trace(profile_id), ordinary_contract("motion", "trace", ["driver", "samples", "start", "end"],
                ["driver", "period", "points", "frame", "units", "scope", "includesInspectionEndpoint"]), dependencies=[profile_id])
        if any("variationBounds" in driver for driver in drivers.values()):
            from .knowledge_motion_variation import OPERATION,contract as variation_contract,program as variation_program
            assembly.program(OPERATION,variation_program(profile_id),variation_contract(),dependencies=[profile_id])
        if full_retarget:
            from .knowledge_motion_retarget import compile_motion_retarget
            assembly.program("motion.retarget", compile_motion_retarget(motion, profile_id), ordinary_contract("motion", "retarget",
                ["receiver", "correspondence", "receiverState", "correspondenceState", "drivers"], ["state", "mapped", "missing", "missingDependencies", "source", "receiver", "correspondence",
                    "receiverModified", "sourceAuthorityUnchanged", "empiricalMorphologyAcceptance"], nullable=["receiver", "correspondence", "receiverState", "correspondenceState", "drivers"]),
                dependencies=[profile_id, *prototype_objects.values()])
            from .knowledge_motion import compile_motion_mechanical_fields, mechanical_fields_contract
            assembly.program("motion.mechanical-fields", compile_motion_mechanical_fields(motion, profile_id, assembly.operation("motion.retarget")),
                mechanical_fields_contract(), dependencies=[profile_id, assembly.operation("motion.retarget")])
            from .knowledge_motion_samples import compile_motion_samples, sample_contract
            assembly.program("motion.sample-fields", compile_motion_samples(assembly.operation("motion.mechanical-fields")),
                sample_contract(),
                dependencies=[profile_id, assembly.operation("motion.mechanical-fields")])
            from .knowledge_motion_closure import compile_motion_cycle_verification
            assembly.program("motion.verify-cycle", compile_motion_cycle_verification(motion, profile_id, assembly.operation("motion.retarget")),
                ordinary_contract("motion", "verify-cycle", ["observation"], ["state", "complete", "localCoherent", "obligations", "phaseClocks", "source", "receiver",
                    "observationDigest", "clock", "inputAuthority", "canonicalAdmission", "empiricalAcceptance"]), dependencies=[profile_id, assembly.operation("motion.retarget")])

        def retain_study(name,source,request_contract,respond=False):
            assembly.program(name,timeline_study_program(assembly.namespace,assembly.operation(source),responsive=respond,drivers=drivers),
                request_contract,dependencies=[assembly.operation(source)],creative=True)
            task=name+"-task";task_id=assembly.identity("mechanism/"+task)
            assembly.program(task,retained_motion_task(assembly.namespace,assembly.operation(name),task_id),
                ordinary_contract("motion",task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation(name)])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",requestContract=request_contract)
        retain_study("motion.timeline-study","motion.sample-timeline",timeline_study_contract())
        if assembly.has_operation("motion.respond"):
            retain_study("motion.response-study","motion.respond",timeline_study_contract(True),True)
        for name,driver in drivers.items():
            if driver["timeDomain"]=="finite":
                interval=driver["interval"]
                times=sorted(set([value for segment in driver["segments"] for value in (segment["start"],segment["end"])]))
                assembly.object("motion/inspect/"+name,"motion:temporal-workspace",{
                    "title":"Finite trajectory · "+name,"hideInstruction":True,"actions":{"Inspect actual finite motion":{
                    "operation":"motion.timeline-study","taskOperation":"motion.timeline-study-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs":{"times":times}}}},role="motion.temporal.studies")
            elif driver["timeDomain"]=="cyclic":
                duration=driver["period"][0]/driver["period"][1]
                assembly.object("motion/inspect/"+name,"motion:temporal-workspace",{
                    "title":"Cycle · "+name,"hideInstruction":True,"actions":{"Inspect complete cycle":{
                    "operation":"motion.timeline-study","taskOperation":"motion.timeline-study-task","continuationProtocol":"asterion.continuation/1",
                    "mode":"creative","inputs":{"times":[0.,duration/4,duration/2,3*duration/4,duration]}}}},role="motion.temporal.studies")
        for identity,study in keyed(motion.get("responseStudies",{})).items():
            if not study.get("segments") or not study.get("evidence"):continue
            if not assembly.has_operation("motion.respond"):continue
            assembly.object("motion/response/"+identity,"motion:response-workspace",{
                "title":study.get("title","Responsive motion"),"hideInstruction":True,"evidence":study["evidence"],
                "actions":{"Advance actual coupled response":{"operation":"motion.response-study","taskOperation":"motion.response-study-task",
                    "continuationProtocol":"asterion.continuation/1","mode":"creative","inputs":{
                    "start":study.get("start",0.),"initialState":study.get("initialState"),"segments":study["segments"]}}}},
                role="motion.temporal.studies")

    def _taxonomy(self, assembly, taxonomy, descriptors, item, evidence, context, budget):
        profile_id = assembly.identity("asterion.profile")
        families = keyed(taxonomy["families"])
        terms = keyed(taxonomy["terms"])
        for name, family in families.items():
            if family["scope"] not in ("subject", "image") or family.get("canonicalID", name) != name:
                fail("invalid_canonical_family", "Recognition family changed its canonical identity or scope", family=name)
            assembly.object("taxonomy/family/" + name, "taxonomy:family", family)
        for name, term in terms.items():
            if term["family"] not in families or term.get("canonicalID", name) != name:
                fail("invalid_canonical_term", "Recognition term changed identity or lost its native family", term=name)
            _taxonomy_interval(term.get("range"))
            term["canonicalID"] = name
            assembly.object("taxonomy/term/" + name, "taxonomy:term", term)
        candidates = keyed(taxonomy.pop("candidates"))
        for name, candidate in candidates.items():
            if candidate.get("identity", name) != name:
                fail("invalid_candidate_identity", "Taxonomy candidate identity changed")
            association = candidate.get("character")
            status = candidate.get("associationStatus", "unassociated" if association is None else "associated")
            if status not in ("unassociated", "associated", "conflicted", "unknown") or (status == "associated" and association is None):
                fail("invalid_character_association", "A resolved canonical association requires an independent Character target")
            if association is not None and (not isinstance(association, dict) or
                    any(not association.get(key) for key in ("namespace", "revision", "object"))):
                fail("unversioned_character_association", "Character association must pin an independent actual file revision")
            if candidate.get("comparisonSource") == "sheet":
                fail("discontinued_authority", "Recognition comparison authority must be a Character file")
            for family, attribute in candidate.get("attributes", {}).items():
                if family not in families:
                    fail("unknown_canonical_family", "Candidate attribute references an unadmitted family", family=family)
                has_range = _taxonomy_interval(attribute.get("range"))
                if not isinstance(attribute.get("values", []), list):
                    fail("invalid_canonical_attribute", "Canonical term alternatives must be a list", family=family)
                if attribute.get("status") == "known" and (not isinstance(attribute.get("evidence"), list)
                        or not attribute["evidence"] or not (attribute.get("values") or has_range)):
                    fail("unsupported_canonical_fact", "Canonical recognition requires actual evidence and a value or range")
                if families[family]["scope"] != "subject" or attribute.get("status") not in ("known", "unknown", "conflicted", "inapplicable"):
                    fail("invalid_canonical_attribute", "Character attributes require subject scope and a canonical evidence state", family=family)
                if any(value not in terms or terms[value]["family"] != family or
                       (candidate.get("lifecycle") != "retired" and terms[value].get("lifecycle") == "retired")
                       for value in attribute.get("values", ())):
                    fail("unknown_canonical_term", "Candidate attribute uses a term outside its canonical family", family=family)
            entry_state = {**candidate, "identity": name,
                "associationStatus": status}
            entry_state.pop("revision", None)
            # This is the canonical entry's own content revision, not an invented
            # revision of its independently authoritative Character file.
            entry_state["revision"] = digest(entry_state)
            assembly.object("taxonomy/candidate/" + name, "taxonomy:candidate", entry_state)
        # Optional exact comparator evidence must be separately allocated in
        # the owner's acquired source. Perception confidence never supplies it.
        exact_constraints={}
        for name, constraint in keyed(taxonomy.pop("exactConstraints", {})).items():
            family=constraint.get("family")
            observation=constraint.get("observation")
            roots=constraint.get("evidence")
            if (family not in families or families[family].get("scope")!="subject" or
                    families[family].get("comparability", {}).get("exactDiscreteDisjoint") is not True or
                    constraint.get("predicate")!="exact-discrete-disjoint" or not constraint.get("subject") or
                    not isinstance(observation,dict) or observation.get("subject")!=constraint["subject"] or
                    observation.get("family")!=family or observation.get("status")!="accepted" or
                    observation.get("visibility")!="visible" or observation.get("applicability")!="applicable" or
                    not observation.get("source") or not observation.get("support") or
                    not isinstance(observation.get("values"),list) or not observation["values"] or
                    any(value not in terms or terms[value]["family"]!=family for value in observation["values"]) or
                    not isinstance(roots,list) or not roots or any(root not in item.evidence_roots for root in roots)):
                fail("unacquired_exact_candidate_constraint","Exact pruning requires enrolled evidence, signed comparability, and the complete actual observation",constraint=name)
            exact_constraints.setdefault(family,[]).append(assembly.object("taxonomy/exact-constraint/"+name,
                "taxonomy:exact-candidate-constraint",constraint))
        taxonomy["exactConstraintObjects"]=exact_constraints
        taxonomy["families"], taxonomy["terms"] = families, terms
        taxonomy["candidateObjects"] = {"table": "objects", "nativeType": "taxonomy:candidate", "count": len(candidates),
                                        "index": "canonical-semantic-map", "graphAuthority": "independent-Character-files"}
        taxonomy["subjectOrder"] = taxonomy_order(taxonomy)
        taxonomy["sceneryOrder"] = taxonomy_order(taxonomy, scenery=True)
        assembly.program("taxonomy.traverse", compile_taxonomy(taxonomy, profile_id), ordinary_contract("taxonomy", "traverse", ["subject", "observations", "sceneryOnly"],
            ["rows", "canonicalFactsAssertedVisible", "subject", "state"], nullable=["subject"]), dependencies=[profile_id])
        assembly.program("taxonomy.page", compile_taxonomy_page(taxonomy, profile_id), ordinary_contract("taxonomy", "page", ["revision", "limit", "cursor"],
            ["entries", "next_cursor", "revision", "complete", "count", "canonical_order"], nullable=["cursor"]), dependencies=[profile_id])
        # A collection must account for the complete declared canonical
        # population. Retired entries remain explicit exclusions; filtering
        # them while reporting the all-identity count loses cursor integrity.
        assembly.program("taxonomy.collection-page", compile_taxonomy_page(taxonomy, profile_id, include_retired=True),
            ordinary_contract("taxonomy", "collection-page", ["revision", "limit", "cursor"],
                ["entries", "next_cursor", "revision", "complete", "count", "canonical_order"], nullable=["cursor"]), dependencies=[profile_id])
        assembly.program("taxonomy.compare-page", compile_taxonomy_compare(taxonomy, profile_id), ordinary_contract("taxonomy", "compare-page", ["subject", "observations", "candidates"],
            ["subject", "candidates", "eliminated", "identity", "completion", "unknownKnowledgeDoesNotEliminate"]), dependencies=[profile_id, *[identity for ids in exact_constraints.values() for identity in ids]])
        assembly.program("taxonomy.update", compile_taxonomy_update(taxonomy, assembly.namespace, item.authority),
            ordinary_contract("taxonomy", "update", ["revision", "object", "expectedEntryRevision", "changes", "evidence", "retention", "intent"],
                ["state", "entry", "patch", "published", "characterAuthorityUnchanged", "candidateRevision"]),
            effects=["taxonomy:entry-maintenance"])
        assembly.program("taxonomy.reconcile", compile_taxonomy_reconciliation(taxonomy, assembly.namespace, item.authority, profile_id),
            ordinary_contract("taxonomy", "reconcile", ["before", "candidate", "affected"],
                ["complete", "valid", "witnesses", "validationScope", "empiricalIdentityRecognition"]), dependencies=[profile_id])
        assembly.data["mandatoryReconciliation"] = ["taxonomy.reconcile"]
        assembly.content.clear()


def providers(evidence_resolver, **options):
    return {derivative: KnowledgeProvider(derivative, evidence_resolver, **options) for derivative in sorted(KNOWLEDGE)}
