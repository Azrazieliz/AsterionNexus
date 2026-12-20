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
assert "verify(" not in notice and "OutlinedTextField" not in notice
assert "if (imageTool && !imageManualOptions) return@LaunchedEffect" in first
assert "verify(directTarget,simpleTask=true,imageOpen=" not in first
start = canvas.index("NexusImageEntry.SIGNED_INPUT_UNAVAILABLE->CanvasUnavailable")
end = canvas.index("@Composable private fun CanvasForm",start)
ordinary = canvas[start:end]
assert "NexusImageEntry.MANUAL,NexusImageEntry.REVIEWED->CanvasForm(pin,permit)" in ordinary
assert "NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,profile,project)" in ordinary
assert "OutlinedTextField" not in ordinary and "NexusProgressiveCanvas.run" not in ordinary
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
