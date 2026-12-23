"""Future native E04 authored-artwork reach, release and preservation fixtures."""
import unittest

from asterion.knowledge_providers import C, Call, I, L, Program, R, V
from test_artwork_motion_native import reachable_functions
import test_knowledge_portable as portable_fixtures


class AuthoredFreeArtworkMotion(unittest.TestCase):
    _seed=portable_fixtures.PortableKnowledgeTests._seed
    _public=portable_fixtures.PortableKnowledgeTests._public
    setUp=portable_fixtures.PortableKnowledgeTests.setUp
    invoke=portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture=portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_owner_timed_native_role_solves_open_trajectory_without_k06_or_unaffected_edits(self):
        names=("artwork.admit","artwork.free.request","artwork.free.timeline","artwork.solve")
        functions={}
        for name in names:
            functions.update(reachable_functions(name))
        program=Program(L([
            ("basis",Call("artwork.admit",I("/artwork"),I("/source"),C([]))),
            ("actions",Call("artwork.free.request",I("/controls"),C(4))),
            ("timeline",Call("artwork.free.timeline",V("basis"),V("actions"),C(2.),C(4))),
            ("retained",Call("artwork.solve",V("basis"),V("timeline")))],
            R(sampled=V("timeline"),solved=V("retained"))),functions)
        def region(id,role,index,pts):
            return {"id":id,"role":role,"layer":index,"opacity":1.,"anchors":[],"faces":[[0,1,2]],
                "points":[{"position":p,"coordinate":v/2.} for v,p in enumerate(pts)],"evidence":["actual-source-plate"],
                "localFrame":{"basis":[[1.,0.],[0.,1.]],"layout":"columns"},"stateLawUnits":None,"responseUnits":None}
        first=[[0.,0.],[2.,0.],[0.,2.]]
        other=[[4.,0.],[6.,0.],[4.,2.]]
        artwork={"schema":"asterion.artwork-motion/1","regions":[region("garment","ribbon",1,first),region("scene","sky",0,other)],
            "dynamics":None,"contacts":[],"correspondences":[]}
        owner={"id":"move-lower","region":"ribbon","mode":"translate","startFrame":0,"reachFrame":2,"releaseFrame":3,"endFrame":4,
            "reachOffsetPx":[2.,0.],"endOffsetPx":[1.,0.],"opacity":{"atReach":.75,"atEnd":1.}}
        request={"artwork":artwork,"source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,8,8]}},
            "controls":{"nativePlanarActions":[owner]}}
        outcome=self.invoke(program,request,["sampled","solved"])
        sampled,solved=outcome["sampled"],outcome["solved"]
        assert sampled["calls"]==[] and sampled["authoredPlayback"]["actions"][0]["region"]=="garment"
        assert not sampled["authoredPlayback"]["proposedClosedEnd"]
        assert sampled["fields"][0]["samples"][1]["value"]==[1.,0.]
        assert sampled["fields"][0]["samples"][1]["derivative"]==[3.,0.]
        assert sampled["fields"][1]["samples"][2]["value"]==[.75]
        assert solved["converged"] and solved["authoredOpenPath"] and not solved["sourceClosedSeam"]
        assert abs(solved["frames"][4]["points"][0][0]-1.)<1e-10
        assert all(frame["points"][3:]==other for frame in solved["frames"])
        assert solved["authoredGoalObservation"]["maximumConstrainedPixelDifference"]<1e-10

        request["controls"]={"planarActionMode":"translate","planarActionRegion":"garment",
            "planarActionReachX":2.,"planarActionReach":50,"planarActionRelease":75,"planarActionRecovery":"return"}
        via_buttons=self.invoke(program,request,["sampled","solved"])
        assert via_buttons["sampled"]["authoredPlayback"]["proposedClosedEnd"]
        assert via_buttons["solved"]["sourceClosedSeam"]
        assert via_buttons["solved"]["frames"][4]["points"]==first+other


        # A genuine measured attachment remains fixed; its distant point
        # consumes the same owner-authored trajectory through native weights.
        artwork["regions"][0]["anchors"]=[0]
        owner["mode"]="articulate"
        request["controls"]={"nativePlanarActions":[owner]}
        anchored=self.invoke(program,request,["sampled","solved"])["solved"]
        assert anchored["converged"] and anchored["frames"][1]["points"][0]==first[0]
        assert abs(anchored["frames"][1]["points"][2][0]-1.)<1e-10
        owner["mode"]="translate"
        with self.assertRaisesRegex(Exception,"timing-target-and-articulation-envelope"):
            self.invoke(program,request,["sampled","solved"])

        owner.update(mode="hinge",reachOffsetPx=[0.,0.],endOffsetPx=[0.,0.],reachAngleDegrees=90.,endAngleDegrees=45.)
        rotated=self.invoke(program,request,["sampled","solved"])
        shape=rotated["solved"]
        assert shape["converged"] and shape["authoredOpenPath"]
        witness=shape["authoredHingeObservation"]
        assert witness["passed"] and witness["hinges"][0]["maximumNormalizedSampleResidual"]<1e-8
        mid=shape["frames"][1]
        assert mid["points"][0]==first[0]
        r=2.**.5
        assert abs(mid["points"][1][0]-r)<1e-8 and abs(mid["points"][1][1]-r)<1e-8
        rate=135.*0.017453292519943295
        assert abs(mid["velocity"][2]+rate*r)<1e-8 and abs(mid["velocity"][3]-rate*r)<1e-8
        assert mid["points"][3:]==other
