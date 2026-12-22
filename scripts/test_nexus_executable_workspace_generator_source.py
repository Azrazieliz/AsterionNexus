#!/usr/bin/env python3
"""The ordinary Executable screen leads with its tool, not workspace administration."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusAstraPane.kt").read_text()
commands = (src / "NexusAstraExecutables.kt").read_text()
normal, options = commands.split("internal fun NexusExecutableCommands(", 1)[1].split(
    "internal fun NexusExecutableWorkspaceOptions(", 1)
assert "NexusFirstUsePanel" in normal and "ordinary = true" in normal
assert "NexusOrdinaryAudioWriting.applies(profile)" in normal and "NexusApprovedGeneratorPanel(" in normal
for action in ("Projects", "Train from TeraBox", "Project files and revisions"):
    assert 'Text("' + action + '")' not in normal
    assert 'Text("' + action + '")' in options
assert "DropdownMenu(expanded=expanded,onDismissRequest={expanded=false})" in options
assert 'item(key="active")' in shell and 'item(key="workspace-options")' in shell
assert shell.index("NexusExecutableCommands(mode,idle,") < shell.index("NexusExecutableWorkspaceOptions(")
assert "onTraining={cloudTraining=true}" in shell
print("Ordinary Astra leads with the executable and retains optional workspace controls separately.")
