#!/usr/bin/env python3
"""E09's ordinary K01 entry can hand a name investigation to native Research."""
from pathlib import Path
src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda name:(src/(name+".kt")).read_text()
choices=read("NexusAstraExecutables").split("fun NexusKnowledgeChoices",1)[1]
creator=read("NexusKnowledgeCreationActivity")
assert 'NexusNativeResearchActivity.characterReferences(activity)' in choices
assert "Find online references by name, or use approved local originals" in choices
assert choices.index('NexusNativeResearchActivity.characterReferences(activity)')<choices.index("items(NexusAstraExecutables.knowledge")
online=creator.split("if (simpleTask && type==\"K01\")",1)[1].split("var chosen by",1)[0]
assert 'NexusNativeResearchActivity.characterReferences(this@NexusKnowledgeCreationActivity)' in online
assert "Use local originals instead" in online
assert "return@NexusSkin" in online and "rememberSaveable" in online
for forbidden in ("grantPicker", "packageKey", "signature", "enqueueResearch(", "lower", "NexusFirstFilesActivity", "openDocument"):
    assert forbidden not in online, "Navigation must not start a search or require a key/file picker: "+forbidden
assert "NexusFirstFilesActivity.firstCharacter(this@NexusKnowledgeCreationActivity)" in creator
print("Ordinary E09 K01 goes to its actual character-reference entry, with local originals still optional.")
