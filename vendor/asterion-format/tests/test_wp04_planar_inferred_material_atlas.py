"""Future E04 validated-view atlas and overlap accounting fixtures."""
import unittest

from asterion.owned.animation_material_atlas import assemble_inferred_atlas, validate_atlas_policy
from asterion.owned.contracts import Budget, OwnedFault


class PlanarInferredMaterialAtlas(unittest.TestCase):
    def setUp(self):
        self.budget=Budget(1<<20,1<<20,1<<20)
        self.policy=validate_atlas_policy({"schema":"asterion.native-inferred-material-atlas-policy/1",
            "maximumViewsPerMaterial":4,"maximumAtlasSamples":512,
            "minimumAgreeingOverlapTexels":4,"maximumPremultipliedDifference":0.05})

    def tile(self,id,root,rect):
        plane=rect[2]*rect[3]
        return {"chartId":id,"artworkSha256":"a"*64,"region":"inner-ribbon","originalOccluder":"cover",
            "sourceRect":rect,"channels":4,"values":[0.25]*plane+[0.5]*plane+[-0.5]*plane+[1.]*plane,
            "support":[True]*plane,"pins":{"capture":{"evidenceRoot":root,"mediaSha256":root*64,"revision":"original"}},
            "observedCoverage":1.,"maximumHeldOutDifference":0.01,"sourceTransform":{"method":"fixture"}}

    def test_complementary_coverage_keeps_conflicting_color_unresolved(self):
        left=self.tile("left","b",[0,0,3,3])
        right=self.tile("right","c",[1,0,4,3])
        # x=2, y=1 is the one conflicting original material observation.
        right["values"][5]=1.
        (atlas,)=assemble_inferred_atlas([right,left],self.policy,self.budget)
        assert atlas["sourceRect"]==[0,0,5,3]
        assert atlas["sourceViewIds"]==["left","right"]
        assert atlas["membership"][:5]==[1,3,3,2,2]
        assert atlas["membership"][7]==0 and not atlas["support"][7]
        assert atlas["support"][6] and atlas["support"][8]
        assert atlas["sourceTransform"]["acceptedOverlap"]==[{"views":["left","right"],"agreeingTexels":5}]
        assert atlas["conflictingTexels"]==1 and atlas["observedCoverage"]==14/15
        assert set(atlas["pins"])=={"left:capture","right:capture"}
        assert self.budget.reservations==15*6*40

    def test_collinear_overlap_aliases_and_exhaustion_cannot_make_a_false_atlas(self):
        left=self.tile("left","b",[0,0,3,5])
        collinear=self.tile("other","c",[2,0,3,5])
        assert assemble_inferred_atlas([left,collinear],self.policy,self.budget)==[left,collinear]
        alias=self.tile("same-bytes","b",[0,0,4,5])
        assert assemble_inferred_atlas([left,alias],self.policy,self.budget)==[left,alias]
        checked=self.tile("checked","d",[0,0,4,5])
        with self.assertRaises(OwnedFault):
            assemble_inferred_atlas([left,alias,checked],self.policy,self.budget)
        with self.assertRaises(OwnedFault):
            assemble_inferred_atlas([left,checked],{**self.policy,"maximumAtlasSamples":24},self.budget)
        assert self.budget.reservations==0
