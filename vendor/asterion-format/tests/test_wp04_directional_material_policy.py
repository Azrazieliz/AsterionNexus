"""Future source qualification for E03 production angular calibration enrollment."""
from copy import deepcopy
import unittest

from asterion.owned.contracts import OwnedFault
from asterion.owned.geometry_poisson_native import poisson_policy


def authored_depth_policy():
    value={key:64 for key in (
        "maximumSources","maximumDepthPixels","maximumSamples","maximumComponents","maximumCells","maximumNodes",
        "maximumTetrahedra","maximumNonzeros","maximumStencil","maximumVertices","maximumFaces","maximumPairChecks",
        "maximumSupportLeaves","maximumFreeCells","maximumDepth","maximumBalancePasses","maximumIterations","maximumLevels",
        "smoothingSweeps","coarseSweeps","maximumLabelBytes","holdoutStride","minimumFittingSamples")}
    value.update({key:.001 for key in (
        "screeningWeight","normalSupportScale","resolutionSigmaScale","normalFieldScale","relativeResidualTolerance",
        "absoluteResidualTolerance","maximumFitPotentialRms","maximumHeldoutPotentialRms","minimumConfidence","minimumFacingCosine",
        "maximumRelativeDepthJump","minimumPositiveDepth","minimumDoubleArea","cameraRankTolerance","barycentricTolerance",
        "freeSpaceSigmaMargin","maximumNormalizedSigma","minimumIsovalueSeparation","minimumComponentVolume")})
    value.update(isovalue=.5,maximumDepth=8,minimumDepth=1,minimumHeldoutSamples=4, requireExplicitDepthPartition=True,
        maximumClosedHeldoutFirstHitSigma=3.,maximumHeldoutReflectanceResidualSigma=2.5)
    value["directionalGloss"]={"schema":"asterion.e03-ordinary-dielectric-gloss-acquisition/1",
        "maximumRetainedAngularSamples":32,"maximumFitIntervals":50000,"minimumDepthMatchedPixelsPerView":4,
        "minimumFitIlluminationViews":2,"maximumRadianceResidualSigma":3.,"maximumCompatibleRoughnessWidth":0.015,
        "fitIntervalResolution":0.00001,"minimumFitHalfAngleCosineSpan":0.08,"minimumInteriorBarycentricWeight":0.04,
        "minimumHeldoutLightDirectionCosineDeficit":0.01,
        "fitDielectricIor":{"minimum":1.2,"maximum":2.2,"maximumCompatibleWidth":0.04}}
    return value


class DirectionalMaterialPolicy(unittest.TestCase):
    def test_actual_e03_provider_admits_and_pins_angular_reconstruction_policy(self):
        raw=authored_depth_policy()
        delivered=poisson_policy(raw)
        self.assertEqual(delivered["directionalGloss"],raw["directionalGloss"])
        raw["directionalGloss"]["fitDielectricIor"]["minimum"]=0.9
        self.assertEqual(delivered["directionalGloss"]["fitDielectricIor"]["minimum"],1.2)

    def test_independent_lamp_evidence_and_optical_identification_are_mandatory(self):
        raw=authored_depth_policy()
        sample=deepcopy(raw)
        del sample["maximumHeldoutReflectanceResidualSigma"]
        with self.assertRaisesRegex(OwnedFault,"independently fitted diffuse"):
            poisson_policy(sample)
        sample=deepcopy(raw)
        sample["maximumSources"]=4
        with self.assertRaisesRegex(OwnedFault,"independent lamp conditions"):
            poisson_policy(sample)
        sample=deepcopy(raw)
        sample["directionalGloss"]["fitDielectricIor"]["maximumCompatibleWidth"]=4.
        with self.assertRaisesRegex(OwnedFault,"dielectric-index domain"):
            poisson_policy(sample)
