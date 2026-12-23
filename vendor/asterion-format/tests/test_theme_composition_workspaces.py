"""Contract and lowering checks for independent Theme construction workspaces."""
import unittest
from copy import deepcopy
from asterion.knowledge_theme_composition import authored_composition
from asterion.knowledge_theme_workspaces import context_controls, controlled_pair
from asterion.knowledge_scene import compile_theme_realization_task, compile_theme_visual_cooperation
from asterion.owned.contracts import OwnedFault

class ThemeCompositionTests(unittest.TestCase):
    def source(self):
        return {"atoms":{"arch":{"id":"arch","native":{"shape":"arc"}},"rain":{"id":"rain","native":{"material":"water"}}},
                "heavyAtoms":{"water-arch":{"id":"water-arch","members":["arch","rain"],"native":{"relation":"over"}}},
                "molecule":{"components":["water-arch"],"relations":[{"ports":{"subject":"water-arch"}}]}}

    def test_exact_frozen_provenance(self):
        source=self.source()
        compiled=authored_composition(source)
        self.assertEqual(compiled,source)
        self.assertIsNot(compiled,source)
        # A Theme which was not created by a roulette has no synthetic atoms.
        self.assertIsNone(authored_composition(None))
        altered=deepcopy(source)
        altered["heavyAtoms"]["water-arch"]["members"].append("invented")
        with self.assertRaises(OwnedFault):authored_composition(altered)
        fallen=deepcopy(source)
        fallen["molecule"]["components"]=["arch"]
        fallen["molecule"]["relations"]=[]
        with self.assertRaises(OwnedFault):authored_composition(fallen)

    def test_controls_preserve_observed_values_and_use_actual_declared_fields(self):
        context={"scene":{"depth":2.5,"actor":True,"world":"garden"},"reference":{"measurement":100}}
        controls=context_controls(context,[{"path":"/scene/depth","label":"Depth","minimum":1,"maximum":8},
            {"path":"/scene/world","options":["garden","hall"]}])
        self.assertEqual([x["contextPointer"] for x in controls],["/scene/depth","/scene/world"])
        self.assertEqual(controls[0]["default"],2.5)
        self.assertEqual(controls[1]["options"][1]["value"],"hall")
        self.assertNotIn("/reference/measurement",[x["contextPointer"] for x in controls])

    def test_version_comparison_records_actual_differences(self):
        self.assertEqual(controlled_pair({"scene":{"scale":1,"light":2}},{"scene":{"scale":1,"light":3}}),
            {"controlledPaths":["/scene/scale"],"changedPaths":["/scene/light"]})
        self.assertIsNone(controlled_pair({"scale":1},{"light":3}))
        self.assertEqual(controlled_pair({},{}),{"controlledPaths":[],"changedPaths":[]})

    def test_visual_cooperation_constructs_from_actual_characters(self):
        program=compile_theme_visual_cooperation("theme-owner","produce-id")
        self.assertIn("visual.knowledge.character",program["functions"])
        body=str(program["body"])
        self.assertIn("characterKnowledge",body)
        self.assertIn("styleKnowledgeSource",body)
        self.assertIn("produce-id",body)
        self.assertIn("actual-visual-producer-must-own-selected-Knowledge-roles",body)

    def test_realization_task_retains_actual_operation_result(self):
        program=compile_theme_realization_task("theme-owner","produce-id","task-id")
        self.assertIn("authenticated-Theme-realization-task",str(program))
        self.assertIn("produce-id",str(program))
        self.assertIn("native.invoke",str(program))
        self.assertIn("nativeState",str(program))
if __name__=="__main__":unittest.main()
