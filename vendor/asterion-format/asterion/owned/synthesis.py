"""Concrete E09-owned new-architecture acquisition and neutral construction.

The source file proposes the executable graph and its native contracts. This
host component performs only the explicitly granted acquisition, exact chunk
import and existing construction/evaluation effects. New acquired bytes enter
the constructor as temporary pinned inputs; they never masquerade as content
of its earlier immutable revision or as accepted operational intelligence.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
from pathlib import Path

from .bundle import OwnedBundle, read_record, source_closure
from .contracts import OwnedFault, digest
from .graph_contract import GraphArchitecture, integer
from .graph_training import acquire_graph, validate_acquisition_plan
from .ownership import MemoryOwner
from .portable_creator import NativeConstructionProvider


def imported_graph_assets(backend, model_root, expected_revision, budget, *, maximum_manifest_bytes):
    """Import actual trained native parameters through the existing host API."""
    root = Path(model_root).resolve()
    manifest_path = root/"manifest.json"
    if not 0 < manifest_path.stat().st_size <= maximum_manifest_bytes:
        raise OwnedFault("resource_exhausted", "Actual acquired graph manifest exceeds its inspection grant")
    manifest = read_record(manifest_path)
    if digest(manifest) != expected_revision or manifest.get("origin") != "asterion-developed" or manifest.get("state") not in ("trained_candidate", "accepted") or manifest.get("steps", 0) <= 0 or manifest.get("sources") != source_closure():
        raise OwnedFault("invalid_acquisition", "Native acquisition artifact is not the exact owned learned candidate")
    architecture = GraphArchitecture.from_record(manifest["architecture"])
    assets = {}
    for name, descriptor in manifest["parameters"].items():
        acquisition = manifest["parameter_acquisition"].get(name, {})
        if not acquisition.get("updates") or not acquisition.get("evidence") or not acquisition.get("objectives"):
            raise OwnedFault("unacquired_path", "An actual synthesized graph parameter has not acquired its required source intelligence", parameter=name)
        path = (root/"chunks"/descriptor["sha256"]).resolve()
        if path.parent != root/"chunks" or descriptor["dtype"] != "f32le" or descriptor["shape"] != architecture.parameters[name]["shape"]:
            raise OwnedFault("corrupt_closure", "Actual acquired parameter path/representation differs")
        imported = backend._request({"method":"nativeImport", "path":str(path), "mime":"application/octet-stream",
            "filename":name+".f32", "maximumBytes":descriptor["bytes"], "expectedSha256":descriptor["sha256"],
            "purpose":"explicitly granted immutable acquired graph input"}, budget)
        if imported.get("sha256") != descriptor["sha256"] or imported.get("size") != descriptor["bytes"] or imported.get("receiverUnchanged") is not True:
            raise OwnedFault("corrupt_closure", "Actual host input differs from its owned acquired bytes")
        handle = {key:imported[key] for key in ("namespace", "revision", "object", "lease", "lease_epoch", "generation", "selector")}
        info = backend._request({"method":"nativeQuery", "operation":"resourceInfo", "id":handle["object"],
            **{key:value for key,value in handle.items() if key != "object"}}, budget)["info"]
        if info["sha256"] != descriptor["sha256"] or info["size"] != descriptor["bytes"]:
            raise OwnedFault("stale_receipt", "Task-local acquired resource changed its actual pinned identity")
        asset_name = expected_revision+"/"+name
        assets[asset_name] = {"origin":"asterion-developed", "state":manifest["state"], "model":expected_revision,
            "profile":architecture.profile, "resource":handle, "descriptor":{**descriptor, "dtype":"<f4", "chunks":info["chunks"]},
            "acquisition":acquisition, "lineage":manifest["lineage"], "evidence":manifest["evidence_roots"],
            "sourceProposal":digest(architecture.record()), "inputAuthority":"immutable-host-granted-acquisition-artifact",
            "independentAcceptance":manifest.get("acceptance", [])}
    graphs = {}
    for name, original in architecture.programs.items():
        program = deepcopy(original)
        program["parameters"] = {parameter:{"ownedAsset":expected_revision+"/"+parameter} for parameter in original["parameters"]}
        graphs[expected_revision+"/"+name] = {"program":program, "contract":architecture.boundaries[name],
            "model":expected_revision, "architecture":digest(architecture.record()), "entry":name,
            "state":manifest["state"], "evidence":manifest["evidence_roots"], "source":architecture.source}
    return assets, graphs


def enforce_training_authority(architecture, plan, policy):
    """The owned proposal may use, but cannot enlarge, host acquisition rights."""
    validate_acquisition_plan(architecture, plan)
    if plan["steps"] > integer(policy["maximumSteps"], minimum=1) or len(plan["stages"]) > integer(policy["maximumStages"], minimum=1) or sum(stage["weight"] for stage in plan["stages"]) > integer(policy["maximumScheduleWeight"], minimum=1):
        raise OwnedFault("resource_exhausted", "Proposed acquisition exceeds its actual optimization grant")
    if plan["device"] not in policy["devices"] or plan["maximum_sample_bytes"] > policy["maximumSampleBytes"]:
        raise OwnedFault("permission_denied", "Proposed acquisition requests an unavailable device/evidence extent")
    for name, field in (("learning_rate", "learningRateRange"), ("weight_decay", "weightDecayRange"), ("gradient_clip", "gradientClipRange")):
        lower, upper = policy[field]
        if not lower <= plan[name] <= upper:
            raise OwnedFault("permission_denied", "Owned optimizer choice is outside its actual delegated policy", parameter=name)
    if any(value > policy["architectureLimits"][name] for name,value in architecture.limits.items()):
        raise OwnedFault("resource_exhausted", "Owned topology extends beyond its admitted structural resources")
    return digest({"architecture":architecture.record(), "plan":plan, "scope":policy})


class NativeSynthesisProvider:
    """All-sixteen provider: actual graph proposal → acquisition → own assembly."""
    def __init__(self, derivative, architecture_operation, construction_operation, evidence_resolver, corpus_resolver,
                 candidate_root, *, authority):
        if authority.get("executionAuthorized") is not True or authority.get("constructionGrant") is not True or authority.get("trainingAuthorized") is not True:
            raise OwnedFault("permission_denied", "New owned architecture acquisition requires separately authorized execution, construction and training")
        if not hasattr(corpus_resolver, "for_graph") and not hasattr(corpus_resolver, "native_evidence"):
            raise OwnedFault("unavailable_evidence", "New architecture acquisition needs the actual frozen graph-corpus preparation route")
        self.derivative, self.architecture_operation, self.construction_operation = derivative, architecture_operation, construction_operation
        self.evidence_resolver, self.corpus_resolver = evidence_resolver, corpus_resolver
        self.candidate_root, self.authority = Path(candidate_root).resolve(), dict(authority)

    def construct(self, item, context, budget):
        from .native_backend import SessionBackend
        if item.derivative != self.derivative or not isinstance(context.backend, SessionBackend):
            raise OwnedFault("incompatible_provider", "New architecture construction requires the exact pinned E09 native session")
        if hasattr(self.corpus_resolver, "native_evidence"):
            from .native_corpus import construct_native
            return construct_native(self, item, context, budget)
        sources = self.evidence_resolver(item.evidence_roots, item.grant, budget)
        from .observations import observe_records
        sources, media_assets = observe_records(item, context, sources, budget, operations=self.authority.get("observationOperations"),
            execution_authorized=self.authority["executionAuthorized"])
        evidence = []
        for row in sources:
            if row["root"] not in item.evidence_roots or not row.get("native"):
                raise OwnedFault("unavailable_evidence", "Owned architecture reasoning needs actual authorized native source observations")
            evidence.append({"root":row["root"], "sha256":row["sha256"], "native":row["native"],
                "provenance":row.get("provenance"), "uncertainty":row.get("uncertainty", [])})
        objective = deepcopy(item.objective["architecture_objective"])
        allowed = {"goals", "constraints", "nativeBoundaries", "evidenceBindings", "availableParents", "repair", "original"}
        if set(objective)-allowed:
            raise OwnedFault("permission_denied", "A source-owned proposal cannot receive host paths, signing keys or implicit acquisition rights")
        response = context.backend._request({"method":"nativeInvoke", "operation":self.architecture_operation,
            "namespace":context.backend.namespace, "revision":context.backend.revision,
            "inputs":{"evidence":evidence, "objective":objective, "seed":item.seed, "revision":context.backend.revision,
                "deterministic":item.objective.get("deterministic", True)}}, budget)["result"]
        if response.get("sourceRevision") != context.backend.revision or response.get("derivative") != self.derivative or response.get("state") != "unaccepted-owned-architecture" or response.get("canonicalWrite") is not False or response.get("acquisitionPerformed") is not False:
            raise OwnedFault("invalid_proposal", "Owned inference did not return its actual pinned unacquired architecture")
        proposal = response["architectureProposal"]
        architecture = GraphArchitecture.from_record(proposal["architecture"])
        if architecture.profile != self.derivative or architecture.source.get("namespace") != context.backend.namespace or architecture.source.get("revision") != context.backend.revision or architecture.source.get("operation") != self.architecture_operation:
            raise OwnedFault("stale_receipt", "Synthesized topology did not retain the actual owning construction operation")
        plan = proposal["acquisition"]
        scope = enforce_training_authority(architecture, plan, self.authority["graphAcquisition"])
        corpora = {}
        for identity in sorted({stage["corpus"] for stage in plan["stages"]}):
            corpus, revision, capabilities = self.corpus_resolver.for_graph(identity, item.evidence_roots, item.grant)
            if "train_owned_candidate" not in capabilities or revision != corpus.revision:
                raise OwnedFault("permission_denied", "Actual graph evidence was not granted for owned candidate training")
            corpora[identity] = corpus
        folder = self.candidate_root/digest({"item":item.identity, "architecture":architecture.record(), "plan":plan,
            "corpora":{key:value.revision for key,value in corpora.items()}, "authority":scope})
        inherited, parent_owner, parents, parent = {}, MemoryOwner(budget), {}, None
        try:
            for name, declaration in architecture.parameters.items():
                initial = declaration["initializer"]
                if initial["kind"] != "owned-parent": continue
                identity = initial["model"]
                if identity not in parents:
                    selected = self.authority.get("ownedGraphParents", {}).get(identity)
                    if selected is None or selected["revision"] != identity:
                        raise OwnedFault("permission_denied", "The proposed parent is not an explicitly granted owned acquisition source")
                    limit = self.authority["graphAcquisition"]["maximumParentBytes"]
                    budget.charge(reserve=limit)
                    try:
                        parent = OwnedBundle.load(selected["path"], identity, {"inference", "evaluate_candidate"}, max_bytes=limit)
                        parent_owner.claim(parent.model.state_dict(), credit=limit)
                    except BaseException:
                        # The owner consumes credit only after a successful
                        # claim; failure before that point retains no model.
                        budget.release(limit)
                        raise
                    parents[identity] = parent
                parent = parents[identity]
                parameter = initial["parameter"]
                if parameter not in parent.manifest["parameters"] or parent.manifest["parameters"][parameter]["sha256"] != initial["sha256"]:
                    raise OwnedFault("corrupt_parent", "Actual owned parent parameter differs from its acquisition reference")
                inherited[(identity, parameter, initial["sha256"])] = (parent.model.state_dict()[parameter], parent.manifest["parameter_acquisition"][parameter])
            resume = None
            if folder.exists():
                for path in sorted(folder.glob("step-*/manifest.json"), reverse=True):
                    manifest = read_record(path)
                    if manifest["architecture"] == architecture.record() and manifest["training"]["plan"] == validate_acquisition_plan(architecture, plan) and manifest["training"]["corpora"] == {key:value.revision for key,value in corpora.items()}:
                        resume = str(path.parent)
                        break
            completed = None if resume is None else read_record(Path(resume)/"manifest.json")
            if completed is not None and completed["steps"] == plan["steps"]:
                outcome = {"path":resume, "revision":digest(completed), "state":completed["state"], "accepted":False,
                    "nativeParityVerified":False, "qualityVerified":False, "resumedCompleteAcquisition":True}
            else:
                outcome = acquire_graph(architecture, plan, corpora, folder, budget=budget,
                    grants={"executionAuthorized":True,"trainingGrant":True}, inherited=inherited, resume=resume)
        finally:
            inherited.clear()
            parents.clear()
            parent = None
            parent_owner.close()
        assets, graphs = imported_graph_assets(context.backend, outcome["path"], outcome["revision"], budget,
            maximum_manifest_bytes=self.authority["graphAcquisition"]["maximumManifestBytes"])
        provider = NativeConstructionProvider(self.derivative, self.construction_operation, self.evidence_resolver,
            self.candidate_root/"portable", maximum_chunk_bytes=self.authority["maximumTransferChunkBytes"], authority=self.authority,
            acquired_assets=assets, acquired_graphs=graphs, media_assets=media_assets, source_records=sources)
        candidate = provider.construct(item, context, budget)
        candidate["architectureAcquisition"] = {"proposal":proposal, "candidate":outcome, "actualGraphInputs":graphs,
            "effectScope":scope, "receiverModelChanged":False, "independentAcceptance":"pending"}
        return candidate

    def repair(self, candidate, counterexamples, item, context, budget):
        if not counterexamples or not all(row.get("independently_reproduced") and row.get("source_hash") and row.get("partition") in ("construction", "development") for row in counterexamples):
            raise OwnedFault("unavailable_repair_evidence", "New graph repair requires independently reproduced, explicitly unsealed construction evidence")
        objective = deepcopy(item.objective)
        objective["architecture_objective"]["repair"] = deepcopy(counterexamples)
        objective["architecture_objective"]["original"] = candidate.get("architectureAcquisition", {}).get("proposal")
        objective["portable_objective"]["repair"] = deepcopy(counterexamples)
        return self.construct(replace(item, objective=objective), context, budget)
