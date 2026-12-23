"""D16 source-only original publication allocation and actual receipt guard."""
from copy import deepcopy
from types import SimpleNamespace

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d16_original_publication import observe_original_publication, validate_original_allocation


@pytest.mark.parametrize("defect",(None,"unrelated-gate","reconstruction","substituted-metric","unrelated-derivative"))
def test_d16_original_cannot_be_filed_under_read_only_or_reconstructed_observations(defect):
    task={"gate":"G11","profile":"K03","constructionMode":"original","observables":["all_sixteen_original"],
          "workedObservations":{"D16":{"original_complete_theme":"all_sixteen_original",
                                      "canonical_publication":"all_sixteen_original"}}}
    if defect=="unrelated-gate":
        task["gate"]="G04"
    elif defect=="reconstruction":
        task["constructionMode"]="reconstruction"
    elif defect=="substituted-metric":
        task["workedObservations"]["D16"]["canonical_publication"]="resume"
    elif defect=="unrelated-derivative":
        task["profile"]="K04"
    if defect:
        with pytest.raises(OwnedFault):
            validate_original_allocation(task)
    else:
        assert validate_original_allocation(task)


@pytest.mark.parametrize("defect",(None,"resumed","historical","not-registered","edited-codec","single-version"))
def test_d16_current_head_original_requires_actual_fresh_registered_publication_and_ordinary_use(defect):
    route={"mode":"original","profile":"K03","finish":"finish","capture":"capture","theme":{"versions":["a","b"]}}
    created={"mode":"original","profile":"K03","namespace":"theme-owner","revision":"1"*64,"sha256":"2"*64,
             "bytes":4096,"requiredClosureDigest":"3"*64,"resumedOwnPublication":False}
    report={"namespace":"theme-owner","revision":"1"*64,"profile":"K03","authority":"authorized-for-observation",
            "ignoredTailBytes":0,"retainedLogicalRevision":False,"signedManifestChunk":"4"*64,
            "committedBytes":4096,"physicalBytes":4096}
    finish={"namespace":"theme-owner","revision":"1"*64,"phase":"complete","published":True,"inspection":"registered"}
    capture={"sha256":"2"*64,"size":4096,"report":report}
    clean={"namespace":"theme-owner","revision":"1"*64,"profile":"K03","sourceSha256":"2"*64,"creatorActive":False,
           "ordinaryReadOnlyOpening":True,"themeObservation":{"mutationPerformed":False,"versions":{
               "a":{"selectors":{"theme.versions":["one","two"]}},"b":{"selectors":{"theme.versions":["one","two"]}}}}}
    if defect=="resumed":
        created["resumedOwnPublication"]=True
    elif defect=="historical":
        report["retainedLogicalRevision"]=True
    elif defect=="not-registered":
        finish["inspection"]="preview"
    elif defect=="edited-codec":
        clean["sourceSha256"]="5"*64
    elif defect=="single-version":
        clean["themeObservation"]["versions"].pop("a")
    outcome=SimpleNamespace(native_state={"steps":{"finish":{"result":finish},"capture":{"result":capture}}})
    budget=Budget(1<<20,1<<20,0)
    if defect:
        with pytest.raises(OwnedFault):
            observe_original_publication(outcome,route,created,clean,budget)
    else:
        actual=observe_original_publication(outcome,route,created,clean,budget)
        assert actual["actualCanonicalNativePublication"] is True
        assert actual["actualOriginalSource"]["signedManifestChunk"]==deepcopy(report["signedManifestChunk"])
        assert actual["sameOriginalLaterStudyEstablished"] is False
