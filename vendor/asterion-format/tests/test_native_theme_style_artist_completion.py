"""Actual signed-host regression for independent native acquisition mechanisms.

Synthetic numeric relationships and acoustic package descriptors are only
test fixtures; they are not user content or artistic quality acceptance.
"""
import os
from pathlib import Path
import tempfile
import unittest
import uuid
from asterion.knowledge_providers import Assembly, C,V,I,L,R,Call,Program,ordinary_contract
from asterion.owned.creator import WorkItem
from asterion.owned.contracts import Budget
from asterion.native_host import NativeLibrary
from asterion.owned.knowledge_reconstruction_native import compile_reconstruction,reconstruction_contract
from asterion.knowledge_theme_native_fit import theme_relation_contract
from asterion.knowledge_style_fitted_program import style_prediction_functions,style_prediction_contract
from asterion.owned.artist_reconstruction_profile import artist_voice_setup


class NativeCompletion(unittest.TestCase):
    def setUp(self):
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.namespace=str(uuid.uuid4());self.key=self.root/"fixture-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}
        self.limits={"work":10_000_000_000,"read_bytes":1<<30,"output_bytes":1<<30,"memory_bytes":1<<30,
            "depth":128,"branches":1_000_000}

    def invoke(self,program,inputs,contract):
        item=WorkItem("authored-native-equations","K07","original",None,(),self.namespace,"authored-regression",
            ("native-equations",),{"export_policy":{},"maximum_input_bytes":64<<20},7)
        assembly=Assembly(item,Budget(1<<30,10_000_000_000,1<<30),self.namespace)
        assembly.program("fit",program,contract)
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},
            "data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        exports={**native["exports"],"asterion.profile":{"object":profile,
            "contract":ordinary_contract("regression","profile",[],["native"]),"policy":{},
            "closureRoots":[{"table":"objects","id":profile}]}}
        self.library.construct({"construct":True,"edit":True,"budget":self.limits,"path":str(path),"namespace":self.namespace,
            "profile":"K07","signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":exports,"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True,budget=self.limits) as session:
            return session.request({"method":"nativeInvoke","operation":"fit","inputs":inputs})["result"]

    def source(self,name,partition,context,x):
        return {"root":name,"groups":[name],"epistemic":"retained-signed-native-source","source":{"revision":"authored-fixture"},
            "native":{"reconstructionEvidence":{"schema":"asterion.native-reconstruction-evidence/1","derivative":"K03",
            "observations":[{"id":name,"sourceWork":name,"sourceRoots":[name],"partition":partition,"system":"arrangement",
                "kind":"spatial","relation":"relative-position","valueType":"number","measure":"horizontal-displacement",
                "context":{"circumstance":context},"participants":[{"role":"a","bounds":[.1,.2,.3,.4]},
                    {"role":"b","bounds":[x,.2,x+.2,.4]}]}]}}}

    def test_theme_fits_actual_distinct_contexts_and_checks_independent_relation(self):
        policy={"maximumSources":16,"maximumObservations":128,"maximumSystems":16}
        sources=[self.source("fit-a","fit","quiet",.4),self.source("held-a","selection","quiet",.4),
                 self.source("fit-b","fit","celebration",.6),self.source("held-b","selection","celebration",.65)]
        program=compile_reconstruction(self.namespace,{"derivative":"K03","reconstruction_policy":policy}, {})
        result=self.invoke(program,{"evidence":sources,"objective":{},"seed":5,"revision":"fixture"},reconstruction_contract("K03"))
        fit=result["fittedKnowledge"]["arrangement"]
        self.assertFalse(fit["independentlyAccepted"])
        groups={row["context"]["circumstance"]:row for row in fit["value"]["contexts"]}
        self.assertAlmostEqual(groups["quiet"]["fitting"]["continuous"]["mean"],.3)
        self.assertAlmostEqual(groups["celebration"]["fitting"]["continuous"]["mean"],.5)
        self.assertTrue(groups["quiet"]["independentAgreement"])
        self.assertFalse(groups["celebration"]["independentAgreement"])
        query=self.invoke(fit["program"],{"context":{"circumstance":"quiet"}},fit["contract"])
        self.assertEqual(query["state"],"observed-context")
        self.assertAlmostEqual(query["estimates"][0]["fitting"]["continuous"]["mean"],.3)
        unknown=self.invoke(fit["program"],{"context":{"circumstance":"other"}},fit["contract"])
        self.assertEqual(unknown["state"],"unseen-context")
        self.assertEqual(unknown["estimates"],[])

    def test_style_predictor_executes_fitted_geometry_and_stroke_laws(self):
        model={"kind":"morphometry","roles":["contour"],"scope":{"sourceWorks":["fixture"]},
            "value":{"coefficients":[[1.,2.,0.],[0.,0.,3.]]}}
        generator=Program(R(program=Call("style.predict.program",C(model))),style_prediction_functions({"strokeDegree":2}))
        compiled=self.invoke(generator,{},ordinary_contract("style","compile-regression",[],["program"]))["program"]
        inputs={"role":"contour","features":[3.,4.],"arclength":None,"scale":None,"curvature":None,"depth":None,"band":None}
        result=self.invoke(compiled,inputs,style_prediction_contract())
        self.assertEqual(result["prediction"],[7.,12.])
        inputs["role"]="unseen"
        self.assertEqual(self.invoke(compiled,inputs,style_prediction_contract())["state"],"unobserved-role")

    def test_artist_native_compiler_binds_measured_voice_instead_of_decoded_alias(self):
        def proposal():
            return {"objects":[],"mechanisms":[],"operations":{},"exports":{},"content":{},"data":{"artist":{"identity":{"title":"fixture"}}}}
        catalog={"artist.vocalIdentity":{"kind":"vocal-identity","value":{"coverage":{"state":"partial"}},
                  "resources":[{"name":"recording"}]}}
        wrapper=Program(L([("proposal",I("/proposal")),("fit_catalog",I("/catalog")),*artist_voice_setup()],
            R(proposal=V("proposal"))))
        result=self.invoke(wrapper,{"proposal":proposal(),"catalog":catalog,"objective":{"identity":"fixture","export_policy":{}}},
            ordinary_contract("artist","fixture-binding",["proposal","catalog","objective"],["proposal"]))["proposal"]
        self.assertIn("artist.voice",result["exports"])
        self.assertEqual(result["mechanisms"][0]["program"],{"nativeFitProgram":"artist.vocalIdentity"})
        self.assertEqual(result["content"]["artist.voice.samples"],[{"nativeFitResource":"artist.vocalIdentity/recording"}])
        catalog["artist.vocalIdentity"]["kind"]="vocal-samples"
        only=self.invoke(wrapper,{"proposal":proposal(),"catalog":catalog,"objective":{"identity":"fixture","export_policy":{}}},
            ordinary_contract("artist","fixture-binding",["proposal","catalog","objective"],["proposal"]))["proposal"]
        self.assertNotIn("artist.voice",only["exports"])
        self.assertEqual(len(only["content"]["artist.voice.samples"]),1)
        self.assertEqual(only["data"]["artist"]["voice"]["availability"]["state"],"partial")
        absent=proposal()
        absent["operations"]["artist.voice"]="decoded-alias"
        absent["exports"]["artist.voice"]={"object":"decoded-alias"}
        missing=self.invoke(wrapper,{"proposal":absent,"catalog":{},"objective":{"identity":"fixture","export_policy":{}}},
            ordinary_contract("artist","fixture-binding",["proposal","catalog","objective"],["proposal"]))["proposal"]
        self.assertNotIn("artist.voice",missing["exports"])
        self.assertNotIn("artist.voice",missing["operations"])
        self.assertEqual(missing["data"]["artist"]["voice"]["availability"]["state"],"missing-evidence")


if __name__=="__main__":
    unittest.main()
