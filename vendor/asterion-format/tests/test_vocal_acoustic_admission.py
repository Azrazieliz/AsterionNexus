"""Compiler authority gate (structural fixture, not speech competence)."""
import copy
import unittest
from asterion.owned.voice_alignment_observer import fitted_acoustic_policy
from asterion.owned.contracts import OwnedFault


class VocalAcousticAdmission(unittest.TestCase):
    def fixture(self):
        roots={"fit":["1"*64],"calibration":["2"*64],"validation":["3"*64,"4"*64]}
        annotations={"fit":["5"*64],"calibration":["6"*64],"validation":["7"*64,"8"*64]}
        metric={"accepted":100,"precisionLower95":0.91}
        model={"policy":"asterion.voice-acoustic-phone-observer/1","qualified":True,
               "claimsCanonicalPronunciation":False,"claimsSpeakerIdentity":False,"minimumPrecision":0.9,
               "roots":roots,"annotationRoots":annotations,"examples":[{"phone":1}],
               "qualificationScope":"every-predeclared-independent-source-cohort","mayAuthorizeNewSignedModel":True,
               "validationCohorts":{"a"*64:{"roots":["3"*64],"metrics":copy.copy(metric)},
                                    "b"*64:{"roots":["4"*64],"metrics":copy.copy(metric)}}}
        value={"model":model,"modelDigest":"c"*64}
        evidence={root for group in [*roots.values(),*annotations.values()] for root in group}
        return value,evidence

    def test_new_signing_requires_each_exact_disjoint_cohort(self):
        value,evidence=self.fixture()
        self.assertIs(fitted_acoustic_policy(value,evidence,{1}),value)
        for mutation in ["absent","failed","mixed","diagnostic"]:
            broken=copy.deepcopy(value);model=broken["model"]
            if mutation=="absent":model.pop("validationCohorts")
            elif mutation=="failed":model["validationCohorts"]["a"*64]["metrics"]["precisionLower95"]=0.89
            elif mutation=="mixed":model["validationCohorts"]["a"*64]["roots"]=["4"*64]
            else:model["mayAuthorizeNewSignedModel"]=False
            with self.assertRaises(OwnedFault):fitted_acoustic_policy(broken,evidence,{1})

    def test_whole_utterance_order_learning_never_asserts_regional_authority(self):
        value,evidence=self.fixture()
        value["model"]["policy"]="asterion.voice-weak-ordered-acoustic-sequence/1"
        value["model"]["observedHeldImprovement"]=True
        value["model"]["contextualSelectedFromCalibration"]=True
        with self.assertRaises(OwnedFault):fitted_acoustic_policy(value,evidence,{1})

    def test_learned_metric_cannot_use_held_validation_as_calibration(self):
        value,evidence=self.fixture();model=value["model"]
        model["roots"]["calibration"].append("9"*64);evidence.add("9"*64)
        model["annotationRoots"]["calibration"].append("0"*64);evidence.add("0"*64)
        model["acousticMetric"]={"policy":"asterion.voice-within-class-acoustic-covariance/1"}
        model["metricSelection"]={"policy":"matched-independent-calibration-coverage/1","usesValidationForSelection":False}
        metric={"accepted":100,"precisionLower95":0.91}
        model["calibrationCohorts"]={"d"*64:{"roots":["2"*64],"metrics":copy.copy(metric)},"e"*64:{"roots":["9"*64],"metrics":copy.copy(metric)}}
        model["matchedBaselineValidation"]={"policy":"matched-held-cohort-acoustic-metric-comparison/1","baseline":"scaled-euclidean",
            "replacesPreviouslySignedObserver":False,"claimsUniversalImprovement":False,"cohorts":copy.deepcopy(model["validationCohorts"])}
        self.assertIs(fitted_acoustic_policy(value,evidence,{1}),value)
        model["metricSelection"]["usesValidationForSelection"]=True
        with self.assertRaises(OwnedFault):fitted_acoustic_policy(value,evidence,{1})
        model["metricSelection"]["usesValidationForSelection"]=False
        model["calibrationCohorts"]["d"*64]["roots"]=["3"*64]
        with self.assertRaises(OwnedFault):fitted_acoustic_policy(value,evidence,{1})

    def test_agreement_extension_requires_matched_coverage_nonregression_and_known_inventory(self):
        value,evidence=self.fixture();model=value["model"]
        model["roots"]["calibration"].append("9"*64);evidence.add("9"*64)
        model["annotationRoots"]["calibration"].append("0"*64);evidence.add("0"*64)
        model["acousticMetric"]={"policy":"asterion.voice-within-class-acoustic-covariance/1"}
        model["metricSelection"]={"policy":"matched-independent-calibration-coverage/1","usesValidationForSelection":False}
        metric={"accepted":100,"precisionLower95":0.91,"correct":95}
        model["calibrationCohorts"]={"d"*64:{"roots":["2"*64],"metrics":copy.copy(metric)},"e"*64:{"roots":["9"*64],"metrics":copy.copy(metric)}}
        for proof in model["validationCohorts"].values():proof["metrics"]["correct"]=97
        model["matchedBaselineValidation"]={"policy":"matched-held-cohort-acoustic-metric-comparison/1","baseline":"scaled-euclidean",
            "replacesPreviouslySignedObserver":False,"claimsUniversalImprovement":False,"cohorts":copy.deepcopy(model["validationCohorts"])}
        model["threshold"]=0.2
        extension={"policy":"asterion.voice-acoustic-calibrated-agreement-coverage/1","requiresBlindGeometryAgreement":True,
            "preservesPreviouslyAcceptedRegions":True,"rules":[{"phone":1,"minimumMargin":0.1}]}
        before=copy.deepcopy(model["validationCohorts"])
        before["a"*64]["metrics"]["correct"]=96
        model["agreementCoverage"]=extension
        model["agreementCoverageComparison"]={"policy":"matched-held-acoustic-coverage-comparison/1","candidate":extension,"candidateAccepted":True,
            "preservesPreviouslyAcceptedRegions":True,"claimsUniversalImprovement":False,"replacesPreviouslySignedObserver":False,
            "candidateCalibration":model["calibrationCohorts"],"candidateValidation":model["validationCohorts"],"previousValidation":before}
        self.assertIs(fitted_acoustic_policy(value,evidence,{1}),value)
        before["b"*64]["metrics"]["correct"]=98
        with self.assertRaises(OwnedFault):fitted_acoustic_policy(value,evidence,{1})
        before["b"*64]["metrics"]["correct"]=97
        extension["rules"][0]["phone"]=15
        with self.assertRaises(OwnedFault):fitted_acoustic_policy(value,evidence,{1})


if __name__=="__main__":unittest.main()
