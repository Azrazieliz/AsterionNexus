#!/usr/bin/env python3
"""Check the real Canvas picker and exact signed production handoff."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
canvas = (source / "NexusCanvasActivity.kt").read_text()
production = (source / "NexusProgressiveCanvas.kt").read_text()
knowledge = (source / "NexusVisualKnowledge.kt").read_text()

begin = canvas.index("fun bind(")
end = canvas.index("fun openThisImage", begin)
assert "selected=selected.filter" not in canvas[begin:end]
assert "NexusVisualKnowledge.list(applicationContext,pin.profile,unavailable=" in canvas
assert "if(simpleTask)OutlinedButton(onClick={knowledgeOpen=!knowledgeOpen}" in canvas
assert "NexusCanvasKnowledgeScope.showChoices(simpleTask,knowledgeOpen)" in canvas
assert "rows.takeIf{showDetails}" not in canvas
assert '"namespace","revision","sha256","manifestChunk"' in canvas
assert 'val chosen=selected.filter{NexusCanvasKnowledgeScope.applies(it.getString("profile"),editing)}' in canvas
assert "pin,direction,w,h,fixedSeed,chosen" in canvas
assert 'route?.operators(c,signal)?:NexusVisualKnowledge.production(c,pin.profile,selected,signal)' in production
assert "val current=study(c,row,signal,wires)" in knowledge
assert 'put("manifestChunk",row.getString("manifestChunk"))' in knowledge
print("Canvas chooses retained Knowledge independently of image options and keeps exact generation roots when editing")
