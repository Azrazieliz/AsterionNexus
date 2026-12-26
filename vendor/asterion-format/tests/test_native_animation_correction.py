"""Future native acceptance for exact E04 channel/clock/region compositing."""
import unittest

from asterion.knowledge_providers import Call, I, Program, R
from test_knowledge_portable import PortableKnowledgeTests


class NativeAnimationCorrection(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    write_fixture = PortableKnowledgeTests.write_fixture
    invoke = PortableKnowledgeTests.invoke

    def test_only_selected_time_and_pixel_change_in_every_channel(self):
        shape = [1, 2, 3, 1, 3]
        original = list(range(18))
        proposal = [100 + x for x in original]
        inputs = {"proposed":{"shape":shape,"values":proposal}, "previous":{"shape":shape,"values":original},
            "firstFrame":1,"lastFrameExclusive":2,
            "region":{"shape":[1,3],"values":[False,True,True]},
            "earlierEditable":[True,True,False], "currentEditable":None, "protection":None}
        program = Program(R(result={"op":"media.splice-animation","request":I()}))
        outcome = self.invoke(program,inputs,["result"],nullable=("currentEditable","protection"))["result"]
        expected = list(original)
        for index in (4, 13):
            expected[index] = proposal[index]
        self.assertEqual(outcome, {"media":{"shape":shape, "values":expected}, "editable":[True,True,False]})

    def test_explicit_repeat_does_not_substitute_for_observed_closure(self):
        from asterion.owned.animation_exports import playback_functions
        program = Program(R(playback=Call("animation.loop",I("/choice"),I("/closed"))),playback_functions())
        def play(choice, closed):
            return self.invoke(program,{"choice":choice,"closed":closed},["playback"])["playback"]["repeat"]
        self.assertFalse(play("auto",False))
        self.assertTrue(play("auto",True))
        self.assertFalse(play("once",True))
        with self.assertRaisesRegex(Exception,"explicit-loop-requires-observed-native-closure"):
            play("repeat",False)

    def test_protected_spatial_interval_keeps_its_verified_conventional_exports(self):
        from asterion.owned.animation_exports import admitted_additional_spatial_formats

        program=Program(R(formats=admitted_additional_spatial_formats(I("/request"),I("/prior"))))
        def formats(request,prior):
            return self.invoke(program,{"request":request,"prior":prior},["formats"],nullable=("prior",))["formats"]

        prior={"exportFormat":"apng","additionalConventionalEncodings":[
            {"format":"mov","mime":"video/quicktime","sha256":"1"*64},
            {"format":"ugoira","mime":"application/zip","sha256":"2"*64}]}
        self.assertEqual(formats({"outputFormat":"apng"},prior),["mov","ugoira"])
        self.assertEqual(formats({"outputFormat":"apng","additionalOutputFormats":[]},prior),["mov","ugoira"])
        self.assertEqual(formats({"outputFormat":"apng","additionalOutputFormats":["mov","ugoira"]},prior),["mov","ugoira"])
        self.assertEqual(formats({"outputFormat":"apng","additionalOutputFormats":["gif"]},None),["gif"])
        for request in ({"outputFormat":"gif"},{"outputFormat":"apng","additionalOutputFormats":["mov"]}):
            with self.assertRaisesRegex(Exception,"original-conventional-export-bundle"):
                formats(request,prior)
        prior["additionalConventionalEncodings"][1]["mime"]="image/apng"
        with self.assertRaisesRegex(Exception,"original-conventional-export-bundle"):
            formats({"outputFormat":"apng"},prior)

    def test_protected_spatial_clock_cannot_be_changed_by_a_new_interval_candidate(self):
        from asterion.owned.motion_native import protected_spatial_clock_function

        selector=protected_spatial_clock_function()
        program=Program(R(clock=Call("motion.protected-edit-clock",I("/prior"),I("/duration"),I("/policy"))),
            {"motion.protected-edit-clock":selector})
        def clock(prior,duration,policy):
            return self.invoke(program,{"prior":prior,"duration":duration,"policy":policy},["clock"],nullable=("prior","duration"))["clock"]

        previous={"mechanicalPlan":{"duration":{"numerator":6,"denominator":1},"periodic":True}}
        expected={"duration":{"numerator":6,"denominator":1},"policy":"periodic"}
        self.assertEqual(clock(previous,None,"native"),expected)
        self.assertEqual(clock(previous,6.0,"periodic"),expected)
        self.assertEqual(clock(None,5,"finite"),{"duration":5,"policy":"finite"})
        for duration,policy in ((5,"native"),(6,"finite")):
            with self.assertRaisesRegex(Exception,"original-clock-and-periodicity"):
                clock(previous,duration,policy)

    def test_motion_bound_appearance_is_observed_without_splicing_after_verification(self):
        shape=[1,1,2,1,2]
        request={"proposed":{"shape":shape,"values":[0,0,9,0]}, "previous":{"shape":shape,"values":[0,0,0,0]},
            "firstFrame":1,"lastFrameExclusive":2,"observeOnly":True,
            "region":{"shape":[1,2],"values":[True,False]}, "earlierEditable":None,"currentEditable":None,"protection":None}
        program=Program(R(result={"op":"media.splice-animation","request":I()}))
        self.assertEqual(self.invoke(program,request,["result"],nullable=("earlierEditable","currentEditable","protection"))["result"]["media"],request["proposed"])
        request["proposed"]["values"][0]=9
        with self.assertRaisesRegex(Exception,"Motion-bound appearance proposal changes protected"):
            self.invoke(program,request,["result"],nullable=("earlierEditable","currentEditable","protection"))

    def test_short_standalone_protection_is_retained_and_missing_history_fails_closed(self):
        from asterion.owned.animation_correction_native import animation_correction_functions
        functions=animation_correction_functions("authored-short-correction",{"operation":"produce/short","extent":[2,1,2]})
        mask_program=Program(R(editable=Call("animation.short-permissions",I("/nativeEditable"),I("/protection"))),functions)
        provenance={"kind":"standalone"}
        shape=[1,1,2,1,2]
        request={"proposed":{"shape":shape,"values":[1,1,1,1]},
            "durations":[{"numerator":1,"denominator":1}]*2,"edit":{"firstFrame":0,"lastFrameExclusive":2,
                "region":{"shape":[1,2],"values":[True,True]}},"nativeEditable":None,
            "protection":{"shape":[1,2],"values":[False,True]},"currentProtection":None,
            "authority":provenance,"prior":{"schema":"asterion.native-animation-state/1","operation":"produce/short",
                "motionBound":False,"motionSignature":None,"sourceBinding":provenance,
                "media":{"shape":shape,"values":[0,0,0,0]}}}
        request["prior"]["durations"]=request["durations"]
        request["edit"]["source"]={"namespace":"authored-short-correction","revision":"previous","object":"prior"}
        request["prior"]["editable"]=self.invoke(mask_program,request,["editable"],nullable=("nativeEditable","currentProtection"))["editable"]
        self.assertEqual(request["prior"]["editable"],[True,False])
        correct=Program(R(result=Call("animation.correct",I("/proposed"),I("/durations"),I("/edit"),I("/nativeEditable"),
            I("/currentProtection"),I("/nativeEditable"),I("/nativeEditable"),I("/prior"),I("/authority"))),functions)
        result=self.invoke(correct,request,["result"],nullable=("nativeEditable","currentProtection"))["result"]
        self.assertEqual(result["media"]["values"],[1,0,1,0])
        self.assertEqual(result["editable"],[True,False])
        request["prior"]["sourceBinding"]={"kind":"original-artwork","sha256":"a"*64}
        with self.assertRaisesRegex(Exception,"compatible-independent-native-presentation-and-exact-clock"):
            self.invoke(correct,request,["result"],nullable=("nativeEditable","currentProtection"))
        request["prior"]["sourceBinding"]=provenance
        del request["prior"]["editable"]
        with self.assertRaisesRegex(Exception,"lacks the signed prior editable domain"):
            self.invoke(correct,request,["result"],nullable=("nativeEditable","currentProtection"))
