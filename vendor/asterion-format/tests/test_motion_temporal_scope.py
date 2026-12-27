"""K06 source fixtures: one source cycle and non-repeating native mechanisms."""
import unittest
import uuid
from copy import deepcopy
from asterion.knowledge_providers import Assembly,KnowledgeProvider,C,V,G,A,List, ordinary_contract,validate_native_candidate
from asterion.knowledge_motion_temporal import validate_temporal_driver,validate_context_timeline
from asterion.owned.creator import WorkItem
from asterion.owned.contracts import Budget


def motion_driver(basis,**fields):
    return {"basis":basis,"target":"native-role","frame":"test-local","units":"m","effect":"displacement","representation":"native-3d",**fields}


class MotionTemporalScope(unittest.TestCase):
    def make(self,drivers,*,cyclic=False):
        ns=str(uuid.uuid4())
        item=WorkItem("authored-motion-fixture","K06","original",None,(),ns,"fixture-grant",
            ("profile_valid",),{"export_policy":{},"maximum_input_bytes":32<<20},7)
        assembly=Assembly(item,Budget(128<<20,500_000_000,128<<20),ns)
        motion={"identity":{"title":"Authored temporal fixture"},"drivers":drivers,"loops":["source"] if cyclic else [],
            "sequences":[] if cyclic else ["source"],"interactions":{},"variation":{},"retargeting":{},"closure":{}}
        descriptor={"native":{"title":"Actual mathematical frame fixture","width":16,"height":16,
            "paths":[{"id":"line","points":[[1.,2.],[14.,2.]],"strokeColor":[0.,0.,0.,1.],"width":1.}]}}
        KnowledgeProvider("K06",None)._motion(assembly,motion,{"source":descriptor},item,[],None,assembly.budget)
        return assembly,motion

    def test_one_cycle_is_independent_and_not_forced_to_have_another(self):
        driver=motion_driver("harmonic",period=[1,1],offset=[0.],harmonics=[{"order":1,"sin":[1.],"cos":[0.]}],closureTolerance=1e-8)
        assembly,motion=self.make({"one":driver},cyclic=True)
        self.assertEqual(len(motion["loopObjects"]),1)
        self.assertIn("motion.evaluate",assembly.exports)
        self.assertIn("motion.sample-timeline",assembly.exports)
        self.assertIn("motion.timeline-study-task",assembly.exports)
        self.assertFalse(assembly.dependencies)

    def test_finite_trajectory_never_requires_period_or_second_example(self):
        driver=motion_driver("finite-hermite",segments=[{"start":0.,"end":2.,"first":[0.],"last":[1.],"firstVelocity":[0.],"lastVelocity":[0.]}])
        assembly,motion=self.make({"finite":driver})
        self.assertEqual(motion["drivers"]["finite"]["interval"],[0.,2.])
        self.assertNotIn("period",motion["drivers"]["finite"])
        self.assertNotIn("motion.compose",assembly.exports)
        self.assertIn("motion.remap-fields",assembly.exports)
        self.assertIn("motion.timeline-study-task",assembly.exports)
        self.assertTrue(assembly.content["motion.temporal.studies"])

    def test_responsive_motion_has_direct_native_state_law_and_coupling(self):
        a=motion_driver("responsive-state",response={"initial":[0.],"rate":List(G(V("context"),"/wind"))})
        b=motion_driver("responsive-state",response={"initial":[1.],"rate":List(G(V("drivers"),"/a/0"))})
        assembly,motion=self.make({"a":a,"b":b})
        self.assertIn("motion.respond",assembly.exports)
        self.assertIn("motion.response-study-task",assembly.exports)
        self.assertNotIn("motion.compose",assembly.exports)
        self.assertFalse(assembly.dependencies)

    def test_authored_context_events_keep_exact_physical_times_and_receiver_separate(self):
        motion={"contextTimeline":{"schema":"asterion.motion-context-timeline/1","events":[
            {"time":0.3,"context":{"wind":-0.1}},{"time":0.625,"context":{"wind":0.4}}]}}
        original=deepcopy(motion);validate_context_timeline(motion)
        self.assertEqual(motion,original)
        motion["contextTimeline"]["events"][1]["time"]=0.3
        with self.assertRaises(Exception):validate_context_timeline(motion)
        motion=deepcopy(original);motion["contextTimeline"]["events"][0]["context"]["rig"]={}
        with self.assertRaises(Exception):validate_context_timeline(motion)

    def test_exact_finite_discrete_transition_not_silently_smoothed(self):
        d=validate_temporal_driver(motion_driver("finite-linear",segments=[
          {"start":0.,"end":1.,"first":[0.],"last":[1.]},{"start":1.,"end":2.,"first":[4.],"last":[5.]}]))
        self.assertEqual(d["discontinuities"][0]["left"],[1.])
        self.assertEqual(d["discontinuities"][0]["right"],[4.])

    def test_native_candidate_accepts_one_finite_example(self):
        from types import SimpleNamespace
        driver=motion_driver("finite-linear",segments=[{"start":0.,"end":1.,"first":[0.],"last":[2.]}])
        request={"derivative":"K06","identity":"fixture","evidence":[],"mode":"original"}
        candidate={"derivative":"K06","knowledge":{"identity":{"title":"Fixture"},"drivers":{"finite":driver},"sequences":["source"]}}
        result=validate_native_candidate(request,candidate,SimpleNamespace(budget=Budget(128<<20,500_000_000,128<<20)))
        self.assertTrue(result["complete"],result)


if __name__=="__main__":
    unittest.main()
