"""Actual three-reader comparison for the later authorized G01 experiment.

Each implementation receives its own preregistered grant and the same exact
revision/authority policy. This code never builds or installs a native library
or JavaScript runtime. A missing reader is an incomplete experiment, never a
passing or silently skipped condition. Byte interoperability is recorded
separately from execution effects, offline isolation and domain competence.
"""
from __future__ import annotations

from dataclasses import dataclass, asdict, replace
from contextlib import contextmanager
from hashlib import sha256
import json
import os
from pathlib import Path
import selectors
import stat
import subprocess
import threading
import time

from .contracts import Budget, OwnedFault, canonical, digest
from .independent_package import IndependentPackageReader, Limits


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


@dataclass(frozen=True)
class ReaderGrant:
    memory_bytes: int
    work: int
    read_bytes: int
    output_bytes: int
    wall_seconds: int

    def __post_init__(self):
        if any(type(value) is not int or value <= 0 for value in vars(self).values()):
            fail("invalid_budget", "Each independent reader needs explicit positive preregistered grants")
        if self.output_bytes > 16 << 20 or self.output_bytes * 32 + (4 << 20) >= self.memory_bytes:
            fail("invalid_budget", "Observation grant must hold its actual response and decode workspace")

    def native(self):
        return {"work": self.work, "memory_bytes": self.memory_bytes, "read_bytes": self.read_bytes,
                "output_bytes": self.output_bytes, "depth": 128, "branches": 1000000}


def exact_json_integer(value):
    if isinstance(value, dict):
        if set(value) == {"nativeInteger"}:
            text = value["nativeInteger"]
            if not isinstance(text, str) or not text.isascii() or not text.isdecimal() or len(text) > 20 or len(text) > 1 and text[0] == "0":
                fail("invalid_observation", "Independent worker returned an invalid exact integer")
            value = int(text)
            if value > (1 << 64) - 1:
                fail("invalid_observation", "Independent exact integer exceeds uint64")
            return value
        return {key: exact_json_integer(item) for key, item in value.items()}
    if isinstance(value, list):
        return [exact_json_integer(item) for item in value]
    return value


def javascript_integer(value):
    if type(value) is int and value > (1 << 53) - 1:
        return {"nativeInteger": str(value)}
    if isinstance(value, dict):
        return {key: javascript_integer(item) for key, item in value.items()}
    if isinstance(value, (tuple, list)):
        return [javascript_integer(item) for item in value]
    return value


def pinned_source(path, expected, *, maximum_bytes=32 << 20):
    """Verify actual host-selected validation code, without executing it."""
    path = Path(path).resolve(strict=True)
    if not isinstance(expected, str) or len(expected) != 64:
        fail("invalid_evaluator", "Frozen reader code needs its actual expected SHA256")
    with path.open("rb") as source:
        before = os.fstat(source.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size > maximum_bytes:
            fail("invalid_evaluator", "Frozen independent reader code extent")
        state = sha256()
        while value := source.read(65536):
            state.update(value)
        after = os.fstat(source.fileno())
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
            fail("changed_evaluator", "Frozen independent reader source changed while checking it")
    if state.hexdigest() != expected:
        fail("changed_evaluator", "Actual reader code differs from preregistered bytes", file=path.name)
    return path


def javascript_observation(file, *, binary, worker, worker_digest, reader_digest, request, grant, cancelled):
    """Bounded one-shot worker; no ambient model or package code is executed.

    This enforces control/output byte grants, cancellation and wall deadline.
    It does not claim that a host network namespace or GPU was disabled: the
    separately recorded G01 isolation experiment must observe those effects.
    """
    if os.name != "posix":
        fail("unavailable_independent_reader", "This inherited-descriptor validation worker requires the declared POSIX evaluation host")
    binary = Path(binary).resolve(strict=True)
    if not binary.is_file() or not os.access(binary, os.X_OK):
        fail("unavailable_independent_reader", "The host-selected JavaScript runtime is unavailable")
    worker = pinned_source(worker, worker_digest)
    module = pinned_source(worker.with_name("independent_reader.mjs"), reader_digest)
    body = canonical(javascript_integer(request))
    if len(body) > 1 << 20:
        fail("resource_exhausted", "Independent reader control bytes exceed the declared worker protocol")
    deadline = time.monotonic() + grant.wall_seconds
    # NODE_OPTIONS, loader hooks and user search paths are deliberately absent.
    # The worker imports only its frozen sibling and generic built-in modules.
    environment = {"LANG": "C.UTF-8", "TZ": "UTC"}
    process = subprocess.Popen([str(binary), str(worker), str(file.fileno())], stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, pass_fds=(file.fileno(),), close_fds=True,
        cwd=str(module.parent), env=environment, start_new_session=True)
    output, errors = bytearray(), bytearray()
    try:
        with selectors.DefaultSelector() as selector:
            for stream, mode in ((process.stdin, selectors.EVENT_WRITE), (process.stdout, selectors.EVENT_READ), (process.stderr, selectors.EVENT_READ)):
                os.set_blocking(stream.fileno(), False)
                selector.register(stream, mode)
            sent = 0
            while selector.get_map():
                if cancelled():
                    fail("cancelled", "Independent reader observation cancelled")
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    fail("resource_exhausted", "Independent reader wall-time grant exhausted")
                for key, _ in selector.select(min(0.1, remaining)):
                    stream = key.fileobj
                    if stream is process.stdin:
                        try:
                            count = os.write(stream.fileno(), memoryview(body)[sent:sent + 65536])
                        except BlockingIOError:
                            continue
                        except BrokenPipeError:
                            selector.unregister(stream)
                            stream.close()
                            continue
                        sent += count
                        if sent == len(body):
                            selector.unregister(stream)
                            stream.close()
                    else:
                        try:
                            value = os.read(stream.fileno(), 65536)
                        except BlockingIOError:
                            continue
                        if not value:
                            selector.unregister(stream)
                            stream.close()
                            continue
                        target, maximum = (output, grant.output_bytes) if stream is process.stdout else (errors, 65536)
                        if len(target) + len(value) > maximum:
                            fail("resource_exhausted", "Independent worker emitted more than its admitted observation extent")
                        target.extend(value)
            returncode = process.wait(timeout=max(0.001, deadline - time.monotonic()))
        try:
            result = exact_json_integer(json.loads(output))
        except (ValueError, UnicodeError) as error:
            raise OwnedFault("invalid_observation", "Independent worker returned no exact observation envelope") from error
        if returncode != 0 or result.get("ok") is not True:
            error = result.get("error", {})
            fail(error.get("code", "independent_reader_failure"), error.get("message", "Independent reader failed"), worker="javascript")
        # Recheck the frozen code after observation; no result is accepted if
        # a host replacement raced the two modules during startup.
        pinned_source(worker, worker_digest)
        pinned_source(module, reader_digest)
        return result["result"]
    finally:
        if process.poll() is None:
            process.kill()
            process.wait(timeout=5)
        for stream in (process.stdin, process.stdout, process.stderr):
            if stream is not None and not stream.closed:
                stream.close()


def compare_readers(observations):
    expected = {"asterion.native-rust-reader/1", "asterion.independent-python-reader/1", "asterion.independent-javascript-reader/1"}
    if not isinstance(observations, list) or len(observations) != 3 or {row.get("report", {}).get("implementation") for row in observations} != expected:
        fail("incomplete_validation", "Exactly three actual independent reader observations are required")
    common = {"report": ("namespace", "revision", "signedManifestChunk", "profile", "authority", "committedBytes", "physicalBytes", "ignoredTailBytes", "retainedLogicalRevision", "locatedChunks"),
              "closure": ("complete", "chunks", "rawBytes", "closureDigest", "roots", "includeReplay", "includeOptional", "pinsChecked")}
    baseline, failures = observations[0], []
    for row in observations:
        implementation = row["report"]["implementation"]
        if row["report"].get("mechanismsExecuted") is not False or row["report"].get("domainCompetenceObserved") is not False:
            fail("invalid_observation", "A byte reader cannot certify unobserved mechanism effects or competence")
        for section, fields in common.items():
            for field in fields:
                if field not in row.get(section, {}) or field not in baseline.get(section, {}):
                    fail("incomplete_validation", "An independent reader omitted a required actual byte observation", reader=implementation, field=f"{section}.{field}")
                if row[section][field] != baseline[section][field]:
                    failures.append({"reader": implementation, "field": f"{section}.{field}", "observed": row[section][field], "baseline": baseline[section][field]})
        tables = row.get("semanticTables")
        if not isinstance(tables, dict) or set(tables) != set(baseline.get("semanticTables", {})):
            failures.append({"reader": implementation, "field": "semanticTables.roles", "reason": "actual_checked_table_set_differs"})
            continue
        for role, table in tables.items():
            for field in ("root", "entries", "height", "complete"):
                if field not in table or field not in baseline["semanticTables"][role]:
                    fail("incomplete_validation", "Actual AVL observation missing", reader=implementation, role=role, field=field)
                if table[field] != baseline["semanticTables"][role][field]:
                    failures.append({"reader": implementation, "field": f"semanticTables.{role}.{field}", "observed": table[field], "baseline": baseline["semanticTables"][role][field]})
        if row["closure"]["complete"] is not True or any(table.get("complete") is not True for table in tables.values()):
            failures.append({"reader": implementation, "field": "complete", "reason": "actual_required_bytes_or_indexes_incomplete"})
    return {"verdict": "false" if failures else "true", "scope": ["three_independent_readers", "materialized_closure", "checked_native_representation"],
            "failures": failures, "namespace": baseline["report"]["namespace"], "revision": baseline["report"]["revision"],
            "observationsDigest": digest(observations), "g01Acceptance": "requires_actual_offline_effect_replacement_and_unfamiliar_knowledge_observations"}


@contextmanager
def native_deadline(session, deadline, cancelled):
    complete = threading.Event()
    interrupted = threading.Event()

    def observe():
        while not complete.wait(0.025):
            if cancelled() or time.monotonic() >= deadline:
                interrupted.set()
                # The native host checks this same atomic cancellation flag
                # during checked reads, closure/index walks and serialization.
                session.cancel()

    monitor = threading.Thread(target=observe, name="asterion-reader-observation-deadline", daemon=True)
    monitor.start()
    try:
        if cancelled() or time.monotonic() >= deadline:
            fail("cancelled", "Native reader deadline expired before the observed operation")
        yield
        if interrupted.is_set() or cancelled() or time.monotonic() >= deadline:
            fail("resource_exhausted", "Native reader did not complete within its preregistered wall grant")
    finally:
        complete.set()
        monitor.join()


def observe_three_readers(path, *, native_library, javascript_binary, worker_path, worker_digest, reader_digest,
                          grants, phase_grants, revision=None, trusted_keys=None, revoked_keys=(), minimum_epoch=None,
                          limits=Limits(), include_replay=False, include_optional=False, cancelled=lambda: False):
    if not {"product_execution", "independent_evaluation"} <= set(phase_grants):
        fail("execution_not_authorized", "Three-reader execution belongs to the later separately authorized validation phase")
    if set(grants) != {"native", "python", "javascript"} or any(not isinstance(value, ReaderGrant) for value in grants.values()):
        fail("invalid_budget", "The three implementations need their own frozen reader grants")
    source = Path(path).resolve(strict=True)
    policy = {"trustedKeys": trusted_keys, "revokedKeys": list(revoked_keys), "minimumEpoch": dict(minimum_epoch or {}), "revision": revision}
    observations = []
    with source.open("rb") as file:
        before = os.fstat(file.fileno())
        if not stat.S_ISREG(before.st_mode):
            fail("invalid_source", "Frozen package observation requires an ordinary file")
        grant = grants["native"]
        options = {"compute": False, "edit": False, "presentation": False, "budget": grant.native(),
                   "inspectUntrusted": trusted_keys is None, "revokedKeys": list(revoked_keys), "minimumEpochs": dict(minimum_epoch or {})}
        if trusted_keys is not None:
            options["trustedKeys"] = trusted_keys
        if revision is not None:
            options["revision"] = revision
        if cancelled():
            fail("cancelled", "Independent native observation cancelled before opening")
        deadline = time.monotonic() + grant.wall_seconds
        with native_library.open(source, **options) as session, native_deadline(session, deadline, cancelled):
            observed = session.request({"method": "verifyClosure", "semanticTables": True, "history": include_replay,
                "includeOptional": include_optional, "maximumChunks": limits.closure_chunks,
                "maximumClosureBytes": limits.closure_bytes, "maximumClosureDepth": limits.closure_depth,
                "budget": grant.native()})
            observations.append({key: observed[key] for key in ("report", "closure", "semanticTables", "budget", "effectObservation")})
        grant = grants["python"]
        deadline = time.monotonic() + grant.wall_seconds
        budget = Budget(grant.memory_bytes, grant.work, grant.output_bytes, lambda: cancelled() or time.monotonic() >= deadline)
        with IndependentPackageReader(file, budget, limits=replace(limits, read_bytes=min(limits.read_bytes, grant.read_bytes)),
                                      trusted_keys=trusted_keys, revoked_keys=revoked_keys, minimum_epoch=minimum_epoch, revision=revision) as reader:
            closure = reader.closure(include_replay=include_replay, include_optional=include_optional)
            tables = reader.verify_semantic_tables()
            observations.append({"report": reader.report(), "closure": closure, "semanticTables": tables,
                "budget": {"work": budget.work, "liveAdmittedBytes": budget.reservations}, "effectObservation": "none; reader does not execute mechanisms"})
        grant = grants["javascript"]
        names = {"raw_record_bytes": "rawRecordBytes", "stored_record_bytes": "storedRecordBytes", "directory_bytes": "directoryBytes",
                 "directory_entries": "directoryEntries", "recovery_scan_bytes": "recoveryScanBytes", "recovery_candidates": "recoveryCandidates",
                 "zstd_window_log": "zstdWindowLog", "read_bytes": "readBytes", "cbor_items": "cborItems", "cbor_depth": "cborDepth",
                 "closure_chunks": "closureChunks", "closure_bytes": "closureBytes", "closure_depth": "closureDepth"}
        parameters = {names[key]: value for key, value in asdict(replace(limits, read_bytes=min(limits.read_bytes, grant.read_bytes))).items()}
        observations.append(javascript_observation(file, binary=javascript_binary, worker=worker_path, worker_digest=worker_digest,
            reader_digest=reader_digest, request={"executionAuthorized": True, "independentEvaluation": True,
                "budget": {"memoryBytes": grant.memory_bytes, "work": grant.work, "outputBytes": grant.output_bytes},
                "reader": {**policy, "limits": parameters}, "semanticTables": True,
                "closure": {"includeReplay": include_replay, "includeOptional": include_optional}}, grant=grant, cancelled=cancelled))
        after = os.fstat(file.fileno())
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
            fail("changed_source", "Frozen package source changed during the three actual reader observations")
    return {"comparison": compare_readers(observations), "observations": observations,
            "grants": {name: asdict(value) for name, value in grants.items()}, "implementationComplete": False, "productAccepted": False}
