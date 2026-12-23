"""Future real native Style comparison and intervention regressions.

The authored paths exercise actual rule execution, constrained correspondence
and PNG output. They establish no acquired Style breadth or artistic quality.
Only a separately authorized native build/execution phase may run these tests.
"""
from copy import deepcopy
from hashlib import sha256
from io import BytesIO
import unittest

from asterion.knowledge_providers import C,V,I,G,A,Q,R,L,Map,Filter,Fold,Call,Program,ordinary_contract
from asterion.knowledge_style import compile_style_program
from asterion.knowledge_style_study import prepare_experiments,compile_variant,compile_study,_functions
from test_knowledge_portable import PortableKnowledgeTests


class NativeStyleConstruction(unittest.TestCase):
    _seed=PortableKnowledgeTests._seed
    _public=PortableKnowledgeTests._public
    setUp=PortableKnowledgeTests.setUp
    invoke=PortableKnowledgeTests.invoke
    write_fixture=PortableKnowledgeTests.write_fixture

    def fixture(self):
        points=[[1.,1.],[14.,1.],[1.,14.],[14.,14.],[7.,8.]]
        paths=[{"id":"outline-"+str(index),"role":"outline","feature":None,"points":[point,[point[0]+.5,point[1]+.5]],
            "strokeColor":[0.,0.,0.,1.],"width":1.,"closed":False} for index,point in enumerate(points)]
        paths.append({"id":"protected-seal","role":"seal","feature":"seal","points":[[2.,7.],[5.,7.]],
            "strokeColor":[.5,0.,0.,1.],"width":.5,"closed":False})
        native={"title":"Authored five-landmark subject","width":16,"height":16,"paths":paths,
            "regions":[{"id":"body-paint","role":"body","feature":None,"points":[[0.,0.],[16.,0.],[16.,16.],[0.,16.]],
                "illumination":.5,"fill":[.5,.5,.5,1.],"color":[.5,.5,.5,1.],"closed":True}],
            "protectedFeatures":["seal"]}
        source=self.assembly.object("neutral-subject","style:illustration",native)
        style={"rules":{
            "palette":{"kind":"palette-bands","roles":["body"],"bands":[{"upper":1.,"color":[.1,.2,.9,1.],"role":"blue-mid"}]},
            "stroke":{"kind":"stroke","dependencies":["palette"],"roles":["outline"],"widthKnots":[[0.,1.],[1.,1.]],
                "widthInterpolation":"linear","color":[0.,0.,0.,1.],
                "curveSampling":{"positionTolerance":.001,"arcLengthTolerancePerCurve":.001,"maximumSubdivisions":256,"maximumDepth":16}}}}
        maximum=Fold(Filter(G(V("native"),"/paths"),Q("eq",G(V("item"),"/role"),C("outline"))),C(0.),
            A("max",V("acc"),Fold(G(V("item"),"/widths"),C(0.),A("max",V("acc"),V("item")))))
        style["studyConstruction"]={"experiments":{"width":{
            "title":"Actual width boundary","source":source,"subject":{"identity":"authored-five-landmark-subject","sourceWork":"authored-mathematical-fixture"},
            "evidence":["authored-mathematical-width-boundary"],"protectedFeatures":["seal"],"controlledPaths":["/width","/height"],
            "constraints":{"width":{"predicate":Q("le",maximum,C(2.)),"authority":self.namespace,"scope":"actual-emitted-outline-width",
                "evidence":["authored-two-pixel-boundary"]}},
            "registration":{"landmarks":[{"referencePath":f"/paths/{index}/points/0","generatedPath":f"/paths/{index}/points/0",
                "partition":"fit" if index<4 else "evaluation"} for index in range(5)],"maximumErrorPixels":1e-8,"pivotTolerance":1e-12},
            "variants":{
                "inside":{"controls":{"outlineWidth":1.5},"ruleEdits":[{"rule":"stroke","path":"/widthKnots","value":[[0.,1.5],[1.,1.5]]}],
                    "expectedBoundary":"valid","evidence":["authored-one-and-half-pixel-intervention"]},
                "outside":{"controls":{"outlineWidth":3.},"ruleEdits":[{"rule":"stroke","path":"/widthKnots","value":[[0.,3.],[1.,3.]]}],
                    "expectedBoundary":"invalid","evidence":["authored-three-pixel-intervention"]}}}}}
        passes=self.assembly.program("style.construct-passes",compile_style_program(style,self.profile_id,record_passes=True),
            ordinary_contract("style","construct-passes",["native","protectedFeatures","seed"],["native","passes","protectedFeatures","receiverModified"]),dependencies=[self.profile_id])
        encoder=self.assembly.program("style.study.encode",{"schema":"asterion.codec/1","format":"png","input":"media","layout":"native-illustration"},
            ordinary_contract("style","study-encode",["media"],["bytes","mime","sha256","format"]))
        experiment=prepare_experiments(style)["width"]
        for name,variant in experiment["variants"].items():
            program,edits=compile_variant(style,experiment,variant,self.profile_id,{})
            variant["operation"]=self.assembly.program("variant/"+name,program,
                ordinary_contract("style","variant",["native","protectedFeatures","seed"],["native","passes","protectedFeatures","receiverModified"]),dependencies=[self.profile_id])
            variant["edits"]=edits
        style["studyConstruction"]["experiments"]["width"]=experiment
        return style,experiment,native,passes,encoder

    def test_control_variants_generate_real_passes_and_measured_boundaries(self):
        from PIL import Image
        style,experiment,source,passes,encoder=self.fixture()
        result=self.invoke(compile_study(self.namespace,passes,encoder,experiment=experiment),{"seed":19},
            ["artifacts","objects","outputs","source","protectedFeatures","scope","receiverModified"],data={"style":style})
        objects={row["id"]:row for row in result["objects"]}
        study=objects[result["outputs"][0]]["payload"]
        self.assertEqual(study["status"],"constructed-unaccepted")
        self.assertEqual(len(study["comparisons"]),3)
        self.assertEqual(len(study["renderPasses"]),6)
        boundaries={row["label"]:row for row in study["boundaryComparisons"]}
        self.assertTrue(boundaries["inside"]["constraintAssessment"]["allSatisfied"])
        self.assertFalse(boundaries["outside"]["constraintAssessment"]["allSatisfied"])
        self.assertTrue(all(row["expectedBoundaryObserved"] for row in boundaries.values()))
        for row in study["comparisons"]:
            self.assertLessEqual(row["alignment"]["maximumObservedErrorPixels"],1e-8)
            self.assertEqual(row["alignment"]["imageRegistration"]["reference"],{"object":row["reference"]})
            self.assertEqual(row["alignment"]["imageRegistration"]["generated"],{"object":row["generated"]})
            native=objects[row["generated"]]["payload"]
            self.assertEqual(next(path for path in native["paths"] if path.get("feature")=="seal"),source["paths"][-1])
            self.assertEqual(native["regions"][0]["fill"],[.1,.2,.9,1.])
        self.assertEqual(len(result["artifacts"]),7)
        digests=set()
        for artifact in result["artifacts"]:
            raw=bytes(artifact["bytes"]["nativeBytes"])
            self.assertEqual(sha256(raw).hexdigest(),artifact["sha256"])
            image=Image.open(BytesIO(raw)).convert("RGBA")
            self.assertEqual(image.size,(16,16));self.assertTrue(any(pixel[3]>0 for pixel in image.getdata()))
            digests.add(artifact["sha256"])
        self.assertGreaterEqual(len(digests),4)
        # The study retains independently encoded stages by reference. Its
        # construction proof must not embed another copy of their PNG bytes.
        def contains_bytes(value):
            if isinstance(value,dict):
                return "nativeBytes" in value or any(contains_bytes(child) for child in value.values())
            return isinstance(value,list) and any(contains_bytes(child) for child in value)
        self.assertFalse(contains_bytes(study["construction"]))

    def test_spatial_stage_is_not_promoted_to_a_blank_visual_pass(self):
        actual={"parts":[{"id":"triangle","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"faces":[[0,1,2]]}],"width":16,"height":16}
        result=self.invoke(Program(R(drawable=Call("study.drawable",C(actual))),_functions()),{},["drawable"])
        self.assertFalse(result["drawable"])

    def test_projective_fit_uses_actual_separate_evaluation_landmarks(self):
        points=[[1.,1.],[14.,1.],[1.,14.],[14.,14.],[7.,8.],[4.,11.]]
        matrix=[[1.1,.04,.5],[-.03,.95,.8],[.001,.002,1.]]
        mapped=[]
        for x,y in points:
            divisor=matrix[2][0]*x+matrix[2][1]*y+matrix[2][2]
            mapped.append([(matrix[row][0]*x+matrix[row][1]*y+matrix[row][2])/divisor for row in range(2)])
        left={"width":16,"height":16,"points":points};right={"width":20,"height":20,"points":mapped}
        policy={"landmarks":[{"referencePath":f"/points/{index}","generatedPath":f"/points/{index}","partition":"fit" if index<4 else "evaluation"}
            for index in range(6)],"maximumErrorPixels":1e-8,"pivotTolerance":1e-12}
        program=Program(R(alignment=Call("study.registration",I("/left"),I("/right"),C("reference"),C("generated"),C(policy))),_functions())
        result=self.invoke(program,{"left":left,"right":right},["alignment"])["alignment"]
        self.assertLess(result["maximumObservedErrorPixels"],1e-8)
        calculated=result["imageRegistration"]["homography"];scale=calculated[2][2]
        for row in range(3):
            for column in range(3):
                self.assertAlmostEqual(calculated[row][column]/scale,matrix[row][column],places=8)
        changed=deepcopy(right);changed["points"][5][0]+=1.
        with self.assertRaises(Exception):
            self.invoke(program,{"left":left,"right":changed},["alignment"])

    def test_variant_cannot_relabel_rule_ownership_or_change_absent_parameters(self):
        style,experiment,_,_,_=self.fixture()
        variant=deepcopy(experiment["variants"]["outside"])
        variant["ruleEdits"]=[{"rule":"stroke","path":"/kind","value":"palette-bands"}]
        with self.assertRaises(Exception):
            compile_variant(style,experiment,variant,self.profile_id,{})
        variant["ruleEdits"]=[{"rule":"stroke","path":"/missing","value":1.}]
        with self.assertRaises(Exception):
            compile_variant(style,experiment,variant,self.profile_id,{})
