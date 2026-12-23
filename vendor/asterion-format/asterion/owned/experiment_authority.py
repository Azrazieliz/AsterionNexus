"""Frozen host capabilities for actual future native acceptance sequences.

Trial data may select a capability by name. It cannot provide a signing path,
replace a journal, turn on a grant, or turn a returned filename into authority.
Only the independently configured host supplies the exact operation bindings.
Nothing in this module opens a product or executes an acceptance trial.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass
from pathlib import Path
import re

from .contracts import OwnedFault


TRUST = frozenset({"/trustedKeys", "/revokedKeys", "/minimumEpochs"})
CONSTRUCTION = TRUST | {"/path", "/signingKeyFile", "/construct", "/edit", "/namespace",
    "/profile", "/nexusOriginals", "/maximumCandidateBytes"}
HOST_METHODS = {
    "projectionCache": frozenset(),
    "searchEmbeddingCache": frozenset(),
    "nativeRendererCache": frozenset(),
    "nativeTask": TRUST | {"/journal", "/files", "/schedulerPolicy", "/taskGrant", "/executionAuthorized", "/worker"},
    "nativeConstruct": CONSTRUCTION,
    "nativeStageCandidate": CONSTRUCTION | {"/stagingPath", "/baseFile"},
    "nativePublishCandidate": TRUST | {"/path", "/candidateFile", "/namespace", "/construct", "/edit", "/publicationGrant", "/maximumCandidateBytes"},
    "nativeMaterializePortable": frozenset({"/path", "/materializationRoot", "/materializationGrant", "/maximumPortableBytes"}),
    "nativeCommitPatch": frozenset({"/publicationGrant"}),
    "nativeTransaction": TRUST | {"/journal", "/coordinatorJournal", "/participant", "/files", "/participants",
        "/coordinators", "/independentEvaluators", "/transactionGrant", "/signingKeyFile", "/participantVoteAuthorities"},
    "nativeEvolution": TRUST | {"/ledger", "/evaluatorNamespace", "/signingKeyFile", "/evaluationGrant", "/executionAuthorized",
        "/evaluatorFile", "/truthFile", "/evidenceFiles", "/maximumEvidenceBytes", "/target/candidateFile", "/target/baselineFile"},
    "nativeConformance": frozenset({"/journal", "/evaluator/namespace", "/evaluator/revision", "/evaluator/signingKeyFile",
        "/evaluationGrant", "/executionAuthorized", "/maximumCases", "/maximumRecordBytes", "/maximumInvocationWork"}),
    "derivativeTask": frozenset({"/submission"}),
    "derivativeAction": frozenset(),
    # Future exact-original visual trials use the genuine native importer.
    # The protected independent host, never the trial, supplies the path.
    "nativeImport": frozenset({"/path", "/sourceReceipt"}),
    "nativeExperience": frozenset({"/publicationGrant"}),
    "nativeLearningCycle": frozenset(),
    # Automated trials may inspect a separately collected owner review. Human
    # answers are entered only through the actual owner-review host surface.
    "nativeReview": frozenset(),
    "nativeCreator": frozenset(),
    "nativeOriginalCharacter": frozenset(),
    "nativeCollection": frozenset(),
    "nativeResearch": frozenset(),
}
OPERATIONS = {
    "projectionCache": {"state", "evict"},
    "searchEmbeddingCache": {"state", "evict"},
    "nativeRendererCache": {"state", "evict"},
    "nativeTask": {"describeExport", "state", "list", "specification", "checkpoint", "readArtifact", "artifactInfo", "receipt", "events", "storage",
        "submit", "pause", "cancel", "invalidate", "invalidateSource", "resume", "recover", "run", "cacheState", "evictCache"},
    "nativeConstruct": {None}, "nativeStageCandidate": {None}, "nativePublishCandidate": {None}, "nativeMaterializePortable": {None},
    "nativeTransaction": {"coherentState", "coherentHistorical", "state", "inspect", "proposalDigest", "prepared",
        "coordinatorDecision", "recordCoordinator", "completion", "coordinatorDelivery", "attestPrepareVote",
        "recordCoordinatorOutbox", "stageDecisionDelivery", "attestDecisionAcceptance", "initialize", "prepare", "decide", "recover",
        "signProposal", "signDecision", "signCoordinator"},
    "nativeEvolution": {"allocation", "inspect", "allocate", "evaluate", "review", "promotionWitness", "signPolicy", "signPartition", "signBatch"},
    "nativeConformance": {"evaluate"},
    "derivativeTask": {"prepare", "start", "run", "pause", "resume", "cancel", "recover", "list", "state", "result", "lookupSubmission", "receipt", "events", "reinspect", "variation", "candidate"},
    "derivativeAction": {"prepare", "invoke"},
    "nativeCommitPatch": {None},
    "nativeImport": {None},
    "nativeExperience": {"policy", "capture", "learn", "abstract", "observe", "observeResume", "observeState", "observeResult"},
    "nativeLearningCycle": {"start", "advance", "inspect", "cancel", "verifyWorkedD17Reuse", "verifyWorkedD18Rollback", "verifyG12Governance", "rollback-publication"},
    "nativeReview": {"result"},
    "nativeCreator": {"start", "advance", "inspect", "preview", "cancel", "successorEvidence", "acquiredConstructionEvidence",
        "clinicalCandidateStudy", "clinicalCandidatePanel"},
    "nativeOriginalCharacter": {"prepare", "start", "inspect", "advance", "cancel", "preview"},
    "nativeCollection": {"start", "inspect", "enumerate", "advance", "list", "pause", "resume", "cancel", "recover", "retry", "inspectEntry", "sweep"},
    # Canonical submission/admission is intentionally excluded from the
    # automated interface trial. It needs its real owner/provider workflow.
    "nativeResearch": {"start", "advance", "inspect", "review", "continueResearch", "select", "placement", "cancel", "sourceRequirements"},
}
READ_ONLY = {
    "projectionCache": {"state"},
    "searchEmbeddingCache": {"state"},
    "nativeRendererCache": {"state"},
    "nativeTask": {"describeExport", "state", "list", "specification", "checkpoint", "readArtifact", "artifactInfo", "receipt", "events", "storage", "cacheState"},
    "nativeTransaction": {"coherentState", "coherentHistorical", "state", "inspect", "proposalDigest", "prepared",
        "coordinatorDecision", "completion", "coordinatorDelivery"},
    "nativeEvolution": {"allocation", "inspect", "review"},
    "derivativeTask": {"prepare", "list", "state", "result", "lookupSubmission", "receipt", "events"},
    "derivativeAction": {"prepare", "invoke"},
    # This consumes read authority and creates only session-owned input state.
    # It never grants a canonical write or external publication.
    "nativeImport": {None},
    "nativeExperience": {"learn", "abstract", "observeState"}, "nativeLearningCycle": {"inspect", "verifyWorkedD17Reuse", "verifyWorkedD18Rollback", "verifyG12Governance"},
    "nativeReview": {"result"},
    "nativeCreator": {"inspect", "preview", "successorEvidence", "acquiredConstructionEvidence", "clinicalCandidateStudy"},
    "nativeOriginalCharacter": {"prepare", "inspect", "preview"},
    "nativeCollection": {"inspect", "list"},
    "nativeResearch": {"inspect", "sourceRequirements"},
}
SENSITIVE_FIELDS = (frozenset(pointer[1:] for pointers in HOST_METHODS.values() for pointer in pointers if pointer.count("/") == 1) - {"namespace", "profile", "maximumCandidateBytes", "maximumEvidenceBytes"}) | {"submissionPrefixDigest", "projectionCache"}
CHUNK_PATH = re.compile(r"/chunks/(0|[1-9][0-9]*)/path\Z")
PATH_FIELDS = frozenset({"/path", "/materializationRoot", "/stagingPath", "/baseFile", "/candidateFile", "/signingKeyFile", "/journal", "/coordinatorJournal",
    "/ledger", "/evaluatorFile", "/truthFile", "/target/candidateFile", "/target/baselineFile", "/evaluator/signingKeyFile"})


def fail(message, **details):
    raise OwnedFault("permission_denied", message, **details)


def tokens(pointer):
    if not isinstance(pointer, str) or not pointer.startswith("/") or "~" in pointer:
        fail("A host capability uses an exact schema field, not an escaped or root pointer")
    return pointer[1:].split("/")


def present(value, pointer):
    for token in tokens(pointer):
        if isinstance(value, dict) and token in value:
            value = value[token]
        elif isinstance(value, list) and token.isdecimal() and int(token) < len(value):
            value = value[int(token)]
        else:
            return False
    return True


def inject(value, pointer, supplied):
    parts = tokens(pointer)
    for token in parts[:-1]:
        if isinstance(value, dict):
            value = value.setdefault(token, {})
        elif isinstance(value, list) and token.isdecimal() and int(token) < len(value):
            value = value[int(token)]
        else:
            fail("Host capability field does not match the actual native request", pointer=pointer)
    if not isinstance(value, dict):
        fail("Host capability must bind a named native field", pointer=pointer)
    value[parts[-1]] = deepcopy(supplied)


@dataclass(frozen=True)
class ExperimentCapability:
    method: str
    operation: str | None
    bindings: dict
    maximum_calls: int

    @property
    def mutates(self):
        return self.operation not in READ_ONLY.get(self.method, ())

    def validate(self, writable_root):
        if self.method not in HOST_METHODS or self.operation not in OPERATIONS[self.method]:
            fail("An experiment capability must bind one implemented native operation")
        if type(self.maximum_calls) is not int or self.maximum_calls <= 0 or not isinstance(self.bindings, dict):
            fail("Each experiment capability needs an explicit bounded call allocation")
        if self.method == "derivativeTask":
            submission = self.bindings.get("/submission")
            if self.operation == "lookupSubmission" and submission is None:
                fail("A submission lookup requires an exact independently bound recovery identity")
            if submission is not None and (self.operation not in {"start", "lookupSubmission"}
                    or not isinstance(submission, dict) or set(submission) != {"key", "recipeDigest"}
                    or any(not isinstance(value, str) or re.fullmatch(r"[0-9a-f]{64}", value) is None for value in submission.values())):
                fail("A recoverable submission requires an exact frozen host key and recipe digest")
        if self.method == "nativeTransaction" and self.operation == "attestDecisionAcceptance":
            if self.bindings.get("/transactionGrant") is not True or "/signingKeyFile" not in self.bindings:
                fail("Participant acceptance needs its own granted local signing key; a delivery grant is insufficient")
        if self.method == "nativeCommitPatch" and self.bindings.get("/publicationGrant") is not True:
            fail("Canonical trial publication requires its explicit host-owned grant")
        if self.method == "nativeImport" and "/path" not in self.bindings:
            fail("An exact original-media trial requires a protected host-selected source path")
        root = None if writable_root is None else Path(writable_root).resolve(strict=True)
        if self.mutates and (root is None or not root.is_dir()):
            fail("Owner and durable task effects require a host-created disposable fixture directory")
        if self.method=="nativeMaterializePortable" and (set(self.bindings)!=HOST_METHODS[self.method]
                or self.bindings["/materializationRoot"]!=str(root) or self.bindings["/materializationGrant"] is not True
                or type(self.bindings["/maximumPortableBytes"]) is not int or self.bindings["/maximumPortableBytes"]<=0):
            fail("Portable materialization needs its own exact disposable path, byte extent and owner-authorized host grant")
        for pointer, value in self.bindings.items():
            chunk = self.method in {"nativeConstruct", "nativeStageCandidate"} and CHUNK_PATH.fullmatch(pointer)
            if pointer not in HOST_METHODS[self.method] and not chunk:
                fail("This host field is not part of the selected native operation", pointer=pointer)
            if pointer in PATH_FIELDS or chunk:
                if not isinstance(value, str) or not Path(value).is_absolute():
                    fail("A host native source or destination must be an absolute captured path", pointer=pointer)
                path = Path(value).resolve(strict=False)
                if str(path) != value:
                    fail("A captured host path changed or traverses a symbolic alias", pointer=pointer)
                writable = pointer in {"/path", "/stagingPath", "/journal", "/ledger"} and self.mutates
                if writable and not path.is_relative_to(root):
                    fail("A native mutation destination escapes its disposable fixture grant", pointer=pointer)
        return self

    def bind(self, request, writable_root):
        self.validate(writable_root)
        if request.get("method") != self.method or request.get("operation") != self.operation:
            fail("A trial cannot retarget its exact host capability")
        if self.method == "nativeImport":
            size, maximum, sha = request.get("expectedBytes"), request.get("maximumBytes"), request.get("expectedSha256")
            if (type(size) is not int or size <= 0 or type(maximum) is not int or maximum < size
                    or not isinstance(sha, str) or re.fullmatch(r"[0-9a-f]{64}", sha) is None):
                fail("A frozen original-media trial must pin exact size, byte digest and read extent")
            if not isinstance(request.get("mime"), str) or not isinstance(request.get("filename"), str):
                fail("A frozen original-media trial must pin its actual conventional media type and name")
        # Sensitive top-level fields remain forbidden even if this particular
        # operation would ignore them. Nested domain payloads retain their own
        # legitimate fields; only actual native path-bearing slots are checked.
        if (set(request) | set(request.get("params", {}))) & SENSITIVE_FIELDS:
            fail("Trial data cannot supply host storage, trust or execution grants")
        forbidden = set(self.bindings) | set(HOST_METHODS[self.method])
        # Namespace/profile are ordinary semantic pins unless the host chose
        # to fix them as part of this capability. They cannot override a pin.
        forbidden -= {"/namespace", "/profile", "/maximumCandidateBytes", "/maximumEvidenceBytes"} - set(self.bindings)
        for pointer in forbidden:
            if present(request, pointer):
                fail("Trial data cannot replace a captured host field", pointer=pointer)
        for index, chunk in enumerate(request.get("chunks", ())):
            if not isinstance(chunk, dict) or "path" in chunk:
                fail("Trial chunk inputs may carry actual bytes; source paths require a separate host binding", chunk=index)
        result = deepcopy(request)
        result.pop("hostBinding", None)
        for pointer, value in self.bindings.items():
            inject(result, pointer, value)
        return result


def operation_capability(request, capabilities, uses, writable_root):
    """Consume one exact host grant before the native boundary is attempted."""
    if request.get("method") not in HOST_METHODS:
        if "hostBinding" in request:
            fail("An ordinary request cannot borrow a privileged operation binding")
        return deepcopy(request), None
    identity = request.get("hostBinding")
    if not isinstance(identity, str) or identity not in capabilities:
        fail("This native operation requires its exact independently supplied host binding")
    capability = capabilities[identity]
    if not isinstance(capability, ExperimentCapability):
        fail("An experiment binding is not a native host capability")
    call = capability.bind(request, writable_root)
    count = uses.get(identity, 0)
    if count >= capability.maximum_calls:
        fail("The experiment exhausted this operation's frozen call allocation", binding=identity)
    uses[identity] = count + 1
    return call, identity
