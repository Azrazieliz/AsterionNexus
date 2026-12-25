"""Independent behavior of the authored full-constructor transport exercises.

These are deliberately authored numerical teaching cases, not a claim that
the learned Creator has constructed or independently qualified a new K02.
"""
import json
from pathlib import Path
import unittest

from asterion.knowledge_providers import decode_native_candidate
from asterion.owned.contracts import Budget
from scripts.generate_creator_construction_pairs import build_bank
from tests import test_native_knowledge_reconstruction as support

class NativeFullPairExerciseTests(unittest.TestCase):
    setUp=support.NativeKnowledgeReconstruction.setUp
    invoke=support.NativeKnowledgeReconstruction.invoke

    def test_authored_operative_writing_rules_on_opposing_live_inputs(self):
        bank=build_bank()
        training=bank["construction"];sealed=bank["sealed"]
        self.assertTrue({row["work"] for row in training}.isdisjoint(row["work"] for row in sealed))
        for row in training+sealed:
            with self.subTest(work=row["work"]):
                pair=row["pair"]
                proposal=decode_native_candidate(pair["tree"],Budget(1<<28,1_000_000_000,1<<28))
                minimum=proposal["data"]["methodology"]["minimum"]
                mechanism=proposal["mechanisms"][0]
                for n,expected in ((minimum-1,False),(minimum,True),(minimum+1,True)):
                    actual=self.invoke(mechanism["program"],{"count":n},mechanism["contract"])
                    self.assertIs(actual["satisfied"],expected)

    def test_bundled_android_bank_is_the_exact_authored_source(self):
        root=Path(__file__).resolve().parents[3]
        asset=root/"app/src/main/assets/asterion/creator-construction-pairs-v1.json"
        if asset.is_file():
            self.assertEqual(json.loads(asset.read_text()),build_bank())
        # Standalone Files checkout still validates its own independent bank.
        self.assertEqual(len(build_bank()["sealed"]),1)
