"""Actual native experiments for the separately authorized full-product phase.

This is an adapter to the existing C-ABI host and independent byte observers.
It does not build a library, acquire a model, manufacture a fixture, interpret
an expected answer as evidence, or introduce a product application. Host file,
owner and storage grants are supplied separately from frozen trial requests.
Nothing executes or opens a product file on import.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass, field, replace
from hashlib import sha256
from pathlib import Path
from types import MappingProxyType
import math
import os
import stat
import time

from .contracts import OwnedFault, canonical, digest
from .conformance import Artifact, ActualArtifacts, reserved
from .independent_package import IndependentPackageReader, Limits as ReaderLimits
from .ownership import MemoryOwner, inventory
from .package_observation import native_deadline, observe_three_readers, ReaderGrant
from .experiment_authority import ExperimentCapability, HOST_METHODS, SENSITIVE_FIELDS, operation_capability
from .native_backend import _native_grant
from .retained_trial import RetainedTrialStore, RetainedTrial, CombinedSources


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


INSPECTION = frozenset({"capabilities", "inspect", "packages", "nativeQuery", "query", "nativeResourceRead", "resourceInfo", "nativeVerify", "verifyClosure", "characterGraphMatch",
    "derivativeDescribe", "derivativeSelect", "derivativeValidate", "derivativeProfiles", "verifyClosure", "viewState",
    "derivativeView", "sceneDescribe", "scenePick", "imagePick", "viewSection", "viewSelect", "viewOrbit", "viewMode",
    "viewIsolate", "viewImage", "viewPalette", "viewScroll", "viewGraph", "viewVersion", "viewMenu", "mediaInfo", "mediaWaveform",
    "mediaSelect", "mediaSeek", "audio", "toggle", "tick", "textScale", "history", "compare", "nativeText",
    "viewStudy", "mediaCompare", "viewScore", "mediaStem", "viewEditorial", "viewRecognitionEvidence",
    "resultPick", "resultPresentation", "nativeRecognitionCorrection", "nativeConstructedView",
    "nativeRefinementComparison", "nativeResultCorrection"})
EXECUTION = frozenset({"nativeInvoke", "derivativeInvoke", "viewOperation", "nativeExport", "conversationResolve", "contextCommand",
    "nativeRetainedAnimationCorrection", "nativeRetainedSpatialAnimationCorrection", "nativeRetainedSurfaceCorrection"})
OWNER_EFFECTS = frozenset({"conversationCommit", "nativeStagePatch", "nativeCommitPatch", "clipIssue", "clipAttach", "clipRevoke", "clipDetach"})
HOST_FIELDS = frozenset({"path", "journal", "directory", "outputPath", "signingKeyFile", "trustedKeys", "revokedKeys",
    "minimumEpochs", "dependencies", "publication", "inspectUntrusted", "preservedBaselineSha256", "compute", "edit", "construct"}) | SENSITIVE_FIELDS


def _admit_refinement_selection(request):
    # The ordinary method also starts new visualization/correction work.
    # This independent observer is restricted to reviewing already retained
    # artifacts; never let a trial call the edit producer or change the view.
    if (set(request)!={"method","operation","namespace","revision","object","refinementPolicy",
                       "refinementCandidates","updateViewSelection"}
            or request["operation"]!="selectIndependentRefinementSet"
            or request["updateViewSelection"] is not False):
        fail("permission_denied","Native experiment permits only read-only independent refinement set selection")


def _observe_refinement_selection(request, result, budget):
    def pin(value):
        return {key:value.get(key) for key in ("namespace","revision","object")}

    raw=result.get("rawBaseline")
    offered=request["refinementCandidates"]
    alternatives=result.get("alternatives")
    policy=request["refinementPolicy"]
    body=policy.get("body") if isinstance(policy,dict) else None
    if (result.get("schema")!="asterion.retained-raster-refinement-set-selection/1"
            or result.get("canonicalPublication") is not False or result.get("ownerAcceptance")!="not-observed"
            or not isinstance(raw,dict) or not isinstance(body,dict)
            or raw!=body.get("rawBaseline") or pin(raw)!=pin(request)
            or result.get("comparisonGrid")!=body.get("comparisonGrid")
            or raw.get("replacement")!="not-authorized" or not isinstance(offered,list)
            or not isinstance(alternatives,list) or not 2<=len(offered)==len(alternatives)<=6):
        fail("invalid_observation","Native selection did not bind the exact signed set and immutable raw fallback")
    selected=result.get("selected")
    if not isinstance(selected,dict) or result.get("selection")!=pin(selected):
        fail("invalid_observation","Native selection did not return an exact retained member")
    reasons=("immutable-raw-fallback","tied-best-immutable-raw-fallback")
    admissible=[]
    for review,alternative in zip(offered,alternatives,strict=True):
        budget.charge(work=1)
        candidate=alternative.get("candidate") if isinstance(alternative,dict) else None
        allow=alternative.get("individuallyAdmissible") if isinstance(alternative,dict) else None
        if (not isinstance(review,dict) or not isinstance(candidate,dict) or type(allow) is not bool
                or candidate.get("object")!=review.get("candidateObject") or any(
                    candidate.get(key)!=raw.get(key) for key in ("namespace","revision"))
                or candidate.get("object")==raw.get("object") or candidate.get("resource")==raw.get("resource")):
            fail("invalid_observation","Native selection substituted or lost an already retained reviewed alternative")
        if allow:
            admissible.append(candidate)
    if result.get("candidateSelected") is True:
        valid=(result.get("reason")=="unique-best-measured-fidelity"
               and sum(member==selected for member in admissible)==1)
    else:
        reason=result.get("reason")
        valid=(result.get("candidateSelected") is False and reason in reasons and selected==raw
               and (not admissible if reason==reasons[0] else len(admissible)>=2))
    if not valid:
        fail("invalid_observation","Native best-valid selection did not preserve the exact immutable raw fallback")


def exact_pointer(value, pointer):
    if not isinstance(pointer, str) or pointer and not pointer.startswith("/"):
        fail("invalid_experiment", "An observation reference needs an exact JSON pointer")
    if not pointer:
        return value
    current = value
    for token in pointer[1:].split("/"):
        # Reject malformed escapes instead of silently pointing elsewhere.
        index = 0
        while index < len(token):
            if token[index] == "~":
                if index + 1 == len(token) or token[index + 1] not in "01":
                    fail("invalid_experiment", "Malformed observation pointer escape")
                index += 2
            else:
                index += 1
        token = token.replace("~1", "/").replace("~0", "~")
        if isinstance(current, dict) and token in current:
            current = current[token]
        elif isinstance(current, list) and token.isascii() and token.isdecimal() and (token == "0" or not token.startswith("0")) and int(token) < len(current):
            current = current[int(token)]
        else:
            fail("missing_observation", "Frozen experiment refers to an absent actual result", pointer=pointer)
    return current


def artifact_set_contains(policy, identity):
    prefix = policy["prefix"] + "-"
    if not identity.startswith(prefix):
        return False
    suffix = identity[len(prefix):]
    return suffix.isascii() and suffix.isdecimal() and (suffix == "0" or not suffix.startswith("0"))


def artifact_selections(step, result, budget):
    """Select all actual conventional members of a bounded retained result.

    Native high-resolution studies include internal tile resources. PNG
    membership is selected from the actual returned resource handles, not
    assumed from a fixed artifact index or a candidate filename.
    """
    for export in step.get("artifacts", ()):
        budget.charge(work=1)
        if not isinstance(export, dict) or set(export) != {"id", "pointer"}:
            fail("invalid_artifact", "An individual artifact requires an exact observed handle selector")
        yield export["id"], exact_pointer(result, export["pointer"]), None
    for policy in step.get("artifactSets", ()):
        if (not isinstance(policy, dict) or set(policy) != {"prefix", "pointer", "mediaType", "minimumCount", "maximumCount"}
                or not isinstance(policy["prefix"], str) or not policy["prefix"]
                or not isinstance(policy["mediaType"], str) or not policy["mediaType"]
                or type(policy["minimumCount"]) is not int or type(policy["maximumCount"]) is not int
                or not 1 <= policy["minimumCount"] <= policy["maximumCount"] <= 4096):
            fail("invalid_artifact", "A retained collection needs its independently frozen media and extent")
        rows = exact_pointer(result, policy["pointer"])
        if not isinstance(rows, list):
            fail("invalid_artifact", "Actual retained resource collection is not a list")
        count = 0
        resources = set()
        with MemoryOwner(budget) as owner:
            for handle in rows:
                budget.charge(work=1)
                if not isinstance(handle, dict) or not isinstance(handle.get("mime"), str):
                    fail("invalid_artifact", "Actual retained collection contains an invalid resource descriptor")
                if handle["mime"] != policy["mediaType"]:
                    continue
                resource = handle.get("resource")
                if not isinstance(resource, str) or resource in resources:
                    fail("invalid_artifact", "Actual conventional collection repeats or lacks a resource identity")
                resources.add(resource)
                owner.claim(resources)
                if count >= policy["maximumCount"]:
                    fail("incompatible_output", "Actual retained collection exceeds its frozen membership limit")
                yield policy["prefix"] + "-" + str(count), handle, policy["mediaType"]
                count += 1
            if count < policy["minimumCount"]:
                fail("incompatible_output", "Actual retained collection omits required conventional outputs")


def resolve_observed(value, observations, budget, depth=0):
    """References select actual preceding results; literals remain literals."""
    budget.charge(work=1)
    if depth > 128:
        fail("resource_exhausted", "Frozen experiment reference depth")
    if isinstance(value, dict):
        if set(value) == {"observedStep", "pointer"}:
            if value["observedStep"] not in observations:
                fail("missing_observation", "A future or missing operation cannot supply trial input")
            selected = exact_pointer(observations[value["observedStep"]]["result"], value["pointer"])
            extent = sum(inventory(selected).values())
            with reserved(budget, extent * 2 + 4096):
                return deepcopy(selected)
        return {key: resolve_observed(item, observations, budget, depth + 1) for key, item in value.items()}
    if isinstance(value, list):
        return [resolve_observed(item, observations, budget, depth + 1) for item in value]
    if value is None or type(value) in (str, bool, int) or type(value) is float and math.isfinite(value):
        return value
    fail("invalid_experiment", "A frozen request must be a finite JSON value")


@dataclass(frozen=True)
class ExperimentGrant:
    """Per-native-operation ceilings plus a complete sequence step/wall cap.

    The separate shared Budget is the aggregate Python/observation/work grant.
    Each open native session retains its entire memory ceiling in that shared
    budget, including caches and native runtime workspaces, until it closes.
    """
    work: int
    read_bytes: int
    memory_bytes: int
    output_bytes: int
    wall_seconds: int
    maximum_steps: int
    depth: int = 128
    branches: int = 1_000_000

    def __post_init__(self):
        if any(type(value) is not int or value <= 0 for value in vars(self).values()):
            fail("invalid_budget", "Each native experiment needs explicit positive frozen resource limits")

    def native(self):
        return {name: getattr(self, name) for name in ("work", "read_bytes", "memory_bytes", "output_bytes", "depth", "branches")}


@dataclass(frozen=True)
class CreatedPackageGrant:
    """Independent host-selected physical destination; never a returned path."""
    path: Path
    namespace: str
    profile: str
    maximum_bytes: int

    def validate(self, writable_root):
        if (writable_root is None or self.profile not in {f"K{i:02}" for i in range(1,8)} | {f"E{i:02}" for i in range(1,10)}
                or not isinstance(self.namespace,str) or not self.namespace
                or type(self.maximum_bytes) is not int or self.maximum_bytes <= 0):
            fail("invalid_experiment", "Created-file observation requires a separate target and extent grant")
        target = self.path.absolute()
        root = writable_root.resolve(strict=True)
        if target != target.resolve(strict=False) or not target.is_relative_to(root) or not target.parent.is_dir():
            fail("permission_denied", "Created-file destination escaped its exact host-selected disposable root")
        return target


@dataclass(frozen=True)
class ExperimentFile:
    """A host-selected exact file, with secrets excluded from trial data."""
    path: Path
    namespace: str
    revision: str
    profile: str
    options: dict
    writable_root: Path | None = None
    allowed_effects: frozenset[str] = frozenset()
    operation_capabilities: dict[str, ExperimentCapability] = field(default_factory=dict)
    # Independently prepared, read-only physical package variants. Neither
    # their paths nor their authority may be supplied by a trial request.
    closure_variants: dict[str, Path] = field(default_factory=dict)
    created_package_targets: dict[str, CreatedPackageGrant] = field(default_factory=dict)
    preserved_baseline_sha256: str | None = None

    def validate(self):
        path = self.path.resolve(strict=True)
        if not path.is_file() or len(self.revision) != 64 or any(c not in "0123456789abcdef" for c in self.revision):
            fail("invalid_experiment", "A trial file needs an ordinary source and an exact revision")
        if self.options.get("inspectUntrusted") or not self.options.get("trustedKeys"):
            fail("untrusted_experiment", "Production experiments require the actual admitted file authority")
        if self.preserved_baseline_sha256 is not None:
            pin = self.preserved_baseline_sha256
            if (not isinstance(pin, str) or len(pin) != 64 or any(c not in "0123456789abcdef" for c in pin)
                    or self.allowed_effects or self.operation_capabilities or self.created_package_targets or self.closure_variants
                    or any(self.options.get(k) for k in ("edit", "construct", "publication", "taskRuntime"))):
                fail("permission_denied", "Preserved baselines require an exact digest and read-only trial bindings")
        if not self.allowed_effects <= OWNER_EFFECTS:
            fail("invalid_experiment", "Unknown native owner effect in the host experiment grant")
        if self.allowed_effects:
            if self.writable_root is None or not path.is_relative_to(self.writable_root.resolve(strict=True)):
                fail("permission_denied", "Mutation experiments must use a host-created disposable fixture copy")
            if self.options.get("edit") is not True:
                fail("permission_denied", "Fixture mutation requires the independent owner's actual native edit grant")
        cache = self.options.get("projectionCache")
        if cache is not None:
            if (not isinstance(cache, dict) or set(cache) != {"directory", "maximumBytes"}
                    or self.writable_root is None or self.options.get("compute") is not True
                    or type(cache["maximumBytes"]) is not int or cache["maximumBytes"] <= 0):
                fail("permission_denied", "Disposable cache observation requires its own independent host grant")
            directory = Path(cache["directory"])
            root = self.writable_root.resolve(strict=True)
            if (not directory.is_absolute() or directory.resolve(strict=True) != directory
                    or not directory.is_dir() or directory.name != "asterion-disposable-projections"
                    or not directory.is_relative_to(root) or path.is_relative_to(directory)):
                fail("permission_denied", "Only the protected disposable projection directory can be evicted")
        for identity, capability in self.operation_capabilities.items():
            if not isinstance(identity, str) or not identity or not isinstance(capability, ExperimentCapability):
                fail("invalid_experiment", "Each host operation needs a distinct exact capability")
            capability.validate(self.writable_root)
            if capability.method in {"projectionCache", "searchEmbeddingCache"} and cache is None:
                fail("permission_denied", "A projection capability requires the allocated disposable directory")
            if capability.method in {"nativeExperience", "nativeLearningCycle", "nativeCreator", "nativeOriginalCharacter",
                                      "nativeCollection", "nativeResearch"} and capability.mutates:
                if self.options.get("edit") is not True or not path.is_relative_to(self.writable_root.resolve(strict=True)):
                    fail("permission_denied", "Owned memory and promotion trials require a disposable writable owner file")
        for name, variant in self.closure_variants.items():
            if not isinstance(name, str) or not name or not isinstance(variant, Path):
                fail("invalid_experiment", "Independent closure variants require host-selected file bindings")
            target = variant.resolve(strict=True)
            if not target.is_file() or target.samefile(path):
                fail("invalid_experiment", "A closure omission requires a separate actual package copy")
        return path


@dataclass
class NativeExperimentOutcome:
    profile: str
    native_state: dict
    outputs: dict
    receipts: list
    _owner: MemoryOwner
    _sources: ActualArtifacts

    @property
    def sources(self):
        return self._sources

    def close(self):
        self._owner.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


class MeteredExperimentResources:
    """Independent byte reads use the same actual bounded native boundary."""
    def __init__(self, experiment, role, deadline):
        self.experiment, self.role, self.deadline = experiment, role, deadline

    def _request(self, method, resource, revision, handle, **fields):
        if self.experiment._closed:
            fail("closed_observation", "Independent native artifact source is closed")
        namespace = resource.split(":", 1)[0]
        scope = {key: handle[key] for key in ("lease", "lease_epoch", "generation", "hostView", "outputView") if handle is not None and key in handle}
        return {"method": method, "namespace": namespace, "revision": revision, "id": resource, **scope, **fields}

    def resource_info(self, resource, revision=None, *, handle=None):
        if revision is None:
            fail("stale_receipt", "Independent resource reading requires its exact source revision")
        request = self._request("nativeQuery", resource, revision, handle, operation="resourceInfo")
        with MemoryOwner(self.experiment.budget) as owner:
            result, _ = self.experiment._invoke(self.role, request, self.deadline, owner)
            info = result.get("info")
            if not isinstance(info, dict) or type(info.get("size")) is not int or info["size"] < 0 or not isinstance(info.get("sha256"), str) or len(info["sha256"]) != 64:
                fail("invalid_artifact", "Actual native resource metadata has no exact hash/extent")
            mime = info.get("mime")
            if not isinstance(mime, str) or not 0 < len(mime) <= 256:
                fail("invalid_artifact", "Actual native resource media type is not bounded text")
            return {"size": info["size"], "sha256": info["sha256"], "mime": mime}

    def stream(self, resource, revision, start=0, end=None, *, handle=None):
        info = self.resource_info(resource, revision, handle=handle)
        end = info["size"] if end is None else end
        if type(start) is not int or type(end) is not int or not 0 <= start <= end <= info["size"]:
            fail("invalid_artifact", "Independent byte range escapes its actual native extent")
        while start < end:
            available = self.experiment.budget.max_bytes - self.experiment.budget.reservations
            width = min(65536, max(0, (available - (1 << 20)) // 512), max(0, (self.experiment.grant.output_bytes - 4096) // 4))
            if width <= 0:
                fail("resource_exhausted", "Independent range has no complete native JSON/byte workspace")
            stop = min(end, start + width)
            request = self._request("nativeResourceRead", resource, revision, handle, start=start, end=stop)
            with MemoryOwner(self.experiment.budget) as owner:
                result, _ = self.experiment._invoke(self.role, request, self.deadline, owner)
                values = result.get("bytes")
                if result.get("revision") != revision or not isinstance(values, list) or len(values) != stop - start or any(type(value) is not int or not 0 <= value <= 255 for value in values):
                    fail("invalid_artifact", "Actual independent native read changed revision/extent/octet type")
                with reserved(self.experiment.budget, len(values)):
                    raw = bytes(values)
                    yield raw
                    raw = None
            start = stop


class TrialArtifactSources:
    """Each actual resource handle retains the particular granting session."""
    def __init__(self, path_reader, readers):
        self.path_reader, self.readers = path_reader, readers

    def _reader(self, artifact):
        if artifact.resource is not None:
            if artifact.identity not in self.readers:
                fail("unavailable_source", "Actual artifact has no exact session grant")
            return self.readers[artifact.identity]
        return self.path_reader

    def blocks(self, artifact, budget):
        yield from self._reader(artifact).blocks(artifact, budget)

    def read(self, artifact, budget):
        return self._reader(artifact).read(artifact, budget)


def recovery_submission(experiment, plan, task, side):
    """Independent host derives a separate key per frozen plan/trial/side."""
    if side not in {"baseline", "candidate"} or not all(isinstance(v, str) and v for v in (plan, task)):
        fail("invalid_experiment", "Exact frozen recovery allocation is required")
    return {"key": digest({"scope": "asterion.independent-visual-submission/1", "plan": plan, "task": task, "side": side}),
            "recipeDigest": digest(experiment)}


class NativeExperimentSession:
    """Execute real query/invoke/edit/view/export sequences on exact files.

    Host-selected authority and paths never come from the trial or its result.
    A reopened session really discards its disposable session caches. Offline
    confinement and process-wide peaks are deliberately separate observations;
    this in-process adapter cannot certify either from a requested flag.
    """
    def __init__(self, library, files, *, primary, grant, budget, phase_grants, artifact_roots=(), capture_root=None, reader_configuration=None):
        if not {"product_execution", "independent_evaluation"} <= set(phase_grants):
            fail("execution_not_authorized", "Native product experiments belong to the later validation phase")
        if not isinstance(grant, ExperimentGrant) or primary not in files:
            fail("invalid_experiment", "Native experiment has no frozen primary file/resource grant")
        if any(not isinstance(file, ExperimentFile) for file in files.values()):
            fail("invalid_experiment", "Trial files must be separate host-granted exact bindings")
        self.library = library
        self.files = MappingProxyType({role: replace(file, options=deepcopy(file.options),
            closure_variants=dict(file.closure_variants), operation_capabilities={name: replace(capability, bindings=deepcopy(capability.bindings))
                for name, capability in file.operation_capabilities.items()},
            created_package_targets=dict(file.created_package_targets)) for role, file in files.items()})
        self.primary, self.grant, self.budget = primary, grant, budget
        self.phase_grants = frozenset(phase_grants)
        self.reader_configuration = reader_configuration
        self.sessions, self.options, self.paths = {}, {}, {}
        self._capability_uses = {role: {} for role in self.files}
        self._reopen_required = set()
        self.revisions = {role: file.revision for role, file in self.files.items()}
        self.artifact_roots = tuple(Path(root).resolve(strict=True) for root in artifact_roots)
        self.capture_root = None if capture_root is None else Path(capture_root).resolve(strict=True)
        if self.capture_root is not None and not self.capture_root.is_dir():
            fail("permission_denied", "Actual frame capture requires its host-granted output directory")
        if self.capture_root is not None and self.capture_root not in self.artifact_roots:
            self.artifact_roots += (self.capture_root,)
        self._closed = False
        self._capture_directory = None
        self._native_reservations = {}
        self._retained = MemoryOwner(budget)
        try:
            if self.capture_root is not None:
                self._capture_directory = os.open(self.capture_root, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0))
            self._retained.claim({"files": {role: {"namespace": file.namespace, "revision": file.revision, "profile": file.profile} for role, file in files.items()}})
            for role, file in self.files.items():
                self.paths[role] = file.validate()
                for key, target in file.created_package_targets.items():
                    if not isinstance(key,str) or not key or not isinstance(target, CreatedPackageGrant):
                        fail("invalid_experiment", "Exact named physical created-file grant required")
                    path = target.validate(file.writable_root)
                    if path == self.paths[role] or not any(path.is_relative_to(root) for root in self.artifact_roots):
                        fail("permission_denied", "Created-file output is not in the independently granted artifact roots")
                options = deepcopy(file.options)
                if options.get("revision") not in (None, file.revision):
                    fail("stale_receipt", "Host options and frozen file revision differ", role=role)
                options.update(revision=file.revision, compute=True, budget=grant.native())
                if "preservedBaselineSha256" in options:
                    fail("permission_denied", "The opening options cannot replace a preserved baseline binding", role=role)
                if file.preserved_baseline_sha256 is not None:
                    options["preservedBaselineSha256"] = file.preserved_baseline_sha256
                self.options[role] = options
            if primary=="motion" and "acquisition-original" in self.files:
                # Positively establish raw-pair closure before _open makes
                # any Creator dependency visible. A contaminated host fails
                # before any native session is allocated.
                from .wp04_d15_candidate import preflight_d15_acquisition
                self._d15_original_preflight=preflight_d15_acquisition(self,frozenset(self.files))
                self._retained.claim(self._d15_original_preflight)
            for role in self.files:
                self._open(role)
        except BaseException:
            self.close()
            raise

    def _open(self, role):
        # NativeSession enforces this aggregate for its reader, closures,
        # caches, registered children and working allocations. Reserving the
        # whole grant here prevents independent opened files from each
        # reusing the Python host's same unoccupied memory allowance.
        memory = self.grant.memory_bytes
        self.budget.charge(work=self.grant.work * 2, reserve=memory)
        session = None
        try:
            with reserved(self.budget, 1 << 20):
                session = self.library.open(self.paths[role], **self.options[role])
                observed = session.request({"method": "capabilities", "budget": {**self.grant.native(), "output_bytes": min(self.grant.output_bytes, 8192)}})
            file = self.files[role]
            if observed.get("namespace") != file.namespace or observed.get("revision") != self.revisions[role] or observed.get("profile") != file.profile:
                fail("stale_receipt", "Actual native file differs from its frozen experiment binding", role=role)
            if file.preserved_baseline_sha256 is not None and observed.get("preservedBaselineSha256") != file.preserved_baseline_sha256:
                fail("stale_receipt", "Native opening did not verify the exact preserved baseline bytes", role=role)
        except BaseException:
            if session is not None:
                session.close()
            self.budget.release(memory)
            raise
        self.sessions[role] = session
        self._native_reservations[role] = memory
        self._reopen_required.discard(role)
        return observed

    def _close_file(self, role):
        session = self.sessions.pop(role, None)
        if session is not None:
            session.close()
        retained = self._native_reservations.pop(role, 0)
        self.budget.release(retained)

    def close(self):
        if self._closed:
            return
        for role in tuple(self.sessions):
            self._close_file(role)
        if self._capture_directory is not None:
            os.close(self._capture_directory)
            self._capture_directory = None
        self._retained.close()
        self._closed = True

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def _invoke(self, role, request, deadline, owner, *, submission_prefix=None, rejected_dispatch=None):
        if role in self._reopen_required:
            fail("stale_receipt", "An actual publication requires the explicit native reopen step before further use", file=role)
        method = request.get("method")
        if not isinstance(request.get("params", {}), dict):
            fail("invalid_experiment", "Native request parameters must be a named record")
        if method not in INSPECTION | EXECUTION | OWNER_EFFECTS | HOST_METHODS.keys():
            fail("invalid_experiment", "A frozen native sequence cannot create a new host capability", method=method)
        if method=="nativeResultCorrection":
            _admit_refinement_selection(request)
        if method == "nativeCreator" and request.get("operation") == "clinicalCandidatePanel":
            self._private_clinical_panel_path(role, request.get("job"))
        if method=="nativeMaterializePortable" and "portable_materialization" not in self.phase_grants:
            fail("execution_not_authorized","D21 portable materialization requires its own separate later host grant")
        forbidden = HOST_FIELDS - {"dependencies"} if method in {"nativeConstruct", "nativeStageCandidate"} else HOST_FIELDS
        if set(request) & forbidden or set(request.get("params", {})) & forbidden:
            fail("permission_denied", "Trial input cannot replace host paths, sources or authority")
        if method in OWNER_EFFECTS and method not in self.files[role].allowed_effects:
            fail("permission_denied", "This native owner effect is not granted on the disposable trial file", method=method)
        call, binding = operation_capability(request, self.files[role].operation_capabilities,
            self._capability_uses[role], self.files[role].writable_root)
        if submission_prefix is not None:
            if (method != "derivativeTask" or request.get("operation") != "start"
                    or binding is None or not isinstance(call.get("submission"), dict)
                    or not isinstance(submission_prefix, str) or len(submission_prefix) != 64
                    or any(char not in "0123456789abcdef" for char in submission_prefix)):
                fail("permission_denied", "A prefix can be injected only by its actual frozen submission host")
            call["submissionPrefixDigest"] = submission_prefix
        remaining_work = min(self.grant.work, self.budget.max_work - self.budget.work)
        available = self.budget.max_bytes - self.budget.reservations
        request_size = sum(inventory(call).values())
        # The C call's output bytes and Python's decoded tree coexist. The
        # complete configured worst case is admitted before crossing the ABI.
        output_limit = min(self.grant.output_bytes, self.budget.max_outputs - self.budget.output_bytes)
        reply_limit = min(output_limit, max(0, (available - request_size * 3 - 65536) // 96))
        if reply_limit <= 0:
            fail("resource_exhausted", "No complete native response/JSON workspace remains")
        bridge = reply_limit * 96 + request_size * 3 + 65536
        native_memory = self._native_reservations[role]
        if native_memory < 65536 or remaining_work <= 0:
            fail("resource_exhausted", "Native call, retained observations and host projection exceed the trial grant")
        limits = {**self.grant.native(), "work": remaining_work, "memory_bytes": native_memory, "output_bytes": output_limit}
        selected = request.get("budget", request.get("params", {}).get("budget"))
        if selected is not None:
            if not isinstance(selected, dict) or set(selected) != set(limits) or any(type(value) is not int or value < 0 for value in selected.values()):
                fail("invalid_budget", "A shortened native trial budget must give every exact resource dimension")
            limits = {key: min(value, selected[key]) for key, value in limits.items()}
        if limits["work"] <= 0 or limits["output_bytes"] <= 0:
            fail("resource_exhausted", "No execution or retained-output allowance remains")
        call["budget"] = limits
        # A retained conventional artifact or candidate container spends the
        # output allowance while remaining on the bounded native store. Only
        # the actual reply enters the C buffer and Python projection.
        reply_limit = min(reply_limit, limits["output_bytes"])
        call["maximumReplyBytes"] = reply_limit
        if isinstance(call.get("params"), dict):
            call["params"].pop("budget", None)
        session = self.sessions[role]
        self.budget.charge(reserve=bridge)
        retained_bridge = bridge
        try:
            start = time.monotonic_ns()
            # Debit before crossing the effectful ABI. Interrupted calls and
            # malformed/missing receipts retain their admitted work/output
            # ceiling, including when cancellation remains asserted.
            with _native_grant(self.budget, limits) as debit:
                granted = debit["limits"]
                call["budget"] = granted
                call["maximumReplyBytes"] = min(reply_limit, granted["output_bytes"])
                with native_deadline(session, deadline, self.budget.cancelled):
                    try:
                        result = session.request(call)
                    except Exception:
                        if rejected_dispatch is not None:
                            # Proof of an actual native call, not a local
                            # request-resolution or privilege check failure.
                            rejected_dispatch.update(actualNativeDispatch=True,
                                requestDigest=digest(request),nativeRequestMethod=method,
                                sourceNamespace=self.files[role].namespace,sourceRevision=self.revisions[role])
                        raise
                if not isinstance(result, dict):
                    fail("invalid_receipt", "Native experiment returned no named result envelope")
                reply_bytes = len(canonical(result))
                if reply_bytes > call["maximumReplyBytes"]:
                    fail("invalid_receipt", "Actual native reply exceeds its separately admitted transfer extent")
                receipt = result.get("receipt", {})
                observed = result.get("budget", {})
                if not isinstance(receipt, dict) or not isinstance(observed, dict):
                    fail("invalid_receipt", "Native accounting must be an actual named receipt")
                if any(name in observed and (type(observed[name]) is not int or observed[name] < 0)
                       for name in ("work", "outputBytes")):
                    fail("invalid_receipt", "Native resource counters must be nonnegative integers")
                if type(observed.get("work")) is int:
                    work = observed["work"]
                    accounting = "actual_native_budget"
                elif type(receipt.get("fuel")) is int and type(receipt.get("hostWork")) is int:
                    work = receipt["fuel"] + receipt["hostWork"]
                    accounting = "actual_native_receipt"
                else:
                    work = granted["work"]
                    accounting = "reserved_unreported_ceiling"
                if type(observed.get("outputBytes")) is int:
                    output = max(reply_bytes, observed["outputBytes"])
                    output_accounting = "actual_native_budget"
                else:
                    output = granted["output_bytes"]
                    output_accounting = "reserved_unreported_ceiling"
                if not 0 <= work <= granted["work"] or not 0 <= output <= granted["output_bytes"]:
                    fail("invalid_receipt", "Native resource observation exceeds its actual granted ceiling")
                debit["work"], debit["output"] = work, output
            elapsed = time.monotonic_ns() - start
            extent = sum(inventory(result).values())
            if extent > bridge:
                fail("resource_exhausted", "Actual native response escaped its admitted Python projection")
            observation = {"operation": method, "requestDigest": digest(request), "resultDigest": digest(result),
                "wallNanoseconds": elapsed, "nativeReceipt": receipt, "nativeBudget": observed,
                "workAccounting": accounting, "outputAccounting": output_accounting,
                "replyBytes": reply_bytes, "chargedOutputBytes": output}
            if method=="nativeResultCorrection":
                _observe_refinement_selection(request,result,self.budget)
            if method in {"nativeInvoke", "nativeRefinementComparison", "nativeResultCorrection", "derivativeInvoke",
                          "nativeTask", "derivativeTask", "derivativeAction"} or (
                              method == "nativeLearningCycle" and request.get("operation") in
                              {"verifyWorkedD17Reuse", "verifyWorkedD18Rollback", "verifyG12Governance"}):
                # Positive proof belongs to the actual host dispatch, not to
                # the producer result. Expected-error evidence is recorded by
                # the separate exception path and cannot impersonate success.
                operation = "prepareIndependentComparison" if method == "nativeRefinementComparison" else request.get("operation")
                observation.update(actualNativeDispatch=True, nativeRequestMethod=method,
                    nativeOperation=operation, sourceNamespace=self.files[role].namespace,
                    sourceRevision=self.revisions[role])
            if binding is not None:
                observation["hostBinding"] = binding
                observation["nativeOperation"] = request.get("operation")
            if method == "nativeCreator" and request.get("operation") == "clinicalCandidatePanel":
                observation.update(actualNativeDispatch=True, nativeRequestMethod=method, file=role,
                    sourceNamespace=self.files[role].namespace, sourceRevision=self.revisions[role],
                    privateClinicalJob=request["job"])
            own_construct = method in {"nativeConstruct", "nativePublishCandidate"} and call.get("path") == str(self.paths[role])
            memory_publication = result.get("operationalMemory", {}).get("publication", {})
            own_memory = (method in {"nativeExperience", "nativeLearningCycle"} and result.get("published") is True) or memory_publication.get("published") is True
            own_rollback = (method == "nativeLearningCycle" and request.get("operation") == "rollback-publication"
                            and result.get("phase") == "rolled-back" and result.get("rollback", {}).get("published") is True
                            and result.get("revision") == result["rollback"].get("revision"))
            if method in {"conversationCommit", "nativeCommitPatch"} or own_construct or own_memory or own_rollback:
                # Both actual owner-commit boundaries return the committed
                # immutable revision. Do not start an unbudgeted second call
                # after publication merely to reconstruct that observation.
                publication = memory_publication if memory_publication.get("published") is True else result
                if (method in {"conversationCommit", "nativeCommitPatch"} and publication.get("status") != "committed") or publication.get("namespace", self.files[role].namespace) != self.files[role].namespace:
                    fail("invalid_publication", "Actual native owner publication returned another identity/status")
                revision = publication.get("revision")
                if not isinstance(revision, str) or len(revision) != 64 or any(c not in "0123456789abcdef" for c in revision):
                    fail("invalid_publication", "Actual fixture publication returned no immutable revision")
                observation["previousRevision"], observation["publishedRevision"] = self.revisions[role], revision
                self.revisions[role] = revision
                self.options[role]["revision"] = revision
                if own_construct or publication.get("sessionState") == "reopen-required":
                    self._reopen_required.add(role)
            call = None
            owner.claim({"result": result, "observation": observation}, credit=retained_bridge)
            retained_bridge = 0
            return result, observation
        finally:
            if retained_bridge:
                self.budget.release(retained_bridge)

    def _capture(self, raw, *, identity, role, media_type="image/png"):
        if self.capture_root is None:
            fail("unavailable_output", "The host did not grant a directory for actual device observations")
        self.budget.charge(work=len(raw))
        fingerprint = sha256(raw).hexdigest()
        path = self.capture_root / (("native-frame-" + fingerprint + ".png") if media_type == "image/png"
            else ("native-codec-" + fingerprint + ".bin"))
        try:
            descriptor = os.open(path.name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600, dir_fd=self._capture_directory)
        except FileExistsError:
            descriptor = os.open(path.name, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0), dir_fd=self._capture_directory)
            with os.fdopen(descriptor, "rb") as stream:
                before = os.fstat(stream.fileno())
                if not stat.S_ISREG(before.st_mode) or before.st_size != len(raw):
                    fail("changed_observation", "An existing capture does not contain the observed frame")
                h = sha256()
                while block := stream.read(65536):
                    self.budget.charge(work=len(block))
                    h.update(block)
                after = os.fstat(stream.fileno())
                if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
                    fail("changed_observation", "A retained capture changed while it was independently read")
            if h.hexdigest() != fingerprint:
                fail("changed_observation", "Actual prior capture bytes differ from their observed digest")
        else:
            try:
                with os.fdopen(descriptor, "wb") as stream:
                    for offset in range(0, len(raw), 65536):
                        self.budget.charge(work=min(65536, len(raw) - offset), output=min(65536, len(raw) - offset))
                        stream.write(memoryview(raw)[offset:offset + 65536])
                    stream.flush()
                    os.fsync(stream.fileno())
                os.fsync(self._capture_directory)
            except BaseException:
                try:
                    os.unlink(path.name, dir_fd=self._capture_directory)
                except FileNotFoundError:
                    pass
                raise
        return Artifact(identity, media_type, fingerprint, len(raw), self.files[role].namespace, self.revisions[role], path=str(path))

    def _capture_native_artifact(self, role, step, artifacts, earlier, deadline):
        """Read actual live native bytes before a later step closes that session.

        Use the same independent extent/hash verifier as the final observer.
        Capture files are host-owned, content-addressed, and never selected by
        a candidate. Even a preexisting capture requires a fresh native read.
        """
        if set(step) != {"id", "kind", "file", "artifact"}:
            fail("invalid_experiment", "Native capture cannot alter an observed artifact descriptor")
        identity = step["artifact"]
        artifact = artifacts.get(identity)
        if artifact is None or artifact.resource is None:
            fail("invalid_artifact", "Capture requires a preceding live native resource")
        matching = [prior.get("file", self.primary) for prior in earlier
                    for export in prior.get("artifacts", ()) if export["id"] == identity]
        matching.extend(prior.get("file", self.primary) for prior in earlier
                        for group in prior.get("artifactSets", ()) if artifact_set_contains(group, identity))
        if matching != [role]:
            fail("permission_denied", "Capture must use the exact original native granting session")
        if self.capture_root is None:
            fail("unavailable_output", "The host did not grant protected capture storage")
        source = ActualArtifacts(sessions={(artifact.namespace, artifact.revision):
                                            MeteredExperimentResources(self, role, deadline)})
        path = self.capture_root / ("native-observed-" + artifact.sha256)
        retained = replace(artifact, resource=None, grant=None, path=str(path))
        try:
            descriptor = os.open(path.name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0),
                                 0o600, dir_fd=self._capture_directory)
        except FileExistsError:
            # Never mistake an existing blob for evidence of the present run.
            for block in source.blocks(artifact, self.budget):
                if time.monotonic() >= deadline:
                    fail("resource_exhausted", "Actual native capture exceeded the frozen wall grant")
            for block in ActualArtifacts(roots=[self.capture_root]).blocks(retained, self.budget):
                if time.monotonic() >= deadline:
                    fail("resource_exhausted", "Retained capture verification exceeded the frozen wall grant")
        else:
            try:
                with os.fdopen(descriptor, "wb") as stream:
                    for block in source.blocks(artifact, self.budget):
                        if time.monotonic() >= deadline:
                            fail("resource_exhausted", "Actual native capture exceeded the frozen wall grant")
                        self.budget.charge(work=len(block), output=len(block))
                        stream.write(block)
                    stream.flush()
                    os.fsync(stream.fileno())
                os.fsync(self._capture_directory)
            except BaseException:
                try:
                    os.unlink(path.name, dir_fd=self._capture_directory)
                except FileNotFoundError:
                    pass
                raise
        return retained, {"artifact": identity, "sha256": retained.sha256, "size": retained.size,
                          "mediaType": retained.media_type, "namespace": retained.namespace,
                          "revision": retained.revision, "resource": artifact.resource}

    def _private_clinical_panel_path(self, role, job, panel_pin=None):
        """Resolve only a native-derived name inside the separately granted private journal."""
        file = self.files[role]
        runtime = file.options.get("taskRuntime")
        creator = runtime.get("creator") if isinstance(runtime, dict) else None
        if (not isinstance(creator, dict) or creator.get("privateClinicalPanelStageGrant") is not True
                or creator.get("privateClinicalStudyGrant") is not True or file.writable_root is None
                or not isinstance(creator.get("journal"), str)
                or type(creator.get("maximumCandidateBytes")) is not int or creator["maximumCandidateBytes"] <= 0
                or not isinstance(job, str) or not 1 <= len(job) <= 128 or not job.isascii()
                or not all(c.isalnum() or c in "-_" for c in job)):
            fail("permission_denied", "Clinical panel staging requires the exact separately granted private Creator work")
        journal = Path(creator["journal"])
        root = file.writable_root.resolve(strict=True)
        if (not journal.is_absolute() or journal.resolve(strict=True) != journal or not journal.is_dir()
                or not journal.is_relative_to(root)):
            fail("permission_denied", "Clinical panel journal escapes the protected disposable Creator scope")
        work = journal / job
        if (work.resolve(strict=True) != work or not work.is_dir()
                or not any(work.is_relative_to(allowed) for allowed in self.artifact_roots)):
            fail("permission_denied", "Exact existing Creator job is not under the independent artifact grant")
        if panel_pin is None:
            return work, creator
        if not isinstance(panel_pin, str) or len(panel_pin) != 64 or any(c not in "0123456789abcdef" for c in panel_pin):
            fail("invalid_artifact", "Actual Creator panel omitted its exact deterministic retention identity")
        return work / f"clinical-panel-{panel_pin}.asterion", creator

    def _capture_private_clinical_panel(self, role, step, results, deadline):
        """Independently reopen the exact newly staged copy; no candidate path grants."""
        if set(step) != {"id", "file", "kind", "artifact", "source"}:
            fail("invalid_experiment", "Private clinical capture requires an exact preceding native stage")
        source = step["source"]
        if (not isinstance(source, dict) or set(source) != {"observedStep", "pointer"} or source["pointer"] != ""
                or not isinstance(source["observedStep"], str) or source["observedStep"] not in results):
            fail("invalid_experiment", "Private clinical capture requires the complete actual signed staging response")
        prior = results[source["observedStep"]]
        issued, dispatch = prior["result"], prior["observation"]
        if (not isinstance(issued, dict) or dispatch.get("actualNativeDispatch") is not True
                or dispatch.get("nativeRequestMethod") != "nativeCreator"
                or dispatch.get("nativeOperation") != "clinicalCandidatePanel" or dispatch.get("file") != role
                or dispatch.get("resultDigest") != digest(issued)
                or not isinstance(issued.get("panelPin"), str) or dispatch.get("privateClinicalJob") != issued.get("job")):
            fail("invalid_observation", "Private clinical capture was not produced by its actual separately granted Creator stage")
        path, creator = self._private_clinical_panel_path(role, issued["job"], issued["panelPin"])
        if time.monotonic() >= deadline:
            fail("resource_exhausted", "Private clinical capture exceeded its wall grant")
        mounted = self.files[role].options
        trust = {key: mounted[key] for key in ("trustedKeys", "revokedKeys", "minimumEpochs") if key in mounted}
        maximum = min(self.grant.read_bytes, creator["maximumCandidateBytes"])
        from .creator_clinical_panel_observation import inspect_private_clinical_panel
        observed = inspect_private_clinical_panel(path, issued, open_options=trust,
            maximum_package_bytes=maximum, maximum_image_bytes=maximum, maximum_pixels=16_777_216,
            budget=self.budget, grants=self.phase_grants)
        if time.monotonic() >= deadline:
            fail("resource_exhausted", "Private clinical physical readback exceeded its wall grant")
        artifact = Artifact(step["artifact"], "application/x-asterion", issued["candidateSha256"],
                            issued["candidateBytes"], issued["namespace"], issued["revision"], path=str(path))
        observed["artifact"] = artifact.identity
        return artifact, observed

    def _created_package(self, role, step, results, deadline):
        """Read an actual admitted Creator result and its physical destination.
        The producer's result selects only its signed identity, never a path.
        A separately allocated target capability supplies the destination.
        """
        fields = {"id","file","kind","artifact","target","source"}
        required_profiles = step.get("observeRequiredManifestProfiles") is True
        if set(step) != fields | ({"observeRequiredManifestProfiles"} if required_profiles else set()):
            fail("invalid_experiment", "A physical package observation requires its exact target and preceding result")
        if not isinstance(step["target"],str):
            fail("permission_denied", "Created-file observation needs an independently granted target name")
        file = self.files[role]
        target = file.created_package_targets.get(step["target"])
        if target is None:
            fail("permission_denied", "No physical created-file grant for this exact destination")
        source = step["source"]
        if not isinstance(source,dict) or set(source)!={"observedStep","pointer"} or source["pointer"]!="" or source["observedStep"] not in results:
            fail("invalid_experiment", "Created-file capture must bind a complete preceding native Creator result")
        prior = results[source["observedStep"]]
        result, observation = prior["result"], prior["observation"]
        handle = result.get("targetFile",{})
        revision = result.get("revision")
        if (observation.get("operation")!="nativeCreator" or observation.get("nativeOperation") not in {"inspect","advance"}
                or result.get("protocol")!="asterion.native-creator/1" or result.get("phase")!="complete"
                or result.get("published") is not True or result.get("inspection")!="registered"
                or result.get("producerNamespace")!=file.namespace or result.get("producerRevision")!=file.revision
                or result.get("namespace")!=target.namespace or result.get("derivative")!=target.profile
                or not isinstance(revision,str) or len(revision)!=64 or any(c not in "0123456789abcdef" for c in revision)
                or not isinstance(handle,dict) or handle.get("hostView") is not True
                or handle.get("namespace")!=target.namespace or handle.get("revision")!=revision):
            fail("invalid_publication", "Actual Creator result is not the independently granted complete registered publication")
        path = target.validate(file.writable_root)
        if not any(path.is_relative_to(root) for root in self.artifact_roots):
            fail("permission_denied", "Created-file output escaped the evaluator's granted roots")
        descriptor = os.open(path, os.O_RDONLY | getattr(os,"O_NOFOLLOW",0))
        with os.fdopen(descriptor,"rb") as stream:
            before = os.fstat(stream.fileno())
            if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= min(target.maximum_bytes,self.grant.read_bytes):
                fail("resource_exhausted", "Actual created package extent exceeds the separately granted bound")
            fingerprint = sha256()
            with reserved(self.budget, 65536 * 2):
                count=0
                while block := stream.read(65536):
                    self.budget.charge(work=len(block))
                    count+=len(block)
                    if count>before.st_size or time.monotonic()>=deadline:
                        fail("resource_exhausted", "Actual created-file read exceeded its frozen extent or wall grant")
                    fingerprint.update(block)
            if count!=before.st_size:
                fail("changed_observation", "Actual created package changed extent")
            stream.seek(0)
            limits=ReaderLimits(read_bytes=self.grant.read_bytes,closure_bytes=self.grant.read_bytes)
            with IndependentPackageReader(stream,self.budget,limits=limits, trusted_keys=file.options["trustedKeys"],
                    revoked_keys=file.options.get("revokedKeys",()),minimum_epoch=file.options.get("minimumEpochs",{}),revision=revision) as reader:
                report=reader.report()
                closure=reader.closure(include_replay=True)
                required = reader.closure(include_manifest_profiles=True) if required_profiles else None
                tables=reader.verify_semantic_tables();reader.unchanged_source()
                if (report["namespace"]!=target.namespace or report["revision"]!=revision or report["profile"]!=target.profile
                        or report["authority"]!="authorized-for-observation" or report["ignoredTailBytes"]!=0 or not closure["complete"]):
                    fail("invalid_publication", "Independent physical reader did not observe the actual complete signed created file")
            after=os.fstat(stream.fileno())
            if (before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns,before.st_ctime_ns)!=(after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns,after.st_ctime_ns):
                fail("changed_observation", "Created package changed during independent observation")
        artifact=Artifact(step["artifact"],"application/x-asterion",fingerprint.hexdigest(),before.st_size,target.namespace,revision,path=str(path))
        observed={"namespace":target.namespace,"revision":revision,"profile":target.profile,"job":result["job"],
                  "sha256":artifact.sha256,"size":artifact.size,"report":report,"closure":closure,"semanticTables":tables,
                  "registeredTarget":deepcopy(handle)}
        if required_profiles:
            observed["requiredClosure"] = required
        return artifact,observed

    def _capture_inline_codec(self, result, export, role):
        # Actual nativeInvoke production artifacts can be returned as codec
        # bytes before publication. Observe those bytes directly rather
        # than treating a claimed output resource or a producer hash as
        # conventional reimport. The host owns the disposable destination.
        if set(export) != {"id", "pointer", "kind", "mediaTypes", "maximumBytes"}:
            fail("invalid_artifact", "Inline codec selection must freeze its exact output extent and media scope")
        if not isinstance(result, dict) or not isinstance(result.get("bytes"), dict):
            fail("invalid_artifact", "Actual native inline artifact omitted its codec octets")
        media = result.get("mime")
        allowed = export["mediaTypes"]
        maximum = export["maximumBytes"]
        if not isinstance(allowed, list) or not allowed or any(not isinstance(item, str) or not item for item in allowed) or media not in allowed:
            fail("invalid_artifact", "Actual inline codec media differs from the frozen independent reader")
        if type(maximum) is not int or maximum <= 0:
            fail("invalid_artifact", "Inline codec maximum extent must be frozen")
        octets = result["bytes"].get("nativeBytes")
        claimed = result.get("sha256")
        if not isinstance(octets, list) or not 0 < len(octets) <= maximum or not isinstance(claimed, str) or len(claimed) != 64:
            fail("invalid_artifact", "Actual bounded native inline bytes and digest are required")
        self.budget.charge(work=len(octets))
        if any(type(value) is not int or not 0 <= value <= 255 for value in octets):
            fail("invalid_artifact", "Native codec reply contains a non-octet")
        with reserved(self.budget, 2 * len(octets) + 65536):
            raw = bytes(octets)
            self.budget.charge(work=len(raw))
            if sha256(raw).hexdigest() != claimed:
                fail("changed_observation", "Actual native codec bytes disagree with the producer's content identity")
            return self._capture(raw, identity=export["id"], role=role, media_type=media)

    def closure_observation(self, role, *, include_replay=False, include_manifest_profiles=False):
        """Independently hash actual owned closure bytes before/after use."""
        file = self.files[role]
        limits = ReaderLimits(read_bytes=self.grant.read_bytes, closure_bytes=self.grant.read_bytes)
        with self.paths[role].open("rb") as source, IndependentPackageReader(source, self.budget, limits=limits,
            trusted_keys=file.options["trustedKeys"], revoked_keys=file.options.get("revokedKeys", ()),
            minimum_epoch=file.options.get("minimumEpochs", {}), revision=self.revisions[role]) as reader:
            report, closure = reader.report(), reader.closure(include_replay=include_replay,
                include_manifest_profiles=include_manifest_profiles)
            result = {"namespace": report["namespace"], "revision": report["revision"], "authority": report["authority"],
                "signedManifestChunk": report["signedManifestChunk"], "closureDigest": closure["closureDigest"],
                "materialized": closure["complete"], "chunks": closure["chunks"], "rawBytes": closure["rawBytes"]}
            if include_manifest_profiles:
                result["requiredManifestProfiles"] = closure["reachableManifestProfiles"]
            reader.unchanged_source()
            return result

    def _observe_closure_step(self, step, steps):
        # Recovery must rederive exactly the same signed witness as the first
        # run, including D20's parameter selection and D26's producing action.
        fields = {"id", "kind", "file", "variant", "omittedDigest"}
        if set(step) not in (fields, fields | {"executionFileRole"}, fields | {"ownedParameter"}):
            fail("invalid_experiment", "A closure variant may not replace its host allocation")
        action = None
        if (step["file"], step["variant"]) == ("visual-original", "missing-weight"):
            starts = [row for row in steps if row.get("id") == "start"]
            start = starts[0] if len(starts) == 1 else {}
            request = start.get("request", {})
            inputs = request.get("inputs", {})
            if (start.get("file") != "visual" or start.get("kind", "request") != "request"
                    or request.get("method") != "derivativeTask" or request.get("operation") != "start"
                    or request.get("action") != "produce" or not isinstance(request.get("object"), str)
                    or not isinstance(inputs, dict) or inputs.get("nativeInputs") != {}
                    or inputs.get("nativeConstruction") is not None or inputs.get("nativeEdit") is not None
                    or "visual" not in self.files or self.files["visual"].profile != "E01"
                    or self.files["visual"].namespace != self.files["visual-original"].namespace
                    or self.revisions["visual"] != self.revisions["visual-original"]):
                fail("invalid_closure_variant", "D26 requires the actual source-free producing action of this same E01 revision")
            action = request["object"]
        return self.closure_variant_observation(step["file"], step["variant"], step["omittedDigest"],
            execution_role=step.get("executionFileRole"), owned_parameter=step.get("ownedParameter"), visual_action=action)

    def closure_variant_observation(self, role, name, omitted, *, execution_role=None, owned_parameter=None,
                                    visual_action=None, domain_dispatch=None):
        """Read a separately allocated physical variant of the exact signed file.

        The independent owner prepares the deletion copy in the later test
        phase. This observer never writes, repairs, substitutes, or opens an
        invalid copy for native execution. It proves actual locator absence,
        not loss of an unrelated cache or a requested failure flag.
        """
        file = self.files[role]
        if (not isinstance(name, str) or name not in file.closure_variants
                or not isinstance(omitted, str) or len(omitted) != 64
                or any(c not in "0123456789abcdef" for c in omitted)):
            fail("invalid_experiment", "Closure omission must select its frozen host copy and exact chunk digest")
        limits = ReaderLimits(read_bytes=self.grant.read_bytes, closure_bytes=self.grant.read_bytes)
        authority = {"trusted_keys": file.options["trustedKeys"], "revoked_keys": file.options.get("revokedKeys", ()),
                     "minimum_epoch": file.options.get("minimumEpochs", {}), "revision": self.revisions[role]}
        target = bytes.fromhex(omitted)
        original_path = self.paths[role]
        variant_path = file.closure_variants[name].resolve(strict=True)
        if variant_path.samefile(original_path):
            fail("invalid_experiment", "Closure omission copy aliases the live file")
        if execution_role is not None and (execution_role not in self.files or execution_role == role
                or not variant_path.samefile(self.paths[execution_role])
                or self.revisions[execution_role] != self.revisions[role]
                or self.files[execution_role].namespace != file.namespace
                or self.files[execution_role].profile != file.profile):
            fail("stale_receipt", "Actual execution must use the exact independently observed omission copy")
        with original_path.open("rb") as source, variant_path.open("rb") as variant, \
                IndependentPackageReader(source, self.budget, limits=limits, **authority) as baseline, \
                IndependentPackageReader(variant, self.budget, limits=limits, **authority) as changed:
            before, after = baseline.report(), changed.report()
            for field in ("namespace", "revision", "profile", "signedManifestChunk", "authority"):
                if before[field] != after[field]:
                    fail("stale_receipt", "Closure omission changed the actual signed authority")
            if before["authority"] != "authorized-for-observation":
                fail("untrusted_experiment", "Closure omission requires actual owner authority")
            prior, current = baseline.selected.directory, changed.selected.directory
            self.budget.charge(work=len(prior) + len(current))
            if (target not in prior or target in current or len(prior) != len(current) + 1
                    or any(key != target and key not in current for key in prior)):
                fail("invalid_closure_variant", "Actual locator difference must be exactly the independently selected omission")
            with baseline.chunk(target) as payload:
                kind, size = payload.kind, len(payload.data)
            d26 = {("visual-original", "missing-weight"): "E01", ("style", "missing-style-body"): "K04"}.get((role, name))
            omission = None
            if d26 is not None:
                from .d26_visual_omission import observe
                if execution_role is not None or owned_parameter is not None or file.profile != d26:
                    fail("invalid_closure_variant", "D26 required deletions must use the exact learned producer and Style roles")
                omission = observe(baseline, d26, omitted, kind, size, action=visual_action)
            if domain_dispatch is not None:
                # Internal only: the host derives the role and actual body
                # from ordinary dispatch, never from a trial's variant step.
                from .d26_domain_omission import observe_signed
                if (omission is not None or owned_parameter is not None or execution_role is not None
                        or not name.startswith("d26-") or domain_dispatch["profile"]!=file.profile):
                    fail("invalid_closure_variant", "An unrelated producer cannot select a D26 omission")
                omission=observe_signed(baseline,domain_dispatch,omitted,kind,size)
            parameter_proof=None
            if owned_parameter is not None:
                from .d20_weight_observation import proof
                if role!="recognition" or file.profile!="E08":
                    fail("invalid_closure_variant","Owned-parameter omission is only admitted for the exact D20 E08 role")
                parameter_proof=proof(baseline,owned_parameter,omitted,kind,size)
            original = baseline.closure()
            try:
                remaining = changed.closure()
            except OwnedFault as error:
                if error.code != "missing_closure" or error.details.get("digest") != omitted:
                    raise
                remaining = None
                missing_required = True
            else:
                missing_required = False
                if remaining["closureDigest"] != original["closureDigest"]:
                    fail("invalid_closure_variant", "A non-required omission changed the actual required closure")
            if omission is not None and not missing_required:
                fail("invalid_closure_variant", "The actual D26 learned byte must be required by the signed closure")
            baseline.unchanged_source()
            changed.unchanged_source()
            return {"namespace": before["namespace"], "revision": before["revision"],
                    "signedManifestChunk": before["signedManifestChunk"], "omittedDigest": omitted,
                    "omittedKind": kind, "omittedRawBytes": size, "actualLocatorAbsent": True,
                    "requiredClosureRejected": missing_required,
                    "requiredClosureUnchanged": not missing_required,
                    "baselineClosureDigest": original["closureDigest"],
                    "variantClosureDigest": None if remaining is None else remaining["closureDigest"],
                    "executionFileRole": execution_role, "nativeExecutionObserved": False,
                    **({"d26Omission": omission} if omission is not None else {}),
                    **({"ownedParameter":parameter_proof} if parameter_proof is not None else {})}

    def _recovery_plan(self, experiment, steps, store, binding):
        recovery = experiment.get("recovery")
        if recovery is None:
            if experiment.get("publicationRecovery") is not None:
                return None
            if store is not None or binding is not None:
                fail("invalid_experiment", "Unallocated native trial recovery")
            return None
        fields = {"schema", "lookupBinding", "recoverBinding", "resumeBinding",
                  "eventsBinding", "maximumEventPages", "eventPageSize",
                  "maximumAttempts", "recoveryBudget"}
        if (not isinstance(recovery, dict) or set(recovery) not in (fields, fields | {"startStep", "completeStep"})
                or recovery["schema"] != "asterion.visual-task-recovery/1"
                or not isinstance(store, RetainedTrialStore)
                or not isinstance(binding, dict) or binding.get("recipeDigest") != digest(experiment)):
            fail("invalid_experiment", "Recoverable visual work requires its actual frozen host store and binding")
        if len(steps) < 2:
            fail("invalid_experiment", "Recoverable visual work must end with one signed submission and completion")
        if "startStep" in recovery:
            indices = [i for i, step in enumerate(steps) if step["id"] == recovery["startStep"]]
            if len(indices) != 1 or indices[0] + 1 >= len(steps) or steps[indices[0] + 1]["id"] != recovery["completeStep"]:
                fail("invalid_experiment", "Frozen recovery needs adjacent start and completion steps")
            position = indices[0]
        else:
            position = len(steps) - 2
        start, complete = steps[position:position + 2]
        for step in steps[position + 2:]:
            if step.get("kind", "request") != "request" or step.get("request", {}).get("method") not in INSPECTION:
                fail("invalid_experiment", "Only actual nonproducing inspection may follow recoverable completion")
        request = start.get("request")
        role = start.get("file", self.primary)
        if (not isinstance(request, dict) or request.get("method") != "derivativeTask"
                or request.get("operation") != "start" or start.get("kind", "request") != "request"
                or complete.get("kind") != "completeDerivativeTask" or complete.get("file", self.primary) != role
                or complete.get("task") != {"observedStep": start["id"], "pointer": "/task/id"}
                or start.get("artifacts") or start.get("artifactSets") or start.get("expectedError") is not None
                or complete.get("expectedError") is not None or role not in self.files):
            fail("invalid_experiment", "Recoverable visual trial must complete its exact final signed task")
        # No canonical mutation or unrelated creative action can be skipped
        # on recovery. The task itself captures transient selected originals
        # and clip policies; its independently observed preparation prefix
        # is retained before the native journal admits that task.
        for step in steps[:position]:
            if step.get("kind", "request") in {"closure", "closureVariant", "flowTrainingCoordinate"}:
                continue
            method = step.get("request", {}).get("method")
            if step.get("kind", "request") != "request" or method not in INSPECTION | {"nativeImport", "clipAttach", "clipDetach"}:
                fail("invalid_experiment", "Recovery prefix may only contain actual inspection or transient input/clip preparation")
        caps = self.files[role].operation_capabilities
        selections = {"start": request.get("hostBinding"), "lookupSubmission": recovery["lookupBinding"],
                      "recover": recovery["recoverBinding"], "resume": recovery["resumeBinding"], "events": recovery["eventsBinding"]}
        for operation, name in selections.items():
            cap = caps.get(name) if isinstance(name, str) else None
            if not isinstance(cap, ExperimentCapability) or cap.method != "derivativeTask" or cap.operation != operation:
                fail("permission_denied", "Missing exact recoverable task host capability", operation=operation)
            if operation in {"start", "lookupSubmission"} and cap.bindings.get("/submission") != binding:
                fail("stale_receipt", "Host recovery allocation differs from the frozen trial side")
        for key in ("maximumEventPages", "eventPageSize", "maximumAttempts"):
            if type(recovery[key]) is not int or recovery[key] <= 0:
                fail("invalid_budget", "Recoverable native work needs an explicit bounded history and attempt allocation")
        if recovery["eventPageSize"] > 128 or recovery["maximumAttempts"] < complete.get("maximumStages", 0):
            fail("invalid_budget", "Recovery history or attempt grant cannot cover the complete task")
        bound = recovery["recoveryBudget"]
        if not isinstance(bound, dict) or set(bound) != set(self.grant.native()) or any(type(v) is not int or v <= 0 for v in bound.values()):
            fail("invalid_budget", "Recovery requires its exact bounded native call resources")
        return {**recovery, "role": role, "start": start["id"], "complete": complete["id"], "prefixOrder": [step["id"] for step in steps[:position]]}

    def _task_history(self, role, task, recovery, deadline, owner):
        after, events = None, []
        owner.claim(events)
        for _ in range(recovery["maximumEventPages"]):
            if time.monotonic() >= deadline:
                fail("resource_exhausted", "Actual task history exceeded its frozen wall grant")
            request = {"method": "derivativeTask", "operation": "events", "task": task,
                       "limit": recovery["eventPageSize"], "hostBinding": recovery["eventsBinding"],
                       "budget": recovery["recoveryBudget"]}
            if after is not None:
                request["after"] = after
            result, _ = self._invoke(role, request, deadline, owner)
            rows = result.get("events")
            if result.get("task") != task or not isinstance(rows, list) or len(rows) > recovery["eventPageSize"]:
                fail("invalid_receipt", "Actual task history changed identity or page extent")
            for row in rows:
                sequence = row.get("sequence")
                if (type(sequence) is not int or (after is not None and sequence <= after)
                        or row.get("event", {}).get("task") != task or not isinstance(row.get("digest"), str)):
                    fail("invalid_receipt", "Actual durable event order or task scope differs")
                after = sequence
                events.append(row)
            if result.get("after") != after:
                fail("invalid_receipt", "Actual task history cursor differs from its last retained event")
            owner.claim(events)
            if len(rows) < recovery["eventPageSize"]:
                return events
        fail("resource_exhausted", "Actual task history exceeds its complete frozen page allocation")

    def _complete_derivative_task(self, role, step, observations, deadline, owner, *, recovery=None):
        """Drive only the previously observed signed action's durable task.

        High-resolution image production/studies can require a data-dependent
        number of stages. A frozen trial admits a finite number of real stage
        calls rather than guessing an exact number or substituting a preview.
        Paused, conflicted, unavailable and incomplete tasks never supply a
        completed artifact. Recovery and resume remain explicit trial steps.
        """
        allowed = {"id", "kind", "file", "task", "maximumStages", "runBinding",
                   "resultBinding", "runBudget", "resultBudget", "artifacts", "artifactSets"}
        if set(step) - allowed:
            fail("invalid_experiment", "A completed-action trial cannot alter its captured request or authority")
        reference = step.get("task")
        if (not isinstance(reference, dict) or set(reference) != {"observedStep", "pointer"}
                or reference["pointer"] != "/task/id"):
            fail("invalid_experiment", "A completion trial must reference an actual preceding task identity")
        prior = observations.get(reference["observedStep"])
        if (not isinstance(prior, dict) or prior["observation"].get("operation") != "derivativeTask"
                or prior["observation"].get("nativeOperation") not in {"start", "state", "resume", "recover", "lookupSubmission"}):
            fail("invalid_experiment", "Completion requires an actual authenticated derivative task state")
        task = resolve_observed(reference, observations, self.budget)
        state = prior["result"]["task"]
        if not isinstance(task, str) or not task or state.get("id") != task:
            fail("invalid_experiment", "An actual durable task identity is required")
        maximum = step.get("maximumStages")
        if type(maximum) is not int or maximum <= 0 or maximum >= self.grant.maximum_steps:
            fail("invalid_budget", "A completion trial needs a finite admitted stage bound")
        bindings = {"run": step.get("runBinding"), "result": step.get("resultBinding")}
        for operation, identity in bindings.items():
            cap = self.files[role].operation_capabilities.get(identity)
            if (not isinstance(cap, ExperimentCapability) or cap.method != "derivativeTask"
                    or cap.operation != operation):
                fail("permission_denied", "Completion must use the exact host-owned operation capability", operation=operation)
        for key in ("runBudget", "resultBudget"):
            bound = step.get(key)
            if not isinstance(bound, dict) or set(bound) != set(self.grant.native()) or any(
                    type(value) is not int or value <= 0 for value in bound.values()):
                fail("invalid_budget", "Completion requires explicit per-call resource ceilings", field=key)
        calls, historical = [], []
        owner.claim(calls)
        attempts = 0
        if recovery is not None:
            historical = self._task_history(role, task, recovery, deadline, owner)
            attempts = sum(row["event"].get("kind") == "claimed" for row in historical)
            if type(state.get("stage")) is not int or not 0 <= state["stage"] <= maximum:
                fail("invalid_receipt", "Recovered task exceeds the original frozen stage allocation")
            # Recover only a dead durable worker under the exact host grant.
            # A live worker is never displaced. Resume of a paused task is
            # admitted by a separate frozen native operation capability.
            for operation, statuses, field in (
                    ("recover", {"running", "pause_requested", "cancel_requested", "invalidate_requested"}, "recoverBinding"),
                    ("resume", {"paused"}, "resumeBinding")):
                if state.get("status") in statuses:
                    result, receipt = self._invoke(role, {"method": "derivativeTask", "operation": operation,
                        "task": task, "hostBinding": recovery[field], "budget": recovery["recoveryBudget"]}, deadline, owner)
                    calls.append({"result": result, "observation": receipt})
                    owner.claim(calls)
                    state = result.get("task")
                    if not isinstance(state, dict) or state.get("id") != task:
                        fail("invalid_receipt", "Recovery returned another durable task")
                    if state.get("status") in statuses:
                        fail("resumable_pause", "The actual task still has an unresolved or live execution", task=task)
        limit = maximum if recovery is None else recovery["maximumAttempts"]
        while state.get("status") != "completed" and attempts < limit:
            if state.get("status") != "queued":
                fail("unavailable_observation", "Actual task is not an admitted queued continuation", task=task)
            if recovery is not None and state["stage"] >= maximum:
                fail("trial_allocation_exhausted", "Actual task exceeded the original frozen stage bound")
            if time.monotonic() >= deadline:
                fail("resource_exhausted", "Actual derivative completion exceeded its frozen wall grant")
            request = {"method": "derivativeTask", "operation": "run", "task": task,
                       "hostBinding": bindings["run"], "budget": step["runBudget"]}
            prior_stage, prior_spec = state.get("stage"), state.get("spec")
            result, receipt = self._invoke(role, request, deadline, owner)
            attempts += 1
            calls.append({"result": result, "observation": receipt})
            owner.claim(calls)
            if result.get("stageExecuted") is not True or result.get("incomplete") is True:
                reason = result.get("reason", {})
                message = reason.get("error", "") if isinstance(reason, dict) else ""
                if (recovery is not None and (result.get("status") == "pending" or
                        (result.get("status") == "paused" and any(code in message for code in ("E_RESOURCE_EXHAUSTED", "E_CANCELLED", "E_PENDING"))))):
                    fail("resumable_pause", "Actual task has not completed its durable stage", task=task)
                fail("unavailable_observation", "Actual task did not complete its admitted stage", task=task)
            if result.get("canonicalPublication") is not False:
                fail("invalid_receipt", "Noncanonical visual task cannot publish canonical content")
            state = result.get("task")
            if (not isinstance(state, dict) or state.get("id") != task or result.get("status") != state.get("status")
                    or recovery is not None and (state.get("stage") != prior_stage + 1 or state.get("spec") != prior_spec)):
                fail("invalid_receipt", "Actual stage returned a different durable task state")
        if state.get("status") != "completed":
            fail("trial_allocation_exhausted", "Actual derivative did not finish inside its frozen attempt grant", task=task)
        result, receipt = self._invoke(role, {"method": "derivativeTask", "operation": "result", "task": task,
            "hostBinding": bindings["result"], "budget": step["resultBudget"]}, deadline, owner)
        checkpoint = result.get("taskCheckpoint")
        if (not isinstance(checkpoint, dict) or checkpoint.get("task") != task
                or checkpoint.get("recoveredActualBytes") is not True or checkpoint.get("newExecution") is not False):
            fail("invalid_receipt", "Actual completed task result lacks its authenticated retained checkpoint")
        witness = {"operation": "completeDerivativeTask", "task": task, "stageCalls": calls,
                   "resultObservation": receipt, "actualCompletedTask": True}
        if recovery is not None:
            if checkpoint.get("stage") != state.get("stage") or checkpoint.get("checkpoint") != state.get("checkpoint"):
                fail("stale_receipt", "Restored result differs from the exact completed task checkpoint")
            history = self._task_history(role, task, recovery, deadline, owner)
            completed = [row["event"] for row in history if "actual" in row["event"] and "stage" in row["event"]]
            if ([event["stage"] for event in completed] != list(range(1, state["stage"] + 1))
                    or any(event.get("spec") != state["spec"] for event in completed)
                    or sum(row["event"].get("kind") == "claimed" for row in history) > limit):
                fail("invalid_receipt", "Actual retained stage history does not cover the complete frozen task")
            witness["durableEvents"] = history
            witness["priorStageHistoryRetained"] = True
        return result, witness

    def _artifact_sources(self, artifacts, steps, deadline, retained=None):
        readers = {}
        for artifact in artifacts.values():
            if artifact.resource is None or retained is not None and artifact.identity in retained.artifacts:
                continue
            matching = [step.get("file", self.primary) for step in steps
                        for export in step.get("artifacts", ()) if export["id"] == artifact.identity]
            matching.extend(step.get("file", self.primary) for step in steps
                            for group in step.get("artifactSets", ()) if artifact_set_contains(group, artifact.identity))
            if len(matching) != 1:
                fail("invalid_artifact", "Observed producer-resource source is ambiguous")
            readers[artifact.identity] = ActualArtifacts(sessions={
                (artifact.namespace, artifact.revision): MeteredExperimentResources(self, matching[0], deadline)})
        live = TrialArtifactSources(ActualArtifacts(roots=self.artifact_roots), readers)
        return CombinedSources(retained, live)

    def _publication_plan(self, experiment, steps, store, binding):
        policy = experiment.get("publicationRecovery")
        if policy is None:
            return None
        if (experiment.get("recovery") is not None or not isinstance(policy, dict)
                or set(policy) != {"schema", "role"}
                or policy["schema"] != "asterion.theme-publication-recovery/1"
                or not isinstance(store, RetainedTrialStore) or not isinstance(binding, dict)
                or binding.get("recipeDigest") != digest(experiment)):
            fail("invalid_experiment", "Publication recovery requires its own frozen standalone trial")
        role = policy["role"]
        if role not in self.files or self.files[role].profile != "K03" or self.options[role].get("publication") is not None:
            fail("invalid_experiment", "Theme publication trial must use an independently allocated standalone writable fixture")
        if not {"nativeStagePatch", "nativeCommitPatch"} <= self.files[role].allowed_effects:
            fail("permission_denied", "Theme trial lacks its actual stage/publication grants")
        for index, step in enumerate(steps):
            method = step.get("request", {}).get("method")
            selected = step.get("file", self.primary)
            if step.get("kind", "request") not in {"request", "reopen", "closure"}:
                fail("invalid_experiment", "Theme publication recovery cannot replay an unrelated effectful trial")
            if method == "nativeCommitPatch":
                if (selected != role or index == 0 or index + 1 >= len(steps)
                        or steps[index - 1].get("request", {}).get("method") != "nativeStagePatch"
                        or steps[index - 1].get("file", self.primary) != role
                        or step["request"].get("patchId") != {"observedStep": steps[index - 1]["id"], "pointer": "/patchId"}
                        or steps[index + 1].get("kind") != "reopen"
                        or steps[index + 1].get("file", self.primary) != role):
                    fail("invalid_experiment", "Each actual Theme publication must follow its staged witness and precede a reopen")
            elif method in {"nativeInvoke", "derivativeInvoke"}:
                if selected not in {role, "theme-failure", "historical"} or step["request"].get("operation") not in {"theme.resolve", "theme.construct", "theme.study"}:
                    fail("invalid_experiment", "Theme publication recovery only admits the allocated Theme resolution/construction/study operations")
            elif method is not None and method not in INSPECTION | {"nativeStagePatch"}:
                fail("invalid_experiment", "Theme trial cannot resume another effectful native operation")
        return policy

    def _actual_publication_head(self, role):
        """Independent signed physical head, not the session's pinned revision."""
        file = self.files[role]
        limits = ReaderLimits(read_bytes=self.grant.read_bytes, closure_bytes=self.grant.read_bytes)
        with self.paths[role].open("rb") as source, IndependentPackageReader(source, self.budget, limits=limits,
                trusted_keys=file.options["trustedKeys"], revoked_keys=file.options.get("revokedKeys", ()),
                minimum_epoch=file.options.get("minimumEpochs", {})) as reader:
            report = reader.report()
            if report["namespace"] != file.namespace or report["profile"] != file.profile or report["authority"] != "authorized-for-observation":
                fail("stale_receipt", "Actual Theme fixture head has another owner/profile")
            report["parents"] = [value.hex() for value in reader.selected.info["parents"]]
            reader.unchanged_source()
            return report

    def _staged_publication(self, staged, role):
        if not isinstance(staged, dict) or staged.get("status") != "staged" or staged.get("published") is not False:
            fail("invalid_publication", "Theme trial has no actual retained unpublished staged candidate")
        admission = staged.get("snapshot", {}).get("stagedBehaviorAdmission", {})
        parent, candidate = admission.get("baseline"), admission.get("candidate")
        if (admission.get("protocol") != "asterion.staged-coherence/1" or admission.get("localCoherence") is not True
                or parent != self.revisions[role] or staged.get("patch", {}).get("expected_revision") != parent
                or not isinstance(candidate, str) or len(candidate) != 64 or any(c not in "0123456789abcdef" for c in candidate)
                or candidate == parent or not isinstance(staged.get("patchId"), str)):
            fail("invalid_publication", "Actual staged Theme admission has no exact candidate/parent binding")
        return parent, candidate

    def _resume_publication(self, role, request, staged, stage_step, deadline, owner):
        parent, candidate = self._staged_publication(staged, role)
        if request.get("patchId") != staged["patchId"]:
            fail("invalid_publication", "Publication request differs from the exact retained stage")
        head = self._actual_publication_head(role)
        if head["revision"] == candidate:
            # A completed standalone commit may have lost its C-ABI response.
            # The exact staged signed revision and its logical parent are
            # independently observed, never a manufactured native receipt.
            if head["parents"] != [parent]:
                fail("stale_receipt", "Recovered Theme candidate does not descend from its exact staged parent")
            self.revisions[role] = candidate
            self.options[role]["revision"] = candidate
            self._reopen_required.add(role)
            result = {"status": "committed", "namespace": head["namespace"], "revision": candidate,
                      "published": True, "patchId": staged["patchId"], "recoveredPublication": True,
                      "independentHead": head}
            observation = {"operation": "independent_publication_recovery", "previousRevision": parent,
                "publishedRevision": candidate, "requestDigest": digest(request),
                "resultDigest": digest(result), "nativeReceiptRecovered": False, "newExecution": False}
            owner.claim([result, observation])
            return result, observation
        if head["revision"] != parent:
            fail("stale_receipt", "Actual Theme head matches neither the retained stage parent nor its exact candidate")
        # A previous stage is session-local. Re-stage only the original
        # exact proposal, checking the same signed candidate before writing.
        repeated, witness = self._invoke(role, stage_step, deadline, owner)
        if self._staged_publication(repeated, role) != (parent, candidate) or repeated.get("patchId") != staged["patchId"]:
            fail("stale_receipt", "Repeated private staging changed the exact admitted Theme candidate")
        result, observation = self._invoke(role, request, deadline, owner)
        if result.get("revision") != candidate or result.get("published") is not True:
            fail("invalid_publication", "Actual committed Theme revision differs from its pre-admitted candidate")
        observation["restagingWitness"] = witness
        return result, observation

    def _file_pins(self):
        return {role: {"namespace": file.namespace, "revision": self.revisions[role], "profile": file.profile}
                for role, file in self.files.items()}

    def run(self, experiment, *, retained_store=None, submission_binding=None, d18_impact_step=None, probe_trainability=False):
        if self._closed or experiment.get("schema") != "asterion.native-experiment/1":
            fail("invalid_experiment", "A live native session and frozen native experiment are required")
        steps = experiment.get("steps")
        if not isinstance(steps, list) or not 0 < len(steps) <= self.grant.maximum_steps:
            fail("invalid_experiment", "Native experiment step extent")
        if any(not isinstance(step, dict) for step in steps):
            fail("invalid_experiment", "Each native operation is a named frozen record")
        ids = [step.get("id") for step in steps]
        if any(not isinstance(identity, str) or not identity for identity in ids) or len(set(ids)) != len(ids):
            fail("invalid_experiment", "Each actual experiment operation needs a unique stable identity")
        if d18_impact_step is not None and not any(step.get("id") == d18_impact_step
                                                     and step.get("kind") == "g06Task" for step in steps):
            fail("invalid_experiment", "D18 actual dependency observation requires its exact ordinary mechanical task")
        # Expansion is bounded before any actual operation is attempted.
        # Each completion step consumes at most maximumStages runs plus one
        # retained result request, not merely one nominal outer recipe step.
        recovery = self._recovery_plan(experiment, steps, retained_store, submission_binding)
        publication = self._publication_plan(experiment, steps, retained_store, submission_binding)
        call_bound = 0 if recovery is None else 3 + 2 * recovery["maximumEventPages"]
        if publication is not None:
            call_bound += sum(s.get("request", {}).get("method") == "nativeCommitPatch" for s in steps)
        for step in steps:
            if step.get("kind") == "completeDerivativeTask":
                maximum = step.get("maximumStages")
                if type(maximum) is not int or maximum <= 0:
                    fail("invalid_budget", "A complete derivative trial needs an explicit positive stage bound")
                call_bound += (maximum if recovery is None else recovery["maximumAttempts"]) + 1
            else:
                call_bound += 1
            if call_bound > self.grant.maximum_steps:
                fail("resource_exhausted", "Expanded native experiment exceeds the complete frozen operation grant")
        fixed = frozenset(experiment.get("immutableReceivers", ()))
        if not fixed <= self.files.keys():
            fail("invalid_experiment", "Immutable receiver scope is not a host-selected file")
        deadline = time.monotonic() + self.grant.wall_seconds
        owner = MemoryOwner(self.budget)
        results, receipts, artifacts = {}, [], {}
        owner.claim(results)
        try:
            scope = experiment.get("executionScope")
            execution_scope = None
            if scope is not None:
                from .d21_portable_trials import OFFLINE_SCOPE as D21_SCOPE, admit_d21_host, d21_closure_matches, native_admit_complete
                from .wp04_planar_dependency_scope import D24_SCOPE, admit_planar_host
                from .wp04_d23_seed_observation import D23_SCOPE,admit_precreator_host
                from .wp04_d15_candidate import D15_CLEAN_SCOPE,admit_d15_acquisition
                from .wp04_k01_measured_reuse import EXECUTION_SCOPE as K01_REUSE_SCOPE,admit_measured_k01_reuse
                from .wp04_g02_retained_character import EXECUTION_SCOPE as G02_RETAINED_SCOPE,admit_retained_character_reuse
                if scope == D21_SCOPE:
                    execution_scope = admit_d21_host(self, experiment, fixed)
                    if call_bound+len(fixed)>self.grant.maximum_steps:
                        fail("resource_exhausted","D21 native closure admission exceeds the complete frozen operation grant")
                    native_admit_complete(self,execution_scope,deadline,owner)
                elif scope==D24_SCOPE and self.primary=="animation" and self.files[self.primary].profile=="E04":
                    execution_scope={"schema":scope,"hostGrants":admit_planar_host(
                        self.files,self.options,self.paths,self.revisions,fixed,self.budget,retained=owner)}
                elif scope==D23_SCOPE and self.primary=="motion" and self.files[self.primary].profile=="K06":
                    execution_scope={"schema":scope,**admit_precreator_host(self.files,self.options,self.paths,fixed,self.budget,
                                                                       maximum_seed_bytes=self.grant.read_bytes)}
                elif scope==D15_CLEAN_SCOPE:
                    execution_scope=admit_d15_acquisition(self,fixed,experiment)
                elif scope==K01_REUSE_SCOPE:
                    execution_scope=admit_measured_k01_reuse(self,fixed)
                elif scope==G02_RETAINED_SCOPE:
                    execution_scope=admit_retained_character_reuse(self,fixed)
                else:
                    fail("invalid_experiment", "Unknown or unrelated scoped native experiment")
                owner.claim(execution_scope)
            def observe_closures():
                observed = {}
                for role in sorted(fixed):
                    if time.monotonic() >= deadline:
                        fail("resource_exhausted", "Independent closure observations exceeded the frozen experiment wall grant")
                    result = self.closure_observation(role, include_replay=scope == D21_SCOPE,
                                                      include_manifest_profiles=execution_scope is not None and scope != D21_SCOPE)
                    if scope == D21_SCOPE:
                        d21_closure_matches(result, execution_scope, role)
                    if scope==D24_SCOPE and any(row["profile"]=="E03" for row in result["requiredManifestProfiles"]):
                        fail("incomplete_worked_fixture", "D24 signed required dependency closure contains a 3D specialist",role=role)
                    if scope in ("asterion.wp04.measured-k01-self-owned-consumers/1","asterion.wp04.g02-retained-k01-clean-signed-consumers/1") and role!="original" and any(
                            row["profile"]=="E09" for row in result["requiredManifestProfiles"]):
                        fail("incomplete_worked_fixture","Measured portable K01 and recipients must not retain an E09 dependency",role=role)
                    if scope=="asterion.wp04.d15-clean-portable-motion/1" and role in {"motion","receiver"} and any(
                            row["profile"]=="E09" for row in result["requiredManifestProfiles"]):
                        fail("incomplete_worked_fixture","D15 working K06 and novel receiver must independently reopen without E09",role=role)
                    if scope=="asterion.d23-precreator-motion-seed/1" and any(
                            row["profile"] not in (None,"neutral","K06") for row in result["requiredManifestProfiles"]):
                        fail("incomplete_worked_fixture","D23 real seed closure has an unexpected specialist dependency",role=role)
                    observed[role] = result
                    owner.claim(observed)
                return observed
            before = (observe_closures() if execution_scope is not None
                      else {role: self.closure_observation(role) for role in sorted(fixed)})
            owner.claim(before)
            retained_prefix = None
            initial_pins = self._file_pins()
            checkpoint = None
            skip = set()
            if publication is not None:
                checkpoint, prefix = retained_store.publication_checkpoint(submission_binding, experiment, len(steps), self.budget, owner)
                role = publication["role"]
                head = self._actual_publication_head(role)
                if prefix is not None:
                    order = ids[:checkpoint["index"]]
                    state = prefix.native_state
                    if (state.get("initialFiles") != initial_pins or state.get("receiversBefore") != before
                            or state.get("stepOrder") != order or set(state.get("steps", {})) != set(order)
                            or prefix.profile != self.files[self.primary].profile
                            or set(state.get("files", {})) != set(initial_pins)):
                        fail("stale_receipt", "Recovered Theme observations differ from the frozen initial source allocation")
                    pins = state["files"]
                    for selected, pin in pins.items():
                        original = initial_pins[selected]
                        if (not isinstance(pin, dict) or pin.get("namespace") != original["namespace"]
                                or pin.get("profile") != original["profile"] or selected != role and pin != original):
                            fail("stale_receipt", "Recovered Theme observation changed a nonpublication file")
                    expected = pins[role]["revision"]
                    if head["revision"] != expected:
                        next_index = checkpoint["index"]
                        if (next_index >= len(steps) or steps[next_index].get("request", {}).get("method") != "nativeCommitPatch"
                                or next_index == 0):
                            fail("stale_receipt", "Theme head changed beyond its retained observation frontier")
                        staged = state["steps"][steps[next_index - 1]["id"]]["result"]
                        admission = staged.get("snapshot", {}).get("stagedBehaviorAdmission", {})
                        if admission.get("baseline") != expected or admission.get("candidate") != head["revision"]:
                            fail("stale_receipt", "Unrecorded Theme head is not the next exact staged candidate")
                    if expected != self.revisions[role]:
                        self._close_file(role)
                        self.revisions[role] = expected
                        self.options[role]["revision"] = expected
                        self._open(role)
                    results.update(state["steps"])
                    receipts.extend(prefix.receipts)
                    artifacts.update(prefix.outputs)
                    retained_prefix = prefix.sources
                    skip.update(order)
                    owner.claim([results, receipts, artifacts])
                elif head["revision"] != initial_pins[role]["revision"]:
                    fail("stale_receipt", "Theme fixture already changed before any retained trial observation")
            if recovery is not None:
                lookup, observation = self._invoke(recovery["role"], {"method": "derivativeTask",
                    "operation": "lookupSubmission", "hostBinding": recovery["lookupBinding"],
                    "budget": recovery["recoveryBudget"]}, deadline, owner)
                if lookup.get("submission") != submission_binding or type(lookup.get("found")) is not bool:
                    fail("invalid_receipt", "Actual native submission lookup changed its frozen scope")
                if lookup["found"]:
                    prefix = retained_store.restore_prefix(lookup.get("prefixDigest"), experiment, self.budget, owner)
                    if (prefix.native_state.get("stepOrder") != recovery["prefixOrder"]
                            or set(prefix.native_state.get("steps", {})) != set(recovery["prefixOrder"])
                            or prefix.native_state.get("receiversBefore") != before
                            or prefix.native_state.get("files") != self._file_pins()
                            or prefix.profile != self.files[self.primary].profile):
                        fail("stale_receipt", "Recovered prefix differs from the actual frozen source allocation")
                    # Optional byte absence is not encoded by the required
                    # closure digest. Reobserve an actual omitted package before
                    # resuming its signed task; never substitute a restored cache.
                    for preparation in steps:
                        if preparation["id"] not in recovery["prefixOrder"] or preparation.get("kind") != "closureVariant":
                            continue
                        actual = self._observe_closure_step(preparation, steps)
                        if actual != prefix.native_state["steps"][preparation["id"]]["result"]:
                            fail("stale_receipt", "Actual closure omission changed since the durable submission")
                    results.update(prefix.native_state["steps"])
                    receipts.extend(prefix.receipts)
                    artifacts.update(prefix.outputs)
                    retained_prefix = prefix.sources
                    results[recovery["start"]] = {"result": lookup, "observation": observation}
                    receipts.append({"step": recovery["start"], **observation})
                    skip.update(recovery["prefixOrder"] + [recovery["start"]])
                    owner.claim(results)
                    owner.claim(receipts)
                    owner.claim(artifacts)
            for index, step in enumerate(steps):
                if step["id"] in skip:
                    continue
                self.budget.charge(work=1)
                if time.monotonic() >= deadline:
                    fail("resource_exhausted", "Full native experiment exceeded its frozen wall grant")
                role = step.get("file", self.primary)
                if role not in self.files:
                    fail("invalid_experiment", "Native step selected an unregistered file")
                kind = step.get("kind", "request")
                expected_error = step.get("expectedError")
                result, observation = None, None
                rejected_dispatch={} if expected_error is not None and kind=="request" else None
                try:
                    if kind == "request":
                        if scope=="asterion.wp04.d15-clean-portable-motion/1" and role in {"motion","receiver"} and "creator" in self.sessions:
                            fail("invalid_experiment","D15 ordinary receiving call cannot run while the Creator session is available")
                        with MemoryOwner(self.budget) as transient:
                            request = resolve_observed(step["request"], results, self.budget)
                            transient.claim(request)
                            if recovery is not None and step["id"] == recovery["start"]:
                                prefix = RetainedTrial(self.files[self.primary].profile,
                                    {"experiment": digest(experiment), "files": self._file_pins(),
                                     "steps": results, "stepOrder": recovery["prefixOrder"], "receiversBefore": before},
                                    artifacts, receipts, self._artifact_sources(artifacts, steps, deadline))
                                prefix_digest = retained_store.capture_prefix(prefix, experiment, self.budget)
                                result, observation = self._invoke(role, request, deadline, owner, submission_prefix=prefix_digest, rejected_dispatch=rejected_dispatch)
                                if (result.get("submission") != submission_binding or result.get("found") is not True
                                        or result.get("prefixDigest") != prefix_digest):
                                    fail("invalid_receipt", "Actual native submission did not bind the exact retained prefix")
                            elif publication is not None and request.get("method") == "nativeCommitPatch":
                                previous_step = steps[index - 1]
                                stage_request = resolve_observed(previous_step["request"], results, self.budget)
                                transient.claim([request, stage_request])
                                result, observation = self._resume_publication(role, request, results[previous_step["id"]]["result"],
                                    stage_request, deadline, owner)
                            elif "dispatch" in step:
                                from .wp09_shared_trials import dispatch_d28_replay
                                result, observation = dispatch_d28_replay(self, role, step, request, results, deadline, owner)
                            else:
                                result, observation = self._invoke(role, request, deadline, owner, rejected_dispatch=rejected_dispatch)
                            request = None
                    elif kind == "completeDerivativeTask":
                        result, observation = self._complete_derivative_task(role, step, results, deadline, owner, recovery=recovery)
                    elif kind=="d15RetireCreator":
                        replay=results.get("reconstruct-motion",{})
                        actual=replay.get("result",{})
                        if (scope!="asterion.wp04.d15-clean-portable-motion/1" or role!="creator" or role not in self.sessions
                                or set(step)!={"id","kind","file","namespace","revision"} or expected_error is not None
                                or replay.get("observation",{}).get("operation")!="nativeInvoke"
                                or any(actual.get(k)!=step[k] for k in ("namespace","revision"))
                                or (step["namespace"],step["revision"])!=(self.files[role].namespace,self.revisions[role])):
                            fail("invalid_experiment", "D15 Creator must actually close after the exact pinned replay")
                        self._close_file(role)
                        result={"namespace":step["namespace"],"revision":step["revision"]}
                        observation={"operation":"closed_creator_before_ordinary_reuse"}
                    elif kind in {"d24Task","d24AcceptedPlate"}:
                        from .wp04_d24_task_runner import bind_edited_plate,run_durable
                        allowed={"id","kind","file","request"}|({"controller","artifacts"} if kind=="d24Task" else set())
                        if scope!="asterion.d24-native-flat-experiment/1" or set(step)-allowed or expected_error is not None:
                            fail("invalid_experiment", "D24 durable calls require their exact admitted closed host scope")
                        with MemoryOwner(self.budget) as transient:
                            request=resolve_observed(step["request"],results,self.budget)
                            transient.claim(request)
                            if kind=="d24Task":
                                result,observation=run_durable(self,role,request,step["controller"],deadline,owner)
                            else:
                                result,observation=bind_edited_plate(self,role,request,deadline,owner)
                    elif kind == "g06Task":
                        from .wp04_g06_native_task import run_g06
                        if (set(step)!={"id","kind","file","recipe","artifacts"} or role!=self.primary
                                or fixed!={role} or expected_error is not None or scope is not None
                                or not isinstance(step["artifacts"],list)):
                            fail("invalid_experiment", "G06 mechanics must remain in its exact signed native spatial task")
                        result,observation=run_g06(self,role,step["recipe"],deadline,owner,
                                                   d18_dependencies=step["id"] == d18_impact_step)
                    elif kind == "g13LearnedClosure":
                        from .wp04_g13_learned_closure import observe_owned_learned
                        if (set(step)!={"id","kind","file","operation","bindings","source","maximumInputBytes"}
                                or role!=self.primary or self.files[role].profile not in ("E03","E04")
                                or expected_error is not None or not fixed==self.files.keys()):
                            fail("invalid_experiment", "G13 learned production audit must retain all authorized immutable files")
                        result=observe_owned_learned(self,role,step["operation"],step["bindings"],step["source"],step["maximumInputBytes"])
                        observation={"operation":"independent_owned_learned_read","implementation":"asterion.independent-python-reader/1"}
                    elif kind == "reopen":
                        if set(step) - {"id", "kind", "file"}:
                            fail("invalid_experiment", "Reopen cannot replace a captured source or its policy")
                        self._close_file(role)
                        result = self._open(role)
                        observation = {"operation": "reopen", "actualSessionReplaced": True, "cacheScope": "native session-owned disposable caches"}
                        if publication is not None and role in (publication["role"], "theme-failure"):
                            # A pinned session can still reopen the old revision
                            # after an unintended head change. Read the actual
                            # physical head independently, including on refusal.
                            head = self._actual_publication_head(role)
                            if head["revision"] != self.revisions[role]:
                                fail("invalid_publication", "Reopened Theme does not match the physical current head")
                            observation["physicalHead"] = {key:head[key] for key in
                                ("namespace","revision","parents","authority","signedManifestChunk")}
                    elif kind == "closure":
                        result = self.closure_observation(role, include_replay=step.get("includeReplay", False))
                        observation = {"operation": "independent_closure_read", "implementation": "asterion.independent-python-reader/1"}
                    elif kind == "flowTrainingCoordinate":
                        # D26 observes the actual shared training objective
                        # arithmetic, not a second implementation or training.
                        from .flow_objective import flow_training_coordinates
                        if set(step) != {"id", "kind", "file", "target", "noise", "time"} or self.files[role].profile not in {"E01", "E02"}:
                            fail("invalid_experiment", "Flow coordinate observation requires the allocated visual closure and scalar operands")
                        operands = [step["target"], step["noise"], step["time"]]
                        if any(type(value) not in (int, float) or not math.isfinite(value) for value in operands) or not 0 <= operands[2] <= 1:
                            fail("invalid_experiment", "Flow objective scalar operands must be finite and time bounded")
                        self.budget.charge(work=16)
                        state, velocity = flow_training_coordinates(*operands)
                        if not math.isfinite(state) or not math.isfinite(velocity):
                            fail("invalid_observation", "Actual objective arithmetic is nonfinite")
                        result = {"values": [state, velocity], "operands": operands, "trainingExecuted": False}
                        observation = {"operation": "actual_shared_flow_training_coordinate", "trainingExecuted": False}
                    elif kind=="d21MalformedPortable":
                        if set(step)!={"id","kind","file","variant","omittedDigest"} or identity!="missing-"+role or role not in fixed:
                            fail("invalid_experiment","D21 malformed native admission must match the immutable frozen source")
                        from .d21_portable_trials import native_reject_malformed
                        result=native_reject_malformed(self,role,step["variant"],step["omittedDigest"],deadline)
                        observation={"operation":"actual_native_d21_prepreview_admission_rejection"}
                    elif kind == "closureVariant":
                        result = self._observe_closure_step(step, steps)
                        observation = {"operation": "independent_physical_closure_omission", "executionEffectsObserved": False}
                    elif kind in {"d29AdmitPrivateEdit","d29CommitPrivateEdit","d29SignedPrivateEdit"}:
                        from .wp04_d29_equipment_edit import (ROLE,STEPS,admit_edit_host,admit_resolved_patch,
                                                             edit_selectors,patch_selector,read_signed_edit)
                        if role!=ROLE or self.primary!="character":
                            fail("invalid_experiment", "D29 edit steps cannot select an unrelated owner or writer")
                        if kind=="d29AdmitPrivateEdit":
                            if set(step)!={"id","kind","file"}:
                                fail("invalid_experiment", "D29 private fork admission cannot override a native source")
                            admit_edit_host(self.files,self.paths,self.revisions,fixed)
                            result=self.closure_observation(role)
                            original=before["character"]
                            if any(result[key]!=original[key] for key in ("namespace","revision","authority",
                                   "materialized","signedManifestChunk","closureDigest")):
                                fail("invalid_experiment", "D29 private edit fork differs from the original owner-signed closure")
                            observation={"operation":"actual_independently_admitted_private_equipment_fork"}
                        elif kind=="d29CommitPrivateEdit":
                            if (set(step)!={"id","kind","file","request","patchGuard"} or STEPS+"admit" not in results
                                    or results[STEPS+"admit"]["result"].get("revision")!=self.revisions[role]
                                    or step["request"]!={"method":"conversationCommit",
                                          "resolution":{"observedStep":STEPS+"resolve","pointer":"/resolution"},
                                          "patch":{"observedStep":STEPS+"resolve","pointer":"/patch"}}):
                                fail("invalid_experiment", "D29 commit must follow its own actual admitted resolver and unchanged fork")
                            with MemoryOwner(self.budget) as transient:
                                request=resolve_observed(step["request"],results,self.budget)
                                transient.claim(request)
                                admit_resolved_patch(request,step["patchGuard"],self.files[role].namespace,self.revisions[role],self.budget)
                                result,observation=self._invoke(role,request,deadline,owner)
                        else:
                            if (set(step)!={"id","kind","file","objects","changes"} or step["objects"]!=edit_selectors()
                                    or step["changes"]!=patch_selector() or self.revisions[role]==self.revisions["character"]):
                                fail("invalid_experiment", "D29 edit signature read must follow actual native publication and reselection")
                            with MemoryOwner(self.budget) as transient:
                                objects=resolve_observed(step["objects"],results,self.budget)
                                changes=resolve_observed(step["changes"],results,self.budget)
                                transient.claim({"objects":objects,"changes":changes})
                                result=read_signed_edit(self.paths,self.files,self.revisions,objects,changes,
                                                        self.budget,self.grant.read_bytes,deadline)
                                owner.claim(result)
                            observation={"operation":"independent_signed_equipment_edit",
                                         "implementation":"asterion.independent-python-reader/1"}
                    elif kind in {"d08AdmitFile","d08GuardResolvedPatch","d08SignedHistory"}:
                        from .wp04_d08_qualification import admit_d08_host,guard_d08_resolved,read_d08_publication
                        if role!="character" or self.primary!=role:
                            fail("invalid_experiment", "D08 cannot substitute another mutation authority or private writer")
                        if kind=="d08AdmitFile":
                            if set(step)!={"id","kind","file"}:
                                fail("invalid_experiment", "D08 admission cannot override a source package")
                            admit_d08_host(self.files,self.paths,fixed)
                            result=self.closure_observation(role)
                            original=before["original"]
                            if any(result[key]!=original[key] for key in ("namespace","revision","authority","materialized",
                                                                          "signedManifestChunk","closureDigest")):
                                fail("invalid_experiment", "D08 mutation copy differs from the independently pinned original")
                            observation={"operation":"admit_signed_private_character_publication"}
                        elif kind=="d08GuardResolvedPatch":
                            if (set(step)!={"id","kind","file","guard"} or "d08-private-authority" not in results
                                    or results["d08-private-authority"]["result"].get("revision")!=self.revisions[role]):
                                fail("invalid_experiment", "D08 actual resolver requires the initially admitted unchanged private fork")
                            result=guard_d08_resolved(results,step["guard"],self.files[role].namespace,self.revisions[role],self.budget)
                            observation={"operation":"independent_guard_actual_resolved_edit"}
                        else:
                            if (set(step)!={"id","kind","file","sources"} or "d08-authorized-resolver" not in results
                                    or "reopened" not in results or "published-closure" not in results or "prior-closure" not in results
                                    or self.revisions[role]==self.revisions["original"]):
                                fail("invalid_experiment", "D08 signed historical product read cannot precede actual controlled publication")
                            result=read_d08_publication(self.paths[role],self.files[role],
                                (results["prior-closure"]["result"]["revision"],self.revisions[role]),step["sources"],
                                self.budget,self.grant.read_bytes,deadline)
                            owner.claim(result)
                            observation={"operation":"independent_signed_character_history","implementation":"asterion.independent-python-reader/1"}
                    elif kind == "observePrivateClinicalPair":
                        from .creator_clinical_panel_observation import observe_private_pair
                        result = observe_private_pair(self, step, steps, results, fixed,
                                                      artifacts=artifacts, deadline=deadline)
                        if "atlasArtifact" in step:
                            owner.claim(artifacts)
                        if time.monotonic() >= deadline:
                            fail("resource_exhausted", "Independent paired clinical observation exceeded its wall grant")
                        owner.claim(result)
                        observation = {"operation": "independent_private_clinical_pair", "file": role,
                                       "implementation": "asterion.independent-python-reader/1"}
                    elif kind == "d29SignedEquipment":
                        if set(step)!={"id","kind","file","objects"} or role!="character" or self.primary!=role or role not in fixed:
                            fail("invalid_experiment", "D29 signed equipment read cannot replace the immutable actual K01 authority")
                        from .wp04_d29_equipment_qualification import read_equipment_originals
                        from .wp04_equipment_view_observation import _equipment_original_selectors
                        if step["objects"]!=_equipment_original_selectors():
                            fail("invalid_experiment", "D29 independent read must follow the actual two selected equipment cards")
                        with MemoryOwner(self.budget) as transient:
                            objects=resolve_observed(step["objects"],results,self.budget)
                            transient.claim(objects)
                            result=read_equipment_originals(self.paths[role],self.files[role],self.revisions[role],
                                objects,self.budget,self.grant.read_bytes,deadline)
                            owner.claim(result)
                        observation={"operation":"independent_signed_equipment_objects",
                                     "implementation":"asterion.independent-python-reader/1"}
                    elif kind=="d20DispatchAdmit":
                        from .d20_dispatch_cache import PREPARE, canonical, admit
                        if set(step)!={"id","kind","file","scope"} or identity!=PREPARE or role not in fixed:
                            fail("invalid_experiment","D20 dispatch admission cannot borrow another host role")
                        scope=canonical(step["scope"])
                        if role!=scope["role"] or scope["producer"]!={"namespace":self.files[role].namespace,"revision":self.revisions[role]}:
                            fail("invalid_experiment","D20 dispatch requires the exact immutable producer authority")
                        admit(scope,self.files[role].operation_capabilities)
                        result={"admitted":True}
                        observation={"operation":"independent_d20_dispatch_admission"}
                    elif kind=="d20EmbeddingFiles":
                        from .d20_graph_replay import BITMAP_EMPTY, EMBEDDING_STEPS, physical_embedding_inventory
                        if (set(step)!={"id","kind","file"} or role!="recognition" or identity not in
                                {BITMAP_EMPTY,EMBEDDING_STEPS[0],EMBEDDING_STEPS[2],EMBEDDING_STEPS[3]} or "d20-admit" not in results):
                            fail("invalid_experiment","D20 embedding inventory needs the actual admitted E08 trial")
                        result=physical_embedding_inventory(self,self.budget,deadline)
                        observation={"operation":"independent_d20_embedding_files"}
                    elif kind=="d20GraphAdmit":
                        if set(step)!={"id","kind","file","scope"} or identity!="d20-admit" or role!="recognition":
                            fail("invalid_experiment","D20 graph admission cannot substitute a host role")
                        from .d20_graph_replay import admit
                        result=admit(self,step["scope"],fixed)
                        observation={"operation":"independent_d20_graph_admission"}
                    elif kind == "d19SignedReplacement":
                        fields={"id","kind","file","operation"}
                        historical=step.get("historicalRole")
                        if (set(step) not in (fields,fields|{"historicalRole"}) or role!="animation" or self.primary!=role
                                or ("historicalRole" in step and (historical!="historical-reopen" or historical not in fixed))):
                            fail("invalid_experiment", "D19 signed read cannot substitute another host file or authority")
                        from .wp04_d19_signed_replacement import observe_signed_replacement
                        result=observe_signed_replacement(self.paths,self.revisions,self.files,step["operation"],
                            self.budget,self.grant.read_bytes,deadline,historical_role=historical)
                        observation={"operation":"independent_signed_export_replacement",
                                     "implementation":"asterion.independent-python-reader/1"}
                    elif kind == "threeReaders":
                        if self.reader_configuration is None:
                            fail("unavailable_independent_reader", "The host did not grant the three actual reader implementations")
                        configuration = dict(self.reader_configuration)
                        grants = configuration.get("grants")
                        if not isinstance(grants, dict) or set(grants) != {"native", "python", "javascript"} or any(not isinstance(value, ReaderGrant) for value in grants.values()):
                            fail("invalid_budget", "Each actual independent reader needs its frozen host resource grant")
                        if set(configuration) - {"javascript_binary", "worker_path", "worker_digest", "reader_digest", "grants", "limits"}:
                            fail("invalid_experiment", "Independent reader host configuration contains another authority/input")
                        self.budget.charge(work=sum(value.work for value in grants.values()))
                        path=self.paths[role]
                        portable=None
                        if "portableMaterialization" in step:
                            from .d21_portable_trials import materialized_reader_target
                            path,portable=materialized_reader_target(self,role,step,results)
                        with reserved(self.budget, sum(value.memory_bytes for value in grants.values())):
                            file = self.files[role]
                            result = observe_three_readers(path, native_library=self.library, **configuration,
                                phase_grants=self.phase_grants, revision=self.revisions[role], trusted_keys=file.options["trustedKeys"],
                                revoked_keys=file.options.get("revokedKeys", ()), minimum_epoch=file.options.get("minimumEpochs", {}),
                                include_replay=step.get("includeReplay", False), include_optional=step.get("includeOptional", False),
                                cancelled=lambda: self.budget.cancelled() or time.monotonic() >= deadline)
                            if portable is not None:
                                from .d21_portable_trials import verify_transport_bytes
                                verify_transport_bytes(path,step["portableMaterialization"]["bytes"],self.budget,self.grant.read_bytes)
                                result["portableMaterialization"]=portable
                            owner.claim(result)
                        observation = {"operation": "actual_three_independent_readers", "executionEffectsObserved": False}
                    elif kind == "verifyContinuous":
                        from .independent_mechanics import verify_continuous
                        names = {"certificate", "constraints", "expectedPath", "productionPolicy"}
                        if any(not isinstance(step.get(name), dict) or set(step[name]) != {"observedStep", "pointer"} for name in names):
                            fail("invalid_experiment", "Continuous checking must bind actual preceding source/path/certificate observations")
                        with MemoryOwner(self.budget) as transient:
                            inputs = {name: resolve_observed(step[name], results, self.budget) for name in names}
                            transient.claim(inputs)
                            result = verify_continuous(inputs["certificate"], constraints=inputs["constraints"], expected_path=inputs["expectedPath"],
                                production_policy=inputs["productionPolicy"], arithmetic_policy=step["arithmeticPolicy"], budget=self.budget)
                            owner.claim(result)
                        observation = {"operation": "independent_continuous_predicate_check", "sourceReferences": {name: step[name] for name in sorted(names)},
                            "implementation": "independent-directed-integer-dyadic-series/1", "geometryCompletenessObserved": False}
                    elif kind == "interfaceArtifactMembership":
                        from .wp08_interface_trials import actual_artifact_membership
                        result = actual_artifact_membership(step, artifacts, self.budget)
                        observation = {"operation": "independent_interface_artifact_membership", "file": role}
                    elif kind == "interfaceRoleInventory":
                        from .wp08_g17_allocation import role_inventory_observation
                        result = role_inventory_observation(step, results, self.budget)
                        observation = {"operation": "independent_interface_role_inventory", "file": role, "actualNativeResults": True}
                    elif kind == "interfaceEvidenceCount":
                        from .wp08_interface_trials import interface_count_observation
                        result = interface_count_observation(step, results, self.budget)
                        observation = {"operation": "independent_interface_counts", "file": role,
                                       "actualNativeResults": True}
                    elif kind == "selectClarification":
                        from .wp09_shared_trials import select_clarification
                        result = select_clarification(step, results, self.budget)
                        observation = {"operation": "independent_actual_clarification_selection", "file": role}
                    elif kind == "captureNativeArtifact":
                        artifact, result = self._capture_native_artifact(role, step, artifacts,
                            [prior for prior in steps if prior["id"] in results], deadline)
                        artifacts[artifact.identity] = artifact
                        owner.claim(artifacts)
                        observation = {"operation": "independent_native_byte_capture", "file": role,
                                       "implementation": "asterion.actual-artifact-reader/1"}
                    elif kind == "capturePrivateClinicalPanel":
                        identity = step.get("artifact")
                        if not isinstance(identity, str) or not identity or identity in artifacts:
                            fail("invalid_artifact", "Each actual private clinical package capture needs its exact unique identity")
                        artifact, result = self._capture_private_clinical_panel(role, step, results, deadline)
                        artifacts[identity] = artifact
                        owner.claim(artifacts)
                        observation = {"operation": "independent_private_clinical_package", "file": role,
                                       "source": step["source"], "implementation": "asterion.independent-python-reader/1"}
                    elif kind == "captureCreatedPackage":
                        identity = step.get("artifact")
                        if not isinstance(identity,str) or not identity or identity in artifacts:
                            fail("invalid_artifact", "Each actual created-file capture needs a unique output identity")
                        artifact,result=self._created_package(role,step,results,deadline)
                        artifacts[identity]=artifact
                        owner.claim(artifacts)
                        observation={"operation":"independent_created_package","file":role,"source":step["source"],
                                     "targetGrant":step["target"],"implementation":"asterion.independent-python-reader/1"}
                    elif kind in {"g11CleanWriting","g11CleanVoice","g11CleanSound","g11CleanAnimation","g11CleanGeometry",
                                  "g11CleanVisual","g11CleanTaxonomy","g11CleanMotion",
                                  "g11CleanCharacter","g11CleanMethodology","g11CleanTheme","g11CleanStyle","g11CleanArtist","g11CleanIdentification","g11CleanCreator"}:
                        from .g11_clean_writing import execute
                        if index!=len(steps)-1 or fixed or recovery is not None or publication is not None:
                            fail("invalid_experiment", "Ordinary G11 clean use is the terminal independently scoped operation")
                        result,observation=execute(self,role,step,results,artifacts,deadline,probe_trainability=probe_trainability)
                        owner.claim(artifacts)
                    elif kind == "captureFrame":
                        width, height = step.get("width"), step.get("height")
                        if type(width) is not int or type(height) is not int or min(width, height) <= 0 or width * height > 16_777_216:
                            fail("invalid_experiment", "Actual device frame extent")
                        view = resolve_observed(step.get("view"), results, self.budget)
                        self.budget.charge(work=self.grant.work)
                        with reserved(self.budget, width * height * 40 + (1 << 20)), native_deadline(self.sessions[role], deadline, self.budget.cancelled):
                            raw = self.sessions[role].frame(width, height, view=view)
                            identity = step.get("artifact")
                            if not isinstance(identity, str) or not identity or identity in artifacts:
                                fail("invalid_experiment", "Each actual captured frame needs a unique output identity")
                            artifact = self._capture(raw, identity=identity, role=role)
                            artifacts[identity] = artifact
                            result = {"width": width, "height": height, "sha256": artifact.sha256, "mediaType": "image/png", "artifact": identity}
                            raw = None
                        owner.claim(artifacts)
                        observation = {"operation": "actual_native_frame", "file": role, "view": view}
                    else:
                        fail("invalid_experiment", "Unknown actual native experiment operation", kind=kind)
                except Exception as error:
                    code = getattr(error, "code", None)
                    if expected_error is None or code != expected_error or code in {"cancelled", "E_CANCELLED", "resource_exhausted"}:
                        raise
                    result = {"actualError": code, "message": str(error)}
                    observation = {"operation": kind, "expectedFailureObserved": True, "actualCode": code,
                                   **(rejected_dispatch or {})}
                else:
                    if expected_error is not None:
                        fail("unexpected_success", "An invalid/conflicting trial operation unexpectedly succeeded", step=step["id"])
                results[step["id"]] = {"result": result, "observation": observation}
                receipts.append({"step": step["id"], **observation})
                owner.claim(results)
                owner.claim(receipts)
                # Conventional outputs are selected explicitly from actual
                # returned handles. A candidate filename never grants a path.
                ordinary_exports = []
                for export in step.get("artifacts", ()):
                    if not isinstance(export, dict):
                        fail("invalid_artifact", "An artifact selector is not a named record")
                    if export.get("kind") is None:
                        ordinary_exports.append(export)
                        continue
                    self.budget.charge(work=1)
                    if "id" not in export or "pointer" not in export:
                        fail("invalid_artifact", "A scoped artifact requires an exact observed handle selector")
                    handle = exact_pointer(result, export["pointer"])
                    identity = export["id"]
                    if identity in artifacts or not isinstance(identity, str) or not identity:
                        fail("invalid_artifact", "Trial export must select a unique actual native artifact identity")
                    if export.get("kind")=="g06-task-codec":
                        from .wp04_g06_native_task import capture_g06
                        if kind!="g06Task":
                            fail("invalid_artifact","Only an actual authenticated G06 task can supply its retained artifact")
                        artifacts[identity]=capture_g06(self,role,result,handle,export,step["recipe"],deadline)
                        owner.claim(artifacts)
                        continue
                    if export.get("kind")=="d24-task-codec":
                        from .wp04_d24_task_runner import capture_durable
                        if kind!="d24Task" or scope!="asterion.d24-native-flat-experiment/1":
                            fail("invalid_artifact", "D24 retained bytes require their actual dedicated ordinary task")
                        artifacts[identity]=capture_durable(self,role,result,handle,export,step["controller"],deadline)
                        owner.claim(artifacts)
                        continue
                    if export.get("kind") == "inline-codec":
                        artifacts[identity] = self._capture_inline_codec(handle, export, role)
                        owner.claim(artifacts)
                        continue
                    fail("invalid_artifact", "Unknown scoped native artifact capture kind")
                for identity, handle, expected_mime in artifact_selections({**step, "artifacts": ordinary_exports}, result, self.budget):
                    if (not isinstance(identity, str) or not identity or identity in artifacts
                            or not isinstance(handle, dict) or not isinstance(handle.get("resource"), str)):
                        fail("invalid_artifact", "Trial export must select a unique actual native resource handle")
                    namespace = handle.get("namespace", handle.get("package", self.files[role].namespace))
                    revision = handle.get("revision", self.revisions[role])
                    info = MeteredExperimentResources(self, role, deadline).resource_info(handle["resource"], revision, handle=handle)
                    if expected_mime is not None and info["mime"] != expected_mime:
                        fail("stale_receipt", "Actual conventional collection member has a different authenticated media type")
                    artifact = Artifact(identity, info["mime"], info["sha256"], info["size"], namespace, revision,
                        resource=handle["resource"], grant={key: handle[key] for key in ("lease", "lease_epoch", "generation", "hostView", "outputView") if key in handle})
                    artifacts[identity] = artifact
                    owner.claim(artifacts)
                if publication is not None:
                    # Preserve every actual observation and resource before
                    # the next step can close a session or change its head.
                    prefix = RetainedTrial(self.files[self.primary].profile,
                        {"experiment": digest(experiment), "initialFiles": initial_pins, "files": self._file_pins(),
                         "steps": results, "stepOrder": ids[:index + 1], "receiversBefore": before},
                        artifacts, receipts, self._artifact_sources(artifacts, steps, deadline, retained=retained_prefix))
                    checkpoint = retained_store.save_publication_checkpoint(submission_binding, index + 1,
                        None if checkpoint is None else checkpoint["prefix"], prefix, experiment, self.budget)
                    from .retained_trial import RetainedSources
                    retained_prefix = RetainedSources(retained_store.root(), dict(artifacts))
            after = (observe_closures() if execution_scope is not None
                     else {role: self.closure_observation(role) for role in sorted(fixed)})
            if before != after:
                fail("receiver_adaptation", "Native experiment changed an actual immutable receiver closure")
            observed = {"experiment": digest(experiment), "files": self._file_pins(),
                "steps": results, "receiversBefore": before, "receiversAfter": after, "receiverUnchanged": before == after,
                "networkConfinementObserved": False, "processPeakMemoryObserved": False}
            if execution_scope is not None:
                observed["executionScope"] = execution_scope
            owner.claim(observed)
            sources = self._artifact_sources(artifacts, steps, deadline, retained=retained_prefix)
            return NativeExperimentOutcome(profile=self.files[self.primary].profile, native_state=observed,
                outputs=artifacts, receipts=receipts, _owner=owner, _sources=sources)
        except BaseException:
            owner.close()
            raise
