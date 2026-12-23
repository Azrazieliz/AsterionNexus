"""Ordinary durable native work through Asterion's existing host boundary.

This module never builds/loads a fallback engine, invents a source export, or
starts a worker service. Construction of this object does not execute work.
The caller supplies the authorized native library/session, actual source-path
bindings, journal grant and phase authorization. Domain planning remains owned
by the invoked file.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
from .store import Fault, require


_RESOURCES = {
    "work": 100_000_000, "memory_bytes": 128 << 20,
    "read_bytes": 64 << 20, "output_bytes": 16 << 20,
    "wall_nanos": 1_800_000_000_000, "cpu_nanos": 1_800_000_000_000,
}


class NativeTasks:
    def __init__(self, library, authorized_envelope, *, session=None):
        self.library = library
        self.options = deepcopy(authorized_envelope)
        self.session = session
        require(isinstance(self.options.get("journal"), str) and self.options["journal"],
                "E_CONTEXT", "A real authorized native task journal is required")
        require(isinstance(self.options.get("files"), (list, dict)),
                "E_DEPENDENCY", "Task sources must be explicitly bound to actual files")

    def _control(self, operation, **arguments):
        # Arguments cannot accidentally widen an existing host grant. Only
        # the constructor's authorized envelope supplies host capabilities.
        for key in ("taskGrant", "executionAuthorized", "trustedKeys", "revokedKeys",
                    "minimumEpochs", "files", "journal", "schedulerPolicy"):
            require(key not in arguments, "E_PERMISSION", "Task arguments cannot replace host authority", field=key)
        return self.library.task({**self.options, **arguments, "operation": operation})

    def describe_export(self, operation, *, namespace=None, revision=None):
        if namespace is None or revision is None:
            require(self.session is not None, "E_CONTEXT", "An exact namespace/revision or selected native session is required")
            selected = self.session.request({"method": "capabilities"})
            namespace = selected["namespace"] if namespace is None else namespace
            revision = selected["revision"] if revision is None else revision
        require(isinstance(namespace, str) and isinstance(revision, str),
                "E_TYPE", "Native exports require explicit immutable pins")
        return self._control("describeExport", namespace=namespace, revision=revision, export=operation)

    def make_spec(self, task_id, operation, request, *, context, streams,
                  namespace=None, revision=None, cooperating_exports=(),
                  dependencies=(), resources=None, priority=0, rebase=None):
        """Build a real task specification from actual signed native exports.

        Source revisions are resolved once here. Subsequent resume/recovery
        retains them; changed revisions require an explicit signed rebase.
        ``streams`` contains recorded seed hex and counters, supplied by the
        owner's deterministic request or authorized creative branch.
        """
        owned = self.describe_export(operation, namespace=namespace, revision=revision)
        require(not owned["effects"], "E_PERMISSION", "Task stages are inference-only; canonical changes use publication")
        pins = {}
        def retain(description):
            pin = deepcopy(description["pin"])
            key = pin["namespace"], pin["revision"]
            prior = pins.get(key)
            if prior is not None:
                require(prior["manifest"] == pin["manifest"], "E_INTEGRITY", "One exact revision has inconsistent manifests")
                prior["roots"] = sorted(set(prior["roots"]) | set(pin["roots"]))
            else:
                pin["roots"] = sorted(set(pin["roots"]))
                pins[key] = pin
        retain(owned)
        for selected in cooperating_exports:
            require(isinstance(selected, dict) and all(key in selected for key in ("namespace", "revision", "operation")),
                    "E_TYPE", "A cooperating source needs its exact operation and immutable pin")
            retain(self.describe_export(selected["operation"], namespace=selected["namespace"], revision=selected["revision"]))
        require(isinstance(streams, dict) and streams, "E_CONTEXT", "Recorded named random streams are required")
        named = deepcopy(streams)
        for name, stream in named.items():
            require(isinstance(name, str) and isinstance(stream, dict)
                    and isinstance(stream.get("seed"), str) and len(stream["seed"]) == 64
                    and isinstance(stream.get("counter"), int) and not isinstance(stream["counter"], bool)
                    and stream["counter"] >= 0,
                    "E_TYPE", "A task stream needs an actual 32-byte seed and nonnegative counter")
            try:
                seed = bytes.fromhex(stream["seed"])
            except ValueError as error:
                raise Fault("E_TYPE", "Task stream seed must contain hexadecimal bytes") from error
            require(len(seed) == 32, "E_TYPE", "Task seed extent")
        grant = deepcopy(resources if resources is not None else self.options.get("taskResources", _RESOURCES))
        return {
            "protocol": "asterion.task/1", "id": task_id, "entry": deepcopy(owned["entry"]),
            "request": deepcopy(request), "context": deepcopy(context),
            "pins": [pins[key] for key in sorted(pins)], "streams": named,
            "numeric_policy": deepcopy(owned["numeric_policy"]), "dependencies": deepcopy(list(dependencies)),
            "priority": priority, "resources": grant,
            "continuation_protocol": owned["continuation_protocol"], "rebase": deepcopy(rebase),
        }

    def submit(self, specification):
        return self._control("submit", spec=deepcopy(specification))["task"]

    def enqueue(self, task_id, operation, request, **context):
        return self.submit(self.make_spec(task_id, operation, request, **context))

    def enqueue_many(self, specifications):
        """Persist each independent work item, with real per-entry failures.

        This generator does not request manual authorization per entry and does
        not treat an unavailable source as acquired evidence. Identical IDs and
        specifications replay the existing durable submission.
        """
        for specification in specifications:
            try:
                yield {"id": specification.get("id"), "submission": self.submit(specification)}
            except (Fault, OSError) as error:
                yield {"id": specification.get("id"), "status": "submission_failed", "error": str(error)}

    def state(self, task):
        return self._control("state", task=task)

    def storage(self):
        """Inspect actual database/WAL/temp extents and checkpoint headroom."""
        return self._control("storage")

    def list(self, *, after=None, limit=32):
        return self._control("list", after=after, limit=limit)

    def specification(self, task):
        return self._control("specification", task=task)

    def checkpoint(self, task, *, stage=None):
        arguments = {"task": task}
        if stage is not None:
            arguments["stage"] = stage
        return self._control("checkpoint", **arguments)

    def receipt(self, task, *, stage=None, artifact=None):
        """Read the verified receipt owned by an exact task checkpoint/output."""
        return self._control("receipt", task=task, stage=stage, artifact=artifact)

    def events(self, task, *, after=None, limit=32):
        return self._control("events", task=task, after=after, limit=limit)

    def invalidate_source(self, namespace, revision, *, reason):
        """Explicitly withdraw one source pin and every dependent promotion."""
        return self._control("invalidateSource", namespace=namespace, revision=revision, reason=deepcopy(reason))

    def run_one(self, worker, *, after=None):
        require(self.session is not None, "E_CONTEXT", "Execution requires the actual selected native session")
        require(self.options.get("taskGrant") is True and self.options.get("executionAuthorized") is True,
                "E_PERMISSION", "Execution requires the host task grant and separately authorized execution phase")
        request = {**self.options, "operation": "run", "worker": worker, "after": deepcopy(after)}
        return self.session.request({"method": "nativeTask", "params": request})

    def run_available(self, worker, *, maximum_requests, after=None):
        """Run bounded stages until the queue is blocked or this grant is spent.

        Each yielded event is an actual journal/native result. Pending queues
        retain the returned cursor and all checkpoints for a later authorized
        pass. This does not start a background process or certify final quality.
        """
        require(isinstance(maximum_requests, int) and not isinstance(maximum_requests, bool)
                and maximum_requests > 0, "E_RESOURCE", "A bounded queue request grant is required")
        cursor = deepcopy(after)
        for _ in range(maximum_requests):
            result = self.run_one(worker, after=cursor)
            yield result
            if result.get("status") != "pending":
                cursor = None
                continue
            next_cursor = result.get("after")
            if next_cursor == cursor or not result.get("reasons"):
                return
            cursor = next_cursor

    def pause(self, task, *, reason):
        return self._control("pause", task=task, reason=deepcopy(reason))

    def cancel(self, task, *, reason):
        return self._control("cancel", task=task, reason=deepcopy(reason))

    def invalidate(self, task, *, reason):
        return self._control("invalidate", task=task, reason=deepcopy(reason))

    def resume(self, task):
        return self._control("resume", task=task)

    def recover(self, *, after=None, limit=32):
        return self._control("recover", after=after, limit=limit)

    def resolve_artifact(self, task, name, sha256, *, stage=None):
        """Resolve an exact output descriptor to its immutable checkpoint record.

        The caller must reuse the returned stage and artifact identity when
        reading byte ranges; a descriptive name alone never grants access.
        """
        arguments = {"task": task, "name": name, "sha256": sha256}
        if stage is not None:
            arguments["stage"] = stage
        return self._control("resolveArtifact", **arguments)

    def artifact_info(self, task, artifact, *, stage=None):
        arguments = {"task": task, "artifact": artifact}
        if stage is not None:
            arguments["stage"] = stage
        return self._control("artifactInfo", **arguments)

    def artifact(self, task, artifact, *, stage=None, start=0, end=None, chunk_bytes=64 << 10):
        require(isinstance(chunk_bytes, int) and not isinstance(chunk_bytes, bool)
                and 0 < chunk_bytes <= 256 << 10, "E_RESOURCE", "A bounded task artifact window is required")
        checkpoint = self.checkpoint(task, stage=stage)
        selected_stage = checkpoint["checkpoint"]["stage"]
        info = self.artifact_info(task, artifact, stage=selected_stage)
        stop = info["bytes"] if end is None else end
        require(isinstance(start, int) and isinstance(stop, int) and 0 <= start <= stop <= info["bytes"],
                "E_RANGE", "Task artifact range exceeds its actual immutable bytes")
        whole = start == 0 and stop == info["bytes"]
        digest = sha256()
        position = start
        while position < stop:
            next_position = min(position + chunk_bytes, stop)
            result = self._control("readArtifact", task=task, stage=selected_stage, artifact=artifact,
                                   start=position, end=next_position)
            raw = bytes(result["bytes"])
            require(len(raw) == next_position - position, "E_INTEGRITY", "Task artifact range extent changed")
            digest.update(raw)
            yield raw
            position = next_position
        if whole:
            require(digest.hexdigest() == info["sha256"], "E_INTEGRITY", "Task artifact whole-span digest differs")
