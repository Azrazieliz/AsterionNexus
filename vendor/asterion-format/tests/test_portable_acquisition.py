"""Future source fixtures for actual native acquisition enrollment; unexecuted."""
from copy import deepcopy
import unittest

from asterion.owned.contracts import OwnedFault
from asterion.owned.portable_acquisition import compile_acquisition


class PortableAcquisitionTests(unittest.TestCase):
    def fixture(self):
        descriptor = {"dtype": "<f4", "shape": [1, 1], "bytes": 4, "sha256": "a" * 64,
                      "chunks": [{"chunk": "b" * 64, "kind": 6, "bytes": 4}]}
        lineage = {"updates": 3, "evidence": ["actual-parent-evidence"], "objectives": ["actual-parent-objective"]}
        models = {"model-one": {"parameters": {"weight": deepcopy(descriptor)}, "parameter_acquisition": {"weight": deepcopy(lineage)}},
                  "model-two": {"parameters": {"weight": deepcopy(descriptor)}, "parameter_acquisition": {"weight": deepcopy(lineage)}}}
        records = {"objects": {}, "mechanisms": {}, "assertions": {}, "relations": {}}
        for index, model in enumerate(models):
            program_id, mechanism_id = "owned-program-" + str(index), "owned-mechanism-" + str(index)
            graph = {"version": 1, "origin": "asterion-developed", "inputs": {"input": {"shape": [1, 1], "dtype": "f32le"}},
                "parameters": {"parameter/weight": {**deepcopy(descriptor), "owned_name": "weight"}},
                "nodes": [{"id": "actual-output", "op": "linear", "inputs": ["input", "parameter/weight"], "shape": [1, 1], "attrs": {}}],
                "outputs": {"value": "actual-output"}}
            records["objects"][program_id] = {"id": program_id, "payload": {"forward": graph}}
            records["mechanisms"][mechanism_id] = {"id": mechanism_id, "payload": {"program": program_id, "nativeModelRevision": model,
                "parameters": {"weight": deepcopy(descriptor)}, "parameterAcquisition": {"weight": deepcopy(lineage)}}}
        return records, models

    def test_equal_bytes_do_not_merge_independent_parameter_identities(self):
        records, models = self.fixture()
        result = compile_acquisition(records, models)
        self.assertEqual(set(result["program"]["parameters"]), {"model-one/weight", "model-two/weight"})
        self.assertEqual(len(result["program"]["graphs"]), 2)
        self.assertEqual(result["contract"]["effects"], ["candidate:parameters"])
        self.assertEqual({row["parameter"] for row in result["program"]["bindings"]}, set(result["program"]["parameters"]))
        self.assertEqual(len(result["program"]["lineageBindings"]), 2)

    def test_changed_native_graph_descriptor_is_not_treated_as_original_evidence(self):
        records, models = self.fixture()
        records["objects"]["owned-program-0"]["payload"]["forward"]["parameters"]["parameter/weight"]["sha256"] = "c" * 64
        with self.assertRaises(OwnedFault):
            compile_acquisition(records, models)

    def test_unacquired_parent_does_not_create_operative_training_history(self):
        records, models = self.fixture()
        models["model-one"]["parameter_acquisition"]["weight"]["updates"] = 0
        with self.assertRaises(OwnedFault):
            compile_acquisition(records, models)

    def test_no_actual_graph_yields_no_fabricated_acquisition_export(self):
        self.assertIsNone(compile_acquisition({"objects": {}, "mechanisms": {}, "assertions": {}, "relations": {}}, {}))


if __name__ == "__main__":
    unittest.main()
