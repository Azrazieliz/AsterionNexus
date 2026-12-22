#!/usr/bin/env python3
"""Check that the ordinary executable landing does not mount work or admin."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusAstraExecutables.kt").read_text().split("internal fun NexusExecutableEntry(", 1)[1]
pane = (src / "NexusAstraPane.kt").read_text()

actions = shell.split('.testTag("nexus_executable_actions")', 1)[1].split('if(creating)item', 1)[0]
assert actions.count('Text("Create")') == 1
assert actions.count('Text("Train")') == 1
assert 'val canTrain=profile!="E09"&&NexusExecutableTraining.supports(profile)' in shell
assert 'if(canTrain)OutlinedButton' in actions
assert 'if(training&&canTrain)NexusExecutableTrainingChoice(activity,profile,cloudAccount,project=project)' in shell
assert 'if(creating)item(key="create-form")' in shell
assert 'NexusIdentificationEvidenceActivity.ordinary(' in actions
assert 'NexusKnowledgeCreationActivity.ordinary(' in actions
for forbidden in ("Motion", "Generate", "Workspace options", "Projects", "Learn", "Native work"):
    assert forbidden not in actions
assert pane.index("if(restoring){\n        Box(") < pane.index("if(integrated&&!exactSelection){")
assert pane.index("if(integrated&&!exactSelection){") < pane.index("NexusIntegratedExecutables.current(")
assert "NexusExecutableChooser(modes,modifier){chosen->modeId=chosen.id}" in pane
print("Ordinary executable entry exposes Create and only supported Train; exact reopen remains separate.")
