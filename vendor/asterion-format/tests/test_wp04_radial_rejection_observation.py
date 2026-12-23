"""Future D09 exact-operation acceptance counterexamples; no native execution here."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.wp04_radial_rejection_observation import observe_d09_radial_rejection


@pytest.mark.parametrize("method",("nativeInvoke","derivativeTask"))
@pytest.mark.parametrize("defect",(None,"not-native","unrelated-edit","incorrect-measurement","foreign-revision",
                                   "accepted-not-native","accepted-foreign-revision","accepted-result-substitution"))
def test_d09_rejection_executes_only_the_original_frozen_bore_intervention(defect,method):
    accepted={"method":method,"operation":"actual-surface-construct",
              "inputs":{"parameters":{"plate":.24,"bore":.014,"shaft":.01,"minimum":.003}}}
    rejected=deepcopy(accepted)
    rejected["inputs"]["parameters"]["bore"]=.012
    if defect=="unrelated-edit":
        rejected["inputs"]["parameters"]["plate"]=.31
    accepted_result={"result":{"geometry":"actual-accepted-bracket"}}
    accepted_received=accepted_result if defect!="accepted-result-substitution" else {"result":{"geometry":"unrelated-bracket"}}
    execution={"files":{"surface":{"namespace":"source","revision":"exact","profile":"E03"}},"steps":{
        "construct":{"observation":{"operation":method,"nativeRequestMethod":method,
            "nativeOperation":"actual-surface-construct","actualNativeDispatch":defect!="accepted-not-native",
            "sourceNamespace":"source","sourceRevision":"wrong" if defect=="accepted-foreign-revision" else "exact",
            "requestDigest":digest(accepted),"resultDigest":digest(accepted_result)},"result":accepted_received},
        "adverse":{"observation":{"actualNativeDispatch":defect!="not-native","nativeRequestMethod":method,
            "expectedFailureObserved":True,"actualCode":"E_EVIDENCE","requestDigest":digest(rejected),
            "sourceNamespace":"source","sourceRevision":"wrong" if defect=="foreign-revision" else "exact"},
            "result":{"actualError":"E_EVIDENCE","message":"radial clearance is not established by the actual component surfaces"}}}}
    truth={"acceptedRequest":accepted,"probedRadiusPointer":"/inputs/parameters/bore",
           "fixedShaftRadiusPointer":"/inputs/parameters/shaft","fixedClearancePointer":"/inputs/parameters/minimum",
           "maximumRequestBytes":2048}
    if defect=="incorrect-measurement":
        truth["fixedShaftRadiusPointer"]="/inputs/parameters/plate"
    grant=Budget(1<<20,500_000,0)
    if defect is None:
        observation=observe_d09_radial_rejection(execution,truth,grant)
        assert observation["actualRejectedBeforeExport"] is True
        assert observation["actualAcceptedResultSha256"]==digest(accepted_result)
    else:
        with pytest.raises(OwnedFault):
            observe_d09_radial_rejection(execution,truth,grant)
