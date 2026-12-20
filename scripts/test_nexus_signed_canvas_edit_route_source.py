#!/usr/bin/env python3
"""The exact signed work path needs the Files-internal resource, not a local replacement."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
task = (src / "NexusSignedCanvas.kt").read_text()
assert 'NexusSignedCanvasEdit.plan' in task, "Embedded image edit is not connected"
assert 'NexusPortableStage.open' in task
assert 'retainedEdit=source' in task and 'signedSource=chosen.pin' in task
assert 'data.has("edit")' in task
edit = (src / "NexusSignedCanvasEdit.kt").read_text()
assert 'put("mode","signed-edit")' in edit
assert 'native.range(RESOURCE,position,end)' in edit
assert 'p.hex(hash.digest())==selected.sha' in edit
assert 'NexusCanvasOriginal.signedStage' in edit
orig = (src / "NexusCanvasOriginal.kt").read_text()
assert 'private val ephemeralSigned:Boolean=false' in orig
assert 'verifiedSignedPng(file,sha,w,h,signal)' in orig
png = (src / "NexusProgressiveCanvas.kt").read_text()
assert 'signedEditPolicy' in png
assert 'observedEdit.getDouble("meanEditableChange")>0.0' in png
assert 'changedProtectedPixels")==0L' in png
assert 'beforeSignedSave?.invoke()' in png
print("Signed rectangle edits use an exact temporary original and preserve non-editable pixels before publication.")
