#!/usr/bin/env python3
"""Check owner-scroll priority at the real Library grid and its restore effects."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
gallery = (source / "NexusAdaptiveGallery.kt").read_text()
library = (source / "NexusCloudMediaPane.kt").read_text()
assert "NexusAdaptiveGallery(rows,density" in library
begin = gallery.index("val ownerScroll=remember")
end = gallery.index("LaunchedEffect(list,layout,anchorScope)", begin)
gate = gallery[begin:end]
assert "ownerMoved(source==NestedScrollSource.UserInput,consumed.y)" in gate
assert gate.index("ownerMoved=true") < gate.index("anchorKey=null") < gate.index("anchorOffset=0")
assert "return Offset.Zero" in gate
assert ".nestedScroll(ownerScroll).pointerInput(Unit)" in gallery
begin = gallery.index("LaunchedEffect(list,rows,keys,entriesComplete,restoreCanPage")
end = gallery.index("LaunchedEffect(list,rows,keys){",begin)
restore = gallery[begin:end]
assert "anchorScope,ownerMoved,touching,pinching" in restore
assert "mayRestore(ownerMoved,touching,pinching,list.isScrollInProgress)" in restore
assert "requestAnchorPage()" in restore
assert "mayRecord(ownerMoved,missing,touching,list.isScrollInProgress)" in restore
assert 'it.index==index&&it.key=="row:"+key' in restore
assert restore.index("anchorKey=position.first") < restore.index("ownerMoved=false")
print("Adaptive Library follows consumed owner movement rather than a late saved viewport")
