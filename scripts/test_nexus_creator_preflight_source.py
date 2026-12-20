#!/usr/bin/env python3
"""Read-only E09 proof wiring, not a training, signing or native execution test."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
gate = (src / "NexusCreatorPreflight.kt").read_text()
study = (src / "NexusCreatorStudy.kt").read_text()
ui = (src / "NexusFirstUse.kt").read_text()
entry = study.split("fun pretrainingReadback(", 1)[1].split("fun reopen(", 1)[0]
assert 'integrated.tryExistingLearningLease(c,PROFILE)' in entry
assert 'NexusCreatorTraining.fullTerminal(c,selected.job,PROFILE,signal)' in entry
assert 'NexusGenesisJobs.creatorStudy(input,signal)' in entry
assert 'require(latest(c)==selected)' in entry
for forbidden in ('integrated.current(', 'preparedTrial(', 'activate(', 'promote('):
    assert forbidden not in entry
assert 'NexusGenesisInput.operationalCreatorAvailable()' in gate
assert 'NexusFirstOrder.' not in gate and 'G11' not in gate
assert 'NexusGenesisJobs.soundPairSource(c,"E07",journal.getString("job"),signal)' in gate
assert 'source.checkpoint==journal.getString("checkpointSha256")' in gate
assert 'roles=(1..6).map{"K0"+it}' in gate
assert 'candidates.size!=1' in gate
assert 'files.requireStudySelection(c,r)==pin' in gate
assert 'cap.get("preservedBaselineSha256")==pin.sha' in gate
assert 'report.getLong("ignoredTailBytes")==0L' in gate
assert 'query("derivativeValidate")' in gate
assert 'derivative.get("profile")==pin.profile&&derivative.get("revision")==pin.revision' in gate
assert 'if(derivative.get("state")=="incomplete")throw IncompleteDerivative()' in gate
assert 'require(p.same(row,current()))' in gate
assert 'getJSONObject("discovery").getJSONObject("knowledgeProducer")' in gate
assert 'integrated.retainedBinding(c,"E09",origin.getString("sha256"))' in gate
assert 'NexusCreatorPreflightPanel(project,free)' in ui
print("E09 optional preflight uses independently enrolled native readback and six exact reference roles without mutation.")
