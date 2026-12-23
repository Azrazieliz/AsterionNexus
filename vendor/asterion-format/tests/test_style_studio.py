from copy import deepcopy
import unittest
import uuid
from asterion.knowledge_providers import Assembly, KnowledgeProvider
from asterion.owned.creator import WorkItem
from asterion.owned.contracts import Budget


class StyleStudio(unittest.TestCase):
    def test_complete_native_grammar_has_executable_studies_and_peer_selection(self):
        ns=str(uuid.uuid4())
        item=WorkItem("authored-style-fixture","K04","original",None,(),ns,
            "source-fixture",("neutral-evidence",),{"export_policy":{},"maximum_input_bytes":32<<20},7)
        budget=Budget(128<<20,500_000_000,128<<20)
        assembly=Assembly(item,budget,ns)
        descriptor={"native":{"title":"Neutral line subject","width":16,"height":16,
            "paths":[{"id":"line","role":"outline","points":[[1.,2.],[14.,2.]],"strokeColor":[0.,0.,0.,1.],"width":1.}],
            "regions":[],"protectedFeatures":[]}}
        style={"identity":{"title":"Measured line grammar"},"illustrations":["subject"],
            "rules":{"line":{"kind":"stroke","roles":["outline"],"widthKnots":[[0.,1.],[1.,1.]],
                "widthInterpolation":"linear","color":[0.,0.,0.,1.],
                "curveSampling":{"positionTolerance":.001,"arcLengthTolerancePerCurve":.001,
                    "maximumSubdivisions":256,"maximumDepth":16},"examples":["subject"]}},
            "studies":{"line":{"examples":["subject"],"evidence":["neutral-evidence"]}},"variation":{"line":{"examples":["subject"],"evidence":["neutral-evidence"]}},
            "studyConstruction":{"experiments":{"stroke-width":{
                "subject":{"identity":"neutral-line"},"source":"subject","evidence":["neutral-evidence"],
                "protectedFeatures":[],"controlledPaths":["/width","/height"],"constraints":{},
                "variants":{"wider":{"controls":{"width":2},"evidence":["neutral-evidence"],"expectedBoundary":"undetermined",
                    "ruleEdits":[{"rule":"line","path":"/widthKnots","value":[[0.,2.],[1.,2.]]}]}}}}}}
        original=deepcopy(descriptor)
        KnowledgeProvider("K04",None)._style(assembly,style,{"subject":descriptor},item,[],None,budget)
        self.assertEqual(original,descriptor)
        mechanisms=assembly.records["mechanisms"]
        for operation in ("style.study","style.experiment/stroke-width","style/compare-standardized/stroke-width","style.produce"):
            self.assertIn(operation,assembly.exports)
            task=mechanisms[assembly.operation(operation+"-task")]["payload"]
            self.assertEqual(task["continuationProtocol"],"asterion.continuation/1")
            self.assertTrue(task["requestContract"]["inputs"])
        grammar=assembly.records["objects"][assembly.identity("style/grammar/line")]["payload"]
        self.assertEqual(grammar["actions"]["Construct study"]["taskOperation"],"style.study-task")
        peer=assembly.records["objects"][assembly.identity("style/cross-style/stroke-width")]["payload"]
        self.assertEqual(peer["cooperationSlots"][0]["requiredContract"]["id"],"asterion.style.apply/1")
        self.assertTrue(peer["cooperationSlots"][0]["required"])
        producer=assembly.records["objects"][assembly.identity("style/production/stroke-width")]["payload"]
        self.assertEqual(producer["producerRole"],"asterion:native/construction")
        self.assertEqual(producer["actions"]["Produce with complete Art Style"]["inputs"]["source"],
            style["studyConstruction"]["experiments"]["stroke-width"]["source"])
        self.assertIn(assembly.identity("style/cross-style/stroke-width"),assembly.content["style.studies"])


if __name__=="__main__":
    unittest.main()
