"""Pinned native interfaces shared by acquisition and owned model execution."""
from __future__ import annotations

from dataclasses import dataclass, field, asdict
from typing import Any, Callable, Mapping, Protocol, Sequence
from hashlib import sha256
import json
import math


class OwnedFault(RuntimeError):
    def __init__(self, code: str, message: str, **details):
        super().__init__(message)
        self.code, self.details = code, details


def canonical(value: Any) -> bytes:
    return json.dumps(value, sort_keys=True, ensure_ascii=False,
                      separators=(",", ":"), allow_nan=False).encode("utf-8")


def digest(value: Any) -> str:
    return sha256(canonical(value)).hexdigest()


PROFILES = frozenset(f"E{i:02}" for i in range(1, 10))


@dataclass(frozen=True)
class Architecture:
    """An owned model topology, never a remote model/checkpoint identifier.

    Dimensions are engineering configuration, not fixed product ceilings.
    Each derivative gets its own parameters, codec and semantic contracts.
    """
    profile: str
    width: int = 768
    depth: int = 16
    heads: int = 12
    latent_channels: int = 32
    codec_widths: tuple[int, ...] = (128, 256, 512)
    context_width: int = 256
    vocabulary: int = 32768
    window: int = 256
    memory_slots: int = 32
    input_channels: int | None = None
    sample_rate: int = 48000
    region_classes: int = 256
    instances: int = 128
    landmarks: int = 64
    source_audio_channels: int = 2
    version: int = 1

    def __post_init__(self):
        if self.input_channels is None:
            object.__setattr__(self, "input_channels", 2 if self.profile in ("E05", "E06") else 4)
        if self.profile not in PROFILES or self.version != 1:
            raise OwnedFault("unsupported_profile", "Unknown owned architecture")
        fields = (self.width, self.depth, self.heads, self.latent_channels,
                  self.context_width, self.vocabulary, self.window,
                  self.memory_slots, self.input_channels, self.sample_rate,
                  self.region_classes, self.instances, self.landmarks, self.source_audio_channels)
        if any(type(x) is not int or x <= 0 for x in fields):
            raise OwnedFault("invalid_architecture", "Dimensions must be positive integers")
        if self.width % self.heads or self.width % 2:
            raise OwnedFault("invalid_architecture", "Attention width/head alignment")
        if not self.codec_widths or any(type(x) is not int or x <= 0 for x in self.codec_widths):
            raise OwnedFault("invalid_architecture", "Codec channels")

    @property
    def dimensions(self):
        return 3 if self.profile == "E04" else 1 if self.profile in ("E05", "E06") else 2

    def record(self):
        return asdict(self)

    @classmethod
    def from_record(cls, value):
        value = dict(value)
        value["codec_widths"] = tuple(value.get("codec_widths", (128, 256, 512)))
        return cls(**value)


@dataclass
class Budget:
    max_bytes: int
    max_work: int
    max_outputs: int
    cancelled: Callable[[], bool] = lambda: False
    work: int = 0
    output_bytes: int = 0
    reservations: int = 0

    def charge(self, work=0, reserve=0, output=0):
        if self.cancelled():
            raise OwnedFault("cancelled", "Invocation cancelled; promotion revoked")
        if min(work, reserve, output) < 0:
            raise OwnedFault("invalid_budget", "Negative charge")
        if self.work + work > self.max_work or self.reservations + reserve > self.max_bytes:
            raise OwnedFault("resource_exhausted", "Declared work or memory budget exhausted")
        if self.output_bytes + output > self.max_outputs:
            raise OwnedFault("resource_exhausted", "Declared output budget exhausted")
        self.work += work
        self.reservations += reserve
        self.output_bytes += output

    def release(self, size):
        if size < 0 or size > self.reservations:
            raise OwnedFault("invalid_budget", "Reservation release mismatch")
        self.reservations -= size


@dataclass(frozen=True)
class NativeHandle:
    namespace: str
    revision: str
    object_id: str
    role: str
    representation: str
    lease: str
    units: str = "dimensionless"
    frame: str | None = None
    lease_epoch: int = 0
    generation: int = 0
    selector: str = ""


@dataclass(frozen=True)
class Offer:
    owner: str
    revision: str
    mechanism: str
    contract: str
    input_roles: tuple[str, ...]
    output_roles: tuple[str, ...]
    effects: frozenset[str] = frozenset()


class NativeBackend(Protocol):
    """Host adapter must mediate grants, exact pins, budgets and actual calls."""
    def query(self, handle: NativeHandle, selector: Mapping[str, Any], budget: Budget) -> Mapping[str, Any]: ...
    def invoke(self, offer: Offer, inputs: Mapping[str, Any], budget: Budget) -> Mapping[str, Any]: ...
    def verify(self, predicates: Sequence[Mapping[str, Any]], state: Any, budget: Budget) -> Sequence[Mapping[str, Any]]: ...


@dataclass
class NativeContext:
    backend: NativeBackend
    pins: Mapping[str, str | Sequence[str]]
    handles: tuple[NativeHandle, ...]
    offers: tuple[Offer, ...]
    grants: frozenset[str]
    budget: Budget
    receipts: list[Mapping[str, Any]] = field(default_factory=list)

    def is_pinned(self, namespace, revision):
        value = self.pins.get(namespace)
        return value == revision if isinstance(value, str) else isinstance(value, (tuple, list, frozenset, set)) and revision in value

    def query(self, handle, selector):
        if handle not in self.handles or not self.is_pinned(handle.namespace, handle.revision):
            raise OwnedFault("stale_receipt", "Native handle is outside the pinned context")
        result = self.backend.query(handle, selector, self.budget)
        if result.get("revision") != handle.revision:
            raise OwnedFault("stale_receipt", "Query returned an unpinned revision")
        self.receipts.append({"kind": "query", "handle": asdict(handle), "selector": selector,
                              "receipt": result.get("receipt"), "status": result.get("status")})
        return result

    def invoke(self, contract, inputs):
        candidates = [o for o in self.offers if o.contract == contract]
        if not candidates:
            raise OwnedFault("unavailable_dependency", "Required native operation is unavailable", contract=contract)
        if len(candidates) != 1:
            raise OwnedFault("ambiguous", "Native operation requires an explicit bound offer", contract=contract)
        return self.invoke_offer(candidates[0], inputs)

    def invoke_offer(self, offer, inputs):
        """Use one actual admitted offer, including its independent revision."""
        if offer not in self.offers or not self.is_pinned(offer.owner, offer.revision) or not offer.effects <= self.grants:
            raise OwnedFault("permission_denied", "Operation exceeds pinned capability scope")
        if set(inputs) != set(offer.input_roles):
            raise OwnedFault("semantic_incompatibility", "Native operation role mismatch")
        result = self.backend.invoke(offer, inputs, self.budget)
        if result.get("revision") != offer.revision or result.get("status") != "ok":
            raise OwnedFault(result.get("status", "invalid_result"), "Native producer did not satisfy its call", result=result)
        if set(result.get("outputs", {})) != set(offer.output_roles):
            raise OwnedFault("semantic_incompatibility", "Native producer output roles changed")
        self.receipts.append({"kind": "invoke", "offer": asdict(offer), "receipt": result.get("receipt")})
        return result["outputs"]

    def accept(self, predicates, state):
        results = list(self.backend.verify(predicates, state, self.budget))
        expected = [p["id"] for p in predicates]
        if [r.get("id") for r in results] != expected:
            raise OwnedFault("invalid_verifier", "Independent verifier coverage/order mismatch")
        failures = [r for r in results if r.get("verdict") != "true"]
        if failures:
            raise OwnedFault("unaccepted_candidate", "Exact obligations are false or unknown", failures=failures)
        return results


@dataclass(frozen=True)
class EvidenceGrant:
    authority: str
    receipt: str
    sources: frozenset[str]
    purposes: frozenset[str]
    expires_at: int
    allowed_hosts: frozenset[str] = frozenset()

    def require(self, source, purpose, observed_time):
        if source not in self.sources or purpose not in self.purposes or observed_time >= self.expires_at:
            raise OwnedFault("permission_denied", "Evidence use is not authorized by the pinned grant", source=source, purpose=purpose)


@dataclass(frozen=True)
class AcquisitionRecord:
    source: str
    sha256: str
    source_group: str
    identity_group: str
    work_group: str
    split: str
    rights_receipt: str
    modality: str
    path: str
    lineage: tuple[str, ...] = ()
    epistemic: str = "observation"

    def validate(self):
        if self.split not in ("construction", "development", "sealed"):
            raise OwnedFault("invalid_evidence", "Unrecognized evidence partition")
        if len(self.sha256) != 64 or any(c not in "0123456789abcdef" for c in self.sha256):
            raise OwnedFault("invalid_evidence", "Invalid evidence content digest")
        if not all((self.source_group, self.identity_group, self.work_group, self.rights_receipt)):
            raise OwnedFault("invalid_evidence", "Evidence grouping and rights are mandatory")


def finite(values):
    if not all(math.isfinite(float(x)) for x in values):
        raise OwnedFault("invalid_input", "Nonfinite native numeric value")
