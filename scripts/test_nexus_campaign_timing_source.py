#!/usr/bin/env python3
"""The scheduler's new opt-in term cannot extend any signed lesson or review."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
campaign = (src / "NexusImprovementCampaign.kt").read_text()
training = (src / "NexusCreatorTraining.kt").read_text()
intake = (src / "NexusCreatorForeground.kt").read_text()
worker = (src / "NexusImprovementWorker.kt").read_text()
assert 'NexusCampaignTiming.newState(System.currentTimeMillis())' in campaign
assert campaign.count('NexusCampaignTiming.orchestrationWindow(') == 4
assert 'NexusPhoneReview.load(f)' in campaign and 'NexusPhoneReview.save(f,s)' in campaign
assert 'expires after seven days' not in campaign
writing = training.split('fun runFullWriting(', 1)[1].split('private fun writingReceipt', 1)[0]
creator = training.split('val until=if(backgroundCampaign==null)route.steps', 1)[1].split('private fun fullReceipt', 1)[0]
for scope, gate in [(writing, 'approve()'), (creator, 'authorize()')]:
    optimizer = scope.index('advanceStored(journal,head.approved,previous,parent)')
    verification = scope.index('verifyStored(journal, head.approved, signed)')
    commit = scope.index('journal.commit(next, signed)')
    assert gate in scope[:optimizer]
    assert gate in scope[optimizer:verification] and gate in scope[verification:commit]
assert 'approval.current(' in intake
assert 'setRequiresCharging(true)' in worker and 'ownsBackground(c,profile,id)' in worker
print('New campaigns retain checkpoints without altering current lesson, review or device permissions')
