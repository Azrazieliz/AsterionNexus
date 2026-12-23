"""Ordinary D19 gate readback of both protected, actually rejected E04 forks."""
from dataclasses import dataclass
import re
import time

from .contracts import OwnedFault
from .native_evaluation import NativeEvolutionAuthority, observed_fingerprint
from .native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from .wp04_d19_producer import OPERATION
from .wp04_d19_rejected_activation import (
    FIDELITY_METRIC, METRIC, _active, _incompatible, _numerical_incompatibility, _preserved,
    _recipe, _scope, _success,
)
from .wp04_d19_signed_replacement import observe_signed_replacement


KEY="D19ProtectedCutover"
SCHEMA="asterion.d19-g01-protected-cutover/1"
OUTPUT="d19-protected-cutover-gate"
MODES={"role":METRIC,"fidelity":FIDELITY_METRIC}
_SHA=re.compile(r"[0-9a-f]{64}")
_LABEL=re.compile(r"[A-Za-z0-9_.:/-]{1,160}")
_PIN={"namespace","revision","signedManifestChunk","closureDigest"}
_JOIN_ORIGIN=object()


def fail(message):
    raise OwnedFault("incomplete_d19_protected_gate",message)


def _sha(value):
    return isinstance(value,str) and _SHA.fullmatch(value) is not None


def freeze_cutovers(declaration,sources,driver):
    """Freeze real later protected decisions; no caller verdict is accepted."""
    if (not isinstance(declaration,dict) or set(declaration)!={"retainedRole","forks"}
            or not isinstance(declaration["forks"],dict) or set(declaration["forks"])!=set(MODES)
            or not isinstance(declaration["retainedRole"],str) or not _LABEL.fullmatch(declaration["retainedRole"])
            or declaration["retainedRole"]=="hinge" or not isinstance(driver,str) or not driver):
        fail("D19 needs independent protected role and fidelity fork allocations on one selected legacy role")
    old=sources["predecessor"]
    seen=set()
    for mode,declared in declaration["forks"].items():
        if (not isinstance(declared,dict) or set(declared)!={"candidate","allocation","reviewDigest","evaluator"}
                or not isinstance(declared["allocation"],str) or not _LABEL.fullmatch(declared["allocation"])
                or not _sha(declared["reviewDigest"])):
            fail("D19 exact native allocation and signed retained review must be frozen per rejected mode")
        candidate,evaluator=declared["candidate"],declared["evaluator"]
        if (not isinstance(candidate,dict) or set(candidate)!=_PIN or candidate["namespace"]!=old["namespace"]
                or not all(_sha(candidate[key]) for key in _PIN-{"namespace"})
                or candidate["revision"] in {old["revision"],sources["animation"]["revision"]}
                or not isinstance(evaluator,dict) or set(evaluator)!={"namespace","revision"}
                or evaluator["namespace"] in {old["namespace"],sources["motion"]["namespace"],sources["unfamiliar"]["namespace"]}
                or not isinstance(evaluator["namespace"],str) or not _LABEL.fullmatch(evaluator["namespace"])
                or not _sha(evaluator["revision"])):
            fail("D19 rejected candidate or protected reviewer differs from its isolated independent source scope")
        if candidate["revision"] in seen or declared["reviewDigest"] in seen:
            fail("D19 role and fidelity rejection cannot share an operative revision or signed review")
        seen.update((candidate["revision"],declared["reviewDigest"]))
    from copy import deepcopy
    return {"schema":SCHEMA,"retainedRole":declaration["retainedRole"],"forks":deepcopy(declaration["forks"]),
            "predecessor":{key:old[key] for key in sorted(_PIN)},
            "motion":{**deepcopy(sources["motion"]),"driver":driver}}


def require_frozen_cutovers(truth):
    enrolled=truth.get("wp04D19Enrollment",{})
    protected=enrolled.get(KEY)
    if (not isinstance(protected,dict) or set(protected)!={"schema","retainedRole","forks","predecessor","motion"}
            or protected["schema"]!=SCHEMA):
        fail("Ordinary D19 gate needs both separately signed retained protected rejection declarations")
    authored={key:protected[key] for key in ("retainedRole","forks")}
    if protected!=freeze_cutovers(authored,enrolled["sources"],enrolled["knownDriver"]):
        fail("D19 protected cutover declarations differ from the actual original and ordinary case")
    return protected


@dataclass(frozen=True)
class _VerifiedJoin:
    # Private origin is omitted by native_value and cannot be supplied by
    # conventional artifact data or an ordinary task JSON declaration.
    schema:str
    role:str
    forks:dict
    _origin:object


def require_join(scope,witness):
    if (not isinstance(witness,_VerifiedJoin) or witness._origin is not _JOIN_ORIGIN
            or witness.schema!=SCHEMA or witness.role!=scope["retainedRole"]
            or not isinstance(witness.forks,dict) or set(witness.forks)!=set(MODES)):
        fail("D19 effects require both actually reopened protected cutover observations")
    for mode in MODES:
        actual=witness.forks[mode]
        declared=scope["forks"][mode]
        if (not isinstance(actual,dict) or set(actual)!={"reviewDigest","candidate","actualAdverse",
                "actualPredecessorRoleDigest","operationalRevision"}
                or actual["reviewDigest"]!=declared["reviewDigest"] or actual["candidate"]!=declared["candidate"]["revision"]
                or actual["operationalRevision"]!=scope["predecessor"]["revision"]
                or not _sha(actual["actualPredecessorRoleDigest"]) or not isinstance(actual["actualAdverse"],dict)):
            fail("D19 measured protected verdict does not match the independently frozen role/fidelity scenario")
    if witness.forks["role"]["actualPredecessorRoleDigest"]!=witness.forks["fidelity"]["actualPredecessorRoleDigest"]:
        fail("D19 predecessor service differed between its actual protected refusal cases")
    return witness


@dataclass(frozen=True)
class ProtectedFork:
    """Host-provided files and native authority. None is sourced from frozen task JSON."""
    authority:NativeEvolutionAuthority
    predecessor:ExperimentFile
    candidate:ExperimentFile
    motion_file:ExperimentFile
    attachment:dict
    grant:ExperimentGrant


def _review(fork,declared,scope,mode):
    authority=fork.authority
    if not isinstance(authority,NativeEvolutionAuthority) or authority.envelope["evaluatorNamespace"]!=declared["evaluator"]["namespace"]:
        fail("D19 protected report must come from the actual independently enrolled native review authority")
    identity=declared["allocation"]
    allocation=authority.call("allocation",allocation=identity)
    row=allocation.get("allocation",{})
    report=authority.call("review",allocation=identity)
    envelope=report.get("review",{})
    body=envelope.get("body",{})
    decision=body.get("decision",{})
    if (allocation.get("found") is not True or row.get("state")!="reviewed" or row.get("id")!=identity
            or row.get("baseline")!=scope["predecessor"]["revision"] or row.get("candidate")!=declared["candidate"]["revision"]
            or row.get("namespace")!=scope["predecessor"]["namespace"] or row.get("review_digest")!=declared["reviewDigest"]
            or row.get("policy",{}).get("evaluator_revision")!=declared["evaluator"]["revision"]
            or row.get("policy",{}).get("exact_checks")!=[MODES[mode]]
            or report.get("published") is not False or report.get("reviewDigest")!=declared["reviewDigest"]
            or envelope.get("domain")!="independent-review" or envelope.get("issuer")!=declared["evaluator"]["namespace"]
            or body.get("allocation")!=identity or body.get("baseline")!=row["baseline"] or body.get("candidate")!=row["candidate"]
            or body.get("evaluatorRevision")!=declared["evaluator"]["revision"] or body.get("batchDigest")!=row.get("batch_digest")
            or body.get("published") is not False or decision.get("published") is not False
            or decision.get("status")!="retain_previous_revision" or decision.get("disposition")!="failed_or_unverified_requirement"
            or {"exact":MODES[mode],"reason":"failed_or_unverified"} not in decision.get("failures",())):
        fail("D19 native authority did not reopen the independently retained exact negative release decision")
    return report["reviewDigest"]


def _fork(fork,declared,scope,mode,budget,grants):
    if (not isinstance(fork,ProtectedFork) or not isinstance(fork.grant,ExperimentGrant)
            or not all(isinstance(item,ExperimentFile) for item in (fork.predecessor,fork.candidate,fork.motion_file))
            or fork.predecessor.profile!="E04" or fork.candidate.profile!="E04" or fork.motion_file.profile!="K06"
            or fork.predecessor.allowed_effects!=frozenset({"clipAttach"}) or fork.candidate.allowed_effects!=frozenset({"clipAttach"})
            or fork.motion_file.allowed_effects or any(file.operation_capabilities for file in
                            (fork.predecessor,fork.candidate,fork.motion_file))
            or any((actual.namespace,actual.revision)!=(expected["namespace"],expected["revision"]) for actual,expected in
              ((fork.predecessor,scope["predecessor"]),(fork.candidate,declared["candidate"]),(fork.motion_file,scope["motion"])))):
        fail("D19 host must select exact private lawful predecessor/candidate sessions and original K06")
    active_path=fork.predecessor.validate()
    candidate_path=fork.candidate.validate()
    if active_path.samefile(candidate_path):
        fail("D19 rejected stage must be a physical fork, not a second selector on the operational package")
    role,motion=scope["retainedRole"],scope["motion"]
    _scope(role,motion,fork.attachment)
    before=_active(fork.predecessor,fork.grant.read_bytes,budget)
    lineage=observe_signed_replacement({"animation":fork.candidate.path,"predecessor":fork.predecessor.path},
        {"animation":fork.candidate.revision,"predecessor":fork.predecessor.revision},
        {"animation":fork.candidate,"predecessor":fork.predecessor},OPERATION,budget,fork.grant.read_bytes,
        time.monotonic()+fork.grant.wall_seconds)
    if lineage["predecessor"]!=before:
        fail("D19 private rejected revision must derive from the current intact predecessor")
    # The full product compares its actual package closure digest separately
    # from the signed operation's narrower operative closure.
    review_digest=_review(fork,declared,scope,mode)
    recipe=_recipe(role,motion,fork.attachment,paired=True,mode=mode)
    with NativeExperimentSession(fork.authority.library,
            {"predecessor":fork.predecessor,"rejected":fork.candidate,"motion":fork.motion_file},
            primary="predecessor",grant=fork.grant,budget=budget,phase_grants=grants) as session:
        with session.run(recipe) as checked:
            native=checked.native_state
            _preserved(native,motion)
            for arm,pin,signed in (("predecessor",scope["predecessor"],before),("rejected",declared["candidate"],lineage["active"])):
                current=native["receiversBefore"][arm]
                if (current.get("authority")!="authorized-for-observation" or current.get("materialized") is not True
                        or any(current.get(key)!=pin[key] for key in _PIN)
                        or signed["signedManifestChunk"]!=pin["signedManifestChunk"]):
                    fail("D19 actual re-opened signed closure differs from the pre-feedback rejected allocation")
            served=_success(native,recipe,"old-role","predecessor",role,before,motion,budget)
            _success(native,recipe,"candidate-control","rejected","hinge",lineage["active"],motion,budget)
            if mode=="role":
                adverse=_incompatible(native,recipe,role,lineage["active"],budget)
                adverse={key:adverse[key] for key in ("code","marker")}
            else:
                sampled=_success(native,recipe,"candidate-protected-role","rejected",role,lineage["active"],
                                 motion,budget,require_fidelity=False)
                adverse=_numerical_incompatibility(sampled,lineage["active"]["fidelity"],budget)
    if _active(fork.predecessor,fork.grant.read_bytes,budget)!=before:
        fail("D19 protected refusal failed to leave current predecessor available for the same legacy role")
    return {"reviewDigest":review_digest,"candidate":declared["candidate"]["revision"],"actualAdverse":adverse,
            "actualPredecessorRoleDigest":observed_fingerprint(served,budget),"operationalRevision":before["revision"]}


def observe_join(hosts,scope,positive_report,budget,grants):
    if not isinstance(hosts,dict) or set(hosts)!=set(MODES):
        fail("D19 ordinary acceptance cannot use a caller boolean in place of both actual protected rejected forks")
    exact=positive_report.get("actualNativeSignedScope",{})
    if (exact.get("predecessor")!=scope["predecessor"]
            or any(exact.get("motion",{}).get(key)!=scope["motion"][key] for key in _PIN)):
        fail("D19 positive and negative joined trials must use the same actual predecessor and unchanged original K06")
    reports={mode:_fork(hosts[mode],scope["forks"][mode],scope,mode,budget,grants) for mode in MODES}
    if reports["role"]["actualPredecessorRoleDigest"]!=reports["fidelity"]["actualPredecessorRoleDigest"]:
        fail("D19 separately rejected forks did not preserve the same actual old-role service")
    return require_join(scope,_VerifiedJoin(SCHEMA,scope["retainedRole"],reports,_JOIN_ORIGIN))
