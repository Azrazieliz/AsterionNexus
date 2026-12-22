#!/usr/bin/env python3
"""Check the ordinary route reaches the existing independently signed issuer, not a local signature or prompt."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
choices, study, issue = (read(n) for n in ("NexusAstraExecutables.kt","NexusKnowledgeCreationActivity.kt","NexusFirstFilesActivity.kt"))
first = choices.split('if(simpleTask) item {', 1)[1].split('items(NexusAstraExecutables.knowledge.entries', 1)[0]
assert "NexusFirstFilesActivity.firstCharacter(activity)" in first
assert "producer" not in first
assert "simpleTask && producer==null" not in choices
signed=study.split("if(simpleTask){",1)[1].split("if(requested==null)",1)[0]
assert 'if(requested=="K01")' in signed and "NexusFirstFilesActivity.firstCharacter(this)" in signed
assert "NexusVisualStudyScreen" not in signed and "NexusCreatorTraining" not in signed
assert "NexusFirstFiles.readPlan(applicationContext,g,l,s)" in issue
assert issue.count('require(!firstCharacter || next.profile=="K01")') == 2
assert "NexusFirstFiles.create(applicationContext,next,g,l,source,capability,s)" in issue
assert 'require(!firstCharacter || next.profile=="K01")' in issue
assert 'putExtra(FIRST_CHARACTER,true)' in issue
assert 'No existing Asterion file is required.' in issue
assert "var editing by remember{mutableStateOf(false)}" in issue
assert 'val visible=if(firstCharacter)entries.filter{!it.optBoolean("incomplete")&&it.optString("profile")=="K01"}' in issue
assert 'Text("Review first-file approval")' in issue
assert "if(!firstCharacter||approvalDetails)item" in issue
# Only an immutable read locator may survive activity/process recreation.
assert "var editionAddress by rememberSaveable" in issue
assert "selectEdition(NexusFirstFiles.binding(row))" in issue
assert "NexusFirstFiles.binding(it) == exact" in issue and "exact == null ||" not in issue
for field in ("grant","lowering","chunks","signer","confirm","destination"):
    assert "var "+field+" by remember{" in issue and "var "+field+" by rememberSaveable" not in issue
launcher, creator, core = (read(n) for n in ("NexusFirstUse.kt","NexusCreatorActivity.kt","NexusCreatorCore.kt"))
ordinary = launcher.split("} else if (ordinary && !inLearning && !hasCreatorStudy) {", 1)[1].split("if (observed != null)", 1)[0]
assert 'NexusCreatorActivity.forApprovedRuns(activity)' not in ordinary
assert 'Text("Open approved Creator runs")' not in ordinary
assert 'NexusKnowledgeCreationActivity.ordinary(activity,project)' in launcher
entry = creator.split("fun forApprovedRuns(", 1)[1].split("fun forStudies(", 1)[0]
assert 'Intent(context, NexusCreatorActivity::class.java).putExtra(EXTRA_APPROVED_RUNS, true)' in entry
assert entry.count("putExtra(") == 1 and ".setData(" not in entry
assert 'val approvedRuns = intent.getBooleanExtra(EXTRA_APPROVED_RUNS, false)' in creator
assert 'mutableStateOf(if (approvedRuns) "Signed runs"' in creator
assert 'NexusCreatorJobs.setups(app)' in creator
assert 'pane == "Signed runs" -> SignedRuns(draft.profile, setups, setupError, now, ::focus) { setup ->' in creator
assert 'if (setup == null) draft.originals else emptyList()' in creator
assert 'previous?.objective ?: setup?.identity ?: draft.objective.trim()' in creator
assert 'Use only this signed run’s fixed evidence and limits.' in creator
assert 'Publication needs separate approval.' in creator
assert 'records(c).singleOrNull { selectionId(it) == id }' in core
assert 'jobs.opening(c, row, signal)' in core
assert 'require(op in setOf("inspect", "start", "advance"))' in core
print("Explicit first Character selection reaches private issuance; existing signed runs remain a separate advanced route.")
