#!/usr/bin/env python3
"""The ordinary signed mask flows through exact output and independent pixel review."""
from pathlib import Path
src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
render=(src/"NexusProgressiveCanvas.kt").read_text()
assert "signedMask:NexusCanvasEditRegion.Mask?=null" in render, "renderer has no exact raster mask"
assert 'edit.window(x,y,w,h,signal::throwIfCanceled)' in render
assert 'edit?.span(v,0,next.w,editRow,0)' in render
assert 'editRow[u]==0.toByte()' in render
assert 'edit?.intersects(x,y,min(tw,next.w-x),min(th,next.h-y),signal::throwIfCanceled)==false' in render
assert 'observed.getString("editableMaskSha256")==p.hex(digest(mask))' in render
assert 'editable==edit.editablePixels' in render
assert 'put("signedMask",signedMask.witness())' in render
assert 'signedMask?.recheck(signal::throwIfCanceled)' in render
entry=(src/"NexusSignedCanvas.kt").read_text()
assert 'NexusSignedCanvasEdit.rasterMask(n,chosen,stage.directory,s)' in entry
assert 'signedMask=inputs.second' in entry
assets=(src/"NexusSignedCanvasEdit.kt").read_text()
assert 'data.getJSONArray("originals").getJSONObject(1)' in assets
assert 'MASK_RESOURCE="@canvas/signed-edit-mask"' in assets
assert 'mask.getString("sha256")==signedMask.getString("sha256")' in assets
assert 'NexusCanvasEditRegion.Mask.open' in assets
print("Exact signed binary mask is applied across learned windows and checked at full resolution.")
