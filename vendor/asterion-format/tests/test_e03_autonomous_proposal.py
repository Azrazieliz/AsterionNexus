"""Source-level checks of the actual E03 compiled proposal-selection AST."""
import unittest
from asterion.owned.geometry_native import proposal_selection_functions

def walk(node):
    if isinstance(node, dict):
        yield node
        for item in node.values():
            yield from walk(item)
    elif isinstance(node, list):
        for item in node:
            yield from walk(item)

class GeometryProposalTests(unittest.TestCase):
    def test_native_diagnosis_repair_and_readback_are_real_operations(self):
        node=proposal_selection_functions()["geometry.select-proposal"]
        ops=[row for row in walk(node) if row.get("op")=="geometry.diagnose-proposal"]
        self.assertEqual(len(ops),3)
        self.assertEqual([row["repair"]["value"] for row in ops],[False,True,False])
        self.assertIn("verified",str(node))
        self.assertIn("automatic-winding-repair-must-preserve-topology",str(node))
        self.assertIn("hardDefects",str(node))
        self.assertNotIn("/diagnosis/boundaryEdges",str(node))

    def test_native_candidate_review_does_not_claim_empirical_release(self):
        node=proposal_selection_functions()["geometry.select-proposal"]
        self.assertIn("independentQualityVerified",str(node))
        self.assertIn("decode-frontier-incomplete",str(node))
        self.assertIn("proposalReview",str(node))

if __name__=="__main__":
    unittest.main()
