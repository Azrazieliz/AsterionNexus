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


if __name__=="__main__":unittest.main()
