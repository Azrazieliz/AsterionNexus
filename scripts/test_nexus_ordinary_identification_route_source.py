#!/usr/bin/env python3
"""Check that the actual E08 launcher and private form cannot fall into a prompt."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
launcher = (source / "NexusFirstUse.kt").read_text()
form = (source / "NexusIdentificationEvidenceActivity.kt").read_text()
surface = (source / "NexusNativeSurface.kt").read_text()

begin = launcher.index("} else if (ordinary && !inLearning && !hasCreatorStudy) {")
end = launcher.index("if (observed != null)", begin)
ordinary = launcher[begin:end]
assert "val ordinaryIdentification=NexusIdentificationEntry.requiresSignedInput(profile)" in ordinary
assert "if(!ordinaryIdentification)Button(" in ordinary
assert 'Text("Saved evidence")' in ordinary
assert "NexusExecutableResultsActivity.intent(activity,profile,project)" in ordinary
assert "if (!expertOpen) return" in ordinary

assert "NexusIdentificationEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false),permit!=null)" in form
assert "NexusIdentificationEntry.SIGNED_TASK->SignedTask(pin,project)" in form
assert "NexusIdentificationEntry.ADVANCED->Evidence(pin,project,null)" in form
assert "NexusIdentificationEntry.REVIEWED->Evidence(pin,project,permit)" in form
start = form.index("private fun SignedTask")
end = form.index("private fun Evidence",start)
ordinary_form = form[start:end]
assert "NexusExecutableResultsActivity.intent" in ordinary_form
assert "verify(directTarget,simpleTask=true)" in ordinary
assert "NexusSignedIdentification.run(app,pin,project,task,s)" in ordinary_form
assert "NexusResultReference.reopen(app,\"E08\",token)" in ordinary_form
for manual in ("rememberLauncherForActivityResult", "OutlinedTextField", "NexusIdentificationEvidence.observe"):
    assert manual not in ordinary_form and manual in form[end:]
assert "putExtra(NexusMeasuredProduction.EXTRA,route.certificate)" in surface
print("Ordinary E08 cannot enter the advanced prompt or invent a signed task")
