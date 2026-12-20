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
source = read("NexusSignedIdentification.kt")
assert 'NexusFirstFiles.baseline(c,"K01",pin.namespace,pin.revision,pin.sha,pin.bytes)' in source
assert 'row.optJSONObject("opening")?:error(' in source
print("Ordinary Creator can review the first independent K01 approval; the consumer reopens the signed first edition")
