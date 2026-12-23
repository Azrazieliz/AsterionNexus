"""Future protected review boundary tests. No product, device or review runs
are executed while these regression sources are authored.
"""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.experiment_authority import ExperimentCapability
from asterion.owned.quality_review import ProtectedReviewSource


class ProtectedReviewBoundary(unittest.TestCase):
    def test_missing_real_review_is_resumable_and_never_approved(self):
        with TemporaryDirectory() as root:
            source = ProtectedReviewSource(bindings={"trial": {"candidate": {"trial": str(Path(root) / "allocated.json"),
                "judgment": str(Path(root) / "judged.json")}}}, roots=[root], maximum_bytes=8192)
            with self.assertRaises(OwnedFault) as raised:
                source.read({"identity": "trial"}, "candidate", Budget(1 << 20, 1 << 20, 1 << 20))
            self.assertEqual(raised.exception.code, "review_pending")

    def test_automatic_trial_cannot_synthesize_owner_answers(self):
        with TemporaryDirectory() as root:
            for operation in ("present", "judge"):
                with self.assertRaises(OwnedFault):
                    ExperimentCapability("nativeReview", operation, {}, 1).validate(root)
            ExperimentCapability("nativeReview", "result", {}, 1).validate(None)

    def test_protected_reader_does_not_follow_an_ungranted_evidence_alias(self):
        with TemporaryDirectory() as root, TemporaryDirectory() as external:
            outside = Path(external) / "statement.json"
            outside.write_text(json.dumps({"untrusted": "unit-boundary-fixture"}))
            alias = Path(root) / "alias.json"
            alias.symlink_to(outside)
            source = ProtectedReviewSource(bindings={"trial": {"candidate": {"trial": str(alias), "judgment": str(alias)}}},
                roots=[root], maximum_bytes=8192)
            with self.assertRaises(OwnedFault) as raised:
                source.read({"identity": "trial"}, "candidate", Budget(1 << 20, 1 << 20, 1 << 20))
            self.assertEqual(raised.exception.code, "permission_denied")


if __name__ == "__main__":
    unittest.main()
