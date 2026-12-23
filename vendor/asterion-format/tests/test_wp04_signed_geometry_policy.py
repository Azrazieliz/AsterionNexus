"""Future source qualification for the actual K01/E03 authority builders."""
import unittest
from copy import deepcopy

from asterion.knowledge_character_membership import prepare_membership
from asterion.owned.geometry_skin_native import skin_policy


def governed_pairs():
    def handle(name):
        return {"namespace":"evidence","revision":"immutable-v1","object":"evidence:"+name}
    def digest(value):
        return f"{value:064x}"
    roots=set()
    pairs=[]
    for i, role in enumerate(("fit","fit","heldout")):
        root=f"paired-{i}"
        roots.add(root)
        pair={"evidenceRoot":root,"partition":role,"witness":handle(root)}
        for j, member in enumerate(("bare","equipped")):
            source=f"depth-{root}-{member}"
            capture=f"capture-{root}-{member}"
            roots.update((source,capture))
            pair[member]={"sourceRoot":source,"captureRoot":capture,"sha256":digest(100+2*i+j),
                "encodedBytes":1,"handle":handle(source)}
        pairs.append(pair)
    raw={"schema":"asterion.character-controlled-body-equipment-policy/1","component":"body",
        "registeredPoseSha256":digest(1),"bareConfigurationSha256":digest(2),"equippedConfigurationSha256":digest(3),
        "maximumPixelsPerPair":3,"maximumAggregatePairPixels":20,"maximumAggregateEncodedBytes":12,
        "maximumRegions":8,"maximumRowsPerTraceBand":4,"coverageSubdivisions":2,"minimumSamplesPerCell":1,
        "minimumFitPairs":1,"minimumHeldoutPairs":1,"maximumPixelLocalizationError":0.01,
        "maximumShellDepthMismatchMetres":0.01,"maximumFirstHitDepthIntervalMetres":0.01,
        "maximumSameSurfaceSeparationMetres":0.01,"minimumEquipmentDepthDifferenceMetres":0.02,
        "allowComplementaryIndependentPairCoverage":True,"pairs":pairs,
        "bareCounterpart":{"schema":"asterion.character-measured-bare-counterpart-policy/1",
            "primaryFitPair":"paired-0","alternateFitPairs":["paired-1"],"maximumSupplementalPatchComparisons":32,
            "maximumSupplementalTrianglePairs":256,"minimumSupplementalSeparationMetres":0.01,
            "exactPartialSupport":True,"maximumExactPlanarOverlaySteps":128,"maximumExactPlanarProjectionErrorMetres":1e-8,
            "crossViewNearSupport":{"maximumMetricVertexDifferenceMetres":0.001,"maximumPatchPairs":8,
                "maximumVertexPairs":64,"allowBoundedSeamRebind":True},
            "sampleStridePixels":2,"maximumWitnessRaysPerView":8,"maximumCandidateVertices":8,
            "maximumCandidateFaces":8,"maximumIntersectionPairs":64,"minimumFitPixelsPerFace":1,
            "minimumHeldoutPixelsPerFace":1,"minimumHeldoutPairs":1,"maximumCellAxialSpanMetres":0.1,
            "maximumEdgeMetres":0.5,"maximumVertexUncertaintyMetres":0.01,"maximumFirstHitDisagreementMetres":0.01}}
    return raw,roots


class SignedGeometryPolicy(unittest.TestCase):
    def test_character_builder_carries_all_opt_in_native_grants(self):
        raw,roots=governed_pairs()
        character={"identity":{"canonicalForm":"body-test"}}
        compiled,*_=prepare_membership(raw,character,roots,set(),{})
        self.assertTrue(compiled["allowComplementaryIndependentPairCoverage"])
        chart=compiled["bareCounterpart"]
        self.assertTrue(chart["exactPartialSupport"])
        self.assertEqual(chart["maximumExactPlanarOverlaySteps"],128)
        self.assertEqual(chart["maximumExactPlanarProjectionErrorMetres"],1e-8)
        self.assertTrue(chart["crossViewNearSupport"]["allowBoundedSeamRebind"])
        altered=deepcopy(raw)
        altered["bareCounterpart"]["maximumExactPlanarOverlaySteps"]=257
        with self.assertRaisesRegex(Exception,"proof grant"):
            prepare_membership(altered,character,roots,set(),{})
        altered=deepcopy(raw)
        altered["allowComplementaryIndependentPairCoverage"]=False
        with self.assertRaisesRegex(Exception,"pair support"):
            prepare_membership(altered,character,roots,set(),{})

    def test_e03_builder_retains_directed_decoded_cap_proof_profile(self):
        value={key:32 for key in ("maximumVertices","maximumFaces","maximumJoints","maximumInfluences",
            "maximumComponents","maximumPoses","maximumIterations","maximumPairChecks","maximumPolarIterations")}
        value.update({key:1e-6 for key in ("minimumEdgeLength","minimumDoubleArea","minimumScale","weightTolerance",
            "quaternionTolerance","matrixTolerance","inverseTolerance","polarTolerance","solverTolerance")})
        value.update(maximumScale=10.0,minimumEdgeRatio=0.5,maximumEdgeRatio=2.0,minimumAreaRatio=0.5,
            maximumAreaRatio=2.0,maximumDualLinearDifference=0.0)
        value["continuousCapPoseChecks"]={"schema":"asterion.native-decoded-cap-directed-trs-path-proof/1",
            "maximumIntervalCells":128,"maximumPairIntervalCells":512,"maximumSubdivisionDepth":12,"maximumSweptPairs":32}
        self.assertEqual(skin_policy(value)["continuousCapPoseChecks"],value["continuousCapPoseChecks"])
        from asterion.owned.geometry_skin_native import skin_schema,articulation_slot
        from asterion.knowledge_motion_samples import sample_contract
        limits={"label_bytes":32,"joints":4,"vertices":32,"components":8}
        fields=skin_schema({"properties":{},"required":[]},value,limits)["properties"]["rigConstruction"]["properties"]
        proposed=fields["poses"]["items"]["properties"]
        self.assertEqual(proposed["partition"],{"const":"generated-stress"})
        self.assertEqual(proposed["independent"],{"const":False})
        self.assertEqual(proposed["evidence"]["maxItems"],0)
        self.assertEqual(articulation_slot()["requiredContract"],sample_contract())
        value["continuousCapPoseChecks"]["maximumSweptPairs"]=33
        with self.assertRaisesRegex(Exception,"pair admission"):
            skin_policy(value)
