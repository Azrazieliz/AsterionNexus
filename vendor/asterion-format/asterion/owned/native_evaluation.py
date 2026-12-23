"""Concrete bridge from real independent observations to native Evolution.

The host evaluator's sealed data, signing key and publication scope never enter
candidate-controlled files. Every method requires the separately authorized
execution/evaluation envelope; importing this module performs no action.
"""
from __future__ import annotations

from copy import deepcopy
from contextlib import ExitStack
from hashlib import sha256
from pathlib import Path
import json
import math
import os
import tempfile

from .contracts import OwnedFault, canonical, digest


def observed_fingerprint(value, budget):
    """Hash the actual typed retained result, never a promised output label."""
    from .native_backend import native_value
    before = budget.reservations
    actual = None
    try:
        actual = native_value(value, budget=budget)
        result = sha256()
        encoder = json.JSONEncoder(sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        for text in encoder.iterencode(actual):
            data = text.encode("utf-8")
            budget.charge(work=len(data))
            result.update(data)
        return result.hexdigest()
    finally:
        actual = None
        budget.release(budget.reservations - before)


def save_evaluation_record(path, record, budget):
    """The shared durable host journal for actual independent evaluations."""
    path = Path(path)
    extent = 0
    encoder = json.JSONEncoder(sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    for text in encoder.iterencode(record):
        length = len(text.encode("utf-8"))
        budget.charge(work=length)
        extent += length
        if extent * 3 > budget.max_bytes - budget.reservations:
            raise OwnedFault("resource_exhausted", "Evaluation journal encoding exceeds its declared memory grant")
    budget.charge(reserve=extent * 3)
    temporary = None
    try:
        encoded = canonical(record)
        if len(encoded) != extent:
            raise OwnedFault("concurrent_modification", "Evaluation state changed during bounded journal encoding")
        path.parent.mkdir(parents=True, exist_ok=True)
        descriptor, temporary = tempfile.mkstemp(prefix=".evaluation-", dir=path.parent)
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(encoded)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
        temporary = None
        if hasattr(os, "O_DIRECTORY"):
            directory = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(directory)
            finally:
                os.close(directory)
    finally:
        if temporary is not None:
            try:
                os.unlink(temporary)
            except FileNotFoundError:
                pass
        budget.release(extent * 3)


class NativeEvolutionAuthority:
    def __init__(self, library, envelope):
        self.library = library
        self.envelope = dict(envelope)
        if self.envelope.get("evaluationGrant") is not True or self.envelope.get("executionAuthorized") is not True:
            raise OwnedFault("permission_denied", "Evolution requires the separately authorized full-product evaluation phase")
        for key in ("ledger", "evaluatorNamespace", "trustedKeys", "signingKeyFile"):
            if not self.envelope.get(key):
                raise OwnedFault("unavailable_authority", "Independent evaluator host envelope is incomplete", field=key)

    def call(self, operation, **fields):
        if set(fields) & set(self.envelope):
            raise OwnedFault("permission_denied", "Evaluation data cannot replace its host authority envelope")
        return self.library.evolution({**self.envelope, "operation": operation, **fields})

    def allocate(self, *, policy, partition, target, evaluator_file, truth_file, scope, allocation, evidence_files, independent_groups):
        if target["namespace"] == self.envelope["evaluatorNamespace"]:
            raise OwnedFault("circular_evaluation", "Candidate cannot own its independent evaluator")
        frozen = self.call("signPolicy", policy=policy)
        policy_digest = frozen.get("digest")
        if not policy_digest:
            raise OwnedFault("incompatible_host", "Native evaluator must return its actual policy digest with the signature")
        partition = deepcopy(partition)
        if partition.get("policy_revision") not in (None, policy_digest):
            raise OwnedFault("stale_receipt", "Independent partition belongs to another frozen policy")
        partition["policy_revision"] = policy_digest
        signed_partition = self.call("signPartition", partition=partition)
        return self.call("allocate", policy=frozen["body"], policyProof=frozen["proof"], partition=signed_partition["body"],
            partitionProof=signed_partition["proof"], target=target, evaluatorFile=evaluator_file, truthFile=truth_file,
            scope=list(scope), allocation=allocation, evidenceIds=sorted(evidence_files),
            independentGroups=independent_groups, evidenceFiles={identity: str(path) for identity, path in evidence_files.items()})

    def submit(self, allocation, observations, exact_results, *, attempted, completed):
        body = allocation["body"]
        if allocation["issuer"] != self.envelope["evaluatorNamespace"] or allocation["domain"] != "sealed-allocation":
            raise OwnedFault("stale_receipt", "Evaluation allocation belongs to another authority/domain")
        policy = body["policy"]
        if type(attempted) is not int or type(completed) is not int or not 0 <= completed <= attempted:
            raise OwnedFault("invalid_evaluation", "Actual completed/attempted coverage counts differ")
        for row in observations:
            if set(row) != {"metric", "stratum", "independent_group", "baseline_loss", "candidate_loss"}:
                raise OwnedFault("invalid_evaluation", "Paired observation is not the native authority's actual record")
            if row["independent_group"] not in body["independent_groups"] or not all(math.isfinite(row[name]) for name in ("baseline_loss", "candidate_loss")):
                raise OwnedFault("evidence_leakage", "Independent observation escapes its allocated group or numeric domain")
        if any(type(value) is not bool for value in exact_results.values()):
            raise OwnedFault("invalid_evaluation", "Unknown exact outcomes cannot be presented as true")
        batch = {"candidate": body["candidate"], "baseline": body["baseline"], "evaluator_revision": policy["evaluator_revision"],
            "truth_revision": policy["truth_revision"], "allocation": body["id"], "observations": list(observations),
            "exact_results": exact_results, "attempted": attempted, "completed": completed,
            "signed_by": self.envelope["evaluatorNamespace"], "signature": None}
        signed = self.call("signBatch", batch=batch)
        batch["signature"] = signed["proof"]
        return self.call("evaluate", batch=batch)

    def promotion_witness(self, allocation, owner_grant, transaction, heads):
        # This only obtains the actual authority witness. The existing native
        # coordinator still owns authorized atomic revision publication.
        return self.call("promotionWitness", allocation=allocation, ownerGrant=owner_grant, transaction=transaction, heads=heads)


class PairedProductEvaluation:
    """Execute a frozen full-product task set against both actual revisions.

    Metric instruments are independently owned, pinned callable mechanisms.
    Their outputs must be actual per-task observations, not promises or candidate
    self-scores. Every required task/group stays recorded after failure/resume.
    """
    def __init__(self, authority, allocation, task_reader, session_factory, instruments, journal):
        self.authority, self.allocation = authority, allocation
        self.task_reader, self.session_factory = task_reader, session_factory
        self.instruments = dict(instruments)
        self.journal = Path(journal)
        self.body = allocation["body"]
        if set(instruments) != {metric["id"] for metric in self.body["policy"]["metrics"]} | set(self.body["policy"]["exact_checks"]):
            raise OwnedFault("unavailable_verifier", "Frozen release requires all actual independent metric and exact-check instruments")
        for name, instrument in self.instruments.items():
            if instrument.revision != self.body["policy"]["evaluator_revision"] or instrument.owner != allocation["issuer"]:
                raise OwnedFault("circular_evaluation", "A metric instrument is not the independently frozen evaluator", metric=name)

    def _save(self, record, budget):
        save_evaluation_record(self.journal, record, budget)

    def run(self, *, budget, grants):
        if not {"independent_evaluation", "product_execution"} <= set(grants):
            raise OwnedFault("permission_denied", "Full-product paired evaluation needs separate later-phase grants")
        from .ownership import MemoryOwner
        from .conformance import reserved, strict_json
        with ExitStack() as lifetime:
            retained = lifetime.enter_context(MemoryOwner(budget))
            state = {"allocation": self.body["id"], "candidate": self.body["candidate"], "baseline": self.body["baseline"], "tasks": {}}
            if self.journal.exists():
                size = self.journal.stat().st_size
                with reserved(budget, size * 48 + 8192):
                    recovered = strict_json(self.journal.read_bytes(), budget)
                    if any(recovered.get(key) != state[key] for key in ("allocation", "candidate", "baseline")):
                        raise OwnedFault("stale_receipt", "Evaluation continuation belongs to another frozen allocation")
                    state = recovered
                    retained.claim(state)
            else:
                retained.claim(state)
            sessions = {}
            for name in ("baseline", "candidate"):
                session = self.session_factory(self.body[name], self.body["namespace"])
                if not hasattr(session, "close"):
                    raise OwnedFault("incompatible_host", "Owned evaluation session needs an explicit retained-memory lifetime")
                lifetime.callback(session.close)
                if session.bundle.revision != self.body[name] or session.context.budget is not budget:
                    raise OwnedFault("stale_receipt", "Paired sessions must use their exact revisions and the shared evaluation resource grant")
                sessions[name] = session
            evidence_ids, seen, observations = set(self.body["evidence_ids"]), set(), []
            exact = {key: True for key in self.body["policy"]["exact_checks"]}
            attempted = completed = 0
            for task in self.task_reader(self.allocation):
                budget.charge(work=1)
                identity = task["identity"]
                if identity in seen or task["evidence"] not in evidence_ids or task["independent_group"] not in self.body["independent_groups"]:
                    raise OwnedFault("evidence_leakage", "Release task repeats or escapes its sealed native allocation")
                seen.add(identity)
                attempted += 1
                task_digest = observed_fingerprint(task, budget)
                row = state["tasks"].get(identity)
                if row is None:
                    row = {"evidence": task["evidence"], "group": task["independent_group"], "taskDigest": task_digest,
                           "measurements": {}, "complete": False, "finalFailure": False, "outputs": {}}
                    state["tasks"][identity] = row
                    retained.claim(state)
                    self._save(state, budget)
                if row.get("taskDigest") != task_digest or row["evidence"] != task["evidence"] or row["group"] != task["independent_group"]:
                    raise OwnedFault("stale_receipt", "Resumed evaluation changed its full frozen task, source, truth or grouping")
                if not row["complete"] and not row.get("finalFailure", False):
                    outputs = {}
                    try:
                        for name, session in sessions.items():
                            parameters = session.bundle.parameter_digest(budget=budget)
                            result = session.produce({**task["request"], "model_revision": session.bundle.revision})
                            outputs[name] = result
                            if session.bundle.parameter_digest(budget=budget) != parameters:
                                raise OwnedFault("receiver_adaptation", "Paired native invocation changed its receiver's actual parameters or buffers")
                            observed = {"parameters": parameters, "state": observed_fingerprint({"profile": result.profile, "native": result.native_state}, budget)}
                            previous = row["outputs"].get(name)
                            if previous is not None and previous != observed:
                                raise OwnedFault("replay_changed", "Resumed sealed trial produced different actual native state; it cannot replace the original observation")
                            row["outputs"][name] = observed
                            retained.claim(state)
                            self._save(state, budget)
                        for name, instrument in self.instruments.items():
                            # Completed observations are immutable. Repeating
                            # a paused producer is admitted only after the
                            # exact actual result fingerprint above agrees.
                            if name in row["measurements"]:
                                continue
                            measurement = instrument.measure(task, outputs["baseline"], outputs["candidate"], budget)
                            if measurement.get("evidence") != task["evidence"] or measurement.get("independent_group") != task["independent_group"]:
                                raise OwnedFault("invalid_verifier", "Instrument observation is not bound to its actual evidence")
                            row["measurements"][name] = measurement
                            retained.claim(state)
                            self._save(state, budget)
                        row["artifacts"] = {name: list(value.outputs) for name, value in outputs.items()}
                        row["native_receipts"] = {name: list(value.receipts) for name, value in outputs.items()}
                        row["complete"] = True
                        row.pop("failure", None)
                    except OwnedFault as failure:
                        row["failure"] = {"code": failure.code, "details": failure.details}
                        row["finalFailure"] = failure.code not in ("cancelled", "resumable_pause", "resource_exhausted")
                        # The row and every completed observation already
                        # exist durably before a pause. A later resume cannot
                        # select a different task/candidate or rescore feedback.
                        if not row["finalFailure"]:
                            # Do not bypass cancellation or an exhausted grant
                            # to encode an unbounded emergency snapshot. The
                            # previous fsynced row/observation remains the
                            # authoritative resume point for this exact task.
                            raise
                    finally:
                        for output in outputs.values():
                            output.close()
                    retained.claim(state)
                    self._save(state, budget)
                completed += int(row["complete"])
                for name in exact:
                    exact[name] &= row["measurements"].get(name, {}).get("verdict") == "true"
                for metric in self.body["policy"]["metrics"]:
                    measurement = row["measurements"].get(metric["id"])
                    if measurement is not None:
                        observations.append({"metric": metric["id"], "stratum": measurement["stratum"], "independent_group": task["independent_group"],
                            "baseline_loss": measurement["baseline_loss"], "candidate_loss": measurement["candidate_loss"]})
            if set(state["tasks"]) != seen or not attempted:
                raise OwnedFault("incomplete_evaluation", "Frozen task set changed or was empty")
            review = self.authority.submit(self.allocation, observations, exact, attempted=attempted, completed=completed)
            self._save({**state, "review": review, "published": False}, budget)
            return review
