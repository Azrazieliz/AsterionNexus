#!/usr/bin/env python3
"""Mounted ordinary E03 has no prompt fallback or poster-only result."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
activity = (src / "NexusMeasuredGeometryActivity.kt").read_text()
assert "if(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)&&permit==null)SignedGeometry(pin)" in activity, "ordinary E03 currently opens its manual editor"
ordinary = activity.split("@Composable private fun SignedGeometry", 1)[1].split("@Composable private fun Editor", 1)[0]
assert 'Text("Run")' in ordinary and 'Text("Saved models")' in ordinary
assert "OutlinedTextField" not in ordinary and "NexusAssetBriefPanel" not in ordinary
assert 'NexusSignedGeometry.choices' in ordinary
assert 'permit=null' in ordinary and "prepare=false" in ordinary and "signed=chosen" in ordinary
assert 'NexusExecutableResultsActivity.focus' in ordinary and 'NexusResultIndex.media(model)' in ordinary
shared = activity.split("private fun produce(", 1)[1].split("@Composable private fun SignedGeometry", 1)[0]
for step in ('NexusSignedGeometry.requireCurrent(c,it', 'NexusSignedGeometry.controls', '"nativeMeasuredGeometry"', 'native.request(body.toString())',
             'NexusIntegratedResults.retainMeasuredGeometry(c,pin,native,answer,signal,delivery)'):
    assert step in shared
assert shared.count('NexusSignedGeometry.requireCurrent(c,it') == 2, "reopen exact signed selection before compute and before publish"
reader=(src/"NexusSignedTaskReader.kt").read_text()
assert '"E03"' in reader and '.put("compute",false).put("edit",false)' in reader
task=(src/"NexusSignedGeometry.kt").read_text()
assert "NexusSignedTaskReader.read" in task and "NexusSignedTaskReader.choices" in task
assert "NexusVisualKnowledge.production(c,TOOL,listOf(row),signal)" in task
assert "pin.sha" in task and "pin.revision" in task
results=(src/"NexusIntegratedResults.kt").read_text()
retain=results.split("fun retainMeasuredGeometry(", 1)[1].split("private fun retainChecked", 1)[0]
assert "NexusGeometryRetained.proof" in retain and "proof.checkSaved" in retain and "verify(file,saved,signal)" in retain
routing=(src/"NexusFileOpen.java").read_text()
assert "NexusGltfActivity.supports(resolved,title)" in routing
print("Ordinary E03 selects signed Knowledge, retains native GLB and uses the existing 3D result path.")
