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
assert "NexusImageEntry.SIGNED_INPUT_NOTICE" in notice
assert "NexusExecutableResultsActivity.intent(activity,profile,project)" in notice
assert "verify(directTarget,simpleTask=true,imageOpen=NexusFirstUse.ImageOpen.SAVED_EDITION)" in notice
assert "OutlinedTextField" not in notice and "PREPARE_LESSON" not in notice
start = canvas.index("NexusImageEntry.SIGNED_TASK->SignedCanvas")
end = canvas.index("@Composable private fun CanvasForm",start)
ordinary = canvas[start:end]
assert "NexusImageEntry.MANUAL,NexusImageEntry.REVIEWED->CanvasForm(pin,permit)" in ordinary
assert "NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,profile,project)" in ordinary
assert "OutlinedTextField" not in ordinary and "NexusProgressiveCanvas.run" not in ordinary
signed = (source / "NexusSignedCanvas.kt").read_text()
reader = (source / "NexusSignedTaskReader.kt").read_text()
assert 'NexusSignedCanvas.run(applicationContext,pin,project,chosen,signal)' in ordinary
assert 'NexusExecutableResultsActivity.focus(this@NexusCanvasActivity,NexusResultIndex.media(result))' in ordinary
assert 'cap.get("authority")=="Authorized"' in reader and 'cap.get("preservedBaselineSha256")==pin.sha' in reader
assert 'files.requireStudySelection(c,it)==pin' in reader and 'pr.isEmpty()||pr==project' in reader
assert 'getJSONObject("asterion.profile").getString("object")' in reader and 'data.optJSONObject("knowledgeRun")' in reader
assert 'data.opt("schema")!="asterion.knowledge-run/1" || data.opt("tool")!=tool' in signed
assert 'data.getJSONArray("originals").length()==0' in signed and 'meta.getJSONArray("dependencies").length()==0' in reader
assert 'NexusSignedTaskReader.readNative(c,chosen.pin,producer.profile,project,s,roles,::resolve)==chosen' in signed
assert 'require(resolve(data,t,p,n)==chosen)' in signed
assert 'NexusProgressiveCanvas.run(c,producer,chosen.direction,chosen.width,chosen.height' in signed
assert 'signedSource=chosen.pin' in signed and 'record.put("signedTask"' in production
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
