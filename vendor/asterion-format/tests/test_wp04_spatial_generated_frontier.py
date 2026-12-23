"""Future native verification of generated spatial task frontier separation."""
import unittest

from asterion.knowledge_providers import At, C, Call, G, I, List, Program, R, V
from asterion.owned.spatial_animation_continuation_native import spatial_continuation
from asterion.owned.motion_native import event_schedule_function
import test_knowledge_portable as portable_fixtures


class GeneratedSpatialFrontier(unittest.TestCase):
    _seed = portable_fixtures.PortableKnowledgeTests._seed
    _public = portable_fixtures.PortableKnowledgeTests._public
    setUp = portable_fixtures.PortableKnowledgeTests.setUp
    invoke = portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture = portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_generated_candidate_has_a_recoverable_native_solver_before_any_assessment(self):
        plan = {"extent": [4, 8, 8], "spatial_long_render": {"maximumFrames": 16, "maximumEncodedFrameBytes": 4096},
                "operation": "fixture/long-spatial", "mechanism_identity": "fixture", "request_defaults": {}}
        entries = {name: "fixture/" + name for name in (
            "mechanical_cycle_stage", "mechanical_fluid_stage", "mechanical_step", "spatial_render", "spatial_frame_png",
            "spatial_frames_mov", "spatial_frames_ugoira", "spatial_frames_apng", "spatial_glb")}
        def fn(parameters, body):
            return {"parameters": parameters, "body": body}
        motion = {"periodic":False,"steps":[{"id":"one"},{"id":"two"}]}
        prepared = {"motion":motion,"initial":{"coordinates":[0.],"velocity":[0.]},
                    "collisionGeometry":{"scope":"fixture"},"receiverState":{"scope":"fixture"}}
        definitions = {
            "motion.schedule-events":event_schedule_function("fixture","fixture/spatial_action_schedule"),
            "motion.validate":fn(["scene","motion"],V("motion")),
            "spatial.action.bind-plan":fn(["motion","requirements"],V("motion")),
            "motion.prepare-receiver":fn(["scene","motion","sources"],C(prepared)),
            "motion.prepare-solve":fn(["scene","motion","sources"],C(None)),
             "motion.correction-proposal":fn(["scene","base","sources","search","iteration","eventRequirements","prior"],C(None)),
        }
        stages = spatial_continuation("fixture",plan,entries,definitions,C(None),2)["functions"]
        prefix = "spatialTask."
        names = {*definitions, prefix+"begin-generated-candidate", prefix+"retain-generated-assessment"}
        program = Program(R(result=Call(prefix+"begin-generated-candidate",I("/state"))),{key:stages[key] for key in names})
        initial = {"setup":{"scene":{"id":"fixture"},"motion":motion,"observations":[],"prior":None,"edit":None},
                   "search":None,"candidate":None,"failed":None}
        result = self.invoke(program,{"state":initial},["result"])["result"]
        self.assertIsNone(result["search"])
        self.assertEqual(result["candidate"]["work"]["frames"],[])
        self.assertEqual(result["candidate"]["work"]["planned"]["motion"]["steps"],motion["steps"])
        self.assertEqual(result["candidate"]["work"]["current"],prepared["initial"])


    def test_signed_render_frontier_consumes_one_observed_sequence_before_any_frame_work(self):
        plan = {"extent":[4,8,8],"spatial_long_render":{"maximumFrames":16,"maximumEncodedFrameBytes":4096},
                "operation":"fixture/long-spatial","mechanism_identity":"fixture","request_defaults":{}}
        entries = {name:"fixture/"+name for name in (
            "mechanical_cycle_stage","mechanical_fluid_stage","mechanical_step","spatial_render","spatial_frame_png",
            "spatial_frames_mov","spatial_frames_ugoira","spatial_frames_apng","spatial_glb")}
        def fn(parameters,body):
            return {"parameters":parameters,"body":body}
        current=At(V("requirements"),C(0))
        observation=R(requirements=V("requirements"),bindingDigest=G(current,"/id"),observation=
            R(complete=G(current,"/fixtureComplete"),sequences=List(R(id=G(current,"/id")))))
        functions={
             "spatial.events.observe":fn(["requirements","animated","solved","view","viewport"],observation),
            "spatial.events.complete":fn(["events"],G(V("events"),"/observation/complete")),
        }
        stages=spatial_continuation("fixture",plan,entries,functions,C(None),2)["functions"]
        prefix="spatialTask.advance-event-verification"
        program=Program(R(state=Call(prefix,I("/state"))),{name:stages[name] for name in (
            prefix,"spatialTask.reject-provisional-event-candidate","spatial.events.observe","spatial.events.complete")})
        initial={"eventRequirements":[{"id":"one","fixtureComplete":True},{"id":"two","fixtureComplete":True}],
                 "eventProofs":[],"eventsReady":False,"spatialEvents":None,"frames":[],"animated":{"timeline":{"coordinateProofBinding":{"complete":True}}},"solved":{}}
        first=self.invoke(program,{"state":initial},["state"])["state"]
        self.assertEqual(len(first["eventProofs"]),1)
        self.assertFalse(first["eventsReady"])
        self.assertEqual(first["frames"],[])
        second=self.invoke(program,{"state":first},["state"])["state"]
        self.assertTrue(second["eventsReady"])
        self.assertEqual([row["id"] for row in second["spatialEvents"]["observation"]["sequences"]],["one","two"])
        first["eventRequirements"][1]["fixtureComplete"]=False
        failed=self.invoke(program,{"state":first},["state"])["state"]
        self.assertFalse(failed["eventsReady"])
        self.assertFalse(failed["failed"]["published"])
        self.assertEqual(failed["frames"],[])

        first["retryProposal"]={"schema":"asterion.spatial-generated-proposal-state/2",
            "setup":{"eventRequirements":first["eventRequirements"]},"search":{
                "trace":[{"iteration":0,"converged":True}],
                "current":{"motion":{"periodic":False},"converged":True,"admission":{"accepted":True}}}}
        retry=self.invoke(program,{"state":first},["state"])["state"]
        self.assertEqual(retry["schema"],"asterion.spatial-generated-proposal-state/2")
        self.assertIsNone(retry["failed"])
        self.assertFalse(retry["search"]["current"]["converged"])
        self.assertTrue(retry["search"]["current"]["mechanicalConverged"])
        self.assertEqual(len(retry["search"]["trace"]),1)
        self.assertTrue(retry["search"]["trace"][0]["eventRejected"])
        self.assertEqual(retry["search"]["trace"][0]["independentEventSequence"],1)
