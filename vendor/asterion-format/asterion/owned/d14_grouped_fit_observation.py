"""Independent D14 audit of an actually fitted, separately reviewed cue cohort."""
from __future__ import annotations

from collections import Counter
from contextlib import contextmanager
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import unicodedata
import math
import re

from .contracts import OwnedFault,canonical,digest
from .conformance import reserved
from .wp03_visual_trials import eq,step

PHASES=("fit","selection","evaluation")
DIGEST=re.compile(r"[0-9a-f]{64}")
PREFIX="d14-grouped-fit"
SOURCE_TYPE="recognition:grouped-pregraph-case"


def fail(message):
    raise OwnedFault("incomplete_d14_grouped_fit_observation",message)


def enrollment(binding,truth):
    from .d14_identification_trials import _owner,_identity,_sha,_handle,_label
    from .pregraph_identity_fit_native import pregraph_fit_policy
    allocation=binding["groupedFit"]
    policy=pregraph_fit_policy(truth)
    if not isinstance(allocation,dict) or set(allocation)!={"fitter","reviewedCases"}:
        fail("Freeze the actual fitter revision and separately signed reviewed case roster")
    fitter=allocation["fitter"]
    if (not isinstance(fitter,dict) or set(fitter)!={"namespace","revision","operation"}
            or not _owner(fitter["namespace"]) or not _sha(fitter["revision"]) or not _label(fitter["operation"])
            or not fitter["operation"].endswith("fit-reviewed-pregraph-identity-group")):
        fail("D14 grouped conditional fit must run the actual invited E08 fitter operation")
    if ({key:policy["producer"][key] for key in ("namespace","revision")}!=binding["producer"]
            or policy["taxonomy"]!={key:binding["taxonomy"][key] for key in ("namespace","revision")}
            or policy["reviewer"]["namespace"]==fitter["namespace"]):
        fail("D14 grouped-fit producer, K07, fitter and reviewer must be the frozen independent roles")
    handles=allocation["reviewedCases"]
    if not isinstance(handles,list) or not 2<=len(handles)<=policy["maximumCases"]:
        fail("D14 grouped conditional fit needs an actual independently reviewed bounded cohort")
    roster=set()
    for handle in handles:
        _handle(handle,operation="get")
        if ({key:handle[key] for key in ("namespace","revision")}!=policy["reviewer"]
                or not _identity(handle["object"],handle["namespace"]) or handle["object"] in roster):
            fail("D14 grouped conditional evidence must use distinct exact reviewer records")
        roster.add(handle["object"])
    return fitter,handles,policy


def extend(experiment,binding):
    allocation=binding["groupedFit"]
    fitter,handles=allocation["fitter"],allocation["reviewedCases"]
    experiment["immutableReceivers"].extend(["grouped-reviewer","grouped-fitter"])
    for index,handle in enumerate(handles):
        experiment["steps"].append(step(f"{PREFIX}-case-{index}","grouped-reviewer","nativeQuery",
            operation="getGroupedPregraphReview",kind="objects",id=handle["object"]))
    experiment["steps"].append(step(PREFIX,"grouped-fitter","nativeInvoke",operation=fitter["operation"],
        inputs={"reviewedCases":handles}))
    # Replay an existing signed case in the same bounded input width. This is
    # a deliberate duplicate of admitted evidence, not an invented reference.
    duplicate=step(PREFIX+"-duplicate","grouped-fitter","nativeInvoke",operation=fitter["operation"],
        inputs={"reviewedCases":[*handles[:-1],handles[0]]})
    duplicate["expectedError"]="E_EVIDENCE"
    experiment["steps"].append(duplicate)


def checks(output):
    root="/conventional/"+output+"/candidateReplay/groupedFit"
    return [eq(root+"/independentConditionalBoundsVerified",True),eq(root+"/duplicateSignedWorkRejected",True),
            eq(root+"/liveRankingVerified",False),eq(root+"/posteriorAsserted",False)]


def _digest(value):
    return isinstance(value,str) and DIGEST.fullmatch(value) is not None


def _required_number(value):
    if type(value) not in (int,float) or not math.isfinite(value):
        fail("D14 fitted conditional estimate or bound is not finite")
    return value


def _assert_close(actual,expected):
    if not math.isclose(_required_number(actual),expected,rel_tol=1e-12,abs_tol=1e-12):
        fail("D14 actual native conditional estimate or bound differs from the independent reviewed cohort")


def _actual_result(native,role,step_id,pin,method):
    receipt=native["steps"][step_id]
    enrolled=native["files"].get(role,{})
    if ({key:enrolled.get(key) for key in ("namespace","revision")}!={k:pin[k] for k in ("namespace","revision")}
            or receipt["observation"].get("operation")!=method):
        fail("D14 grouped calibration uses the exact independently reopened native revision")
    return receipt


def _scope_case(case,policy):
    if (not isinstance(case,dict) or case.get("schema")!="asterion.d14-pregraph-candidate-case/1"
            or case.get("bound") is not True or case.get("cueGroupsAdditive") is not False
            or case.get("exclusionAuthority") is not False or case.get("posteriorAsserted") is not False
            or case.get("taxonomy")!=policy["taxonomy"] or case.get("producer")!=policy["producer"]
            or type(case.get("label")) is not bool):
        fail("D14 calibration cannot use scalar cue support, graph output or unreviewed identity labels")


def observe(native,binding,truth,budget):
    fitter,handles,policy=enrollment(binding,truth)
    opened=_actual_result(native,"grouped-fitter",PREFIX,fitter,"nativeInvoke")
    duplicate=native["steps"][PREFIX+"-duplicate"]
    duplicate_proof=duplicate["observation"]
    if (duplicate_proof.get("expectedFailureObserved") is not True
            or duplicate_proof.get("actualNativeDispatch") is not True
            or duplicate_proof.get("nativeRequestMethod")!="nativeInvoke"
            or duplicate_proof.get("sourceNamespace")!=fitter["namespace"]
            or duplicate_proof.get("sourceRevision")!=fitter["revision"]
            or duplicate["result"].get("actualError")!="E_EVIDENCE"
            or "reused original, work, subject aperture or independent adjudication" not in duplicate["result"].get("message","")):
        fail("D14 grouped fit did not actually reject duplicate signed independent work at the calibration boundary")
    response=opened["result"]
    result=response.get("result",{})
    model=result.get("calibration",{})
    if (opened["observation"].get("actualNativeDispatch") is not True
            or opened["observation"].get("nativeOperation")!=fitter["operation"]
            or response.get("namespace")!=fitter["namespace"] or response.get("revision")!=fitter["revision"]
            or result.get("state")!="fitted" or not _digest(result.get("revision"))
            or result.get("canonicalWrite") is not False or result.get("promoted") is not False
            or model.get("schema")!="asterion.pregraph-group-likelihood-fit/1" or model.get("policy")!=policy
            or model.get("classOrder")!=["independent-nonmatch","independent-match"]
            or model.get("canonicalWrite") is not False or model.get("posteriorAsserted") is not False):
        fail("D14 must observe an actual independently verified E08 conditional fit without decision promotion")
    roster=policy["orderedFamilies"]
    wanted={family["family"] for family in roster}
    schedule=tuple((family["family"],family["calibration"]) for family in roster)
    totals={phase:Counter() for phase in PHASES}
    cells=Counter()
    identities={key:set() for key in ("work","originalSha256","reviewEvidence","jointSubjectAperture")}
    lineage=set()
    patterns=set()
    record_digests=set()
    with reserved(budget,4096+len(handles)*(1024+256*policy["maximumFamilies"])):
        for index,handle in enumerate(handles):
            budget.charge(work=1)
            opened_case=_actual_result(native,"grouped-reviewer",f"{PREFIX}-case-{index}",policy["reviewer"],"nativeQuery")["result"]
            records=opened_case.get("records")
            record_digest=opened_case.get("signedRecordDigest")
            if (opened_case.get("complete") is not True or not isinstance(records,list) or len(records)!=1
                    or not _digest(record_digest) or record_digest in record_digests):
                fail("D14 grouped fit is missing an actual independently queried signed case")
            record_digests.add(record_digest)
            record=records[0]
            payload=record.get("payload",{})
            phase=payload.get("partition")
            if (record.get("type")!=SOURCE_TYPE or record.get("id")!=handle["object"]
                    or payload.get("schema")!="asterion.independently-reviewed-pregraph-case/1" or phase not in PHASES):
                fail("D14 grouped fit cannot substitute another reviewer record or phase")
            case=payload.get("case")
            _scope_case(case,policy)
            for key,seen in identities.items():
                value=case.get(key)
                if (not _digest(value) or value in seen
                        or key=="originalSha256" and value==binding["source"]["sha256"]):
                    fail("D14 grouped fit reused a reviewed work, original, adjudication or aperture")
                seen.add(value)
            cues=case.get("orderedJointPattern")
            groups=case.get("sourceEvidenceGroups")
            if (not isinstance(cues,list) or not isinstance(groups,dict) or len(cues)!=len(groups)
                    or not 1<=len(cues)<=policy["maximumFamilies"]
                    or any(not isinstance(cue,dict) or not isinstance(cue.get("family"),str) for cue in cues)
                    or {cue["family"] for cue in cues}!=set(groups)):
                fail("D14 grouped fit cannot treat missing/duplicated cue lineage as evidence")
            budget.charge(work=len(cues)*4+1)
            if any(not isinstance(group,str) or not group for group in groups.values()):
                fail("D14 grouped fit requires actual source group identities")
            local=set(groups.values())
            if lineage&local:
                fail("D14 grouped fit reused source lineage across independent works")
            lineage.update(local)
            selected=[cue for cue in cues if cue["family"] in wanted]
            if (tuple((cue["family"],cue.get("calibration")) for cue in selected)!=schedule
                    or any(cue.get("comparison") not in ("supported-alternative","unresolved-disagreement") for cue in selected)):
                fail("D14 held-out group must contain exact compatible and actually observed cue states")
            key=tuple(cue["comparison"]=="supported-alternative" for cue in selected)
            label=case["label"]
            totals[phase][label]+=1
            cells[(key,phase,label)]+=1
            patterns.add(key)
        if len(patterns)>policy["maximumPatterns"]:
            fail("D14 fitted categorical pattern roster exceeded its authorized scope")

        # Reconstruct the native fit's cohort commitment from independently
        # reopened immutable records, never from producer-declared provenance.
        commitment={"work":sorted(identities["work"]),"originals":sorted(identities["originalSha256"]),
            "adjudications":sorted(identities["reviewEvidence"]),"apertures":sorted(identities["jointSubjectAperture"]),
            "signedRecords":sorted(record_digests)}
        cohort=_native_string_digest("pregraph-group-admitted-work-reviews",commitment)
        if model.get("evidenceDigest")!=cohort:
            fail("D14 fitted cohort digest differs from the exact independently reopened records")
        total_rows=[[totals[phase][label] for label in (False,True)] for phase in PHASES]
        if model.get("workCounts")!=total_rows or any(totals[phase][label]<policy["minimumClassWorks"][phase]
                for phase in PHASES for label in (False,True)):
            fail("D14 exact independent class denominators differ from the actual fitted model")
        critical=math.log(8*policy["maximumPatterns"]/policy["simultaneousErrorProbability"])
        tolerance=policy["maximumConditionalError"]

        def frequency(pattern,phase,label):
            return cells[(pattern,phase,label)]/totals[phase][label]

        def bound(pattern,phase,label):
            return abs(frequency(pattern,phase,label)-frequency(pattern,"fit",label))+math.sqrt(critical/(2*totals[phase][label]))

        selected=[]
        for pattern in sorted(patterns):
            budget.charge(work=12)
            if all(bound(pattern,"selection",label)<frequency(pattern,"fit",label)
                    and bound(pattern,"selection",label)<=tolerance for label in (False,True)):
                selected.append(pattern)
        rows=model.get("patterns")
        if not isinstance(rows,list) or not selected or len(rows)!=len(selected):
            fail("D14 fitted patterns differ from independently frozen selection")
        for row,pattern in zip(rows,selected):
            budget.charge(work=12)
            if (not isinstance(row,dict) or row.get("orderedPattern")!=list(pattern)
                    or not all(type(value) is bool for value in row["orderedPattern"])):
                fail("D14 fitted support swapped or added a pattern after evaluation")
            p,q=(frequency(pattern,"fit",label) for label in (True,False))
            pe,qe=(bound(pattern,"evaluation",label) for label in (True,False))
            if not (pe<p and qe<q and max(pe,qe)<=tolerance):
                fail("D14 cannot certify a selected pattern that fails its held-out conditional bound")
            for name,value in {"pGivenIndependentMatch":p,"pGivenIndependentNonmatch":q,
                    "matchErrorUpperBound":pe,"nonmatchErrorUpperBound":qe,"logLikelihoodRatio":math.log(p/q),
                    "logRatioLowerBound":math.log((p-pe)/min(1,q+qe)),
                    "logRatioUpperBound":math.log(min(1,p+pe)/(q-qe))}.items():
                _assert_close(row.get(name),value)
    return {"independentConditionalBoundsVerified":True,"fitRevision":result["revision"],"duplicateSignedWorkRejected":True,
        "evaluatedJointPatternCount":len(selected),"liveRankingVerified":False,"posteriorAsserted":False}


@dataclass(frozen=True)
class GroupedFitApprovalAuthority:
    """Host-provided authority; never parsed from a producer or trial request."""
    carrier_namespace: str
    evaluator_namespace: str
    evaluator_revision: str
    signing_key_file: Path
    evaluation_authorized: bool
    approval_authorized: bool


def _native_string_digest(scope,body):
    """Native request-domain SHA-256 for an exact string/array/record commitment."""
    def normalized(value):
        if isinstance(value,str):
            return unicodedata.normalize("NFC",value)
        if isinstance(value,list):
            return [normalized(item) for item in value]
        if isinstance(value,dict):
            keys={unicodedata.normalize("NFC",key):normalized(item) for key,item in value.items()}
            if len(keys)!=len(value):
                fail("Duplicate normalized independent approval field")
            return keys
        fail("Independent fit commitments contain only exact string pins")
    raw=canonical(normalized(body))
    domain=scope.encode("ascii")
    return sha256(b"ASTERION/request/v1\0"+len(domain).to_bytes(8,"little")+domain
        +len(raw).to_bytes(8,"little")+raw).hexdigest()


def _approval_statement_message(body):
    return _native_string_digest("independent-pregraph-fit-approval",body).encode("ascii")


@contextmanager
def approve_grouped_fit_carrier(session,binding,truth,*,authority):
    """Reopen/replay the admitted reviewed cohort, then sign its exact observed fit.

    This independent host entry point requires a separate evaluator file and
    its authorized key. It never accepts a caller's fit result, report,
    approval, or evidence digest. The resulting evidence may subsequently be
    admitted by the ordinary E08 carrier constructor; it does not publish or
    attach that carrier or qualify live recognition.
    """
    from .collection import _key,_regular
    from .d14_identification_trials import _owner
    from .native_experiments import NativeExperimentSession
    from .ownership import MemoryOwner
    if (type(session) is not NativeExperimentSession or type(authority) is not GroupedFitApprovalAuthority
            or authority.evaluation_authorized is not True or authority.approval_authorized is not True
            or not _owner(authority.carrier_namespace) or not _owner(authority.evaluator_namespace)
            or not _digest(authority.evaluator_revision) or not isinstance(authority.signing_key_file,Path)):
        fail("Grouped fit approval requires a real independently authorized evaluation and signing session")
    fitter,_,policy=enrollment(binding,truth)
    blocked={policy["producer"]["namespace"],policy["taxonomy"]["namespace"],authority.carrier_namespace}
    if (len(blocked)!=3 or authority.evaluator_namespace in blocked or fitter["namespace"] in blocked
            or authority.evaluator_namespace==fitter["namespace"] or policy["reviewer"]["namespace"] in blocked):
        fail("Fitter, candidate supplier, K07, evaluator and approved carrier must preserve their independence")
    evaluator={"namespace":authority.evaluator_namespace,"revision":authority.evaluator_revision}
    scope={
        "grouped-fitter":{key:fitter[key] for key in ("namespace","revision")},
        "grouped-reviewer":policy["reviewer"],
        "grouped-approval-evaluator":evaluator,
    }
    for role,expected in scope.items():
        enrolled=session.files.get(role)
        if (enrolled is None or {"namespace":enrolled.namespace,"revision":enrolled.revision}!=expected
                or enrolled.allowed_effects or enrolled.options.get("edit") or enrolled.options.get("inspectUntrusted")):
            fail("Grouped fit approval requires an actual independently opened immutable source for every role")
    signer=session.files["grouped-approval-evaluator"]
    budget=session.budget
    # The key path is the host capability; no trial data supplies a path.
    budget.charge(work=100000)
    key,public=_key(_regular(authority.signing_key_file))
    if (public not in signer.options["trustedKeys"].get(authority.evaluator_namespace,())
            or any(public in enrolled.options.get("revokedKeys",()) for enrolled in session.files.values())
            or any(public in enrolled.options["trustedKeys"].get(owner,())
                   for enrolled in session.files.values() for owner in blocked|{fitter["namespace"]})):
        fail("Grouped fit approval key is not independently trusted by the host")
    experiment={"schema":"asterion.native-experiment/1","immutableReceivers":["grouped-approval-evaluator"],"steps":[]}
    extend(experiment,binding)
    with session.run(experiment) as outcome, MemoryOwner(budget) as retained:
        observations=outcome.native_state
        if observations.get("receiverUnchanged") is not True or any(
                observations["files"].get(role,{}).get(key)!=value
                for role,pin in scope.items() for key,value in pin.items()):
            fail("Grouped fit approval evaluated a changed or unpinned native source")
        independent=observe(observations,binding,truth,budget)
        fit=observations["steps"][PREFIX]["result"]["result"]
        evidence_digest=fit["calibration"].get("evidenceDigest")
        if not _digest(evidence_digest) or independent["fitRevision"]!=fit["revision"]:
            fail("Grouped fit approval requires the actual fitted cohort digest")
        report={"schema":"asterion.independently-observed-grouped-fit-report/1",
            "experiment":observations["experiment"],"sources":scope,
            "fitInvocation":observations["steps"][PREFIX]["observation"]["resultDigest"],
            "duplicateRejection":digest(observations["steps"][PREFIX+"-duplicate"]),
            "fitRevision":fit["revision"],"fitEvidenceDigest":evidence_digest,
            "producer":policy["producer"],"taxonomy":policy["taxonomy"],"measurement":independent}
        body={"schema":"asterion.independent-pregraph-fit-approval/1","state":"approved-after-independent-evaluation",
            "carrierNamespace":authority.carrier_namespace,"producer":policy["producer"],"taxonomy":policy["taxonomy"],
            "caseReviewer":policy["reviewer"],"evaluator":evaluator,"fitRevision":fit["revision"],
            "fitEvidenceDigest":evidence_digest,"reportDigest":digest(report)}
        budget.charge(work=100000,output=len(canonical(body))+len(canonical(report))+512)
        proof={"publicKey":public,"signature":key.sign(_approval_statement_message(body)).hex()}
        retained.claim((report,body,proof))
        # Keep the actual fit's admitted memory alive through handoff. The
        # consumer must retain/import the evidence before leaving this scope.
        yield {"report":report,"native":{"approvedPregraphGroupFit":{"schema":"asterion.approved-pregraph-group-fit/1",
            "fit":fit,"approval":{"body":body,"proof":proof}}}}
