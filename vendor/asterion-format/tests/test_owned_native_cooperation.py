"""Future native-authority/field/clock checks, never model-quality evidence.

This test source is intentionally unexecuted during the strict coding phase.
The numeric fixtures test generic invariants, not generated product samples.
"""
import unittest

from asterion.owned.contracts import Budget, NativeContext, NativeHandle, Offer, OwnedFault
from asterion.owned.construction import native_fields
from asterion.owned.phonology import singing_timeline


class ScopedBackend:
    def __init__(self):
        self.observed = []

    def invoke(self, offer, inputs, budget):
        self.observed.append((offer, inputs))
        return {"revision": offer.revision, "status": "ok", "outputs": {"revision": offer.revision}, "receipt": None}


class NativeCooperation(unittest.TestCase):
    def test_two_independent_revisions_require_the_exact_admitted_offer(self):
        backend = ScopedBackend()
        first = Offer("owner", "r1", "mechanism", "same-contract", ("observed",), ("revision",))
        second = Offer("owner", "r2", "mechanism", "same-contract", ("observed",), ("revision",))
        context = NativeContext(backend, {"owner": ["r1", "r2"]}, (), (first, second), frozenset(), Budget(1<<20, 1000, 100))
        with self.assertRaises(OwnedFault):
            context.invoke("same-contract", {"observed": {}})
        self.assertEqual(context.invoke_offer(second, {"observed": {}}), {"revision": "r2"})
        self.assertEqual(backend.observed[0][0], second)
        unrelated = Offer("owner", "r3", "mechanism", "same-contract", ("observed",), ("revision",))
        with self.assertRaises(OwnedFault):
            context.invoke_offer(unrelated, {"observed": {}})

    def test_native_construction_retains_distinct_wide_integer_authority(self):
        source = {"a": 2**64-1, "b": 2**64-2, "id": "actual-feature", "same": True,
                  "uncertainty": {"kind": "interval", "lower": 1e-9, "upper": 2e-9}}
        fields = native_fields(source, maximum_nodes=64, maximum_depth=8, budget=Budget(1<<20, 10000, 100))
        # Compare actual semantic fields, not rounded floating adapter values.
        by_path = {tuple(field["path"]): field for field in fields}
        self.assertNotEqual(by_path[("a",)]["value"], by_path[("b",)]["value"])
        self.assertIs(by_path[("same",)]["value"], True)
        with self.assertRaises(OwnedFault):
            native_fields(source, maximum_nodes=2, maximum_depth=8, budget=Budget(1<<20, 10000, 100))

    def test_sung_phone_allocation_keeps_exact_note_boundaries_and_full_literal(self):
        pronunciation = {"units": [{"phone": 8, "start": 0, "end": 1}, {"phone": 9, "start": 1, "end": 2}]}
        score = {"kind": "singing", "notes": [
            {"id": "first", "start": {"numerator": 0, "denominator": 1}, "duration": {"numerator": 1, "denominator": 10},
             "frequency_hz": 220, "text_start": 0, "text_end": 1, "effort": 0.3, "register": "actual-head", "dynamics": []},
            {"id": "second", "start": {"numerator": 1, "denominator": 10}, "duration": {"numerator": 1, "denominator": 10},
             "frequency_hz": 330, "text_start": 1, "text_end": 2, "effort": 0.4, "register": "actual-head", "dynamics": []}]}
        mapping = {"segments": [{"phone_index": 0, "note_id": "first", "weight": 1}, {"phone_index": 1, "note_id": "second", "weight": 1}]}
        timeline = singing_timeline(score, mapping, pronunciation, "ab", sample_rate=48000, maximum_samples=9600)
        self.assertEqual([(s["start_sample"], s["end_sample"]) for s in timeline["segments"]], [(0, 4800), (4800, 9600)])
        incomplete = {"segments": [mapping["segments"][0]]}
        with self.assertRaises(OwnedFault):
            singing_timeline(score, incomplete, pronunciation, "ab", sample_rate=48000, maximum_samples=9600)
