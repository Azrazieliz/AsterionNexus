"""Read independently retained human review evidence for actual native trials.

Only the acceptance host supplies these bindings. Candidate files receive
neither the protected paths nor the review signing capability. The actual
native independent instrument verifies signatures, policy and produced bytes;
this reader never interprets a claimed rating as acceptance.
"""
from __future__ import annotations

from copy import deepcopy
from pathlib import Path
import os
import stat

from .contracts import OwnedFault
from .conformance import strict_json, reserved


class ProtectedReviewSource:
    def __init__(self, *, bindings, roots, maximum_bytes):
        if type(maximum_bytes) is not int or maximum_bytes <= 0 or not isinstance(bindings, dict):
            raise OwnedFault("invalid_instrument", "Protected review requires its exact bounded host bindings")
        self.maximum_bytes = maximum_bytes
        self.roots = tuple(Path(root).resolve(strict=True) for root in roots)
        if not self.roots or any(not root.is_dir() for root in self.roots):
            raise OwnedFault("permission_denied", "Actual independently owned review directories are required")
        self.bindings = deepcopy(bindings)
        for task, sides in self.bindings.items():
            if not isinstance(task, str) or not task or not isinstance(sides, dict) or not sides or not set(sides) <= {"baseline", "candidate"}:
                raise OwnedFault("invalid_instrument", "Review bindings must name actual allocated task sides")
            for binding in sides.values():
                if not isinstance(binding, dict) or set(binding) != {"trial", "judgment"} or any(not isinstance(path, str) for path in binding.values()):
                    raise OwnedFault("invalid_instrument", "Review evidence consists of the retained signed trial and judgment")

    def read(self, task, side, budget):
        binding = self.bindings.get(task["identity"], {}).get(side)
        if binding is None:
            raise OwnedFault("unavailable_verifier", "No independent owner-review allocation exists for this actual trial side")
        result = {}
        remaining = self.maximum_bytes
        for role, name in binding.items():
            path = Path(name)
            try:
                resolved = path.resolve(strict=True)
                if not path.is_absolute() or path != resolved or not any(root == resolved.parent or root in resolved.parents for root in self.roots):
                    raise OwnedFault("permission_denied", "Review evidence escaped its exact protected host root")
                descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
            except FileNotFoundError as error:
                raise OwnedFault("review_pending", "The real owner judgment has not been collected; the trial remains resumable") from error
            with os.fdopen(descriptor, "rb") as stream:
                before = os.fstat(stream.fileno())
                if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= remaining:
                    raise OwnedFault("resource_exhausted", "Actual protected review evidence exceeds its admitted extent")
                with reserved(budget, before.st_size * 40 + 65536):
                    data = bytearray()
                    while len(data) < before.st_size:
                        extent = min(65536, before.st_size - len(data))
                        budget.charge(work=extent)
                        chunk = stream.read(extent)
                        if not chunk:
                            raise OwnedFault("corrupt_artifact", "Protected review evidence was truncated")
                        data.extend(chunk)
                    budget.charge(work=1)
                    extra = stream.read(1)
                    after = os.fstat(stream.fileno())
                    if extra or (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns):
                        raise OwnedFault("stale_receipt", "Protected review evidence changed while observed")
                    value = strict_json(data, budget)
                    if not isinstance(value, dict):
                        raise OwnedFault("corrupt_artifact", "A protected review must be its actual signed native envelope")
                    result[role] = value
                # The caller retains the decoded observation through the
                # actual native invocation and releases this reservation.
                budget.charge(reserve=before.st_size * 32 + 8192)
                remaining -= before.st_size
        return result


def artifact_bindings(product):
    """Use actual independently collected outputs, never candidate metadata."""
    from .conformance import Artifact
    result = {}
    for identity, artifact in product.outputs.items():
        if not isinstance(artifact, Artifact):
            raise OwnedFault("invalid_artifact", "Owner review must refer to actual registered outputs")
        result[identity] = {"sha256": artifact.sha256, "bytes": artifact.size,
            "mediaType": artifact.media_type, "namespace": artifact.namespace, "revision": artifact.revision}
    return result
