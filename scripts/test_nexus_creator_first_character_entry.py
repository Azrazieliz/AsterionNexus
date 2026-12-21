#!/usr/bin/env python3
"""Check the ordinary route reaches the existing independently signed issuer, not a local signature or prompt."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
choices, study, issue = (read(n) for n in ("NexusAstraExecutables.kt","NexusKnowledgeCreationActivity.kt","NexusFirstFilesActivity.kt"))
assert "NexusFirstFilesActivity.firstCharacter(activity)" in choices
assert "simpleTask && producer==null" in choices
assert 'simpleTask && type=="K01"' in study and "NexusFirstFilesActivity.firstCharacter(this@NexusKnowledgeCreationActivity)" in study
assert "NexusFirstFiles.readPlan(applicationContext,g,l,s)" in issue
assert issue.count('require(!firstCharacter || next.profile=="K01")') == 2
assert "NexusFirstFiles.create(applicationContext,next,g,l,source,capability,s)" in issue
assert 'require(!firstCharacter || next.profile=="K01")' in issue
assert 'putExtra(FIRST_CHARACTER,true)' in issue
assert 'You can create your first Character without an existing Knowledge file.' in study
assert "var editing by remember{mutableStateOf(false)}" in issue
assert 'val visible=if(firstCharacter)entries.filter{!it.optBoolean("incomplete")&&it.optString("profile")=="K01"}' in issue
assert 'Text("Review first-file approval")' in issue
assert "if(!firstCharacter||approvalDetails)item" in issue
assert "No existing Knowledge file or motion test is needed." in issue
# Only an immutable read locator may survive activity/process recreation.
assert "var editionAddress by rememberSaveable" in issue
assert "selectEdition(NexusFirstFiles.binding(row))" in issue
assert "NexusFirstFiles.binding(it) == exact" in issue and "exact == null ||" not in issue
for field in ("grant","lowering","chunks","signer","confirm","destination"):
    assert "var "+field+" by remember{" in issue and "var "+field+" by rememberSaveable" not in issue
print("Ordinary Creator can review the first independent K01 approval without an existing Knowledge file.")
