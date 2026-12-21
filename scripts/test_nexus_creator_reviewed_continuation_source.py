#!/usr/bin/env python3
"""A new scheduler policy does not bypass Creator source/reviewer ownership."""
from pathlib import Path
import unittest

app = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (app / name).read_text()


class CreatorContinuation(unittest.TestCase):
    def test_only_a_prospective_owner_campaign_binds_the_policy(self):
        campaign = read("NexusImprovementCampaign.kt")
        self.assertIn('if(maximumTrials==null)require(advanceCreator&&profile=="E09"&&follow)', campaign)
        self.assertIn("NexusCreatorRoundLimit.bindNew(state,follow,maximumTrials,advanceCreator)", campaign)
        binding = campaign.split("fun begin(",1)[1].split("private fun <T> joinBoundary",1)[0]
        self.assertLess(binding.index("NexusCreatorRoundLimit.bindNew"), binding.index('save(file,state,"ready"'))
        self.assertIn('val continueReviewed=follow&&profile=="E09"&&advanceCreator',campaign)

    def test_revision_and_teaching_authorities_are_still_independent(self):
        succession=read("NexusCreatorSuccession.kt")
        continue_commit = succession.split("fun next(",1)[1]
        self.assertIn("NexusCompetenceQualification.covers(report)",continue_commit)
        self.assertIn('report.getString("state") == "beneficial"',continue_commit)
        self.assertIn("NexusJointActivation.requireAuthority(certificate, authorities)",succession)
        self.assertIn("require(p.same(s.getJSONObject(NexusCreatorAdvance.START),creatorStart)",read("NexusImprovementCampaign.kt"))
        authority=read("NexusCreatorAdvance.kt").split("fun requireSuccessor(",1)[1].split("internal fun releaseExpiredState",1)[0]
        self.assertIn("requireAddress(state,voucher)",authority)
        self.assertIn('System.currentTimeMillis()<voucher.getLong("expires")',authority)


if __name__ == "__main__":
    unittest.main()
