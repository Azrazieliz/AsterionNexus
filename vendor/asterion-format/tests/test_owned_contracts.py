"""Future contract tests; these do not constitute production-quality evidence."""
import unittest
from asterion.owned.contracts import AcquisitionRecord, Architecture, Budget, OwnedFault
from asterion.owned.data import validate_partitions
from asterion.owned.tokenization import ByteTokenizer
from asterion.owned.evaluation import binomial_upper
from asterion.owned.portable import ProgramBuilder


class OwnedContracts(unittest.TestCase):
    def test_literal_byte_tokenizer_round_trip_with_repeated_merges(self):
        tokenizer = ByteTokenizer([(8 + ord("a"), 8 + ord("b")), (264, 264)])
        for value in ("", "abababa", "left ≠ right; 左側", "negation: not empty", "a\x00b"):
            self.assertEqual(value, tokenizer.decode(tokenizer.encode(value, bos=True, eos=True)))

    def test_source_lineage_cannot_cross_the_sealed_boundary(self):
        def record(group, split, source, lineage=()):
            return AcquisitionRecord(source, source * 64, group, group, group, split, "rights", "image", "example.npz", lineage)
        first = record("a", "construction", "a")
        independent = record("b", "sealed", "b", ("a" * 64,))
        with self.assertRaises(OwnedFault):
            validate_partitions([first, independent])

    def test_budget_has_no_silent_fidelity_fallback(self):
        budget = Budget(16, 10, 4)
        budget.charge(work=10, reserve=16)
        with self.assertRaises(OwnedFault):
            budget.charge(work=1)

    def test_exact_zero_failure_bound_counts_independent_units(self):
        self.assertAlmostEqual(binomial_upper(0, 299, 0.05), 1 - 0.05 ** (1 / 299))
        self.assertGreater(binomial_upper(0, 30, 0.05), 0.09)

    def test_portable_graph_needs_materialized_weight_descriptors(self):
        builder = ProgramBuilder({}, {"x": [1, 2]})
        with self.assertRaises(OwnedFault):
            builder.linear("x", "unavailable")
        constant = builder.constant((1, 2), [2, 3])
        output = builder.binary("add", "x", constant)
        program = builder.finish({"value": output})
        self.assertEqual(program["nodes"][0]["attrs"]["shape"], [1, 2])
        self.assertEqual(program["origin"], "asterion-developed")

    def test_architecture_has_nine_profiles_and_no_external_model_selector(self):
        for i in range(1, 10):
            architecture = Architecture(f"E{i:02}")
            self.assertNotIn("checkpoint", architecture.record())
        with self.assertRaises(OwnedFault):
            Architecture("E10")
