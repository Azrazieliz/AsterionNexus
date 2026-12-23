"""Static trust-boundary regression for the future native qualification phase."""
import ast
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1] / "asterion"


def compiler(source, name):
    tree = ast.parse((ROOT / source).read_text(encoding="utf-8"))
    return next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == name)


def calls(node, helper, operation):
    return [child for child in ast.walk(node) if isinstance(child, ast.Call)
            and isinstance(child.func, ast.Name) and child.func.id == helper and child.args
            and isinstance(child.args[0], ast.Constant) and child.args[0].value == operation]


class MethodologyIncumbentContractTests(unittest.TestCase):
    def test_only_the_retained_search_can_seed_a_population_incumbent(self):
        ordinary = compiler("knowledge_providers.py", "compile_methodology_production")
        resumed = compiler("knowledge_laboratory.py", "compile_laboratory")
        seeds = {ast.unparse(call.args[-1]) for call in calls(ordinary, "Call", "methodology.choose-population")}
        self.assertEqual(seeds, {"C(None)", "G(V('prior'), '/selectionSearch/best', C(None))"})
        staged, = calls(resumed, "archive", "select-initial")
        self.assertEqual(ast.unparse(staged.args[-1]), "G(V('search'), '/selectionSearch/best', C(None))")

    def test_search_replaces_the_incumbent_only_with_valid_lower_cost(self):
        archive = compiler("knowledge_methodology_archive.py", "_selection_functions")
        source = ast.unparse(archive)
        self.assertIn("best=V('incumbent')", source)
        self.assertIn("Q('eq', G(V('validation'), '/result/state'), C('native-predicates-satisfied'))", source)
        self.assertIn("Both(V('admissible'), Either(", source)
        self.assertIn("'op': 'numeric.compare-sums'", source)
        self.assertIn("best=T(V('better'),", source)
