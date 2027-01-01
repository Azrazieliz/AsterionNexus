"""Compiler-side authored selection policy and hierarchy regressions."""
import unittest
from asterion.knowledge_providers import compile_selection, pools_for_taxonomy, validate_taxonomy
from asterion.owned.contracts import OwnedFault


class MethodologySelectionSourcePolicyTests(unittest.TestCase):
    def test_deep_canonical_taxonomy_and_shared_search_pool_do_not_expand_paths(self):
        length = 2000
        nodes = {str(i): {"name": f"branch {i}", "children": [str(i + 1)]} for i in range(length - 1)}
        nodes[str(length - 1)] = {"name": "last", "leaves": ["actual-leaf"]}
        tree = {"roots": ["0"], "nodes": nodes, "entries": {"actual-leaf": {"name": "Leaf"}}}
        self.assertEqual(len(validate_taxonomy(tree)["actual-leaf"]), length)
        # Cross-cutting search pools can share nodes; no exponential DFS.
        for i in range(length - 2):
            nodes[str(i)]["children"].append(str(i + 2))
        self.assertEqual(pools_for_taxonomy(tree)["all"], ["actual-leaf"])
        nodes[str(length - 1)]["children"] = ["0"]
        with self.assertRaises(OwnedFault):
            pools_for_taxonomy(tree)

    def test_signed_selection_kinds_are_validated_by_compiler(self):
        method = {"taxonomy": {"roots": ["root"], "nodes": {"root": {"name": "Root", "leaves": ["id"]}},
            "entries": {"id": {"name": "Leaf"}}}, "selectionPolicy": {"allowedKinds": ["fixed"], "fixedCount": 1}}
        self.assertEqual(compile_selection(method)["schema"], "asterion.program/1")
        for kinds in (None, "fixed", ["unknown"], ["fixed", "fixed"], [{}]):
            method["selectionPolicy"]["allowedKinds"] = kinds
            with self.assertRaises(OwnedFault):
                compile_selection(method)
        method["selectionPolicy"] = {"allowedKinds": [], "minimumTerms": 0, "maximumTerms": 0, "fixedCount": 1}
        self.assertEqual(compile_selection(method)["schema"], "asterion.program/1")

    def test_exact_variants_do_not_inflate_scoped_delegated_population(self):
        registry={"roots":["root"],"nodes":{"root":{"name":"Root","leaves":["base","variant"]}},
            "entries":{"base":{"name":"Base"},"variant":{"name":"Variant","delegatedEligible":False}},
            "domains":[{"id":"D01","name":"Domain","targets":["root"]}],
            "aliases":[{"id":"Alias01","kind":"leaf","terms":["Variant name"],"targets":["variant"]}]}
        pools=pools_for_taxonomy(registry)
        self.assertEqual(pools["all"],["base"])
        self.assertEqual(pools["branches"]["root"],[["base"]])
        self.assertEqual(pools["branches"]["d01"],[["base"]])
        self.assertEqual(pools["leaves"]["variant"],[["variant"]])
        self.assertEqual(pools["leaves"]["variant name"],[["variant"]])
        self.assertEqual(len(validate_taxonomy(registry)),2)

    def test_canonical_identity_wins_over_another_leaf_label(self):
        registry = {"roots": ["root"], "nodes": {"root": {"name": "Root", "leaves": ["first", "second"]}},
                    "entries": {"first": {"name": "First label"}, "second": {"name": "first"}}}
        pools = pools_for_taxonomy(registry)
        self.assertEqual(pools["leaves"]["first"], [["first"]])
        self.assertEqual(pools["all"], ["first", "second"])


if __name__ == "__main__":
    unittest.main()
