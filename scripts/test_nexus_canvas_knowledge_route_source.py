#!/usr/bin/env python3
"""The normal image route must never fall back to a manual brief."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
canvas = (source / "NexusCanvasActivity.kt").read_text()
production = (source / "NexusProgressiveCanvas.kt").read_text()
knowledge = (source / "NexusVisualKnowledge.kt").read_text()
first = (source / "NexusFirstUse.kt").read_text()

begin = canvas.index("fun bind(")
end = canvas.index("fun openThisImage", begin)
assert "selected=selected.filter" not in canvas[begin:end]
assert "NexusVisualKnowledge.list(applicationContext,pin.profile,unavailable=" in canvas
home = first[first.index("if (ordinary && !inLearning && imageTool) {"):]
notice = home[:home.index("if(!expertOpen)return")]
assert 'Text("Choose Knowledge")' in notice
assert "verify(directTarget,simpleTask=true,imageOpen=NexusFirstUse.ImageOpen.SAVED_EDITION)" in notice
assert "NexusExecutableResultsActivity.intent(activity,profile,project)" in notice
assert "OutlinedTextField" not in notice
assert "if (imageTool && !imageManualOptions) return@LaunchedEffect" in first
start = canvas.index("NexusImageEntry.SIGNED_KNOWLEDGE->NexusSignedVisualTaskPanel")
end = canvas.index("@Composable private fun CanvasForm",start)
ordinary = canvas[start:end]
assert "NexusImageEntry.MANUAL,NexusImageEntry.REVIEWED->CanvasForm(pin,permit)" in ordinary
assert "OutlinedTextField" not in ordinary
task = (source / "NexusSignedVisualTask.kt").read_text()
pane = (source / "NexusSignedVisualTaskPanel.kt").read_text()
geometry = (source / "NexusMeasuredGeometryActivity.kt").read_text()
assert 'NexusSignedCarrierStage.stage(c,uri,binding,profiles(binding.profile),signal)' in task
assert 'put("method","nexusSignedTask")' in task
assert 'put("method","nexusRunSignedGeometry")' in task
assert task.count("stage.requireCurrent(c)") >= 3
assert 'NexusProgressiveCanvas.run' in task and 'NexusIntegratedResults.retainMeasuredGeometry' in task
assert 'NexusSignedVisualTaskPanel' in geometry and 'else Editor(pin,permit)' in geometry
assert 'OutlinedTextField' not in pane and 'Text("Run")' in pane
for selected in ("uri", "choice"):
    assert 'NexusSignedVisualTask.prepare(app,exact,project,' + selected + ',signal)' in pane
verify = pane[pane.index("fun chooseSource("):pane.index("val select=rememberLauncher")]
assert verify.index("pending=NexusSelectedVisualTask(exact,prepare(exact,signal),label)") < verify.index(
    "if(active===signal&&foreground())") < verify.index("source=verified")
assert "create(verified" not in verify
assert pane.count("create(chosen,signal)") == 1
assert 'put("sourceFiles",locations)' in task
assert 'response.getString("signedKnowledgeDigest")' in task
assert 'record.put("signedTask",p.copy(it))' in production
assert production.count("checkSignedTask?.invoke(") == 2
assert "permit!=null&&NexusCorpusProtocol.sha.matches(permit)" in canvas
assert 'Text("Knowledge files"' in canvas[end:]
assert "OutlinedTextField(brief" in canvas[end:]
assert '"namespace","revision","sha256","manifestChunk"' in canvas
assert 'val chosen=selected.filter{NexusCanvasKnowledgeScope.applies(it.getString("profile"),editing)}' in canvas
assert "pin,direction,w,h,fixedSeed,chosen" in canvas
assert 'route?.operators(c,signal)?:NexusVisualKnowledge.production(c,pin.profile,selected,signal)' in production
assert "val current=study(c,row,signal,wires)" in knowledge
assert 'put("manifestChunk",row.getString("manifestChunk"))' in knowledge
print("Ordinary images never enter the brief form; manual Canvas keeps exact saved Knowledge and edit scope.")
