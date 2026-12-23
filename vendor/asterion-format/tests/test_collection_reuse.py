"""Future unchanged-target admission regressions; no product execution on import."""
from copy import deepcopy
from dataclasses import asdict
from types import SimpleNamespace

import pytest

from asterion.owned.collection_reuse import admitted,association_transition
from asterion.owned.contracts import Budget,OwnedFault,digest
from asterion.owned.creator import WorkItem,construction_status,published_status
from asterion.owned.host import NativeIndependentVerifier


def retained_source():
    original={"object":"native-candidate","identity":"CH000001","revision":"old-entry",
        "approvedSelection":{"transformation":"retained-approved-form"},
        "attributes":{"HC":{"status":"known","values":["HC001"],"evidence":["original"]}},
        "uncertainty":[{"scope":"source-identification","state":"unknown"}],"ownerRating":5}
    work={"identity":"CH000001","objective":{"collectionSource":{"revision":"old-taxonomy"}},"evidence_roots":["original"]}
    verification={"independent":True,"candidateSha256":"a"*64,"verifier":"v"*64,
        "witnesses":{"visual_profile":{"verdict":"true"}}}
    target={"namespace":"target-owner","revision":"target-revision","object":"target-profile","manifestChunk":"target-manifest"}
    uncertainty=[{"scope":"vocal-acquisition","state":"missing-evidence"}]
    prepared={"work_item":work,"candidate":target,"independent_witnesses":verification,
        "candidateMetadata":{"uncertainty":uncertainty,"evidence":["original"]}}
    maintenance={"source":work["objective"]["collectionSource"],"workDigest":digest(work),
        "candidateSha256":verification["candidateSha256"],"verifier":verification["verifier"],
        "verificationDigest":digest(verification),"constructionStatus":"operationally_complete_with_uncertainty",
        "sourceEvidence":["original"],"empiricalReleaseVerified":False}
    current={**deepcopy(original),"revision":"new-entry","character":target,"associationStatus":"associated",
        "uncertainty":uncertainty,"status":"operationally_complete_with_uncertainty","maintenance":maintenance}
    return original,current,prepared


def test_only_the_actual_prior_association_output_can_be_ignored():
    original,current,prepared=retained_source()
    assert association_transition(original,current,prepared)
    for field,value in (("ownerRating",4),("approvedSelection",{"transformation":"another-form"}),
            ("uncertainty",[]),("attributes",{"HC":{"status":"known","values":["HC002"],"evidence":["original"]}})):
        changed={**current,field:value}
        assert not association_transition(original,changed,prepared)
    changed=deepcopy(current)
    changed["maintenance"]["verifier"]="another-independent-authority"
    assert not association_transition(original,changed,prepared)


def test_missing_or_unknown_current_obligations_never_admit_reuse():
    assert not admitted({"independent":True,"witnesses":{}},["current_voice"])
    assert not admitted({"independent":True,"witnesses":{"current_voice":{"verdict":"unknown"}}},["current_voice"])
    assert not admitted({"independent":False,"witnesses":{"current_voice":{"verdict":"true"}}},["current_voice"])


def test_a_retained_visual_character_with_missing_voice_is_not_complete():
    uncertainty=[{"scope":"character.voice","state":"missing-evidence","missingObligations":["attributed-playable-voice"]}]
    status=construction_status(uncertainty)
    assert status=="operationally_partial" and published_status(status)
    assert construction_status([])=="operationally_complete"
    assert not published_status("incomplete_candidate")


class FreshVerifier(NativeIndependentVerifier):
    def __init__(self):
        self.revision="independent-verifier"
        self.contract="retained-candidate-admission"
        self.request_role,self.result_role="candidate","verification"
        self.policy={"schema":"asterion.retained-candidate-verification/1","currentCanonicalContext":True,
            "currentEvidence":True,"actualNativeTasks":True}
        self.executions=[]
        self.requests=[]
        self.stale_work=None
        def invoke(contract,roles):
            assert contract==self.contract
            request=roles["candidate"]
            self.requests.append(deepcopy(request))
            return {"verification":{"verifier":self.revision,"independent":True,
                "candidateDigest":request["candidateDigest"],"candidateRevision":request["candidateRevision"],
                "candidateSha256":request["candidateSha256"],"currentWorkDigest":self.stale_work or request["currentWorkDigest"],
                "retainedCandidateProtocol":self.policy["schema"],"witnesses":{"visual_profile":{"verdict":"true"}}}}
        self.context=SimpleNamespace(invoke=invoke)

    def _frozen_plan(self,item):
        return {"retainedCandidatePolicy":self.policy}

    def _execute(self,item,prepared,budget,*,plan=None,retained=None):
        self.executions.append((digest(asdict(item)),deepcopy(retained)))
        return {"source":"future-independent-native-execution-instrument"}


def work(revision):
    return WorkItem("CH000001","K01","reconstruction","actual-target",("original",),"target-owner","grant",
        ("visual_profile",),{"namespace":"target-owner","collectionSource":{"revision":revision}},1)


def candidate():
    return {"namespace":"target-owner","revision":"actual-target","object":"native-profile",
        "manifestChunk":"actual-manifest","candidateSha256":"a"*64,"candidateFile":"host-only-selected-file"}


def test_retained_admission_runs_the_current_independent_route_and_hides_paths():
    verifier=FreshVerifier()
    first=verifier.verify_existing(work("revision-one"),candidate(),{"currentCanonical":{"revision":"revision-one"}},Budget(1<<24,1<<24,1<<24))
    second=verifier.verify_existing(work("revision-two"),candidate(),{"currentCanonical":{"revision":"revision-two"}},Budget(1<<24,1<<24,1<<24))
    assert len(verifier.executions)==2
    assert first["candidateDigest"]!=second["candidateDigest"]
    assert first["currentWorkDigest"]!=second["currentWorkDigest"]
    assert all("candidateFile" not in request["retainedNative"] for request in verifier.requests)
    assert verifier.requests[-1]["objective"]==work("revision-two").objective


def test_old_plan_and_stale_current_context_cannot_claim_unchanged():
    verifier=FreshVerifier()
    verifier.policy={}
    with pytest.raises(OwnedFault) as unsupported:
        verifier.verify_existing(work("new"),candidate(),{},Budget(1<<24,1<<24,1<<24))
    assert unsupported.value.code=="unavailable_retained_verifier" and not verifier.executions
    verifier=FreshVerifier()
    verifier.stale_work=digest(asdict(work("old")))
    with pytest.raises(OwnedFault) as stale:
        verifier.verify_existing(work("new"),candidate(),{},Budget(1<<24,1<<24,1<<24))
    assert stale.value.code=="invalid_verifier"
